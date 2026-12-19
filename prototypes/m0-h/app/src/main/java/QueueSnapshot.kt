package app.easymusic.android

/** 样板曲目统一为四分钟。允许滑块停在末端，恢复时保持暂停。 */
data class QueueSnapshot(val song: Int, val positionMs: Int, val order: IntArray) {
    fun encode() = (intArrayOf(song, positionMs.coerceIn(0, 240_000)) + order).joinToString(",")

    companion object {
        fun decode(raw: String?, tracks: IntRange): QueueSnapshot? {
            val values = raw?.split(",")?.map { it.toIntOrNull() ?: return null } ?: return null
            if (values.size < 3) return null
            val order = values.drop(2)
            if (values[0] !in order || order.any { it !in tracks }) return null
            return QueueSnapshot(values[0], values[1].coerceIn(0, 240_000), order.toIntArray())
        }
    }
}
