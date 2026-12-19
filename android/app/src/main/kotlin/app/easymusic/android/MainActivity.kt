package app.easymusic.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.ui.EasyMusicTheme
import app.easymusic.android.ui.ServerOnboardingScreen

class MainActivity : ComponentActivity() {
    private val serverProber = HttpServerProber()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            EasyMusicTheme {
                ServerOnboardingScreen(prober = serverProber)
            }
        }
    }
}
