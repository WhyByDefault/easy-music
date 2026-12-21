package app.easymusic.android.ui

import app.easymusic.android.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.Dp
import app.easymusic.android.catalog.collectPlayableTracks
import app.easymusic.android.catalog.collectRootFolders
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.ui.components.TrackCoverThumbnail
import MemberCatalogGroup
import MemberTrack
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.catalog.CatalogBrowseTab
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.CatalogGroupKind
import app.easymusic.android.catalog.CatalogPageOutcome
import app.easymusic.android.catalog.CatalogQueryValidator
import app.easymusic.android.catalog.TrackFilter
import app.easymusic.android.catalog.mergeTrackPages
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.ui.components.EasyMusicTrackRow
import app.easymusic.android.ui.components.rememberTrackCover
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CATALOG_PAGE_SIZE = 12

@Composable
internal fun CatalogLibrarySection(
    state: CatalogLibraryState,
    coordinator: SessionCoordinator,
    catalogBrowser: CatalogBrowser,
    snapshot: ActiveSessionSnapshot,
    active: SavedServerProfile,
    playingTrackId: String?,
    onSnapshotChange: (ActiveSessionSnapshot) -> Unit,
    onPlayTrack: (List<MemberTrack>, Int, String, Boolean) -> Unit,
    onUnplayableTrack: ((MemberTrack) -> Unit)? = null,
    onEnqueueTrack: (MemberTrack, Boolean) -> Unit,
    onDownloadTrack: ((MemberTrack) -> Unit)?,
    onFavoriteTrack: ((MemberTrack) -> Unit)?,
    onAddToPlaylist: ((MemberTrack) -> Unit)?,
    onSwitchToAccountTab: () -> Unit,
    modifier: Modifier = Modifier,
    isOffline: Boolean,
    downloadedTracks: List<PlaybackTrack>,
    onPlayOffline: (List<PlaybackTrack>, Int, Boolean) -> Unit,
    downloadsAvailable: Boolean,
    onOpenDownloads: () -> Unit,
    focusSearchSignal: Int,
    favoriteTrackIds: Set<String>,
    favoriteBusyIds: Set<String>,
    allowBack: Boolean,
    reduceMotion: Boolean,
) {
    val context = LocalContext.current
    val page = state.page
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var searchFocused by remember { mutableStateOf(false) }
    var showFilters by remember { mutableStateOf(false) }
    var activeJob by remember(page) { mutableStateOf<Job?>(null) }
    var playJob by remember(page) { mutableStateOf<Job?>(null) }
    val online = !isOffline && active.health.allowsProtectedNetwork

    fun cancelPlay() {
        playJob?.cancel()
        playJob = null
        page.playFailure = null
    }
    fun cancelRequests() {
        activeJob?.cancel()
        activeJob = null
        page.loading = false
        cancelPlay()
    }
    DisposableEffect(page, online) {
        onDispose { cancelRequests() }
    }
    fun accept(outcome: CatalogPageOutcome<*>) {
        if (outcome is CatalogPageOutcome.Failure && outcome.reauthRequired) onSnapshotChange(coordinator.currentSnapshot())
    }

    fun load(appendTracks: Boolean = false, appendGroups: Boolean = false, recordHistory: Boolean = page.recordHistory) {
        if (!online) return
        cancelRequests()
        page.loading = true
        if (!appendTracks && !appendGroups) page.notice = null
        val epoch = snapshot.epoch
        activeJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // 子目录与目录树曲目独立分页；一方失败仍保留另一方结果。
                if (page.showsGroups && !appendTracks) {
                    val kind = page.groupKind ?: requireNotNull(page.tab.groupKind)
                    val outcome = withContext(Dispatchers.IO) {
                        if (kind == CatalogGroupKind.FOLDER && page.group == null) {
                            collectRootFolders { cursor ->
                                ensureActive()
                                catalogBrowser.loadGroupsPage(epoch, active, kind, limit = 100, cursor = cursor)
                            }
                        } else {
                            catalogBrowser.loadGroupsPage(epoch, active, kind,
                                parentId = page.group?.id, limit = CATALOG_PAGE_SIZE, cursor = if (appendGroups) page.groupCursor else null)
                        }
                    }
                    if (!coordinator.isCurrent(epoch, active.partitionKey)) return@launch
                    when (outcome) {
                        is CatalogPageOutcome.Loaded -> {
                            page.groups = if (appendGroups && !outcome.staleReloaded)
                                (page.groups + outcome.items).distinctBy { it.id } else outcome.items
                            page.groupCursor = outcome.nextCursor
                            page.groupTotal = outcome.total
                            page.groupFailure = null
                            page.notice = outcome.notice
                        }
                        is CatalogPageOutcome.Failure -> page.groupFailure = outcome.detail
                        CatalogPageOutcome.StaleDiscarded -> return@launch
                    }
                    accept(outcome)
                }
                if (page.showsTracks && !appendGroups) {
                    val outcome = withContext(Dispatchers.IO) {
                        val cursor = if (appendTracks) page.trackCursor else null
                        if (page.query == null) catalogBrowser.loadTracksPage(epoch, active, page.filter, limit = CATALOG_PAGE_SIZE, cursor = cursor)
                        else catalogBrowser.searchTracksPage(epoch, active, page.query, page.fuzzy, limit = CATALOG_PAGE_SIZE, cursor = cursor, recordHistory = recordHistory)
                    }
                    if (!coordinator.isCurrent(epoch, active.partitionKey)) return@launch
                    when (outcome) {
                        is CatalogPageOutcome.Loaded -> {
                            page.tracks = if (appendTracks && !outcome.staleReloaded)
                                mergeTrackPages(page.tracks, outcome.items) else outcome.items
                            page.trackCursor = outcome.nextCursor
                            page.trackTotal = outcome.total
                            page.trackFailure = null
                            page.notice = outcome.notice ?: page.notice
                            if (recordHistory && page.query != null) {
                                page.recordHistory = false
                                onSnapshotChange(coordinator.currentSnapshot())
                            }
                        }
                        is CatalogPageOutcome.Failure -> page.trackFailure = outcome.detail
                        CatalogPageOutcome.StaleDiscarded -> return@launch
                    }
                    accept(outcome)
                }
                if (!appendTracks && !appendGroups && page.group == null && page.query == null &&
                    page.tab == CatalogBrowseTab.TRACKS && page.trackFailure == null) {
                    val albums = withContext(Dispatchers.IO) {
                        catalogBrowser.loadGroupsPage(epoch, active, CatalogGroupKind.ALBUM, limit = 6)
                    }
                    if (!coordinator.isCurrent(epoch, active.partitionKey)) return@launch
                    if (albums is CatalogPageOutcome.Loaded) page.albums = albums.items.distinctBy { it.id }
                    accept(albums)
                }
                page.initialized = true
            } finally {
                if (activeJob === coroutineContext[Job]) {
                    page.loading = false
                    activeJob = null
                }
            }
        }
        activeJob?.start()
    }
    LaunchedEffect(page, online) {
        if (!online) {
            if (!state.wasOffline) state.invalidateOnline()
            state.wasOffline = true
        } else {
            state.wasOffline = false
            if (!page.initialized) load()
        }
    }
    LaunchedEffect(focusSearchSignal, online) {
        if (online && focusSearchSignal > state.consumedFocusSignal) {
            state.consumedFocusSignal = focusSearchSignal
            focusRequester.requestFocus()
        }
    }

    fun navigate(action: () -> Unit) {
        focusManager.clearFocus()
        cancelRequests()
        action()
    }
    fun back() = navigate { state.back() }
    fun submitSearch(raw: String, fuzzy: Boolean = state.fuzzyEnabled) {
        val query = raw.trim()
        if (query.isEmpty()) {
            if (page.query != null) back()
            return
        }
        navigate {
            state.searchInput = query
            state.fuzzyEnabled = fuzzy
            state.search(query, fuzzy).recordHistory = true
        }
    }

    fun play(target: MemberTrack? = null) {
        if (!online || page.loading || page.trackFailure != null) return
        if (playJob != null && target == null) {
            cancelPlay()
            return
        }
        cancelPlay()
        if (target != null && target.status != "active") {
            page.playFailure = context.getString(R.string.fix_catalog_library_section_0)
            onUnplayableTrack?.invoke(target)
            return
        }
        val visible = page.tracks.filter { it.status == "active" }
        if (target != null && (!page.isAlbum || page.trackCursor == null)) {
            val index = visible.indexOfFirst { it.id == target.id }
            if (index >= 0) onPlayTrack(visible, index, page.source, false)
            return
        }
        val initial = page.tracks
        val cursor = page.trackCursor
        playJob = scope.launch(start = CoroutineStart.LAZY) {
            val result = withContext(Dispatchers.IO) {
                collectPlayableTracks(initial, cursor) { next ->
                    ensureActive()
                    if (page.query == null) catalogBrowser.loadTracksPage(snapshot.epoch, active, page.filter, limit = CATALOG_PAGE_SIZE, cursor = next)
                    else catalogBrowser.searchTracksPage(snapshot.epoch, active, page.query, page.fuzzy, limit = CATALOG_PAGE_SIZE, cursor = next, recordHistory = false)
                }
            }
            playJob = null
            if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) return@launch
            when (result) {
                is CatalogPageOutcome.Loaded -> {
                    val index = if (target == null) 0 else result.items.indexOfFirst { it.id == target.id }
                    if (index >= 0) onPlayTrack(result.items, index, page.source, target == null)
                    else page.playFailure = context.getString(R.string.fix_catalog_library_section_0)
                }
                is CatalogPageOutcome.Failure -> {
                    page.playFailure = result.detail
                    accept(result)
                }
                CatalogPageOutcome.StaleDiscarded -> Unit
            }
        }
        playJob?.start()
    }

    BackHandler(enabled = allowBack && online && (state.canGoBack || searchFocused)) {
        if (searchFocused) focusManager.clearFocus() else back()
    }

    if (active.health.isLocalDataLocked) {
        Column(modifier.fillMaxWidth()) {
            Text(context.getString(R.string.fix_catalog_library_section_1))
            OutlinedButton(onClick = onSwitchToAccountTab) { Text(context.getString(R.string.fix_catalog_library_section_2)) }
        }
        return
    }

    if (!online) {
        Column(modifier.fillMaxWidth()) {
            WorkspaceSearchTopBar(true, onOpenDownloads)
            if (!active.health.allowsProtectedNetwork) {
                Text(context.getString(R.string.fix_catalog_library_section_3), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onSwitchToAccountTab) { Text(context.getString(R.string.fix_catalog_library_section_2)) }
            }
            LibraryHeading(stringResource(R.string.lib_tab_downloaded), Modifier.padding(top = 10.dp))
            if (downloadedTracks.isEmpty()) {
                Text(stringResource(R.string.home_offline_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
                if (downloadsAvailable) OutlinedButton(onOpenDownloads) { Text(stringResource(R.string.home_open_downloads)) }
            } else {
                TextButton(onClick = { onPlayOffline(downloadedTracks, 0, true) }) { Text(stringResource(R.string.lib_play_all)) }
                LazyColumn(state = state.offlineScroll) {
                    items(downloadedTracks, key = { it.trackId }) { track ->
                        EasyMusicTrackRow(
                            title = track.title,
                            subtitle = track.artist + " · " + stringResource(R.string.home_status_downloaded),
                            cover = rememberTrackCover(track.trackId, track.coverId),
                            isCurrentPlaying = playingTrackId == track.trackId,
                            onClick = { onPlayOffline(downloadedTracks, downloadedTracks.indexOf(track), false) },
                        )
                    }
                }
            }
        }
        return
    }

    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                    .background(colors.onBackground.copy(alpha = .055f)).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Search, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.searchInput.isEmpty()) Text(stringResource(R.string.home_search_hint), color = colors.onSurfaceVariant, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicTextField(
                        state.searchInput, { state.searchInput = it },
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).onFocusChanged { searchFocused = it.isFocused },
                        textStyle = TextStyle(color = colors.onBackground, fontSize = 15.sp),
                        singleLine = true,
                        cursorBrush = SolidColor(colors.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submitSearch(state.searchInput) }),
                    )
                }
                if (state.searchInput.isNotEmpty() || page.query != null) IconButton(onClick = {
                    state.searchInput = ""
                    if (page.query != null) back()
                }) { Icon(Icons.Default.Close, stringResource(R.string.download_search_clear), tint = colors.onSurfaceVariant) }
            }
        }
        if (searchFocused || page.query != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        state.fuzzyEnabled = !state.fuzzyEnabled
                        if (page.query != null) submitSearch(state.searchInput)
                    },
                    enabled = CatalogQueryValidator.supportsFuzzy(state.searchInput) || state.fuzzyEnabled,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(if (state.fuzzyEnabled) R.string.lib_fuzzy_on else R.string.lib_fuzzy_off)) }
                TextButton(onClick = { submitSearch(state.searchInput) }) { Text(stringResource(R.string.lib_search_label)) }
                if (page.query != null) TextButton(onClick = ::back) { Text(stringResource(R.string.lib_exit_search)) }
            }
            if (searchFocused && snapshot.searchHistory.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lib_history), Modifier.weight(1f), color = colors.onSurfaceVariant)
                    TextButton(onClick = { onSnapshotChange(coordinator.clearActiveSearchHistory()) }) { Text(stringResource(R.string.lib_clear_history)) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    snapshot.searchHistory.forEach { term -> TextButton(onClick = { submitSearch(term) }) { Text(term) } }
                }
            }
        }
        if (page.group == null && page.query == null) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val tabs = listOf(CatalogBrowseTab.TRACKS to stringResource(R.string.lib_tab_tracks),
                    CatalogBrowseTab.ARTISTS to stringResource(R.string.lib_tab_artists),
                    CatalogBrowseTab.ALBUMS to stringResource(R.string.lib_tab_albums))
                for ((tab, title) in tabs) {
                    LibraryCategory(title, page.tab == tab) { if (page.tab != tab) navigate { state.select(tab) } }
                }
                Box {
                    val extra = page.tab == CatalogBrowseTab.GENRES || page.tab == CatalogBrowseTab.FOLDERS
                    val filterLabel = if (extra) {
                        groupLabel(requireNotNull(page.tab.groupKind)) + " ▾"
                    } else {
                        stringResource(R.string.lib_more_filters) + " ▾"
                    }
                    LibraryCategory(filterLabel, extra) { showFilters = true }
                    DropdownMenu(showFilters, { showFilters = false }) {
                        listOf(CatalogBrowseTab.GENRES, CatalogBrowseTab.FOLDERS).forEach { tab ->
                            DropdownMenuItem(text = { Text(groupLabel(requireNotNull(tab.groupKind))) }, onClick = {
                                showFilters = false
                                if (page.tab != tab) navigate { state.select(tab) }
                            })
                        }
                        if (downloadsAvailable) DropdownMenuItem(text = { Text(stringResource(R.string.lib_tab_downloaded)) }, onClick = {
                            showFilters = false
                            onOpenDownloads()
                        })
                    }
                }
            }
        } else if (page.group != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::back) { Text(stringResource(R.string.lib_back_parent)) }
                if (!page.isAlbum) Text(page.group.name, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }

        if (!page.initialized) {
            Row(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.lib_loading_catalog))
            }
        } else LazyColumn(
            state = page.scroll,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            page.notice?.let { notice -> item("notice") { Text(notice, color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp)) } }
            if (page.albums.isNotEmpty()) item("album-shelf") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    LibraryHeading(stringResource(R.string.lib_browse_albums), Modifier.weight(1f))
                    TextButton(onClick = { navigate { state.select(CatalogBrowseTab.ALBUMS) } }) { Text(stringResource(R.string.lib_tab_albums) + " ›") }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(page.albums, key = { it.id }) { album ->
                        val preview = albumPreview(state, album, catalogBrowser, snapshot, active)
                        Column(Modifier.width(132.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) {
                            navigate { state.open(CatalogGroupKind.ALBUM, album) }
                        }) {
                            AlbumSleeve(preview, 108.dp)
                            Text(album.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            Text(albumArtistsLabel(album, preview).ifBlank { stringResource(R.string.lib_count, album.trackCount) }, color = colors.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (page.isAlbum) item("album-header") {
                val album = requireNotNull(page.group)
                val preview = page.tracks.firstOrNull { !it.metadata.cover?.value.isNullOrBlank() } ?: state.albumPreviews[album.id]
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    AlbumSleeve(preview, 144.dp)
                    Text(album.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                    val artists = album.albumArtists.orEmpty().ifEmpty { page.tracks.flatMap { it.metadata.artists?.value.orEmpty() }.distinct() }.joinToString(" / ")
                    if (artists.isNotBlank()) Text(artists, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    val hasTrackNumbers = page.tracks.isNotEmpty() && page.tracks.all { (it.metadata.track?.value ?: 0) > 0 }
                    val albumMeta = if (hasTrackNumbers) {
                        stringResource(R.string.lib_count, page.trackTotal ?: album.trackCount) + " · " + stringResource(R.string.lib_album_order)
                    } else {
                        stringResource(R.string.lib_count, page.trackTotal ?: album.trackCount)
                    }
                    Text(albumMeta, color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp))
                }
            }
            if (page.showsGroups) {
                val kind = page.groupKind ?: requireNotNull(page.tab.groupKind)
                if (page.groupFailure != null) item("group-failure") { HomeLoadFailure(page.groupFailure.orEmpty()) { load() } }
                if (page.groups.isNotEmpty()) item("group-heading") {
                    LibraryHeading(if (page.groupKind == CatalogGroupKind.FOLDER) stringResource(R.string.lib_subfolders) else groupLabel(kind) + " · " + (page.groupTotal ?: page.groups.size), Modifier.padding(vertical = 8.dp))
                }
                if (kind == CatalogGroupKind.ALBUM) {
                    items(page.groups.chunked(2), key = { row -> "albums:" + row.first().id }) { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            row.forEach { album ->
                                key(album.id) {
                                    val preview = albumPreview(state, album, catalogBrowser, snapshot, active)
                                    AlbumGridTile(album, preview, Modifier.weight(1f)) { navigate { state.open(kind, album) } }
                                }
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                } else {
                    items(page.groups, key = { "group:" + it.id }) { group ->
                        CatalogGroupRow(group, kind) { navigate { state.open(kind, group) } }
                    }
                }
                if (page.groupCursor != null) item("more-groups") { CatalogMoreButton(page.loading) { load(appendGroups = true) } }
                if (!page.showsTracks && page.initialized && page.groups.isEmpty() && page.groupFailure == null) item("group-empty") {
                    Text(stringResource(R.string.lib_empty_group), color = colors.onSurfaceVariant, modifier = Modifier.padding(vertical = 20.dp))
                }
            }
            if (page.showsTracks) {
                item("tracks-toolbar") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val title = when {
                            page.query != null -> stringResource(R.string.lib_search_results, page.query)
                            page.isAlbum -> stringResource(R.string.lib_album_tracks)
                            page.groupKind == CatalogGroupKind.FOLDER -> stringResource(R.string.lib_folder_tracks)
                            else -> stringResource(R.string.lib_tab_tracks)
                        }
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            LibraryHeading(title)
                            val count = page.trackTotal?.let { stringResource(R.string.lib_loaded_count, page.tracks.size, it) }
                                ?: stringResource(R.string.lib_count, page.tracks.size)
                            Text(count, fontSize = 12.sp, color = colors.onSurfaceVariant)
                        }
                        if (page.tracks.any { it.status == "active" } || page.trackCursor != null) {
                            TextButton(onClick = { play() }, enabled = !page.loading && page.trackFailure == null) {
                                Text(stringResource(if (playJob == null) R.string.lib_play_all else R.string.lib_cancel_loading))
                            }
                        }
                    }
                    if (playJob != null) Text(stringResource(R.string.lib_loading_all), color = colors.onSurfaceVariant, fontSize = 13.sp)
                    page.playFailure?.let { Text(it, color = colors.error, fontSize = 13.sp) }
                }
                if (page.trackFailure != null) item("tracks-failure") { HomeLoadFailure(page.trackFailure.orEmpty()) { load() } }
                if (page.initialized && page.tracks.isEmpty() && page.trackFailure == null) item("tracks-empty") {
                    Text(stringResource(if (page.query != null) R.string.lib_empty_search else R.string.lib_empty_tracks), color = colors.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
                }
                items(page.tracks, key = { "track:" + it.id }) { track ->
                    CatalogTrackRow(
                        track = track, inAlbum = page.isAlbum, isCurrentPlaying = track.id == playingTrackId,
                        isDownloaded = downloadedTracks.any { it.trackId == track.id },
                        onPlay = { play(track) },
                        onPlayNext = { cancelPlay(); onEnqueueTrack(track, true) },
                        onAppend = { cancelPlay(); onEnqueueTrack(track, false) },
                        onDownload = onDownloadTrack?.let { action -> { action(track) } },
                        isFavorite = track.id in favoriteTrackIds, favoriteBusy = track.id in favoriteBusyIds,
                        onFavorite = onFavoriteTrack?.let { action -> { action(track) } },
                        onPlaylist = onAddToPlaylist?.let { action -> { action(track) } },
                        reduceMotion = reduceMotion,
                    )
                }
                if (page.trackCursor != null) item("more-tracks") { CatalogMoreButton(page.loading) { load(appendTracks = true) } }
            }
            item("bottom-space") { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun groupLabel(kind: CatalogGroupKind): String = stringResource(
    when (kind) {
        CatalogGroupKind.ARTIST -> R.string.lib_tab_artists
        CatalogGroupKind.ALBUM -> R.string.lib_tab_albums
        CatalogGroupKind.GENRE -> R.string.lib_genres
        CatalogGroupKind.FOLDER -> R.string.lib_folders
    },
)

@Composable
private fun LibraryHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun LibraryCategory(title: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50)).selectable(selected, role = Role.Tab, onClick = onClick).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
        Text(title, Modifier.clip(RoundedCornerShape(50)).background(if (selected) colors.primaryContainer else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 8.dp), maxLines = 1, fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
    }
}

@Composable
private fun CatalogMoreButton(loading: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), enabled = !loading) { Text(stringResource(if (loading) R.string.lib_loading_more else R.string.lib_more)) }
}

/** 分组契约没有封面字段，仅为可见专辑有界读取代表曲目；按服务端专辑 ID 缓存。 */
@Composable
private fun albumPreview(state: CatalogLibraryState, album: MemberCatalogGroup, browser: CatalogBrowser, snapshot: ActiveSessionSnapshot, active: SavedServerProfile): MemberTrack? {
    LaunchedEffect(album.id, snapshot.epoch) {
        if (state.albumPreviews.containsKey(album.id)) return@LaunchedEffect
        val outcome = withContext(Dispatchers.IO) {
            browser.loadTracksPage(snapshot.epoch, active, TrackFilter(albumId = album.id), limit = 6)
        }
        if (outcome is CatalogPageOutcome.Loaded) {
            if (state.albumPreviews.size >= 96) state.albumPreviews.keys.firstOrNull()?.let { state.albumPreviews.remove(it) }
            state.albumPreviews[album.id] = outcome.items.firstOrNull { !it.metadata.cover?.value.isNullOrBlank() } ?: outcome.items.firstOrNull()
        }
    }
    return state.albumPreviews[album.id]
}

@Composable
private fun AlbumSleeve(track: MemberTrack?, side: Dp) {
    val cover = rememberTrackCover(track?.id, track?.metadata?.cover?.value, maxSidePx = 512)
    Box(Modifier.width(side * 1.21f).height(side), contentAlignment = Alignment.CenterStart) {
        if (cover != null) {
            Canvas(Modifier.align(Alignment.CenterEnd).size(side * .94f)) {
                val radius = size.minDimension / 2
                val ink = Color(0xFF131519)
                val light = Color(0xFF494B50)
                drawCircle(Brush.sweepGradient(listOf(ink, light, ink, ink, light, ink, ink)))
                repeat(13) { drawCircle(Color.White.copy(alpha = .12f), radius * (.48f + .04f * it), style = Stroke(.38.dp.toPx())) }
                drawCircle(Color.Black.copy(alpha = .2f), style = Stroke(1.dp.toPx()))
            }
        }
        TrackCoverThumbnail(cover, Modifier.shadow(2.dp, RoundedCornerShape(12.dp)), size = side, cornerRadius = 12.dp)
    }
}

private fun albumArtistsLabel(album: MemberCatalogGroup, track: MemberTrack?): String =
    album.albumArtists.orEmpty().ifEmpty { track?.metadata?.albumArtists?.value.orEmpty() }
        .ifEmpty { track?.metadata?.artists?.value.orEmpty() }.joinToString(" / ")

@Composable
private fun AlbumGridTile(album: MemberCatalogGroup, track: MemberTrack?, modifier: Modifier, onClick: () -> Unit) {
    val cover = rememberTrackCover(track?.id, track?.metadata?.cover?.value, maxSidePx = 384)
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(bottom = 14.dp)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            TrackCoverThumbnail(cover, size = maxWidth, cornerRadius = 12.dp)
        }
        Text(
            album.name,
            fontWeight = FontWeight.SemiBold,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        val artists = albumArtistsLabel(album, track)
        Text(listOf(artists, stringResource(R.string.lib_count, album.trackCount)).filter { it.isNotBlank() }.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CatalogGroupRow(
    group: MemberCatalogGroup,
    kind: CatalogGroupKind,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = Color.Transparent,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(if (kind == CatalogGroupKind.FOLDER) R.drawable.lib_folder else if (kind == CatalogGroupKind.ARTIST) R.drawable.person_light else R.drawable.album_light),
                contentDescription = null,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.name.ifBlank { group.sourceAlias ?: context.getString(R.string.fix_catalog_library_section_4) },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = when (kind) {
                    CatalogGroupKind.ALBUM -> {
                        val artists = group.albumArtists?.joinToString(" / ").orEmpty()
                        if (artists.isNotBlank()) context.getString(R.string.fix_catalog_library_section_5, (artists).toString(), (group.trackCount).toString()) else context.getString(R.string.fix_catalog_library_section_6, (group.trackCount).toString())
                    }
                    CatalogGroupKind.FOLDER -> {
                        val rel = group.relativePath.orEmpty()
                        if (rel.isBlank()) {
                            context.getString(R.string.fix_catalog_library_section_6, (group.trackCount).toString())
                        } else {
                            context.getString(R.string.fix_catalog_library_section_8, rel, (group.trackCount).toString())
                        }
                    }
                    else -> context.getString(R.string.fix_catalog_library_section_6, (group.trackCount).toString())
                }
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "›",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun CatalogTrackRow(
    track: MemberTrack,
    isCurrentPlaying: Boolean,
    inAlbum: Boolean,
    isDownloaded: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onAppend: () -> Unit,
    onDownload: (() -> Unit)?,
    onFavorite: (() -> Unit)?,
    isFavorite: Boolean,
    favoriteBusy: Boolean,
    onPlaylist: (() -> Unit)?,
    reduceMotion: Boolean,
) {
    val context = LocalContext.current
    val title = track.metadata.title.value
    val artist = track.metadata.artists?.value?.joinToString(" / ").orEmpty().ifBlank { context.getString(R.string.fix_catalog_library_section_9) }
    val album = track.metadata.album?.value?.takeIf { it.isNotBlank() }
    val unavailable = track.status != "active"
    val cover = rememberTrackCover(track.id, track.metadata.cover?.value, maxSidePx = 256)
    var showLongPressMenu by remember { mutableStateOf(false) }
    val discNumber = track.metadata.disc?.value?.takeIf { it > 0 }
    val trackNumber = track.metadata.track?.value?.takeIf { it > 0 }
    val discLabel = discNumber?.let { stringResource(R.string.lib_disc_number, it) }
    val trackLabel = trackNumber?.let { stringResource(R.string.lib_track_number, it) }
    val metaLine = buildList {
        if (inAlbum) {
            discLabel?.let { add(it) }
            trackLabel?.let { add(it) }
        }
        add(artist)
        if (!inAlbum && album != null) add(album)
        when {
            unavailable -> add(context.getString(R.string.fix_catalog_library_section_10))
            isDownloaded -> add(context.getString(R.string.fix_catalog_library_section_11))
        }
    }.joinToString(" · ")

    Box {
        EasyMusicTrackRow(
            title = title,
            subtitle = metaLine,
            cover = cover,
            onClick = onPlay,
            isCurrentPlaying = isCurrentPlaying,
            isUnavailable = unavailable,
            onLongClick = if (!unavailable) ({ showLongPressMenu = true }) else null,
        ) {
            if (!unavailable && onFavorite != null) {
                FavoriteHeartButton(
                    trackTitle = title,
                    isFavorite = isFavorite,
                    enabled = !favoriteBusy,
                    onClick = onFavorite,
                    reduceMotion = reduceMotion,
                    favoriteTint = MaterialTheme.colorScheme.primary,
                )
            }
            if (!unavailable && onPlaylist != null) {
                IconButton(
                    onClick = onPlaylist,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.a11y_add_playlist, title),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (!unavailable) {
            DropdownMenu(
                expanded = showLongPressMenu,
                onDismissRequest = { showLongPressMenu = false },
            ) {
                PlaybackMenuAction(stringResource(R.string.a11y_next_in_queue), { showLongPressMenu = false }, onPlayNext)
                PlaybackMenuAction(stringResource(R.string.a11y_append_queue), { showLongPressMenu = false }, onAppend)
                if (onDownload != null) PlaybackMenuAction(context.getString(R.string.fix_catalog_library_section_12), { showLongPressMenu = false }, onDownload)
                if (onPlaylist != null) PlaybackMenuAction(stringResource(R.string.a11y_add_playlist, title), { showLongPressMenu = false }, onPlaylist)
            }
        }
    }
}
