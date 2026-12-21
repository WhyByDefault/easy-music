package app.easymusic.android.ui

import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import AssetTrack
import MemberTrack
import PlaylistSummary

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import app.easymusic.android.playback.adjacentItemId
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import app.easymusic.android.R
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.CatalogPageOutcome
import app.easymusic.android.downloads.DownloadCoordinator
import app.easymusic.android.downloads.DownloadEntry
import app.easymusic.android.downloads.DownloadStartResult
import app.easymusic.android.downloads.DownloadStatus
import app.easymusic.android.library.PersonalLibrary
import app.easymusic.android.lyrics.playbackLyrics
import app.easymusic.android.lyrics.LyricDocument
import app.easymusic.android.lyrics.splitCreditMoments
import app.easymusic.android.partition.PartitionUsageSummary
import app.easymusic.android.partition.ServerStorageSummary
import app.easymusic.android.playback.AudioEffectState
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.PlaybackAudioEffects
import app.easymusic.android.playback.PlaybackController
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.playhistory.PlayEventCoordinator
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionHealth
import app.easymusic.android.ui.components.EasyMusicAccountCard
import app.easymusic.android.ui.components.EasyMusicPrimaryButton
import app.easymusic.android.ui.components.LocalCoverLoader
import app.easymusic.android.ui.components.PartitionCoverLoader
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private enum class WorkspaceTab(
    val label: Int,
    val outlineIcon: Int,
    val filledIcon: Int,
) {
    HOME(R.string.nav_home, R.drawable.home_light, R.drawable.home_materialicons),
    FEED(R.string.nav_feed, R.drawable.explore_light, R.drawable.explore_materialicons),
    LIBRARY(R.string.nav_library, R.drawable.album_light, R.drawable.album_materialicons),
    MINE(R.string.nav_mine, R.drawable.person_light, R.drawable.person_materialicons),
}

private enum class ReloginMode {
    RELOGIN,
    SWITCH,
}

private data class PendingAccountRemoval(
    val profile: SavedServerProfile,
    val summary: PartitionUsageSummary,
)

private data class PendingServerDeletion(
    val profile: SavedServerProfile,
    val summary: ServerStorageSummary,
)

