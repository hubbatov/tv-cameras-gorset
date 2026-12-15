package dev.rikhubbatov.tvcameras.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Загружает одиночные кадры камер (JPEG) для сетки дашборда.
 *
 * Почему снимки, а не видео: у телевизора на MediaTek
 * `<Limit name="concurrent-instances" max="1" />` для H.264-декодера,
 * то есть одновременно может работать только один видеопоток.
 * Поэтому в сетке показываем кадры, а живое видео включаем только там,
 * где оно реально нужно (плитка в фокусе и фуллскрин).
 */
object SnapshotFetcher {
    private val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    /**
     * Скачивает JPEG и декодирует его с уменьшением до примерно [targetWidth] пикселей.
     * Возвращает `null`, если кадр получить не удалось.
     */
    suspend fun fetchJpeg(
        url: String,
        targetWidth: Int = 640,
    ): Bitmap? =
        withContext(Dispatchers.IO) {
            val bytes =
                runCatching {
                    client
                        .newCall(
                            Request
                                .Builder()
                                .url(url)
                                .get()
                                .build(),
                        ).execute()
                        .use { response ->
                            if (!response.isSuccessful) return@withContext null
                            response.body?.bytes()
                        }
                }.getOrNull()

            if (bytes == null || bytes.isEmpty()) return@withContext null
            runCatching { decode(bytes, targetWidth) }.getOrNull()
        }

    private fun decode(
        bytes: ByteArray,
        targetWidth: Int,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / (sampleSize * 2) >= targetWidth) sampleSize *= 2

        val options =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
