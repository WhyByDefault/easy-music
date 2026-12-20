package app.easymusic.android

import android.content.ComponentName
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.easymusic.android.playback.PlaybackService
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.ui.EasyMusicTheme
import app.easymusic.android.ui.MultiServerWorkspaceScreen
import app.easymusic.android.ui.ServerOnboardingScreen
import app.easymusic.android.ui.ThemePreferenceStore
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val serverProber = HttpServerProber()
    private var mediaConnection: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as EasyMusicApplication
        val sessionCoordinator = app.sessionCoordinator
        val playbackController = app.playbackController
        val themeStore = ThemePreferenceStore(filesDir)

        enableEdgeToEdge()
        setContent {
            var theme by remember { mutableStateOf(themeStore.load()) }
            val isDarkTheme = theme.isDark(isSystemInDarkTheme())
            EasyMusicTheme(darkTheme = isDarkTheme) {
                var snapshot by remember { mutableStateOf(sessionCoordinator.currentSnapshot()) }
                var addingServer by rememberSaveable { mutableStateOf(snapshot.activeServer == null) }
                var pendingAddAddress by rememberSaveable { mutableStateOf("") }
                var cleanupIncomplete by remember { mutableStateOf(false) }
                DisposableEffect(app) {
                    val listener: (ActiveSessionSnapshot, Boolean) -> Unit = { next, incomplete ->
                        snapshot = next
                        cleanupIncomplete = incomplete
                    }
                    app.onSessionReconciled = listener
                    snapshot = sessionCoordinator.currentSnapshot()
                    onDispose { if (app.onSessionReconciled === listener) app.onSessionReconciled = null }
                }
                LaunchedEffect(snapshot.epoch) {
                    val current = snapshot
                    val profile = current.activeServer ?: return@LaunchedEffect
                    val updated = withContext(Dispatchers.IO) {
                        val info = (serverProber.probe(profile.address) as? ServerProbeResult.Compatible)?.server
                        info != null && sessionCoordinator.refreshAssetCapabilities(current.epoch, profile, info)
                    }
                    if (updated) snapshot = sessionCoordinator.currentSnapshot()
                }

                if (addingServer || snapshot.activeServer == null) {
                    ServerOnboardingScreen(
                        prober = serverProber,
                        coordinator = sessionCoordinator,
                        initialAddress = pendingAddAddress,
                        onLoginSuccess = { nextSnapshot ->
                            playbackController.restoreQueue(nextSnapshot)
                            app.syncCurrentPartition(nextSnapshot)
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
                        audioEffects = app.playbackEngine.audioEffects,
                        downloadCoordinator = app.downloadCoordinator,
                        personalLibrary = app.personalLibrary,
                        playEvents = app.playEvents,
                        cleanupIncomplete = cleanupIncomplete,
                        onRequestHistorySync = { app.syncCurrentPartition(snapshot) },
                        themePreference = theme,
                        isDarkTheme = isDarkTheme,
                        onThemeChange = { selected ->
                            if (themeStore.save(selected)) {
                                theme = selected
                            } else {
                                Toast.makeText(this, R.string.theme_save_failed, Toast.LENGTH_SHORT).show()
                            }
                        },
                        snapshot = snapshot,
                        onSnapshotChange = { next ->
                            playbackController.restoreQueue(next)
                            if (next.epoch != snapshot.epoch || next.activeServer?.health != snapshot.activeServer?.health) {
                                cleanupIncomplete = false
                                app.syncCurrentPartition(next)
                            }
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
        val app = application as EasyMusicApplication
        app.syncCurrentPartition(app.sessionCoordinator.currentSnapshot())
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        mediaConnection = MediaController.Builder(this, token).buildAsync()
    }

    override fun onStop() {
        mediaConnection?.let(MediaController::releaseFuture)
        mediaConnection = null
        super.onStop()
    }
}
