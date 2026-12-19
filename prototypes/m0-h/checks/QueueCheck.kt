import app.easymusic.android.QueueSnapshot

fun main() {
    val order = intArrayOf(0, 1, 3)
    for (ms in listOf(0, 30_000, 239_999, 240_000, 240_001)) {
        val encoded = QueueSnapshot(1, ms, order).encode()
        val restored = checkNotNull(QueueSnapshot.decode(encoded, 0..3))
        check(restored.song == 1 && restored.order.contentEquals(order))
        check(restored.positionMs == minOf(ms, 240_000))
    }
    check(QueueSnapshot.decode("1,240001,0,1,3", 0..3)?.positionMs == 240_000)
    check(QueueSnapshot.decode("1,0,0,3", 0..3) == null)
    check(QueueSnapshot.decode("1,0,x,1", 0..3) == null)
    check(QueueSnapshot.decode("1,0,1,4", 0..3) == null)
    println("队列快照边界与异常输入检查通过")
}
