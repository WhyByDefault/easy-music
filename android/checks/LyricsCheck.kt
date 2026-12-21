import app.easymusic.android.lyrics.LyricDocument
import app.easymusic.android.lyrics.playbackLyrics
import app.easymusic.android.lyrics.seekPositionForLyric
import app.easymusic.android.lyrics.splitCreditMoments
import app.easymusic.android.lyrics.isInLyricIntro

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

    // 准生产《借》的制作信息超过六行，并在首句前包括键盘、母带及录音相关职务。
    val credits = listOf("借 - 毛不易", "作词 : 毛不易", "编曲 : 赵兆", "键盘 : 赵兆", "贝斯 : 韩阳",
        "鼓 : 武勇恒", "母带 : Joe LaPorta", "录音棚 : Studio", "人声录音 : 李杨", "人声编辑 : 李杨",
        "录音助理 : 郭舒文", "制作发行 : 哇唧唧哇")
    val firstSungAt = 20_000L
    val withCredits = CatalogLyrics("", "embedded", credits.mapIndexed { index, line ->
        CatalogLyricLine(index * 1000L, line, null)
    } + CatalogLyricLine(firstSungAt, "借一盏午夜街头 昏黄灯光", null) +
        CatalogLyricLine(firstSungAt, "Borrow a light", null) +
        CatalogLyricLine(24_000L, "鼓：歌词正文中的一行", null)).playbackLyrics() as LyricDocument.Timed
    val split = splitCreditMoments("借", "毛不易", withCredits.moments)
    check(split.credits == credits)
    check(split.body.first().lines.size == 2 && split.body.size == 2)
    check(isInLyricIntro(split.body, firstSungAt - 1, 0L))
    check(!isInLyricIntro(split.body, firstSungAt - 100, 100L))
    val ambiguous = withCredits.moments.first().copy(lines = listOf(
        withCredits.moments.first().lines.single().copy(text = "借 - 夜色里"),
        split.body.first().lines.last(),
    ))
    check(splitCreditMoments("借", "毛不易", listOf(ambiguous) + split.body).credits.isEmpty())
    check(splitCreditMoments("借", "毛不易", withCredits.moments.take(credits.size)).credits.isEmpty())
    val vocalCredits = listOf("配唱制作人 : 何文锐", "音乐制作 : 哇唧唧哇", "出品 : 哇唧唧哇", "母带版权公司 : 哇唧唧哇")
    val rightsNotice = "【未经著作权人许可，不得翻唱翻录】"
    val withVocalCredits = CatalogLyrics("", "embedded", vocalCredits.mapIndexed { index, line ->
        CatalogLyricLine(index * 1000L, line, null)
    } + CatalogLyricLine(firstSungAt, "它来过 它走了", null) +
        CatalogLyricLine(22_000L, rightsNotice, null)).playbackLyrics() as LyricDocument.Timed
    val vocalSplit = splitCreditMoments("呓语", "毛不易", withVocalCredits.moments)
    check(vocalSplit.credits == vocalCredits + rightsNotice)
    check(vocalSplit.body.single().lines.single().text == "它来过 它走了")
    // 提供方将元数据写成 kuwo，实际标题仍出现在歌词首行。
    val sourceLines = listOf("追光者 - 岑宁儿 (Yoyo Sham)", "词：唐恬", "曲：马敬", "编曲：张艺", "制作人：张艺", "吉他：李明", "监制：陈明", "弦乐：乐团", "Bass：王明", "音乐出品发行公司：听见时代传媒")
    val sourceMoments = (sourceLines + "如果说你是海上的烟火").mapIndexed { index, line ->
        app.easymusic.android.lyrics.LyricMoment(index * 1000L, listOf(app.easymusic.android.lyrics.LyricText(line, emptyList())))
    }
    val sourceSplit = splitCreditMoments("kuwo", "kuwo", sourceMoments)
    check(sourceSplit.credits == sourceLines)
    check(sourceSplit.body.single().lines.single().text == "如果说你是海上的烟火")
    val ambiguousHeader = sourceMoments.take(1) + sourceMoments.takeLast(1)
    check(splitCreditMoments("kuwo", "kuwo", ambiguousHeader).credits.isEmpty())
    println("歌词时间、双语分组、逐字降级、偏移与缺失检查通过")
}
