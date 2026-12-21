package app.easymusic.android.ui

import MemberTrack
import PlayEventPage
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.ScopedCallResult

/** 首页预览最多回看三页，完整历史仍在历史页分页浏览。 */
internal fun loadRecentTracks(
    loadHistory: (String?) -> ScopedCallResult<PlayEventPage>,
    loadTrack: (String) -> ScopedCallResult<MemberTrack>,
    checkActive: () -> Unit,
): ScopedCallResult<List<PlaybackTrack>> {
    val tracks = mutableListOf<PlaybackTrack>()
    val seenTracks = mutableSetOf<String>()
    val seenCursors = mutableSetOf<String>()
    var cursor: String? = null
    for (pageIndex in 0 until 3) {
        checkActive()
        val page = when (val result = loadHistory(cursor)) {
            is ScopedCallResult.Success -> result.value
            is ScopedCallResult.Failure -> return result
            ScopedCallResult.StaleDiscarded -> return ScopedCallResult.StaleDiscarded
        }
        for (record in page.items) {
            if (!seenTracks.add(record.trackId)) continue
            checkActive()
            when (val result = loadTrack(record.trackId)) {
                is ScopedCallResult.Success -> {
                    if (result.value.status == "active") tracks.add(PlaybackTrack.fromMemberTrack(result.value))
                }
                is ScopedCallResult.Failure -> {
                    val error = result.error
                    if (error !is ApiError.HttpFailure || error.status !in setOf(404, 410)) return result
                }
                ScopedCallResult.StaleDiscarded -> return ScopedCallResult.StaleDiscarded
            }
            if (tracks.size == 6) return ScopedCallResult.Success(tracks)
        }
        val next = page.nextCursor ?: break
        if (!seenCursors.add(next)) break
        cursor = next
    }
    return ScopedCallResult.Success(tracks)
}
