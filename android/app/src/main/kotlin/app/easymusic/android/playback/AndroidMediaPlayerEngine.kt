package app.easymusic.android.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 基于 Android 平台 MediaPlayer + MediaDataSource 的真实音频播放引擎：
 * - 支持服务端 Accept-Ranges: bytes 的按块随机读取与拖动定位（携带 Bearer + If-Range ETag，支持 401 自动续期）；
 * - 当兼容后台未启用 Range 时自动回落至当前账号隔离分区 cache 目录下的临时文件播放；
 * - 严格按 generation 隔离并发切换与停止，绝不让旧曲目回调污染新播放。
 */
class AndroidMediaPlayerEngine(
    private val coordinator: SessionCoordinator,
    private val streamApiClient: AudioStreamApiClient,
    private val logger: SanitizedLogger = SanitizedLogger(),
) : AudioPlayerEngine {

    private val playerLock = Any()
    private val generation = AtomicLong(0L)
    private val prepareExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "easymusic-audio-prepare").apply { isDaemon = true }
    }
    private val progressExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "easymusic-audio-progress").apply { isDaemon = true }
    }

    private var mediaPlayer: MediaPlayer? = null
    private var activeDataSource: RangeHttpMediaDataSource? = null
    private var activeTempFile: File? = null
    private var progressTask: ScheduledFuture<*>? = null

    override fun prepareAndPlay(
        source: PlayableAudioSource,
        onPrepared: (durationMs: Long) -> Unit,
        onProgress: (positionMs: Long, durationMs: Long) -> Unit,
        onCompleted: () -> Unit,
        onError: (detail: String) -> Unit,
    ) {
        val gen = generation.incrementAndGet()
        releasePlayerInternal()

        prepareExecutor.execute {
            if (generation.get() != gen) return@execute

            val isCancelled = {
                generation.get() != gen || !coordinator.isCurrent(source.sessionEpoch, source.profile.partitionKey)
            }

            try {
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                }

                var dataSource: RangeHttpMediaDataSource? = null
                var tempFile: File? = null

                if (source.acceptsRanges && source.contentLength > 0L) {
                    val ds = RangeHttpMediaDataSource(
                        coordinator = coordinator,
                        streamApiClient = streamApiClient,
                        source = source,
                        isCancelled = isCancelled,
                    )
                    dataSource = ds
                    player.setDataSource(ds)
                } else {
                    val cacheDir = coordinator.partitionStorage.cacheDir(source.profile.partitionKey)
                    val dest = File(cacheDir, "stream_${gen}_${source.track.trackId.take(12)}.tmp")
                    val dl = coordinator.executeProtected(source.sessionEpoch, source.profile) { token ->
                        streamApiClient.downloadAudioToFile(
                            address = source.profile.address,
                            cleartextConfirmedOrigin = source.profile.cleartextConfirmedOrigin,
                            accessToken = token,
                            trackId = source.track.trackId,
                            quality = source.actualQuality,
                            destinationFile = dest,
                            isCancelled = isCancelled,
                        )
                    }
                    if (isCancelled()) {
                        dest.delete()
                        player.release()
                        return@execute
                    }
                    when (dl) {
                        is ScopedCallResult.StaleDiscarded -> {
                            dest.delete()
                            player.release()
                            return@execute
                        }
                        is ScopedCallResult.Failure -> {
                            dest.delete()
                            player.release()
                            onError(dl.error.detail)
                            return@execute
                        }
                        is ScopedCallResult.Success -> {
                            tempFile = dest
                            FileInputStream(dest).use { fis ->
                                player.setDataSource(fis.fd)
                            }
                        }
                    }
                }

                if (isCancelled()) {
                    dataSource?.close()
                    tempFile?.delete()
                    player.release()
                    return@execute
                }

                player.setOnCompletionListener {
                    if (generation.get() != gen) return@setOnCompletionListener
                    stopProgressPolling()
                    onCompleted()
                }
                player.setOnErrorListener { _, what, extra ->
                    if (generation.get() != gen) return@setOnErrorListener true
                    stopProgressPolling()
                    logger.warn(event = "audio.mediaplayer.error", errorCode = "mp_${what}_${extra}")
                    onError("音频解码或播放中断（错误码 $what/$extra），请重试")
                    true
                }

                // 在后台工作线程同步 prepare，避免阻塞主线程同时确保可控取消
                player.prepare()
                if (isCancelled()) {
                    dataSource?.close()
                    tempFile?.delete()
                    player.release()
                    return@execute
                }

                val durationMs = player.duration.coerceAtLeast(0).toLong()
                synchronized(playerLock) {
                    if (generation.get() != gen) {
                        dataSource?.close()
                        tempFile?.delete()
                        player.release()
                        return@execute
                    }
                    mediaPlayer = player
                    activeDataSource = dataSource
                    activeTempFile = tempFile
                    player.start()
                }
                onPrepared(durationMs)
                startProgressPolling(gen, onProgress)
            } catch (error: Exception) {
                if (generation.get() != gen) return@execute
                logger.warn(event = "audio.mediaplayer.prepare_failed", errorCode = error.javaClass.simpleName)
                onError("音频准备失败，请检查网络连接或重试")
            }
        }
    }

    override fun pause() {
        synchronized(playerLock) {
            val p = mediaPlayer ?: return
            try {
                if (p.isPlaying) {
                    p.pause()
                }
            } catch (_: IllegalStateException) {
                // 忽略已释放态
            }
        }
        stopProgressPolling()
    }

    override fun resume() {
        val gen = generation.get()
        val resumed = synchronized(playerLock) {
            val p = mediaPlayer ?: return
            try {
                if (!p.isPlaying) {
                    p.start()
                    true
                } else {
                    false
                }
            } catch (_: IllegalStateException) {
                false
            }
        }
        if (resumed) {
            // 进度轮询已由现有回调负责或在下方恢复；若上次暂停停掉了轮询，此处通过最后记录的回调恢复
            lastProgressCallback?.let { cb -> startProgressPolling(gen, cb) }
        }
    }

    override fun seekTo(positionMs: Long) {
        synchronized(playerLock) {
            val p = mediaPlayer ?: return
            try {
                p.seekTo(positionMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
            } catch (_: IllegalStateException) {
                // 忽略非法态
            }
        }
    }

    override fun stop() {
        generation.incrementAndGet()
        releasePlayerInternal()
    }

    override fun release() {
        generation.incrementAndGet()
        releasePlayerInternal()
        prepareExecutor.shutdownNow()
        progressExecutor.shutdownNow()
    }

    @Volatile
    private var lastProgressCallback: ((Long, Long) -> Unit)? = null

    private fun startProgressPolling(gen: Long, onProgress: (Long, Long) -> Unit) {
        lastProgressCallback = onProgress
        stopProgressPolling()
        progressTask = progressExecutor.scheduleAtFixedRate(
            {
                if (generation.get() != gen) return@scheduleAtFixedRate
                val snapshot = synchronized(playerLock) {
                    val p = mediaPlayer ?: return@synchronized null
                    try {
                        if (!p.isPlaying) null else p.currentPosition.coerceAtLeast(0).toLong() to p.duration.coerceAtLeast(0).toLong()
                    } catch (_: IllegalStateException) {
                        null
                    }
                }
                if (snapshot != null && generation.get() == gen) {
                    onProgress(snapshot.first, snapshot.second)
                }
            },
            200L,
            250L,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun stopProgressPolling() {
        progressTask?.cancel(false)
        progressTask = null
    }

    private fun releasePlayerInternal() {
        stopProgressPolling()
        val playerToRelease: MediaPlayer?
        val dsToClose: RangeHttpMediaDataSource?
        val fileToDelete: File?
        synchronized(playerLock) {
            playerToRelease = mediaPlayer
            dsToClose = activeDataSource
            fileToDelete = activeTempFile
            mediaPlayer = null
            activeDataSource = null
            activeTempFile = null
        }
        try {
            dsToClose?.close()
        } catch (_: Exception) {
        }
        try {
            playerToRelease?.reset()
        } catch (_: Exception) {
        }
        try {
            playerToRelease?.release()
        } catch (_: Exception) {
        }
        try {
            fileToDelete?.delete()
        } catch (_: Exception) {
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

    @Volatile
    private var currentEtag: String? = source.etag

    @Volatile
    private var totalSize: Long = source.contentLength

    override fun getSize(): Long = totalSize

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed.get() || isCancelled()) return -1
        if (size <= 0) return 0
        val len = totalSize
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
        synchronized(cacheLock) {
            blockCache[blockIndex]?.let { return it }
        }
        if (closed.get() || isCancelled()) return null

        val knownLen = totalSize
        val blockEnd = if (knownLen > 0L) {
            minOf(blockStart + BLOCK_SIZE - 1L, knownLen - 1L)
        } else {
            blockStart + BLOCK_SIZE - 1L
        }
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
                ifRangeEtag = currentEtag,
            )
        }

        if (closed.get() || isCancelled()) return null
        return when (res) {
            is ScopedCallResult.Success -> {
                val chunk = res.value
                if (!chunk.etag.isNullOrBlank() && chunk.etag != currentEtag) {
                    currentEtag = chunk.etag
                    synchronized(cacheLock) { blockCache.clear() }
                }
                if (chunk.totalLength > 0L) {
                    totalSize = chunk.totalLength
                }
                val blockBytes = if (chunk.statusCode == 206) {
                    chunk.bytes
                } else {
                    // If-Range 不匹配时服务端回落 200 完整字节，截取当前所需块
                    val from = blockStart.toInt().coerceIn(0, chunk.bytes.size)
                    val to = (blockEnd + 1L).toInt().coerceIn(from, chunk.bytes.size)
                    chunk.bytes.copyOfRange(from, to)
                }
                synchronized(cacheLock) {
                    if (!closed.get()) {
                        blockCache[blockIndex] = blockBytes
                    }
                }
                blockBytes
            }
            is ScopedCallResult.StaleDiscarded -> null
            is ScopedCallResult.Failure -> throw IOException(res.error.detail)
        }
    }

    private companion object {
        const val BLOCK_SIZE = 128 * 1024L
        const val MAX_CACHED_BLOCKS = 4
    }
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
