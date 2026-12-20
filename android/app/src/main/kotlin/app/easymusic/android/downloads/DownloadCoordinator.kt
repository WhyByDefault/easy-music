package app.easymusic.android.downloads

import CatalogLyrics
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.playback.AudioDownloadSegment
import app.easymusic.android.playback.AudioDownloadTransport
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.writeAtomicBytes
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionStopReason
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 下载调度和落盘以账号分区为边界，网络请求在后台执行。 */
class DownloadCoordinator(
    private val sessionCoordinator: SessionCoordinator,
    private val streamApiClient: AudioDownloadTransport,
    private val catalogBrowser: CatalogBrowser,
    private val logger: SanitizedLogger = SanitizedLogger(),
) : AutoCloseable {
    private val storage = DownloadStorage(sessionCoordinator.partitionStorage)
    private val workers = ThreadPoolExecutor(
        MAX_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_SCHEDULED_DOWNLOADS),
    )
    private val jobsLock = Any()
    private val jobs = LinkedHashMap<DownloadKey, DownloadJob>()
    private val errors = HashMap<DownloadKey, String>()
    private var closed = false
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val onSessionStopped: (PartitionKey, SessionStopReason) -> Unit = { partition, _ ->
        val candidates = synchronized(jobsLock) { jobs.values.filter { it.key.partition == partition } }
        val stale = candidates.filterNot { sessionCoordinator.isCurrent(it.epoch, partition) }
        synchronized(jobsLock) { stale.forEach { cancelLocked(it.key, it) } }
        notifyListeners()
    }

    init {
        sessionCoordinator.addSessionStopListener(onSessionStopped)
    }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun entries(epoch: Long, profile: SavedServerProfile): List<DownloadEntry> {
        val partition = profile.partitionKey
        return sessionCoordinator.withActivePartitionAccess(epoch, profile) {
            synchronized(jobsLock) {
                storage.records(partition).map { record ->
                    val key = DownloadKey(partition, record.track.trackId)
                    val entry = storage.entry(partition, record)
                    val job = jobs[key]?.takeIf { it.epoch == epoch }
                    when {
                        job == null -> entry.copy(errorDetail = errors[key])
                        record.quality == job.quality ->
                            entry.copy(status = job.status, file = null, lyrics = null, coverFile = null)
                        else -> DownloadEntry(job.track, job.quality, job.status)
                    }
                }.sortedWith(compareBy({ it.track.title }, { it.track.trackId }))
            }
        }.orEmpty()
    }

    fun findCompleted(epoch: Long, profile: SavedServerProfile, trackId: String): DownloadEntry? {
        if (!TRACK_ID.matches(trackId)) return null
        return sessionCoordinator.withActivePartitionAccess(epoch, profile) {
            val record = storage.read(profile.partitionKey, trackId) ?: return@withActivePartitionAccess null
            if (record.complete) storage.entry(profile.partitionKey, record) else null
        }
    }

    /** 读取当前活跃账号下曲目的在线封面字节，遵循受保护请求校验且不跨账号缓存。 */
    fun fetchCover(epoch: Long, profile: SavedServerProfile, coverId: String): ByteArray? {
        if (coverId.isBlank()) return null
        val result = sessionCoordinator.executeProtected(epoch, profile) { token ->
            streamApiClient.fetchDownloadCover(profile.address, profile.cleartextConfirmedOrigin, token, coverId)
        }
        return (result as? ScopedCallResult.Success)?.value
    }

    /** 初次开始或从已校验的检查点继续。选择不同档位时，第一份有效响应才替换原数据。 */
    fun start(epoch: Long, profile: SavedServerProfile, track: PlaybackTrack, quality: AudioQuality): Boolean {
        if (!TRACK_ID.matches(track.trackId)) return false
        val key = DownloadKey(profile.partitionKey, track.trackId)
        val started = try {
            sessionCoordinator.withActivePartitionAccess(epoch, profile, requireOnline = true) {
                synchronized(jobsLock) {
                    if (closed || jobs.containsKey(key) || jobs.size >= MAX_SCHEDULED_DOWNLOADS) return@synchronized false
                    val original = storage.read(key.partition, key.trackId)
                    if (original?.complete == true && original.quality == quality) return@synchronized false
                    if (original == null) storage.write(storage.directory(key.partition, key.trackId), DownloadRecord(track, quality))
                    val job = DownloadJob(key, epoch, profile, track, quality)
                    errors.remove(key)
                    jobs[key] = job
                    val task = Runnable { download(job) }
                    job.task = task
                    try {
                        workers.execute(task)
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        jobs.remove(key)
                        return@synchronized false
                    }
                    true
                }
            } == true
        } catch (_: Exception) {
            logger.warn(event = "download.schedule_failed", partitionTag = key.partition.shortTag)
            false
        }
        if (started) notifyListeners()
        return started
    }

    /** 取消当前任务，保留已经写入有效检查点的片段。 */
    fun cancel(epoch: Long, profile: SavedServerProfile, trackId: String): Boolean {
        val canceled = sessionCoordinator.withActivePartitionAccess(epoch, profile) {
            synchronized(jobsLock) {
                val key = DownloadKey(profile.partitionKey, trackId)
                val job = jobs[key] ?: return@synchronized false
                if (job.epoch != epoch) return@synchronized false
                cancelLocked(key, job)
            }
        } == true
        if (canceled) notifyListeners()
        return canceled
    }

    /** 由界面确认后调用。仅删除发起操作时的活跃分区中的指定曲目。 */
    fun remove(epoch: Long, profile: SavedServerProfile, trackId: String): Boolean {
        if (!TRACK_ID.matches(trackId)) return false
        val removed = sessionCoordinator.withActivePartitionAccess(epoch, profile) {
            synchronized(jobsLock) {
                val key = DownloadKey(profile.partitionKey, trackId)
                jobs[key]?.let { cancelLocked(key, it) }
                errors.remove(key)
                storage.remove(key.partition, key.trackId)
            }
        } == true
        notifyListeners()
        return removed
    }

    fun clearPlaybackCache(epoch: Long, profile: SavedServerProfile): Boolean {
        val cleared = sessionCoordinator.withActivePartitionAccess(epoch, profile) {
            sessionCoordinator.partitionStorage.clearPlaybackCache(profile.partitionKey)
        } == true
        if (cleared) notifyListeners()
        return cleared
    }

    internal fun removeDelistedTrack(epoch: Long, profile: SavedServerProfile, trackId: String): Boolean {
        if (!TRACK_ID.matches(trackId)) return false
        val partition = profile.partitionKey
        val removed = sessionCoordinator.withActiveDownloadAccess(epoch, profile, requireOnline = true) {
            synchronized(jobsLock) {
                val key = DownloadKey(partition, trackId)
                jobs[key]?.let { cancelLocked(key, it) }
                errors.remove(key)
                val download = storage.removeDelisted(partition, trackId)
                val cache = sessionCoordinator.partitionStorage.removeDelistedTrackFiles(partition, trackId)
                download && cache
            }
        } == true
        notifyListeners()
        return removed
    }

    override fun close() {
        synchronized(jobsLock) {
            if (closed) return
            closed = true
            jobs.values.forEach { it.canceled = true }
            jobs.clear()
            errors.clear()
            workers.shutdownNow()
        }
        sessionCoordinator.removeSessionStopListener(onSessionStopped)
        listeners.clear()
    }

    private fun cancelLocked(key: DownloadKey, job: DownloadJob): Boolean {
        if (jobs[key] !== job) return false
        job.canceled = true
        job.task?.let { workers.remove(it) }
        jobs.remove(key)
        return true
    }

    private fun download(job: DownloadJob) {
        var errorDetail: String? = null
        try {
            val directory = storage.directory(job.key.partition, job.track.trackId)
            var current = guarded(job) {
                job.status = DownloadStatus.DOWNLOADING
                storage.read(job.key.partition, job.track.trackId)?.also { storage.prune(directory, it) }
            } ?: return
            notifyListeners()
            while (!isCanceled(job)) {
                current = downloadSegment(job, directory, current) ?: return
                if (current.complete) return
                notifyListeners()
            }
        } catch (error: DownloadPaused) {
            errorDetail = error.userMessage
        } catch (_: Exception) {
            errorDetail = "未能保存下载，请检查本机存储后重试"
            logger.warn(event = "download.storage_failed", partitionTag = job.key.partition.shortTag)
        } finally {
            synchronized(jobsLock) {
                if (jobs[job.key] === job) {
                    if (errorDetail != null) errors[job.key] = errorDetail
                    jobs.remove(job.key)
                }
            }
            notifyListeners()
        }
    }

    private fun downloadSegment(job: DownloadJob, directory: File, current: DownloadRecord): DownloadRecord? {
        val previous = current.version?.takeIf { !current.complete && current.quality == job.quality }
        val offset = if (previous != null) current.bytes else 0L
        val staging = storage.newAudioFile(directory)
        var retainStaging = false
        try {
            val segment = when (val result = sessionCoordinator.executeProtected(job.epoch, job.profile) { accessToken ->
                streamApiClient.fetchDownloadSegment(
                    address = job.profile.address,
                    cleartextConfirmedOrigin = job.profile.cleartextConfirmedOrigin,
                    accessToken = accessToken,
                    trackId = job.track.trackId,
                    quality = job.quality,
                    offset = offset,
                    previous = previous,
                    fullOutput = staging,
                    isCancelled = { isCanceled(job) },
                )
            }) {
                is ScopedCallResult.StaleDiscarded -> return null
                is ScopedCallResult.Failure -> {
                    if (isCanceled(job)) return null
                    throw DownloadPaused(downloadError(result.error))
                }
                is ScopedCallResult.Success -> result.value
            }
            if (isCanceled(job)) return null
            val version = segment.version
            if (version.quality != job.quality || version.totalBytes <= 0L || !strongValidator(version.etag)) {
                throw DownloadPaused("无法验证所选音质和文件版本")
            }
            val audioFile: File
            val bytes: Long
            when (segment) {
                is AudioDownloadSegment.Full -> {
                    if (!staging.isFile || staging.length() != version.totalBytes) {
                        throw DownloadPaused("完整音频长度校验失败，请重试")
                    }
                    audioFile = staging
                    bytes = version.totalBytes
                }
                is AudioDownloadSegment.Partial -> {
                    if (segment.offset != offset || segment.bytes.isEmpty() ||
                        segment.bytes.size.toLong() > version.totalBytes - offset ||
                        (previous != null && previous != version)
                    ) {
                        throw DownloadPaused("续传范围或音频版本不一致，请重试")
                    }
                    audioFile = if (offset == 0L) staging else File(directory, checkNotNull(current.audioName))
                    bytes = offset + segment.bytes.size
                }
            }
            val details = if (bytes == version.totalBytes) loadDetails(job) else Details(job.track)
            return guarded(job) {
                if (segment is AudioDownloadSegment.Partial) storage.append(audioFile, offset, segment.bytes)
                val record = DownloadRecord(
                    track = details.track,
                    quality = version.quality,
                    version = version,
                    bytes = bytes,
                    audioName = audioFile.name,
                    lyrics = details.lyrics,
                    hasCover = details.cover != null,
                )
                details.cover?.let { writeAtomicBytes(File(directory, checkNotNull(record.coverName)), it) }
                storage.write(directory, record)
                retainStaging = audioFile == staging
                storage.prune(directory, record)
                record
            }
        } finally {
            if (!retainStaging) staging.delete()
        }
    }

    private fun loadDetails(job: DownloadJob): Details {
        val details = catalogBrowser.loadTrackDetail(job.epoch, job.profile, job.track.trackId)
        val track = (details as? ScopedCallResult.Success)?.value?.takeIf { it.id == job.track.trackId }
        val playbackTrack = track?.let { PlaybackTrack.fromMemberTrack(it) } ?: job.track
        val cover = playbackTrack.coverId?.let { id ->
            val result = sessionCoordinator.executeProtected(job.epoch, job.profile) { token ->
                streamApiClient.fetchDownloadCover(job.profile.address, job.profile.cleartextConfirmedOrigin, token, id)
            }
            (result as? ScopedCallResult.Success)?.value
        }
        return Details(playbackTrack, track?.metadata?.lyrics, cover)
    }

    private fun <T> guarded(job: DownloadJob, action: () -> T): T? =
        sessionCoordinator.withActivePartitionAccess(job.epoch, job.profile, requireOnline = true) {
            synchronized(jobsLock) {
                if (job.canceled || jobs[job.key] !== job) null else action()
            }
        }

    private fun isCanceled(job: DownloadJob): Boolean =
        job.canceled || sessionCoordinator.withActivePartitionAccess(job.epoch, job.profile, requireOnline = true) { true } != true

    private fun notifyListeners() {
        listeners.forEach { listener -> runCatching { listener() } }
    }

    private fun downloadError(error: ApiError): String = when {
        error.code == "download_quality_mismatch" || error.code == "transcode_disabled" ->
            "当前后台无法提供所选下载音质，请改选其他档位"
        error.code == "invalid_audio_range" -> "下载校验失败，已保留可续传片段"
        error is ApiError.Unauthorized -> "请重新登录后继续下载"
        error is ApiError.Unreachable || error is ApiError.HttpFailure && error.status in 500..599 ->
            "后台暂不可用，已保留可续传片段"
        else -> "下载未完成，请稍后重试"
    }

    private fun strongValidator(etag: String): Boolean =
        etag.length >= 2 && etag.first() == '"' && etag.last() == '"' &&
            etag.substring(1, etag.lastIndex).all { it == '!' || it in '#'..'~' || it in '\u0080'..'\u00ff' }

    private class DownloadPaused(val userMessage: String) : RuntimeException()

    private data class DownloadKey(val partition: PartitionKey, val trackId: String)

    private data class Details(val track: PlaybackTrack, val lyrics: CatalogLyrics? = null, val cover: ByteArray? = null)

    private class DownloadJob(
        val key: DownloadKey,
        val epoch: Long,
        val profile: SavedServerProfile,
        val track: PlaybackTrack,
        val quality: AudioQuality,
    ) {
        @Volatile
        var canceled = false
        var status = DownloadStatus.QUEUED
        var task: Runnable? = null
    }

    private companion object {
        const val MAX_CONCURRENT_DOWNLOADS = 2
        const val MAX_SCHEDULED_DOWNLOADS = 32
        val TRACK_ID = Regex("[0-9a-f]{64}")
    }
}
