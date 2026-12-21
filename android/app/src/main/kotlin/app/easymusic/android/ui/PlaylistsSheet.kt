package app.easymusic.android.ui

import AssetTrack
import PlaylistDetail
import PlaylistSummary
import PlaylistUpdate
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import app.easymusic.android.library.PersonalLibrary
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.ui.components.EasyMusicTextField
import app.easymusic.android.ui.components.EasyMusicTrackRow
import app.easymusic.android.ui.components.EmeraldVinylPlaceholder
import app.easymusic.android.ui.components.PlaylistArtwork
import app.easymusic.android.ui.components.PlaylistStatusBadge
import app.easymusic.android.ui.components.decodeBoundedCoverBitmap
import app.easymusic.android.ui.components.extractPlaylistHeroTint
import app.easymusic.android.ui.components.rememberPlaylistCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class PlaylistFilterTab(val labelRes: Int) {
    OWNED(R.string.playlist_filter_owned),
    SUBSCRIBED(R.string.playlist_filter_subscribed),
    PUBLIC(R.string.playlist_filter_public),
}

internal enum class PlaylistViewMode {
    LIST,
    GRID,
}

internal data class PlaylistEditDraft(
    val baseVersion: Long,
    val title: String,
    val description: String,
    val isPublic: Boolean,
    val tracks: List<AssetTrack>,
) {
    fun isDirtyComparedTo(original: PlaylistDetail): Boolean =
        title != original.playlist.title ||
            description != original.playlist.description ||
            isPublic != original.playlist.public ||
            tracks.map(AssetTrack::trackId) != original.tracks.map(AssetTrack::trackId)

    fun toUpdate(): PlaylistUpdate = PlaylistUpdate(
        version = baseVersion,
        title = title,
        description = description,
        public = isPublic,
        trackIds = tracks.map(AssetTrack::trackId),
    )
}

internal data class PlaylistConflict(
    val draft: PlaylistEditDraft,
    val serverLatest: PlaylistDetail,
)

internal sealed interface MineRoute {
    data object Home : MineRoute
    data class PlaylistsList(val initialTab: PlaylistFilterTab = PlaylistFilterTab.OWNED) : MineRoute
    data class PlaylistDetailView(val playlistId: String) : MineRoute
}

/**
 * Tab 内全高「个人歌单列表」视图（ADR 0012）：底部双行悬浮迷你播放条保持常驻。
 * 严格遵循 Wire.kt 契约：按真实分页结果展示自建 / 已订阅 / 发现公开，支持列表与双列封面网格切换。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaylistsListScreen(
    library: PersonalLibrary,
    epoch: Long,
    profile: SavedServerProfile,
    initialTab: PlaylistFilterTab,
    isOffline: Boolean,
    onBack: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onReauthRequired: () -> Unit,
    refreshSignal: Int,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val showPublicFilters = profile.playlistSubscriptions || profile.playlistCopy

    var selectedTab by remember(initialTab, showPublicFilters) {
        mutableStateOf(if (!showPublicFilters) PlaylistFilterTab.OWNED else initialTab)
    }
    var viewMode by remember { mutableStateOf(PlaylistViewMode.LIST) }
    var ownedRows by remember(epoch, profile.partitionKey) { mutableStateOf(emptyList<PlaylistSummary>()) }
    var ownedCursor by remember(epoch, profile.partitionKey) { mutableStateOf<String?>(null) }
    var publicRows by remember(epoch, profile.partitionKey) { mutableStateOf(emptyList<PlaylistSummary>()) }
    var publicCursor by remember(epoch, profile.partitionKey) { mutableStateOf<String?>(null) }
    var loading by remember(epoch, profile.partitionKey) { mutableStateOf(false) }
    var error by remember(epoch, profile.partitionKey) { mutableStateOf<String?>(null) }

    fun <T> read(result: ScopedCallResult<T>): T? = when (result) {
        is ScopedCallResult.Success -> result.value
        is ScopedCallResult.Failure -> {
            error = result.error.detail
            if (result.reauthRequired) onReauthRequired()
            null
        }
        ScopedCallResult.StaleDiscarded -> null
    }

    suspend fun loadTabPage(tab: PlaylistFilterTab, next: String? = null) {
        if (isOffline || loading) return
        loading = true
        error = null
        try {
            val isPublicEndpoint = tab != PlaylistFilterTab.OWNED
            val page = read(withContext(Dispatchers.IO) {
                library.playlists(epoch, profile, public = isPublicEndpoint, cursor = next)
            }) ?: return
            if (isPublicEndpoint) {
                publicRows = if (next == null) page.items else (publicRows + page.items).distinctBy { it.id }
                publicCursor = page.nextCursor?.takeIf { it != next }
            } else {
                ownedRows = if (next == null) page.items else (ownedRows + page.items).distinctBy { it.id }
                ownedCursor = page.nextCursor?.takeIf { it != next }
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(epoch, profile.partitionKey, isOffline, selectedTab, refreshSignal) {
        if (isOffline) return@LaunchedEffect
        val needOwned = selectedTab == PlaylistFilterTab.OWNED && ownedRows.isEmpty()
        val needPublic = selectedTab != PlaylistFilterTab.OWNED && publicRows.isEmpty()
        if (needOwned || needPublic || refreshSignal > 0) {
            loadTabPage(selectedTab, null)
        }
    }

    val visibleItems = remember(selectedTab, ownedRows, publicRows) {
        when (selectedTab) {
            PlaylistFilterTab.OWNED -> ownedRows.filter { it.owned }
            PlaylistFilterTab.SUBSCRIBED -> (ownedRows + publicRows)
                .distinctBy { it.id }
                .filter { !it.owned && it.subscribed }
            PlaylistFilterTab.PUBLIC -> publicRows.filter { !it.owned }
        }
    }
    val activeCursor = if (selectedTab == PlaylistFilterTab.OWNED) ownedCursor else publicCursor

    Column(modifier = modifier.fillMaxSize().background(colors.background)) {
        // 顶栏（返回 + 标题 + 视图切换 + 新建）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 6.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_back),
                    contentDescription = stringResource(R.string.playlist_back_to_mine_cd),
                    tint = colors.onBackground,
                )
            }
            Text(
                text = stringResource(R.string.mine_section_playlists),
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onBackground,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            IconButton(
                onClick = {
                    viewMode = if (viewMode == PlaylistViewMode.LIST) PlaylistViewMode.GRID else PlaylistViewMode.LIST
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painter = painterResource(
                        if (viewMode == PlaylistViewMode.LIST) R.drawable.ic_grid else R.drawable.ic_list_view,
                    ),
                    contentDescription = stringResource(
                        if (viewMode == PlaylistViewMode.LIST) R.string.playlist_view_grid_cd else R.string.playlist_view_list_cd,
                    ),
                    modifier = Modifier.size(21.dp),
                    tint = colors.onBackground,
                )
            }
            if (!isOffline) {
                IconButton(onClick = onCreatePlaylist, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_add),
                        contentDescription = stringResource(R.string.a11y_playlist_create),
                        modifier = Modifier.size(23.dp),
                        tint = colors.onBackground,
                    )
                }
            }
        }

        // 分类筛选 FilterChip
        if (showPublicFilters) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlaylistFilterTab.entries.forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        label = { Text(stringResource(tab.labelRes)) },
                        leadingIcon = if (selectedTab == tab) {
                            {
                                Icon(
                                    painter = painterResource(R.drawable.ic_check),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else null,
                    )
                }
            }
        }

        when {
            isOffline -> {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_cloud_off),
                                contentDescription = null,
                                modifier = Modifier.size(32.dp),
                                tint = colors.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                stringResource(R.string.playlist_offline_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.playlist_offline_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            error != null && visibleItems.isEmpty() && !loading -> {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = error ?: context.getString(R.string.playlist_load_failed_retry),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.error,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { scope.launch { loadTabPage(selectedTab, null) } },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.home_reload))
                        }
                    }
                }
            }
            loading && visibleItems.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            visibleItems.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f)),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(modifier = Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))) {
                                EmeraldVinylPlaceholder(modifier = Modifier.fillMaxSize())
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = stringResource(
                                    when (selectedTab) {
                                        PlaylistFilterTab.OWNED -> R.string.playlist_empty_owned_title
                                        PlaylistFilterTab.SUBSCRIBED -> R.string.playlist_empty_subscribed_title
                                        PlaylistFilterTab.PUBLIC -> R.string.a11y_playlist_empty_public
                                    },
                                ),
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.onSurface,
                            )
                            val emptyBodyRes = when (selectedTab) {
                                PlaylistFilterTab.OWNED -> null
                                PlaylistFilterTab.SUBSCRIBED -> R.string.playlist_empty_subscribed_body
                                PlaylistFilterTab.PUBLIC -> R.string.a11y_playlist_empty_public_help
                            }
                            if (emptyBodyRes != null) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = stringResource(emptyBodyRes),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            when (selectedTab) {
                                PlaylistFilterTab.OWNED -> Button(
                                    onClick = onCreatePlaylist,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp),
                                ) { Text(stringResource(R.string.a11y_playlist_create)) }
                                PlaylistFilterTab.SUBSCRIBED -> OutlinedButton(
                                    onClick = { selectedTab = PlaylistFilterTab.PUBLIC },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(24.dp),
                                ) { Text(stringResource(R.string.playlist_discover_public_action)) }
                                PlaylistFilterTab.PUBLIC -> Unit
                            }
                        }
                    }
                }
            }
            viewMode == PlaylistViewMode.LIST -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    error?.let { msg ->
                        item(key = "err_banner") {
                            Text(msg, color = colors.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    items(visibleItems, key = { it.id }) { playlist ->
                        val cover = rememberPlaylistCover(playlist.id, playlist.version, playlist.hasCover, 256)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable(role = Role.Button) { onOpenDetail(playlist.id) },
                            shape = RoundedCornerShape(16.dp),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PlaylistArtwork(
                                    cover = cover,
                                    cornerRadius = 12.dp,
                                    modifier = Modifier.size(60.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (playlist.description.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = playlist.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.height(5.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                                            PlaylistStatusBadge(
                                                isPublic = playlist.public,
                                                subscribed = playlist.subscribed,
                                            )
                                        }
                                    }
                                }
                                Icon(
                                    painter = painterResource(R.drawable.ic_chevron_right),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = colors.onSurfaceVariant.copy(alpha = 0.6f),
                                )
                            }
                        }
                    }
                    activeCursor?.let { next ->
                        item(key = "load_more") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                TextButton(
                                    enabled = !loading,
                                    onClick = { scope.launch { loadTabPage(selectedTab, next) } },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(if (loading) R.string.a11y_processing else R.string.a11y_load_more))
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(visibleItems, key = { it.id }) { playlist ->
                        val cover = rememberPlaylistCover(playlist.id, playlist.version, playlist.hasCover, 384)
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { onOpenDetail(playlist.id) }
                                .padding(bottom = 4.dp),
                        ) {
                            PlaylistArtwork(
                                cover = cover,
                                cornerRadius = 14.dp,
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                            )
                            Spacer(Modifier.height(7.dp))
                            Text(
                                text = playlist.title,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(3.dp))
                            PlaylistStatusBadge(
                                isPublic = playlist.public,
                                subscribed = playlist.subscribed,
                            )
                        }
                    }
                    activeCursor?.let { next ->
                        item(span = { GridItemSpan(2) }, key = "load_more_grid") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                TextButton(
                                    enabled = !loading,
                                    onClick = { scope.launch { loadTabPage(selectedTab, next) } },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(if (loading) R.string.a11y_processing else R.string.a11y_load_more))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tab 内全高「歌单详情与编辑」视图（ADR 0012）：听歌优先，按需进入专属编辑态。
 */
