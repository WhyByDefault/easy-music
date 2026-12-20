import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.playback.PlaybackEventSampler
import app.easymusic.android.playback.selectItem
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

fun main() {
    val item = QueueItem("queue-item", "track-a", "测试曲目", "测试歌手")
    val initial = QueueSnapshot(listOf(item), currentIndex = 0)
    var tickMs = 0L
    val sampler = PlaybackEventSampler { TimeUnit.MILLISECONDS.toNanos(tickMs) }

    var queue = sampler.observe(initial, 0, 120_000)
    tickMs += 29_999
    queue = sampler.observe(queue, 29_999, 120_000)
    check(queue.pendingEffectivePlays.isEmpty() && queue.effectivePlay?.listenedMs == 29_999L)
    tickMs++
    queue = sampler.observe(queue, 30_000, 120_000)
    val first = queue.pendingEffectivePlays.single()
    check(first.trackId == item.trackId && first.durationMs == 30_000L)
    UUID.fromString(first.eventId)
    Instant.parse(first.playedAtUtc)
    tickMs += 30_000
    check(sampler.observe(queue, 60_000, 120_000) == queue)

    sampler.discontinuity()
    queue = sampler.observe(initial, 0, 15_001)
    tickMs += 7_500
    queue = sampler.observe(queue, 7_500, 15_001)
    check(queue.pendingEffectivePlays.isEmpty())
    tickMs++
    queue = sampler.observe(queue, 7_501, 15_001)
    check(queue.pendingEffectivePlays.single().durationMs == 7_501L)

    sampler.discontinuity()
    queue = sampler.observe(initial, 0, 120_000)
    tickMs += 10_000
    queue = sampler.observe(queue, 10_000, 120_000)
    sampler.discontinuity() // 暂停，不能把停留期间算进去。
    tickMs += 40_000
    queue = sampler.observe(queue, 10_000, 120_000)
    check(queue.effectivePlay?.listenedMs == 10_000L)
    sampler.discontinuity() // 拖至过半，位置本身不生成事件。
    queue = sampler.observe(queue, 61_000, 120_000)
    check(queue.pendingEffectivePlays.isEmpty())
    tickMs += 15_000
    queue = sampler.observe(queue, 61_000, 120_000)
    check(queue.pendingEffectivePlays.isEmpty() && queue.effectivePlay?.listenedMs == 10_000L)
    tickMs += 500
    queue = sampler.observe(queue, 100_000, 120_000)
    check(queue.pendingEffectivePlays.isEmpty()) // 异常跳变或仍在定位。
    tickMs += 100
    queue = sampler.observe(queue, 100_100, 120_000)
    check(queue.pendingEffectivePlays.single().durationMs == 10_100L)

    // 同队列项重播开始新轮次，上一轮待转存事件不丢失。
    val pending = queue.pendingEffectivePlays.single()
    sampler.discontinuity()
    queue = sampler.observe(queue.selectItem(item.itemId), 0, 10_000)
    tickMs += 5_000
    queue = sampler.observe(queue, 5_000, 10_000)
    check(queue.pendingEffectivePlays.size == 2 && queue.pendingEffectivePlays.first() == pending)
    check(queue.pendingEffectivePlays.last().eventId != pending.eventId)
    println("PlaybackEventSamplerCheck PASSED（时间、过半、暂停、拖动、重复采样与重播）")
}
