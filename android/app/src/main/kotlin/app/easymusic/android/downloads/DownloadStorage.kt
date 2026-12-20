package app.easymusic.android.downloads

import CatalogLyricLine
import CatalogLyricWord
import CatalogLyrics
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.playback.AudioDownloadVersion
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.security.SimpleJson
import app.easymusic.android.security.deleteScopedDirectory
import app.easymusic.android.security.writeAtomicBytes
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

enum class DownloadStatus { QUEUED, DOWNLOADING, PAUSED, COMPLETED }

enum class DownloadErrorCode {
    QUALITY_UNAVAILABLE,
    RANGE_OR_VERSION_MISMATCH,
    LENGTH_MISMATCH,
    UNAUTHORIZED,
    BACKEND_UNAVAILABLE,
    STORAGE_FAILED,
    UNKNOWN,
}

enum class DownloadStartResult {
    STARTED,
    ALREADY_ACTIVE,
    ALREADY_COMPLETED,
    OFFLINE,
    QUEUE_FULL,
    INVALID_OR_STALE,
}

enum class DownloadDisplayState {
    WAITING_FOR_NETWORK,
    QUEUED,
    DOWNLOADING,
    PAUSED,
    CANCELED,
    FAILED,
    COMPLETED,
}

/** 结合当前真实网络可用性与任务状态推导界面展示状态（不改变持久化模型）。 */
fun resolveDownloadDisplayState(
    entry: DownloadEntry,
    canDownload: Boolean,
): DownloadDisplayState = when (entry.status) {
    DownloadStatus.COMPLETED -> DownloadDisplayState.COMPLETED
    DownloadStatus.DOWNLOADING -> DownloadDisplayState.DOWNLOADING
    DownloadStatus.QUEUED -> if (canDownload) {
        DownloadDisplayState.QUEUED
    } else {
        DownloadDisplayState.WAITING_FOR_NETWORK
    }
    DownloadStatus.PAUSED -> when {
        !canDownload -> DownloadDisplayState.WAITING_FOR_NETWORK
        entry.errorCode != null || !entry.errorDetail.isNullOrBlank() -> DownloadDisplayState.FAILED
        entry.wasCanceled -> DownloadDisplayState.CANCELED
        else -> DownloadDisplayState.PAUSED
    }
}

data class DownloadEntry(
    val track: PlaybackTrack,
    val quality: AudioQuality,
    val status: DownloadStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val contentType: String = "",
    val etag: String? = null,
    val file: File? = null,
    val lyrics: CatalogLyrics? = null,
    val coverFile: File? = null,
    val errorDetail: String? = null,
    val errorCode: DownloadErrorCode? = null,
    val wasCanceled: Boolean = false,
) {
    val requestedQuality: AudioQuality get() = quality
    val actualQuality: AudioQuality get() = quality
}

internal data class DownloadRecord(
    val track: PlaybackTrack,
    val quality: AudioQuality,
    val version: AudioDownloadVersion? = null,
    val bytes: Long = 0L,
    val audioName: String? = null,
    val lyrics: CatalogLyrics? = null,
    val hasCover: Boolean = false,
) {
    val complete: Boolean get() = version != null && bytes == version.totalBytes
    val coverName: String? get() = audioName?.let { it.removeSuffix(".audio") + ".cover" }
}

internal class DownloadStorage(private val partitions: PartitionStorage) {
    fun directory(key: PartitionKey, trackId: String): File =
        File(partitions.downloadRecordsDir(key), PartitionKey.sha256Hex(trackId))

    fun records(key: PartitionKey): List<DownloadRecord> =
        partitions.downloadRecordsDir(key).listFiles().orEmpty().mapNotNull(::read)

    fun read(key: PartitionKey, trackId: String): DownloadRecord? = read(directory(key, trackId))

    private fun read(directory: File): DownloadRecord? {
        val file = File(directory, STATE_FILE)
        if (!file.isFile || file.length() > MAX_STATE_BYTES) return null
        return runCatching {
            val value = SimpleJson.parseObject(file.readText(Charsets.UTF_8))
            val trackId = value["trackId"] as String
            if (!TRACK_ID.matches(trackId) || directory.name != PartitionKey.sha256Hex(trackId)) return null
            val quality = AudioQuality.fromWire(value["quality"] as? String) ?: return null
            val bytes = (value["bytes"] as? Number)?.toLong() ?: return null
            val total = (value["totalBytes"] as? Number)?.toLong() ?: 0L
            val etag = value["etag"] as? String
            val name = (value["audioName"] as? String)?.takeIf { AUDIO_NAME.matches(it) }
            val version = if (name != null && etag != null && etag.length >= 2 && etag.startsWith('"') &&
                etag.endsWith('"') && total > 0L && bytes in 1L..total
            ) {
                AudioDownloadVersion(quality, (value["contentType"] as? String).orEmpty(), total, etag)
            } else {
                null
            }
            val track = PlaybackTrack(
                trackId = trackId,
                title = value["title"] as String,
                artist = value["artist"] as String,
                album = value["album"] as? String,
                coverId = value["coverId"] as? String,
            )
            if (version == null) return DownloadRecord(track, quality)
            val data = File(directory, checkNotNull(name))
            if (!data.isFile || data.length() < bytes || (bytes == total && data.length() != total)) {
                return DownloadRecord(track, quality)
            }
            DownloadRecord(track, quality, version, bytes, name, decodeLyrics(value["lyrics"]), value["hasCover"] == true)
        }.getOrNull()
    }

