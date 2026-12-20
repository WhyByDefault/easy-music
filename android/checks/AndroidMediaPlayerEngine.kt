package app.easymusic.android.playback

import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean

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
                    logger.warn(event = "audio.mediaplayer.error", errorCode = "media3_playback_error")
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
