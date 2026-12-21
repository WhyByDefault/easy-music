package app.easymusic.android.ui

import app.easymusic.android.playback.PlaybackTrack

/** 按曲目身份挑选未出现在最近播放和当前浮岛的曲库曲目。 */
internal fun homeCatalogSelection(
    catalog: List<PlaybackTrack>,
    recent: List<PlaybackTrack>,
    currentId: String?,
): List<PlaybackTrack> {
    val excluded = recent.mapTo(mutableSetOf()) { it.trackId }
    return catalog.distinctBy { it.trackId }
        .filter { it.trackId !in excluded && it.trackId != currentId }
        .take(5)
}