/**
 * 多后台主工作区（遵循 M0-H 基线）：
 * - 底部导航提供「首页」「刷歌」「曲库」「我的」，常驻悬浮迷你播放条位于导航栏上方；
 * - 「刷歌」与全屏播放器共用 3 页覆盖层外壳，支持封面上下滑跟手切歌与真实曲库/离线队列联动；
 * - 「曲库」承载多词检索、分类分页浏览、过期游标重读、本机搜索历史隔离与点击播放；
 * - 「我的」承载顶部账号卡、多后台切换、本机三类音质偏好、会话管理与精准数据清理。
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MultiServerWorkspaceScreen(
    prober: ServerProber,
    coordinator: SessionCoordinator,
    catalogBrowser: CatalogBrowser,
    playbackController: PlaybackController,
    audioEffects: PlaybackAudioEffects,
    downloadCoordinator: DownloadCoordinator,
    personalLibrary: PersonalLibrary,
    playEvents: PlayEventCoordinator,
    cleanupIncomplete: Boolean,
    onRequestHistorySync: () -> Unit,
    themePreference: ThemePreference,
    isDarkTheme: Boolean,
    onThemeChange: (ThemePreference) -> Unit,
    snapshot: ActiveSessionSnapshot,
    onSnapshotChange: (ActiveSessionSnapshot) -> Unit,
    onAddServer: (prefillAddress: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = snapshot.activeServer ?: return
    val scope = rememberCoroutineScope()
    val queueDispatcher = remember(playbackController) { Dispatchers.IO.limitedParallelism(1) }
    val context = LocalContext.current
    val resolver = context.contentResolver
    fun animationsDisabled() =
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    var reduceMotion by remember(resolver) { mutableStateOf(animationsDisabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduceMotion = animationsDisabled()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        reduceMotion = animationsDisabled()
        onDispose { resolver.unregisterContentObserver(observer) }
    }

    var currentTab by rememberSaveable { mutableStateOf(WorkspaceTab.HOME) }
    if (currentTab == WorkspaceTab.FEED) currentTab = WorkspaceTab.HOME
    var focusCatalogSearchSignal by remember(snapshot.epoch) { mutableIntStateOf(0) }
    var feedbackMessage by remember(snapshot.epoch) { mutableStateOf<String?>(null) }
    val queueFeedback = remember(snapshot.epoch) { SnackbarHostState() }

    val catalogState = remember(snapshot.epoch, active.partitionKey) { CatalogLibraryState() }

    // 各栏独立保存滚动位置，切账号后从新分区的顶部开始。
    val homeScroll = key(snapshot.epoch, active.partitionKey) { rememberScrollState() }
    val mineScroll = key(snapshot.epoch, active.partitionKey) { rememberScrollState() }
    val workspaceScroll = when (currentTab) {
        WorkspaceTab.HOME, WorkspaceTab.FEED -> homeScroll
        WorkspaceTab.LIBRARY -> homeScroll
        WorkspaceTab.MINE -> mineScroll
    }

    // 在界面协程中读取最新状态，避免后台回调跨线程写入或迟到覆盖。
    var playbackState by remember(playbackController) { mutableStateOf(playbackController.currentState()) }
    var audioEffectState by remember(audioEffects) { mutableStateOf(audioEffects.currentState()) }
    var playerExpanded by remember(snapshot.epoch) { mutableStateOf(false) }
    var isFeedMode by remember(snapshot.epoch) { mutableStateOf(false) }
    var feedEmptyPrompt by remember(snapshot.epoch) { mutableStateOf<String?>(null) }
    var feedLoading by remember(snapshot.epoch) { mutableStateOf(false) }
    var feedCatalogTracks by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptyList<PlaybackTrack>()) }
    var playerToast by remember(snapshot.epoch) { mutableStateOf<String?>(null) }
    var activePlayerSheet by remember(snapshot.epoch) { mutableStateOf<PlayerBottomSheet?>(null) }
    var showQueueSheet by remember(snapshot.epoch) { mutableStateOf(false) }
    val lyricOffsets = remember(snapshot.epoch, active.partitionKey) { mutableStateMapOf<String, Long>() }
    var lyricStyle by rememberSaveable { mutableStateOf(LyricStyleOption.FOLLOW_PLAYER) }
    var lyricFontStep by rememberSaveable { mutableIntStateOf(1) }
    var lyricCentered by rememberSaveable { mutableStateOf(false) }
    var showWordTiming by rememberSaveable { mutableStateOf(true) }
    var showBilingual by rememberSaveable { mutableStateOf(true) }
    var showDownloads by remember(snapshot.epoch) { mutableStateOf(false) }
    var showFavorites by remember(snapshot.epoch) { mutableStateOf(false) }
    var showPlaylists by remember(snapshot.epoch) { mutableStateOf(false) }
    var initialPlaylistId by remember(snapshot.epoch, active.partitionKey) { mutableStateOf<String?>(null) }
    var showPlayHistory by remember(snapshot.epoch) { mutableStateOf(false) }
    var showSettingsSheet by remember(snapshot.epoch) { mutableStateOf(false) }
    var playlistTrack by remember(snapshot.epoch) { mutableStateOf<PlaybackTrack?>(null) }
    var downloadTrack by remember(snapshot.epoch) { mutableStateOf<PlaybackTrack?>(null) }
    val currentPlayback = playbackState.takeIf {
        it.partitionKey == active.partitionKey && !active.health.isLocalDataLocked
    }
    val canDownload = playbackState.networkAvailable && active.health.allowsProtectedNetwork
    LaunchedEffect(canDownload, catalogState) {
        if (!canDownload) catalogState.invalidateOnline()
    }
    val localData = active.health.allowsOfflineDataAccess
    var observedDownloads by remember(snapshot.epoch, active.partitionKey, localData) {
        mutableStateOf(emptyList<DownloadEntry>())
    }
    LaunchedEffect(snapshot.epoch, active.partitionKey, localData, downloadCoordinator) {
        if (!localData) return@LaunchedEffect
        val changes = Channel<Unit>(Channel.CONFLATED)
        val listener: () -> Unit = { changes.trySend(Unit) }
        downloadCoordinator.addListener(listener)
        changes.trySend(Unit)
        try {
            for (change in changes) {
                observedDownloads = withContext(Dispatchers.IO) {
                    downloadCoordinator.entries(snapshot.epoch, active)
                }
            }
        } finally {
            downloadCoordinator.removeListener(listener)
            changes.close()
        }
    }
    val completedDownloads = remember(observedDownloads) {
        observedDownloads.filter { it.status == DownloadStatus.COMPLETED }
    }
    val completeIds = remember(completedDownloads) {
        completedDownloads.map { it.track.trackId }.toSet()
    }

    // 当前活跃账号的真实收藏集合，仅按 (epoch, partitionKey) 隔离并在切账号后自动清空。
    var favoriteTrackIds by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptySet<String>()) }
    var favoritesLoaded by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var favoritesLoadFailed by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var favoritesReload by remember(snapshot.epoch, active.partitionKey) { mutableIntStateOf(0) }
    var favoriteBusyIds by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(snapshot.epoch, active.partitionKey, canDownload, active.favorites, favoritesReload) {
        favoritesLoaded = false
        favoritesLoadFailed = false
        if (!canDownload || !active.favorites) {
            favoriteTrackIds = emptySet()
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            val collected = LinkedHashSet<String>()
            val seenCursors = mutableSetOf<String?>()
            var cursor: String? = null
            while (seenCursors.add(cursor)) {
                when (val result = personalLibrary.favorites(snapshot.epoch, active, cursor)) {
                    is ScopedCallResult.Success -> {
                        result.value.items.forEach { collected.add(it.trackId) }
                        cursor = result.value.nextCursor
                        if (cursor == null) return@withContext collected
                    }
                    else -> return@withContext null
                }
            }
            null
        }
        if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
            if (loaded != null) {
                favoriteTrackIds = loaded
                favoritesLoaded = true
            } else {
                favoritesLoadFailed = true
                playerToast = context.getString(R.string.a11y_favorites_load_failed)
            }
        }
    }

    val toggleFavoriteTrack: (String, String) -> Unit = { trackId, title ->
        if (!canDownload) {
            playerToast = context.getString(R.string.fix_multi_server_workspace_screen_0)
        } else if (!active.favorites) {
            playerToast = context.getString(R.string.fix_multi_server_workspace_screen_1)
        } else if (favoritesLoaded && trackId !in favoriteBusyIds) {
            val targetFavorite = trackId !in favoriteTrackIds
            favoriteBusyIds = favoriteBusyIds + trackId
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    personalLibrary.setFavorite(snapshot.epoch, active, trackId, targetFavorite)
                }
                if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                    favoriteBusyIds = favoriteBusyIds - trackId
                    when (result) {
                        is ScopedCallResult.Success -> {
                            favoriteTrackIds = if (targetFavorite) {
                                favoriteTrackIds + trackId
                            } else {
                                favoriteTrackIds - trackId
                            }
                            playerToast = context.getString(if (targetFavorite) R.string.a11y_favorite_added else R.string.a11y_favorite_removed, title)
                        }
                        is ScopedCallResult.Failure -> {
                            playerToast = result.error.detail
                            if (result.reauthRequired) {
                                onSnapshotChange(coordinator.currentSnapshot())
                            }
                        }
                        ScopedCallResult.StaleDiscarded -> Unit
                    }
                }
            }
        }
    }

    LaunchedEffect(playerToast) {
        if (!playerToast.isNullOrBlank()) {
            delay(2100)
            playerToast = null
        }
    }

    var downloadFeedback by remember(snapshot.epoch, active.partitionKey) { mutableStateOf<DownloadFeedback?>(null) }
    var downloadFeedbackSeq by remember(snapshot.epoch, active.partitionKey) { mutableLongStateOf(0L) }
    fun showDownloadFeedback(
        message: String,
        isError: Boolean = false,
        retryRemoveEntry: DownloadEntry? = null,
        focusTrackId: String? = null,
    ) {
        downloadFeedbackSeq += 1L
        downloadFeedback = DownloadFeedback(
            id = downloadFeedbackSeq,
            message = message,
            isError = isError,
            retryRemoveEntry = retryRemoveEntry,
            focusTrackId = focusTrackId,
        )
    }

    fun <T> runScopedDownloadAction(
        fallback: T,
        operation: DownloadCoordinator.() -> T,
        onResult: (T) -> Unit,
    ) {
        scope.launch {
            val result = withContext(queueDispatcher) {
                if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) fallback
                else downloadCoordinator.operation()
            }
            if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                onResult(result)
            }
        }
    }

    val startDownload: (PlaybackTrack, AudioQuality, Boolean) -> Unit = { track, quality, isResume ->
        runScopedDownloadAction(
            fallback = DownloadStartResult.INVALID_OR_STALE,
            operation = { startWithResult(snapshot.epoch, active, track, quality) },
        ) { result ->
            val message = downloadStartFeedbackMessage(context, track.title, result, isResume)
            val isError = result == DownloadStartResult.OFFLINE ||
                result == DownloadStartResult.QUEUE_FULL ||
                result == DownloadStartResult.INVALID_OR_STALE
            if (showDownloads) {
                showDownloadFeedback(message = message, isError = isError, focusTrackId = track.trackId)
            } else {
                playerToast = message
            }
        }
    }
    val onLatestSnapshotChange by rememberUpdatedState(onSnapshotChange)

    DisposableEffect(audioEffects) {
        val listener: (AudioEffectState) -> Unit = { next ->
            scope.launch { audioEffectState = next }
        }
        audioEffects.addListener(listener)
        onDispose { audioEffects.removeListener(listener) }
    }

    DisposableEffect(playbackController) {
        var observing = true
        val listener: (PlaybackState) -> Unit = {
            scope.launch {
                if (!observing) return@launch
                val next = playbackController.currentState()
                val wasReauthRequired = playbackState.reauthRequired
                playbackState = next
                if (next.track == null) {
                    playerExpanded = false
                    isFeedMode = false
                    activePlayerSheet = null
                }
                if (next.reauthRequired && !wasReauthRequired) {
                    onLatestSnapshotChange(coordinator.currentSnapshot())
                }
            }
        }
        playbackController.addStateListener(listener)
        onDispose {
            observing = false
            playbackController.removeStateListener(listener)
        }
    }

    val retryPlayback: () -> Unit = {
        scope.launch(Dispatchers.IO) {
            playbackController.retryCurrentTrack(snapshot.epoch, active)
        }
    }

    val submitQueueAction: (PlaybackController.() -> Unit) -> Unit = { operation ->
        scope.launch(queueDispatcher) {
            if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                playbackController.operation()
            }
        }
    }
    val toggleCurrentPlayback: () -> Unit = {
        submitQueueAction {
            currentPlayback?.let { togglePlayPause(expectedSeq = it.playbackSeq) }
        }
    }
    val playAsset: (AssetTrack) -> Unit = { asset ->
        val rowSource = "favorites".takeIf { showFavorites }
        showFavorites = false
        showPlaylists = false
        initialPlaylistId = null
        submitQueueAction {
            playTrack(
                snapshot.epoch, active, PlaybackTrack(asset.trackId, asset.title, asset.artist), asynchronous = true,
                rowSource = rowSource,
            )
        }
    }

    // 各类管理弹窗状态
    var showLogoutDialog by remember { mutableStateOf(false) }
    var isLoggingOut by remember { mutableStateOf(false) }
    var reloginMode by remember { mutableStateOf<ReloginMode?>(null) }
    var showUpdateAddressDialog by remember { mutableStateOf(false) }
    var showSessionsDialog by remember { mutableStateOf(false) }
    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var pendingAccountRemoval by remember { mutableStateOf<PendingAccountRemoval?>(null) }
    var isRemovingAccount by remember { mutableStateOf(false) }
    var pendingServerDeletion by remember { mutableStateOf<PendingServerDeletion?>(null) }
    var isDeletingServer by remember { mutableStateOf(false) }

    // 重新登录 / 换号登录全屏遮蔽与统一表单（完整保留 M1 换号核验期间遮蔽与 epoch 重建防线）
    val mode = reloginMode
    if (mode != null) {
        val isSwitch = mode == ReloginMode.SWITCH
        ReloginOrSwitchAccountDialog(
            profile = active,
            prober = prober,
            coordinator = coordinator,
            prefillUsername = if (isSwitch) "" else active.account.username,
            title = if (isSwitch) context.getString(R.string.fix_multi_server_workspace_screen_2) else context.getString(R.string.fix_multi_server_workspace_screen_3),
            subtitle = if (isSwitch) {
                context.getString(R.string.fix_multi_server_workspace_screen_4, (active.account.username).toString())
            } else {
                context.getString(R.string.fix_multi_server_workspace_screen_5, (active.account.username).toString())
            },
            onDismiss = { reloginMode = null },
            onSuccess = { nextSnapshot, notice ->
                onSnapshotChange(nextSnapshot)
                reloginMode = null
                feedbackMessage = notice
            },
            onSessionChanged = { onSnapshotChange(coordinator.currentSnapshot()) },
            isNetworkAvailable = playbackState.networkAvailable,
        )
        return
    }

    // 未登录 / 锁定态：对齐 M0-H signedout.png，同时完整保留 M4 凭据清除失败锁定态与「重试清除凭据」入口
    if (active.health.isLocalDataLocked) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text = stringResource(R.string.nav_mine),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(14.dp))
                EasyMusicAccountCard(
                    displayName = context.getString(R.string.fix_multi_server_workspace_screen_6),
                    subtitle = if (active.health == SessionHealth.SIGNED_OUT && !active.credentialCleanupFailed) {
                        active.address.displayUrl
                    } else {
                        "@${active.account.username} · ${active.address.displayUrl}"
                    },
                    statusText = when {
                        active.credentialCleanupFailed -> context.getString(R.string.fix_multi_server_workspace_screen_7)
                        active.health == SessionHealth.LOCKED -> context.getString(R.string.fix_multi_server_workspace_screen_8)
                        else -> ""
                    },
                    isSignedIn = false,
                    onLogoutClick = {},
                    onSignInClick = { reloginMode = ReloginMode.RELOGIN },
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = context.getString(R.string.fix_multi_server_workspace_screen_9),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (active.credentialCleanupFailed) {
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = context.getString(R.string.fix_multi_server_workspace_screen_7),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = context.getString(R.string.fix_multi_server_workspace_screen_10, (active.account.username).toString()),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = { showLogoutDialog = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(context.getString(R.string.fix_multi_server_workspace_screen_11))
                            }
                        }
                    }
                }

                if (snapshot.servers.size > 1) {
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = context.getString(R.string.fix_multi_server_workspace_screen_12),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (server in snapshot.servers) {
                            if (server.instanceId == active.instanceId) continue
                            OutlinedButton(
                                onClick = {
                                    feedbackMessage = null
                                    val next = coordinator.switchServer(server.instanceId)
                                    onSnapshotChange(next)
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("${server.account.displayName} · ${server.address.host}")
                            }
                        }
                    }
                }
            }
        }
        if (showLogoutDialog) {
            LogoutConfirmDialog(
                profile = active,
                isBusy = isLoggingOut,
                onDismiss = { showLogoutDialog = false },
                onConfirm = {
                    if (isLoggingOut) return@LogoutConfirmDialog
                    isLoggingOut = true
                    scope.launch {
                        val outcome = withContext(Dispatchers.IO) {
                            coordinator.logoutServer(active.instanceId)
                        }
                        isLoggingOut = false
                        showLogoutDialog = false
                        feedbackMessage = outcome.note ?: context.getString(R.string.fix_multi_server_workspace_screen_13)
                        onSnapshotChange(outcome.snapshot)
                    }
                },
            )
        }
        return
    }

    // 全屏播放器 3 页覆盖层与刷歌跟手状态（严格按 epoch / partitionKey 作用域管理，不缓存旧账号数据）
    val playerPagerState = rememberPagerState(initialPage = 1) { 3 }
    val expandMotion = remember(snapshot.epoch) { Animatable(0f) }
    var expandPull by remember(snapshot.epoch) { mutableStateOf<Float?>(null) }
    var expandDragging by remember(snapshot.epoch) { mutableStateOf(false) }
    val playerFraction = (expandPull ?: expandMotion.value).coerceIn(0f, 1f)
    var rootHeightPx by remember { mutableIntStateOf(1) }
    var rootWidthPx by remember { mutableIntStateOf(1) }

    fun collapsePlayer() {
        playerExpanded = false
        isFeedMode = false
        activePlayerSheet = null
    }

    LaunchedEffect(playerExpanded, expandDragging, reduceMotion) {
        if (!expandDragging) {
            expandPull?.let { expandMotion.snapTo(it) }
            expandPull = null
            val target = if (playerExpanded) 1f else 0f
            if (reduceMotion) {
                expandMotion.snapTo(target)
            } else {
                val remain = if (playerExpanded) 1f - expandMotion.value else expandMotion.value
                val durationMs = 100 + (remain * if (playerExpanded) 215 else 175).toInt()
                expandMotion.animateTo(target, tween(durationMs, easing = FastOutSlowInEasing))
            }
            if (!playerExpanded) {
                playerPagerState.scrollToPage(1)
            }
        }
    }

    val expandDragState = rememberDraggableState { dy ->
        val denom = (rootHeightPx * 0.62f).coerceAtLeast(1f)
        expandPull = ((expandPull ?: expandMotion.value) - dy / denom).coerceIn(0f, 1f)
    }
    val expandDragModifier = Modifier.draggable(
        state = expandDragState,
        orientation = Orientation.Vertical,
        onDragStarted = {
            expandPull = playerFraction
            expandDragging = true
        },
        onDragStopped = { speed ->
            val current = expandPull ?: expandMotion.value
            val shouldExpand = if (abs(speed) > rootHeightPx * 0.45f) speed < 0f else current > 0.5f
            playerExpanded = shouldExpand
            if (!shouldExpand) {
                isFeedMode = false
                activePlayerSheet = null
            }
            expandDragging = false
        },
    )

    fun adjacentPlayable(step: Int): String? = currentPlayback?.queue?.adjacentItemId(step) { item ->
        (canDownload && currentPlayback.networkAvailable && !item.localOnly) || item.trackId in completeIds
    }
    val previousItemId = adjacentPlayable(-1)
    val nextItemId = adjacentPlayable(1)
    var miniHorizontalDrag by remember(snapshot.epoch, currentPlayback?.playbackSeq) { mutableFloatStateOf(0f) }
    val swipeThreshold = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.toPx() }
    val noQueueTarget = stringResource(R.string.mini_no_target)
    val miniSwipePreview = if (abs(miniHorizontalDrag) >= swipeThreshold / 2) {
        val targetId = if (miniHorizontalDrag < 0) nextItemId else previousItemId
        currentPlayback?.queue?.items?.firstOrNull { it.itemId == targetId }?.title ?: noQueueTarget
    } else null
    val latestSwitch by rememberUpdatedState<(Int, Long?, String) -> Unit> { step, seq, itemId ->
        if (seq != null) submitQueueAction {
            if (step > 0) skipNext(snapshot.epoch, seq, expectedItemId = itemId)
            else skipPrevious(snapshot.epoch, seq, expectedItemId = itemId)
        }
    }
    val latestTargets by rememberUpdatedState(previousItemId to nextItemId)
    val miniHorizontalSwipe = Modifier.pointerInput(snapshot.epoch, currentPlayback?.playbackSeq, swipeThreshold) {
        val seq = currentPlayback?.playbackSeq
        var initialTargets: Pair<String?, String?> = null to null
        detectHorizontalDragGestures(
            onDragStart = {
                miniHorizontalDrag = 0f
                initialTargets = latestTargets
            },
            onDragCancel = { miniHorizontalDrag = 0f },
            onDragEnd = {
                val delta = miniHorizontalDrag
                miniHorizontalDrag = 0f
                if (abs(delta) >= swipeThreshold) {
                    val next = delta < 0
                    val target = if (next) initialTargets.second else initialTargets.first
                    val latest = if (next) latestTargets.second else latestTargets.first
                    if (target != null && target == latest) latestSwitch(if (next) 1 else -1, seq, target)
                }
            },
        ) { change, delta ->
            change.consume()
            miniHorizontalDrag += delta
        }
    }

    // 首页与「我的」真实数据：按 (epoch, partitionKey) 严格隔离，切账号后自动重置。
    var homeCatalogTracks by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptyList<PlaybackTrack>()) }
    var homeCatalogLoading by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var personalPlaylists by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptyList<PlaylistSummary>()) }
    var playlistsLoading by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var playlistsFailed by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var homeCatalogFailed by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var historyFailed by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var historyLoading by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var homeRetry by remember(snapshot.epoch, active.partitionKey) { mutableIntStateOf(0) }
    var historySyncVersion by remember(snapshot.epoch, active.partitionKey) { mutableIntStateOf(0) }
    var playlistsRefreshSignal by remember(snapshot.epoch, active.partitionKey) { mutableIntStateOf(0) }
    var recentHistoryTracks by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptyList<PlaybackTrack>()) }

    LaunchedEffect(snapshot.epoch, active.partitionKey, canDownload, homeRetry) {
        homeCatalogFailed = false
        homeCatalogLoading = canDownload
        if (!canDownload) {
            homeCatalogTracks = emptyList()
            return@LaunchedEffect
        }
        val outcome = withContext(Dispatchers.IO) {
            catalogBrowser.loadTracksPage(snapshot.epoch, active, limit = 30)
        }
        if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
            homeCatalogLoading = false
            when (outcome) {
                is CatalogPageOutcome.Loaded -> {
                    val tracks = outcome.items.map { PlaybackTrack.fromMemberTrack(it) }
                    homeCatalogTracks = tracks
                    if (feedCatalogTracks.isEmpty()) feedCatalogTracks = tracks
                }
                is CatalogPageOutcome.Failure -> {
                    homeCatalogFailed = true
                    if (outcome.reauthRequired) onSnapshotChange(coordinator.currentSnapshot())
                }
                CatalogPageOutcome.StaleDiscarded -> Unit
            }
        }
    }

    LaunchedEffect(snapshot.epoch, active.partitionKey, currentTab, canDownload, active.playlists, playlistsRefreshSignal) {
        playlistsFailed = false
        playlistsLoading = canDownload && active.playlists && currentTab == WorkspaceTab.MINE
        if (!playlistsLoading) {
            if (!canDownload || !active.playlists) personalPlaylists = emptyList()
            return@LaunchedEffect
        }
        val result = withContext(Dispatchers.IO) {
            personalLibrary.playlists(snapshot.epoch, active, public = false, cursor = null)
        }
        if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
            playlistsLoading = false
            when (result) {
                is ScopedCallResult.Success -> personalPlaylists = result.value.items.filter { it.owned }.distinctBy { it.id }.take(5)
                is ScopedCallResult.Failure -> {
                    playlistsFailed = true
                    if (result.reauthRequired) onSnapshotChange(coordinator.currentSnapshot())
                }
                ScopedCallResult.StaleDiscarded -> Unit
            }
        }
    }

    LaunchedEffect(snapshot.epoch, active.partitionKey, canDownload) {
        if (!canDownload) return@LaunchedEffect
        val changes = Channel<Unit>(Channel.CONFLATED)
        val listener: () -> Unit = {
            if (!playEvents.isSyncing(snapshot.epoch, active)) changes.trySend(Unit)
        }
        playEvents.addListener(listener)
        try {
            for (change in changes) historySyncVersion++
        } finally {
            playEvents.removeListener(listener)
            changes.close()
        }
    }

    LaunchedEffect(snapshot.epoch, active.partitionKey, canDownload, currentTab, homeRetry, historySyncVersion) {
        historyFailed = false
        historyLoading = canDownload && (currentTab == WorkspaceTab.HOME || currentTab == WorkspaceTab.MINE)
        if (!historyLoading) {
            if (!canDownload) recentHistoryTracks = emptyList()
            return@LaunchedEffect
        }
        val result = withContext(Dispatchers.IO) {
            loadRecentTracks(
                loadHistory = { cursor -> playEvents.loadHistory(snapshot.epoch, active, limit = 24, cursor = cursor) },
                loadTrack = { id -> catalogBrowser.loadTrackDetail(snapshot.epoch, active, id) },
                checkActive = { ensureActive() },
            )
        }
        if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
            historyLoading = false
            when (result) {
                is ScopedCallResult.Success -> recentHistoryTracks = result.value
                is ScopedCallResult.Failure -> {
                    historyFailed = true
                    if (result.reauthRequired) onSnapshotChange(coordinator.currentSnapshot())
                }
                ScopedCallResult.StaleDiscarded -> Unit
            }
        }
    }

    // 真实曲库刷歌候选池刷新（仅在在线且需要补足刷歌列表时拉取）
    suspend fun loadRealFeedCatalog(): List<PlaybackTrack> {
        if (!canDownload) return emptyList()
        return when (val outcome = withContext(Dispatchers.IO) {
            catalogBrowser.loadTracksPage(snapshot.epoch, active, limit = 50)
        }) {
            is CatalogPageOutcome.Loaded -> {
                val tracks = outcome.items.map { PlaybackTrack.fromMemberTrack(it) }
                if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                    feedCatalogTracks = tracks
                }
                tracks
            }
            is CatalogPageOutcome.Failure -> {
                if (outcome.reauthRequired && coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                    onSnapshotChange(coordinator.currentSnapshot())
                }
                emptyList()
            }
            CatalogPageOutcome.StaleDiscarded -> emptyList()
        }
    }

    var confirmFeedStart by remember(snapshot.epoch) { mutableStateOf(false) }
    val noFeedTracks = stringResource(R.string.feed_no_tracks)
    val feedHint = stringResource(R.string.feed_swipe_hint)
    var feedHintSeen by remember(snapshot.epoch) { mutableStateOf(false) }
    LaunchedEffect(isFeedMode) {
        if (isFeedMode && !feedHintSeen) {
            playerToast = feedHint
            feedHintSeen = true
        }
    }
    fun openFeedMode() {
        if (feedLoading) return
        if (currentPlayback?.track != null) {
            isFeedMode = true
            playerExpanded = true
        } else {
            confirmFeedStart = true
        }
    }

    fun startFeed() {
        confirmFeedStart = false
        if (feedLoading) return
        feedLoading = true
        scope.launch {
            try {
                val tracks = if (canDownload) feedCatalogTracks.ifEmpty { loadRealFeedCatalog() }
                    else completedDownloads.map { it.track }
                if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) return@launch
                if (tracks.isEmpty()) {
                    feedEmptyPrompt = noFeedTracks
                } else if (playbackController.currentState().track == null) {
                    submitQueueAction {
                        if (currentState().track == null) {
                            playTrack(snapshot.epoch, active, tracks.first(), tracks, localOnly = !canDownload,
                                asynchronous = true)
                        }
                    }
                    isFeedMode = true
                    playerExpanded = true
                }
            } finally {
                if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) feedLoading = false
            }
        }
    }

    var feedDragPx by remember(snapshot.epoch, currentPlayback?.playbackSeq) { mutableFloatStateOf(0f) }
    var feedDirection by remember(snapshot.epoch) { mutableIntStateOf(1) }
    var feedSettling by remember(snapshot.epoch, currentPlayback?.playbackSeq) { mutableStateOf(false) }
    val feedCoverOffsetPx by animateFloatAsState(
        targetValue = if (feedSettling) 0f else feedDragPx,
        animationSpec = if (feedSettling && !reduceMotion) spring(0.86f, 300f) else snap(),
        label = "刷歌封面跟手",
    )
    val feedSwipeModifier = Modifier.pointerInput(snapshot.epoch, currentPlayback?.playbackSeq, rootHeightPx) {
        val seq = currentPlayback?.playbackSeq
        val velocityTracker = VelocityTracker()
        var initialTargets: Pair<String?, String?> = null to null
        fun settleCover() {
            feedSettling = true
            feedDragPx = 0f
        }
        try {
            detectVerticalDragGestures(
                onDragStart = {
                    initialTargets = latestTargets
                    velocityTracker.resetTracking()
                    feedSettling = false
                    feedDragPx = 0f
                },
                onDragCancel = ::settleCover,
                onDragEnd = {
                    val distance = feedDragPx
                    val velocity = velocityTracker.calculateVelocity().y
                    settleCover()
                    if (abs(distance) > rootHeightPx * 0.09f || abs(velocity) > rootHeightPx * 0.45f) {
                        val next = (if (distance != 0f) distance else velocity) < 0f
                        val initial = if (next) initialTargets.second else initialTargets.first
                        val latest = if (next) latestTargets.second else latestTargets.first
                        if (initial == null && latest == null) {
                            playerToast = noQueueTarget
                        } else if (initial != null && initial == latest) {
                            feedDirection = if (next) 1 else -1
                            latestSwitch(feedDirection, seq, initial)
                        }
                    }
                },
            ) { change, delta ->
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                val maxDrag = (rootHeightPx * 0.6f).coerceAtLeast(120f)
                feedDragPx = (feedDragPx + delta).coerceIn(-maxDrag, maxDrag)
            }
        } finally {
            settleCover()
        }
    }

    // 按当前账号分区隔离的有界封面加载器（全站列表、卡片、迷你条与播放器共用）
    val latestCompletedDownloads by rememberUpdatedState(completedDownloads)
    val coverLoader = remember(snapshot.epoch, active.partitionKey, canDownload) {
        PartitionCoverLoader(
            partitionKey = "${snapshot.epoch}|${active.partitionKey}",
            canFetchOnline = canDownload,
            localCoverLookup = { trackId ->
                latestCompletedDownloads.firstOrNull { it.track.trackId == trackId }?.coverFile
            },
            remoteCoverFetch = { coverId ->
                downloadCoordinator.fetchCover(snapshot.epoch, active, coverId)
            },
            isStillCurrent = {
                coordinator.isCurrent(snapshot.epoch, active.partitionKey)
            },
        )
    }

    // 当前曲目真实封面（通过分区 LRU 加载器读取，优先离线封面；歌单/收藏等契约缺 coverId 时回退详情封面）
    val currentTrack = currentPlayback?.track
    val currentTrackId = currentTrack?.trackId
    val currentPlaybackSeq = currentPlayback?.playbackSeq ?: 0L
    var currentDetailTrack by remember(snapshot.epoch, active.partitionKey, currentTrackId, currentPlaybackSeq) {
        mutableStateOf<MemberTrack?>(null)
    }
    val resolvedCoverId = currentTrack?.coverId?.takeIf { it.isNotBlank() }
        ?: currentDetailTrack?.takeIf { it.id == currentTrackId }?.metadata?.cover?.value?.takeIf { it.isNotBlank() }
    var currentCoverBitmap by remember(coverLoader, currentTrackId) {
        mutableStateOf<ImageBitmap?>(null)
    }
    LaunchedEffect(coverLoader, currentTrackId, resolvedCoverId, completedDownloads.size) {
        currentCoverBitmap = if (currentTrackId != null) {
            coverLoader.load(currentTrackId, resolvedCoverId, maxSidePx = 720)
        } else {
            null
        }
    }

    // 当前曲目真实详情与歌词（全屏页 0/1/2 共用，严格遵循离线歌词与过期丢弃边界）
    var lyricsAttempt by remember(snapshot.epoch, active.partitionKey, currentTrackId, currentPlaybackSeq) {
        mutableIntStateOf(0)
    }
    var currentLyricsState by remember(snapshot.epoch, active.partitionKey, currentTrackId, currentPlaybackSeq, lyricsAttempt) {
        mutableStateOf<LyricsLoadState>(LyricsLoadState.Loading)
    }
    val timedLyrics = (currentLyricsState as? LyricsLoadState.Loaded)?.lyrics as? LyricDocument.Timed
    val miniLyrics = remember(currentTrack, timedLyrics) {
        if (currentTrack != null && timedLyrics != null) {
            LyricDocument.Timed(splitCreditMoments(currentTrack.title, currentTrack.artist, timedLyrics.moments).body)
        } else null
    }
    val useSavedLyrics = currentPlayback != null && (currentPlayback.isLocal || !canDownload)
    val savedLyricsForCurrent = currentTrackId?.let { id ->
        completedDownloads.firstOrNull { it.track.trackId == id }?.lyrics
    }
    val shouldLoadTrackDetails = currentTrack != null
    LaunchedEffect(
        shouldLoadTrackDetails,
        snapshot.epoch,
        active.partitionKey,
        currentTrackId,
        currentPlaybackSeq,
        lyricsAttempt,
        useSavedLyrics,
        savedLyricsForCurrent,
    ) {
        if (!shouldLoadTrackDetails || currentTrackId == null) return@LaunchedEffect
        if (useSavedLyrics) {
            currentLyricsState = LyricsLoadState.Loaded(savedLyricsForCurrent.playbackLyrics())
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            when (val detail = catalogBrowser.loadTrackDetail(snapshot.epoch, active, currentTrackId)) {
                is ScopedCallResult.Success -> if (detail.value.id == currentTrackId) {
                    detail.value to LyricsLoadState.Loaded(detail.value.metadata.lyrics.playbackLyrics())
                } else {
                    null to LyricsLoadState.Failed()
                }
                is ScopedCallResult.Failure -> null to LyricsLoadState.Failed(detail.reauthRequired)
                ScopedCallResult.StaleDiscarded -> null to LyricsLoadState.Stale
            }
        }
        val latest = playbackController.currentState()
        val stillCurrent = coordinator.isCurrent(snapshot.epoch, active.partitionKey) &&
            latest.partitionKey == active.partitionKey &&
            latest.playbackSeq == currentPlaybackSeq &&
            latest.track?.trackId == currentTrackId
        if (!stillCurrent) return@LaunchedEffect
        currentDetailTrack = loaded.first
        currentLyricsState = loaded.second
        if ((loaded.second as? LyricsLoadState.Failed)?.reauthRequired == true || loaded.second == LyricsLoadState.Stale) {
            onSnapshotChange(coordinator.currentSnapshot())
        }
    }

    // 系统栏图标深浅跟随全屏播放器与浅色歌词页
    val hostView = LocalView.current
    val darkSystemBarBackdrop = if (playerFraction > 0.28f) {
        !(lyricStyle.isLight && playerPagerState.currentPage == 2)
    } else {
        isDarkTheme
    }
    LaunchedEffect(hostView, darkSystemBarBackdrop) {
        val window = hostView.context.findActivity()?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window, hostView).apply {
            isAppearanceLightStatusBars = !darkSystemBarBackdrop
            isAppearanceLightNavigationBars = !darkSystemBarBackdrop
        }
    }
    DisposableEffect(hostView, isDarkTheme) {
        onDispose {
            val window = hostView.context.findActivity()?.window ?: return@onDispose
            WindowCompat.getInsetsController(window, hostView).apply {
                isAppearanceLightStatusBars = !isDarkTheme
                isAppearanceLightNavigationBars = !isDarkTheme
            }
        }
    }

    // 返回键分层收起：弹层 -> 播放队列 -> 播放器非封面页回封面页 -> 收起全屏播放器
    BackHandler(enabled = activePlayerSheet != null || showQueueSheet || playerExpanded) {
        when {
            activePlayerSheet != null -> activePlayerSheet = null
            showQueueSheet -> showQueueSheet = false
            playerExpanded && playerPagerState.currentPage != 1 -> scope.launch {
                if (reduceMotion) playerPagerState.scrollToPage(1)
                else playerPagerState.animateScrollToPage(1)
            }
            playerExpanded -> collapsePlayer()
        }
    }

    CompositionLocalProvider(LocalCoverLoader provides coverLoader) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned {
                rootWidthPx = it.size.width.coerceAtLeast(1)
                rootHeightPx = it.size.height.coerceAtLeast(1)
            },
    ) {
    Surface(
        modifier = Modifier.fillMaxSize().then(
            if (playerFraction > 0.5f && currentPlayback?.track != null) Modifier.clearAndSetSemantics {}
            else Modifier
        ),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding(),
        ) {
            // 主滚动内容区域
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (currentTab == WorkspaceTab.LIBRARY) Modifier else Modifier.verticalScroll(workspaceScroll))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                val notice = feedbackMessage
                if (favoritesLoadFailed) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.a11y_favorites_load_failed), modifier = Modifier.weight(1f))
                        TextButton(onClick = { favoritesReload++ }) {
                            Text(stringResource(R.string.a11y_retry))
                        }
                    }
                }
                if (cleanupIncomplete) {
                    Text(context.getString(R.string.fix_multi_server_workspace_screen_15), color = MaterialTheme.colorScheme.error)
                }
                if (!notice.isNullOrBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = notice,
                                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            TextButton(
                                onClick = { feedbackMessage = null },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(context.getString(R.string.fix_multi_server_workspace_screen_16))
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                when (currentTab) {
                    WorkspaceTab.HOME, WorkspaceTab.FEED -> HomeScreen(
                        playback = currentPlayback,
                        accountLabel = "${active.address.displayUrl} · @${active.account.username}",
                        catalogTracks = if (canDownload) homeCatalogTracks else completedDownloads.map { it.track },
                        recentTracks = if (canDownload) recentHistoryTracks else emptyList(),
                        favoriteTrackIds = favoriteTrackIds,
                        completeIds = completeIds,
                        isLoading = canDownload && (homeCatalogLoading || historyLoading),
                        catalogFailed = canDownload && homeCatalogFailed,
                        historyFailed = canDownload && historyFailed,
                        isOffline = !canDownload,
                        canFavorite = canDownload && active.favorites && favoritesLoaded,
                        favoriteBusyIds = favoriteBusyIds,
                        canAddToPlaylist = canDownload && active.playlists,
                        onSearchClick = {
                            currentTab = WorkspaceTab.LIBRARY
                            focusCatalogSearchSignal++
                        },
                        onPlayTrack = { trackList, index, section ->
                            val target = trackList.getOrNull(index) ?: return@HomeScreen
                            if ((!canDownload || currentPlayback?.networkAvailable == false) && target.trackId !in completeIds) {
                                scope.launch {
                                    queueFeedback.currentSnackbarData?.dismiss()
                                    val result = queueFeedback.showSnackbar(
                                        message = context.getString(R.string.home_status_offline_unplayable),
                                        actionLabel = if (localData) context.getString(R.string.home_open_downloads) else null,
                                        duration = SnackbarDuration.Short,
                                    )
                                    if (result == SnackbarResult.ActionPerformed && localData) showDownloads = true
                                }
                                return@HomeScreen
                            }
                            submitQueueAction {
                                playTrack(
                                    epoch = snapshot.epoch,
                                    profile = active,
                                    track = target,
                                    queueTracks = trackList,
                                    startIndex = index,
                                    localOnly = !canDownload,
                                    asynchronous = true,
                                    rowSource = "home:$section",
                                )
                            }
                        },
                        onToggleFavorite = toggleFavoriteTrack,
                        onAddToPlaylist = { track ->
                            playlistTrack = track
                            showPlaylists = true
                        },
                        onOpenFavorites = if (canDownload && active.favorites) ({ showFavorites = true }) else null,
                        onOpenPlaylists = if (canDownload && active.playlists) ({
                            playlistTrack = null
                            showPlaylists = true
                        }) else null,
                        onRetry = { homeRetry++ },
                        onOpenDownloads = { showDownloads = true },
                        onOpenLibrary = { currentTab = WorkspaceTab.LIBRARY },
                        downloadsAvailable = localData,
                        reduceMotion = reduceMotion,
                    )
                    WorkspaceTab.LIBRARY -> {
                        CatalogLibrarySection(
                            state = catalogState,
                            modifier = Modifier.weight(1f),
                            coordinator = coordinator,
                            catalogBrowser = catalogBrowser,
                            snapshot = snapshot,
                            active = active,
                            playingTrackId = playbackState.track?.trackId?.takeIf {
                                playbackState.status == PlaybackStatus.PLAYING && playbackState.partitionKey == active.partitionKey
                            },
                            onSnapshotChange = onSnapshotChange,
                            onPlayTrack = { trackList, index, rowSource, forceStart ->
                                val targetEpoch = snapshot.epoch
                                val targetProfile = active
                                scope.launch {
                                    withContext(queueDispatcher) {
                                        val queueModels = trackList.map { PlaybackTrack.fromMemberTrack(it) }
                                        playbackController.playTrack(
                                            epoch = targetEpoch,
                                            profile = targetProfile,
                                            track = queueModels[index],
                                            queueTracks = queueModels,
                                            startIndex = index,
                                            asynchronous = true,
                                            rowSource = rowSource,
                                            forceStart = forceStart,
                                        )
                                    }
                                    if (coordinator.isCurrent(targetEpoch, targetProfile.partitionKey)) {
                                        onSnapshotChange(coordinator.currentSnapshot())
                                    }
                                }
                            },
                            onUnplayableTrack = {
                                scope.launch {
                                    queueFeedback.currentSnackbarData?.dismiss()
                                    val result = queueFeedback.showSnackbar(
                                        message = context.getString(R.string.fix_catalog_library_section_0),
                                        actionLabel = if (localData) context.getString(R.string.home_open_downloads) else null,
                                        duration = SnackbarDuration.Short,
                                    )
                                    if (result == SnackbarResult.ActionPerformed && localData) showDownloads = true
                                }
                            },
                            onEnqueueTrack = { track, playNext ->
                                val trackModel = PlaybackTrack.fromMemberTrack(track)
                                scope.launch {
                                    val added = withContext(queueDispatcher) {
                                        if (playNext) {
                                            playbackController.enqueueNext(snapshot.epoch, active, trackModel)
                                        } else {
                                            playbackController.appendToQueue(snapshot.epoch, active, trackModel)
                                        }
                                    }
                                    if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                                        queueFeedback.currentSnackbarData?.dismiss()
                                        queueFeedback.showSnackbar(
                                            when {
                                                !added -> context.getString(R.string.fix_multi_server_workspace_screen_17)
                                                playNext -> context.getString(R.string.fix_multi_server_workspace_screen_18)
                                                else -> context.getString(R.string.fix_multi_server_workspace_screen_19)
                                            },
                                        )
                                    }
                                }
                            },
                            onDownloadTrack = if (canDownload) {
                                { track -> downloadTrack = PlaybackTrack.fromMemberTrack(track) }
                            } else null,
                            favoriteTrackIds = favoriteTrackIds,
                            favoriteBusyIds = favoriteBusyIds,
                            onFavoriteTrack = if (canDownload && active.favorites && favoritesLoaded) {
                                { track -> toggleFavoriteTrack(track.id, track.metadata.title.value) }
                            } else null,
                            onAddToPlaylist = if (canDownload && active.playlists) {
                                { track ->
                                    playlistTrack = PlaybackTrack.fromMemberTrack(track)
                                    showPlaylists = true
                                }
                            } else null,
                            onSwitchToAccountTab = { currentTab = WorkspaceTab.MINE },
                            isOffline = !canDownload,
                            downloadedTracks = completedDownloads.map { it.track }.distinctBy { it.trackId },
                            onPlayOffline = { tracks, index, forceStart ->
                                submitQueueAction {
                                    playTrack(snapshot.epoch, active, tracks[index], queueTracks = tracks, startIndex = index,
                                        localOnly = true, asynchronous = true, rowSource = "catalog:downloads", forceStart = forceStart)
                                }
                            },
                            downloadsAvailable = localData,
                            onOpenDownloads = { showDownloads = true },
                            focusSearchSignal = focusCatalogSearchSignal,
                            allowBack = !playerExpanded && !isFeedMode && !showQueueSheet && activePlayerSheet == null,
                            reduceMotion = reduceMotion,
                        )
                    }
                    WorkspaceTab.MINE -> {
                        val mineColors = MaterialTheme.colorScheme
                        val mineMuted = mineColors.onSurfaceVariant
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.nav_mine),
                                fontSize = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = mineColors.onBackground,
                                modifier = Modifier.weight(1f).semantics { heading() },
                            )
                            if (!canDownload) {
                                Text(context.getString(R.string.fix_multi_server_workspace_screen_20), color = mineMuted, fontSize = 13.sp)
                            }
                        }

                        // 顶部当前账号与后台卡片（复用公共组件，遵循 M0-H 右侧同位置按钮规则）
                        val healthLabel = when (active.health) {
                            SessionHealth.ACTIVE -> context.getString(R.string.fix_multi_server_workspace_screen_21)
                            SessionHealth.REAUTH_REQUIRED -> context.getString(R.string.fix_multi_server_workspace_screen_22)
                            SessionHealth.SIGNED_OUT -> context.getString(R.string.fix_multi_server_workspace_screen_23)
                            SessionHealth.LOCKED -> context.getString(R.string.fix_multi_server_workspace_screen_24)
                        }
                        EasyMusicAccountCard(
                            displayName = active.account.displayName,
                            subtitle = active.address.displayUrl,
                            statusText = if (active.health == SessionHealth.ACTIVE) "" else healthLabel,
                            isSignedIn = active.health == SessionHealth.ACTIVE,
                            onLogoutClick = { showLogoutDialog = true },
                            onSignInClick = { reloginMode = ReloginMode.RELOGIN },
                        )

                        // M0-H 3 图标快捷栏（我的收藏 / 离线下载 / 播放队列，横向 3 等分）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 14.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        when {
                                            !canDownload -> playerToast = context.getString(R.string.fix_multi_server_workspace_screen_25)
                                            !active.favorites -> playerToast = context.getString(R.string.fix_multi_server_workspace_screen_1)
                                            else -> showFavorites = true
                                        }
                                    }
                                    .padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Favorite,
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp),
                                    tint = mineColors.onBackground,
                                )
                                Text(context.getString(R.string.fix_multi_server_workspace_screen_26), modifier = Modifier.padding(top = 6.dp), fontSize = 13.sp, color = mineColors.onBackground)
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (localData) showDownloads = true
                                        else playerToast = context.getString(R.string.fix_multi_server_workspace_screen_27)
                                    }
                                    .padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.download),
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp),
                                    tint = mineColors.onBackground,
                                )
                                Text(context.getString(R.string.fix_multi_server_workspace_screen_28), modifier = Modifier.padding(top = 6.dp), fontSize = 13.sp, color = mineColors.onBackground)
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (currentPlayback != null) showQueueSheet = true
                                        else playerToast = context.getString(R.string.fix_multi_server_workspace_screen_29)
                                    }
                                    .padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.playlist_play_round),
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp),
                                    tint = mineColors.onBackground,
                                )
                                Text(context.getString(R.string.fix_multi_server_workspace_screen_30), modifier = Modifier.padding(top = 6.dp), fontSize = 13.sp, color = mineColors.onBackground)
                            }
                        }

                        // 「我的歌单」封面行列表（含管理与公开歌单订阅入口）
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = context.getString(R.string.fix_multi_server_workspace_screen_31),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium,
                                color = mineColors.onBackground,
                                modifier = Modifier.weight(1f),
                            )
                            if (canDownload && active.playlists) {
                                TextButton(
                                    onClick = {
                                        playlistTrack = null
                                        showPlaylists = true
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(context.getString(R.string.fix_multi_server_workspace_screen_32), fontSize = 13.sp)
                                }
                            }
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = mineColors.surface,
                        ) {
                            when {
                                !canDownload -> {
                                    Text(
                                        text = context.getString(R.string.fix_multi_server_workspace_screen_33),
                                        modifier = Modifier.padding(16.dp),
                                        fontSize = 13.sp,
                                        color = mineMuted,
                                    )
                                }
                                !active.playlists -> {
                                    Text(
                                        text = context.getString(R.string.player_playlist_disabled),
                                        modifier = Modifier.padding(16.dp),
                                        fontSize = 13.sp,
                                        color = mineMuted,
                                    )
                                }
                                playlistsFailed -> HomeLoadFailure(stringResource(R.string.mine_playlists_failed)) {
                                    playlistsRefreshSignal++
                                }
                                playlistsLoading && personalPlaylists.isEmpty() -> {
                                    Text(stringResource(R.string.mine_loading), Modifier.padding(16.dp), color = mineMuted)
                                }
                                personalPlaylists.isEmpty() -> {
                                    ListItem(
                                        leadingContent = {
                                            Box(
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(mineColors.surfaceVariant),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(painterResource(R.drawable.playlist_play_round), null, tint = mineMuted)
                                            }
                                        },
                                        headlineContent = { Text(context.getString(R.string.fix_multi_server_workspace_screen_34)) },
                                        supportingContent = { Text(context.getString(R.string.fix_multi_server_workspace_screen_35), fontSize = 12.sp) },
                                        trailingContent = { Text("›", color = mineMuted) },
                                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                        modifier = Modifier.clickable {
                                            playlistTrack = null
                                            showPlaylists = true
                                        },
                                    )
                                }
                                else -> {
                                    Column {
                                        personalPlaylists.forEachIndexed { idx, playlist ->
                                            if (idx > 0) HorizontalDivider(color = mineColors.outlineVariant)
                                            ListItem(
                                                leadingContent = {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(48.dp)
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(mineColors.surfaceVariant),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Icon(painterResource(R.drawable.playlist_play_round), null, tint = mineMuted)
                                                    }
                                                },
                                                headlineContent = {
                                                    Text(playlist.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                },
                                                trailingContent = {
                                                    Text(stringResource(if (playlist.public) R.string.a11y_public else R.string.a11y_private), color = mineMuted)
                                                },
                                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                                modifier = Modifier.clickable {
                                                    playlistTrack = null
                                                    initialPlaylistId = playlist.id
                                                    showPlaylists = true
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 「最近播放」3 列圆角方形封面卡片（绑定真实播放历史）
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = context.getString(R.string.fix_multi_server_workspace_screen_36),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium,
                                color = mineColors.onBackground,
                                modifier = Modifier.weight(1f),
                            )
                            if (localData) {
                                TextButton(
                                    onClick = { showPlayHistory = true },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(context.getString(R.string.fix_multi_server_workspace_screen_37), fontSize = 13.sp)
                                }
                            }
                        }
                        when {
                            canDownload && historyFailed -> HomeLoadFailure(stringResource(R.string.home_history_failed)) { homeRetry++ }
                            !canDownload || recentHistoryTracks.isEmpty() -> Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = mineColors.surface,
                            ) {
                                Text(
                                    stringResource(
                                        when {
                                            !canDownload -> R.string.mine_history_offline
                                            historyLoading -> R.string.mine_loading
                                            else -> R.string.mine_history_empty
                                        },
                                    ),
                                    modifier = Modifier.padding(16.dp),
                                    fontSize = 13.sp,
                                    color = mineMuted,
                                )
                            }
                            else -> RecentTrackGallery(recentHistoryTracks, false, completeIds) { index ->
                                val tracks = recentHistoryTracks
                                val track = tracks[index]
                                if ((!canDownload || currentPlayback?.networkAvailable == false) && track.trackId !in completeIds) {
                                    scope.launch {
                                        queueFeedback.currentSnackbarData?.dismiss()
                                        val result = queueFeedback.showSnackbar(
                                            message = context.getString(R.string.home_status_offline_unplayable),
                                            actionLabel = if (localData) context.getString(R.string.home_open_downloads) else null,
                                            duration = SnackbarDuration.Short,
                                        )
                                        if (result == SnackbarResult.ActionPerformed && localData) showDownloads = true
                                    }
                                    return@RecentTrackGallery
                                }
                                submitQueueAction {
                                    playTrack(
                                        epoch = snapshot.epoch,
                                        profile = active,
                                        track = track,
                                        queueTracks = tracks,
                                        startIndex = index,
                                        asynchronous = true,
                                        rowSource = "home:recent",
                                    )
                                }
                            }
                        }

                        // 「设置」收敛为单入口（对齐 account2.png），外观/多后台/音质/会话管理收进二级弹层
                        Spacer(Modifier.height(16.dp))
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showSettingsSheet = true },
                            shape = RoundedCornerShape(14.dp),
                            color = mineColors.surface,
                        ) {
                            ListItem(
                                headlineContent = {
                                    Text(
                                        context.getString(R.string.fix_multi_server_workspace_screen_38),
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = mineColors.onSurface,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        context.getString(R.string.fix_multi_server_workspace_screen_39, (snapshot.servers.size).toString()),
                                        fontSize = 12.sp,
                                        color = mineMuted,
                                    )
                                },
                                trailingContent = { Text("›", fontSize = 18.sp, color = mineMuted) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            )
                        }

                        Spacer(Modifier.height(14.dp))

                        // 锁定态 / 待重登态提示（安全异常状态始终在主屏显式可见）
                        if (active.health.isLocalDataLocked) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = if (active.health == SessionHealth.SIGNED_OUT) {
                                            context.getString(R.string.fix_multi_server_workspace_screen_40)
                                        } else {
                                            context.getString(R.string.fix_multi_server_workspace_screen_8)
                                        },
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = if (active.credentialCleanupFailed) {
                                            context.getString(R.string.fix_multi_server_workspace_screen_41)
                                        } else {
                                            context.getString(R.string.fix_multi_server_workspace_screen_42, (active.account.username).toString())
                                        },
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    if (active.credentialCleanupFailed) TextButton(onClick = { showLogoutDialog = true }) { Text(context.getString(R.string.fix_multi_server_workspace_screen_11)) }
                                    EasyMusicPrimaryButton(
                                        text = context.getString(R.string.fix_multi_server_workspace_screen_43),
                                        onClick = { reloginMode = ReloginMode.RELOGIN },
                                    )
                                }
                            }
                        } else {
                            if (active.health == SessionHealth.REAUTH_REQUIRED) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Text(
                                            text = context.getString(R.string.fix_multi_server_workspace_screen_44),
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = context.getString(R.string.fix_multi_server_workspace_screen_45),
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Spacer(Modifier.height(12.dp))
                                        EasyMusicPrimaryButton(
                                            text = context.getString(R.string.fix_multi_server_workspace_screen_43),
                                            onClick = { reloginMode = ReloginMode.RELOGIN },
                                        )
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                            }

                            val queueItems = currentPlayback?.queue?.items.orEmpty()
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        text = context.getString(R.string.fix_multi_server_workspace_screen_46, (queueItems.size).toString()),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    val queueSummary = if (queueItems.isEmpty()) {
                                        context.getString(R.string.fix_multi_server_workspace_screen_47)
                                    } else {
                                        queueItems.take(8).joinToString(" · ") { it.title } +
                                            if (queueItems.size > 8) context.getString(R.string.fix_multi_server_workspace_screen_48, (queueItems.size).toString()) else ""
                                    }
                                    Text(
                                        text = queueSummary,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (queueItems.isNotEmpty()) {
                                        TextButton(
                                            onClick = { showQueueSheet = true },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(context.getString(R.string.fix_multi_server_workspace_screen_49)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SnackbarHost(hostState = queueFeedback)

            // 浮岛上方保留页面背景，底栏延伸至系统手势区。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.background,
                    ),
            ) {
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                    val activeTrackId = currentPlayback?.track?.trackId
                    val miniLyricLine = if (activeTrackId != null) {
                        val offsetMs = lyricOffsets[activeTrackId] ?: 0L
                        val idx = miniLyrics?.activeIndex(currentPlayback.positionMs, offsetMs) ?: -1
                        miniLyrics?.moments?.getOrNull(idx)?.lines?.firstOrNull()?.text
                    } else null
                    if (currentPlayback != null && activeTrackId != null) {
                        MiniPlayerBar(
                            state = currentPlayback,
                            onExpand = {
                                isFeedMode = false
                                playerExpanded = true
                            },
                            onTogglePlayPause = toggleCurrentPlayback,
                            onOpenQueue = { showQueueSheet = true },
                            onRetry = retryPlayback,
                            coverBitmap = currentCoverBitmap,
                            hideCover = playerFraction >= 1f,
                            expandModifier = expandDragModifier,
                            horizontalSwipeModifier = miniHorizontalSwipe,
                            showFavorite = canDownload && active.favorites && favoritesLoaded,
                            isFavorite = activeTrackId in favoriteTrackIds,
                            favoriteBusy = activeTrackId in favoriteBusyIds,
                            onToggleFavorite = { toggleFavoriteTrack(activeTrackId, currentPlayback.track.title) },
                            currentLyricLine = miniLyricLine,
                            unavailable = (!canDownload || !currentPlayback.networkAvailable ||
                                currentPlayback.queue.currentItem?.localOnly == true) &&
                                activeTrackId !in completeIds && !currentPlayback.isLocal,
                            onOpenDownloads = { showDownloads = true },
                            swipePreview = miniSwipePreview,
                            reduceMotion = reduceMotion,
                        )
                    } else {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 58.dp)
                            .background(MaterialTheme.colorScheme.surface)
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        val colors = MaterialTheme.colorScheme
                        val feedContentDesc = stringResource(R.string.nav_feed_cd)
                        for (tab in WorkspaceTab.entries) {
                            val selected = currentTab == tab
                            val interactionSource = remember { MutableInteractionSource() }
                            val pressed by interactionSource.collectIsPressedAsState()
                            val pressScale by animateFloatAsState(
                                targetValue = if (pressed && !reduceMotion) 0.87f else 1f,
                                animationSpec = if (reduceMotion) snap() else spring(0.55f, 700f),
                                label = stringResource(R.string.nav_press_scale),
                            )
                            val pulse = remember { Animatable(0f) }
                            LaunchedEffect(selected, reduceMotion) {
                                if (selected && !reduceMotion) {
                                    pulse.snapTo(1f)
                                    pulse.animateTo(0f, spring(0.44f, 460f))
                                } else {
                                    pulse.snapTo(0f)
                                }
                            }
                            val ink by animateColorAsState(
                                targetValue = if (selected) colors.onBackground else colors.onSurfaceVariant,
                                animationSpec = if (reduceMotion) snap() else tween(145),
                                label = stringResource(R.string.nav_text_color),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 58.dp)
                                    .then(
                                        if (tab == WorkspaceTab.FEED) {
                                            Modifier
                                                .semantics { contentDescription = feedContentDesc }
                                                .clickable(
                                                    interactionSource = interactionSource,
                                                    indication = null,
                                                    role = Role.Button,
                                                    onClick = { openFeedMode() },
                                                )
                                        } else {
                                            Modifier.selectable(
                                                selected = selected,
                                                interactionSource = interactionSource,
                                                indication = null,
                                                role = Role.Tab,
                                                onClick = { currentTab = tab },
                                            )
                                        },
                                    )
                                    .padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Crossfade(
                                    targetState = selected,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .graphicsLayer {
                                            val k = pulse.value
                                            scaleX = pressScale * (1f - 0.21f * k)
                                            scaleY = pressScale * (1f - 0.24f * k)
                                            rotationZ = when (tab) {
                                                WorkspaceTab.FEED -> -32f * k
                                                WorkspaceTab.LIBRARY -> 45f * k
                                                else -> 0f
                                            }
                                            translationY = if (tab == WorkspaceTab.HOME || tab == WorkspaceTab.MINE) {
                                                3.dp.toPx() * k
                                            } else {
                                                0f
                                            }
                                        },
                                    animationSpec = if (reduceMotion) snap() else tween(145),
                                    label = stringResource(R.string.nav_icon_fill),
                                ) { isActive ->
                                    Icon(
                                        painter = painterResource(if (isActive) tab.filledIcon else tab.outlineIcon),
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxSize(),
                                        tint = ink,
                                    )
                                }
                                Text(
                                    text = stringResource(tab.label),
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = ink,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // M0-H 3 页全屏播放器与刷歌覆盖层（位于工作区之上，随手势连续平滑展开/收起）
    if (playerFraction > 0f && currentPlayback?.track != null) {
        val activeTrack = currentPlayback.track
        val activeTrackId = activeTrack.trackId
        val isCurrentDownloaded = activeTrackId in completeIds
        FullscreenPlayerOverlay(
            playback = currentPlayback,
            fraction = playerFraction,
            screenHeightPx = rootHeightPx,
            isFeedMode = isFeedMode,
            feedDirection = feedDirection,
            feedCoverOffsetPx = feedCoverOffsetPx,
            feedSwipeModifier = feedSwipeModifier,
            collapseDragModifier = expandDragModifier,
            pagerState = playerPagerState,
            coverBitmap = currentCoverBitmap,
            detailTrack = currentDetailTrack,
            lyricsState = currentLyricsState,
            onRetryLyrics = { lyricsAttempt++ },
            offsetMs = lyricOffsets[activeTrackId] ?: 0L,
            lyricStyle = lyricStyle,
            fontStep = lyricFontStep,
            lyricCentered = lyricCentered,
            showWordTiming = showWordTiming,
            showBilingual = showBilingual,
            isFavorite = activeTrackId in favoriteTrackIds,
            canFavorite = canDownload && active.favorites && favoritesLoaded,
            favoriteBusy = activeTrackId in favoriteBusyIds,
            onToggleFavorite = { toggleFavoriteTrack(activeTrackId, currentPlayback.track.title) },
            isDownloaded = isCurrentDownloaded,
            onDownloadClick = {
                when {
                    isCurrentDownloaded -> playerToast = context.getString(R.string.player_download_saved)
                    !canDownload -> playerToast = context.getString(R.string.player_download_connect)
                    else -> downloadTrack = activeTrack
                }
            },
            onAddToPlaylistClick = {
                when {
                    !canDownload -> playerToast = context.getString(R.string.player_playlist_connect)
                    !active.playlists -> playerToast = context.getString(R.string.player_playlist_disabled)
                    else -> {
                        playlistTrack = activeTrack
                        showPlaylists = true
                    }
                }
            },
            audioEffectState = audioEffectState,
            onOpenSheet = { activePlayerSheet = it },
            onClose = ::collapsePlayer,
            onTogglePlayPause = toggleCurrentPlayback,
            onRetryPlayback = retryPlayback,
            onSeekTo = { posMs ->
                submitQueueAction { seekTo(posMs, expectedSeq = currentPlayback.playbackSeq) }
            },
            onPrevious = {
                if (isFeedMode) feedDirection = -1
                previousItemId?.let { latestSwitch(-1, currentPlayback.playbackSeq, it) }
            },
            canPrevious = previousItemId != null,
            onNext = {
                if (isFeedMode) feedDirection = 1
                nextItemId?.let { latestSwitch(1, currentPlayback.playbackSeq, it) }
            },
            canNext = nextItemId != null,
            onOpenQueue = { showQueueSheet = true },
            onPlayQueueItem = { itemId ->
                submitQueueAction { playQueueItem(itemId, targetEpoch = snapshot.epoch) }
            },
            onCyclePlayMode = {
                val currentMode = ListeningModeOption.fromQueue(currentPlayback.queue.shuffle, currentPlayback.queue.repeatMode)
                val modes = ListeningModeOption.entries
                val nextMode = modes[(modes.indexOf(currentMode) + 1) % modes.size]
                submitQueueAction {
                    setShuffle(nextMode.shuffle, targetEpoch = snapshot.epoch)
                    setRepeatMode(nextMode.repeatMode, targetEpoch = snapshot.epoch)
                }
                playerToast = context.getString(R.string.a11y_mode_current, context.getString(nextMode.labelRes))
            },
            reduceMotion = reduceMotion,
        )
    }

    val toastText = playerToast
    if (!toastText.isNullOrBlank()) {
        Surface(
            modifier = Modifier
                .align(if (playerFraction > 0.5f) Alignment.TopCenter else Alignment.BottomCenter)
                .statusBarsPadding()
                .padding(
                    top = if (playerFraction > 0.5f) 68.dp else 0.dp,
                    bottom = if (playerFraction > 0.5f) 0.dp else 138.dp,
                )
                .zIndex(3f),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        ) {
            Text(
                text = toastText,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 13.sp,
            )
        }
    }
    }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            ) {
                Text(
                    text = context.getString(R.string.fix_multi_server_workspace_screen_38),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                ThemePreferenceSection(themePreference, onThemeChange)

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = context.getString(R.string.fix_multi_server_workspace_screen_53, (snapshot.servers.size).toString()),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            showSettingsSheet = false
                            onAddServer("")
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(context.getString(R.string.fix_multi_server_workspace_screen_54))
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val duplicateHosts = snapshot.servers
                        .groupingBy { it.address.host }
                        .eachCount()
                        .filterValues { it > 1 }
                        .keys
                    for (server in snapshot.servers) {
                        val isSelected = server.instanceId == active.instanceId
                        val label = if (server.address.host in duplicateHosts) {
                            "${server.account.displayName} · ${server.address.host} (${server.instanceId.take(7)})"
                        } else {
                            "${server.account.displayName} · ${server.address.host}"
                        }
                        if (isSelected) {
                            Button(
                                onClick = {},
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(label)
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    showSettingsSheet = false
                                    feedbackMessage = null
                                    pendingAccountRemoval = null
                                    pendingServerDeletion = null
                                    val next = coordinator.switchServer(server.instanceId)
                                    onSnapshotChange(next)
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(label)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                QualityPreferencesCard(
                    preferences = playbackState.preferences,
                    currentRoute = playbackState.networkRoute,
                    serverSupportsTranscode = active.transcode,
                    onUpdatePreferences = { nextPrefs ->
                        playbackController.updateQualityPreferences(nextPrefs)
                    },
                )

                Spacer(Modifier.height(14.dp))

                ServerManagementPanel(
                    active = active,
                    onUpdateAddress = {
                        showSettingsSheet = false
                        showUpdateAddressDialog = true
                    },
                    onSwitchAccount = {
                        showSettingsSheet = false
                        reloginMode = ReloginMode.SWITCH
                    },
                    onManageSessions = {
                        showSettingsSheet = false
                        showSessionsDialog = true
                    },
                    onChangePassword = {
                        showSettingsSheet = false
                        showChangePasswordDialog = true
                    },
                    onRemoveAccountData = {
                        showSettingsSheet = false
                        val targetProfile = active
                        val targetEpoch = snapshot.epoch
                        scope.launch {
                            val summary = withContext(Dispatchers.IO) {
                                coordinator.inspectAccountStorage(targetProfile.instanceId, targetProfile.account.userId)
                            }
                            if (coordinator.isCurrent(targetEpoch, targetProfile.partitionKey)) {
                                pendingAccountRemoval = PendingAccountRemoval(targetProfile, summary)
                            }
                        }
                    },
                    onDeleteServer = {
                        showSettingsSheet = false
                        val targetProfile = active
                        val targetEpoch = snapshot.epoch
                        scope.launch {
                            val summary = withContext(Dispatchers.IO) {
                                coordinator.inspectServerStorage(targetProfile.instanceId)
                            }
                            if (coordinator.isCurrent(targetEpoch, targetProfile.partitionKey)) {
                                pendingServerDeletion = PendingServerDeletion(targetProfile, summary)
                            }
                        }
                    },
                )
            }
        }
    }

    if (showDownloads && localData) {
        DownloadsSheet(
            epoch = snapshot.epoch,
            partitionKey = active.partitionKey,
            entries = observedDownloads,
            canDownload = canDownload,
            feedback = downloadFeedback,
            onDismissFeedback = { downloadFeedback = null },
            onDeleteCanceled = { entry ->
                showDownloadFeedback(
                    message = context.getString(R.string.download_feedback_delete_canceled, entry.track.title),
                    focusTrackId = entry.track.trackId,
                )
            },
            onPlay = { track ->
                showDownloads = false
                submitQueueAction {
                    playTrack(snapshot.epoch, active, track, localOnly = true,
                        asynchronous = true, rowSource = "downloads")
                }
            },
            onEnqueue = { track, next ->
                submitQueueAction {
                    if (next) enqueueNext(snapshot.epoch, active, track, localOnly = true)
                    else appendToQueue(snapshot.epoch, active, track, localOnly = true)
                }
            },
            onResume = { entry ->
                startDownload(entry.track, entry.quality, true)
            },
            onCancel = { entry ->
                runScopedDownloadAction(
                    fallback = false to entry.downloadedBytes,
                    operation = {
                        val canceled = cancel(snapshot.epoch, active, entry.track.trackId)
                        val keptBytes = if (canceled) {
                            entries(snapshot.epoch, active)
                                .firstOrNull { it.track.trackId == entry.track.trackId }
                                ?.downloadedBytes
                                ?: entry.downloadedBytes
                        } else {
                            entry.downloadedBytes
                        }
                        canceled to keptBytes
                    },
                ) { (canceled, keptBytes) ->
                    val message = when {
                        canceled && keptBytes > 0L -> context.getString(
                            R.string.download_feedback_canceled_kept,
                            entry.track.title,
                            formatDownloadSize(keptBytes),
                        )
                        canceled -> context.getString(R.string.download_feedback_canceled, entry.track.title)
                        else -> context.getString(R.string.download_feedback_cancel_failed, entry.track.title)
                    }
                    showDownloadFeedback(
                        message = message,
                        isError = !canceled,
                        focusTrackId = entry.track.trackId,
                    )
                }
            },
            onRemove = { entry ->
                runScopedDownloadAction(
                    fallback = false,
                    operation = {
                        val trackId = entry.track.trackId
                        val player = playbackController.currentState()
                        if (player.partitionKey == active.partitionKey && player.isLocal && player.track?.trackId == trackId) {
                            playbackController.stop(expectedSeq = player.playbackSeq)
                        }
                        remove(snapshot.epoch, active, trackId)
                    },
                ) { removed ->
                    showDownloadFeedback(
                        message = context.getString(
                            if (removed) R.string.download_feedback_deleted else R.string.download_feedback_delete_failed,
                            entry.track.title,
                        ),
                        isError = !removed,
                        retryRemoveEntry = if (removed) null else entry,
                        focusTrackId = if (removed) null else entry.track.trackId,
                    )
                }
            },
            onClearCache = {
                runScopedDownloadAction(
                    fallback = false,
                    operation = { clearPlaybackCache(snapshot.epoch, active) },
                ) { cleared ->
                    showDownloadFeedback(
                        message = context.getString(
                            if (cleared) R.string.download_feedback_cache_cleared
                            else R.string.download_feedback_cache_clear_failed,
                        ),
                        isError = !cleared,
                    )
                }
            },
            onDismiss = { showDownloads = false },
            onGoToLibrary = { currentTab = WorkspaceTab.LIBRARY },
        )
    }
    if (showPlaylists && canDownload && active.playlists) {
        PlaylistsSheet(
            library = personalLibrary,
            epoch = snapshot.epoch,
            profile = active,
            trackToAdd = playlistTrack,
            initialPlaylistId = initialPlaylistId,
            queueTracks = currentPlayback?.queue?.items.orEmpty().map { PlaybackTrack(it.trackId, it.title, it.artist, it.album, it.coverId) },
            onPlay = { id, assets, index ->
                val tracks = assets.map { PlaybackTrack(it.trackId, it.title, it.artist) }
                showPlaylists = false
                initialPlaylistId = null
                playlistsRefreshSignal++
                submitQueueAction {
                    playTrack(
                        snapshot.epoch, active, tracks[index], queueTracks = tracks, startIndex = index,
                        asynchronous = true, rowSource = "playlist:$id",
                    )
                }
            },
            isOffline = !canDownload,
            downloadedTrackIds = completeIds,
            onGoToLibrary = { currentTab = WorkspaceTab.LIBRARY },
        ) {
            showPlaylists = false
            initialPlaylistId = null
            playlistsRefreshSignal++
        }
    }
    if (showFavorites && canDownload && active.favorites) {
        FavoritesSheet(
            load = { cursor -> withContext(Dispatchers.IO) { personalLibrary.favorites(snapshot.epoch, active, cursor) } },
            remove = { trackId ->
                val result = withContext(Dispatchers.IO) { personalLibrary.setFavorite(snapshot.epoch, active, trackId, false) }
                if (result is ScopedCallResult.Success && coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                    favoriteTrackIds = favoriteTrackIds - trackId
                }
                result
            },
            onPlay = playAsset,
            onDismiss = { showFavorites = false },
            isOffline = !canDownload,
            downloadedTrackIds = completeIds,
            onGoToLibrary = { currentTab = WorkspaceTab.LIBRARY },
        )
    }
    if (showPlayHistory && localData) {
        PlayHistorySheet(
            playEvents = playEvents,
            catalog = catalogBrowser,
            epoch = snapshot.epoch,
            profile = active,
            online = canDownload,
            onRequestSync = onRequestHistorySync,
            onDismiss = { showPlayHistory = false },
            downloadedTrackIds = completeIds,
            onGoToLibrary = { currentTab = WorkspaceTab.LIBRARY },
        )
    }
    downloadTrack?.let { track ->
        if (canDownload) {
            DownloadQualityDialog(
                track = track,
                preferred = playbackState.preferences.download,
                supportsTranscode = active.transcode,
                onChoose = { quality ->
                    downloadTrack = null
                    startDownload(track, quality, false)
                },
                onDismiss = { downloadTrack = null },
            )
        }
    }

    // 队列从播放器打开时，关闭弹层即可返回同一曲目和进度。
    val pendingFallback = currentPlayback?.pendingFallback
    if (showQueueSheet && currentPlayback != null && pendingFallback == null) {
        PlaybackQueueSheet(
            state = currentPlayback,
            epoch = snapshot.epoch,
            submit = submitQueueAction,
            onDismiss = { showQueueSheet = false },
            offlineTrackIds = completeIds.takeIf { !canDownload || !currentPlayback.networkAvailable },
            downloadedTrackIds = completeIds,
            onOpenDownloads = if (localData) ({ showDownloads = true }) else null,
        )
    }

    val currentSheet = activePlayerSheet
    if (currentSheet != null && currentPlayback?.track != null && pendingFallback == null) {
        val activeTrack = currentPlayback.track
        val activeTrackId = activeTrack.trackId
        CompositionLocalProvider(LocalCoverLoader provides coverLoader) {
        PlayerModalSheets(
            sheet = currentSheet,
            playback = currentPlayback,
            lyricsState = currentLyricsState,
            offsetMs = lyricOffsets[activeTrackId] ?: 0L,
            onOffsetChange = { lyricOffsets[activeTrackId] = it },
            lyricStyle = lyricStyle,
            onLyricStyleChange = { lyricStyle = it },
            fontStep = lyricFontStep,
            onFontStepChange = { lyricFontStep = it },
            lyricCentered = lyricCentered,
            onLyricCenteredChange = { lyricCentered = it },
            showWordTiming = showWordTiming,
            onShowWordTimingChange = { showWordTiming = it },
            showBilingual = showBilingual,
            onShowBilingualChange = { showBilingual = it },
            audioEffectState = audioEffectState,
            onSelectAudioEffect = { preset -> audioEffects.selectPreset(preset) },
            serverSupportsTranscode = active.transcode && !currentPlayback.isLocal,
            onSelectQuality = { quality ->
                val targetEpoch = snapshot.epoch
                val targetProfile = active
                scope.launch {
                    withContext(Dispatchers.IO) {
                        playbackController.switchQualityForCurrentTrack(
                            epoch = targetEpoch,
                            profile = targetProfile,
                            newQuality = quality,
                        )
                    }
                }
            },
            onSelectListeningMode = { mode ->
                submitQueueAction {
                    setShuffle(mode.shuffle, targetEpoch = snapshot.epoch)
                    setRepeatMode(mode.repeatMode, targetEpoch = snapshot.epoch)
                }
                playerToast = context.getString(R.string.a11y_mode_current, context.getString(mode.labelRes))
            },
            onSelectSleepTimer = { minutes ->
                submitQueueAction { setSleepTimer(minutes, targetEpoch = snapshot.epoch) }
                playerToast = if (minutes == null) context.getString(R.string.player_timer_canceled)
                else context.getString(R.string.player_timer_set, minutes)
            },
            onStopAfterCurrent = {
                submitQueueAction { stopAfterCurrentTrack(targetEpoch = snapshot.epoch) }
                playerToast = context.getString(R.string.player_timer_end)
            },
            onAddToPlaylist = {
                when {
                    !canDownload -> playerToast = context.getString(R.string.player_playlist_connect)
                    !active.playlists -> playerToast = context.getString(R.string.player_playlist_disabled)
                    else -> {
                        playlistTrack = activeTrack
                        showPlaylists = true
                    }
                }
            },
            onOpenQueue = { showQueueSheet = true },
            onOpenDetailsPage = {
                scope.launch {
                    if (reduceMotion) playerPagerState.scrollToPage(0)
                    else playerPagerState.animateScrollToPage(0)
                }
            },
            onStopPlayback = {
                submitQueueAction { stop(expectedSeq = currentPlayback.playbackSeq) }
                collapsePlayer()
            },
            onSwitchSheet = { next -> activePlayerSheet = next },
            onDismiss = { activePlayerSheet = null },
        )
        }
    }

    if (confirmFeedStart) {
        AlertDialog(
            onDismissRequest = { confirmFeedStart = false },
            title = { Text(stringResource(R.string.nav_feed)) },
            text = { Text(stringResource(
                if (canDownload) R.string.feed_start_online_hint else R.string.feed_start_offline_hint,
                *if (canDownload) emptyArray() else arrayOf(completedDownloads.size),
            )) },
            confirmButton = {
                TextButton(onClick = ::startFeed) {
                    Text(stringResource(if (canDownload) R.string.feed_start_online else R.string.feed_start_offline))
                }
            },
        )
    }

    val emptyFeedMessage = feedEmptyPrompt
    if (!emptyFeedMessage.isNullOrBlank()) {
        AlertDialog(
            onDismissRequest = { feedEmptyPrompt = null },
            title = { Text(stringResource(R.string.player_feed_empty_title)) },
            text = { Text(emptyFeedMessage) },
            confirmButton = {
                TextButton(
                    onClick = {
                        feedEmptyPrompt = null
                        if (!canDownload && localData) {
                            showDownloads = true
                        } else {
                            currentTab = WorkspaceTab.LIBRARY
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (!canDownload && localData) context.getString(R.string.fix_multi_server_workspace_screen_55) else context.getString(R.string.fix_multi_server_workspace_screen_56))
                }
            },
            dismissButton = {
                Row {
                    if (canDownload && localData) {
                        TextButton(
                            onClick = {
                                feedEmptyPrompt = null
                                showDownloads = true
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(context.getString(R.string.fix_multi_server_workspace_screen_28))
                        }
                    }
                    TextButton(
                        onClick = { feedEmptyPrompt = null },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(context.getString(R.string.fix_multi_server_workspace_screen_16))
                    }
                }
            },
        )
    }

    // 超预算音质回退确认弹窗（必须在超出流量预算前先获用户确认）
    if (pendingFallback != null) {
        QualityFallbackConfirmDialog(
            pending = pendingFallback,
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        playbackController.confirmFallback(pendingFallback)
                    }
                }
            },
            onCancel = {
                playbackController.cancelFallback(pendingFallback)
                feedbackMessage = playbackController.currentState().notice
            },
        )
    }

    // 确认退出弹窗
    if (showLogoutDialog) {
        LogoutConfirmDialog(
            profile = active,
            isBusy = isLoggingOut,
            onDismiss = { showLogoutDialog = false },
            onConfirm = {
                if (isLoggingOut) return@LogoutConfirmDialog
                isLoggingOut = true
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        coordinator.logoutServer(active.instanceId)
                    }
                    isLoggingOut = false
                    showLogoutDialog = false
                    feedbackMessage = outcome.note ?: context.getString(R.string.fix_multi_server_workspace_screen_13)
                    onSnapshotChange(outcome.snapshot)
                }
            },
        )
    }

    // 改址核验弹窗
    if (showUpdateAddressDialog) {
        UpdateServerAddressDialog(
            profile = active,
            prober = prober,
            coordinator = coordinator,
            onDismiss = { showUpdateAddressDialog = false },
            onUpdatedNeedRelogin = { nextSnapshot ->
                showUpdateAddressDialog = false
                feedbackMessage = context.getString(R.string.fix_multi_server_workspace_screen_57)
                onSnapshotChange(nextSnapshot)
                reloginMode = ReloginMode.RELOGIN
            },
            onAddDifferentServer = { newUrl ->
                showUpdateAddressDialog = false
                onAddServer(newUrl)
            },
        )
    }

    // 设备会话查看与撤销弹窗
    if (showSessionsDialog) {
        DeviceSessionsDialog(
            epoch = snapshot.epoch,
            profile = active,
            coordinator = coordinator,
            onDismiss = { showSessionsDialog = false },
            onSessionChanged = { nextSnapshot, notice ->
                feedbackMessage = notice
                onSnapshotChange(nextSnapshot)
            },
        )
    }

    // 修改本人密码弹窗
    if (showChangePasswordDialog) {
        ChangePasswordDialog(
            epoch = snapshot.epoch,
            profile = active,
            coordinator = coordinator,
            onDismiss = { showChangePasswordDialog = false },
            onSessionUpdated = { nextSnapshot, notice ->
                showChangePasswordDialog = false
                feedbackMessage = notice
                onSnapshotChange(nextSnapshot)
            },
        )
    }

    // 二次确认：移除当前账号本机数据（强绑定统计目标档案，避免切后台误删）
    val removal = pendingAccountRemoval
    if (removal != null) {
        RemoveAccountDataDialog(
            profile = removal.profile,
            summary = removal.summary,
            isBusy = isRemovingAccount,
            onDismiss = { pendingAccountRemoval = null },
            onConfirm = {
                if (isRemovingAccount) return@RemoveAccountDataDialog
                isRemovingAccount = true
                val target = removal.profile
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        coordinator.removeAccountData(target.instanceId, target.account.userId)
                    }
                    isRemovingAccount = false
                    pendingAccountRemoval = null
                    feedbackMessage = if (outcome.removed) {
                        context.getString(R.string.fix_multi_server_workspace_screen_58, (target.account.username).toString())
                    } else {
                        context.getString(R.string.fix_multi_server_workspace_screen_59)
                    }
                    onSnapshotChange(outcome.snapshot)
                }
            },
        )
    }

    // 二次确认：删除当前后台（强绑定统计目标档案，避免切后台误删）
    val deletion = pendingServerDeletion
    if (deletion != null) {
        DeleteServerDialog(
            profile = deletion.profile,
            summary = deletion.summary,
            isBusy = isDeletingServer,
            onDismiss = { pendingServerDeletion = null },
            onConfirm = {
                if (isDeletingServer) return@DeleteServerDialog
                isDeletingServer = true
                val target = deletion.profile
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        coordinator.deleteServer(target.instanceId)
                    }
                    isDeletingServer = false
                    pendingServerDeletion = null
                    feedbackMessage = if (outcome.deleted) {
                        context.getString(R.string.fix_multi_server_workspace_screen_60)
                    } else {
                        context.getString(R.string.fix_multi_server_workspace_screen_61)
                    }
                    onSnapshotChange(outcome.snapshot)
                }
            },
        )
    }
}

@Composable
private fun ServerManagementPanel(
    active: SavedServerProfile,
    onUpdateAddress: () -> Unit,
    onSwitchAccount: () -> Unit,
    onManageSessions: () -> Unit,
    onChangePassword: () -> Unit,
    onRemoveAccountData: () -> Unit,
    onDeleteServer: () -> Unit,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = context.getString(R.string.fix_multi_server_workspace_screen_62),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (active.account.role == "admin") {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = context.getString(R.string.fix_multi_server_workspace_screen_63),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onUpdateAddress,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(context.getString(R.string.fix_multi_server_workspace_screen_64))
                }
                OutlinedButton(
                    onClick = onSwitchAccount,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(context.getString(R.string.fix_multi_server_workspace_screen_2))
                }
                OutlinedButton(
                    onClick = onManageSessions,
                    enabled = active.health.allowsProtectedNetwork,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(context.getString(R.string.fix_multi_server_workspace_screen_65))
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onChangePassword,
                    enabled = active.health.allowsProtectedNetwork,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(context.getString(R.string.fix_multi_server_workspace_screen_66))
                }
                OutlinedButton(
                    onClick = onRemoveAccountData,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text(context.getString(R.string.fix_multi_server_workspace_screen_67))
                }
                OutlinedButton(
                    onClick = onDeleteServer,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text(context.getString(R.string.fix_multi_server_workspace_screen_68))
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
