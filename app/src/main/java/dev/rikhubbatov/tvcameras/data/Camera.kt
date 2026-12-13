package dev.rikhubbatov.tvcameras.data

/**
 * Описание одной камеры.
 *
 * @param type подсказка для плеера: "rtsp", "hls", "mjpeg", "webrtc" и т.п.
 *             Сейчас используется только для диагностики — тип потока
 *             определяется по URL автоматически.
 */
data class Camera(
    val id: String,
    val name: String,
    val url: String,
    val type: String = "",
)
