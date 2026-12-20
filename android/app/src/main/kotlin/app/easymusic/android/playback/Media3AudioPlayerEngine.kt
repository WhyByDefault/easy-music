package app.easymusic.android.playback

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.session.SessionCoordinator
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** 应用内入口和系统媒体会话共用播放器。所有播放器操作在主线程执行。 */
@OptIn(UnstableApi::class)
class Media3AudioPlayerEngine(
    context: Context,
    private val coordinator: SessionCoordinator,
    private val streamApiClient: AudioStreamApiClient,
    private val logger: SanitizedLogger = SanitizedLogger(),
) : AudioPlayerEngine {
    private val handler = Handler(Looper.getMainLooper())
    private val commandLock = Any()
    @Volatile
    private var generation = 0L
    private var released = false
    private var activeRequest: Request? = null
    private val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy() {
        // 续期、重试上限和暂停意图由业务层管理。
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
    }

    var onExternalPause: () -> Unit = {}

    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setLooper(handler.looper)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    val audioEffects: PlaybackAudioEffects = PlaybackAudioEffects(player, handler)

    override fun prepareAndPlay(
        source: PlayableAudioSource,
        onPrepared: (Long) -> Unit,
        onProgress: (Long, Long) -> Unit,
        onCompleted: () -> Unit,
        onError: (PlaybackFailure) -> Unit,
    ) {
        synchronized(commandLock) {
            if (released) return
            val requestGeneration = ++generation
            handler.post {
                if (requestGeneration != generation) return@post
                clearPlayer()
                val request = Request(requestGeneration, source, onPrepared, onProgress, onCompleted, onError)
                if (!request.isCurrent()) return@post
                activeRequest = request
                player.addListener(request)
                val item = MediaItem.Builder()
                    .setMediaId(source.playbackSeq.toString())
                    .setUri(PLAYBACK_URI)
                    .setMimeType(source.contentType.substringBefore(';').trim())
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(source.track.title)
                            .setArtist(source.track.artist)
                            .setAlbumTitle(source.track.album)
                            .build()
                    )
                    .build()
                val mediaSource = ProgressiveMediaSource.Factory(DataSource.Factory { request.input.openDataSource() })
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .createMediaSource(item)
                player.setMediaSource(mediaSource, source.startPositionMs.coerceAtLeast(0L))
                player.playWhenReady = source.playWhenReady
                player.prepare()
            }
        }
    }

    override fun pause() = withActivePlayer { player.pause() }

    override fun resume() = withActivePlayer { player.play() }

    override fun seekTo(positionMs: Long) = withActivePlayer { player.seekTo(positionMs.coerceAtLeast(0L)) }

    override fun stop() {
        synchronized(commandLock) {
            if (released) return
            generation++
            handler.post(::clearPlayer)
        }
    }

    override fun release() {
        synchronized(commandLock) {
            if (released) return
            released = true
            generation++
            handler.post {
                clearPlayer()
                audioEffects.release()
                player.release()
            }
        }
    }

    private fun withActivePlayer(action: () -> Unit) {
        synchronized(commandLock) {
            if (released) return
            val commandGeneration = generation
            handler.post {
                val request = activeRequest ?: return@post
                if (request.generation == commandGeneration && request.isCurrent()) action()
            }
        }
    }

    private fun clearPlayer() {
        val request = activeRequest ?: return
        activeRequest = null
        player.removeListener(request)
        request.close()
        player.pause()
        player.stop()
        player.clearMediaItems()
    }

    private inner class Request(
        val generation: Long,
        private val source: PlayableAudioSource,
        private val onPrepared: (Long) -> Unit,
        private val onProgress: (Long, Long) -> Unit,
        private val onCompleted: () -> Unit,
        private val onError: (PlaybackFailure) -> Unit,
    ) : Player.Listener {
        val input = ProtectedAudioInput(coordinator, streamApiClient, source, ::isCurrent)
        private var prepared = false
        private val pollProgress = object : Runnable {
            override fun run() {
                if (!player.isPlaying || !isCurrentItem()) return
                onProgress(player.currentPosition.coerceAtLeast(0L), playbackDuration())
                if (isCurrentItem()) handler.postDelayed(this, PROGRESS_INTERVAL_MS)
            }
        }

        fun isCurrent(): Boolean =
            generation == this@Media3AudioPlayerEngine.generation &&
                coordinator.isCurrent(source.sessionEpoch, source.profile.partitionKey)

        private fun isCurrentItem(): Boolean =
            activeRequest === this && isCurrent() && player.currentMediaItem?.mediaId == source.playbackSeq.toString()

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!isCurrentItem()) return
            when (playbackState) {
                Player.STATE_READY -> {
                    if (!prepared) {
                        prepared = true
                        onPrepared(playbackDuration())
                    }
                }
                Player.STATE_ENDED -> onCompleted()
                Player.STATE_IDLE, Player.STATE_BUFFERING -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(pollProgress)
            if (isPlaying && isCurrentItem()) handler.post(pollProgress)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && isCurrentItem() &&
                (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
            ) {
                onExternalPause()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!isCurrentItem()) return
            handler.removeCallbacks(pollProgress)
            logger.warn(event = "audio.media3.error", errorCode = mapMedia3ErrorCode(error.errorCode))
            val failure = input.failure ?: PlaybackFailure("音频解码或播放中断，请重试")
            input.close()
            onError(failure)
        }

        fun close() {
            handler.removeCallbacks(pollProgress)
            input.close()
        }

        private fun playbackDuration(): Long = player.duration.coerceAtLeast(0L)
    }

    private companion object {
        val PLAYBACK_URI: Uri = Uri.parse("easymusic://playback/audio")
        const val PROGRESS_INTERVAL_MS = 250L

        fun mapMedia3ErrorCode(errorCode: Int): String = when (errorCode) {
            PlaybackException.ERROR_CODE_REMOTE_ERROR -> "media3_remote_error"
            in 2000..2999 -> "media3_io_error"
            in 3000..3999 -> "media3_parsing_error"
            in 4000..4999 -> "media3_decoding_error"
            in 5000..5999 -> "media3_audio_track_error"
            else -> "media3_playback_error"
        }
    }
}

