package dev.rikhubbatov.tvcameras.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Настройки подключения к порталу видеонаблюдения.
 *
 * Ищутся в двух местах:
 * 1. `files/portal.json` — можно подложить на устройстве, не пересобирая APK:
 *    `adb push portal.json /data/data/dev.rikhubbatov.tvcameras/files/portal.json`
 * 2. `assets/portal.json` — значения по умолчанию внутри APK.
 */
data class PortalConfig(
    val baseUrl: String,
    val login: String,
    val password: String,
    val objectId: Int,
    val objectName: String = "",
) {
    companion object {
        fun load(context: Context): PortalConfig? {
            val raw = readRaw(context) ?: return null
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null

            val login = json.optString("login").trim()
            val password = json.optString("password")
            if (login.isBlank() || password.isBlank()) return null

            return PortalConfig(
                baseUrl = json.optString("baseUrl", "http://forpost.gorcom.ru").trimEnd('/'),
                login = login,
                password = password,
                objectId = json.optInt("objectId", 0),
                objectName = json.optString("objectName", ""),
            )
        }

        private fun readRaw(context: Context): String? {
            val override = File(context.filesDir, "portal.json")
            if (override.exists()) {
                runCatching { override.readText() }.getOrNull()?.let { return it }
            }
            return runCatching {
                context.assets
                    .open("portal.json")
                    .bufferedReader()
                    .use { it.readText() }
            }.getOrNull()
        }
    }
}
