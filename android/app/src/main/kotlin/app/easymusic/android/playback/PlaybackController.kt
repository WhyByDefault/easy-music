package app.easymusic.android.playback

import MemberTrack
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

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
    fun actualQualityDisplay(): String? {
        val actual = actualQuality ?: return null
        return if (isPassthrough) "${actual.shortLabel} · 直传" else actual.shortLabel
    }
}

interface AudioPlayerEngine {
    fun prepareAndPlay(
        source: PlayableAudioSource,
        onPrepared: (durationMs: Long) -> Unit,
        onProgress: (positionMs: Long, durationMs: Long) -> Unit,
        onCompleted: () -> Unit,
        onError: (detail: String) -> Unit,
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
    private val seqCounter = AtomicLong(0L)
    private val listeners = CopyOnWriteArrayList<(PlaybackState) -> Unit>()

    @Volatile
    private var state: PlaybackState = PlaybackState(
        preferences = preferenceStore.load(),
    )

    init {
        coordinator.addSessionStopListener { _, _ ->
            stopForSessionChange()
        }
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
        if (!coordinator.isCurrent(epoch, profile.partitionKey)) {
            return
        }
        val seq = seqCounter.incrementAndGet()
        engine.stop()

        val requested = synchronized(stateLock) {
            val chosen = overrideQuality ?: state.preferences.preferredFor(state.networkRoute)
            state = state.copy(
                playbackSeq = seq,
                partitionKey = profile.partitionKey,
                track = track,
                status = PlaybackStatus.LOADING,
                requestedQuality = chosen,
                actualQuality = null,
                isPassthrough = false,
                contentType = null,
                contentLengthBytes = -1L,
                positionMs = 0L,
                durationMs = 0L,
                pendingFallback = null,
                errorDetail = null,
                reauthRequired = false,
                notice = null,
            )
            chosen
        }
        notifyListeners()

        // 规格：「播放」重建队列并从选中曲目开始
        val effectiveTracks = if (queueTracks.isEmpty()) listOf(track) else queueTracks
        val safeIdx = startIndex.coerceIn(0, effectiveTracks.lastIndex)
        val queueItems = effectiveTracks.map { item ->
            QueueItem(
                itemId = UUID.randomUUID().toString(),
                trackId = item.trackId,
                title = item.title,
                artist = item.artist,
            )
        }
        if (coordinator.isCurrent(epoch, profile.partitionKey) && seqCounter.get() == seq) {
            coordinator.saveActiveQueue(QueueSnapshot(items = queueItems, currentIndex = safeIdx))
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
                val passthrough = requested != AudioQuality.ORIGINAL && meta.actualQuality == AudioQuality.ORIGINAL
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
                                val confirmation = FallbackConfirmation(
                                    playbackSeq = seq,
                                    sessionEpoch = epoch,
                                    profile = profile,
                                    track = track,
                                    requestedQuality = requested,
                                    fallbackQuality = fallbackQuality,
                                    reasonCode = code ?: "transcode_unavailable",
                                    reasonDetail = fallbackReasonLabel(code, err.detail),
                                    fallbackContentType = origMeta.contentType,
                                    fallbackBytes = origMeta.contentLength,
                                    fallbackEtag = origMeta.etag,
                                    fallbackAcceptsRanges = origMeta.acceptsRanges,
                                )
                                updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                                    cur.copy(
                                        status = PlaybackStatus.AWAITING_FALLBACK_CONFIRM,
                                        pendingFallback = confirmation,
                                        errorDetail = null,
                                        notice = null,
                                    )
                                }
                                logger.info(
                                    event = "playback.fallback_confirm_required",
                                    partitionTag = profile.partitionKey.shortTag,
                                    errorCode = code,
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

    /**
     * 用户显式确认超预算回退后，以原音启动播放。
     */
    fun confirmFallback() {
        val pending = synchronized(stateLock) { state.pendingFallback } ?: return
        if (!isPlaybackCurrent(pending.playbackSeq, pending.sessionEpoch, pending.profile.partitionKey)) {
            return
        }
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
        )
    }

    /**
     * 用户取消超预算回退：保持停止状态，不消耗额外流量。
     */
    fun cancelFallback() {
        val current = state
        val pending = current.pendingFallback ?: return
        if (seqCounter.get() != pending.playbackSeq) return
        seqCounter.incrementAndGet()
        engine.stop()
        updateState { cur ->
            cur.copy(
                status = PlaybackStatus.IDLE,
                pendingFallback = null,
                errorDetail = null,
                notice = "已取消超预算回退，播放保持停止",
            )
        }
    }

    /**
     * 为当前曲目切换本次播放音质（递增 playbackSeq，旧响应自动丢弃）。
     */
    fun switchQualityForCurrentTrack(
        epoch: Long,
        profile: SavedServerProfile,
        newQuality: AudioQuality,
    ) {
        val currentTrack = synchronized(stateLock) { state.track } ?: return
        playTrack(
            epoch = epoch,
            profile = profile,
            track = currentTrack,
            queueTracks = listOf(currentTrack),
            startIndex = 0,
            overrideQuality = newQuality,
        )
    }

    fun pause() {
        val shouldPause = synchronized(stateLock) {
            if (state.status == PlaybackStatus.PLAYING) {
                state = state.copy(status = PlaybackStatus.PAUSED)
                true
            } else {
                false
            }
        }
        if (shouldPause) {
            engine.pause()
            notifyListeners()
        }
    }

    fun resume() {
        val shouldResume = synchronized(stateLock) {
            if (state.status == PlaybackStatus.PAUSED) {
                state = state.copy(status = PlaybackStatus.PLAYING)
                true
            } else {
                false
            }
        }
        if (shouldResume) {
            engine.resume()
            notifyListeners()
        }
    }

    fun togglePlayPause() {
        when (state.status) {
            PlaybackStatus.PLAYING -> pause()
            PlaybackStatus.PAUSED -> resume()
            else -> Unit
        }
    }

    fun seekTo(positionMs: Long) {
        val clamped = synchronized(stateLock) {
            val dur = state.durationMs
            val target = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            if (state.status == PlaybackStatus.PLAYING || state.status == PlaybackStatus.PAUSED || state.status == PlaybackStatus.COMPLETED) {
                state = state.copy(positionMs = target)
                target
            } else {
                null
            }
        } ?: return
        engine.seekTo(clamped)
        notifyListeners()
    }

    fun stop() {
        seqCounter.incrementAndGet()
        engine.stop()
        updateState { cur ->
            cur.copy(
                playbackSeq = seqCounter.get(),
                status = PlaybackStatus.IDLE,
                positionMs = 0L,
                pendingFallback = null,
                errorDetail = null,
            )
        }
    }

    fun stopForSessionChange() {
        seqCounter.incrementAndGet()
        engine.stop()
        updateState { cur ->
            PlaybackState(
                playbackSeq = seqCounter.get(),
                networkRoute = cur.networkRoute,
                preferences = cur.preferences,
            )
        }
    }

    fun release() {
        seqCounter.incrementAndGet()
        engine.release()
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
        updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
            cur.copy(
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
            onError = { detail ->
                updateStateIfCurrent(seq, epoch, profile.partitionKey) { cur ->
                    cur.copy(
                        status = PlaybackStatus.ERROR,
                        errorDetail = detail,
                    )
                }
            },
        )
    }

    private fun isPlaybackCurrent(seq: Long, epoch: Long, partition: PartitionKey): Boolean =
        seqCounter.get() == seq && coordinator.isCurrent(epoch, partition)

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
