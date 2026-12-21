package app.easymusic.android.ui

import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.playhistory.PlayEventCoordinator
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** 首页预览最多回看三页，完整历史仍在历史页分页浏览。 */
internal suspend fun loadRecentTracks(
    events: PlayEventCoordinator,
    catalog: CatalogBrowser,
    epoch: Long,
    profile: SavedServerProfile,
): ScopedCallResult<List<PlaybackTrack>> {
    val tracks = mutableListOf<PlaybackTrack>()
    val seenTracks = mutableSetOf<String>()
    val seenCursors = mutableSetOf<String>()
    var cursor: String? = null
    for (pageIndex in 0 until 3) {
        coroutineContext.ensureActive()
        val page = when (val result = events.loadHistory(epoch, profile, limit = 24, cursor = cursor)) {
            is ScopedCallResult.Success -> result.value
            is ScopedCallResult.Failure -> return result
            ScopedCallResult.StaleDiscarded -> return ScopedCallResult.StaleDiscarded
        }
        for (record in page.items) {
            if (!seenTracks.add(record.trackId)) continue
            coroutineContext.ensureActive()
            when (val result = catalog.loadTrackDetail(epoch, profile, record.trackId)) {
                is ScopedCallResult.Success -> {
                    if (result.value.status == "active") tracks.add(PlaybackTrack.fromMemberTrack(result.value))
                }
                is ScopedCallResult.Failure -> {
                    val error = result.error
                    if (error !is ApiError.HttpFailure || error.status !in setOf(404, 410, 503)) return result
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
