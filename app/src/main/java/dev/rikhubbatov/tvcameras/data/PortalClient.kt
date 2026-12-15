package dev.rikhubbatov.tvcameras.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class RemoteCamera(
    val id: String,
    val name: String,
)

/** Объект (адрес), доступный в личном кабинете. */
data class PortalObject(
    val id: String,
    val name: String,
)

/**
 * Клиент личного кабинета forpost.gorcom.ru.
 *
 * Портал — обычный PHP-сайт:
 *  - вход: POST /login (form-urlencoded);
 *  - список камер: GET /account/view.html?object=<id>, камеры лежат в JS-переменной `cameras`;
 *  - ссылка на поток: GET /account/camera/<id>/url.html (JSON c полем URL).
 *
 * Ссылка на поток — временный токен на HTTP-FLV, поэтому её нужно периодически обновлять.
 * Тот же токен подходит и для снимка кадра: достаточно заменить `/rtsp/` на `/jh/`
 * (так делает сам портал в `display.js` → `getScreenshotUrl`).
 */
class PortalClient(
    private val config: PortalConfig,
    baseClient: OkHttpClient? = null,
) {
    private val base: HttpUrl = config.baseUrl.toHttpUrl()

    private val cookieStore = mutableMapOf<String, MutableMap<String, String>>()

    private val cookieJar =
        object : CookieJar {
            override fun saveFromResponse(
                url: HttpUrl,
                cookies: List<Cookie>,
            ) {
                val hostCookies = cookieStore.getOrPut(url.host) { mutableMapOf() }
                cookies.forEach { hostCookies[it.name] = it.value }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val hostCookies = cookieStore[url.host] ?: return emptyList()
                return hostCookies.mapNotNull { (name, value) -> Cookie.parse(url, "$name=$value") }
            }
        }

    private val http: OkHttpClient =
        (baseClient ?: defaultClient())
            .newBuilder()
            .cookieJar(cookieJar)
            .build()

    @Volatile
    private var loggedIn = false

    /**
     * Ссылки на потоки кэшируются: токен живёт пару минут, а снимки кадров
     * запрашиваются каждые несколько секунд. Без кэша на каждый снимок
     * приходилось бы дёргать `url.html`.
     */
    private data class CachedStream(
        val url: String,
        val fetchedAt: Long,
    )

    private val streamCache = ConcurrentHashMap<String, CachedStream>()

    suspend fun loadCameras(): List<RemoteCamera> =
        withContext(Dispatchers.IO) {
            ensureLoggedIn()
            val url =
                base
                    .newBuilder()
                    .addPathSegments("account/view.html")
                    .apply { if (config.objectId > 0) addQueryParameter("object", config.objectId.toString()) }
                    .build()

            var html =
                execute(
                    Request
                        .Builder()
                        .url(url)
                        .get()
                        .build(),
                )
            if (looksLikeLoginPage(html)) {
                login()
                html =
                    execute(
                        Request
                            .Builder()
                            .url(url)
                            .get()
                            .build(),
                    )
            }
            parseCameras(html)
        }

    /**
     * Все объекты, доступные в личном кабинете.
     * Список ссылок лежит в боковом меню страницы `/account/view.html`.
     */
    suspend fun loadObjects(): List<PortalObject> =
        withContext(Dispatchers.IO) {
            ensureLoggedIn()
            val url =
                base
                    .newBuilder()
                    .addPathSegments("account/view.html")
                    .build()

            var html =
                execute(
                    Request
                        .Builder()
                        .url(url)
                        .get()
                        .build(),
                )
            if (looksLikeLoginPage(html)) {
                login()
                html =
                    execute(
                        Request
                            .Builder()
                            .url(url)
                            .get()
                            .build(),
                    )
            }
            parseObjects(html)
        }

    /**
     * Возвращает все камеры объекта.
     *
     * `default/cameras` понимает параметр `object` напрямую, поэтому сессию
     * портала переключать не нужно (и выбранный объект на сайте не меняется).
     * Список отдаётся постранично: `page`, `pageSize`, `searchText`.
     */
    suspend fun loadObjectCameras(
        objectId: String,
        pageSize: Int = 500,
    ): List<RemoteCamera> =
        withContext(Dispatchers.IO) {
            ensureLoggedIn()

            val result = LinkedHashMap<String, RemoteCamera>()
            var page = 1
            while (page <= MAX_CAMERA_PAGES) {
                val pageUrl =
                    base
                        .newBuilder()
                        .addPathSegments("account/default/cameras")
                        .addQueryParameter("object", objectId)
                        .addQueryParameter("page", page.toString())
                        .addQueryParameter("pageSize", pageSize.toString())
                        .addQueryParameter("searchText", "")
                        .build()
                val request =
                    Request
                        .Builder()
                        .url(pageUrl)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .get()
                        .build()

                var body = execute(request)
                if (looksLikeLoginPage(body)) {
                    login()
                    body = execute(request)
                }

                val json = JSONObject(body)
                val total = json.optInt("count", 0)
                val array = json.optJSONArray("cameras") ?: JSONArray()
                if (array.length() == 0) break

                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("ID").takeIf { it.isNotBlank() } ?: continue
                    result.getOrPut(id) {
                        RemoteCamera(id = id, name = item.optString("Name", "Камера"))
                    }
                }

                if (result.size >= total) break
                page++
            }
            result.values.toList()
        }

    suspend fun streamUrl(
        cameraId: String,
        forceRefresh: Boolean = false,
    ): String =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!forceRefresh) {
                streamCache[cameraId]?.let { cached ->
                    if (now - cached.fetchedAt < STREAM_TTL_MS) return@withContext cached.url
                }
            }

            ensureLoggedIn()
            val url =
                base
                    .newBuilder()
                    .addPathSegments("account/camera/$cameraId/url.html")
                    .build()
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .get()
                    .build()

            var body = execute(request)
            if (looksLikeLoginPage(body) || body.isBlank()) {
                login()
                body = execute(request)
            }

            val json = JSONObject(body)
            if (json.optBoolean("Error")) {
                throw IOException(json.optString("ErrorMessage", "Портал вернул ошибку"))
            }
            val streamUrl =
                json.optString("URL").takeIf { it.isNotBlank() }
                    ?: throw IOException("Портал не вернул URL потока")

            streamCache[cameraId] = CachedStream(streamUrl, System.currentTimeMillis())
            streamUrl
        }

    /**
     * Ссылка на одиночный JPEG-кадр камеры.
     * Портал отдаёт его по тому же токену, что и поток, но по пути `/jh/`.
     */
    suspend fun snapshotUrl(
        cameraId: String,
        forceRefresh: Boolean = false,
    ): String = streamUrl(cameraId, forceRefresh).replace("/rtsp/", "/jh/")

    private fun ensureLoggedIn() {
        if (!loggedIn) login()
    }

    private fun login() {
        val url = base.newBuilder().addPathSegments("login").build()
        val form =
            FormBody
                .Builder()
                .add("yform_userForm", "1")
                .add("User[Login]", config.login)
                .add("User[Password]", config.password)
                .add("User[Remember]", "1")
                .add("submit", "Войти")
                .build()

        val body =
            execute(
                Request
                    .Builder()
                    .url(url)
                    .post(form)
                    .build(),
            )
        if (looksLikeLoginPage(body)) {
            throw IOException("Не удалось войти в личный кабинет: проверьте логин и пароль")
        }
        loggedIn = true
    }

    private fun execute(request: Request): String {
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} для ${request.url}")
            }
            return response.body?.string().orEmpty()
        }
    }

    private fun looksLikeLoginPage(html: String): Boolean = html.contains("Вход в Личный кабинет") || html.contains("id=\"userForm\"")

    private fun parseCameras(html: String): List<RemoteCamera> {
        val arrayText =
            extractCamerasArray(html)
                ?: throw IOException("Не удалось найти список камер на странице портала")
        val array = JSONArray(arrayText)
        val result = mutableListOf<RemoteCamera>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            result +=
                RemoteCamera(
                    id = item.optString("ID"),
                    name = item.optString("Name", "Камера ${i + 1}"),
                )
        }
        return result
    }

    /**
     * Достаёт объекты из ссылок вида `<a href="/account/view.html?object=71">…</a>`.
     * `object=0` («Все камеры») пропускаем, дубликаты схлопываем по id.
     */
    private fun parseObjects(html: String): List<PortalObject> {
        val result = LinkedHashMap<String, PortalObject>()
        for (match in OBJECT_LINK_REGEX.findAll(html)) {
            val id = match.groupValues[2]
            if (id == "0") continue
            val name = htmlToText(match.groupValues[3])
            if (name.isBlank()) continue
            result.getOrPut(id) { PortalObject(id = id, name = name) }
        }
        return result.values.toList()
    }

    private fun htmlToText(raw: String): String =
        raw
            .replace(TAG_REGEX, " ")
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    /**
     * Достаёт JSON-массив из JS-кода страницы: `'cameras': [ ... ],`.
     * Простой regex тут ненадёжен — внутри объектов есть вложенные массивы и строки,
     * поэтому считаем баланс скобок с учётом строк и экранирования.
     */
    private fun extractCamerasArray(html: String): String? {
        val marker =
            html
                .indexOf("'cameras'")
                .takeIf { it >= 0 }
                ?: html.indexOf("\"cameras\"")
        if (marker < 0) return null

        val start = html.indexOf('[', marker)
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until html.length) {
            val c = html[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> {
                    inString = true
                }

                '[' -> {
                    depth++
                }

                ']' -> {
                    depth--
                    if (depth == 0) return html.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private companion object {
        /** Сколько живёт закэшированная ссылка. Токен портала живёт пару минут. */
        const val STREAM_TTL_MS = 45_000L

        /** Предохранитель от бесконечной пагинации списка камер. */
        const val MAX_CAMERA_PAGES = 50

        val OBJECT_LINK_REGEX =
            Regex(
                pattern = """<a[^>]+href\s*=\s*"([^"]*view\.html\?object=(\d+)[^"]*)"[^>]*>(.*?)</a>""",
                options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
        val TAG_REGEX = Regex("<[^>]+>")
        val WHITESPACE_REGEX = Regex("\\s+")

        fun defaultClient(): OkHttpClient =
            OkHttpClient
                .Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
    }
}
