package app.easymusic.android.playback

import MemberTrack
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.QueueRepeatMode
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.partition.QueueItem
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionStopReason
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class PlaybackTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val coverId: String? = null,
) {
    companion object {
        fun fromMemberTrack(track: MemberTrack): PlaybackTrack = PlaybackTrack(
            trackId = track.id,
            title = track.metadata.title.value,
            artist = track.metadata.artists?.value?.joinToString(" / ").orEmpty().ifBlank { "未知艺人" },
            album = track.metadata.album?.value?.takeIf { it.isNotBlank() },
            coverId = track.metadata.cover?.value?.takeIf { it.isNotBlank() },
        )
    }
}

enum class PlaybackStatus {
    IDLE,
    LOADING,
    PLAYING,
    PAUSED,
    AWAITING_FALLBACK_CONFIRM,
    COMPLETED,
    ERROR,
}

data class FallbackConfirmation(
    val playbackSeq: Long,
    val sessionEpoch: Long,
    val profile: SavedServerProfile,
    val track: PlaybackTrack,
    val requestedQuality: AudioQuality,
    val fallbackQuality: AudioQuality,
    val reasonCode: String,
    val reasonDetail: String,
    val fallbackContentType: String,
    val fallbackBytes: Long,
    val fallbackEtag: String?,
    val fallbackAcceptsRanges: Boolean,
)

data class LocalAudio(
    val file: File,
    val quality: AudioQuality,
    val contentType: String,
    val totalBytes: Long,
)

data class PlayableAudioSource(
    val playbackSeq: Long,
    val sessionEpoch: Long,
    val profile: SavedServerProfile,
    val track: PlaybackTrack,
    val requestedQuality: AudioQuality,
    val actualQuality: AudioQuality,
    val contentType: String,
    val contentLength: Long,
    val etag: String?,
    val acceptsRanges: Boolean,
    val startPositionMs: Long = 0L,
    val playWhenReady: Boolean = true,
    val localAudio: LocalAudio? = null,
)

data class SleepTimer(val minutes: Int?)

data class PlaybackState(
    val playbackSeq: Long = 0L,
    val partitionKey: PartitionKey? = null,
    val track: PlaybackTrack? = null,
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val networkRoute: NetworkRoute = NetworkRoute.WIFI,
    val preferences: QualityPreferences = QualityPreferences(),
    val requestedQuality: AudioQuality? = null,
    val actualQuality: AudioQuality? = null,
    val isPassthrough: Boolean = false,
    val contentType: String? = null,
    val contentLengthBytes: Long = -1L,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val pendingFallback: FallbackConfirmation? = null,
    val errorDetail: String? = null,
    val reauthRequired: Boolean = false,
    val notice: String? = null,
    val queue: QueueSnapshot = QueueSnapshot(),
    val canUndoQueueMove: Boolean = false,
    val sleepTimer: SleepTimer? = null,
    val playWhenReady: Boolean = false,
    val networkAvailable: Boolean = true,
    val isLocal: Boolean = false,
) {
    val selectedQuality: AudioQuality? get() = actualQuality ?: requestedQuality
    val canSkipNext: Boolean get() = queue.adjacentItemId(1) != null
    val canSkipPrevious: Boolean get() = queue.adjacentItemId(-1) != null

    fun actualQualityDisplay(): String? {
        val actual = actualQuality ?: return null
        return when {
            isLocal -> "${actual.shortLabel} · 离线"
            isPassthrough -> "${actual.shortLabel} · 直传"
            else -> actual.shortLabel
        }
    }
}

data class PlaybackFailure(
    val detail: String,
    val reauthRequired: Boolean = false,
    val retryable: Boolean = false,
)

interface AudioPlayerEngine {
    fun prepareAndPlay(
        source: PlayableAudioSource,
        onPrepared: (durationMs: Long) -> Unit,
        onProgress: (positionMs: Long, durationMs: Long) -> Unit,
        onCompleted: () -> Unit,
        onError: (PlaybackFailure) -> Unit,
    )

    fun pause()
    fun resume()
    fun seekTo(positionMs: Long)
    fun stop()
    fun release()
}

/**
 * 基础播放与音质协调器（UI 无关，可独立单测与在设备运行）：
 * - 按当前网络路由（Wi-Fi / 蜂窝）选取设备独立保存的音质偏好；
 * - 实际播放档位严格以服务端 X-Quality 响应头为准（兼容 AAC 零编码直传显示原音直传）；
 * - 转码关闭/繁忙/失败时，若回退至原音超出用户流量预算，先探测原音信息并停在 AWAITING_FALLBACK_CONFIRM 等用户显式确认；
 * - 每次播放/切音质均递增 playbackSeq，并叠加 (sessionEpoch, partitionKey) 校验，任何过期响应不得覆盖新选择；
 * - 订阅 SessionCoordinator 停止事件，切后台、退出、撤销、改址或删后台立即停止播放并清空当前曲目。
 */
