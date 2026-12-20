package app.easymusic.android

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.easymusic.android.playback.PlaybackService
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.ui.EasyMusicTheme
import app.easymusic.android.ui.MultiServerWorkspaceScreen
import app.easymusic.android.ui.ServerOnboardingScreen
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    private val serverProber = HttpServerProber()
    private var mediaConnection: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as EasyMusicApplication
        val sessionCoordinator = app.sessionCoordinator
        val playbackController = app.playbackController

        enableEdgeToEdge()
        setContent {
            EasyMusicTheme {
                var snapshot by remember { mutableStateOf(sessionCoordinator.currentSnapshot()) }
                var addingServer by rememberSaveable { mutableStateOf(snapshot.activeServer == null) }
                var pendingAddAddress by rememberSaveable { mutableStateOf("") }

                if (addingServer || snapshot.activeServer == null) {
                    ServerOnboardingScreen(
                        prober = serverProber,
                        coordinator = sessionCoordinator,
                        initialAddress = pendingAddAddress,
                        onLoginSuccess = { nextSnapshot ->
                            playbackController.restoreQueue(nextSnapshot)
                            snapshot = nextSnapshot
                            pendingAddAddress = ""
                            addingServer = false
                        },
                        onCancel = if (snapshot.activeServer != null) {
                            {
                                pendingAddAddress = ""
                                addingServer = false
                            }
                        } else {
                            null
                        },
                    )
                } else {
                    MultiServerWorkspaceScreen(
                        prober = serverProber,
                        coordinator = sessionCoordinator,
                        catalogBrowser = app.catalogBrowser,
                        playbackController = playbackController,
                        downloadCoordinator = app.downloadCoordinator,
                        snapshot = snapshot,
                        onSnapshotChange = { next ->
                            playbackController.restoreQueue(next)
                            snapshot = next
                            if (next.activeServer == null) {
                                pendingAddAddress = ""
                                addingServer = true
                            }
                        },
                        onAddServer = { prefill ->
                            pendingAddAddress = prefill
                            addingServer = true
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        mediaConnection = MediaController.Builder(this, token).buildAsync()
    }

    override fun onStop() {
        mediaConnection?.let(MediaController::releaseFuture)
        mediaConnection = null
        super.onStop()
    }
}
