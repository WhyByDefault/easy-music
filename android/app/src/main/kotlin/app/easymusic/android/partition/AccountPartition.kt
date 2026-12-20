package app.easymusic.android.partition

import app.easymusic.android.security.SimpleJson
import app.easymusic.android.security.deleteScopedDirectory
import app.easymusic.android.security.writeAtomicBytes
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/**
 * 按服务器实例稳定标识与成员稳定标识共同界定的本地隔离分区键。
 */
data class PartitionKey(
    val instanceId: String,
    val userId: String,
) {
    init {
        require(instanceId.isNotBlank()) { "instanceId must not be blank" }
        require(userId.isNotBlank()) { "userId must not be blank" }
    }

    val instanceHash: String = sha256Hex(instanceId)
    val userHash: String = sha256Hex(userId)

    /** 仅用于脱敏诊断日志的短哈希标签，不包含原始实例或账号信息。 */
    val shortTag: String = "${instanceHash.take(8)}/${userHash.take(8)}"

    companion object {
        fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val hex = (b.toInt() and 0xFF).toString(16)
                if (hex.length == 1) sb.append('0')
                sb.append(hex)
            }
            return sb.toString()
        }
    }
}

data class QueueItem(
    val itemId: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val coverId: String? = null,
    val localOnly: Boolean = false,
)

enum class QueueRepeatMode { OFF, ALL, ONE }

/** 当前队列项的一轮收听状态，换曲或重播时重新累计。 */
data class EffectivePlayProgress(
    val itemId: String,
    val listenedMs: Long = 0L,
    val eventGenerated: Boolean = false,
)