@Composable
internal fun PlaylistDetailScreen(
    library: PersonalLibrary,
    epoch: Long,
    profile: SavedServerProfile,
    playlistId: String,
    queueTracks: List<PlaybackTrack>,
    currentTrackId: String?,
    isPlaying: Boolean,
    favoriteTrackIds: Set<String>,
    canFavorite: Boolean,
    favoriteBusyIds: Set<String>,
    downloadedTrackIds: Set<String>,
    isOffline: Boolean,
    isDarkTheme: Boolean,
    reduceMotion: Boolean,
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    onPlayTracks: (playlistId: String, tracks: List<AssetTrack>, startIndex: Int, shuffle: Boolean) -> Unit,
    onToggleFavorite: (trackId: String, title: String) -> Unit,
    onAddTrackToOtherPlaylist: (PlaybackTrack) -> Unit,
    onGoToLibrary: () -> Unit,
    onShowMessage: (String) -> Unit,
    onShowUndoRemove: (message: String, onUndo: () -> Unit) -> Unit,
    onPlaylistChanged: () -> Unit,
    onReauthRequired: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resolver = context.contentResolver
    val haptic = LocalHapticFeedback.current

    var detail by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf<PlaylistDetail?>(null) }
    var loading by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf(true) }
    var loadError by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf<String?>(null) }
    var busy by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf(false) }

    var editMode by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf(false) }
    var draft by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf<PlaylistEditDraft?>(null) }
    var activeConflict by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf<PlaylistConflict?>(null) }
    var showConflictSheet by remember { mutableStateOf(false) }
    var showBatchQueue by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }

    var coverBitmap by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf<ImageBitmap?>(null) }
    var coverVersionKey by remember(epoch, profile.partitionKey, playlistId) { mutableStateOf<Pair<Long, Boolean>?>(null) }

    var searchQuery by remember(playlistId) { mutableStateOf("") }
    var showSearch by remember(playlistId) { mutableStateOf(false) }
    var offlineOnly by remember(playlistId) { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }

    fun applyLoaded(next: PlaylistDetail) {
        detail = next
        loadError = null
    }

    fun <T> read(result: ScopedCallResult<T>): T? = when (result) {
        is ScopedCallResult.Success -> result.value
        is ScopedCallResult.Failure -> {
            if (result.reauthRequired) onReauthRequired()
            val msg = when (result.error.code) {
                "playlist_version_conflict" -> context.getString(R.string.fix_playlists_sheet_0)
                "playlist_track_unavailable" -> context.getString(R.string.fix_playlists_sheet_1)
                else -> result.error.detail
            }
            onShowMessage(msg)
            null
        }
        ScopedCallResult.StaleDiscarded -> null
    }

    fun runBusy(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    suspend fun fetchDetail() {
        loading = true
        loadError = null
        try {
            when (val res = withContext(Dispatchers.IO) { library.playlist(epoch, profile, playlistId) }) {
                is ScopedCallResult.Success -> applyLoaded(res.value)
                is ScopedCallResult.Failure -> {
                    if (res.reauthRequired) onReauthRequired()
                    loadError = res.error.detail
                }
                ScopedCallResult.StaleDiscarded -> Unit
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(epoch, profile.partitionKey, playlistId) {
        fetchDetail()
    }

    val summary = detail?.playlist
    LaunchedEffect(summary?.id, summary?.version, summary?.hasCover, isOffline) {
        val item = summary ?: return@LaunchedEffect
        val keyPair = item.version to item.hasCover
        if (!item.hasCover) {
            coverBitmap = null
            coverVersionKey = keyPair
            return@LaunchedEffect
        }
        if (isOffline || coverVersionKey == keyPair) return@LaunchedEffect
        coverBitmap = withContext(Dispatchers.IO) {
            val result = library.cover(epoch, profile, item.id) as? ScopedCallResult.Success ?: return@withContext null
            decodeBoundedCoverBitmap(result.value, maxSidePx = 512)
        }
        coverVersionKey = keyPair
    }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val item = summary ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        runBusy {
            val image = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = resolver.getType(uri)?.takeIf { it == "image/png" || it == "image/jpeg" }
                        ?: return@runCatching null
                    val bytes = resolver.openInputStream(uri)?.use {
                        PersonalLibrary.readBounded(it, PersonalLibrary.MAX_COVER_BYTES)
                    } ?: return@runCatching null
                    mime to bytes
                }.getOrNull()
            }
            if (image == null) {
                onShowMessage(context.getString(R.string.fix_playlists_sheet_2))
            } else {
                read(withContext(Dispatchers.IO) {
                    library.setCover(epoch, profile, item.id, item.version, image.first, image.second)
                })?.let { updated ->
                    applyLoaded(updated)
                    draft = draft?.copy(baseVersion = updated.playlist.version)
                    onPlaylistChanged()
                    onShowMessage(context.getString(R.string.playlist_cover_updated))
                }
            }
        }
    }

    fun removeCover() {
        val item = summary ?: return
        runBusy {
            read(withContext(Dispatchers.IO) {
                library.removeCover(epoch, profile, item.id, item.version)
            })?.let { updated ->
                applyLoaded(updated)
                draft = draft?.copy(baseVersion = updated.playlist.version)
                onPlaylistChanged()
                onShowMessage(context.getString(R.string.playlist_cover_removed))
            }
        }
    }

    fun enterEditMode() {
        val current = detail ?: return
        val pendingConflict = activeConflict
        draft = pendingConflict?.draft ?: PlaylistEditDraft(
            baseVersion = current.playlist.version,
            title = current.playlist.title,
            description = current.playlist.description,
            isPublic = current.playlist.public,
            tracks = current.tracks,
        )
        editMode = true
    }

    fun saveDraft() {
        val current = detail ?: return
        val d = draft ?: return
        if (d.title.isBlank()) return
        runBusy {
            val res = withContext(Dispatchers.IO) {
                library.update(epoch, profile, current.playlist.id, d.toUpdate())
            }
            when (res) {
                is ScopedCallResult.Success -> {
                    applyLoaded(res.value)
                    activeConflict = null
                    draft = null
                    editMode = false
                    onPlaylistChanged()
                    onShowMessage(context.getString(R.string.a11y_playlist_saved, res.value.playlist.title))
                }
                is ScopedCallResult.Failure -> {
                    if (res.reauthRequired) {
                        onReauthRequired()
                        onShowMessage(res.error.detail)
                    } else if (res.error.code == "playlist_version_conflict") {
                        val latestRes = withContext(Dispatchers.IO) {
                            library.playlist(epoch, profile, current.playlist.id)
                        }
                        if (latestRes is ScopedCallResult.Success) {
                            applyLoaded(latestRes.value)
                            activeConflict = PlaylistConflict(draft = d, serverLatest = latestRes.value)
                            showConflictSheet = true
                        } else {
                            onShowMessage(context.getString(R.string.fix_playlists_sheet_0))
                        }
                    } else if (res.error.code == "playlist_track_unavailable") {
                        onShowMessage(context.getString(R.string.fix_playlists_sheet_1))
                    } else {
                        onShowMessage(res.error.detail)
                    }
                }
                ScopedCallResult.StaleDiscarded -> Unit
            }
        }
    }

    fun removeTrackInBrowse(index: Int, track: AssetTrack) {
        val current = detail ?: return
        if (!current.playlist.owned || isOffline || index !in current.tracks.indices) return
        val nextTracks = current.tracks.toMutableList().apply { removeAt(index) }
        val update = PlaylistUpdate(
            version = current.playlist.version,
            title = current.playlist.title,
            description = current.playlist.description,
            public = current.playlist.public,
            trackIds = nextTracks.map(AssetTrack::trackId),
        )
        runBusy {
            read(withContext(Dispatchers.IO) {
                library.update(epoch, profile, current.playlist.id, update)
            })?.let { updated ->
                applyLoaded(updated)
                onPlaylistChanged()
                onShowMessage(context.getString(R.string.playlist_detail_removed_saved, track.title))
            }
        }
    }

    val currentDetail = detail
    val activeDraft = if (editMode) draft else null
    val isDirty = currentDetail != null && activeDraft?.isDirtyComparedTo(currentDetail) == true

    BackHandler(enabled = editMode) {
        if (isDirty) showDiscardDialog = true else {
            editMode = false
            draft = null
        }
    }

    if (loading && currentDetail == null) {
        Column(modifier = modifier.fillMaxSize().background(colors.background)) {
            Row(modifier = Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.a11y_back), tint = colors.onBackground)
                }
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }

    if (currentDetail == null) {
        Column(modifier = modifier.fillMaxSize().background(colors.background)) {
            Row(modifier = Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.a11y_back), tint = colors.onBackground)
                }
            }
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = loadError ?: stringResource(R.string.playlist_load_failed_retry),
                        color = colors.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { scope.launch { fetchDetail() } },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.home_reload))
                    }
                }
            }
        }
        return
    }

    val playlist = currentDetail.playlist
    val heroTint = remember(coverBitmap, isDarkTheme) { extractPlaylistHeroTint(coverBitmap, isDarkTheme) }
    val displayTracks = remember(currentDetail.tracks, searchQuery, offlineOnly, downloadedTrackIds) {
        currentDetail.tracks.filter { track ->
            val q = searchQuery.trim()
            val matchQuery = q.isEmpty() ||
                track.title.contains(q, ignoreCase = true) ||
                track.artist.contains(q, ignoreCase = true)
            val matchOffline = !offlineOnly || track.trackId in downloadedTrackIds
            matchQuery && matchOffline
        }
    }
    val offlineCount = currentDetail.tracks.count { it.trackId in downloadedTrackIds }

    AnimatedContent(
        targetState = editMode && activeDraft != null,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "playlistDetailMode",
        modifier = modifier.fillMaxSize(),
    ) { inEdit ->
        if (inEdit && activeDraft != null) {
            PlaylistEditView(
                original = currentDetail,
                draft = activeDraft,
                cover = coverBitmap,
                downloadedTrackIds = downloadedTrackIds,
                queueCount = queueTracks.size,
                busy = busy,
                isDirty = isDirty,
                activeConflict = activeConflict,
                onUpdateDraft = { draft = it },
                onRequestCancel = {
                    if (isDirty) showDiscardDialog = true else {
                        editMode = false
                        draft = null
                    }
                },
                onSave = ::saveDraft,
                onPickCover = { coverPicker.launch(arrayOf("image/png", "image/jpeg")) },
                onRemoveCover = ::removeCover,
                onOpenBatchQueueAdd = { showBatchQueue = true },
                onOpenConflictSheet = { showConflictSheet = true },
                onRequestDelete = { confirmDelete = true },
                onDraftTrackRemoved = { title, prevTracks ->
                    onShowUndoRemove(context.getString(R.string.playlist_detail_removed_undo, title)) {
                        draft = draft?.copy(tracks = prevTracks)
                    }
                },
                onMoveHaptic = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().background(colors.background),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item(key = "hero") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to heroTint,
                                        0.72f to heroTint.copy(alpha = 0.45f),
                                        1.0f to colors.background,
                                    ),
                                ),
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_arrow_back),
                                    contentDescription = stringResource(R.string.a11y_back),
                                    tint = colors.onBackground,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (currentDetail.tracks.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        showSearch = !showSearch
                                        if (!showSearch) searchQuery = ""
                                    },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_search),
                                        contentDescription = stringResource(R.string.playlist_detail_search_cd),
                                        modifier = Modifier.size(21.dp),
                                        tint = if (showSearch) colors.primary else colors.onBackground,
                                    )
                                }
                            }
                            Box {
                                IconButton(
                                    onClick = { showMoreMenu = true },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.thin_more),
                                        contentDescription = stringResource(R.string.playlist_detail_more_cd),
                                        modifier = Modifier.size(22.dp),
                                        tint = colors.onBackground,
                                    )
                                }
                                DropdownMenu(
                                    expanded = showMoreMenu,
                                    onDismissRequest = { showMoreMenu = false },
                                ) {
                                    if (playlist.owned) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.playlist_detail_edit_full)) },
                                            enabled = !isOffline && !busy,
                                            onClick = {
                                                showMoreMenu = false
                                                enterEditMode()
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.playlist_detail_cover_action)) },
                                            enabled = !isOffline && !busy,
                                            onClick = {
                                                showMoreMenu = false
                                                coverPicker.launch(arrayOf("image/png", "image/jpeg"))
                                            },
                                        )
                                        if (playlist.hasCover) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.playlist_detail_cover_remove)) },
                                                enabled = !isOffline && !busy,
                                                onClick = {
                                                    showMoreMenu = false
                                                    removeCover()
                                                },
                                            )
                                        }
                                        if (queueTracks.isNotEmpty()) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.playlist_detail_batch_queue)) },
                                                enabled = !isOffline && !busy,
                                                onClick = {
                                                    showMoreMenu = false
                                                    enterEditMode()
                                                    showBatchQueue = true
                                                },
                                            )
                                        }
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.playlist_detail_delete), color = colors.error) },
                                            enabled = !isOffline && !busy,
                                            onClick = {
                                                showMoreMenu = false
                                                confirmDelete = true
                                            },
                                        )
                                    } else {
                                        if (profile.playlistSubscriptions) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            if (playlist.subscribed) R.string.playlist_detail_unsubscribe_full
                                                            else R.string.playlist_detail_subscribe_full,
                                                        ),
                                                    )
                                                },
                                                enabled = !isOffline && !busy,
                                                onClick = {
                                                    showMoreMenu = false
                                                    runBusy {
                                                        val targetSub = !playlist.subscribed
                                                        if (read(withContext(Dispatchers.IO) {
                                                                library.subscribe(epoch, profile, playlist.id, targetSub)
                                                            }) != null
                                                        ) {
                                                            read(withContext(Dispatchers.IO) {
                                                                library.playlist(epoch, profile, playlist.id)
                                                            })?.let { updated ->
                                                                applyLoaded(updated)
                                                                onPlaylistChanged()
                                                                onShowMessage(
                                                                    context.getString(
                                                                        if (targetSub) R.string.playlist_subscribed_notice
                                                                        else R.string.playlist_unsubscribed_notice,
                                                                        updated.playlist.title,
                                                                    ),
                                                                )
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                        if (playlist.public && profile.playlistCopy) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.playlist_detail_clone)) },
                                                enabled = !isOffline && !busy,
                                                onClick = {
                                                    showMoreMenu = false
                                                    runBusy {
                                                        read(withContext(Dispatchers.IO) {
                                                            library.copy(epoch, profile, playlist.id)
                                                        })?.let { copied ->
                                                            onPlaylistChanged()
                                                            onShowMessage(
                                                                context.getString(
                                                                    R.string.playlist_copied_notice,
                                                                    copied.playlist.title,
                                                                ),
                                                            )
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlaylistArtwork(
                                cover = coverBitmap,
                                cornerRadius = 16.dp,
                                modifier = Modifier
                                    .size(116.dp)
                                    .shadow(
                                        elevation = 10.dp,
                                        shape = RoundedCornerShape(16.dp),
                                        ambientColor = Color.Black.copy(alpha = 0.22f),
                                        spotColor = Color.Black.copy(alpha = 0.22f),
                                    ),
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                PlaylistStatusBadge(
                                    isPublic = playlist.public,
                                    subscribed = playlist.subscribed,
                                    onHeroTint = true,
                                )
                                Spacer(Modifier.height(7.dp))
                                Text(
                                    text = playlist.title,
                                    fontSize = 22.sp,
                                    lineHeight = 28.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onBackground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    text = stringResource(R.string.playlist_detail_track_count, currentDetail.tracks.size),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                if (offlineCount > 0) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = stringResource(R.string.playlist_detail_offline_count, offlineCount),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = colors.primary,
                                    )
                                }
                            }
                        }

                        if (playlist.description.isNotBlank()) {
                            Text(
                                text = playlist.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                            )
                        }

                        // 主操作栏：按自建与公开歌单清晰分流
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val playable = currentDetail.tracks.filter {
                                it.status == "active" && (!isOffline || it.trackId in downloadedTrackIds)
                            }
                            Button(
                                onClick = { if (playable.isNotEmpty()) onPlayTracks(playlist.id, playable, 0, false) },
                                enabled = playable.isNotEmpty(),
                                shape = RoundedCornerShape(24.dp),
                                contentPadding = PaddingValues(horizontal = 18.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.play_arrow_round),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(stringResource(R.string.playlist_detail_play_all), maxLines = 1)
                            }

                            if (playable.size > 1) {
                                Surface(
                                    shape = CircleShape,
                                    color = colors.surfaceContainerHighest.copy(alpha = 0.85f),
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable(
                                            role = Role.Button,
                                            onClickLabel = stringResource(R.string.playlist_detail_shuffle),
                                        ) {
                                            val startIdx = (playable.indices).random()
                                            onPlayTracks(playlist.id, playable, startIdx, true)
                                        },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_shuffle),
                                            contentDescription = stringResource(R.string.playlist_detail_shuffle),
                                            modifier = Modifier.size(20.dp),
                                            tint = colors.onSurface,
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.weight(1f))

                            if (playlist.owned) {
                                OutlinedButton(
                                    onClick = ::enterEditMode,
                                    enabled = !isOffline && !busy,
                                    shape = RoundedCornerShape(24.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_edit),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(stringResource(R.string.playlist_detail_edit), fontSize = 13.sp, maxLines = 1)
                                }
                            } else {
                                if (profile.playlistSubscriptions) {
                                    OutlinedButton(
                                        onClick = {
                                            runBusy {
                                                val targetSub = !playlist.subscribed
                                                if (read(withContext(Dispatchers.IO) {
                                                        library.subscribe(epoch, profile, playlist.id, targetSub)
                                                    }) != null
                                                ) {
                                                    read(withContext(Dispatchers.IO) {
                                                        library.playlist(epoch, profile, playlist.id)
                                                    })?.let { updated ->
                                                        applyLoaded(updated)
                                                        onPlaylistChanged()
                                                        onShowMessage(
                                                            context.getString(
                                                                if (targetSub) R.string.playlist_subscribed_notice
                                                                else R.string.playlist_unsubscribed_notice,
                                                                updated.playlist.title,
                                                            ),
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        enabled = !isOffline && !busy,
                                        shape = RoundedCornerShape(24.dp),
                                        contentPadding = PaddingValues(horizontal = 13.dp),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                        border = BorderStroke(1.dp, if (playlist.subscribed) colors.primary else colors.outline.copy(alpha = 0.5f)),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = if (playlist.subscribed) colors.primary else colors.onSurface,
                                        ),
                                    ) {
                                        Text(
                                            stringResource(
                                                if (playlist.subscribed) R.string.playlist_detail_subscribed
                                                else R.string.playlist_detail_subscribe,
                                            ),
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (playlist.public && profile.playlistCopy) {
                                    IconButton(
                                        onClick = {
                                            runBusy {
                                                read(withContext(Dispatchers.IO) {
                                                    library.copy(epoch, profile, playlist.id)
                                                })?.let { copied ->
                                                    onPlaylistChanged()
                                                    onShowMessage(
                                                        context.getString(
                                                            R.string.playlist_copied_notice,
                                                            copied.playlist.title,
                                                        ),
                                                    )
                                                }
                                            }
                                        },
                                        enabled = !isOffline && !busy,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(colors.surfaceContainerHighest.copy(alpha = 0.72f)),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_copy),
                                            contentDescription = stringResource(R.string.playlist_detail_clone),
                                            modifier = Modifier.size(19.dp),
                                            tint = colors.onSurface,
                                        )
                                    }
                                }
                            }
                        }

                        // 若存在未处理的 409 版本冲突，提示条常驻可见
                        activeConflict?.let { conflict ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colors.errorContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .clickable { showConflictSheet = true },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_warning),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = colors.onErrorContainer,
                                    )
                                    Text(
                                        text = stringResource(R.string.playlist_conflict_banner, conflict.serverLatest.playlist.version),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onErrorContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = stringResource(R.string.playlist_conflict_resolve),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.onErrorContainer,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }

                if (showSearch || isOffline) {
                    item(key = "filter_bar") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (showSearch) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 44.dp)
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(colors.surfaceContainerHighest.copy(alpha = 0.7f))
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_search),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = colors.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Box(modifier = Modifier.weight(1f)) {
                                        if (searchQuery.isEmpty()) {
                                            Text(
                                                stringResource(R.string.playlist_detail_search_hint),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.onSurfaceVariant,
                                            )
                                        }
                                        BasicTextField(
                                            value = searchQuery,
                                            onValueChange = { searchQuery = it },
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                                            cursorBrush = SolidColor(colors.primary),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    if (searchQuery.isNotEmpty()) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_close),
                                            contentDescription = stringResource(R.string.playlist_detail_search_clear),
                                            modifier = Modifier.size(20.dp).clickable { searchQuery = "" },
                                            tint = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            if (isOffline) {
                                FilterChip(
                                    selected = offlineOnly,
                                    onClick = { offlineOnly = !offlineOnly },
                                    label = { Text(stringResource(R.string.playlist_detail_offline_only)) },
                                )
                            }
                        }
                    }
                }

                if (currentDetail.tracks.isEmpty()) {
                    item(key = "empty") {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            shape = RoundedCornerShape(18.dp),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(modifier = Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))) {
                                    EmeraldVinylPlaceholder(modifier = Modifier.fillMaxSize())
                                }
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.playlist_detail_empty_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSurface,
                                )
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    stringResource(R.string.playlist_detail_empty_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                )
                                if (playlist.owned && !isOffline) {
                                    Spacer(Modifier.height(14.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (queueTracks.isNotEmpty()) {
                                            Button(
                                                onClick = {
                                                    enterEditMode()
                                                    showBatchQueue = true
                                                },
                                                shape = RoundedCornerShape(24.dp),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) { Text(stringResource(R.string.playlist_detail_add_from_queue)) }
                                        }
                                        OutlinedButton(
                                            onClick = onGoToLibrary,
                                            shape = RoundedCornerShape(24.dp),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(stringResource(R.string.playlist_detail_go_library)) }
                                    }
                                }
                            }
                        }
                    }
                } else if (displayTracks.isEmpty()) {
                    item(key = "no_match") {
                        Text(
                            stringResource(R.string.playlist_detail_no_match),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                        )
                    }
                } else {
                    itemsIndexed(displayTracks, key = { idx, t -> "${playlist.id}-${t.trackId}-$idx" }) { _, track ->
                        var rowMenu by remember { mutableStateOf(false) }
                        val origIndex = currentDetail.tracks.indexOfFirst { it.trackId == track.trackId }
                        val isDownloaded = track.trackId in downloadedTrackIds
                        val unavailable = track.status != "active" || (isOffline && !isDownloaded)
                        val statusLabel = when (track.status) {
                            "delisted" -> context.getString(R.string.fix_playlists_sheet_16)
                            "missing", "unavailable" -> context.getString(R.string.fix_playlists_sheet_17)
                            else -> when {
                                isOffline && isDownloaded -> context.getString(R.string.fix_playlists_sheet_18)
                                isOffline -> context.getString(R.string.fix_playlists_sheet_19)
                                isDownloaded -> context.getString(R.string.fix_playlists_sheet_20)
                                else -> ""
                            }
                        }
                        val subtitle = listOf(track.artist, statusLabel)
                            .filter(String::isNotBlank)
                            .joinToString(" · ")
                            .ifBlank { context.getString(R.string.fix_playlists_sheet_21) }
                        val isCurrent = track.trackId == currentTrackId

                        EasyMusicTrackRow(
                            title = track.title,
                            subtitle = subtitle,
                            modifier = Modifier.padding(horizontal = 16.dp),
                            isCurrentPlaying = isCurrent && isPlaying,
                            isUnavailable = unavailable,
                            onClick = {
                                val playable = displayTracks.withIndex().filter {
                                    it.value.status == "active" && (!isOffline || it.value.trackId in downloadedTrackIds)
                                }
                                val start = playable.indexOfFirst { it.value.trackId == track.trackId }
                                if (start >= 0) {
                                    onPlayTracks(playlist.id, playable.map { it.value }, start, false)
                                }
                            },
                        ) {
                            if (canFavorite && !isOffline && track.status == "active") {
                                FavoriteHeartButton(
                                    trackTitle = track.title,
                                    isFavorite = track.trackId in favoriteTrackIds,
                                    enabled = track.trackId !in favoriteBusyIds,
                                    onClick = { onToggleFavorite(track.trackId, track.title) },
                                    reduceMotion = reduceMotion,
                                    inactiveTint = colors.onSurfaceVariant,
                                    favoriteTint = colors.primary,
                                    iconSizeDp = 21,
                                )
                            }
                            Box {
                                IconButton(
                                    onClick = { rowMenu = true },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.thin_more),
                                        contentDescription = stringResource(R.string.playlist_detail_track_more_cd, track.title),
                                        modifier = Modifier.size(20.dp),
                                        tint = colors.onSurfaceVariant,
                                    )
                                }
                                DropdownMenu(
                                    expanded = rowMenu,
                                    onDismissRequest = { rowMenu = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.playlist_detail_add_other)) },
                                        enabled = !isOffline && track.status == "active",
                                        onClick = {
                                            rowMenu = false
                                            onAddTrackToOtherPlaylist(PlaybackTrack(track.trackId, track.title, track.artist))
                                        },
                                    )
                                    if (playlist.owned) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.playlist_detail_remove_from_here), color = colors.error) },
                                            enabled = !isOffline && !busy,
                                            onClick = {
                                                rowMenu = false
                                                if (origIndex >= 0) removeTrackInBrowse(origIndex, track)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.playlist_edit_discard_title)) },
            text = { Text(stringResource(R.string.playlist_edit_discard_body)) },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.playlist_edit_keep))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        editMode = false
                        draft = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.playlist_edit_discard), color = colors.error)
                }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(context.getString(R.string.fix_playlists_sheet_28)) },
            text = { Text(context.getString(R.string.fix_playlists_sheet_29, playlist.title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        runBusy {
                            if (read(withContext(Dispatchers.IO) {
                                    library.delete(epoch, profile, playlist.id, playlist.version)
                                }) != null
                            ) {
                                onShowMessage(context.getString(R.string.playlist_deleted_notice, playlist.title))
                                onPlaylistChanged()
                                onDeleted()
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(context.getString(R.string.fix_playlists_sheet_30), color = colors.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.a11y_cancel))
                }
            },
        )
    }

    if (showBatchQueue && activeDraft != null) {
        BatchAddFromQueueSheet(
            queueTracks = queueTracks,
            existingTrackIds = activeDraft.tracks.map(AssetTrack::trackId).toSet(),
            onDismiss = { showBatchQueue = false },
            onConfirmAdd = { additions ->
                val addedAssets = additions.map { AssetTrack(it.trackId, it.title, it.artist, "active") }
                draft = activeDraft.copy(tracks = activeDraft.tracks + addedAssets)
                showBatchQueue = false
                onShowMessage(context.getString(R.string.playlist_batch_added_notice, addedAssets.size))
            },
        )
    }

    if (showConflictSheet) {
        val conflict = activeConflict
        if (conflict != null) {
            ConflictResolutionSheet(
                conflict = conflict,
                onDismiss = { showConflictSheet = false },
                onUseServer = {
                    applyLoaded(conflict.serverLatest)
                    draft = PlaylistEditDraft(
                        baseVersion = conflict.serverLatest.playlist.version,
                        title = conflict.serverLatest.playlist.title,
                        description = conflict.serverLatest.playlist.description,
                        isPublic = conflict.serverLatest.playlist.public,
                        tracks = conflict.serverLatest.tracks,
                    )
                    activeConflict = null
                    showConflictSheet = false
                },
                onKeepLocal = {
                    draft = conflict.draft.copy(baseVersion = conflict.serverLatest.playlist.version)
                    activeConflict = null
                    showConflictSheet = false
                },
            )
        }
    }
}

