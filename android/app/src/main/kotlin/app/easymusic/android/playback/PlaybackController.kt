package app.easymusic.android.playback

import MemberTrack
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionStopReason
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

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
)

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
) {
    val selectedQuality: AudioQuality? get() = actualQuality ?: requestedQuality

    fun actualQualityDisplay(): String? {
        val actual = actualQuality ?: return null
        return if (isPassthrough) "${actual.shortLabel} · 直传" else actual.shortLabel
    }
}

data class PlaybackFailure(val detail: String, val reauthRequired: Boolean = false)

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
) {
    private val stateLock = Any()
    private var playbackEpoch: Long? = null
    private var released = false
    private val listeners = CopyOnWriteArrayList<(PlaybackState) -> Unit>()

    @Volatile
    private var state: PlaybackState = PlaybackState(
        preferences = preferenceStore.load(),
    )

    private val sessionStopListener: (PartitionKey, SessionStopReason) -> Unit = { partition, reason ->
        val stopped = synchronized(stateLock) {
            if (state.partitionKey != partition || playbackEpoch?.let { coordinator.isCurrent(it, partition) } == true) {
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

    fun updateQualityPreferences(prefs: QualityPreferences) {
        preferenceStore.save(prefs)
        updateState { it.copy(preferences = prefs) }
    }

    /**
     * 播放指定曲目：重建当前分区队列，探测实际音质并处理超预算回退确认。
     * 注意：该方法会执行网络探测，应在后台 I/O 线程调用。
     */
    fun playTrack(
        epoch: Long,
        profile: SavedServerProfile,
        track: PlaybackTrack,
        queueTracks: List<PlaybackTrack> = listOf(track),
        startIndex: Int = 0,
        overrideQuality: AudioQuality? = null,
    ) {
        val effectiveTracks = queueTracks.ifEmpty { listOf(track) }
        val queue = QueueSnapshot(
            items = effectiveTracks.map { QueueItem(UUID.randomUUID().toString(), it.trackId, it.title, it.artist) },
            currentIndex = startIndex.coerceIn(0, effectiveTracks.lastIndex),
        )
        val request = synchronized(stateLock) {
            if (released) return
            coordinator.saveActiveQueue(epoch, profile, queue) ?: return
            beginPlaybackLocked(epoch, profile, track, overrideQuality) ?: return
        }
        probePlayback(epoch, profile, track, request)
    }

    private fun beginPlaybackLocked(
        epoch: Long,
        profile: SavedServerProfile,
        track: PlaybackTrack,
        overrideQuality: AudioQuality?,
    ): PlaybackState? {
        if (released || !coordinator.isCurrent(epoch, profile.partitionKey)) return null
        engine.stop()
        playbackEpoch = epoch
        state = PlaybackState(
            playbackSeq = state.playbackSeq + 1,
            partitionKey = profile.partitionKey,
            track = track,
            status = PlaybackStatus.LOADING,
            networkRoute = state.networkRoute,
            preferences = state.preferences,
            requestedQuality = overrideQuality ?: state.preferences.preferredFor(state.networkRoute),
        )
        return state
    }

    private fun probePlayback(epoch: Long, profile: SavedServerProfile, track: PlaybackTrack, request: PlaybackState) {
        val seq = request.playbackSeq
        val requested = checkNotNull(request.requestedQuality)
        notifyListeners()
        if (!isPlaybackCurrent(seq, epoch, profile.partitionKey)) return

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
                            updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                                cur.copy(
                                    status = PlaybackStatus.ERROR,
                                    errorDetail = originalProbe.error.detail,
                                    reauthRequired = originalProbe.reauthRequired,
                                    pendingFallback = null,
                                )
                            }
                        }
                    }
                } else {
                    updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                        cur.copy(
                            status = PlaybackStatus.ERROR,
                            errorDetail = err.detail,
                            reauthRequired = probeResult.reauthRequired,
                            pendingFallback = null,
                        )
                    }
                }
            }
        }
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
            resetPlaybackLocked(notice = "已取消超预算回退，播放保持停止")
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
        val request = synchronized(stateLock) {
            val track = state.track ?: return
            if (state.partitionKey != profile.partitionKey || playbackEpoch != epoch) return
            beginPlaybackLocked(epoch, profile, track, quality ?: state.requestedQuality) ?: return
        }
        probePlayback(epoch, profile, checkNotNull(request.track), request)
    }

    fun pause() {
        synchronized(stateLock) {
            if (state.status != PlaybackStatus.PLAYING) return
            state = state.copy(status = PlaybackStatus.PAUSED)
            engine.pause()
        }
        notifyListeners()
    }

    fun resume() {
        synchronized(stateLock) {
            if (state.status != PlaybackStatus.PAUSED) return
            state = state.copy(status = PlaybackStatus.PLAYING)
            engine.resume()
        }
        notifyListeners()
    }

    fun togglePlayPause() {
        when (state.status) {
            PlaybackStatus.PLAYING -> pause()
            PlaybackStatus.PAUSED -> resume()
            else -> Unit
        }
    }

    fun seekTo(positionMs: Long) {
        synchronized(stateLock) {
            if (state.status !in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED, PlaybackStatus.COMPLETED)) return
            val target = positionMs.coerceIn(0L, state.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
            state = state.copy(positionMs = target)
            engine.seekTo(target)
        }
        notifyListeners()
    }

    fun stop() {
        synchronized(stateLock) { resetPlaybackLocked() }
        notifyListeners()
    }

    private fun resetPlaybackLocked(notice: String? = null, reauthRequired: Boolean = false) {
        engine.stop()
        playbackEpoch = null
        state = PlaybackState(
            playbackSeq = state.playbackSeq + 1,
            networkRoute = state.networkRoute,
            preferences = state.preferences,
            notice = notice,
            reauthRequired = reauthRequired,
        )
    }

    fun release() {
        synchronized(stateLock) {
            if (released) return
            released = true
            resetPlaybackLocked()
            engine.release()
        }
        coordinator.removeSessionStopListener(sessionStopListener)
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
    ) {
        val source = PlayableAudioSource(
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
        )
        synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, epoch, profile.partitionKey) ||
                state.pendingFallback !== confirmation) return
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
            )
        }
        notifyListeners()

        synchronized(stateLock) {
            if (!isPlaybackCurrent(seq, epoch, profile.partitionKey)) return
            engine.prepareAndPlay(
                source = source,
                onPrepared = { durationMs ->
                    updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                        cur.copy(
                            status = PlaybackStatus.PLAYING,
                            durationMs = durationMs.coerceAtLeast(0L),
                            errorDetail = null,
                        )
                    }
                },
                onProgress = { posMs, durMs ->
                    updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                        cur.copy(
                            positionMs = posMs.coerceAtLeast(0L),
                            durationMs = if (durMs > 0L) durMs else cur.durationMs,
                        )
                    }
                },
                onCompleted = {
                    updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                        cur.copy(
                            status = PlaybackStatus.COMPLETED,
                            positionMs = cur.durationMs,
                        )
                    }
                },
                onError = { failure ->
                    updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                        cur.copy(
                            status = PlaybackStatus.ERROR,
                            errorDetail = failure.detail,
                            reauthRequired = failure.reauthRequired,
                        )
                    }
                },
            )
        }
    }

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
