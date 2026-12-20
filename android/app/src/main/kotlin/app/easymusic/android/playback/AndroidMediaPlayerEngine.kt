package app.easymusic.android.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.HandlerThread
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 基于 Android 平台 MediaPlayer + MediaDataSource 的真实音频播放引擎：
 * - 支持服务端 Accept-Ranges: bytes 的按块随机读取与拖动定位（携带 Bearer + If-Range ETag，支持 401 自动续期）；
 * - 当兼容后台未启用 Range 时自动回落至当前账号隔离分区 cache 目录下的临时文件播放；
 * - 切换与停止立即撤销旧工作线程的播放资格，由工作线程自己释放资源。
 */
class AndroidMediaPlayerEngine(
    private val coordinator: SessionCoordinator,
    private val streamApiClient: AudioStreamApiClient,
    private val logger: SanitizedLogger = SanitizedLogger(),
) : AudioPlayerEngine {

    private var active: PlaybackWorker? = null
    private var released = false

    @Synchronized
    override fun prepareAndPlay(
        source: PlayableAudioSource,
        onPrepared: (durationMs: Long) -> Unit,
        onProgress: (positionMs: Long, durationMs: Long) -> Unit,
        onCompleted: () -> Unit,
        onError: (PlaybackFailure) -> Unit,
    ) {
        if (released) return
        active?.cancel()
        active = PlaybackWorker(source, onPrepared, onProgress, onCompleted, onError)
    }

    @Synchronized
    override fun pause() {
        active?.pause()
    }

    @Synchronized
    override fun resume() {
        active?.resume()
    }

    @Synchronized
    override fun seekTo(positionMs: Long) {
        active?.seekTo(positionMs)
    }

    @Synchronized
    override fun stop() {
        active?.cancel()
        active = null
    }

    @Synchronized
    override fun release() {
        released = true
        stop()
    }

    // 每次播放独立持有播放器及线程，旧请求的网络超时不会阻塞新曲目的准备。
    private inner class PlaybackWorker(
        private val source: PlayableAudioSource,
        private val onPrepared: (Long) -> Unit,
        private val onProgress: (Long, Long) -> Unit,
        private val onCompleted: () -> Unit,
        private val onError: (PlaybackFailure) -> Unit,
    ) {
        private val cancelled = AtomicBoolean(false)
        private val thread = HandlerThread("easymusic-audio").apply {
            isDaemon = true
            start()
        }
        private val handler = Handler(thread.looper)

        private var player: MediaPlayer? = null
        private var dataSource: RangeHttpMediaDataSource? = null
        private var tempFile: File? = null
        private var prepared = false
        private var playWhenReady = source.playWhenReady
        private var initialPositionMs = source.startPositionMs
        private val pollProgress = object : Runnable {
            override fun run() {
                withPlayer { current ->
                    if (current.isPlaying) {
                        onProgress(current.currentPosition.toLong(), current.duration.toLong())
                        handler.postDelayed(this, 250L)
                    }
                }
            }
        }

        init {
            handler.post { prepare() }
        }

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) handler.post { close() }
        }

        fun pause() {
            handler.post {
                playWhenReady = false
                handler.removeCallbacks(pollProgress)
                if (prepared) withPlayer { if (it.isPlaying) it.pause() }
            }
        }

        fun resume() {
            handler.post {
                playWhenReady = true
                if (prepared) withPlayer {
                    it.start()
                    startPolling()
                }
            }
        }

        fun seekTo(positionMs: Long) {
            handler.post {
                initialPositionMs = positionMs
                if (prepared) withPlayer { it.seekTo(positionMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()) }
            }
        }

        private fun isCancelled(): Boolean =
            cancelled.get() || !coordinator.isCurrent(source.sessionEpoch, source.profile.partitionKey)

        private fun prepare() {
            if (isCancelled()) {
                close()
                return
            }
            try {
                if (!source.acceptsRanges || source.contentLength <= 0L) {
                    val cacheDir = coordinator.partitionStorage.cacheDir(source.profile.partitionKey)
                    cacheDir.mkdirs()
                    val dest = File.createTempFile("stream_", ".tmp", cacheDir)
                    tempFile = dest
                    downloadPlaybackFile(coordinator, streamApiClient, source, dest, ::isCancelled)
                }
                if (isCancelled()) {
                    close()
                    return
                }

                val current = MediaPlayer()
                player = current
                current.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                val dest = tempFile
                if (dest != null) {
                    FileInputStream(dest).use { current.setDataSource(it.fd) }
                } else {
                    val rangeSource = RangeHttpMediaDataSource(coordinator, streamApiClient, source, ::isCancelled)
                    dataSource = rangeSource
                    current.setDataSource(rangeSource)
                }
                current.setOnPreparedListener {
                    withPlayer { ready ->
                        if (initialPositionMs > 0L) {
                            seekBeforePreparation(ready)
                        } else {
                            completePreparation(ready)
                        }
                    }
                }
                current.setOnCompletionListener {
                    handler.removeCallbacks(pollProgress)
                    if (!isCancelled()) onCompleted()
                }
                current.setOnErrorListener { _, what, extra ->
                    logger.warn(event = "audio.mediaplayer.error", errorCode = "mp_${what}_${extra}")
                    fail(dataSource?.failure ?: PlaybackFailure("音频解码或播放中断（错误码 $what/$extra），请重试"))
                    true
                }
                current.prepareAsync()
            } catch (error: PlaybackReadException) {
                fail(error.playbackFailure)
            } catch (error: Exception) {
                logger.warn(event = "audio.mediaplayer.prepare_failed", errorCode = error.javaClass.simpleName)
                fail(dataSource?.failure ?: PlaybackFailure("音频准备失败，请检查网络连接或重试"))
            }
        }

        private fun seekBeforePreparation(current: MediaPlayer) {
            val target = initialPositionMs
            current.setOnSeekCompleteListener {
                withPlayer { ready ->
                    if (initialPositionMs != target) {
                        seekBeforePreparation(ready)
                    } else {
                        ready.setOnSeekCompleteListener(null)
                        completePreparation(ready)
                    }
                }
            }
            current.seekTo(target.coerceAtLeast(0L), MediaPlayer.SEEK_CLOSEST)
        }

        private fun completePreparation(current: MediaPlayer) {
            if (isCancelled()) return
            prepared = true
            if (playWhenReady) {
                current.start()
                startPolling()
            }
            onPrepared(current.duration.coerceAtLeast(0).toLong())
        }

        private fun withPlayer(action: (MediaPlayer) -> Unit) {
            val current = player ?: return
            if (isCancelled()) return
            try {
                action(current)
            } catch (_: IllegalStateException) {
                fail(dataSource?.failure ?: PlaybackFailure("音频播放中断，请重试"))
            }
        }

        private fun startPolling() {
            handler.removeCallbacks(pollProgress)
            if (!isCancelled()) handler.postDelayed(pollProgress, 200L)
        }

        private fun fail(failure: PlaybackFailure) {
            val report = !isCancelled()
            close()
            if (report) onError(failure)
        }

        private fun close() {
            handler.removeCallbacksAndMessages(null)
            runCatching { dataSource?.close() }
            runCatching { player?.release() }
            runCatching { tempFile?.delete() }
            player = null
            dataSource = null
            tempFile = null
            thread.quitSafely()
        }
    }
}