data class QueueSnapshot(
    val items: List<QueueItem> = emptyList(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: QueueRepeatMode = QueueRepeatMode.OFF,
    val shuffleOrder: List<String> = emptyList(),
    val effectivePlay: EffectivePlayProgress? = null,
    val pendingEffectivePlays: List<PendingPlayEvent> = emptyList(),
) {
    val currentItem: QueueItem? get() = items.getOrNull(currentIndex)
}

enum class PlayEventStatus { PENDING, CONFIRMED, FAILED }

data class PendingPlayEvent(
    val eventId: String,
    val trackId: String,
    val playedAtUtc: String,
    val durationMs: Long,
    val status: PlayEventStatus = PlayEventStatus.PENDING,
    val errorCode: String? = null,
    val batchId: String? = null,
) {
    internal fun samePayload(other: PendingPlayEvent): Boolean =
        eventId == other.eventId && trackId == other.trackId && playedAtUtc == other.playedAtUtc && durationMs == other.durationMs
}

/**
 * 单个账号分区的本机存储占用与待办统计（删除前向用户展示）。
 */
data class PartitionUsageSummary(
    val downloadFileCount: Int = 0,
    val downloadBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val pendingEventCount: Int = 0,
    val queueItemCount: Int = 0,
    val searchHistoryCount: Int = 0,
) {
    val totalBytes: Long
        get() = downloadBytes + cacheBytes
}

/**
 * 单个服务器实例下所有历史账号分区的汇总统计（删除后台前向用户展示）。
 */
data class ServerStorageSummary(
    val instanceId: String,
    val accountPartitionCount: Int = 0,
    val downloadFileCount: Int = 0,
    val downloadBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val pendingEventCount: Int = 0,
    val queueItemCount: Int = 0,
    val searchHistoryCount: Int = 0,
) {
    val totalBytes: Long
        get() = downloadBytes + cacheBytes
}

/**
 * 按 (instanceId, userId) 物理隔离的本地分区存储：
 * 队列、搜索历史、缓存、下载与待报事件分别落盘在 partitions/<instanceHash>/<userHash>/ 下，
 * 即使两套后台存在相同曲目 ID 也不会串读或覆盖。
 */
class PartitionStorage(
    private val rootDir: File,
) {
    private val ioLock = Any()
    fun partitionDir(key: PartitionKey): File =
        File(File(File(rootDir, "partitions"), key.instanceHash), key.userHash)

    fun cacheDir(key: PartitionKey): File = File(partitionDir(key), "cache")

    internal fun streamCacheDir(key: PartitionKey, trackId: String): File {
        require(CACHE_TRACK_ID.matches(trackId))
        return File(File(cacheDir(key), "streaming"), trackId)
    }

    internal fun cachedStreamTracks(key: PartitionKey): List<String> = synchronized(ioLock) {
        File(cacheDir(key), "streaming").list().orEmpty().filter(CACHE_TRACK_ID::matches)
    }

    internal fun removeDelistedTrackFiles(key: PartitionKey, trackId: String): Boolean = synchronized(ioLock) {
        if (!CACHE_TRACK_ID.matches(trackId)) return@synchronized false
        val cached = File(cacheDir(key), "${PartitionKey.sha256Hex(trackId)}.cache")
        val oldDownload = File(downloadsDir(key), "${PartitionKey.sha256Hex(trackId)}.dl")
        val removedCache = deleteSingleTrackPath(cacheDir(key), cached)
        val removedDownload = deleteSingleTrackPath(downloadsDir(key), oldDownload)
        val streams = streamCacheDir(key, trackId)
        val removedStreams = deleteSingleTrackPath(checkNotNull(streams.parentFile), streams)
        removedCache && removedDownload && removedStreams
    }

    internal fun deleteSingleTrackPath(base: File, target: File): Boolean {
        // 曲目清理针对精确路径，目录和目标不能转向同分区中的其他文件。
        if (target.parentFile != base ||
            generateSequence(target) { it.parentFile }.takeWhile { it != rootDir }.any { Files.isSymbolicLink(it.toPath()) }
        ) return false
        if (!target.exists()) return true
        return runCatching {
            Files.walk(target.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }.isSuccess
    }

    fun downloadsDir(key: PartitionKey): File = File(partitionDir(key), "downloads")

    internal fun downloadRecordsDir(key: PartitionKey): File = File(downloadsDir(key), DOWNLOAD_RECORDS_DIR)

    internal fun clearPlaybackCache(key: PartitionKey): Boolean = synchronized(ioLock) {
        deleteScopedDirectory(partitionDir(key), cacheDir(key))
    }

    private fun queueFile(key: PartitionKey): File = File(partitionDir(key), "queue.json")

    private fun searchHistoryFile(key: PartitionKey): File = File(partitionDir(key), "search_history.json")

    private fun pendingEventsFile(key: PartitionKey): File = File(partitionDir(key), "pending_events.json")

    fun readQueue(key: PartitionKey): QueueSnapshot = synchronized(ioLock) {
        val obj = readPartitionEnvelope(queueFile(key), key) ?: return QueueSnapshot()
        val arr = obj["items"] as? List<*> ?: emptyList<Any?>()
        val currentIndex = (obj["currentIndex"] as? Number)?.toInt() ?: -1
        val seenIds = HashSet<String>()
        val items = arr.mapIndexedNotNull { index, entry ->
            val item = entry as? Map<*, *> ?: return@mapIndexedNotNull null
            val itemId = (item["itemId"] as? String)?.takeIf(String::isNotBlank) ?: return@mapIndexedNotNull null
            val trackId = (item["trackId"] as? String)?.takeIf(String::isNotBlank) ?: return@mapIndexedNotNull null
            if (!seenIds.add(itemId)) return@mapIndexedNotNull null
            index to QueueItem(
                itemId = itemId,
                trackId = trackId,
                title = (item["title"] as? String).orEmpty(),
                artist = (item["artist"] as? String).orEmpty(),
                album = item["album"] as? String,
                coverId = item["coverId"] as? String,
                localOnly = item["localOnly"] == true,
            )
        }
        val restoredIndex = items.indexOfFirst { (index, _) -> index == currentIndex }
        val position = if (restoredIndex >= 0) (obj["positionMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L else 0L
        val duration = if (restoredIndex >= 0) (obj["durationMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L else 0L
        val order = (obj["shuffleOrder"] as? List<*>)?.filterIsInstance<String>().orEmpty()
        val shuffle = obj["shuffle"] == true
        val currentItem = items.getOrNull(restoredIndex)?.second
        val effectivePlay = (obj["effectivePlay"] as? Map<*, *>)?.let { raw ->
            val itemId = raw["itemId"] as? String
            if (itemId != null && itemId == currentItem?.itemId) {
                EffectivePlayProgress(
                    itemId = itemId,
                    listenedMs = (raw["listenedMs"] as? Number)?.toLong()?.coerceIn(0L, 30_000L) ?: 0L,
                    eventGenerated = raw["eventGenerated"] == true,
                )
            } else null
        }
        val pendingEffectivePlays = (obj["pendingEffectivePlays"] as? List<*>).orEmpty().mapNotNull { entry ->
            val event = entry as? Map<*, *> ?: return@mapNotNull null
            PendingPlayEvent(
                eventId = (event["eventId"] as? String)?.takeIf(String::isNotBlank) ?: return@mapNotNull null,
                trackId = (event["trackId"] as? String)?.takeIf(String::isNotBlank) ?: return@mapNotNull null,
                playedAtUtc = (event["playedAtUtc"] as? String)?.takeIf(String::isNotBlank) ?: return@mapNotNull null,
                durationMs = (event["durationMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: return@mapNotNull null,
            )
        }.distinctBy(PendingPlayEvent::eventId)
        return QueueSnapshot(
            items = items.map { (_, item) -> item },
            currentIndex = if (items.isEmpty()) -1 else restoredIndex.coerceAtLeast(0),
            positionMs = position.coerceAtMost(if (duration > 0) duration else Long.MAX_VALUE),
            durationMs = duration,
            shuffle = shuffle,
            repeatMode = QueueRepeatMode.entries.firstOrNull { it.name == obj["repeatMode"] } ?: QueueRepeatMode.OFF,
            shuffleOrder = if (shuffle) {
                order.filter(seenIds::contains).distinct() + (items.map { (_, item) -> item.itemId } - order.toSet())
            } else {
                emptyList()
            },
            effectivePlay = effectivePlay,
            pendingEffectivePlays = pendingEffectivePlays,
        )
    }

    fun writeQueue(key: PartitionKey, snapshot: QueueSnapshot) = synchronized(ioLock) {
        val arr = snapshot.items.map { item ->
            linkedMapOf(
                "itemId" to item.itemId,
                "trackId" to item.trackId,
                "title" to item.title,
                "artist" to item.artist,
                "album" to item.album,
                "coverId" to item.coverId,
                "localOnly" to item.localOnly,
            )
        }
        val envelope = newEnvelope(key).apply {
            put("currentIndex", snapshot.currentIndex)
            put("positionMs", snapshot.positionMs)
            put("durationMs", snapshot.durationMs)
            put("shuffle", snapshot.shuffle)
            put("repeatMode", snapshot.repeatMode.name)
            put("shuffleOrder", snapshot.shuffleOrder)
            snapshot.effectivePlay?.let { progress ->
                put("effectivePlay", linkedMapOf(
                    "itemId" to progress.itemId,
                    "listenedMs" to progress.listenedMs,
                    "eventGenerated" to progress.eventGenerated,
                ))
            }
            if (snapshot.pendingEffectivePlays.isNotEmpty()) {
                put("pendingEffectivePlays", snapshot.pendingEffectivePlays.map { event ->
                    linkedMapOf(
                        "eventId" to event.eventId,
                        "trackId" to event.trackId,
                        "playedAtUtc" to event.playedAtUtc,
                        "durationMs" to event.durationMs,
                    )
                })
            }
            put("items", arr)
        }
        writeAtomicBytes(queueFile(key), SimpleJson.encode(envelope).toByteArray(Charsets.UTF_8))
    }

    fun readSearchHistory(key: PartitionKey): List<String> = synchronized(ioLock) {
        val obj = readPartitionEnvelope(searchHistoryFile(key), key) ?: return emptyList()
        val arr = obj["queries"] as? List<*> ?: return emptyList()
        val out = ArrayList<String>(arr.size)
        for (entry in arr) {
            val q = (entry as? String)?.trim().orEmpty()
            if (q.isNotEmpty()) out.add(q)
        }
        out
    }

    fun appendSearchHistory(key: PartitionKey, query: String): List<String> = synchronized(ioLock) {
        val trimmed = query.trim()
        val current = readSearchHistory(key)
        if (trimmed.isEmpty()) return current
        val next = buildList {
            add(trimmed)
            for (item in current) {
                if (!item.equals(trimmed, ignoreCase = false)) add(item)
                if (size >= MAX_SEARCH_HISTORY) break
            }
        }
        val envelope = newEnvelope(key).apply {
            put("queries", next)
        }
        writeAtomicBytes(searchHistoryFile(key), SimpleJson.encode(envelope).toByteArray(Charsets.UTF_8))
        return next
    }

    fun clearSearchHistory(key: PartitionKey) = synchronized(ioLock) {
        val file = searchHistoryFile(key)
        if (file.exists()) {
            file.delete()
        }
    }

    fun writeCachePayload(key: PartitionKey, trackId: String, payload: ByteArray): File = synchronized(ioLock) {
        require(trackId.isNotBlank()) { "trackId must not be blank" }
        val file = File(cacheDir(key), "${PartitionKey.sha256Hex(trackId)}.cache")
        writeAtomicBytes(file, payload)
        file
    }

    fun readCachePayload(key: PartitionKey, trackId: String): ByteArray? = synchronized(ioLock) {
        if (trackId.isBlank()) return null
        val file = File(cacheDir(key), "${PartitionKey.sha256Hex(trackId)}.cache")
        if (file.isFile) file.readBytes() else null
    }

    fun writeDownloadPayload(key: PartitionKey, trackId: String, payload: ByteArray): File = synchronized(ioLock) {
        require(trackId.isNotBlank()) { "trackId must not be blank" }
        val file = File(downloadsDir(key), "${PartitionKey.sha256Hex(trackId)}.dl")
        writeAtomicBytes(file, payload)
        file
    }

    fun readDownloadPayload(key: PartitionKey, trackId: String): ByteArray? = synchronized(ioLock) {
        if (trackId.isBlank()) return null
        val file = File(downloadsDir(key), "${PartitionKey.sha256Hex(trackId)}.dl")
        if (file.isFile) file.readBytes() else null
    }

    fun readPendingEvents(key: PartitionKey): List<PendingPlayEvent> =
        readPlayEventEntries(key).filter { it.status != PlayEventStatus.CONFIRMED }

    fun readPlayEventEntries(key: PartitionKey): List<PendingPlayEvent> = synchronized(ioLock) {
        val obj = readPartitionEnvelope(pendingEventsFile(key), key) ?: return emptyList()
        val arr = obj["events"] as? List<*> ?: return emptyList()
        arr.mapNotNull { entry ->
            val item = entry as? Map<*, *> ?: return@mapNotNull null
            PendingPlayEvent(
                eventId = (item["eventId"] as? String).orEmpty(),
                trackId = (item["trackId"] as? String).orEmpty(),
                playedAtUtc = (item["playedAtUtc"] as? String).orEmpty(),
                durationMs = (item["durationMs"] as? Number)?.toLong() ?: 0L,
                status = PlayEventStatus.entries.firstOrNull { it.name == item["status"] } ?: PlayEventStatus.PENDING,
                errorCode = item["errorCode"] as? String,
                batchId = item["batchId"] as? String,
            )
        }
    }

    /** 旧格式待报记录以未确认状态读取，重复标识不得覆盖原载荷。 */
    fun appendPendingEvent(key: PartitionKey, event: PendingPlayEvent): List<PendingPlayEvent> = synchronized(ioLock) {
        storePlayEvent(key, event)
        readPendingEvents(key)
    }

    internal fun storePlayEvent(key: PartitionKey, event: PendingPlayEvent): Boolean = synchronized(ioLock) {
        val current = readPlayEventEntries(key)
        val existing = current.firstOrNull { it.eventId == event.eventId }
        if (existing != null) return existing.samePayload(event)
        writePlayEvents(key, current + event.copy(status = PlayEventStatus.PENDING, errorCode = null, batchId = null))
        true
    }

    /** 发送前原子固定批次成员。响应不确定或进程重启时，仍只读取原批次待报项。 */
    internal fun claimPlayEventBatch(key: PartitionKey, limit: Int): List<PendingPlayEvent> = synchronized(ioLock) {
        require(limit in 1..100)
        val current = readPlayEventEntries(key)
        val pending = current.filter { it.status == PlayEventStatus.PENDING }
        val existingBatchId = pending.firstNotNullOfOrNull { it.batchId }
        if (existingBatchId != null) return pending.filter { it.batchId == existingBatchId }
        if (pending.isEmpty()) return emptyList()
        val batchId = UUID.randomUUID().toString()
        val ids = pending.take(limit).map { it.eventId }.toSet()
        val next = current.map { event ->
            if (event.status == PlayEventStatus.PENDING && event.eventId in ids) event.copy(batchId = batchId) else event
        }
        writePlayEvents(key, next)
        next.filter { it.batchId == batchId }
    }

    /** 服务端已确认整批，或明确指出应拒绝的单条记录。未明确拒绝的成员仍属原批次。 */
    internal fun finishPlayEventBatch(
        key: PartitionKey,
        submitted: List<PendingPlayEvent>,
        rejected: Map<Int, String>? = null,
    ): Boolean = synchronized(ioLock) {
        val batchId = submitted.firstOrNull()?.batchId ?: return false
        val current = readPlayEventEntries(key)
        if (current.filter { it.status == PlayEventStatus.PENDING && it.batchId == batchId } != submitted) return false
        if (rejected != null && (rejected.isEmpty() || rejected.keys.any { it !in submitted.indices })) return false
        val results = submitted.mapIndexedNotNull { index, event ->
            if (rejected == null) {
                event.eventId to event.copy(status = PlayEventStatus.CONFIRMED, batchId = null)
            } else {
                rejected[index]?.let { error ->
                    event.eventId to event.copy(status = PlayEventStatus.FAILED, errorCode = error, batchId = null)
                }
            }
        }.toMap()
        writePlayEvents(key, current.map { event -> results[event.eventId] ?: event })
        true
    }

    private fun writePlayEvents(key: PartitionKey, entries: List<PendingPlayEvent>) {
        val arr = entries.map { item ->
            linkedMapOf(
                "eventId" to item.eventId,
                "trackId" to item.trackId,
                "playedAtUtc" to item.playedAtUtc,
                "durationMs" to item.durationMs,
                "status" to item.status.name,
                "errorCode" to item.errorCode,
                "batchId" to item.batchId,
            )
        }
        val envelope = newEnvelope(key).apply { put("events", arr) }
        writeAtomicBytes(pendingEventsFile(key), SimpleJson.encode(envelope).toByteArray(Charsets.UTF_8))
    }

    fun summarizePartition(key: PartitionKey): PartitionUsageSummary = synchronized(ioLock) {
        summarizePartitionDirectory(partitionDir(key))
    }

    fun summarizeServer(instanceId: String): ServerStorageSummary = synchronized(ioLock) {
        if (instanceId.isBlank()) return ServerStorageSummary(instanceId = instanceId)
        val instanceDir = File(File(rootDir, "partitions"), PartitionKey.sha256Hex(instanceId))
        val children = instanceDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        var downloads = 0
        var downloadBytes = 0L
        var cacheBytes = 0L
        var pendingEvents = 0
        var queueItems = 0
        var searchHistory = 0
        for (dir in children) {
            val part = summarizePartitionDirectory(dir)
            downloads += part.downloadFileCount
            downloadBytes += part.downloadBytes
            cacheBytes += part.cacheBytes
            pendingEvents += part.pendingEventCount
            queueItems += part.queueItemCount
            searchHistory += part.searchHistoryCount
        }
        ServerStorageSummary(
            instanceId = instanceId,
            accountPartitionCount = children.size,
            downloadFileCount = downloads,
            downloadBytes = downloadBytes,
            cacheBytes = cacheBytes,
            pendingEventCount = pendingEvents,
            queueItemCount = queueItems,
            searchHistoryCount = searchHistory,
        )
    }

    /**
     * 仅清除单个 (instanceId, userId) 账号分区目录，严格限制规范路径位于 rootDir/partitions/<instanceHash>/ 内。
     */
    fun deletePartition(key: PartitionKey): Boolean = synchronized(ioLock) {
        val instanceDir = File(File(rootDir, "partitions"), key.instanceHash)
        val target = partitionDir(key)
        deleteScopedDirectory(baseDir = instanceDir, target = target)
    }

    /**
     * 清除单个服务器实例下所有账号的本机分区目录，严格限制规范路径位于 rootDir/partitions/ 内。
     */
    fun deleteServerPartitions(instanceId: String): Boolean = synchronized(ioLock) {
        if (instanceId.isBlank()) return false
        val partitionsRoot = File(rootDir, "partitions")
        val target = File(partitionsRoot, PartitionKey.sha256Hex(instanceId))
        deleteScopedDirectory(baseDir = partitionsRoot, target = target)
    }

    private fun summarizePartitionDirectory(dir: File): PartitionUsageSummary {
        if (!dir.isDirectory) return PartitionUsageSummary()
        val downloads = File(dir, "downloads")
        val (_, dlBytes) = measureDirFiles(downloads)
        val legacyCount = downloads.listFiles()?.count { it.isFile && it.name.endsWith(".dl") } ?: 0
        val newCount = File(downloads, DOWNLOAD_RECORDS_DIR).listFiles()?.count {
            it.isDirectory && File(it, "state.json").isFile
        } ?: 0
        val (_, cacheBytes) = measureDirFiles(File(dir, "cache"))
        val pendingCount = countUnconfirmedEvents(File(dir, "pending_events.json"))
        val queueCount = countEnvelopeArray(File(dir, "queue.json"), "items")
        val searchCount = countEnvelopeArray(File(dir, "search_history.json"), "queries")
        return PartitionUsageSummary(
            downloadFileCount = legacyCount + newCount,
            downloadBytes = dlBytes,
            cacheBytes = cacheBytes,
            pendingEventCount = pendingCount,
            queueItemCount = queueCount,
            searchHistoryCount = searchCount,
        )
    }

    private fun measureDirFiles(dir: File): Pair<Int, Long> {
        if (!dir.isDirectory) return 0 to 0L
        var count = 0
        var bytes = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val files = current.listFiles() ?: continue
            for (f in files) {
                if (f.isDirectory) {
                    stack.addLast(f)
                } else if (f.isFile) {
                    count += 1
                    bytes += f.length().coerceAtLeast(0L)
                }
            }
        }
        return count to bytes
    }

    private fun countUnconfirmedEvents(file: File): Int = runCatching {
        val events = SimpleJson.parseObject(file.readText(Charsets.UTF_8))["events"] as? List<*>
        events.orEmpty().count { (it as? Map<*, *>)?.get("status") != PlayEventStatus.CONFIRMED.name }
    }.getOrDefault(0)

    private fun countEnvelopeArray(file: File, key: String): Int {
        if (!file.isFile) return 0
        return try {
            val obj = SimpleJson.parseObject(file.readText(Charsets.UTF_8))
            (obj[key] as? List<*>)?.size ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun newEnvelope(key: PartitionKey): LinkedHashMap<String, Any?> = linkedMapOf(
        "instanceId" to key.instanceId,
        "userId" to key.userId,
    )

    private fun readPartitionEnvelope(file: File, expected: PartitionKey): Map<String, Any?>? {
        if (!file.isFile) return null
        return try {
            val obj = SimpleJson.parseObject(file.readText(Charsets.UTF_8))
            if (obj["instanceId"] as? String != expected.instanceId ||
                obj["userId"] as? String != expected.userId
            ) {
                null
            } else {
                obj
            }
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        val CACHE_TRACK_ID = Regex("[0-9a-f]{64}")
        const val DOWNLOAD_RECORDS_DIR = "tracks-v1"
        const val MAX_SEARCH_HISTORY = 30
    }
}
