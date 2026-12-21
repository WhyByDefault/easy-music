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
    """^(词|曲|作词|作曲|编曲|(?:音乐)?制作(?:人|发行)?|(?:音乐)?出品(?:发行)?(?:公司)?|发行(?:公司)?|配唱(?:制作人)?|混音(?:师)?|母带(?:处理|版权公司)?|吉他|钢琴|键盘|贝[斯司]|鼓|弦乐|和声|(?:人声)?录音(?:棚|师|助理)?|人声编辑|监制|演唱|Lyrics|Lyricist|Composer|Arranger|Producer|Mixing|Mastering|Recording|Bass|Guitar|Piano|Drums|Strings|Backing Vocals)\s*[：:]""",
    RegexOption.IGNORE_CASE,
)
private val TITLE_ARTIST_SEPARATOR = Regex("""\s+[-–—]\s+""")
private val RIGHTS_NOTICE_PREFIX = Regex("""^(?:[【［\[]\s*)?(?:未经著作权人许可|未经版权方许可)""")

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
    while (cursor < moments.size) {
        val moment = moments[cursor]
        // 部分源将提供方名称当作曲名和歌手。首行的标题格式需由紧随其后的职务行佐证。
        val sourceHeader = cursor == 0 && moment.lines.size == 1 &&
            TITLE_ARTIST_SEPARATOR.split(moment.lines.single().text.trim(), limit = 2).let {
                it.size == 2 && it.all { part -> part.isNotBlank() && part.length <= 80 }
            } && moments.getOrNull(1)?.lines?.let { lines ->
                lines.isNotEmpty() && lines.all { CREDIT_PREFIX.containsMatchIn(it.text.trim()) }
            } == true
        // 一个时间点可能同时包含演唱正文和译文，只有整组都是制作信息时才移出时间轴。
        if (moment.lines.isEmpty() || !moment.lines.all { line ->
                val text = line.text.trim()
                val header = TITLE_ARTIST_SEPARATOR.split(text.lowercase(), limit = 2)
                sourceHeader || CREDIT_PREFIX.containsMatchIn(text) || (header.size == 2 &&
                    header[0] == normalizedTitle && header[1] == normalizedArtist)
            }) break
        credits += moment.lines.map { it.text.trim() }
        cursor++
    }
    // 尾部权利声明作为可查看的制作信息保留，避免最后一个时间点高亮整段声明。
    var bodyEnd = moments.size
    while (bodyEnd > cursor && moments[bodyEnd - 1].lines.let { lines ->
            lines.isNotEmpty() && lines.all { RIGHTS_NOTICE_PREFIX.containsMatchIn(it.text.trim()) }
        }) {
        bodyEnd--
    }
    if (cursor == bodyEnd) return SplitLyricsResult(credits = emptyList(), body = moments)
    credits += moments.subList(bodyEnd, moments.size).flatMap { moment -> moment.lines.map { it.text.trim() } }
    return SplitLyricsResult(credits = credits, body = moments.subList(cursor, bodyEnd))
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