@Composable
private fun PlaylistEditView(
    original: PlaylistDetail,
    draft: PlaylistEditDraft,
    cover: ImageBitmap?,
    downloadedTrackIds: Set<String>,
    queueCount: Int,
    busy: Boolean,
    isDirty: Boolean,
    activeConflict: PlaylistConflict?,
    onUpdateDraft: (PlaylistEditDraft) -> Unit,
    onRequestCancel: () -> Unit,
    onSave: () -> Unit,
    onPickCover: () -> Unit,
    onRemoveCover: () -> Unit,
    onOpenBatchQueueAdd: () -> Unit,
    onOpenConflictSheet: () -> Unit,
    onRequestDelete: () -> Unit,
    onDraftTrackRemoved: (title: String, previousTracks: List<AssetTrack>) -> Unit,
    onMoveHaptic: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.fillMaxSize().background(colors.background)) {
        Surface(color = colors.surface, tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    enabled = !busy,
                    onClick = onRequestCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.a11y_cancel), color = colors.onSurfaceVariant)
                }
                Text(
                    text = stringResource(R.string.playlist_edit_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                Button(
                    onClick = onSave,
                    enabled = !busy && isDirty && draft.title.isNotBlank(),
                    shape = RoundedCornerShape(22.dp),
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    modifier = Modifier.heightIn(min = 44.dp),
                ) {
                    Text(stringResource(if (busy) R.string.a11y_processing else R.string.playlist_edit_save))
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (activeConflict != null) {
                item(key = "conflict") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = stringResource(R.string.playlist_conflict_edit_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onErrorContainer,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(
                                    R.string.playlist_conflict_edit_body,
                                    draft.baseVersion,
                                    activeConflict.serverLatest.playlist.version,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onErrorContainer,
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onOpenConflictSheet,
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier.heightIn(min = 44.dp),
                            ) {
                                Text(stringResource(R.string.playlist_conflict_compare_btn), color = colors.onErrorContainer)
                            }
                        }
                    }
                }
            }

            item(key = "meta") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(76.dp)
                                    .clickable(enabled = !busy, role = Role.Button, onClick = onPickCover),
                            ) {
                                PlaylistArtwork(cover = cover, cornerRadius = 14.dp, modifier = Modifier.fillMaxSize())
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(4.dp)
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.62f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_edit),
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = Color.White,
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(
                                        if (original.playlist.hasCover) R.string.playlist_edit_cover_custom
                                        else R.string.playlist_edit_cover_default,
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = stringResource(R.string.playlist_edit_cover_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(
                                        text = stringResource(R.string.playlist_edit_cover_choose),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(enabled = !busy, onClick = onPickCover)
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                    if (original.playlist.hasCover) {
                                        Text(
                                            text = stringResource(R.string.playlist_detail_cover_remove),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.onSurfaceVariant,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable(enabled = !busy, onClick = onRemoveCover)
                                                .padding(horizontal = 4.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = draft.title,
                            onValueChange = { if (it.length <= 200) onUpdateDraft(draft.copy(title = it)) },
                            label = { Text(stringResource(R.string.playlist_edit_title_label)) },
                            enabled = !busy,
                            isError = draft.title.isBlank(),
                            supportingText = if (draft.title.isBlank()) {
                                { Text(stringResource(R.string.playlist_edit_title_empty)) }
                            } else null,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        )

                        OutlinedTextField(
                            value = draft.description,
                            onValueChange = { if (it.length <= 2000) onUpdateDraft(draft.copy(description = it)) },
                            label = { Text(stringResource(R.string.playlist_edit_desc_label)) },
                            enabled = !busy,
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(
                                    selected = !draft.isPublic,
                                    enabled = !busy,
                                    onClick = { onUpdateDraft(draft.copy(isPublic = false)) },
                                    leadingIcon = {
                                        Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(16.dp))
                                    },
                                    label = { Text(stringResource(R.string.a11y_private)) },
                                )
                                FilterChip(
                                    selected = draft.isPublic,
                                    enabled = !busy,
                                    onClick = { onUpdateDraft(draft.copy(isPublic = true)) },
                                    leadingIcon = {
                                        Icon(painterResource(R.drawable.ic_globe), null, Modifier.size(16.dp))
                                    },
                                    label = { Text(stringResource(R.string.a11y_public)) },
                                )
                            }
                            Text(
                                text = stringResource(
                                    if (draft.isPublic) R.string.playlist_edit_public_hint
                                    else R.string.playlist_edit_private_hint,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "tracks_header") {
                Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.playlist_edit_tracks_header, draft.tracks.size),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.onBackground,
                        modifier = Modifier.weight(1f),
                    )
                    if (queueCount > 0) {
                        TextButton(
                            enabled = !busy,
                            onClick = onOpenBatchQueueAdd,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.playlist_edit_batch_queue_btn))
                        }
                    }
                }
            }

            itemsIndexed(draft.tracks, key = { idx, t -> "edit-${t.trackId}-$idx" }) { index, track ->
                val isDownloaded = track.trackId in downloadedTrackIds
                val isAbnormal = track.status != "active"
                val sub = listOfNotNull(
                    track.artist.takeIf { it.isNotBlank() },
                    when (track.status) {
                        "delisted" -> stringResource(R.string.fix_playlists_sheet_16)
                        "missing", "unavailable" -> stringResource(R.string.fix_playlists_sheet_17)
                        else -> null
                    },
                    stringResource(R.string.playlist_now_offline).takeIf { isDownloaded && !isAbnormal },
                ).joinToString(" · ")

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isAbnormal) colors.error else colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            enabled = !busy && index > 0,
                            onClick = {
                                onMoveHaptic()
                                val next = draft.tracks.toMutableList().apply { add(index - 1, removeAt(index)) }
                                onUpdateDraft(draft.copy(tracks = next))
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_up),
                                contentDescription = stringResource(R.string.playlist_edit_move_up_cd, track.title),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            enabled = !busy && index < draft.tracks.lastIndex,
                            onClick = {
                                onMoveHaptic()
                                val next = draft.tracks.toMutableList().apply { add(index + 1, removeAt(index)) }
                                onUpdateDraft(draft.copy(tracks = next))
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_arrow_down),
                                contentDescription = stringResource(R.string.playlist_edit_move_down_cd, track.title),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(
                            enabled = !busy,
                            onClick = {
                                val backup = draft.tracks
                                val next = backup.toMutableList().apply { removeAt(index) }
                                onUpdateDraft(draft.copy(tracks = next))
                                onDraftTrackRemoved(track.title, backup)
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete),
                                contentDescription = stringResource(R.string.playlist_edit_remove_cd, track.title),
                                modifier = Modifier.size(18.dp),
                                tint = colors.error,
                            )
                        }
                    }
                }
            }

            item(key = "delete") {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    enabled = !busy,
                    onClick = onRequestDelete,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(18.dp), tint = colors.error)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.playlist_detail_delete), color = colors.error)
                }
            }
        }
    }
}

