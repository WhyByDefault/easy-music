package app.easymusic.android.playback

import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueRepeatMode
import app.easymusic.android.partition.QueueSnapshot
import java.util.UUID

internal fun PlaybackTrack.newQueueItem(localOnly: Boolean) =
    QueueItem(UUID.randomUUID().toString(), trackId, title, artist, album, coverId, localOnly)

internal fun QueueItem.toPlaybackTrack() = PlaybackTrack(trackId, title, artist, album, coverId)

internal fun QueueSnapshot.selectItem(itemId: String): QueueSnapshot {
    val index = items.indexOfFirst { it.itemId == itemId }
    if (index < 0) return this
    return copy(currentIndex = index, positionMs = 0L, durationMs = 0L, effectivePlay = null)
}

internal fun QueueSnapshot.setShuffle(enabled: Boolean): QueueSnapshot {
    val order = if (enabled) {
        val currentId = currentItem?.itemId
        listOfNotNull(currentId) + items.filterNot { it.itemId == currentId }.map { it.itemId }.shuffled()
    } else {
        emptyList()
    }
    return copy(shuffle = enabled, shuffleOrder = order)
}

internal fun QueueSnapshot.insert(item: QueueItem, next: Boolean): QueueSnapshot {
    val index = if (next) (currentIndex + 1).coerceIn(0, items.size) else items.size
    val order = if (shuffle && next) {
        shuffleOrder.toMutableList().apply { add(indexOf(currentItem?.itemId) + 1, item.itemId) }
    } else if (shuffle) {
        shuffleOrder + item.itemId
    } else {
        emptyList()
    }
    val nextItems = items.toMutableList().apply { add(index, item) }
    return copy(items = nextItems, currentIndex = currentIndex.coerceAtLeast(0), shuffleOrder = order)
}

internal fun QueueSnapshot.clearItems(): QueueSnapshot =
    copy(items = emptyList(), currentIndex = -1, positionMs = 0L, durationMs = 0L, shuffleOrder = emptyList(), effectivePlay = null)

internal fun QueueSnapshot.removeItem(itemId: String): QueueSnapshot {
    val remaining = items.filterNot { it.itemId == itemId }
    if (remaining.size == items.size) return this
    if (remaining.isEmpty()) return clearItems()
    val result = copy(items = remaining, shuffleOrder = shuffleOrder - itemId)
    if (itemId == currentItem?.itemId) {
        val successor = adjacentItemId(1) ?: adjacentItemId(-1) ?: remaining.first().itemId
        return result.selectItem(if (successor == itemId) remaining.first().itemId else successor)
    }
    return result.copy(currentIndex = remaining.indexOfFirst { it.itemId == currentItem?.itemId })
}

internal fun QueueSnapshot.removeTrack(trackId: String): QueueSnapshot {
    val retained = items.filterNot { it.trackId == trackId }
    if (retained.size == items.size) return this
    if (retained.isEmpty()) return clearItems()
    val retainedIds = retained.mapTo(HashSet()) { it.itemId }
    val updated = copy(items = retained, shuffleOrder = shuffleOrder.filter { it in retainedIds })
    val current = currentItem
    if (current != null && current.itemId in retainedIds) {
        return updated.copy(currentIndex = retained.indexOfFirst { it.itemId == current.itemId })
    }
    val next = items.drop(currentIndex + 1).firstOrNull { it.trackId != trackId } ?: retained.last()
    return updated.selectItem(next.itemId)
}

internal fun QueueSnapshot.moveItem(itemId: String, toIndex: Int): QueueSnapshot {
    val fromIndex = items.indexOfFirst { it.itemId == itemId }
    if (fromIndex < 0 || toIndex !in items.indices || fromIndex == toIndex) return this
    val reordered = items.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
    return copy(items = reordered, currentIndex = reordered.indexOfFirst { it.itemId == currentItem?.itemId })
}

internal fun QueueSnapshot.adjacentItemId(step: Int, autoAdvance: Boolean = false): String? {
    val current = currentItem?.itemId ?: return null
    if (autoAdvance && repeatMode == QueueRepeatMode.ONE) return current
    val index = if (shuffle) shuffleOrder.indexOf(current) else currentIndex
    val adjacentIndex = index + step
    val target = when {
        adjacentIndex in items.indices -> adjacentIndex
        repeatMode == QueueRepeatMode.ALL && (autoAdvance || items.size > 1) -> if (step > 0) 0 else items.lastIndex
        else -> return null
    }
    return if (shuffle) shuffleOrder.getOrNull(target) else items.getOrNull(target)?.itemId
}
