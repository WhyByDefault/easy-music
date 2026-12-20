package app.easymusic.android.playback

import android.content.Context
import android.media.MediaDataSource
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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

    fun start(onNetworkChanged: () -> Unit = {}, onAvailabilityChanged: (Boolean) -> Unit = {}) {
        onRouteChanged(currentRoute())
        var defaultNetwork = activeNetwork()
        onAvailabilityChanged(defaultNetwork != null)
        val manager = cm ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (defaultNetwork != network) return
                onRouteChanged(classifyCapabilities(networkCapabilities))
                onAvailabilityChanged(true)
            }

            override fun onAvailable(network: Network) {
                if (defaultNetwork != network) {
                    defaultNetwork = network
                    onNetworkChanged()
                }
            }

            override fun onLost(network: Network) {
                if (defaultNetwork != network) return
                defaultNetwork = null
                onNetworkChanged()
                onAvailabilityChanged(false)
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

    private fun activeNetwork(): Network? = try {
        cm?.activeNetwork
    } catch (_: SecurityException) {
        null
    }

    private fun classifyCapabilities(caps: NetworkCapabilities): NetworkRoute = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkRoute.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkRoute.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkRoute.CELLULAR
        else -> NetworkRoute.WIFI
    }
}
