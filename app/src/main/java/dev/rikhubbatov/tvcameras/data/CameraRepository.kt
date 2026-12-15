package dev.rikhubbatov.tvcameras.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Загружает список камер из JSON.
 *
 * Порядок поиска:
 * 1. `files/cameras.json` — можно подменить на устройстве через adb, без пересборки:
 *    `adb push cameras.json /data/data/dev.rikhubbatov.tvcameras/files/cameras.json`
 * 2. `assets/cameras.json` — конфиг по умолчанию внутри APK.
 */
object CameraRepository {
    fun load(context: Context): List<Camera> {
        val raw = readConfig(context) ?: return emptyList()
        return runCatching { parse(raw) }.getOrDefault(emptyList())
    }

    private fun readConfig(context: Context): String? {
        val override = File(context.filesDir, "cameras.json")
        if (override.exists()) {
            runCatching { override.readText() }.getOrNull()?.let { return it }
        }
        return runCatching {
            context.assets
                .open("cameras.json")
                .bufferedReader()
                .use { it.readText() }
        }.getOrNull()
    }

    private fun parse(raw: String): List<Camera> {
        val root = JSONObject(raw)
        val array = root.optJSONArray("cameras") ?: return emptyList()
        val cameras = mutableListOf<Camera>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            cameras +=
                Camera(
                    id = item.optString("id", "cam-$i"),
                    name = item.optString("name", "Камера ${i + 1}"),
                    url = item.optString("url", ""),
                    type = item.optString("type", ""),
                )
        }
        return cameras
    }
}