/**
 * 基于 HTTP Range 的受保护 MediaDataSource：
 * - 带有限容量块缓存（最多 4 块 × 128 KB），减少高频小读导致的连接开销；
 * - 每次块读取经 SessionCoordinator.executeProtected 携带 Bearer 与 If-Range ETag，支持 401 自动续期与切后台即时中止。
 */
internal class RangeHttpMediaDataSource(
    private val coordinator: SessionCoordinator,
    private val streamApiClient: AudioStreamApiClient,
    private val source: PlayableAudioSource,
    private val isCancelled: () -> Boolean,
) : MediaDataSource() {

    private val closed = AtomicBoolean(false)
    private val cacheLock = Any()
    private val blockCache = object : LinkedHashMap<Long, ByteArray>(MAX_CACHED_BLOCKS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > MAX_CACHED_BLOCKS
    }

    private var currentEtag: String? = source.etag
    private val rangeFailure = AtomicReference<PlaybackFailure>()
    val failure: PlaybackFailure? get() = rangeFailure.get()

    override fun getSize(): Long = source.contentLength

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed.get() || isCancelled()) return -1
        if (size <= 0) return 0
        val len = source.contentLength
        if (len >= 0L && position >= len) return -1

        val blockIndex = position / BLOCK_SIZE
        val blockStart = blockIndex * BLOCK_SIZE
        val block = getOrFetchBlock(blockIndex, blockStart) ?: return -1

        val offsetInBlock = (position - blockStart).toInt()
        if (offsetInBlock < 0 || offsetInBlock >= block.size) {
            return -1
        }
        val toCopy = minOf(size, block.size - offsetInBlock)
        System.arraycopy(block, offsetInBlock, buffer, offset, toCopy)
        return toCopy
    }

    override fun close() {
        closed.set(true)
        synchronized(cacheLock) {
            blockCache.clear()
        }
    }

    private fun getOrFetchBlock(blockIndex: Long, blockStart: Long): ByteArray? {
        val etag = synchronized(cacheLock) {
            blockCache[blockIndex]?.let { return it }
            currentEtag
        }
        if (closed.get() || isCancelled()) return null

        val blockEnd = blockStart + minOf(BLOCK_SIZE, source.contentLength - blockStart) - 1L
        if (blockEnd < blockStart) return null

        val res = coordinator.executeProtected(source.sessionEpoch, source.profile) { token ->
            streamApiClient.readAudioRange(
                address = source.profile.address,
                cleartextConfirmedOrigin = source.profile.cleartextConfirmedOrigin,
                accessToken = token,
                trackId = source.track.trackId,
                quality = source.actualQuality,
                startByte = blockStart,
                endByteInclusive = blockEnd,
                ifRangeEtag = etag,
            )
        }

        if (closed.get() || isCancelled()) return null
        return when (res) {
            is ScopedCallResult.Success -> synchronized(cacheLock) {
                val chunk = res.value
                if ((chunk.totalLength >= 0L && chunk.totalLength != source.contentLength) ||
                    (chunk.actualQuality != null && chunk.actualQuality != source.actualQuality) ||
                    (currentEtag != null && chunk.etag != null && currentEtag != chunk.etag) ||
                    chunk.bytes.size.toLong() != blockEnd - blockStart + 1L) {
                    failRead(PlaybackFailure("音频内容已变更或传输不完整，请重试"))
                }
                if (!closed.get()) {
                    currentEtag = currentEtag ?: chunk.etag
                    blockCache[blockIndex] = chunk.bytes
                }
                chunk.bytes
            }
            is ScopedCallResult.StaleDiscarded -> null
            is ScopedCallResult.Failure -> failRead(res.toPlaybackFailure())
        }
    }

    private fun failRead(failure: PlaybackFailure): Nothing {
        rangeFailure.compareAndSet(null, failure)
        throw PlaybackReadException(failure)
    }

    private companion object {
        const val BLOCK_SIZE = 128 * 1024L
        const val MAX_CACHED_BLOCKS = 4
    }
}

