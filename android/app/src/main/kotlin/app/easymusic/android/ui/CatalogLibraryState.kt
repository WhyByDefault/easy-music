package app.easymusic.android.ui

import MemberCatalogGroup
import MemberTrack
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.easymusic.android.catalog.CatalogBrowseTab
import app.easymusic.android.catalog.CatalogGroupKind
import app.easymusic.android.catalog.TrackFilter

internal val CatalogBrowseTab.groupKind: CatalogGroupKind?
    get() = when (this) {
        CatalogBrowseTab.TRACKS -> null
        CatalogBrowseTab.ARTISTS -> CatalogGroupKind.ARTIST
        CatalogBrowseTab.ALBUMS -> CatalogGroupKind.ALBUM
        CatalogBrowseTab.GENRES -> CatalogGroupKind.GENRE
        CatalogBrowseTab.FOLDERS -> CatalogGroupKind.FOLDER
    }

/** 一次下钻或搜索对应一个独立列表，返回时沿用其已加载分页和位置。 */
internal class CatalogLibraryPage(
    val tab: CatalogBrowseTab,
    val groupKind: CatalogGroupKind? = null,
    val group: MemberCatalogGroup? = null,
    val query: String? = null,
    val fuzzy: Boolean = false,
) {
    val filter: TrackFilter
        get() = when (groupKind) {
            CatalogGroupKind.ARTIST -> TrackFilter(artistId = group?.id)
            CatalogGroupKind.ALBUM -> TrackFilter(albumId = group?.id)
            CatalogGroupKind.GENRE -> TrackFilter(genreId = group?.id)
            CatalogGroupKind.FOLDER -> TrackFilter(folderId = group?.id)
            null -> TrackFilter()
        }
    val showsTracks = query != null || tab == CatalogBrowseTab.TRACKS || group != null
    val showsGroups = query == null && (groupKind == CatalogGroupKind.FOLDER || group == null && tab.groupKind != null)
    val isAlbum = groupKind == CatalogGroupKind.ALBUM
    val source = when {
        query != null -> listOf("catalog", "search", query, fuzzy.toString())
        group != null -> listOf("catalog", groupKind?.name.orEmpty(), group.id)
        else -> listOf("catalog", tab.name)
    }.joinToString("\u0000")

    val scroll = LazyListState()
    var recordHistory = false
    var initialized by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var tracks by mutableStateOf(emptyList<MemberTrack>())
    var groups by mutableStateOf(emptyList<MemberCatalogGroup>())
    var albums by mutableStateOf(emptyList<MemberCatalogGroup>())
    var trackCursor by mutableStateOf<String?>(null)
    var groupCursor by mutableStateOf<String?>(null)
    var trackTotal by mutableStateOf<Long?>(null)
    var groupTotal by mutableStateOf<Long?>(null)
    var trackFailure by mutableStateOf<String?>(null)
    var groupFailure by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var playFailure by mutableStateOf<String?>(null)
}

/** 由工作区在当前账号分区内持有，离开曲库取消请求而保留已加载视图。 */
internal class CatalogLibraryState {
    private val roots = CatalogBrowseTab.entries.associateWith { CatalogLibraryPage(it) }
    private var path by mutableStateOf(listOf(roots.getValue(CatalogBrowseTab.TRACKS)))
    val page get() = path.last()
    val canGoBack get() = path.size > 1
    var searchInput by mutableStateOf("")
    var fuzzyEnabled by mutableStateOf(false)
    var consumedFocusSignal by mutableStateOf(0)
    val offlineScroll = LazyListState()
    val albumPreviews = mutableStateMapOf<String, MemberTrack?>()
    var wasOffline = false

    fun select(tab: CatalogBrowseTab) {
        path = listOf(roots.getValue(tab))
        searchInput = ""
        fuzzyEnabled = false
    }

    fun open(kind: CatalogGroupKind, group: MemberCatalogGroup) {
        path = path + CatalogLibraryPage(page.tab, kind, group)
    }

    fun search(query: String, fuzzy: Boolean): CatalogLibraryPage {
        if (page.query != null) path = path.dropLast(1)
        val result = CatalogLibraryPage(page.tab, query = query, fuzzy = fuzzy)
        path = path + result
        return result
    }

    fun back() {
        if (canGoBack) path = path.dropLast(1)
        searchInput = page.query.orEmpty()
        fuzzyEnabled = page.fuzzy
    }

    fun invalidateOnline() {
        (roots.values + path).forEach { it.initialized = false }
        albumPreviews.clear()
    }
}
