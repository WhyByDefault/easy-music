package app.easymusic.android.ui

import app.easymusic.android.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import MemberCatalogGroup
import MemberTrack
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import app.easymusic.android.ui.components.EasyMusicPrimaryButton
import app.easymusic.android.ui.components.EasyMusicTextField
import app.easymusic.android.ui.components.EasyMusicTrackRow
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SelectedGroupContext(
    val kind: CatalogGroupKind,
    val group: MemberCatalogGroup,
)

/**
 * 正式曲库浏览与搜索页面（P2-05）：
 * - 支持曲目、艺人、专辑、流派、文件夹五类浏览与分组下钻（含文件夹子目录）；
 * - 支持多词搜索、模糊匹配开关（单 4 字符词可用）、本机分区搜索历史与隔离清空；
 * - 支持游标分页加载更多、过期游标自动从第 1 页重读并提示，以及点击曲目立即播放。
 */
@Composable
fun CatalogLibrarySection(
    coordinator: SessionCoordinator,
    catalogBrowser: CatalogBrowser,
    snapshot: ActiveSessionSnapshot,
    active: SavedServerProfile,
    playingTrackId: String?,
    onSnapshotChange: (ActiveSessionSnapshot) -> Unit,
    onPlayTrack: (tracks: List<MemberTrack>, startIndex: Int) -> Unit,
    onEnqueueTrack: (track: MemberTrack, playNext: Boolean) -> Unit,
    onDownloadTrack: ((MemberTrack) -> Unit)?,
    onFavoriteTrack: ((MemberTrack) -> Unit)?,
    onAddToPlaylist: ((MemberTrack) -> Unit)?,
    onSwitchToAccountTab: () -> Unit,
    modifier: Modifier = Modifier,
    isOffline: Boolean = false,
    downloadedTrackIds: Set<String> = emptySet(),
    downloadsAvailable: Boolean = false,
    onOpenDownloads: () -> Unit = {},
    focusSearchSignal: Int = 0,
    favoriteTrackIds: Set<String> = emptySet(),
    favoriteBusyIds: Set<String> = emptySet(),
) {
    val scope = rememberCoroutineScope()
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(focusSearchSignal) {
        if (focusSearchSignal > 0) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    var selectedTab by rememberSaveable(active.instanceId, active.account.userId) {
        mutableStateOf(CatalogBrowseTab.TRACKS)
    }
    var searchInput by rememberSaveable(active.instanceId, active.account.userId) { mutableStateOf("") }
    var activeSearchQuery by rememberSaveable(active.instanceId, active.account.userId) { mutableStateOf<String?>(null) }
    var fuzzyEnabled by rememberSaveable(active.instanceId, active.account.userId) { mutableStateOf(false) }

    var selectedGroup by remember(active.instanceId, active.account.userId) {
        mutableStateOf<SelectedGroupContext?>(null)
    }
    var folderStack by remember(active.instanceId, active.account.userId) {
        mutableStateOf<List<MemberCatalogGroup>>(emptyList())
    }

    // 曲目列表状态
    var tracks by remember { mutableStateOf<List<MemberTrack>>(emptyList()) }
    var trackNextCursor by remember { mutableStateOf<String?>(null) }
    var trackTotal by remember { mutableStateOf<Long?>(null) }

    // 分组列表状态（艺人/专辑/流派/文件夹或子文件夹）
    var groups by remember { mutableStateOf<List<MemberCatalogGroup>>(emptyList()) }
    var groupNextCursor by remember { mutableStateOf<String?>(null) }
    var groupTotal by remember { mutableStateOf<Long?>(null) }

    var isLoading by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var errorDetail by remember { mutableStateOf<String?>(null) }
    var noticeBanner by remember { mutableStateOf<String?>(null) }

    var activeJob by remember { mutableStateOf<Job?>(null) }
    var requestSeq by remember { mutableLongStateOf(0L) }
    var playAllJob by remember { mutableStateOf<Job?>(null) }
    var playAllError by remember { mutableStateOf<String?>(null) }

    fun cancelPlayAll() {
        playAllJob?.cancel()
        playAllJob = null
        playAllError = null
    }

    fun currentFilter(): TrackFilter {
        val g = selectedGroup ?: return TrackFilter()
        return when (g.kind) {
            CatalogGroupKind.ARTIST -> TrackFilter(artistId = g.group.id)
            CatalogGroupKind.ALBUM -> TrackFilter(albumId = g.group.id)
            CatalogGroupKind.GENRE -> TrackFilter(genreId = g.group.id)
            CatalogGroupKind.FOLDER -> TrackFilter(folderId = g.group.id)
        }
    }

    fun loadTracks(
        epoch: Long,
        profile: SavedServerProfile,
        filter: TrackFilter,
        cursor: String?,
        append: Boolean,
    ) {
        cancelPlayAll()
        activeJob?.cancel()
        val seq = requestSeq + 1L
        requestSeq = seq
        isLoading = !append
        isLoadingMore = append
        if (!append) {
            tracks = emptyList()
            trackNextCursor = null
            trackTotal = null
            noticeBanner = null
        }
        errorDetail = null
        activeJob = scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                catalogBrowser.loadTracksPage(
                    epoch = epoch,
                    profile = profile,
                    filter = filter,
                    limit = CatalogBrowser.DEFAULT_PAGE_LIMIT,
                    cursor = cursor,
                )
            }
            if (requestSeq != seq) return@launch
            isLoading = false
            isLoadingMore = false
            if (!coordinator.isCurrent(epoch, profile.partitionKey)) {
                onSnapshotChange(coordinator.currentSnapshot())
                return@launch
            }
            when (outcome) {
                is CatalogPageOutcome.StaleDiscarded -> Unit
                is CatalogPageOutcome.Loaded -> {
                    tracks = if (append && !outcome.staleReloaded) {
                        mergeTrackPages(tracks, outcome.items)
                    } else {
                        outcome.items
                    }
                    trackNextCursor = outcome.nextCursor
                    trackTotal = outcome.total
                    noticeBanner = outcome.notice
                    errorDetail = null
                }
                is CatalogPageOutcome.Failure -> {
                    errorDetail = outcome.detail
                    if (outcome.reauthRequired) {
                        onSnapshotChange(coordinator.currentSnapshot())
                    }
                }
            }
        }
    }

    fun loadSearch(
        epoch: Long,
        profile: SavedServerProfile,
        rawQuery: String,
        fuzzy: Boolean,
        cursor: String?,
        append: Boolean,
        recordHistory: Boolean = true,
    ) {
        cancelPlayAll()
        activeJob?.cancel()
        val seq = requestSeq + 1L
        requestSeq = seq
        isLoading = !append
        isLoadingMore = append
        if (!append) {
            tracks = emptyList()
            trackNextCursor = null
            trackTotal = null
            noticeBanner = null
        }
        errorDetail = null
        activeJob = scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                catalogBrowser.searchTracksPage(
                    epoch = epoch,
                    profile = profile,
                    rawQuery = rawQuery,
                    fuzzy = fuzzy,
                    limit = CatalogBrowser.DEFAULT_PAGE_LIMIT,
                    cursor = cursor,
                    recordHistory = recordHistory,
                )
            }
            if (requestSeq != seq) return@launch
            isLoading = false
            isLoadingMore = false
            if (!coordinator.isCurrent(epoch, profile.partitionKey)) {
                onSnapshotChange(coordinator.currentSnapshot())
                return@launch
            }
            when (outcome) {
                is CatalogPageOutcome.StaleDiscarded -> Unit
                is CatalogPageOutcome.Loaded -> {
                    tracks = if (append && !outcome.staleReloaded) {
                        mergeTrackPages(tracks, outcome.items)
                    } else {
                        outcome.items
                    }
                    trackNextCursor = outcome.nextCursor
                    trackTotal = null
                    noticeBanner = outcome.notice
                    errorDetail = null
                    if (!append) {
                        onSnapshotChange(coordinator.currentSnapshot())
                    }
                }
                is CatalogPageOutcome.Failure -> {
                    errorDetail = outcome.detail
                    if (outcome.reauthRequired) {
                        onSnapshotChange(coordinator.currentSnapshot())
                    }
                }
            }
        }
    }

    fun loadGroups(
        epoch: Long,
        profile: SavedServerProfile,
        kind: CatalogGroupKind,
        parentId: String?,
        cursor: String?,
        append: Boolean,
        alsoLoadFolderTracks: Boolean = false,
    ) {
        cancelPlayAll()
        activeJob?.cancel()
        val seq = requestSeq + 1L
        requestSeq = seq
        isLoading = !append
        isLoadingMore = append
        if (!append) {
            groups = emptyList()
            groupNextCursor = null
            groupTotal = null
            tracks = emptyList()
            trackNextCursor = null
            trackTotal = null
            noticeBanner = null
        }
        errorDetail = null
        activeJob = scope.launch {
            val (groupOutcome, folderTracksOutcome) = withContext(Dispatchers.IO) {
                if (alsoLoadFolderTracks && parentId != null) {
                    catalogBrowser.loadFolderPage(epoch, profile, parentId)
                } else {
                    catalogBrowser.loadGroupsPage(epoch, profile, kind, parentId, cursor = cursor) to null
                }
            }
            if (requestSeq != seq) return@launch
            isLoading = false
            isLoadingMore = false
            if (!coordinator.isCurrent(epoch, profile.partitionKey)) {
                onSnapshotChange(coordinator.currentSnapshot())
                return@launch
            }
            when (groupOutcome) {
                is CatalogPageOutcome.StaleDiscarded -> Unit
                is CatalogPageOutcome.Loaded -> {
                    groups = if (append && !groupOutcome.staleReloaded) {
                        val seen = groups.map { it.id }.toHashSet()
                        groups + groupOutcome.items.filter { seen.add(it.id) }
                    } else {
                        groupOutcome.items
                    }
                    groupNextCursor = groupOutcome.nextCursor
                    groupTotal = groupOutcome.total
                    noticeBanner = groupOutcome.notice
                    errorDetail = null
                }
                is CatalogPageOutcome.Failure -> {
                    errorDetail = groupOutcome.detail
                    if (groupOutcome.reauthRequired) {
                        onSnapshotChange(coordinator.currentSnapshot())
                    }
                }
            }
            when (folderTracksOutcome) {
                is CatalogPageOutcome.Loaded -> {
                    tracks = folderTracksOutcome.items
                    trackNextCursor = folderTracksOutcome.nextCursor
                    trackTotal = folderTracksOutcome.total
                    if (noticeBanner == null) noticeBanner = folderTracksOutcome.notice
                }
                is CatalogPageOutcome.Failure -> {
                    errorDetail = folderTracksOutcome.detail
                    if (folderTracksOutcome.reauthRequired) onSnapshotChange(coordinator.currentSnapshot())
                }
                CatalogPageOutcome.StaleDiscarded, null -> Unit
            }
        }
    }

    fun reloadCurrentView(recordSearchHistory: Boolean = true) {
        if (!active.health.allowsProtectedNetwork) return
        val q = activeSearchQuery
        if (!q.isNullOrBlank()) {
            loadSearch(
                snapshot.epoch, active, q, fuzzyEnabled, cursor = null, append = false,
                recordHistory = recordSearchHistory,
            )
            return
        }
        val grp = selectedGroup
        if (grp != null) {
            if (grp.kind == CatalogGroupKind.FOLDER) {
                loadGroups(
                    epoch = snapshot.epoch,
                    profile = active,
                    kind = CatalogGroupKind.FOLDER,
                    parentId = grp.group.id,
                    cursor = null,
                    append = false,
                    alsoLoadFolderTracks = true,
                )
            } else {
                loadTracks(snapshot.epoch, active, currentFilter(), cursor = null, append = false)
            }
            return
        }
        when (selectedTab) {
            CatalogBrowseTab.TRACKS -> loadTracks(snapshot.epoch, active, TrackFilter(), cursor = null, append = false)
            CatalogBrowseTab.ARTISTS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.ARTIST, null, null, false)
            CatalogBrowseTab.ALBUMS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.ALBUM, null, null, false)
            CatalogBrowseTab.GENRES -> loadGroups(snapshot.epoch, active, CatalogGroupKind.GENRE, null, null, false)
            CatalogBrowseTab.FOLDERS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.FOLDER, null, null, false)
        }
    }

    fun submitSearch(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            activeSearchQuery = null
            reloadCurrentView()
            return
        }
        activeSearchQuery = trimmed
        selectedGroup = null
        folderStack = emptyList()
        loadSearch(snapshot.epoch, active, trimmed, fuzzyEnabled, cursor = null, append = false)
    }

    fun playAllTracks() {
        if (playAllJob != null) {
            cancelPlayAll()
            return
        }
        val query = activeSearchQuery
        val filter = currentFilter()
        val fuzzy = fuzzyEnabled
        val initialTracks = tracks
        val initialCursor = trackNextCursor
        playAllError = null
        playAllJob = scope.launch(start = CoroutineStart.LAZY) {
            // 仅将完整读取的结果交给播放器。取消、翻页失败或切后台时保留原队列。
            val result = withContext(Dispatchers.IO) {
                collectPlayableTracks(initialTracks, initialCursor) { cursor ->
                    ensureActive()
                    if (query.isNullOrBlank()) {
                        catalogBrowser.loadTracksPage(snapshot.epoch, active, filter, cursor = cursor)
                    } else {
                        catalogBrowser.searchTracksPage(
                            snapshot.epoch, active, query, fuzzy, cursor = cursor, recordHistory = false,
                        )
                    }
                }
            }
            playAllJob = null
            if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                onSnapshotChange(coordinator.currentSnapshot())
                return@launch
            }
            when (result) {
                is CatalogPageOutcome.Loaded -> onPlayTrack(result.items, 0)
                is CatalogPageOutcome.Failure -> {
                    playAllError = result.detail
                    if (result.reauthRequired) onSnapshotChange(coordinator.currentSnapshot())
                }
                CatalogPageOutcome.StaleDiscarded -> Unit
            }
        }
        playAllJob?.start()
    }

    // 返回曲库时按保存的分类或查询重新读取，会话切换由外层重新建立页面状态。
    LaunchedEffect(snapshot.epoch, active.health) {
        cancelPlayAll()
        activeJob?.cancel()
        requestSeq++
        isLoading = false
        isLoadingMore = false
        reloadCurrentView(recordSearchHistory = false)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // 顶部始终标明当前服务器与账号，避免误在错误曲库操作
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onSwitchToAccountTab),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.nav_library),
                        modifier = Modifier.semantics { heading() },
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${active.account.displayName} (@${active.account.username}) · ${active.address.host}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "切换后台",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (!active.health.allowsProtectedNetwork) {
            Spacer(Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (active.health.isLocalDataLocked) {
                            "当前账号已退出或锁定，无法浏览曲库"
                        } else {
                            "当前会话待重新登录，在线曲库已暂停"
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "请前往「我的」重新登录服务器或切换其他已登录后台。",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(10.dp))
                    EasyMusicPrimaryButton(
                        text = "前往「我的」登录",
                        onClick = onSwitchToAccountTab,
                    )
                }
            }
            return
        }

        Spacer(Modifier.height(12.dp))

        WorkspaceSearchTopBar(
            isOffline = isOffline,
            onSearchClick = { runCatching { searchFocusRequester.requestFocus() } },
            onOpenDownloads = onOpenDownloads,
            downloadsAvailable = downloadsAvailable,
        )

        Spacer(Modifier.height(10.dp))

        // 多词搜索栏 + 模糊匹配开关
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EasyMusicTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                label = "搜索曲库（支持多词与拼音）",
                placeholder = "歌名、艺人、专辑或拼音",
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(searchFocusRequester),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitSearch(searchInput) }),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { submitSearch(searchInput) },
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("搜索")
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val fuzzySupported = CatalogQueryValidator.supportsFuzzy(searchInput)
            OutlinedButton(
                onClick = {
                    val nextFuzzy = !fuzzyEnabled
                    fuzzyEnabled = nextFuzzy
                    val q = activeSearchQuery
                    if (!q.isNullOrBlank()) {
                        loadSearch(snapshot.epoch, active, q, nextFuzzy, cursor = null, append = false)
                    }
                },
                enabled = fuzzySupported || fuzzyEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(
                    1.dp,
                    if (fuzzyEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Text(
                    text = if (fuzzyEnabled) "近似匹配：开" else "近似匹配：关",
                    fontSize = 12.sp,
                    color = if (fuzzyEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!activeSearchQuery.isNullOrBlank() || searchInput.isNotEmpty()) {
                TextButton(
                    onClick = {
                        searchInput = ""
                        activeSearchQuery = null
                        fuzzyEnabled = false
                        reloadCurrentView()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("退出搜索")
                }
            }
        }

        // 当前账号专属搜索历史 + 隔离清空
        if (snapshot.searchHistory.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "搜索历史（仅当前账号）",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = { onSnapshotChange(coordinator.clearActiveSearchHistory()) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("清空历史")
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (term in snapshot.searchHistory) {
                    OutlinedButton(
                        onClick = {
                            searchInput = term
                            submitSearch(term)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text(term, fontSize = 13.sp)
                    }
                }
            }
        }

        // 分类导航栏（非搜索态展示）
        if (activeSearchQuery.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (tab in CatalogBrowseTab.entries) {
                    val isCurrentTab = selectedTab == tab
                    if (isCurrentTab) {
                        Button(
                            onClick = {
                                if (selectedGroup != null) {
                                    selectedGroup = null
                                    folderStack = emptyList()
                                    when (tab) {
                                        CatalogBrowseTab.TRACKS -> loadTracks(snapshot.epoch, active, TrackFilter(), null, false)
                                        CatalogBrowseTab.ARTISTS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.ARTIST, null, null, false)
                                        CatalogBrowseTab.ALBUMS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.ALBUM, null, null, false)
                                        CatalogBrowseTab.GENRES -> loadGroups(snapshot.epoch, active, CatalogGroupKind.GENRE, null, null, false)
                                        CatalogBrowseTab.FOLDERS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.FOLDER, null, null, false)
                                    }
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(tab.label, fontSize = 13.sp)
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                selectedTab = tab
                                selectedGroup = null
                                folderStack = emptyList()
                                when (tab) {
                                    CatalogBrowseTab.TRACKS -> loadTracks(snapshot.epoch, active, TrackFilter(), null, false)
                                    CatalogBrowseTab.ARTISTS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.ARTIST, null, null, false)
                                    CatalogBrowseTab.ALBUMS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.ALBUM, null, null, false)
                                    CatalogBrowseTab.GENRES -> loadGroups(snapshot.epoch, active, CatalogGroupKind.GENRE, null, null, false)
                                    CatalogBrowseTab.FOLDERS -> loadGroups(snapshot.epoch, active, CatalogGroupKind.FOLDER, null, null, false)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(tab.label, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        // 分组下钻返回栏
        val drill = selectedGroup
        if (activeSearchQuery.isNullOrBlank() && drill != null) {
            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${drill.kind.label}：${drill.group.name}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val subPath = drill.group.relativePath?.takeIf { it.isNotBlank() }
                        Text(
                            text = if (subPath != null) "${drill.group.sourceAlias.orEmpty()}/$subPath · ${drill.group.trackCount} 首"
                            else "共 ${drill.group.trackCount} 首曲目",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = {
                            if (drill.kind == CatalogGroupKind.FOLDER && folderStack.size > 1) {
                                val nextStack = folderStack.dropLast(1)
                                val parent = nextStack.last()
                                folderStack = nextStack
                                selectedGroup = SelectedGroupContext(CatalogGroupKind.FOLDER, parent)
                                loadGroups(
                                    epoch = snapshot.epoch,
                                    profile = active,
                                    kind = CatalogGroupKind.FOLDER,
                                    parentId = parent.id,
                                    cursor = null,
                                    append = false,
                                    alsoLoadFolderTracks = true,
                                )
                            } else {
                                selectedGroup = null
                                folderStack = emptyList()
                                loadGroups(snapshot.epoch, active, drill.kind, null, null, false)
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("返回上级")
                    }
                }
            }
        }

        // 过期游标自动重读 / 搜索截断等提示条
        val banner = noticeBanner
        if (!banner.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = banner,
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    TextButton(
                        onClick = { noticeBanner = null },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("关闭")
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // 主内容区：加载态 / 错误态 / 分组列表 / 曲目列表
        when {
            isLoading -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("正在加载曲库…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            errorDetail != null -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = errorDetail.orEmpty(),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Spacer(Modifier.height(10.dp))
                        EasyMusicPrimaryButton(
                            text = "重试",
                            onClick = { reloadCurrentView() },
                        )
                    }
                }
            }
            else -> {
                val showGroupList = activeSearchQuery.isNullOrBlank() &&
                    (selectedTab != CatalogBrowseTab.TRACKS && (selectedGroup == null || selectedGroup?.kind == CatalogGroupKind.FOLDER))

                if (showGroupList && groups.isNotEmpty()) {
                    val kind = when (selectedTab) {
                        CatalogBrowseTab.ARTISTS -> CatalogGroupKind.ARTIST
                        CatalogBrowseTab.ALBUMS -> CatalogGroupKind.ALBUM
                        CatalogBrowseTab.GENRES -> CatalogGroupKind.GENRE
                        CatalogBrowseTab.FOLDERS -> CatalogGroupKind.FOLDER
                        CatalogBrowseTab.TRACKS -> CatalogGroupKind.ARTIST
                    }
                    val sectionHeading = if (selectedGroup?.kind == CatalogGroupKind.FOLDER) {
                        "子文件夹（${groups.size}）"
                    } else {
                        val totalText = groupTotal?.let { " / 共 $it" }.orEmpty()
                        "${kind.label}（已加载 ${groups.size}$totalText）"
                    }
                    Text(
                        text = sectionHeading,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (group in groups) {
                            CatalogGroupRow(
                                group = group,
                                kind = kind,
                                onClick = {
                                    if (kind == CatalogGroupKind.FOLDER) {
                                        folderStack = folderStack + group
                                        selectedGroup = SelectedGroupContext(CatalogGroupKind.FOLDER, group)
                                        loadGroups(
                                            epoch = snapshot.epoch,
                                            profile = active,
                                            kind = CatalogGroupKind.FOLDER,
                                            parentId = group.id,
                                            cursor = null,
                                            append = false,
                                            alsoLoadFolderTracks = true,
                                        )
                                    } else {
                                        selectedGroup = SelectedGroupContext(kind, group)
                                        val filter = when (kind) {
                                            CatalogGroupKind.ARTIST -> TrackFilter(artistId = group.id)
                                            CatalogGroupKind.ALBUM -> TrackFilter(albumId = group.id)
                                            CatalogGroupKind.GENRE -> TrackFilter(genreId = group.id)
                                            CatalogGroupKind.FOLDER -> TrackFilter(folderId = group.id)
                                        }
                                        loadTracks(snapshot.epoch, active, filter, cursor = null, append = false)
                                    }
                                },
                            )
                        }
                    }
                    if (!groupNextCursor.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                loadGroups(
                                    epoch = snapshot.epoch,
                                    profile = active,
                                    kind = kind,
                                    parentId = selectedGroup?.group?.id,
                                    cursor = groupNextCursor,
                                    append = true,
                                )
                            },
                            enabled = !isLoadingMore,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(if (isLoadingMore) "正在加载更多…" else "加载更多${kind.label}")
                        }
                    }
                    if (selectedGroup?.kind == CatalogGroupKind.FOLDER) {
                        Spacer(Modifier.height(14.dp))
                    }
                }

                val showTrackList = !activeSearchQuery.isNullOrBlank() ||
                    selectedTab == CatalogBrowseTab.TRACKS ||
                    selectedGroup != null

                if (showTrackList) {
                    val heading = when {
                        !activeSearchQuery.isNullOrBlank() -> "搜索「$activeSearchQuery」（已加载 ${tracks.size} 首）"
                        trackTotal != null -> "曲目（已加载 ${tracks.size} / $trackTotal 首）"
                        else -> "曲目（${tracks.size} 首）"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = heading,
                            modifier = Modifier.weight(1f),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (tracks.any { it.status != "unavailable" } || !trackNextCursor.isNullOrBlank()) {
                            TextButton(
                                onClick = ::playAllTracks,
                                enabled = !isLoadingMore,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(if (playAllJob == null) "播放全部" else "取消加载")
                            }
                        }
                    }
                    playAllError?.let {
                        Text(
                            text = it,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 13.sp,
                        )
                    }
                    if (playAllJob != null) {
                        Text(
                            text = "正在读取全部曲目…",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                    Spacer(Modifier.height(8.dp))

                    if (tracks.isEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Text(
                                text = if (!activeSearchQuery.isNullOrBlank()) "未找到匹配曲目，可调整关键词重试" else "当前视图暂无曲目",
                                modifier = Modifier.padding(16.dp),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            tracks.forEach { track ->
                                key(track.id) {
                                    CatalogTrackRow(
                                        track = track,
                                        isCurrentPlaying = track.id == playingTrackId,
                                        isOffline = isOffline,
                                        isDownloaded = track.id in downloadedTrackIds,
                                        onPlay = {
                                            cancelPlayAll()
                                            val playable = tracks.filter { it.status != "unavailable" }
                                            val index = playable.indexOfFirst { it.id == track.id }
                                            if (index >= 0) onPlayTrack(playable, index)
                                        },
                                        onPlayNext = {
                                            cancelPlayAll()
                                            onEnqueueTrack(track, true)
                                        },
                                        onAppend = {
                                            cancelPlayAll()
                                            onEnqueueTrack(track, false)
                                        },
                                        onDownload = onDownloadTrack?.let { download -> { download(track) } },
                                        isFavorite = track.id in favoriteTrackIds,
                                        favoriteBusy = track.id in favoriteBusyIds,
                                        onFavorite = onFavoriteTrack?.let { favorite -> { favorite(track) } },
                                        onPlaylist = onAddToPlaylist?.let { playlist -> { playlist(track) } },
                                    )
                                }
                            }
                        }

                        if (!trackNextCursor.isNullOrBlank()) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = {
                                    val q = activeSearchQuery
                                    if (!q.isNullOrBlank()) {
                                        loadSearch(
                                            epoch = snapshot.epoch,
                                            profile = active,
                                            rawQuery = q,
                                            fuzzy = fuzzyEnabled,
                                            cursor = trackNextCursor,
                                            append = true,
                                        )
                                    } else {
                                        loadTracks(
                                            epoch = snapshot.epoch,
                                            profile = active,
                                            filter = currentFilter(),
                                            cursor = trackNextCursor,
                                            append = true,
                                        )
                                    }
                                },
                                enabled = !isLoadingMore,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(if (isLoadingMore) "正在加载更多…" else "加载更多曲目")
                            }
                        }
                    }
                } else if (groups.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Text(
                            text = "当前分类暂无内容",
                            modifier = Modifier.padding(16.dp),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private suspend fun collectPlayableTracks(
    initialTracks: List<MemberTrack>,
    initialCursor: String?,
    nextPage: suspend (String) -> CatalogPageOutcome<MemberTrack>,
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
    val playable = tracks.values.filter { it.status != "unavailable" }
    return if (playable.isEmpty()) {
        CatalogPageOutcome.Failure("当前结果没有可播放的曲目")
    } else {
        CatalogPageOutcome.Loaded(playable, nextCursor = null)
    }
}

@Composable
private fun CatalogGroupRow(
    group: MemberCatalogGroup,
    kind: CatalogGroupKind,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.name.ifBlank { group.sourceAlias ?: "根目录" },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = when (kind) {
                    CatalogGroupKind.ALBUM -> {
                        val artists = group.albumArtists?.joinToString(" / ").orEmpty()
                        if (artists.isNotBlank()) "$artists · ${group.trackCount} 首" else "${group.trackCount} 首"
                    }
                    CatalogGroupKind.FOLDER -> {
                        val alias = group.sourceAlias.orEmpty()
                        val rel = group.relativePath.orEmpty()
                        val pathLabel = if (rel.isBlank()) "$alias（根目录）" else "$alias/$rel"
                        "$pathLabel · ${group.trackCount} 首"
                    }
                    else -> "${group.trackCount} 首"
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
                text = "进入",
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
    isOffline: Boolean,
    isDownloaded: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onAppend: () -> Unit,
    onDownload: (() -> Unit)?,
    onFavorite: (() -> Unit)?,
    isFavorite: Boolean,
    favoriteBusy: Boolean,
    onPlaylist: (() -> Unit)?,
) {
    val title = track.metadata.title.value
    val artist = track.metadata.artists?.value?.joinToString(" / ").orEmpty().ifBlank { "未知艺人" }
    val album = track.metadata.album?.value?.takeIf { it.isNotBlank() }
    val unavailable = track.status == "unavailable" || (isOffline && !isDownloaded)
    val metaLine = buildList {
        add(artist)
        if (album != null) add(album)
        when {
            track.status == "unavailable" -> add("暂不可用")
            isOffline && isDownloaded -> add("可离线播放")
            isOffline -> add("离线不可播")
            isDownloaded -> add("已离线")
        }
    }.joinToString(" · ")

    EasyMusicTrackRow(
        title = title,
        subtitle = metaLine,
        onClick = onPlay,
        isCurrentPlaying = isCurrentPlaying,
        isUnavailable = unavailable,
    ) {
        if (!unavailable && onFavorite != null) {
            FavoriteHeartButton(
                trackTitle = title,
                isFavorite = isFavorite,
                enabled = !favoriteBusy,
                onClick = onFavorite,
                reduceMotion = true,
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
        if (!unavailable) {
            PlaybackItemMenu(label = stringResource(R.string.a11y_more_track, title)) { dismiss ->
                PlaybackMenuAction(stringResource(R.string.a11y_next_in_queue), dismiss, onPlayNext)
                PlaybackMenuAction(stringResource(R.string.a11y_append_queue), dismiss, onAppend)
                if (onDownload != null) PlaybackMenuAction("下载", dismiss, onDownload)
                if (onPlaylist != null) PlaybackMenuAction(stringResource(R.string.a11y_add_playlist, title), dismiss, onPlaylist)
            }
        }
    }
}
