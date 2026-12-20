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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.Image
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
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
import app.easymusic.android.ui.components.rememberTrackCover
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
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }

    var currentTab by rememberSaveable { mutableStateOf(WorkspaceTab.HOME) }
    if (currentTab == WorkspaceTab.FEED) currentTab = WorkspaceTab.HOME
    var focusCatalogSearchSignal by remember(snapshot.epoch) { mutableIntStateOf(0) }
    var feedbackMessage by remember(snapshot.epoch) { mutableStateOf<String?>(null) }
    val queueFeedback = remember(snapshot.epoch) { SnackbarHostState() }

    val catalogStateHolder = key(snapshot.epoch, active.instanceId, active.account.userId) {
        rememberSaveableStateHolder()
    }

    // 在界面协程中读取最新状态，避免后台回调跨线程写入或迟到覆盖。
    var playbackState by remember(playbackController) { mutableStateOf(playbackController.currentState()) }
    var audioEffectState by remember(audioEffects) { mutableStateOf(audioEffects.currentState()) }
    var playerExpanded by remember(snapshot.epoch) { mutableStateOf(false) }
    var isFeedMode by remember(snapshot.epoch) { mutableStateOf(false) }
    var feedHintSeen by remember(snapshot.epoch) { mutableStateOf(false) }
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
    var showPlayHistory by remember(snapshot.epoch) { mutableStateOf(false) }
    var showSettingsSheet by remember(snapshot.epoch) { mutableStateOf(false) }
    var playlistTrack by remember(snapshot.epoch) { mutableStateOf<PlaybackTrack?>(null) }
    var downloadTrack by remember(snapshot.epoch) { mutableStateOf<PlaybackTrack?>(null) }
    val currentPlayback = playbackState.takeIf {
        it.partitionKey == active.partitionKey && !active.health.isLocalDataLocked
    }
    val canDownload = playbackState.networkAvailable && active.health.allowsProtectedNetwork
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
            playerToast = "请联网后管理收藏"
        } else if (!active.favorites) {
            playerToast = "当前后台未开启收藏功能"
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
        showFavorites = false
        showPlaylists = false
        submitQueueAction {
            playTrack(
                snapshot.epoch, active, PlaybackTrack(asset.trackId, asset.title, asset.artist), asynchronous = true,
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
            title = if (isSwitch) "换号登录" else "登录音乐服务器",
            subtitle = if (isSwitch) {
                "账号由服务器管理员创建。使用同一后台的其他个人账号登录，原账号（@${active.account.username}）凭据将清除并锁定隔离。"
            } else {
                "账号由服务器管理员创建。重新登录原账号（@${active.account.username}）可恢复原分区本机数据；输入其他账号则按换号隔离。"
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
                    displayName = "未登录",
                    subtitle = if (active.health == SessionHealth.SIGNED_OUT && !active.credentialCleanupFailed) {
                        active.address.displayUrl
                    } else {
                        "@${active.account.username} · ${active.address.displayUrl}"
                    },
                    statusText = when {
                        active.credentialCleanupFailed -> "本机数据已锁定，凭据文件尚未清除"
                        active.health == SessionHealth.LOCKED -> "会话已撤销或账号已禁用，本机数据已锁定"
                        else -> ""
                    },
                    isSignedIn = false,
                    onLogoutClick = {},
                    onSignInClick = { reloginMode = ReloginMode.RELOGIN },
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "登录后查看收藏、歌单和离线下载",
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
                                text = "本机数据已锁定，凭据文件尚未清除",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "请重试清除凭据，或重新登录原账号（@${active.account.username}）验证恢复。",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = { showLogoutDialog = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("重试清除凭据")
                            }
                        }
                    }
                }

                if (snapshot.servers.size > 1) {
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = "切换其他已保存后台",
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
                        feedbackMessage = outcome.note ?: "已退出登录并锁定本机数据，重登原账号后自动恢复"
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
    val playerFraction = (expandPull ?: expandMotion.value).coerceIn(0f, 1f)
    var rootHeightPx by remember { mutableIntStateOf(1) }
    var rootWidthPx by remember { mutableIntStateOf(1) }

    fun collapsePlayer() {
        playerExpanded = false
        isFeedMode = false
        activePlayerSheet = null
    }

    LaunchedEffect(playerExpanded, expandPull == null, reduceMotion) {
        if (expandPull == null) {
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
            scope.launch { expandMotion.stop() }
            expandPull = expandMotion.value
        },
        onDragStopped = { speed ->
            val current = expandPull ?: expandMotion.value
            scope.launch { expandMotion.snapTo(current) }
            val shouldExpand = if (abs(speed) > rootHeightPx * 0.45f) speed < 0f else current > 0.5f
            playerExpanded = shouldExpand
            if (!shouldExpand) {
                isFeedMode = false
                activePlayerSheet = null
            }
            expandPull = null
        },
    )

    var miniHorizontalDrag by remember { mutableFloatStateOf(0f) }
    val miniHorizontalSwipe = Modifier.draggable(
        state = rememberDraggableState { miniHorizontalDrag += it },
        orientation = Orientation.Horizontal,
        onDragStarted = { miniHorizontalDrag = 0f },
        onDragStopped = { velocity ->
            val threshold = rootWidthPx * 0.17f
            if (abs(miniHorizontalDrag) > threshold || abs(velocity) > rootWidthPx) {
                val next = miniHorizontalDrag < 0f
                val playback = currentPlayback
                if (playback != null) {
                    if (next && playback.canSkipNext) {
                        submitQueueAction { skipNext(targetEpoch = snapshot.epoch) }
                    } else if (!next && playback.canSkipPrevious) {
                        submitQueueAction { skipPrevious(targetEpoch = snapshot.epoch) }
                    }
                }
            }
            miniHorizontalDrag = 0f
        },
    )

    // 首页与「我的」真实数据：按 (epoch, partitionKey) 严格隔离，切账号后自动重置。
    var homeCatalogTracks by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptyList<PlaybackTrack>()) }
    var homeCatalogLoading by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(false) }
    var personalPlaylists by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptyList<PlaylistSummary>()) }
    var playlistTrackCounts by remember(snapshot.epoch, active.partitionKey) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var playlistsRefreshSignal by remember(snapshot.epoch, active.partitionKey) { mutableIntStateOf(0) }
    var recentHistoryTracks by remember(snapshot.epoch, active.partitionKey) { mutableStateOf(emptyList<PlaybackTrack>()) }

    LaunchedEffect(snapshot.epoch, active.partitionKey, canDownload, completedDownloads) {
        if (!canDownload) {
            homeCatalogTracks = completedDownloads.map { it.track }
            homeCatalogLoading = false
            return@LaunchedEffect
        }
        homeCatalogLoading = true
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
                    if (homeCatalogTracks.isEmpty()) {
                        homeCatalogTracks = completedDownloads.map { it.track }
                    }
                    if (outcome.reauthRequired) onSnapshotChange(coordinator.currentSnapshot())
                }
                CatalogPageOutcome.StaleDiscarded -> Unit
            }
        }
    }

    LaunchedEffect(snapshot.epoch, active.partitionKey, canDownload, active.playlists, playlistsRefreshSignal) {
        if (!canDownload || !active.playlists) {
            personalPlaylists = emptyList()
            playlistTrackCounts = emptyMap()
            return@LaunchedEffect
        }
        val (loaded, counts) = withContext(Dispatchers.IO) {
            val items = when (val page = personalLibrary.playlists(snapshot.epoch, active, public = false, cursor = null)) {
                is ScopedCallResult.Success -> page.value.items
                else -> emptyList()
            }
            val map = LinkedHashMap<String, Int>()
            for (item in items.take(10)) {
                val detail = personalLibrary.playlist(snapshot.epoch, active, item.id)
                if (detail is ScopedCallResult.Success) {
                    map[item.id] = detail.value.tracks.size
                }
            }
            items to map
        }
        if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
            personalPlaylists = loaded
            playlistTrackCounts = counts
        }
    }

    LaunchedEffect(snapshot.epoch, active.partitionKey, canDownload, homeCatalogTracks, completedDownloads) {
        if (!canDownload) {
            recentHistoryTracks = emptyList()
            return@LaunchedEffect
        }
        val known = (homeCatalogTracks + completedDownloads.map { it.track }).associateBy { it.trackId }
        val loaded = withContext(Dispatchers.IO) {
            when (val page = playEvents.loadHistory(snapshot.epoch, active, limit = 12, cursor = null)) {
                is ScopedCallResult.Success -> {
                    val distinctIds = page.value.items.map { it.trackId }.distinct().take(6)
                    distinctIds.mapNotNull { id ->
                        known[id] ?: (catalogBrowser.loadTrackDetail(snapshot.epoch, active, id) as? ScopedCallResult.Success)
                            ?.value?.let { PlaybackTrack.fromMemberTrack(it) }
                    }
                }
                else -> emptyList()
            }
        }
        if (coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
            recentHistoryTracks = loaded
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

    fun openFeedMode() {
        if (feedLoading) return
        val downloadedTracks = completedDownloads.map { it.track }
        if (!canDownload) {
            if (downloadedTracks.isEmpty()) {
                feedEmptyPrompt = "当前离线且暂无已下载曲目。可查看离线下载或联网后再进入刷歌。"
                return
            }
            val currentTrack = currentPlayback?.track
            if (currentTrack != null && currentTrack.trackId in completeIds) {
                isFeedMode = true
                playerExpanded = true
                if (currentPlayback.status !in setOf(PlaybackStatus.PLAYING, PlaybackStatus.LOADING)) {
                    submitQueueAction { resume(expectedSeq = currentPlayback.playbackSeq) }
                }
            } else {
                submitQueueAction {
                    playTrack(
                        epoch = snapshot.epoch,
                        profile = active,
                        track = downloadedTracks.first(),
                        queueTracks = downloadedTracks,
                        startIndex = 0,
                        localOnly = true,
                        asynchronous = true,
                    )
                }
                isFeedMode = true
                playerExpanded = true
            }
            if (!feedHintSeen) {
                playerToast = "刷歌 · 在封面上下滑动切歌"
                feedHintSeen = true
            }
            return
        }

        val existing = currentPlayback
        if (existing?.track != null) {
            isFeedMode = true
            playerExpanded = true
            if (existing.status !in setOf(PlaybackStatus.PLAYING, PlaybackStatus.LOADING)) {
                submitQueueAction { resume(expectedSeq = existing.playbackSeq) }
            }
            if (!feedHintSeen) {
                playerToast = "刷歌 · 在封面上下滑动切歌"
                feedHintSeen = true
            }
            if (feedCatalogTracks.isEmpty()) {
                scope.launch { loadRealFeedCatalog() }
            }
            return
        }

        feedLoading = true
        scope.launch {
            try {
                val tracks = feedCatalogTracks.ifEmpty { loadRealFeedCatalog() }
                if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) return@launch
                if (tracks.isNotEmpty()) {
                    submitQueueAction {
                        playTrack(
                            epoch = snapshot.epoch,
                            profile = active,
                            track = tracks.first(),
                            queueTracks = tracks,
                            startIndex = 0,
                            asynchronous = true,
                        )
                    }
                    isFeedMode = true
                    playerExpanded = true
                    if (!feedHintSeen) {
                        playerToast = "刷歌 · 在封面上下滑动切歌"
                        feedHintSeen = true
                    }
                } else if (downloadedTracks.isNotEmpty()) {
                    submitQueueAction {
                        playTrack(
                            epoch = snapshot.epoch,
                            profile = active,
                            track = downloadedTracks.first(),
                            queueTracks = downloadedTracks,
                            startIndex = 0,
                            localOnly = true,
                            asynchronous = true,
                        )
                    }
                    isFeedMode = true
                    playerExpanded = true
                } else {
                    feedEmptyPrompt = "当前曲库暂无可播放曲目，请先前往曲库或离线下载查看。"
                }
            } finally {
                feedLoading = false
            }
        }
    }

    fun switchFeedTrack(direction: Int) {
        val step = if (direction >= 0) 1 else -1
        val playback = currentPlayback ?: return
        val currentTrackId = playback.track?.trackId
        val isRandomRoam = ListeningModeOption.fromQueue(playback.queue.shuffle, playback.queue.repeatMode) == ListeningModeOption.RANDOM_ROAM

        if (!canDownload) {
            val downloadedTracks = completedDownloads.map { it.track }
            if (downloadedTracks.size <= 1) {
                playerToast = "离线模式下暂无更多已下载曲目"
                return
            }
            val currentIdx = downloadedTracks.indexOfFirst { it.trackId == currentTrackId }.coerceAtLeast(0)
            val nextIdx = if (isRandomRoam) {
                downloadedTracks.indices.filter { it != currentIdx }.random()
            } else {
                (currentIdx + step + downloadedTracks.size) % downloadedTracks.size
            }
            submitQueueAction {
                playTrack(
                    epoch = snapshot.epoch,
                    profile = active,
                    track = downloadedTracks[nextIdx],
                    queueTracks = downloadedTracks,
                    startIndex = nextIdx,
                    localOnly = true,
                    asynchronous = true,
                )
            }
            return
        }

        val queueItems = playback.queue.items
        if (queueItems.size > 1) {
            if (step > 0 && playback.canSkipNext) {
                submitQueueAction { skipNext(targetEpoch = snapshot.epoch) }
            } else if (step < 0 && playback.canSkipPrevious) {
                submitQueueAction { skipPrevious(targetEpoch = snapshot.epoch) }
            } else {
                val targetItem = if (step > 0) queueItems.first() else queueItems.last()
                submitQueueAction { playQueueItem(targetItem.itemId, targetEpoch = snapshot.epoch) }
            }
            return
        }

        if (feedCatalogTracks.size > 1) {
            val currentIdx = feedCatalogTracks.indexOfFirst { it.trackId == currentTrackId }.coerceAtLeast(0)
            val nextIdx = if (isRandomRoam) {
                feedCatalogTracks.indices.filter { it != currentIdx }.random()
            } else {
                (currentIdx + step + feedCatalogTracks.size) % feedCatalogTracks.size
            }
            val targetTracks = feedCatalogTracks
            submitQueueAction {
                playTrack(
                    epoch = snapshot.epoch,
                    profile = active,
                    track = targetTracks[nextIdx],
                    queueTracks = targetTracks,
                    startIndex = nextIdx,
                    asynchronous = true,
                )
            }
            return
        }

        scope.launch {
            val loaded = loadRealFeedCatalog()
            if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) return@launch
            if (loaded.size > 1) {
                val currentIdx = loaded.indexOfFirst { it.trackId == currentTrackId }.coerceAtLeast(0)
                val nextIdx = (currentIdx + step + loaded.size) % loaded.size
                submitQueueAction {
                    playTrack(
                        epoch = snapshot.epoch,
                        profile = active,
                        track = loaded[nextIdx],
                        queueTracks = loaded,
                        startIndex = nextIdx,
                        asynchronous = true,
                    )
                }
            } else {
                playerToast = "当前没有更多可切换的曲目"
            }
        }
    }

    var feedDragPx by remember(snapshot.epoch) { mutableFloatStateOf(0f) }
    var feedDirection by remember(snapshot.epoch) { mutableIntStateOf(1) }
    var feedSettling by remember(snapshot.epoch) { mutableStateOf(false) }
    val feedCoverOffsetPx by animateFloatAsState(
        targetValue = if (feedSettling) 0f else feedDragPx,
        animationSpec = if (feedSettling && !reduceMotion) spring(0.86f, 300f) else snap(),
        label = "刷歌封面跟手",
    )
    val feedSwipeModifier = Modifier.draggable(
        state = rememberDraggableState { delta ->
            val maxDrag = (rootHeightPx * 0.6f).coerceAtLeast(120f)
            feedDragPx = (feedDragPx + delta).coerceIn(-maxDrag, maxDrag)
        },
        orientation = Orientation.Vertical,
        onDragStarted = {
            feedSettling = false
            feedDragPx = 0f
        },
        onDragStopped = { velocity ->
            val dragThreshold = rootHeightPx * 0.09f
            val velocityThreshold = rootHeightPx * 0.45f
            if (abs(feedDragPx) > dragThreshold || abs(velocity) > velocityThreshold) {
                val dir = if (feedDragPx < 0f || (feedDragPx == 0f && velocity < 0f)) 1 else -1
                feedDirection = dir
                switchFeedTrack(dir)
            }
            feedSettling = true
            feedDragPx = 0f
        },
    )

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

    // 当前曲目真实封面（通过分区 LRU 加载器读取，优先离线封面）
    val currentTrack = currentPlayback?.track
    var currentCoverBitmap by remember(coverLoader, currentTrack?.trackId, currentTrack?.coverId) {
        mutableStateOf<ImageBitmap?>(null)
    }
    LaunchedEffect(coverLoader, currentTrack?.trackId, currentTrack?.coverId, completedDownloads.size) {
        currentCoverBitmap = if (currentTrack != null) {
            coverLoader.load(currentTrack.trackId, currentTrack.coverId, maxSidePx = 720)
        } else {
            null
        }
    }

    // 当前曲目真实详情与歌词（全屏页 0/1/2 共用，严格遵循离线歌词与过期丢弃边界）
    val currentTrackId = currentTrack?.trackId
    val currentPlaybackSeq = currentPlayback?.playbackSeq ?: 0L
    var lyricsAttempt by remember(snapshot.epoch, active.partitionKey, currentTrackId, currentPlaybackSeq) {
        mutableIntStateOf(0)
    }
    var currentDetailTrack by remember(snapshot.epoch, active.partitionKey, currentTrackId, currentPlaybackSeq) {
        mutableStateOf<MemberTrack?>(null)
    }
    var currentLyricsState by remember(snapshot.epoch, active.partitionKey, currentTrackId, currentPlaybackSeq, lyricsAttempt) {
        mutableStateOf<LyricsLoadState>(LyricsLoadState.Loading)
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
        !(lyricStyle == LyricStyleOption.LIGHT_LIGHTWEIGHT && playerPagerState.currentPage == 2)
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
                    .verticalScroll(rememberScrollState())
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
                    Text("部分已下架曲目的本机文件暂未清理，下次重连会重试。", color = MaterialTheme.colorScheme.error)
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
                                Text("知道了")
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }

                if (localData && currentTab == WorkspaceTab.LIBRARY && !canDownload) {
                    OutlinedButton(onClick = { showDownloads = true }) { Text("查看离线下载") }
                }
                when (currentTab) {
                    WorkspaceTab.HOME, WorkspaceTab.FEED -> HomeScreen(
                        playback = currentPlayback,
                        catalogTracks = homeCatalogTracks,
                        playlists = personalPlaylists,
                        recentTracks = recentHistoryTracks,
                        favoriteTrackIds = favoriteTrackIds,
                        completeIds = completeIds,
                        isLoading = homeCatalogLoading,
                        isOffline = !canDownload,
                        canFavorite = canDownload && active.favorites && favoritesLoaded,
                        favoriteBusyIds = favoriteBusyIds,
                        canAddToPlaylist = canDownload && active.playlists,
                        onSearchClick = {
                            currentTab = WorkspaceTab.LIBRARY
                            focusCatalogSearchSignal++
                        },
                        onPlayTrack = { trackList, index ->
                            val target = trackList.getOrNull(index) ?: return@HomeScreen
                            submitQueueAction {
                                playTrack(
                                    epoch = snapshot.epoch,
                                    profile = active,
                                    track = target,
                                    queueTracks = trackList,
                                    startIndex = index,
                                    localOnly = !canDownload,
                                    asynchronous = true,
                                )
                            }
                        },
                        onToggleFavorite = toggleFavoriteTrack,
                        onAddToPlaylist = { track ->
                            playlistTrack = track
                            showPlaylists = true
                        },
                        onOpenPlaylists = {
                            playlistTrack = null
                            showPlaylists = true
                        },
                        onOpenFeed = ::openFeedMode,
                        onOpenDownloads = { showDownloads = true },
                        onOpenLibrary = { currentTab = WorkspaceTab.LIBRARY },
                        downloadsAvailable = localData,
                        reduceMotion = reduceMotion,
                    )
                    WorkspaceTab.LIBRARY -> catalogStateHolder.SaveableStateProvider("catalog") {
                        CatalogLibrarySection(
                            coordinator = coordinator,
                            catalogBrowser = catalogBrowser,
                            snapshot = snapshot,
                            active = active,
                            playingTrackId = playbackState.track?.trackId?.takeIf {
                                playbackState.status == PlaybackStatus.PLAYING && playbackState.partitionKey == active.partitionKey
                            },
                            onSnapshotChange = onSnapshotChange,
                            onPlayTrack = { trackList, index ->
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
                                        )
                                    }
                                    if (coordinator.isCurrent(targetEpoch, targetProfile.partitionKey)) {
                                        onSnapshotChange(coordinator.currentSnapshot())
                                    }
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
                                                !added -> "未能加入队列，请重试"
                                                playNext -> "已设为下一首播放"
                                                else -> "已加入播放队列"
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
                            downloadedTrackIds = completeIds,
                            downloadsAvailable = localData,
                            onOpenDownloads = { showDownloads = true },
                            focusSearchSignal = focusCatalogSearchSignal,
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
                                Text("离线", color = mineMuted, fontSize = 13.sp)
                            }
                        }

                        // 顶部当前账号与后台卡片（复用公共组件，遵循 M0-H 右侧同位置按钮规则）
                        val healthLabel = when (active.health) {
                            SessionHealth.ACTIVE -> "会话正常"
                            SessionHealth.REAUTH_REQUIRED -> "会话待重新验证（离线下载可用）"
                            SessionHealth.SIGNED_OUT -> "已退出登录（本机数据已锁定）"
                            SessionHealth.LOCKED -> "会话已撤销或禁用（本机数据已锁定）"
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
                                            !canDownload -> playerToast = "请联网后查看收藏"
                                            !active.favorites -> playerToast = "当前后台未开启收藏功能"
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
                                Text("我的收藏", modifier = Modifier.padding(top = 6.dp), fontSize = 13.sp, color = mineColors.onBackground)
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (localData) showDownloads = true
                                        else playerToast = "当前账号本机数据已锁定"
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
                                Text("离线下载", modifier = Modifier.padding(top = 6.dp), fontSize = 13.sp, color = mineColors.onBackground)
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (currentPlayback != null) showQueueSheet = true
                                        else playerToast = "暂无播放队列"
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
                                Text("播放队列", modifier = Modifier.padding(top = 6.dp), fontSize = 13.sp, color = mineColors.onBackground)
                            }
                        }

                        // 「我的歌单」封面行列表（含管理与公开歌单订阅入口）
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "我的歌单",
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
                                    Text("管理 / 订阅 ›", fontSize = 13.sp)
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
                                        text = "离线模式下暂不支持管理在线歌单",
                                        modifier = Modifier.padding(16.dp),
                                        fontSize = 13.sp,
                                        color = mineMuted,
                                    )
                                }
                                !active.playlists -> {
                                    Text(
                                        text = "当前后台未开启歌单功能",
                                        modifier = Modifier.padding(16.dp),
                                        fontSize = 13.sp,
                                        color = mineMuted,
                                    )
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
                                        headlineContent = { Text("还没有个人歌单") },
                                        supportingContent = { Text("点此新建歌单或查看公开订阅", fontSize = 12.sp) },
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
                                                    val countText = playlistTrackCounts[playlist.id]?.let { "$it 首" }
                                                        ?: if (playlist.public) "公开" else "私密"
                                                    Text("$countText   ›", color = mineMuted, fontSize = 13.sp)
                                                },
                                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                                modifier = Modifier.clickable {
                                                    playlistTrack = null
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
                                text = "最近播放",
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
                                    Text("播放历史 ›", fontSize = 13.sp)
                                }
                            }
                        }
                        if (recentHistoryTracks.isEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = mineColors.surface,
                            ) {
                                Text(
                                    text = if (canDownload) "暂无最近播放记录，播放曲目后将在此展示" else "联网后可同步并查看最近播放记录",
                                    modifier = Modifier.padding(16.dp),
                                    fontSize = 13.sp,
                                    color = mineMuted,
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                val topRecent = recentHistoryTracks.take(3)
                                topRecent.forEachIndexed { idx, track ->
                                    val recentCover = rememberTrackCover(track.trackId, track.coverId, maxSidePx = 384)
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable {
                                                submitQueueAction {
                                                    playTrack(
                                                        epoch = snapshot.epoch,
                                                        profile = active,
                                                        track = track,
                                                        queueTracks = topRecent,
                                                        startIndex = idx,
                                                        asynchronous = true,
                                                    )
                                                }
                                            },
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(mineColors.surfaceVariant),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (recentCover != null) {
                                                Image(
                                                    bitmap = recentCover,
                                                    contentDescription = null,
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentScale = ContentScale.Crop,
                                                )
                                            } else {
                                                Icon(
                                                    painter = painterResource(R.drawable.album_light),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(36.dp),
                                                    tint = mineMuted,
                                                )
                                            }
                                        }
                                        Text(
                                            text = track.title,
                                            modifier = Modifier.padding(top = 6.dp),
                                            fontSize = 13.sp,
                                            color = mineColors.onBackground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                repeat((3 - topRecent.size).coerceAtLeast(0)) {
                                    Spacer(Modifier.weight(1f))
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
                                        "设置",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = mineColors.onSurface,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        "外观、多后台（${snapshot.servers.size}）、音质偏好与会话管理",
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
                                            "已退出登录，当前账号本机数据已锁定"
                                        } else {
                                            "会话已撤销或账号已禁用，本机数据已锁定"
                                        },
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = if (active.credentialCleanupFailed) {
                                            "本机数据已锁定，凭据文件尚未清除。请重试清除凭据。"
                                        } else {
                                            "已停止播放、下载与同步并清除本机凭据。重新登录原账号（@${active.account.username}）即可解锁恢复本机数据，或换号登录其他个人账号。"
                                        },
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    if (active.credentialCleanupFailed) TextButton(onClick = { showLogoutDialog = true }) { Text("重试清除凭据") }
                                    EasyMusicPrimaryButton(
                                        text = "登录服务器",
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
                                            text = "会话待重新验证",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = "受保护的联网操作与播放记录同步已暂停；已有本机离线下载仍可继续播放。请重新登录原账号以恢复同步。",
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Spacer(Modifier.height(12.dp))
                                        EasyMusicPrimaryButton(
                                            text = "登录服务器",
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
                                        text = "播放队列 · ${queueItems.size} 首",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    val queueSummary = if (queueItems.isEmpty()) {
                                        "暂无队列曲目，可在「曲库」播放或加入队列"
                                    } else {
                                        queueItems.take(8).joinToString(" · ") { it.title } +
                                            if (queueItems.size > 8) " 等 ${queueItems.size} 首" else ""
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
                                        ) { Text("查看队列") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SnackbarHost(hostState = queueFeedback)

            // 底部一体化托盘：悬浮迷你播放条 + M0-H 四栏图标导航（145 ms 填充/描边与文字过渡）
            // 使用带圆角背景的 Box 而非会裁剪子元素的 Surface，保留迷你条封面上探效果，并将底色延伸至系统手势区（与 M0-H bar.png 一致）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                    ),
            ) {
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                    val activeTrackId = currentPlayback?.track?.trackId
                    val miniLyricLine = if (activeTrackId != null) {
                        val doc = (currentLyricsState as? LyricsLoadState.Loaded)?.lyrics
                        val offsetMs = lyricOffsets[activeTrackId] ?: 0L
                        val timed = doc as? app.easymusic.android.lyrics.LyricDocument.Timed
                        val idx = timed?.activeIndex(currentPlayback?.positionMs ?: 0L, offsetMs) ?: -1
                        if (idx >= 0) timed?.moments?.getOrNull(idx)?.lines?.firstOrNull()?.text else null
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
                        )
                    } else {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 58.dp)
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
                                label = "导航按压缩放",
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
                                label = "导航文字颜色",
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
                                    label = "导航图标填充",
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
        val hasFeedNext = if (!canDownload) completedDownloads.size > 1 else (currentPlayback.canSkipNext || currentPlayback.queue.items.size > 1 || feedCatalogTracks.size > 1)
        val hasFeedPrev = if (!canDownload) completedDownloads.size > 1 else (currentPlayback.canSkipPrevious || currentPlayback.queue.items.size > 1 || feedCatalogTracks.size > 1)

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
                    isCurrentDownloaded -> playerToast = "已在离线下载中"
                    !canDownload -> playerToast = "请联网后下载"
                    else -> downloadTrack = activeTrack
                }
            },
            onAddToPlaylistClick = {
                when {
                    !canDownload -> playerToast = "请联网后加入歌单"
                    !active.playlists -> playerToast = "当前后台未开启歌单功能"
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
                if (isFeedMode) {
                    feedDirection = -1
                    switchFeedTrack(-1)
                } else {
                    submitQueueAction { skipPrevious(targetEpoch = snapshot.epoch) }
                }
            },
            canPrevious = if (isFeedMode) hasFeedPrev else currentPlayback.canSkipPrevious,
            onNext = {
                if (isFeedMode) {
                    feedDirection = 1
                    switchFeedTrack(1)
                } else {
                    submitQueueAction { skipNext(targetEpoch = snapshot.epoch) }
                }
            },
            canNext = if (isFeedMode) hasFeedNext else currentPlayback.canSkipNext,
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
                    text = "设置",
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
                        text = "已添加后台（${snapshot.servers.size}）",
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
                        Text("+ 添加后台")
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
                submitQueueAction { playTrack(snapshot.epoch, active, track, localOnly = true, asynchronous = true) }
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
            queueTracks = currentPlayback?.queue?.items.orEmpty().map { PlaybackTrack(it.trackId, it.title, it.artist) },
            onPlay = playAsset,
            isOffline = !canDownload,
            downloadedTrackIds = completeIds,
            onGoToLibrary = { currentTab = WorkspaceTab.LIBRARY },
        ) {
            showPlaylists = false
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
            offlineTrackIds = completeIds.takeIf { !canDownload },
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
                playerToast = if (minutes == null) "已关闭睡眠定时" else "已设置 $minutes 分钟后暂停"
            },
            onStopAfterCurrent = {
                submitQueueAction { stopAfterCurrentTrack(targetEpoch = snapshot.epoch) }
                playerToast = "播完当前曲目后暂停"
            },
            onAddToPlaylist = {
                when {
                    !canDownload -> playerToast = "请联网后加入歌单"
                    !active.playlists -> playerToast = "当前后台未开启歌单功能"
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

    val emptyFeedMessage = feedEmptyPrompt
    if (!emptyFeedMessage.isNullOrBlank()) {
        AlertDialog(
            onDismissRequest = { feedEmptyPrompt = null },
            title = { Text("暂无可刷曲目") },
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
                    Text(if (!canDownload && localData) "查看离线下载" else "前往曲库")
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
                            Text("离线下载")
                        }
                    }
                    TextButton(
                        onClick = { feedEmptyPrompt = null },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("知道了")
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
                    feedbackMessage = outcome.note ?: "已退出登录并锁定本机数据，重登原账号后自动恢复"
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
                feedbackMessage = "实例一致，后台地址已更新；请重新登录原账号以恢复同步与本机数据"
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
                        "已清除 @${target.account.username} 的本机数据与凭据，服务端及其他账号不受影响"
                    } else {
                        "凭据已清除，但部分本地文件删除未完全成功，请稍后重试"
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
                        "已从本设备删除该后台及其本机数据，服务器资产保持原状"
                    } else {
                        "本地后台清理未完全成功，请检查状态并重试"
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
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "后台与会话管理",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (active.account.role == "admin") {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "当前为管理员账号：Android 端仅开放成员音乐与本人账号管理，成员治理与曲库管理请前往 Web 管理后台。",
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
                    Text("修改地址")
                }
                OutlinedButton(
                    onClick = onSwitchAccount,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("换号登录")
                }
                OutlinedButton(
                    onClick = onManageSessions,
                    enabled = active.health.allowsProtectedNetwork,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("设备会话")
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
                    Text("修改密码")
                }
                OutlinedButton(
                    onClick = onRemoveAccountData,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("移除账号数据")
                }
                OutlinedButton(
                    onClick = onDeleteServer,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("删除后台")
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