class PlaybackController(
    private val coordinator: SessionCoordinator,
    private val streamApiClient: AudioStreamApiClient,
    private val preferenceStore: QualityPreferenceStore,
    private val engine: AudioPlayerEngine,
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val onEffectivePlay: (Long, SavedServerProfile, PendingPlayEvent) -> Boolean = { _, _, _ -> false },
    eventClockNanos: () -> Long = System::nanoTime,
    private val findLocalAudio: (Long, SavedServerProfile, String) -> LocalAudio? = { _, _, _ -> null },
) {
    private data class Scope(val epoch: Long, val profile: SavedServerProfile) {
        val partition = profile.partitionKey
    }

    private data class Probe(val scope: Scope, val request: PlaybackState)
    private data class QueueMove(val itemId: String, val fromIndex: Int)

    private val stateLock = Any()
    private var playbackScope: Scope? = null
    private var engineStarted = false
    private var enginePrepared = false
    private var attemptsRemaining = 1
    private var lastCheckpointNanos = System.nanoTime()
    private var lastMove: QueueMove? = null
    private var rowPlaybackSource: String? = null
    private var rowPlaybackItems: Set<String> = emptySet()
    private var sleepTask: ScheduledFuture<*>? = null
    private val eventSampler = PlaybackEventSampler(eventClockNanos)
    private var effectivePlayRetryTask: ScheduledFuture<*>? = null
    private var effectivePlayRetrySeq = 0L
    private val requests = Executors.newFixedThreadPool(3) { runnable ->
        Thread(runnable, "easymusic-queue-probe").apply { isDaemon = true }
    }
    private val timers = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "easymusic-playback-timer").apply { isDaemon = true }
    }
    private var released = false
    private val listeners = CopyOnWriteArrayList<(PlaybackState) -> Unit>()

    @Volatile
    private var state: PlaybackState = PlaybackState(
        preferences = preferenceStore.load(),
    )

    private val sessionStopListener: (PartitionKey, SessionStopReason) -> Unit = { partition, reason ->
        val stopped = synchronized(stateLock) {
            if (state.partitionKey != partition || playbackScope?.let { coordinator.isCurrent(it.epoch, partition) } == true) {
                false
            } else {
                resetPlaybackLocked(reauthRequired = reason == SessionStopReason.REVOKED)
                true
            }
        }
        if (stopped) notifyListeners()
    }

    init {
        coordinator.addSessionStopListener(sessionStopListener)
    }

    fun currentState(): PlaybackState = state

    fun addStateListener(listener: (PlaybackState) -> Unit) {
        listeners.addIfAbsent(listener)
        listener.invoke(state)
    }

    fun removeStateListener(listener: (PlaybackState) -> Unit) {
        listeners.remove(listener)
    }

    fun setNetworkRoute(route: NetworkRoute) {
        updateState { it.copy(networkRoute = route) }
    }

    fun setNetworkAvailable(available: Boolean) {
        updateState { it.copy(networkAvailable = available) }
    }

    fun updateQualityPreferences(prefs: QualityPreferences) {
        preferenceStore.save(prefs)
        updateState { it.copy(preferences = prefs) }
    }

    /** 冷启动或切换后回读活动分区。恢复只装载快照，用户主动继续后才请求音频。 */
    fun restoreQueue(snapshot: ActiveSessionSnapshot) {
        synchronized(stateLock) {
            if (released || snapshot.epoch != coordinator.currentEpoch()) return
            val profile = snapshot.activeServer
            if (profile == null || !profile.health.allowsOfflineDataAccess) {
                if (playbackScope == null) return
                resetPlaybackLocked()
            } else {
                val scope = Scope(snapshot.epoch, profile)
                if (!coordinator.isCurrent(scope.epoch, scope.partition) ||
                    activeScopeLocked(scope.epoch)?.partition == scope.partition) return
                showPausedQueueLocked(scope, snapshot.queue)
                flushEffectivePlaysLocked(scope)
            }
        }
        notifyListeners()
    }

    /** 同步重建并保存队列；界面可异步探测音质，以便后续操作按提交顺序执行。 */
    fun playTrack(
        epoch: Long,
        profile: SavedServerProfile,
        track: PlaybackTrack,
        queueTracks: List<PlaybackTrack> = listOf(track),
        startIndex: Int = 0,
        overrideQuality: AudioQuality? = null,
        localOnly: Boolean = false,
        asynchronous: Boolean = false,
        rowSource: String? = null,
        forceStart: Boolean = false,
    ) {
        val tracks = queueTracks.ifEmpty { listOf(track) }
        val currentIndex = startIndex.coerceIn(0, tracks.lastIndex)
        val items = tracks.mapIndexed { index, item -> (if (index == currentIndex) track else item).newQueueItem(localOnly) }
        val scope = Scope(epoch, profile)
        var toggleSequence: Long? = null
        val probe = synchronized(stateLock) {
            if (released || !coordinator.isCurrent(epoch, scope.partition)) return
            if (!canPlayItem(scope, items[currentIndex])) return
            val previous = queueForLocked(scope) ?: return
            val current = previous.currentItem
            if (!forceStart && rowSource != null && rowSource == rowPlaybackSource && current != null &&
                current.itemId in rowPlaybackItems && current.trackId == track.trackId &&
                playbackScope?.epoch == epoch && playbackScope?.partition == scope.partition
            ) {
                toggleSequence = state.playbackSeq
                return@synchronized null
            }
            val queue = previous.copy(
                items = items, currentIndex = currentIndex, positionMs = 0L, durationMs = 0L, effectivePlay = null,
            )
                .setShuffle(previous.shuffle)
            if (!persistQueueLocked(scope, queue)) return
            val sameScope = playbackScope?.epoch == scope.epoch && playbackScope?.partition == scope.partition
            lastMove = null
            rowPlaybackSource = rowSource
            rowPlaybackItems = if (rowSource == null) emptySet() else items.mapTo(HashSet()) { it.itemId }
            beginPlaybackLocked(scope, queue, overrideQuality, keepSleepTimer = sameScope)
        }
        toggleSequence?.let { togglePlayPause(it) }
        if (probe != null) {
            if (asynchronous) launchProbe(probe) else runProbe(probe)
        }
    }

    fun enqueueNext(epoch: Long, profile: SavedServerProfile, track: PlaybackTrack, localOnly: Boolean = false): Boolean =
        addToQueue(Scope(epoch, profile), track, next = true, localOnly)

    fun appendToQueue(epoch: Long, profile: SavedServerProfile, track: PlaybackTrack, localOnly: Boolean = false): Boolean =
        addToQueue(Scope(epoch, profile), track, next = false, localOnly)

    private fun addToQueue(scope: Scope, track: PlaybackTrack, next: Boolean, localOnly: Boolean): Boolean {
        synchronized(stateLock) {
            if (released || !coordinator.isCurrent(scope.epoch, scope.partition)) return false
            val previous = queueForLocked(scope) ?: return false
            val queue = previous.insert(track.newQueueItem(localOnly), next)
            if (!persistQueueLocked(scope, queue)) return false
            lastMove = null
            if (playbackScope?.partition != scope.partition || playbackScope?.epoch != scope.epoch || state.track == null) {
                showPausedQueueLocked(scope, queue)
            } else {
                state = state.copy(queue = queue, canUndoQueueMove = false)
            }
        }
        notifyListeners()
        return true
    }

    private fun queueForLocked(scope: Scope): QueueSnapshot? {
        if (scope.epoch == playbackScope?.epoch && scope.partition == playbackScope?.partition) return state.queue
        val snapshot = coordinator.currentSnapshot()
        if (snapshot.epoch != scope.epoch || snapshot.activeServer?.partitionKey != scope.partition ||
            snapshot.activeServer?.health?.allowsOfflineDataAccess != true) return null
        return snapshot.queue
    }

    private fun activeScopeLocked(targetEpoch: Long? = null): Scope? {
        val scope = playbackScope ?: return null
        if (released || (targetEpoch != null && scope.epoch != targetEpoch) ||
            !coordinator.isCurrent(scope.epoch, scope.partition)) return null
        return scope
    }

    private fun requiresLocalAudio(profile: SavedServerProfile, localOnly: Boolean) =
        localOnly || !state.networkAvailable || !profile.health.allowsProtectedNetwork

    private fun canPlayItem(scope: Scope, item: QueueItem): Boolean {
        val profile = coordinator.currentSnapshot().activeServer ?: return false
        if (profile.partitionKey != scope.partition) return false
        return !requiresLocalAudio(profile, item.localOnly) ||
            (profile.health.allowsOfflineDataAccess &&
                findLocalAudio(scope.epoch, profile, item.trackId)?.file?.isFile == true)
    }

    fun playQueueItem(itemId: String, targetEpoch: Long? = null) =
        playFromQueue(targetEpoch, null) { itemId.takeIf { id -> items.any { it.itemId == id } } }

    fun skipNext(targetEpoch: Long? = null, expectedSeq: Long? = null, expectedItemId: String? = null) =
        skipAdjacent(1, targetEpoch, expectedSeq, expectedItemId)

    fun skipPrevious(targetEpoch: Long? = null, expectedSeq: Long? = null, expectedItemId: String? = null) =
        skipAdjacent(-1, targetEpoch, expectedSeq, expectedItemId)

    private fun skipAdjacent(step: Int, epoch: Long?, seq: Long?, expectedItemId: String?) =
        playFromQueue(epoch, seq) { canPlay ->
            adjacentItemId(step, canPlay = canPlay)?.takeIf { expectedItemId == null || it == expectedItemId }
        }

    private fun playFromQueue(targetEpoch: Long?, expectedSeq: Long?, select: QueueSnapshot.((QueueItem) -> Boolean) -> String?) {
        val probe = synchronized(stateLock) {
            if (!matchesSequenceLocked(expectedSeq)) return
            val scope = activeScopeLocked(targetEpoch) ?: return
            val canPlay: (QueueItem) -> Boolean = { canPlayItem(scope, it) }
            val itemId = state.queue.select(canPlay) ?: return
            val target = state.queue.items.firstOrNull { it.itemId == itemId } ?: return
            if (!canPlay(target)) return
            val queue = state.queue.selectItem(itemId)
            if (!persistQueueLocked(scope, queue)) return
            beginPlaybackLocked(scope, queue)
        }
        launchProbe(probe)
    }

    fun moveQueueItem(itemId: String, toIndex: Int, targetEpoch: Long? = null) {
        synchronized(stateLock) {
            val scope = activeScopeLocked(targetEpoch) ?: return
            val previous = state.queue
            val queue = previous.moveItem(itemId, toIndex)
            if (queue === previous || !persistQueueLocked(scope, queue)) return
            lastMove = QueueMove(itemId, previous.items.indexOfFirst { it.itemId == itemId })
            state = state.copy(queue = queue, canUndoQueueMove = true)
        }
        notifyListeners()
    }

    fun undoQueueMove(targetEpoch: Long? = null) {
        synchronized(stateLock) {
            val scope = activeScopeLocked(targetEpoch) ?: return
            val move = lastMove ?: return
            val queue = state.queue.moveItem(move.itemId, move.fromIndex)
            if (!persistQueueLocked(scope, queue)) return
            lastMove = null
            state = state.copy(queue = queue, canUndoQueueMove = false)
        }
        notifyListeners()
    }

    fun removeQueueItem(itemId: String, targetEpoch: Long? = null) {
        val probe = synchronized(stateLock) {
            val scope = activeScopeLocked(targetEpoch) ?: return
            val previous = state.queue
            val queue = previous.removeItem(itemId)
            if (queue === previous || !persistQueueLocked(scope, queue)) return
            lastMove = null
            when {
                previous.currentItem?.itemId != itemId -> {
                    state = state.copy(queue = queue, canUndoQueueMove = false)
                    null
                }
                queue.currentItem != null && state.playWhenReady -> beginPlaybackLocked(scope, queue)
                else -> {
                    showPausedQueueLocked(scope, queue, keepMinuteTimer = queue.currentItem != null)
                    null
                }
            }
        }
        if (probe == null) notifyListeners() else launchProbe(probe)
    }

    fun clearQueue(targetEpoch: Long? = null) {
        synchronized(stateLock) {
            val scope = activeScopeLocked(targetEpoch) ?: return
            val queue = state.queue.clearItems()
            if (!persistQueueLocked(scope, queue)) return
            resetPlaybackLocked(scope = scope, queue = queue)
        }
        notifyListeners()
    }

    /** 明确下架后移除该曲目的所有队列项，停住正在播放的对应曲目。 */
    internal fun removeDelistedTrack(epoch: Long, profile: SavedServerProfile, trackId: String): Boolean {
        val scope = Scope(epoch, profile)
        val updated = synchronized(stateLock) {
            if (released) return false
            coordinator.withActiveDownloadAccess(epoch, profile, requireOnline = true) {
                val previous = queueForLocked(scope) ?: return@withActiveDownloadAccess false
                val queue = previous.removeTrack(trackId)
                if (queue === previous) return@withActiveDownloadAccess true
                val saved = persistQueueLocked(scope, queue)
                if (activeScopeLocked(epoch)?.partition == scope.partition) {
                    if (saved) lastMove = null
                    if (state.track?.trackId == trackId) {
                        // 写盘失败也先停止对应音频，下次核对时可以重试持久化。
                        if (saved) showPausedQueueLocked(scope, queue)
                        else resetPlaybackLocked(scope = scope, queue = previous)
                    } else if (saved) {
                        state = state.copy(queue = queue, canUndoQueueMove = false)
                    }
                }
                saved
            } == true
        }
        notifyListeners()
        return updated
    }

    fun setShuffle(enabled: Boolean, targetEpoch: Long? = null) = updateQueue(targetEpoch) {
        if (shuffle == enabled) this else this.setShuffle(enabled)
    }

    fun setRepeatMode(mode: QueueRepeatMode, targetEpoch: Long? = null) = updateQueue(targetEpoch) {
        if (repeatMode == mode) this else copy(repeatMode = mode)
    }

    private fun updateQueue(targetEpoch: Long?, transform: QueueSnapshot.() -> QueueSnapshot) {
        synchronized(stateLock) {
            val scope = activeScopeLocked(targetEpoch) ?: return
            val queue = state.queue.transform()
            if (queue === state.queue || !persistQueueLocked(scope, queue)) return
            state = state.copy(queue = queue)
        }
        notifyListeners()
    }

    private fun showPausedQueueLocked(scope: Scope, queue: QueueSnapshot, keepMinuteTimer: Boolean = false) {
        val timer = state.sleepTimer?.takeIf { keepMinuteTimer && it.minutes != null }
        resetPlaybackLocked(scope = scope, queue = queue, keepTimer = timer != null)
        val item = queue.currentItem ?: return
        state = state.copy(
            track = item.toPlaybackTrack(),
            status = PlaybackStatus.PAUSED,
            positionMs = queue.positionMs,
            durationMs = queue.durationMs,
        )
    }

    private fun beginPlaybackLocked(
        scope: Scope,
        queue: QueueSnapshot,
        overrideQuality: AudioQuality? = null,
        playWhenReady: Boolean = true,
        resetAttempts: Boolean = true,
        keepSleepTimer: Boolean = true,
    ): Probe {
        val keepTimer = keepSleepTimer && (state.sleepTimer?.minutes != null ||
            queue.currentItem?.itemId == state.queue.currentItem?.itemId)
        eventSampler.discontinuity()
        if (playbackScope?.epoch != scope.epoch || playbackScope?.partition != scope.partition) {
            cancelEffectivePlayRetryLocked()
        }
        engineStarted = false
        enginePrepared = false
        if (resetAttempts) attemptsRemaining = 1
        playbackScope = scope
        if (!keepTimer) cancelSleepTaskLocked()
        state = PlaybackState(
            playbackSeq = state.playbackSeq + 1,
            partitionKey = scope.partition,
            track = checkNotNull(queue.currentItem).toPlaybackTrack(),
            status = PlaybackStatus.LOADING,
            networkRoute = state.networkRoute,
            preferences = state.preferences,
            requestedQuality = overrideQuality ?: state.preferences.preferredFor(state.networkRoute),
            positionMs = queue.positionMs,
            durationMs = queue.durationMs,
            queue = queue,
            canUndoQueueMove = lastMove != null,
            sleepTimer = state.sleepTimer.takeIf { keepTimer },
            playWhenReady = playWhenReady,
            networkAvailable = state.networkAvailable,
        )
        engine.stop()
        if (queue.pendingEffectivePlays.isNotEmpty()) scheduleEffectivePlayRetryLocked(scope)
        return Probe(scope, state)
    }

    private fun runProbe(probe: Probe) =
        probePlayback(probe.scope.epoch, probe.scope.profile, checkNotNull(probe.request.track), probe.request)

    private fun launchProbe(probe: Probe) {
        notifyListeners()
        synchronized(stateLock) {
            if (!released && isPlaybackCurrent(probe.request.playbackSeq, probe.scope.epoch, probe.scope.partition)) {
                requests.execute { runProbe(probe) }
            }
        }
    }

    private fun probePlayback(epoch: Long, profile: SavedServerProfile, track: PlaybackTrack, request: PlaybackState) {
        val seq = request.playbackSeq
        val requested = checkNotNull(request.requestedQuality)
        notifyListeners()
        if (!isPlaybackCurrent(seq, epoch, profile.partitionKey)) return
        if (request.queue.currentItem?.localOnly == true || !state.networkAvailable ||
            !profile.health.allowsProtectedNetwork) {
            startLocalAudio(seq, Scope(epoch, profile), track, requireFile = true)
            return
        }

        // 探测请求音质（GET + Range: bytes=0-0）
        val probeResult = coordinator.executeProtected(epoch, profile) { token ->
            streamApiClient.probeAudio(
                address = profile.address,
                cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                accessToken = token,
                trackId = track.trackId,
                quality = requested,
            )
        }

        if (!isPlaybackCurrent(seq, epoch, profile.partitionKey)) {
            logger.info(event = "playback.stale_probe_discarded", partitionTag = profile.partitionKey.shortTag)
            return
        }

        when (probeResult) {
            is ScopedCallResult.StaleDiscarded -> Unit
            is ScopedCallResult.Success -> {
                val meta = probeResult.value
                val passthrough = requested != AudioQuality.ORIGINAL && meta.actualQuality == AudioQuality.ORIGINAL &&
                    meta.contentType.substringBefore(';').trim().lowercase() in setOf("audio/mp4", "audio/aac")
                if (meta.actualQuality.exceedsBudgetOf(requested) && !passthrough) {
                    requestFallback(seq, epoch, profile, track, requested, meta, "unexpected_quality", "后台返回的档位超出所选预算")
                    return
                }
                startEngine(
                    seq = seq,
                    epoch = epoch,
                    profile = profile,
                    track = track,
                    requestedQuality = requested,
                    meta = meta,
                    isPassthrough = passthrough,
                    notice = if (passthrough) "源文件为兼容 AAC，已以原音零编码直传" else null,
                )
            }
            is ScopedCallResult.Failure -> {
                if (tryLocalAfterNetworkFailure(seq, Scope(epoch, profile), track, probeResult)) return
                val err = probeResult.error
                val code = err.code
                if (requested != AudioQuality.ORIGINAL && isTranscodeFallbackCode(code)) {
                    // 需要回退至原音：先用 1 字节探测确认原音可用并获取大小，绝不自动超预算播放
                    val originalProbe = coordinator.executeProtected(epoch, profile) { token ->
                        streamApiClient.probeAudio(
                            address = profile.address,
                            cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                            accessToken = token,
                            trackId = track.trackId,
                            quality = AudioQuality.ORIGINAL,
                        )
                    }
                    if (!isPlaybackCurrent(seq, epoch, profile.partitionKey)) {
                        logger.info(event = "playback.stale_fallback_probe_discarded", partitionTag = profile.partitionKey.shortTag)
                        return
                    }
                    when (originalProbe) {
                        is ScopedCallResult.StaleDiscarded -> Unit
                        is ScopedCallResult.Success -> {
                            val origMeta = originalProbe.value
                            val fallbackQuality = origMeta.actualQuality
                            if (fallbackQuality.exceedsBudgetOf(requested)) {
                                requestFallback(
                                    seq, epoch, profile, track, requested, origMeta,
                                    code ?: "transcode_unavailable", fallbackReasonLabel(code, err.detail),
                                )
                            } else {
                                startEngine(
                                    seq = seq,
                                    epoch = epoch,
                                    profile = profile,
                                    track = track,
                                    requestedQuality = requested,
                                    meta = origMeta,
                                    isPassthrough = false,
                                    notice = null,
                                )
                            }
                        }
                        is ScopedCallResult.Failure -> {
                            val scope = Scope(epoch, profile)
                            if (!tryLocalAfterNetworkFailure(seq, scope, track, originalProbe)) {
                                reportFailure(seq, scope, originalProbe.toPlaybackFailure())
                            }
                        }
                    }
                } else {
                    reportFailure(seq, Scope(epoch, profile), probeResult.toPlaybackFailure())
                }
            }
        }
    }

    private fun tryLocalAfterNetworkFailure(
        seq: Long,
        scope: Scope,
        track: PlaybackTrack,
        result: ScopedCallResult.Failure,
    ): Boolean {
        val offline = !state.networkAvailable
        if (!offline && !result.reauthRequired && result.error !is ApiError.Unreachable) return false
        return startLocalAudio(seq, scope, track, requireFile = offline)
    }

    private fun startLocalAudio(seq: Long, scope: Scope, track: PlaybackTrack, requireFile: Boolean): Boolean {
        val snapshot = coordinator.currentSnapshot()
        val profile = snapshot.activeServer
        if (snapshot.epoch != scope.epoch || profile == null || profile.partitionKey != scope.partition ||
            !profile.health.allowsOfflineDataAccess || !isPlaybackCurrent(seq, scope.epoch, scope.partition)) return true
        val audio = findLocalAudio(scope.epoch, profile, track.trackId)
        if (audio == null) {
            if (requireFile) {
                reportFailure(seq, scope, PlaybackFailure(
                    detail = "此曲目未完成下载，离线时无法播放",
                    reauthRequired = !profile.health.allowsProtectedNetwork,
                ))
            }
            return requireFile
        }
        startEngine(
            seq = seq,
            epoch = scope.epoch,
            profile = profile,
            track = track,
            requestedQuality = audio.quality,
            meta = AudioStreamMeta(audio.quality, audio.contentType, audio.totalBytes, null, false),
            isPassthrough = false,
            notice = null,
            localAudio = audio,
        )
        return true
    }

    private fun requestFallback(
        seq: Long,
        epoch: Long,
        profile: SavedServerProfile,
        track: PlaybackTrack,
        requested: AudioQuality,
        meta: AudioStreamMeta,
        code: String,
        detail: String,
    ) {
        val confirmation = FallbackConfirmation(
            seq, epoch, profile, track, requested, meta.actualQuality, code, detail,
            meta.contentType, meta.contentLength, meta.etag, meta.acceptsRanges,
        )
        updateStateIfCurrent(seq, epoch, profile.partitionKey) {
            it.copy(status = PlaybackStatus.AWAITING_FALLBACK_CONFIRM, pendingFallback = confirmation)
        }
        logger.info(event = "playback.fallback_confirm_required", partitionTag = profile.partitionKey.shortTag, errorCode = code)
    }

    /**
     * 用户显式确认超预算回退后，以原音启动播放。
     */
    fun confirmFallback(pending: FallbackConfirmation? = state.pendingFallback) {
        if (pending == null) return
        val meta = AudioStreamMeta(
            actualQuality = pending.fallbackQuality,
            contentType = pending.fallbackContentType,
            contentLength = pending.fallbackBytes,
            etag = pending.fallbackEtag,
            acceptsRanges = pending.fallbackAcceptsRanges,
        )
        startEngine(
            seq = pending.playbackSeq,
            epoch = pending.sessionEpoch,
            profile = pending.profile,
            track = pending.track,
            requestedQuality = pending.fallbackQuality,
            meta = meta,
            isPassthrough = false,
            notice = "已确认回退至${pending.fallbackQuality.label}播放",
            confirmation = pending,
        )
    }

    /**
     * 用户取消超预算回退：保持停止状态，不消耗额外流量。
     */
    fun cancelFallback(pending: FallbackConfirmation? = state.pendingFallback) {
        if (pending == null) return
        synchronized(stateLock) {
            if (state.pendingFallback !== pending ||
                !isPlaybackCurrent(pending.playbackSeq, pending.sessionEpoch, pending.profile.partitionKey)) return
            resetPlaybackLocked(
                scope = playbackScope,
                queue = state.queue,
                notice = "已取消超预算回退，播放保持停止",
            )
        }
        notifyListeners()
    }

    fun switchQualityForCurrentTrack(epoch: Long, profile: SavedServerProfile, newQuality: AudioQuality) {
        restartCurrentTrack(epoch, profile, newQuality)
    }

    fun retryCurrentTrack(epoch: Long, profile: SavedServerProfile) {
        restartCurrentTrack(epoch, profile, null)
    }

    private fun restartCurrentTrack(epoch: Long, profile: SavedServerProfile, quality: AudioQuality?) {
        val probe = synchronized(stateLock) {
            val scope = activeScopeLocked(epoch)?.takeIf { it.partition == profile.partitionKey } ?: return
            if (state.track == null) return
            val replay = quality == null && state.status == PlaybackStatus.COMPLETED
            val queue = if (replay) state.queue.selectItem(checkNotNull(state.queue.currentItem).itemId) else state.queue
            beginPlaybackLocked(
                scope, queue, quality ?: state.requestedQuality,
                playWhenReady = replay || state.playWhenReady,
            )
        }
        runProbe(probe)
    }

    fun pause(expectedSeq: Long? = null) {
        synchronized(stateLock) {
            if (!matchesSequenceLocked(expectedSeq)) return
            val scope = activeScopeLocked() ?: return
            if (!pauseLocked(scope)) return
        }
        notifyListeners()
    }

    private fun pauseLocked(scope: Scope): Boolean {
        if (!state.playWhenReady) return false
        eventSampler.discontinuity()
        state = state.copy(
            status = if (state.status == PlaybackStatus.PLAYING) PlaybackStatus.PAUSED else state.status,
            playWhenReady = false,
        )
        if (engineStarted) engine.pause()
        persistQueueLocked(scope, state.queue)
        flushEffectivePlaysLocked(scope)
        return true
    }

    fun resume(expectedSeq: Long? = null) {
        val probe = synchronized(stateLock) {
            if (!matchesSequenceLocked(expectedSeq)) return
            val scope = activeScopeLocked() ?: return
            val item = state.queue.currentItem ?: return
            when {
                state.status == PlaybackStatus.LOADING -> {
                    state = state.copy(playWhenReady = true)
                    if (engineStarted) engine.resume()
                    null
                }
                state.status == PlaybackStatus.PAUSED && enginePrepared -> {
                    state = state.copy(status = PlaybackStatus.PLAYING, playWhenReady = true)
                    engine.resume()
                    null
                }
                state.status in setOf(PlaybackStatus.PAUSED, PlaybackStatus.COMPLETED, PlaybackStatus.IDLE, PlaybackStatus.ERROR) -> {
                    val queue = if (state.queue.durationMs > 0 && state.queue.positionMs >= state.queue.durationMs) {
                        state.queue.selectItem(item.itemId)
                    } else {
                        state.queue
                    }
                    beginPlaybackLocked(scope, queue, state.requestedQuality)
                }
                else -> return
            }
        }
        if (probe == null) notifyListeners() else launchProbe(probe)
    }

    fun togglePlayPause(expectedSeq: Long? = null) {
        val current = state
        if (expectedSeq != null && current.playbackSeq != expectedSeq) return
        when (current.status) {
            PlaybackStatus.PLAYING -> pause(current.playbackSeq)
            PlaybackStatus.PAUSED, PlaybackStatus.COMPLETED -> resume(current.playbackSeq)
            PlaybackStatus.LOADING -> {
                if (current.playWhenReady) pause(current.playbackSeq) else resume(current.playbackSeq)
            }
            else -> Unit
        }
    }

    fun seekTo(positionMs: Long, expectedSeq: Long? = null) {
        synchronized(stateLock) {
            if (!matchesSequenceLocked(expectedSeq)) return
            val scope = activeScopeLocked() ?: return
            if (state.track == null || state.status == PlaybackStatus.ERROR) return
            eventSampler.discontinuity()
            val target = positionMs.coerceIn(0L, state.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
            state = state.copy(positionMs = target, queue = state.queue.copy(positionMs = target))
            if (engineStarted) engine.seekTo(target)
            persistQueueLocked(scope, state.queue)
        }
        notifyListeners()
    }

    fun setSleepTimer(minutes: Int?, targetEpoch: Long? = null) {
        require(minutes == null || minutes > 0)
        synchronized(stateLock) {
            val scope = activeScopeLocked(targetEpoch) ?: return
            cancelSleepTaskLocked()
            val timer = minutes?.let(::SleepTimer)
            state = state.copy(sleepTimer = timer)
            if (minutes != null) {
                sleepTask = timers.schedule({ expireSleepTimer(scope, timer) }, minutes.toLong(), TimeUnit.MINUTES)
            }
        }
        notifyListeners()
    }

    fun stopAfterCurrentTrack(targetEpoch: Long? = null) {
        synchronized(stateLock) {
            activeScopeLocked(targetEpoch) ?: return
            if (state.queue.currentItem == null) return
            cancelSleepTaskLocked()
            state = state.copy(sleepTimer = SleepTimer(null))
        }
        notifyListeners()
    }

    private fun expireSleepTimer(scope: Scope, timer: SleepTimer?) {
        synchronized(stateLock) {
            if (activeScopeLocked(scope.epoch)?.partition != scope.partition || state.sleepTimer !== timer) return
            state = state.copy(sleepTimer = null)
            sleepTask = null
            pauseLocked(scope)
        }
        notifyListeners()
    }

    private fun cancelSleepTaskLocked() {
        sleepTask?.cancel(false)
        sleepTask = null
    }

    fun stop(expectedSeq: Long? = null) {
        synchronized(stateLock) {
            if (released || !matchesSequenceLocked(expectedSeq)) return
            val scope = activeScopeLocked()
            if (scope != null) {
                persistQueueLocked(scope, state.queue)
                flushEffectivePlaysLocked(scope)
            }
            resetPlaybackLocked(scope = scope, queue = if (scope == null) QueueSnapshot() else state.queue)
        }
        notifyListeners()
    }

    private fun resetPlaybackLocked(
        scope: Scope? = null,
        queue: QueueSnapshot = QueueSnapshot(),
        keepTimer: Boolean = false,
        notice: String? = null,
        reauthRequired: Boolean = false,
    ) {
        eventSampler.discontinuity()
        cancelEffectivePlayRetryLocked()
        playbackScope = scope
        engineStarted = false
        enginePrepared = false
        lastMove = null
        if (!keepTimer) cancelSleepTaskLocked()
        state = PlaybackState(
            playbackSeq = state.playbackSeq + 1,
            partitionKey = scope?.partition,
            networkRoute = state.networkRoute,
            preferences = state.preferences,
            networkAvailable = state.networkAvailable,
            queue = queue,
            sleepTimer = state.sleepTimer.takeIf { keepTimer },
            notice = notice,
            reauthRequired = reauthRequired,
        )
        engine.stop()
        if (scope != null && queue.pendingEffectivePlays.isNotEmpty()) scheduleEffectivePlayRetryLocked(scope)
    }

    fun release() {
        synchronized(stateLock) {
            if (released) return
            activeScopeLocked()?.let {
                persistQueueLocked(it, state.queue)
                flushEffectivePlaysLocked(it)
            }
            released = true
            resetPlaybackLocked()
            engine.release()
            requests.shutdownNow()
            timers.shutdownNow()
        }
        coordinator.removeSessionStopListener(sessionStopListener)
    }

    private fun persistQueueLocked(scope: Scope, queue: QueueSnapshot): Boolean = try {
        coordinator.persistActiveQueue(scope.epoch, scope.profile, queue).also { saved ->
            if (saved) lastCheckpointNanos = System.nanoTime()
        }
    } catch (_: IOException) {
        logger.warn(event = "playback.queue_write_failed", partitionTag = scope.partition.shortTag)
        false
    }

    /** 先在队列快照固化原始事件，再移交给当前账号的持久待报记录。 */
    private fun flushEffectivePlaysLocked(scope: Scope) {
        val queue = state.queue
        if (queue.pendingEffectivePlays.isEmpty()) {
            cancelEffectivePlayRetryLocked()
            return
        }
        if (!persistQueueLocked(scope, queue)) {
            scheduleEffectivePlayRetryLocked(scope)
            return
        }
        val remaining = queue.pendingEffectivePlays.filterNot { event ->
            try {
                onEffectivePlay(scope.epoch, scope.profile, event)
            } catch (_: IOException) {
                logger.warn(event = "playback.effective_play_write_failed", partitionTag = scope.partition.shortTag)
                false
            }
        }
        if (remaining != queue.pendingEffectivePlays) {
            val next = queue.copy(pendingEffectivePlays = remaining)
            state = state.copy(queue = next)
            persistQueueLocked(scope, next)
        }
        if (remaining.isEmpty()) cancelEffectivePlayRetryLocked() else scheduleEffectivePlayRetryLocked(scope)
    }

    private fun scheduleEffectivePlayRetryLocked(scope: Scope) {
        if (released || effectivePlayRetryTask != null) return
        val seq = ++effectivePlayRetrySeq
        effectivePlayRetryTask = timers.schedule({
            synchronized(stateLock) {
                if (seq != effectivePlayRetrySeq) return@synchronized
                effectivePlayRetryTask = null
                if (activeScopeLocked(scope.epoch)?.partition == scope.partition) flushEffectivePlaysLocked(scope)
            }
        }, 2L, TimeUnit.SECONDS)
    }

    private fun cancelEffectivePlayRetryLocked() {
        effectivePlayRetrySeq++
        effectivePlayRetryTask?.cancel(false)
        effectivePlayRetryTask = null
    }

    private fun startEngine(
        seq: Long,
        epoch: Long,
        profile: SavedServerProfile,
        track: PlaybackTrack,
        requestedQuality: AudioQuality,
        meta: AudioStreamMeta,
        isPassthrough: Boolean,
        notice: String?,
        confirmation: FallbackConfirmation? = null,
        localAudio: LocalAudio? = null,
    ) {
        val scope = Scope(epoch, profile)
        synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, epoch, scope.partition) || state.pendingFallback !== confirmation) return
            state = state.copy(
                status = PlaybackStatus.LOADING,
                requestedQuality = requestedQuality,
                actualQuality = meta.actualQuality,
                isPassthrough = isPassthrough,
                contentType = meta.contentType,
                contentLengthBytes = meta.contentLength,
                pendingFallback = null,
                errorDetail = null,
                notice = notice,
                isLocal = localAudio != null,
                reauthRequired = localAudio != null && !profile.health.allowsProtectedNetwork,
            )
        }
        notifyListeners()

        synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, epoch, scope.partition)) return
            engineStarted = true
            engine.prepareAndPlay(
                source = PlayableAudioSource(
                    playbackSeq = seq,
                    sessionEpoch = epoch,
                    profile = profile,
                    track = track,
                    requestedQuality = requestedQuality,
                    actualQuality = meta.actualQuality,
                    contentType = meta.contentType,
                    contentLength = meta.contentLength,
                    etag = meta.etag,
                    acceptsRanges = meta.acceptsRanges,
                    startPositionMs = state.positionMs,
                    playWhenReady = state.playWhenReady,
                    localAudio = localAudio,
                ),
                onPrepared = { onEnginePrepared(seq, scope, it) },
                onProgress = { position, duration -> onEngineProgress(seq, scope, position, duration) },
                onCompleted = { onEngineCompleted(seq, scope) },
                onError = { reportFailure(seq, scope, it, fromEngine = true) },
            )
        }
    }

    private fun onEnginePrepared(seq: Long, scope: Scope, durationMs: Long) {
        synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, scope.epoch, scope.partition) || !engineStarted ||
                state.status != PlaybackStatus.LOADING) return
            enginePrepared = true
            val duration = durationMs.coerceAtLeast(0L)
            val position = state.positionMs.coerceAtMost(duration.takeIf { it > 0L } ?: Long.MAX_VALUE)
            state = state.copy(
                status = if (state.playWhenReady) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED,
                positionMs = position,
                durationMs = duration,
                queue = state.queue.copy(positionMs = position, durationMs = duration),
            )
        }
        notifyListeners()
    }

    private fun onEngineProgress(seq: Long, scope: Scope, positionMs: Long, durationMs: Long) {
        synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, scope.epoch, scope.partition) || state.status != PlaybackStatus.PLAYING) return
            val duration = durationMs.takeIf { it > 0L } ?: state.durationMs
            val position = positionMs.coerceIn(0, duration.takeIf { it > 0L } ?: Long.MAX_VALUE)
            val previousQueue = state.queue
            val queue = eventSampler.observe(
                previousQueue.copy(positionMs = position, durationMs = duration), position, duration,
            )
            state = state.copy(positionMs = position, durationMs = duration, queue = queue)
            if (queue.pendingEffectivePlays.size > previousQueue.pendingEffectivePlays.size) {
                flushEffectivePlaysLocked(scope)
            }
            val now = System.nanoTime()
            if (now - lastCheckpointNanos >= TimeUnit.SECONDS.toNanos(2)) {
                lastCheckpointNanos = now
                timers.execute {
                    synchronized(stateLock) {
                        // 当 UI 已保存更新位置或换曲时，较早的轮询不能覆盖新队列。
                        if (lastCheckpointNanos == now && isPlaybackCurrent(seq, scope.epoch, scope.partition)) {
                            persistQueueLocked(scope, state.queue)
                        }
                    }
                }
            }
        }
        notifyListeners()
    }

    private fun onEngineCompleted(seq: Long, scope: Scope) {
        val probe = synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, scope.epoch, scope.partition) || !engineStarted ||
                state.status !in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)) return
            val duration = state.durationMs
            if (state.status == PlaybackStatus.PLAYING && state.playWhenReady && duration > 0L) {
                state = state.copy(queue = eventSampler.observe(state.queue, duration, duration))
            }
            flushEffectivePlaysLocked(scope)
            eventSampler.discontinuity()
            engineStarted = false
            enginePrepared = false
            val stopAfterCurrent = state.sleepTimer?.let { it.minutes == null } == true
            val next = if (state.playWhenReady && !stopAfterCurrent) state.queue.adjacentItemId(1, autoAdvance = true) { canPlayItem(scope, it) } else null
            val nextQueue = next?.let(state.queue::selectItem)
            if (nextQueue != null && persistQueueLocked(scope, nextQueue)) {
                beginPlaybackLocked(scope, nextQueue)
            } else {
                val end = state.durationMs.takeIf { it > 0L } ?: state.positionMs
                val queue = state.queue.copy(positionMs = end)
                persistQueueLocked(scope, queue)
                state = state.copy(
                    status = if (stopAfterCurrent || !state.playWhenReady) PlaybackStatus.PAUSED else PlaybackStatus.COMPLETED,
                    playWhenReady = false,
                    sleepTimer = state.sleepTimer.takeUnless { stopAfterCurrent },
                    positionMs = end,
                    queue = queue,
                )
                null
            }
        }
        if (probe == null) notifyListeners() else launchProbe(probe)
    }

    private fun ScopedCallResult.Failure.toPlaybackFailure() = PlaybackFailure(
        detail = error.detail,
        reauthRequired = reauthRequired,
        retryable = error is ApiError.Unreachable || (error is ApiError.HttpFailure && error.status == 503),
    )

    private fun reportFailure(seq: Long, scope: Scope, failure: PlaybackFailure, fromEngine: Boolean = false) {
        synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, scope.epoch, scope.partition) || state.status == PlaybackStatus.ERROR ||
                (fromEngine && !engineStarted)) return
            eventSampler.discontinuity()
            engineStarted = false
            enginePrepared = false
            persistQueueLocked(scope, state.queue)
            state = state.copy(
                status = PlaybackStatus.ERROR,
                errorDetail = failure.detail,
                reauthRequired = failure.reauthRequired,
                pendingFallback = null,
            )
            if (failure.retryable && !failure.reauthRequired && state.playWhenReady && attemptsRemaining > 0) {
                attemptsRemaining--
                timers.schedule({ retryTransientFailure(seq, scope) }, 800L, TimeUnit.MILLISECONDS)
            }
        }
        notifyListeners()
    }

    private fun retryTransientFailure(seq: Long, scope: Scope) {
        val probe = synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, scope.epoch, scope.partition) ||
                state.status != PlaybackStatus.ERROR || !state.playWhenReady) return
            beginPlaybackLocked(scope, state.queue, state.requestedQuality, resetAttempts = false)
        }
        launchProbe(probe)
    }

    private fun matchesSequenceLocked(expectedSeq: Long?): Boolean =
        expectedSeq == null || expectedSeq == state.playbackSeq

    private fun isPlaybackCurrent(seq: Long, epoch: Long, partition: PartitionKey): Boolean =
        state.playbackSeq == seq && coordinator.isCurrent(epoch, partition)

    private fun isTranscodeFallbackCode(code: String?): Boolean =
        code == CODE_TRANSCODE_DISABLED || code == CODE_TRANSCODE_BUSY || code == CODE_TRANSCODE_FAILED

    private fun fallbackReasonLabel(code: String?, serverDetail: String): String = when (code) {
        CODE_TRANSCODE_DISABLED -> "当前后台未开启在线转码"
        CODE_TRANSCODE_BUSY -> "后台转码队列正忙"
        CODE_TRANSCODE_FAILED -> "后台转码失败"
        else -> serverDetail.ifBlank { "所选压缩档位暂不可用" }
    }

    private fun updateState(transform: (PlaybackState) -> PlaybackState) {
        synchronized(stateLock) {
            state = transform(state)
        }
        notifyListeners()
    }

    private fun updateStateIfCurrent(
        seq: Long,
        epoch: Long,
        partition: PartitionKey,
        transform: (PlaybackState) -> PlaybackState,
    ) {
        val updated = synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, epoch, partition)) {
                false
            } else {
                state = transform(state)
                true
            }
        }
        if (updated) {
            notifyListeners()
        }
    }

    private fun notifyListeners() {
        val snapshot = state
        for (listener in listeners) {
            try {
                listener.invoke(snapshot)
            } catch (_: Exception) {
                logger.warn(event = "playback.listener_error")
            }
        }
    }

    companion object {
        const val CODE_TRANSCODE_DISABLED = "transcode_disabled"
        const val CODE_TRANSCODE_BUSY = "transcode_busy"
        const val CODE_TRANSCODE_FAILED = "transcode_failed"
    }
}
