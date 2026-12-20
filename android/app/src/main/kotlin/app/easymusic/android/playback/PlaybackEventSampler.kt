package app.easymusic.android.playback

import app.easymusic.android.partition.EffectivePlayProgress
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.QueueSnapshot
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 只依据播放器报告的连续实际进度累计收听，调用者在跳转、暂停和重新准备时切断采样跨度。 */
internal class PlaybackEventSampler(
    private val monotonicNanos: () -> Long,
) {
    private data class Sample(val itemId: String, val positionMs: Long, val elapsedNanos: Long)

    private var previous: Sample? = null

    fun discontinuity() {
        previous = null
    }

    fun observe(queue: QueueSnapshot, positionMs: Long, durationMs: Long): QueueSnapshot {
        val item = queue.currentItem ?: return queue
        val current = Sample(item.itemId, positionMs, monotonicNanos())
        val before = previous
        previous = current
        if (before?.itemId != item.itemId) return queue
        val progress = queue.effectivePlay?.takeIf { it.itemId == item.itemId }
            ?: EffectivePlayProgress(item.itemId)
        if (progress.eventGenerated) return queue
        val advance = current.positionMs - before.positionMs
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(current.elapsedNanos - before.elapsedNanos)
        // 进度不前进代表等待；超出真实时间及轮询误差的跳变也不能当作收听。
        if (advance <= 0 || elapsedMs <= 0 || advance - elapsedMs > POSITION_TOLERANCE_MS) return queue
        val listenedMs = (progress.listenedMs + minOf(advance, elapsedMs)).coerceAtMost(LISTEN_THRESHOLD_MS)
        val halfReached = durationMs > 0 && positionMs >= durationMs / 2 + durationMs % 2
        val effective = listenedMs >= LISTEN_THRESHOLD_MS || halfReached
        val next = queue.copy(effectivePlay = progress.copy(listenedMs = listenedMs, eventGenerated = effective))
        if (!effective) return next
        val event = PendingPlayEvent(
            eventId = UUID.randomUUID().toString(),
            trackId = item.trackId,
            playedAtUtc = Instant.now().toString(),
            durationMs = listenedMs,
        )
        return next.copy(pendingEffectivePlays = next.pendingEffectivePlays + event)
    }

    private companion object {
        const val LISTEN_THRESHOLD_MS = 30_000L
        const val POSITION_TOLERANCE_MS = 250L
    }
}