/** 只在当前授权音频源的生命周期内保留字节。MediaItem 内不保存授权信息或本地文件位置。 */
@OptIn(UnstableApi::class)
private class ProtectedAudioInput(
    private val coordinator: SessionCoordinator,
    private val streamApiClient: AudioStreamApiClient,
    private val source: PlayableAudioSource,
    private val isCurrent: () -> Boolean,
) {
    private val rangeSource = if (source.localAudio == null && source.acceptsRanges && source.contentLength > 0L) {
        RangeHttpMediaDataSource(coordinator, streamApiClient, source, ::isCancelled)
    } else {
        null
    }
    private val fileLock = Any()
    private var cachedFile: File? = null
    @Volatile
    private var closed = false
    @Volatile
    private var fileFailure: PlaybackFailure? = null

    val failure: PlaybackFailure? get() = rangeSource?.failure ?: fileFailure

    fun openDataSource(): DataSource = object : BaseDataSource(rangeSource != null) {
        private var localFile: RandomAccessFile? = null
        private var uri: Uri? = null
        private var position = 0L
        private var remaining = 0L

        override fun open(dataSpec: DataSpec): Long = sanitizedIo {
            checkCurrent()
            transferInitializing(dataSpec)
            val size = if (rangeSource != null) {
                rangeSource.getSize()
            } else {
                val downloaded = source.localAudio
                if (downloaded == null) {
                    RandomAccessFile(playbackFile(), "r").also { localFile = it }.length()
                } else {
                    openCompletedDownload(downloaded).also { localFile = it }.length()
                }
            }
            position = dataSpec.position
            if (position > size) throw IOException("请求的音频起点超出文件长度")
            localFile?.seek(position)
            remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) size - position else
                minOf(dataSpec.length, size - position)
            checkCurrent()
            uri = dataSpec.uri
            transferStarted(dataSpec)
            remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = sanitizedIo {
            if (length == 0) return@sanitizedIo 0
            checkCurrent()
            if (remaining == 0L) return@sanitizedIo C.RESULT_END_OF_INPUT
            val requested = minOf(length.toLong(), remaining).toInt()
            val count = rangeSource?.readAt(position, buffer, offset, requested)
                ?: checkNotNull(localFile).read(buffer, offset, requested)
            checkCurrent()
            if (count <= 0) throw IOException("音频数据不完整")
            position += count
            remaining -= count
            bytesTransferred(count)
            count
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            sanitizedIo {
                try {
                    localFile?.close()
                } finally {
                    localFile = null
                    if (uri != null) {
                        uri = null
                        transferEnded()
                    }
                }
            }
        }
    }

    fun close() {
        closed = true
        rangeSource?.close()
        val destination = synchronized(fileLock) { cachedFile.also { cachedFile = null } }
        destination?.delete()
        destination?.parentFile?.delete()
    }

    private fun openCompletedDownload(downloaded: LocalAudio): RandomAccessFile {
        try {
            val partition = coordinator.partitionStorage.partitionDir(source.profile.partitionKey).canonicalFile
            val directory = coordinator.partitionStorage.downloadsDir(source.profile.partitionKey).canonicalFile
            val file = downloaded.file.canonicalFile
            if (directory.parentFile != partition || !file.path.startsWith(directory.path + File.separator) ||
                !file.isFile || downloaded.totalBytes <= 0L) throw IOException()
            checkCurrent()
            val reader = RandomAccessFile(file, "r")
            try {
                if (reader.length() != downloaded.totalBytes) throw IOException()
                checkCurrent()
                return reader
            } catch (failure: IOException) {
                reader.close()
                throw failure
            }
        } catch (_: IOException) {
            val failure = PlaybackFailure("本机下载已移除或不完整，请重新下载")
            fileFailure = failure
            throw PlaybackReadException(failure)
        }
    }

    private fun playbackFile(): File {
        synchronized(fileLock) { cachedFile?.let { return it } }
        checkCurrent()
        val cacheDir = coordinator.partitionStorage.streamCacheDir(source.profile.partitionKey, source.track.trackId)
        cacheDir.mkdirs()
        val destination = File.createTempFile("stream_", ".tmp", cacheDir)
        var retained = false
        try {
            downloadPlaybackFile(coordinator, streamApiClient, source, destination, ::isCancelled)
            synchronized(fileLock) {
                if (closed) throw IOException("音频读取已停止")
                cachedFile?.let { return it }
                cachedFile = destination
                retained = true
                return destination
            }
        } catch (error: PlaybackReadException) {
            fileFailure = error.playbackFailure
            throw error
        } finally {
            if (!retained) {
                destination.delete()
                cacheDir.delete()
            }
        }
    }

    private fun checkCurrent() {
        if (isCancelled()) throw IOException("音频读取已停止")
    }

    private fun isCancelled(): Boolean = closed || !isCurrent()

    private inline fun <T> sanitizedIo(action: () -> T): T {
        // ExoPlayer 会输出加载异常。上层状态单独保存业务错误，不传给播放器日志。
        try {
            return action()
        } catch (error: PlaybackReadException) {
            throw error
        } catch (_: IOException) {
            throw IOException("音频读取失败")
        } catch (_: SecurityException) {
            throw IOException("音频文件访问失败")
        }
    }
}
