package app.easymusic.android.playhistory

import PlayEventInput
import PlayEventPage
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.PlayEventStatus
import app.easymusic.android.reconnect.BackendIdentityVerifier
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** 有效播放先按原账号落盘，后台补报只处理当前已验证的会话。 */
class PlayEventCoordinator(
    private val sessionCoordinator: SessionCoordinator,
    serverProber: ServerProber,
    private val transport: PlayEventApiClient = HttpPlayEventApiClient(),
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val syncAllowed: (Long, SavedServerProfile) -> Boolean = { _, _ -> true },
) : AutoCloseable {
    private val verifier = BackendIdentityVerifier(sessionCoordinator, serverProber)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "easymusic-play-events").apply { isDaemon = true }
    }
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var requested: SyncScope? = null
    private var syncing: SyncScope? = null
    private var scheduled = false
    private var closed = false
    private var latestSyncEpoch = Long.MIN_VALUE

    private data class SyncScope(val epoch: Long, val profile: SavedServerProfile) {
        val partition: PartitionKey get() = profile.partitionKey
        fun matches(epoch: Long, profile: SavedServerProfile): Boolean = this.epoch == epoch && partition == profile.partitionKey
    }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun entries(epoch: Long, profile: SavedServerProfile): List<PendingPlayEvent> =
        sessionCoordinator.withActivePartitionAccess(epoch, profile) {
            sessionCoordinator.partitionStorage.readPlayEventEntries(profile.partitionKey)
        }.orEmpty()

    fun isSyncing(epoch: Long, profile: SavedServerProfile): Boolean = synchronized(lock) {
        requested?.matches(epoch, profile) == true || syncing?.matches(epoch, profile) == true
    }

    /** 同步持久化。收到相同事件的重入保留其原有状态，发送由独立工作线程执行。 */
    fun record(epoch: Long, profile: SavedServerProfile, event: PendingPlayEvent): Boolean {
        if (!EVENT_ID.matches(event.eventId) || !TRACK_ID.matches(event.trackId) || event.durationMs <= 0L ||
            !event.playedAtUtc.endsWith('Z') && !event.playedAtUtc.endsWith("+00:00") ||
            runCatching { Instant.parse(event.playedAtUtc) }.isFailure
        ) return false
        val stored = try {
            sessionCoordinator.withActivePartitionAccess(epoch, profile) {
                sessionCoordinator.partitionStorage.storePlayEvent(profile.partitionKey, event)
            } == true
        } catch (_: Exception) {
            logger.warn(event = "play_event.store_failed", partitionTag = profile.partitionKey.shortTag)
            false
        }
        if (stored) {
            requestSync(epoch, profile)
            notifyListeners()
        }
        return stored
    }

    /** 合并重复触发；切换期间至多等待当前网络调用超时，下一轮仍按最新作用域核验。无待报事件时不空转通知。 */
    fun requestSync(epoch: Long, profile: SavedServerProfile): Boolean {
        if (!syncAllowed(epoch, profile)) return false
        val hasPending = sessionCoordinator.withActivePartitionAccess(epoch, profile, requireOnline = true) {
            sessionCoordinator.partitionStorage.readPendingEvents(profile.partitionKey)
                .any { it.status == PlayEventStatus.PENDING }
        } == true
        if (!hasPending) return false
        synchronized(lock) {
            if (closed || epoch < latestSyncEpoch) return false
            latestSyncEpoch = epoch
            requested = SyncScope(epoch, profile)
            if (!scheduled) {
                scheduled = true
                worker.execute(::drain)
            }
        }
        notifyListeners()
        return true
    }

    /** 在线回读历史用于当前成员的跨设备记录，游标由服务端提供。 */
    fun loadHistory(epoch: Long, profile: SavedServerProfile, limit: Int = 20, cursor: String? = null): ScopedCallResult<PlayEventPage> =
        sessionCoordinator.executeProtected(epoch, profile) { token ->
            transport.list(profile.address, profile.cleartextConfirmedOrigin, token, limit, cursor)
        }

    private fun drain() {
        while (true) {
            val target = synchronized(lock) {
                val next = requested
                if (next == null || closed) {
                    scheduled = false
                    syncing = null
                    return
                }
                requested = null
                syncing = next
                next
            }
            notifyListeners()
            try {
                synchronize(target)
            } catch (_: Exception) {
                logger.warn(event = "play_event.sync_failed", partitionTag = target.partition.shortTag)
            } finally {
                synchronized(lock) { syncing = null }
                notifyListeners()
            }
        }
    }

    private fun synchronize(scope: SyncScope) {
        val hasEvents = sessionCoordinator.withActivePartitionAccess(scope.epoch, scope.profile, requireOnline = true) {
            sessionCoordinator.partitionStorage.readPendingEvents(scope.partition).any { it.status == PlayEventStatus.PENDING }
        } == true
        if (!hasEvents || !syncAllowed(scope.epoch, scope.profile) || !verifier.verify(scope.epoch, scope.profile)) return
        while (syncAllowed(scope.epoch, scope.profile)) {
            val batch = sessionCoordinator.withActivePartitionAccess(scope.epoch, scope.profile, requireOnline = true) {
                sessionCoordinator.partitionStorage.claimPlayEventBatch(scope.partition, 100)
            }.orEmpty()
            if (batch.isEmpty() || !syncAllowed(scope.epoch, scope.profile)) return
            val payload = batch.map { event -> PlayEventInput(event.eventId, event.trackId, event.playedAtUtc) }
            val response = sessionCoordinator.executeProtected(scope.epoch, scope.profile) { token ->
                transport.submit(scope.profile.address, scope.profile.cleartextConfirmedOrigin, token, payload)
            }
            val result = (response as? ScopedCallResult.Success)?.value ?: return
            val committed = sessionCoordinator.withActivePartitionAccess(scope.epoch, scope.profile, requireOnline = true) {
                when (result) {
                    is PlayEventSubmission.Received -> {
                        val receipt = result.receipt
                        if (receipt.accepted < 0 || receipt.deduplicated < 0 ||
                            receipt.accepted.toLong() + receipt.deduplicated != batch.size.toLong()
                        ) return@withActivePartitionAccess false
                        sessionCoordinator.partitionStorage.finishPlayEventBatch(scope.partition, batch)
                    }
                    is PlayEventSubmission.RejectedRows -> {
                        if (result.reasons.values.any { it !in KNOWN_REJECTIONS }) return@withActivePartitionAccess false
                        sessionCoordinator.partitionStorage.finishPlayEventBatch(scope.partition, batch, result.reasons)
                    }
                }
            } == true
            if (!committed) return
            notifyListeners()
        }
    }

    private fun notifyListeners() {
        listeners.forEach { listener -> runCatching { listener() } }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            requested = null
            syncing = null
            worker.shutdownNow()
        }
        listeners.clear()
    }

    private companion object {
        val TRACK_ID = Regex("[0-9a-f]{64}")
        val EVENT_ID = Regex("[A-Za-z0-9._:-]{1,64}")
        val KNOWN_REJECTIONS = setOf("validation_error", "unknown_track", "event_conflict", "track_delisted")
    }
}
