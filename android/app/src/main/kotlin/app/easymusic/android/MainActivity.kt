package app.easymusic.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.HttpCatalogApiClient
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.playback.AndroidMediaPlayerEngine
import app.easymusic.android.playback.AndroidNetworkRouteMonitor
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.playback.PlaybackController
import app.easymusic.android.playback.QualityPreferenceStore
import app.easymusic.android.security.AndroidKeyStoreCipher
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.session.HttpSessionApiClient
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.ui.EasyMusicTheme
import app.easymusic.android.ui.MultiServerWorkspaceScreen
import app.easymusic.android.ui.ServerOnboardingScreen
import java.io.File

class MainActivity : ComponentActivity() {
    private val logger = SanitizedLogger()
    private val serverProber = HttpServerProber()
    private lateinit var sessionCoordinator: SessionCoordinator
    private lateinit var catalogBrowser: CatalogBrowser
    private lateinit var playbackController: PlaybackController
    private var networkRouteMonitor: AndroidNetworkRouteMonitor? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appStorageRoot = File(filesDir, "easymusic_v1")
        sessionCoordinator = SessionCoordinator(
            rootDir = appStorageRoot,
            apiClient = HttpSessionApiClient(logger = logger),
            credentialStore = CredentialStore(
                rootDir = appStorageRoot,
                cipher = AndroidKeyStoreCipher(),
                logger = logger,
            ),
            partitionStorage = PartitionStorage(appStorageRoot),
            logger = logger,
        )
        catalogBrowser = CatalogBrowser(
            coordinator = sessionCoordinator,
            apiClient = HttpCatalogApiClient(logger = logger),
            logger = logger,
        )
        val audioStreamApiClient = HttpAudioStreamApiClient(logger = logger)
        playbackController = PlaybackController(
            coordinator = sessionCoordinator,
            streamApiClient = audioStreamApiClient,
            preferenceStore = QualityPreferenceStore(rootDir = appStorageRoot, logger = logger),
            engine = AndroidMediaPlayerEngine(
                coordinator = sessionCoordinator,
                streamApiClient = audioStreamApiClient,
                logger = logger,
            ),
            logger = logger,
        )
        networkRouteMonitor = AndroidNetworkRouteMonitor(applicationContext) { route ->
            playbackController.setNetworkRoute(route)
        }.also { it.start() }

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
                        catalogBrowser = catalogBrowser,
                        playbackController = playbackController,
                        snapshot = snapshot,
                        onSnapshotChange = { next ->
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

    override fun onDestroy() {
        networkRouteMonitor?.stop()
        networkRouteMonitor = null
        if (::playbackController.isInitialized) {
            playbackController.release()
        }
        super.onDestroy()
    }
}
