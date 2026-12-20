package app.easymusic.android.reconnect

import app.easymusic.android.downloads.DownloadCoordinator
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.AudioStreamApiClient
import app.easymusic.android.playback.PlaybackController
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.util.concurrent.Executors

data class ReconnectResult(
    val identityVerified: Boolean,
    val removedTrackIds: Set<String> = emptySet(),
    val cleanupIncomplete: Boolean = false,
)

/** 重连后核对本机可能可用的曲目，只处理已确认下架的曲目。 */
class ReconnectCoordinator(
    private val sessionCoordinator: SessionCoordinator,
    serverProber: ServerProber,
    private val streamApiClient: AudioStreamApiClient,
    private val downloadCoordinator: DownloadCoordinator,
    private val playbackController: PlaybackController,
    private val logger: SanitizedLogger = SanitizedLogger(),
) : AutoCloseable {
    private val identity = BackendIdentityVerifier(sessionCoordinator, serverProber)
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "easymusic-reconnect").apply { isDaemon = true }
    }
    private val lock = Any()
    private val inFlight = mutableMapOf<CheckKey, MutableList<(ReconnectResult) -> Unit>>()
    private var closed = false

    /** 同一次会话切换只并行运行一份核对，完成通知在后台线程交付。 */
    fun requestCheck(
        epoch: Long,
        profile: SavedServerProfile,
        onComplete: (ReconnectResult) -> Unit = {},
    ) {
        val key = CheckKey(epoch, profile.partitionKey)
        synchronized(lock) {
            if (closed) return
            val callbacks = inFlight[key]
            if (callbacks != null) {
                callbacks.add(onComplete)
                return
            }
            inFlight[key] = mutableListOf(onComplete)
            worker.execute {
                val result = runCatching { reconcile(epoch, profile) }.getOrElse {
                    logger.warn(event = "reconnect.check_failed", partitionTag = profile.partitionKey.shortTag)
                    ReconnectResult(identityVerified = false)
                }
                val waiting = synchronized(lock) { inFlight.remove(key).orEmpty() }
                waiting.forEach { callback -> runCatching { callback(result) } }
            }
        }
    }

    private fun reconcile(epoch: Long, profile: SavedServerProfile): ReconnectResult {
        val generation = sessionCoordinator.currentNetworkGeneration()
        if (!identity.verify(epoch, profile) || generation != sessionCoordinator.currentNetworkGeneration()) return ReconnectResult(identityVerified = false)
        val partition = profile.partitionKey
        val candidates = sessionCoordinator.withActiveDownloadAccess(epoch, profile, requireOnline = true) {
            val persistedQueue = sessionCoordinator.partitionStorage.readQueue(partition)
            buildSet<String> {
                addAll(downloadCoordinator.entries(epoch, profile).map { it.track.trackId })
                addAll(sessionCoordinator.partitionStorage.cachedStreamTracks(partition))
                addAll(persistedQueue.items.map { it.trackId })
            }
        } ?: return ReconnectResult(identityVerified = false)
        val removed = linkedSetOf<String>()
        var incomplete = false
        for (trackId in candidates) {
            if (Thread.currentThread().isInterrupted || generation != sessionCoordinator.currentNetworkGeneration() || !identity.isCurrentOnline(epoch, profile)) break
            val result = sessionCoordinator.executeProtected(epoch, profile) { token ->
                streamApiClient.probeAudio(
                    profile.address, profile.cleartextConfirmedOrigin, token, trackId, AudioQuality.ORIGINAL,
                )
            }
            if (result is ScopedCallResult.StaleDiscarded || generation != sessionCoordinator.currentNetworkGeneration()) break
            val failure = (result as? ScopedCallResult.Failure)?.error ?: continue
            if (failure is ApiError.Unauthorized || failure is ApiError.Unreachable ||
                failure is ApiError.TransportBlocked || failure is ApiError.HttpFailure && failure.status == 429
            ) break
            if (failure !is ApiError.HttpFailure || failure.status != 410 || failure.code != "track_delisted") continue
            val stopped = playbackController.removeDelistedTrack(epoch, profile, trackId)
            val deleted = downloadCoordinator.removeDelistedTrack(epoch, profile, trackId)
            if (stopped && deleted) {
                removed.add(trackId)
            } else if (identity.isCurrentOnline(epoch, profile)) {
                incomplete = true
                logger.warn(event = "reconnect.cleanup_incomplete", partitionTag = partition.shortTag)
            }
        }
        return ReconnectResult(identityVerified = generation == sessionCoordinator.currentNetworkGeneration() && identity.isCurrentOnline(epoch, profile), removed, incomplete)
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            inFlight.clear()
            worker.shutdownNow()
        }
    }

    private data class CheckKey(val epoch: Long, val partition: PartitionKey)
}
