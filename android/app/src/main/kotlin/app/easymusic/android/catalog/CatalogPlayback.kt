package app.easymusic.android.catalog

import MemberTrack
import MemberCatalogGroup

/** 收集完整游标结果，保留服务端曲序；只在成功读完时交给播放队列。 */
fun collectPlayableTracks(
    initialTracks: List<MemberTrack>,
    initialCursor: String?,
    nextPage: (String) -> CatalogPageOutcome<MemberTrack>,
): CatalogPageOutcome<MemberTrack> {
    val tracks = initialTracks.associateByTo(LinkedHashMap()) { it.id }
    val seenCursors = HashSet<String>()
    var cursor = initialCursor
    var reloaded = false
    while (!cursor.isNullOrBlank()) {
        if (!seenCursors.add(cursor)) {
            return CatalogPageOutcome.Failure("后台返回了重复页，请重新播放全部")
        }
        when (val page = nextPage(cursor)) {
            is CatalogPageOutcome.Loaded -> {
                if (page.staleReloaded) {
                    if (reloaded) return CatalogPageOutcome.Failure("曲库仍在更新，请稍后重试")
                    reloaded = true
                    tracks.clear()
                    seenCursors.clear()
                }
                page.items.forEach { tracks.putIfAbsent(it.id, it) }
                cursor = page.nextCursor
            }
            is CatalogPageOutcome.Failure -> return page
            CatalogPageOutcome.StaleDiscarded -> return page
        }
    }
    val playable = tracks.values.filter { it.status == "active" }
    return if (playable.isEmpty()) {
        CatalogPageOutcome.Failure("当前结果没有可播放的曲目")
    } else {
        CatalogPageOutcome.Loaded(playable, nextCursor = null)
    }
}

/** 无 parentId 的接口返回所有层级；仅收集根目录，不将子目录混入一级导航。 */
fun collectRootFolders(
    nextPage: (String?) -> CatalogPageOutcome<MemberCatalogGroup>,
): CatalogPageOutcome<MemberCatalogGroup> {
    val roots = LinkedHashMap<String, MemberCatalogGroup>()
    val seenCursors = HashSet<String?>()
    var cursor: String? = null
    var reloaded = false
    do {
        if (!seenCursors.add(cursor)) return CatalogPageOutcome.Failure("后台返回了重复页，请重试")
        when (val page = nextPage(cursor)) {
            is CatalogPageOutcome.Loaded -> {
                if (page.staleReloaded) {
                    if (reloaded) return CatalogPageOutcome.Failure("曲库仍在更新，请稍后重试")
                    reloaded = true
                    roots.clear()
                    seenCursors.clear()
                }
                page.items.filter { it.parentId.isNullOrBlank() }.forEach { roots.putIfAbsent(it.id, it) }
                cursor = page.nextCursor
            }
            is CatalogPageOutcome.Failure -> return page
            CatalogPageOutcome.StaleDiscarded -> return page
        }
    } while (!cursor.isNullOrBlank())
    return CatalogPageOutcome.Loaded(roots.values.toList(), nextCursor = null, total = roots.size.toLong())
}