// Media3 会记录异常，界面使用单独保存的故障详情。
internal class PlaybackReadException(val playbackFailure: PlaybackFailure) : IOException("音频读取失败")

/** 后台未提供随机读取时，完整校验临时文件后才供解码。 */
internal fun downloadPlaybackFile(
    coordinator: SessionCoordinator,
    streamApiClient: AudioStreamApiClient,
    source: PlayableAudioSource,
    destinationFile: File,
    isCancelled: () -> Boolean,
) {
    val result = coordinator.executeProtected(source.sessionEpoch, source.profile) { token ->
        streamApiClient.downloadAudioToFile(
            address = source.profile.address,
            cleartextConfirmedOrigin = source.profile.cleartextConfirmedOrigin,
            accessToken = token,
            trackId = source.track.trackId,
            quality = source.actualQuality,
            destinationFile = destinationFile,
            isCancelled = isCancelled,
        )
    }
    if (isCancelled()) throw IOException("音频读取已停止")
    when (result) {
        is ScopedCallResult.StaleDiscarded -> throw IOException("音频读取已停止")
        is ScopedCallResult.Failure -> throw PlaybackReadException(result.toPlaybackFailure())
        is ScopedCallResult.Success -> {
            val meta = result.value
            if (meta.actualQuality != source.actualQuality ||
                meta.contentLength <= 0L || destinationFile.length() != meta.contentLength ||
                (source.contentLength > 0L && source.contentLength != meta.contentLength) ||
                (source.etag != null && meta.etag != null && source.etag != meta.etag)
            ) {
                throw PlaybackReadException(PlaybackFailure("音频版本已变更，请重试"))
            }
        }
    }
}

private fun ScopedCallResult.Failure.toPlaybackFailure(): PlaybackFailure {
    val cause = error
    val temporary = when (cause) {
        is ApiError.Unreachable -> true
        is ApiError.HttpFailure -> cause.status in setOf(502, 503, 504) && cause.code != "invalid_audio_range"
        else -> false
    }
    return PlaybackFailure(cause.detail, reauthRequired, retryable = temporary && !reauthRequired)
}

/**
 * 监听系统网络连接类型（Wi-Fi / 蜂窝网络）以自动套用对应音质偏好。
 */
class AndroidNetworkRouteMonitor(
    context: Context,
    private val onRouteChanged: (NetworkRoute) -> Unit,
) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun currentRoute(): NetworkRoute {
        val manager = cm ?: return NetworkRoute.WIFI
        return try {
            val active = manager.activeNetwork ?: return NetworkRoute.WIFI
            val caps = manager.getNetworkCapabilities(active) ?: return NetworkRoute.WIFI
            classifyCapabilities(caps)
        } catch (_: SecurityException) {
            NetworkRoute.WIFI
        }
    }

    fun start() {
        onRouteChanged(currentRoute())
        val manager = cm ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                onRouteChanged(classifyCapabilities(networkCapabilities))
            }

            override fun onAvailable(network: Network) {
                onRouteChanged(currentRoute())
            }
        }
        try {
            manager.registerDefaultNetworkCallback(cb)
            callback = cb
        } catch (_: Exception) {
            // 无权限或系统不支持时保持当前默认路由
        }
    }

    fun stop() {
        val cb = callback ?: return
        callback = null
        try {
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun classifyCapabilities(caps: NetworkCapabilities): NetworkRoute = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkRoute.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkRoute.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkRoute.CELLULAR
        else -> NetworkRoute.WIFI
    }
}
