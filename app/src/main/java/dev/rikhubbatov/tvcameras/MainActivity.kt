package dev.rikhubbatov.tvcameras

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.rikhubbatov.tvcameras.ui.DashboardScreen
import dev.rikhubbatov.tvcameras.ui.theme.TvCamerasTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TvCamerasTheme {
                DashboardScreen()
            }
        }
    }
}