    fun write(directory: File, record: DownloadRecord) {
        val data = linkedMapOf(
            "trackId" to record.track.trackId,
            "title" to record.track.title,
            "artist" to record.track.artist,
            "album" to record.track.album,
            "coverId" to record.track.coverId,
            "quality" to record.quality.wireValue,
            "bytes" to record.bytes,
            "totalBytes" to record.version?.totalBytes,
            "etag" to record.version?.etag,
            "contentType" to record.version?.contentType,
            "audioName" to record.audioName,
            "hasCover" to record.hasCover,
            "lyrics" to encodeLyrics(record.lyrics),
        )
        writeAtomicBytes(File(directory, STATE_FILE), SimpleJson.encode(data).toByteArray(Charsets.UTF_8))
    }

    fun append(file: File, offset: Long, bytes: ByteArray) {
        RandomAccessFile(file, "rw").use { output ->
            // 若上次进程在提交检查点前结束，去掉未经提交的尾部。
            check(output.length() >= offset)
            output.setLength(offset)
            output.seek(offset)
            output.write(bytes)
            output.fd.sync()
        }
    }

    fun newAudioFile(directory: File): File = File(directory, "${UUID.randomUUID()}.audio")

    fun prune(directory: File, retained: DownloadRecord?) {
        directory.listFiles().orEmpty().forEach { file ->
            val generated = AUDIO_NAME.matches(file.name) || COVER_NAME.matches(file.name)
            if (generated && file.name != retained?.audioName && file.name != retained?.coverName) file.delete()
        }
    }

    fun remove(key: PartitionKey, trackId: String): Boolean =
        deleteScopedDirectory(partitions.downloadRecordsDir(key), directory(key, trackId))

    fun removeDelisted(key: PartitionKey, trackId: String): Boolean =
        partitions.deleteSingleTrackPath(partitions.downloadRecordsDir(key), directory(key, trackId))

    fun entry(key: PartitionKey, record: DownloadRecord): DownloadEntry {
        val directory = directory(key, record.track.trackId)
        return DownloadEntry(
            track = record.track,
            quality = record.quality,
            status = if (record.complete) DownloadStatus.COMPLETED else DownloadStatus.PAUSED,
            downloadedBytes = record.bytes,
            totalBytes = record.version?.totalBytes ?: 0L,
            contentType = record.version?.contentType.orEmpty(),
            etag = record.version?.etag,
            file = if (record.complete) record.audioName?.let { File(directory, it) } else null,
            lyrics = if (record.complete) record.lyrics else null,
            coverFile = if (record.complete && record.hasCover) {
                record.coverName?.let { File(directory, it) }?.takeIf { it.isFile }
            } else null,
        )
    }

    private fun encodeLyrics(lyrics: CatalogLyrics?): Map<String, Any?>? = lyrics?.let {
        linkedMapOf(
            "value" to it.value,
            "source" to it.source,
            "lines" to it.lines?.map { line ->
                linkedMapOf("atMs" to line.atMs, "text" to line.text, "words" to line.words?.map { word ->
                    linkedMapOf("atMs" to word.atMs, "text" to word.text)
                })
            },
        )
    }

    private fun decodeLyrics(raw: Any?): CatalogLyrics? {
        val value = raw as? Map<*, *> ?: return null
        val text = value["value"] as? String ?: return null
        val source = value["source"] as? String ?: return null
        val lines = (value["lines"] as? List<*>)?.mapNotNull { rawLine ->
            val line = rawLine as? Map<*, *> ?: return@mapNotNull null
            val at = (line["atMs"] as? Number)?.toLong() ?: return@mapNotNull null
            val lineText = line["text"] as? String ?: return@mapNotNull null
            val words = (line["words"] as? List<*>)?.mapNotNull { rawWord ->
                val word = rawWord as? Map<*, *> ?: return@mapNotNull null
                val wordAt = (word["atMs"] as? Number)?.toLong() ?: return@mapNotNull null
                val wordText = word["text"] as? String ?: return@mapNotNull null
                CatalogLyricWord(wordAt, wordText)
            }
            CatalogLyricLine(at, lineText, words)
        }
        return CatalogLyrics(text, source, lines)
    }

    private companion object {
        const val STATE_FILE = "state.json"
        const val MAX_STATE_BYTES = 4 * 1024 * 1024L
        val TRACK_ID = Regex("[0-9a-f]{64}")
        val AUDIO_NAME = Regex("[0-9a-f-]{36}\\.audio")
        val COVER_NAME = Regex("[0-9a-f-]{36}\\.cover")
    }
}
