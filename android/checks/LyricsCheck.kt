import app.easymusic.android.lyrics.LyricDocument
import app.easymusic.android.lyrics.playbackLyrics
import app.easymusic.android.lyrics.seekPositionForLyric

fun main() {
    val synced = CatalogLyrics(
        value = "[offset:5000]",
        source = "sidecar",
        lines = listOf(
            CatalogLyricLine(4_200L, "晚安", null),
            CatalogLyricLine(1_400L, "听，晚 风", listOf(CatalogLyricWord(1_400L, "晚 "), CatalogLyricWord(1_900L, "风"))),
            CatalogLyricLine(1_400L, "Night breeze", null),
            CatalogLyricLine(8_200L, "坏逐字仍可读", listOf(CatalogLyricWord(8_201L, "找不到"))),
            CatalogLyricLine(9_100L, "", null),
        ),
    ).playbackLyrics() as LyricDocument.Timed

    check(synced.moments.map { it.atMs } == listOf(1_400L, 4_200L, 8_200L))
    val bilingual = synced.moments.first().lines
    check(bilingual.map { it.text } == listOf("听，晚 风", "Night breeze"))
    check(bilingual.first().words.map { it.endExclusive } == listOf(4, 5))
    check(bilingual.first().words.map { it.atMs } == listOf(1_400L, 1_900L))
    check(bilingual.last().words.isEmpty())
    check(synced.moments.last().lines.single().words.isEmpty())

    // 源 offset 已体现在结构化时间中，仅偏移当前端的用户选择。
    check(synced.activeIndex(1_399L, 0L) == -1)
    check(synced.activeIndex(1_400L, 0L) == 0)
    check(synced.activeIndex(1_300L, 100L) == 0)
    check(synced.activeIndex(1_400L, -100L) == -1)
    check(synced.activeIndex(4_300L, -100L) == 1)
    check(synced.activeIndex(Long.MAX_VALUE, 100L) == synced.moments.lastIndex)
    check(seekPositionForLyric(1_400L, 100L) == 1_300L)
    check(seekPositionForLyric(1_400L, -100L) == 1_500L)
    check(seekPositionForLyric(0L, 100L) == 0L)

    val mixed = CatalogLyrics(
        value = "[ar:未知]\n[00:12.xx]<00:12.12>仍能阅读\n没有时间的文本",
        source = "embedded",
        lines = emptyList(),
    ).playbackLyrics() as LyricDocument.Plain
    check(mixed.text == "仍能阅读\n没有时间的文本")
    check(CatalogLyrics("[offset:bad]", "embedded", null).playbackLyrics() == LyricDocument.Missing)
    check((null as CatalogLyrics?).playbackLyrics() == LyricDocument.Missing)
    println("歌词时间、双语分组、逐字降级、偏移与缺失检查通过")
}
