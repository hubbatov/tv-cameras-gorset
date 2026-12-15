package dev.rikhubbatov.tvcameras.player

import android.content.Context
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/**
 * Видеоплеер на Media3/ExoPlayer.
 *
 * Поддерживает:
 *  - RTSP (rtsp://...);
 *  - HTTP-FLV (шлюзы портала forpost, отдают video/x-flv);
 *  - HLS/DASH и обычные HTTP-потоки.
 *
 * [startDelayMs] откладывает создание плеера. На телевизоре всего один
 * аппаратный H.264-декодер, и при переходе между плитками/фуллскрином
 * новый плеер может создать кодек раньше, чем старый освободит его.
 * Небольшая задержка это лечит.
 */
@OptIn(UnstableApi::class)
@Composable
fun CameraPlayer(
    url: String,
    modifier: Modifier = Modifier,
    muted: Boolean = true,
    startDelayMs: Long = 0L,
    resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
    onError: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var started by remember(url, startDelayMs) { mutableStateOf(startDelayMs <= 0L) }

    LaunchedEffect(url, startDelayMs) {
        if (!started) {
            delay(startDelayMs)
            started = true
        }
    }

    if (!started) {
        // Ждём освобождения декодера; фон рисует вызывающий экран.
        Box(modifier)
        return
    }

    var errorMessage by remember(url) { mutableStateOf<String?>(null) }

    val player =
        remember(url) {
            ExoPlayer
                .Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(context))
                .build()
                .apply {
                    setMediaSource(buildMediaSource(context, url))
                    prepare()
                    volume = if (muted) 0f else 1f
                    repeatMode = Player.REPEAT_MODE_ONE
                    playWhenReady = true
                }
        }

    DisposableEffect(player) {
        val listener =
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    errorMessage =
                        buildString {
                            append(error.errorCodeName)
                            error.message?.let { append(": ").append(it) }
                        }
                    onError()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) errorMessage = null
                }
            }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(muted) {
        player.volume = if (muted) 0f else 1f
    }

    DisposableEffect(lifecycleOwner, player) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> player.pause()
                    Lifecycle.Event.ON_START -> player.play()
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    this.player = player
                    this.resizeMode = resizeMode
                    setKeepContentOnPlayerReset(true)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
            },
        )

        errorMessage?.let { message ->
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color(0xCC000000)),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Нет сигнала",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = message,
                        color = Color(0xFFB9B9C6),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
private fun buildMediaSource(
    context: Context,
    url: String,
): MediaSource {
    val item = MediaItem.fromUri(url)
    return when {
        url.startsWith("rtsp://", ignoreCase = true) -> {
            RtspMediaSource.Factory().createMediaSource(item)
        }

        // HTTP-FLV: шлюзы портала отдают video/x-flv по ссылке вида http://host:port/rtsp/...
        url.contains("/rtsp/", ignoreCase = true) || url.endsWith(".flv", ignoreCase = true) -> {
            ProgressiveMediaSource
                .Factory(
                    DefaultDataSource.Factory(context),
                    DefaultExtractorsFactory(),
                ).createMediaSource(item)
        }

        else -> {
            DefaultMediaSourceFactory(context).createMediaSource(item)
        }
    }
}
