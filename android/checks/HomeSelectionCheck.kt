import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.ui.homeCatalogSelection

fun main() {
    val tracks = (1..9).map { PlaybackTrack("track-$it", "同名歌曲", "艺人") }
    check(homeCatalogSelection(emptyList(), emptyList(), null).isEmpty())
    check(homeCatalogSelection(listOf(tracks[0]), emptyList(), tracks[0].trackId).isEmpty())
    check(homeCatalogSelection(listOf(tracks[0], tracks[0]), listOf(tracks[0]), null).isEmpty())
    check(homeCatalogSelection(tracks.take(3), listOf(tracks[0]), tracks[1].trackId) == listOf(tracks[2]))
    check(homeCatalogSelection(tracks + tracks, tracks.take(2), tracks[2].trackId) == tracks.subList(3, 8))
    println("首页曲库选听小库、同名曲目、当前曲目及最近播放去重检查通过")
}
