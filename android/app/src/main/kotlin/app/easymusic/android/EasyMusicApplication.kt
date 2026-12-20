package app.easymusic.android

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.HttpCatalogApiClient
import app.easymusic.android.downloads.DownloadCoordinator
import app.easymusic.android.library.PersonalLibrary
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.playback.AndroidNetworkRouteMonitor
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.playback.Media3AudioPlayerEngine
import app.easymusic.android.playback.LocalAudio
import app.easymusic.android.playback.PlaybackController
import app.easymusic.android.playback.QualityPreferenceStore
import app.easymusic.android.playhistory.PlayEventCoordinator
import app.easymusic.android.security.AndroidKeyStoreCipher
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.HttpSessionApiClient
import app.easymusic.android.session.SessionCoordinator
import java.io.File

/** 播放与会话共享进程生命周期，Activity 重建或熄屏不会重建引擎。 */
@OptIn(UnstableApi::class)
class EasyMusicApplication : Application() {
    private val logger = SanitizedLogger()
    private val storageRoot by lazy { File(filesDir, "easymusic_v1") }

    val sessionCoordinator by lazy {
        SessionCoordinator(
            rootDir = storageRoot,
            apiClient = HttpSessionApiClient(logger = logger),
            credentialStore = CredentialStore(storageRoot, AndroidKeyStoreCipher(), logger),
            partitionStorage = PartitionStorage(storageRoot),
            logger = logger,
        )
    }
    val catalogBrowser by lazy {
        CatalogBrowser(sessionCoordinator, HttpCatalogApiClient(logger = logger), logger)
    }
    private val streamClient = HttpAudioStreamApiClient(logger = logger)
    private val serverProber = HttpServerProber()
    val playEvents by lazy { PlayEventCoordinator(sessionCoordinator, serverProber, logger = logger) }
    val personalLibrary by lazy { PersonalLibrary(sessionCoordinator) }
    val downloadCoordinator by lazy { DownloadCoordinator(sessionCoordinator, streamClient, catalogBrowser) }
    val playbackEngine by lazy { Media3AudioPlayerEngine(this, sessionCoordinator, streamClient, logger) }
    val playbackController by lazy {
        PlaybackController(
            coordinator = sessionCoordinator,
            streamApiClient = streamClient,
            preferenceStore = QualityPreferenceStore(rootDir = storageRoot, logger = logger),
            engine = playbackEngine,
            logger = logger,
            onEffectivePlay = playEvents::record,
            findLocalAudio = { epoch, profile, trackId ->
                downloadCoordinator.findCompleted(epoch, profile, trackId)?.let { entry ->
                    entry.file?.let { file -> LocalAudio(file, entry.quality, entry.contentType, entry.totalBytes) }
                }
            },
        ).also { controller ->
            playbackEngine.onExternalPause = {
                playbackEngine.player.currentMediaItem?.mediaId?.toLongOrNull()?.let { sequence ->
                    controller.pause(expectedSeq = sequence)
                }
            }
            controller.restoreQueue(sessionCoordinator.currentSnapshot())
            AndroidNetworkRouteMonitor(this, controller::setNetworkRoute).start { available ->
                controller.setNetworkAvailable(available)
                if (available) syncCurrentPartition(sessionCoordinator.currentSnapshot())
            }
        }
    }

    fun syncCurrentPartition(snapshot: ActiveSessionSnapshot) {
        snapshot.activeServer?.let { playEvents.requestSync(snapshot.epoch, it) }
    }
}
