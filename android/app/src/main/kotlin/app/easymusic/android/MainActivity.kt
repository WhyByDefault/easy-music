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
import app.easymusic.android.partition.PartitionStorage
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
}