/**
 * 轻量化「添加到歌单」弹层（ADR 0012）：一键加入自有歌单、防重复添加、行内新建并加入。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistSheet(
    library: PersonalLibrary,
    epoch: Long,
    profile: SavedServerProfile,
    track: PlaybackTrack,
    onAdded: (String) -> Unit,
    onReauthRequired: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var ownedPlaylists by remember(epoch, profile.partitionKey) { mutableStateOf(emptyList<PlaylistSummary>()) }
    var cursor by remember(epoch, profile.partitionKey) { mutableStateOf<String?>(null) }
    var loading by remember(epoch, profile.partitionKey) { mutableStateOf(true) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    val containedIds = remember(epoch, profile.partitionKey, track.trackId) { mutableStateMapOf<String, Boolean>() }

    suspend fun loadPage(next: String? = null) {
        loading = true
        error = null
        try {
            when (val res = withContext(Dispatchers.IO) { library.playlists(epoch, profile, public = false, cursor = next) }) {
                is ScopedCallResult.Success -> {
                    val onlyOwned = res.value.items.filter { it.owned }
                    ownedPlaylists = if (next == null) onlyOwned else (ownedPlaylists + onlyOwned).distinctBy { it.id }
                    cursor = res.value.nextCursor?.takeIf { it != next }
                }
                is ScopedCallResult.Failure -> {
                    if (res.reauthRequired) onReauthRequired()
                    error = res.error.detail
                }
                ScopedCallResult.StaleDiscarded -> Unit
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(epoch, profile.partitionKey) { loadPage(null) }

    fun addTo(summary: PlaylistSummary) {
        if (busyId != null) return
        busyId = summary.id
        error = null
        notice = null
        scope.launch {
            try {
                val detailRes = withContext(Dispatchers.IO) { library.playlist(epoch, profile, summary.id) }
                val detail = when (detailRes) {
                    is ScopedCallResult.Success -> detailRes.value
                    is ScopedCallResult.Failure -> {
                        if (detailRes.reauthRequired) onReauthRequired()
                        error = detailRes.error.detail
                        return@launch
                    }
                    ScopedCallResult.StaleDiscarded -> return@launch
                }
                if (detail.tracks.any { it.trackId == track.trackId }) {
                    containedIds[summary.id] = true
                    notice = context.getString(R.string.a11y_playlist_contains, track.title)
                    return@launch
                }
                val update = PlaylistUpdate(
                    version = detail.playlist.version,
                    title = detail.playlist.title,
                    description = detail.playlist.description,
                    public = detail.playlist.public,
                    trackIds = detail.tracks.map(AssetTrack::trackId) + track.trackId,
                )
                when (val saveRes = withContext(Dispatchers.IO) { library.update(epoch, profile, detail.playlist.id, update) }) {
                    is ScopedCallResult.Success -> {
                        containedIds[summary.id] = true
                        onAdded(context.getString(R.string.a11y_playlist_added, track.title, saveRes.value.playlist.title))
                        onDismiss()
                    }
                    is ScopedCallResult.Failure -> {
                        if (saveRes.reauthRequired) onReauthRequired()
                        error = if (saveRes.error.code == "playlist_version_conflict") {
                            context.getString(R.string.fix_playlists_sheet_0)
                        } else saveRes.error.detail
                    }
                    ScopedCallResult.StaleDiscarded -> Unit
                }
            } finally {
                busyId = null
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.playlist_add_sheet_title),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.playlist_add_sheet_subtitle, track.title),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))

            // 行内新建歌单并直接加入
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.primary.copy(alpha = 0.08f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = busyId == null, role = Role.Button) { showCreate = true },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_add), null, Modifier.size(20.dp), tint = colors.primary)
                    Text(
                        stringResource(R.string.playlist_add_create_inline),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.primary,
                    )
                }
            }

            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            notice?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }

            Spacer(Modifier.height(10.dp))

            if (loading && ownedPlaylists.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (ownedPlaylists.isEmpty()) {
                Text(
                    stringResource(R.string.playlist_add_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 18.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(ownedPlaylists, key = { it.id }) { summary ->
                        val cover = rememberPlaylistCover(summary.id, summary.version, summary.hasCover, 128)
                        val alreadyIn = containedIds[summary.id] == true
                        val rowBusy = busyId == summary.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = busyId == null && !alreadyIn, role = Role.Button) { addTo(summary) }
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlaylistArtwork(cover = cover, cornerRadius = 10.dp, modifier = Modifier.size(46.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    summary.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    stringResource(if (summary.public) R.string.a11y_public else R.string.a11y_private),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            when {
                                rowBusy -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                alreadyIn -> Text(
                                    stringResource(R.string.playlist_add_already_in),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.primary,
                                )
                                else -> Text(
                                    stringResource(R.string.playlist_add_tap_hint),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    cursor?.let { next ->
                        item(key = "more") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                TextButton(
                                    enabled = !loading,
                                    onClick = { scope.launch { loadPage(next) } },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.a11y_load_more)) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        CreatePlaylistDialog(
            busy = busyId != null,
            onDismiss = { showCreate = false },
            onCreate = { title, desc ->
                busyId = "__create__"
                error = null
                scope.launch {
                    try {
                        val createRes = withContext(Dispatchers.IO) { library.create(epoch, profile, title, desc) }
                        val created = when (createRes) {
                            is ScopedCallResult.Success -> createRes.value
                            is ScopedCallResult.Failure -> {
                                if (createRes.reauthRequired) onReauthRequired()
                                error = createRes.error.detail
                                return@launch
                            }
                            ScopedCallResult.StaleDiscarded -> return@launch
                        }
                        val update = PlaylistUpdate(
                            version = created.playlist.version,
                            title = created.playlist.title,
                            description = created.playlist.description,
                            public = created.playlist.public,
                            trackIds = listOf(track.trackId),
                        )
                        when (val saveRes = withContext(Dispatchers.IO) { library.update(epoch, profile, created.playlist.id, update) }) {
                            is ScopedCallResult.Success -> {
                                showCreate = false
                                onAdded(context.getString(R.string.a11y_playlist_added, track.title, saveRes.value.playlist.title))
                                onDismiss()
                            }
                            is ScopedCallResult.Failure -> {
                                if (saveRes.reauthRequired) onReauthRequired()
                                error = saveRes.error.detail
                            }
                            ScopedCallResult.StaleDiscarded -> Unit
                        }
                    } finally {
                        busyId = null
                    }
                }
            },
        )
    }
}

/** 批量从播放队列挑歌加入草稿（Checkbox 列表 + 全选 / 取消全选）。 */
@Composable
internal fun BatchAddFromQueueSheet(
    queueTracks: List<PlaybackTrack>,
    existingTrackIds: Set<String>,
    onDismiss: () -> Unit,
    onConfirmAdd: (List<PlaybackTrack>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val uniqueQueue = remember(queueTracks) { queueTracks.distinctBy { it.trackId } }
    val selectableIds = remember(uniqueQueue, existingTrackIds) {
        uniqueQueue.map { it.trackId }.filter { it !in existingTrackIds }.toSet()
    }
    var selected by remember(selectableIds) { mutableStateOf(selectableIds) }
    val allAlreadyIn = selectableIds.isEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.playlist_batch_title)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (allAlreadyIn) {
                    Text(
                        stringResource(R.string.playlist_batch_all_in),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = { selected = if (selected.size == selectableIds.size) emptySet() else selectableIds },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(
                                    if (selected.size == selectableIds.size) R.string.playlist_batch_clear_all
                                    else R.string.playlist_batch_select_all,
                                ),
                            )
                        }
                    }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.5f)) {
                    items(uniqueQueue, key = { it.trackId }) { track ->
                        val exists = track.trackId in existingTrackIds
                        val checked = !exists && track.trackId in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !exists) {
                                    selected = if (track.trackId in selected) selected - track.trackId else selected + track.trackId
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked || exists,
                                enabled = !exists,
                                onCheckedChange = {
                                    if (!exists) {
                                        selected = if (track.trackId in selected) selected - track.trackId else selected + track.trackId
                                    }
                                },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (exists) colors.onSurfaceVariant else colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (exists) stringResource(R.string.playlist_add_already_in) else track.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.a11y_cancel))
            }
        },
        confirmButton = {
            val additions = uniqueQueue.filter { it.trackId in selected }
            val overLimit = existingTrackIds.size + additions.size > 1000
            Button(
                enabled = !allAlreadyIn && additions.isNotEmpty() && !overLimit,
                onClick = { onConfirmAdd(additions) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    when {
                        allAlreadyIn -> stringResource(R.string.playlist_batch_all_added_cta)
                        overLimit -> stringResource(R.string.playlist_conflict_track_limit)
                        else -> stringResource(R.string.playlist_batch_confirm, additions.size)
                    },
                )
            }
        },
    )
}

