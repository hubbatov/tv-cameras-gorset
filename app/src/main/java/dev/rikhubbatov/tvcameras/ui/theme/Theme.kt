package dev.rikhubbatov.tvcameras.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFFFF6B00),
        onPrimary = Color.White,
        background = Color(0xFF0E0E12),
        onBackground = Color(0xFFF5F5F7),
        surface = Color(0xFF17171E),
        onSurface = Color(0xFFF5F5F7),
        surfaceVariant = Color(0xFF23232C),
        onSurfaceVariant = Color(0xFFB9B9C6),
    )

@Composable
fun TvCamerasTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
