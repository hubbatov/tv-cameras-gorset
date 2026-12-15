package dev.rikhubbatov.tvcameras.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Камера, выбранная для главного экрана.
 *
 * `name` — название с портала (по нему ищем камеру), `title` — подпись,
 * заданная пользователем вручную; если пусто, показываем короткое имя.
 */
data class SavedCamera(
    val id: String,
    val name: String,
    val title: String? = null,
)

/**
 * Настройки дашборда: объект и упорядоченный список камер.
 * Порядок камер в списке — порядок плиток на главном экране.
 */
data class AppSettings(
    val objectId: String,
    val objectName: String,
    val cameras: List<SavedCamera>,
)

/**
 * Хранит выбранный объект и камеры в SharedPreferences.
 *
 * Настройки привязаны к устройству: после переустановки APK с очисткой данных
 * приложение вернётся к объекту из `portal.json` и первым 6 камерам.
 */
object SettingsStore {
    private const val PREFS = "settings"
    private const val KEY_DASHBOARD = "dashboard"

    fun load(context: Context): AppSettings? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_DASHBOARD, null) ?: return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val array = json.optJSONArray("cameras") ?: return null

        val cameras =
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    if (id.isNotBlank()) {
                        add(
                            SavedCamera(
                                id = id,
                                name = item.optString("name", "Камера"),
                                title = item.optString("title", "").takeIf { it.isNotBlank() },
                            ),
                        )
                    }
                }
            }
        if (cameras.isEmpty()) return null

        return AppSettings(
            objectId = json.optString("objectId"),
            objectName = json.optString("objectName"),
            cameras = cameras,
        )
    }

    fun save(
        context: Context,
        settings: AppSettings,
    ) {
        val camerasJson = JSONArray()
        settings.cameras.forEach { camera ->
            camerasJson.put(
                JSONObject()
                    .put("id", camera.id)
                    .put("name", camera.name)
                    .put("title", camera.title.orEmpty()),
            )
        }
        val json =
            JSONObject()
                .put("objectId", settings.objectId)
                .put("objectName", settings.objectName)
                .put("cameras", camerasJson)

        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DASHBOARD, json.toString())
            .apply()
    }

    fun clear(context: Context) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_DASHBOARD)
            .apply()
    }
}