/** 409 版本冲突双版本对照弹层（保留用户编辑，避免静默覆盖）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConflictResolutionSheet(
    conflict: PlaylistConflict,
    onDismiss: () -> Unit,
    onUseServer: () -> Unit,
    onKeepLocal: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val serverIds = conflict.serverLatest.tracks.map(AssetTrack::trackId).toSet()
    val localIds = conflict.draft.tracks.map(AssetTrack::trackId).toSet()
    val added = (localIds - serverIds).size
    val removed = (serverIds - localIds).size

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.playlist_conflict_sheet_title),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.playlist_conflict_server_label, conflict.serverLatest.playlist.version),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Text(conflict.serverLatest.playlist.title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    if (conflict.serverLatest.playlist.description.isNotBlank()) {
                        Text(conflict.serverLatest.playlist.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Text(
                        stringResource(
                            R.string.playlist_conflict_meta_format,
                            stringResource(if (conflict.serverLatest.playlist.public) R.string.a11y_public else R.string.a11y_private),
                            conflict.serverLatest.tracks.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.primaryContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.playlist_conflict_local_label, conflict.draft.baseVersion),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.primary,
                    )
                    Text(conflict.draft.title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    if (conflict.draft.description.isNotBlank()) {
                        Text(conflict.draft.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    Text(
                        stringResource(
                            R.string.playlist_conflict_meta_format,
                            stringResource(if (conflict.draft.isPublic) R.string.a11y_public else R.string.a11y_private),
                            conflict.draft.tracks.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.playlist_conflict_diff_summary, added, removed),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onUseServer,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Text(stringResource(R.string.playlist_conflict_use_server), maxLines = 1)
                }
                Button(
                    onClick = onKeepLocal,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Text(stringResource(R.string.playlist_conflict_keep_local), maxLines = 1)
                }
            }
        }
    }
}

/** 复用式「新建歌单」对话框。 */
@Composable
internal fun CreatePlaylistDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: (title: String, description: String) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.playlist_create_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                EasyMusicTextField(
                    value = title,
                    onValueChange = { if (it.length <= 200) title = it },
                    label = stringResource(R.string.a11y_playlist_title),
                    enabled = !busy,
                )
                EasyMusicTextField(
                    value = description,
                    onValueChange = { if (it.length <= 2000) description = it },
                    label = stringResource(R.string.playlist_create_desc_hint),
                    enabled = !busy,
                )
            }
        },
        confirmButton = {
            Button(
                enabled = title.isNotBlank() && !busy,
                onClick = { onCreate(title.trim(), description.trim()) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(if (busy) R.string.a11y_processing else R.string.a11y_create))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.a11y_cancel))
            }
        },
    )
}
