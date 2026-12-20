package app.easymusic.android.lyrics

import CatalogLyricLine
import CatalogLyrics

const val LYRIC_OFFSET_STEP_MS = 100L
const val MAX_LYRIC_OFFSET_MS = 30_000L

sealed interface LyricDocument {
    data object Missing : LyricDocument
    data class Plain(val text: String) : LyricDocument
    data class Timed(val moments: List<LyricMoment>) : LyricDocument {
        fun activeIndex(positionMs: Long, offsetMs: Long): Int {
            val index = moments.binarySearchBy(lyricPosition(positionMs, offsetMs)) { it.atMs }
            // 未命中时，二分查找返回负的插入点再减一。
            return if (index >= 0) index else -index - 2
        }
    }
}

data class LyricMoment(val atMs: Long, val lines: List<LyricText>)

data class LyricText(val text: String, val words: List<LyricWord>)

data class LyricWord(val atMs: Long, val start: Int, val endExclusive: Int)

fun CatalogLyrics?.playbackLyrics(): LyricDocument {
    if (this == null) return LyricDocument.Missing
    // 服务已在结构化时间上应用源 LRC offset。在客户端只应用用户调节值。
    val timed = lines.orEmpty()
        .filter { it.atMs >= 0L && it.text.isNotBlank() }
        .groupBy { it.atMs }
        .toSortedMap()
        .map { (atMs, lines) -> LyricMoment(atMs, lines.map { it.toLyricText() }) }
    if (timed.isNotEmpty()) return LyricDocument.Timed(timed)

    val plain = value.lineSequence()
        .map { RAW_HEADER.replace(it.trim().removePrefix("\uFEFF"), "") }
        .map { RAW_WORD_MARK.replace(RAW_LINE_MARKS.replace(it, ""), "").trim() }
        .joinToString("\n")
        .trim()
    return if (plain.isEmpty()) LyricDocument.Missing else LyricDocument.Plain(plain)
}

private fun CatalogLyricLine.toLyricText(): LyricText {
    val spans = ArrayList<LyricWord>()
    var nextChar = 0
    var previousTime = 0L
    for (word in words.orEmpty()) {
        val start = text.indexOf(word.text, nextChar)
        if (word.text.isEmpty() || start < 0 || word.atMs < previousTime) {
            // 逐字信息不完整时保留整行原文，避免丢失标点、空格或可读文本。
            return LyricText(text, emptyList())
        }
        nextChar = start + word.text.length
        previousTime = word.atMs
        spans += LyricWord(word.atMs, start, nextChar)
    }
    return LyricText(text, spans)
}

fun lyricPosition(positionMs: Long, offsetMs: Long): Long {
    val offset = offsetMs.coerceIn(-MAX_LYRIC_OFFSET_MS, MAX_LYRIC_OFFSET_MS)
    val upper = Long.MAX_VALUE - offset.coerceAtLeast(0)
    return positionMs.coerceIn(0L, upper) + offset
}

fun seekPositionForLyric(atMs: Long, offsetMs: Long): Long {
    val offset = offsetMs.coerceIn(-MAX_LYRIC_OFFSET_MS, MAX_LYRIC_OFFSET_MS)
    return lyricPosition(atMs, -offset).coerceAtLeast(0L)
}

private val RAW_HEADER = Regex("""^\[[A-Za-z]+:[^\[\]]*]$""")
private val RAW_LINE_MARKS = Regex("""^(?:\[\d{1,4}:[^\[\]]*]\s*)+""")
private val RAW_WORD_MARK = Regex("""<\d{1,4}:[^<>]*>""")
private val CREDIT_PREFIX = Regex(
    """^(词|曲|作词|作曲|编曲|制作人|混音|母带|吉他|钢琴|弦乐|和声|录音|监制|演唱|Lyrics|Composer|Arranger|Producer)\s*[：:]""",
    RegexOption.IGNORE_CASE,
)

/**
 * 方向 A（ADR 0010）：将开头制作信息（词/曲/编曲/制作人或「歌名 - 歌手」）从主高亮流分离。
 */
data class SplitLyricsResult(
    val credits: List<String>,
    val body: List<LyricMoment>,
)

fun splitCreditMoments(
    title: String,
    artist: String,
    moments: List<LyricMoment>,
): SplitLyricsResult {
    val credits = mutableListOf<String>()
    val normalizedTitle = title.trim().lowercase()
    val normalizedArtist = artist.trim().lowercase()
    var cursor = 0
    while (cursor < moments.size && cursor < 6) {
        val text = moments[cursor].lines.firstOrNull()?.text?.trim().orEmpty()
        val lower = text.lowercase()
        val isTitleHeader = lower.contains(" - ") &&
            ((normalizedTitle.isNotEmpty() && lower.startsWith(normalizedTitle)) ||
                (normalizedArtist.isNotEmpty() && lower.contains(normalizedArtist)))
        if (text.isNotEmpty() && (CREDIT_PREFIX.containsMatchIn(text) || isTitleHeader)) {
            credits += text
            cursor++
        } else {
            break
        }
    }
    return if (cursor > 0 && cursor < moments.size) {
        SplitLyricsResult(credits = credits, body = moments.drop(cursor))
    } else {
        SplitLyricsResult(credits = emptyList(), body = moments)
    }
}

fun isInLyricIntro(
    moments: List<LyricMoment>,
    positionMs: Long,
    offsetMs: Long,
): Boolean {
    val firstAt = moments.firstOrNull()?.atMs ?: return false
    val current = lyricPosition(positionMs, offsetMs)
    return firstAt >= 4_000L && current < firstAt
}
