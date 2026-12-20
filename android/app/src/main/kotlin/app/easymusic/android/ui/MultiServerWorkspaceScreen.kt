package app.easymusic.android.ui

import AssetTrack

import android.provider.Settings
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.downloads.DownloadCoordinator
import app.easymusic.android.downloads.DownloadEntry
import app.easymusic.android.downloads.DownloadStatus
import app.easymusic.android.library.PersonalLibrary
import app.easymusic.android.partition.PartitionUsageSummary
import app.easymusic.android.partition.ServerStorageSummary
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class WorkspaceTab(
    val label: Int,
    val outlineIcon: Int,
    val filledIcon: Int,
) {
    HOME(R.string.nav_home, R.drawable.home_light, R.drawable.home_materialicons),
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
 * - 底部导航提供「首页」「曲库」与「我的」，常驻悬浮迷你播放条位于导航栏上方；
 * - 「曲库」承载多词检索、分类分页浏览、过期游标重读、本机搜索历史隔离与点击播放；
 * - 「我的」承载顶部账号卡、多后台切换、本机三类音质偏好、会话管理与精准数据清理。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun MultiServerWorkspaceScreen(
    prober: ServerProber,
    coordinator: SessionCoordinator,
    catalogBrowser: CatalogBrowser,
    playbackController: PlaybackController,
    downloadCoordinator: DownloadCoordinator,
    personalLibrary: PersonalLibrary,
    playEvents: PlayEventCoordinator,
    cleanupIncomplete: Boolean,
    onRequestHistorySync: () -> Unit,
    themePreference: ThemePreference,
    onThemeChange: (ThemePreference) -> Unit,
    snapshot: ActiveSessionSnapshot,
    onSnapshotChange: (ActiveSessionSnapshot) -> Unit,
    onAddServer: (prefillAddress: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = snapshot.activeServer ?: return
    val scope = rememberCoroutineScope()
    val queueDispatcher = remember(playbackController) { Dispatchers.IO.limitedParallelism(1) }

    var currentTab by rememberSaveable { mutableStateOf(WorkspaceTab.HOME) }
    var feedbackMessage by remember(snapshot.epoch) { mutableStateOf<String?>(null) }
    val queueFeedback = remember(snapshot.epoch) { SnackbarHostState() }

    val catalogStateHolder = key(snapshot.epoch, active.instanceId, active.account.userId) {
        rememberSaveableStateHolder()
    }

    // 在界面协程中读取最新状态，避免后台回调跨线程写入或迟到覆盖。
    var playbackState by remember(playbackController) { mutableStateOf(playbackController.currentState()) }
    var showNowPlayingDialog by remember(snapshot.epoch) { mutableStateOf(false) }
    var showQueueSheet by remember(snapshot.epoch) { mutableStateOf(false) }
    var showLyricsDialog by remember(snapshot.epoch) { mutableStateOf(false) }
    val lyricOffsets = remember(snapshot.epoch, active.partitionKey) { mutableStateMapOf<String, Long>() }
    var showDownloads by remember(snapshot.epoch) { mutableStateOf(false) }
    var showFavorites by remember(snapshot.epoch) { mutableStateOf(false) }
    var showPlaylists by remember(snapshot.epoch) { mutableStateOf(false) }
    var showPlayHistory by remember(snapshot.epoch) { mutableStateOf(false) }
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
    val completeIds = remember(observedDownloads) {
        observedDownloads.filter { it.status == DownloadStatus.COMPLETED }.map { it.track.trackId }.toSet()
    }
    val runDownloadAction: (DownloadCoordinator.() -> Boolean) -> Unit = { operation ->
        scope.launch {
            val succeeded = withContext(queueDispatcher) {
                if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) false
                else downloadCoordinator.operation()
            }
            if (!succeeded && coordinator.isCurrent(snapshot.epoch, active.partitionKey)) {
                feedbackMessage = "操作无法完成，请检查当前账号和任务状态"
            }
        }
    }
    val onLatestSnapshotChange by rememberUpdatedState(onSnapshotChange)

    DisposableEffect(playbackController) {
        var observing = true
        val listener: (PlaybackState) -> Unit = {
            scope.launch {
                if (!observing) return@launch
                val next = playbackController.currentState()
                val wasReauthRequired = playbackState.reauthRequired
                playbackState = next
                if (next.track == null) {
                    showNowPlayingDialog = false
                    showLyricsDialog = false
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

    Surface(
        modifier = modifier.fillMaxSize(),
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
                                modifier = Modifier.weight(1f),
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
                    WorkspaceTab.HOME -> HomeScreen(
                        playback = currentPlayback,
                        onResume = {
                            val state = currentPlayback
                            if (state != null) submitQueueAction { resume(expectedSeq = state.playbackSeq) }
                        },
                        onOpenDownloads = { showDownloads = true },
                        onOpenLibrary = { currentTab = WorkspaceTab.LIBRARY },
                        downloadsAvailable = localData,
                        serverName = active.address.displayUrl,
                        accountLabel = active.account.displayName,
                        canResume = canDownload || currentPlayback?.queue?.currentItem?.trackId in completeIds,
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
                            onFavoriteTrack = if (canDownload && active.favorites) {
                                { track ->
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            personalLibrary.setFavorite(snapshot.epoch, active, track.id, true)
                                        }
                                        if (!coordinator.isCurrent(snapshot.epoch, active.partitionKey)) return@launch
                                        feedbackMessage = when (result) {
                                            is ScopedCallResult.Success -> "已加入收藏"
                                            is ScopedCallResult.Failure -> result.error.detail
                                            ScopedCallResult.StaleDiscarded -> null
                                        }
                                    }
                                }
                            } else null,
                            onAddToPlaylist = if (canDownload && active.playlists) {
                                { track ->
                                    playlistTrack = PlaybackTrack.fromMemberTrack(track)
                                    showPlaylists = true
                                }
                            } else null,
                            onSwitchToAccountTab = { currentTab = WorkspaceTab.MINE },
                        )
                    }
                    WorkspaceTab.MINE -> {
                        // 顶部当前账号与后台卡片（复用公共组件，遵循 M0-H 右侧同位置按钮规则）
                        val healthLabel = when (active.health) {
                            SessionHealth.ACTIVE -> "会话正常"
                            SessionHealth.REAUTH_REQUIRED -> "会话待重新验证（离线下载可用）"
                            SessionHealth.SIGNED_OUT -> "已退出登录（本机数据已锁定）"
                            SessionHealth.LOCKED -> "会话已撤销或禁用（本机数据已锁定）"
                        }
                        EasyMusicAccountCard(
                            displayName = active.account.displayName,
                            subtitle = "@${active.account.username} · ${active.address.displayUrl}",
                            statusText = "实例 ${active.instanceId.take(12)} · $healthLabel",
                            isSignedIn = active.health == SessionHealth.ACTIVE,
                            onLogoutClick = { showLogoutDialog = true },
                            onSignInClick = { reloginMode = ReloginMode.RELOGIN },
                        )
                        if (localData) {
                            OutlinedButton(
                                onClick = { showDownloads = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("下载") }
                            OutlinedButton(onClick = { showPlayHistory = true }) { Text("播放历史") }
                        }
                        if (canDownload && active.favorites) {
                            OutlinedButton(onClick = { showFavorites = true }) { Text("收藏") }
                        }
                        if (canDownload && active.playlists) {
                            OutlinedButton(onClick = { playlistTrack = null; showPlaylists = true }) { Text("歌单") }
                        }
                        ThemePreferenceSection(themePreference, onThemeChange)

                        Spacer(Modifier.height(14.dp))

                        // 后台切换列表 + 添加后台入口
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
                                onClick = { onAddServer("") },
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

                        // 本机音质偏好（Wi-Fi / 蜂窝 / 下载独立保存）
                        QualityPreferencesCard(
                            preferences = playbackState.preferences,
                            currentRoute = playbackState.networkRoute,
                            serverSupportsTranscode = active.transcode,
                            onUpdatePreferences = { nextPrefs ->
                                playbackController.updateQualityPreferences(nextPrefs)
                            },
                        )

                        Spacer(Modifier.height(14.dp))

                        // 后台与会话管理区
                        ServerManagementPanel(
                            active = active,
                            onUpdateAddress = { showUpdateAddressDialog = true },
                            onSwitchAccount = { reloginMode = ReloginMode.SWITCH },
                            onManageSessions = { showSessionsDialog = true },
                            onChangePassword = { showChangePasswordDialog = true },
                            onRemoveAccountData = {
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

                        Spacer(Modifier.height(14.dp))

                        // 锁定态 / 待重登态提示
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
                                        text = "已停止播放、下载与同步并清除本机凭据。重新登录原账号（@${active.account.username}）即可解锁恢复本机数据，或换号登录其他个人账号。",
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

            // 底部一体化托盘：悬浮迷你播放条 + M0-H 三栏图标导航（145 ms 填充/描边与文字过渡）
            val currentTrackCover = currentPlayback?.track?.trackId?.let { trackId ->
                observedDownloads.firstOrNull {
                    it.track.trackId == trackId && it.status == DownloadStatus.COMPLETED
                }?.coverFile
            }
            val context = LocalContext.current
            val reduceMotion = remember(context) {
                runCatching {
                    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
                }.getOrDefault(false)
            }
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
                    if (currentPlayback?.track != null) {
                        MiniPlayerBar(
                            state = currentPlayback,
                            onExpand = { showNowPlayingDialog = true },
                            onTogglePlayPause = toggleCurrentPlayback,
                            onOpenQueue = { showQueueSheet = true },
                            onRetry = retryPlayback,
                            coverFile = currentTrackCover,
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
                                    .selectable(
                                        selected = selected,
                                        interactionSource = interactionSource,
                                        indication = null,
                                        role = Role.Tab,
                                    ) { currentTab = tab }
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
                                            rotationZ = if (tab == WorkspaceTab.LIBRARY) 45f * k else 0f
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

    if (showDownloads && localData) {
        DownloadsSheet(
            entries = observedDownloads,
            canDownload = canDownload,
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
                runDownloadAction { start(snapshot.epoch, active, entry.track, entry.quality) }
            },
            onCancel = { entry ->
                runDownloadAction { cancel(snapshot.epoch, active, entry.track.trackId) }
            },
            onRemove = { entry ->
                runDownloadAction {
                    val trackId = entry.track.trackId
                    val player = playbackController.currentState()
                    if (player.partitionKey == active.partitionKey && player.isLocal && player.track?.trackId == trackId) {
                        playbackController.stop(expectedSeq = player.playbackSeq)
                    }
                    remove(snapshot.epoch, active, trackId)
                }
            },
            onClearCache = { runDownloadAction { clearPlaybackCache(snapshot.epoch, active) } },
            onDismiss = { showDownloads = false },
        )
    }
    if (showPlaylists && canDownload && active.playlists) {
        PlaylistsSheet(
            personalLibrary, snapshot.epoch, active, playlistTrack,
            currentPlayback?.queue?.items.orEmpty().map { PlaybackTrack(it.trackId, it.title, it.artist) },
            playAsset,
        ) { showPlaylists = false }
    }
    if (showFavorites && canDownload && active.favorites) {
        FavoritesSheet(
            load = { cursor -> withContext(Dispatchers.IO) { personalLibrary.favorites(snapshot.epoch, active, cursor) } },
            remove = { trackId -> withContext(Dispatchers.IO) { personalLibrary.setFavorite(snapshot.epoch, active, trackId, false) } },
            onPlay = playAsset,
            onDismiss = { showFavorites = false },
        )
    }
    if (showPlayHistory && localData) {
        PlayHistorySheet(playEvents, catalogBrowser, snapshot.epoch, active, canDownload, onRequestHistorySync) {
            showPlayHistory = false
        }
    }
    downloadTrack?.let { track ->
        if (canDownload) {
            DownloadQualityDialog(
                track = track,
                preferred = playbackState.preferences.download,
                supportsTranscode = active.transcode,
                onChoose = { quality ->
                    downloadTrack = null
                    runDownloadAction { start(snapshot.epoch, active, track, quality) }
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
    if (showLyricsDialog && currentPlayback?.track != null && pendingFallback == null) {
        val trackId = currentPlayback.track.trackId
        PlaybackLyricsDialog(
            playback = currentPlayback,
            epoch = snapshot.epoch,
            profile = active,
            catalogBrowser = catalogBrowser,
            useSavedLyrics = currentPlayback.isLocal || !canDownload,
            savedLyrics = observedDownloads.firstOrNull { it.track.trackId == trackId && it.status == DownloadStatus.COMPLETED }?.lyrics,
            offsetMs = lyricOffsets[trackId] ?: 0L,
            isCurrent = {
                val latest = playbackController.currentState()
                coordinator.isCurrent(snapshot.epoch, active.partitionKey) &&
                    latest.partitionKey == active.partitionKey && latest.playbackSeq == currentPlayback.playbackSeq &&
                    latest.track?.trackId == trackId
            },
            onSessionChanged = { onSnapshotChange(coordinator.currentSnapshot()) },
            onOffsetChange = { lyricOffsets[trackId] = it },
            onSeek = { position ->
                submitQueueAction { seekTo(position, expectedSeq = currentPlayback.playbackSeq) }
            },
            onTogglePlayback = toggleCurrentPlayback,
            onRetryPlayback = retryPlayback,
            onDismiss = { showLyricsDialog = false },
        )
    }
    if (showNowPlayingDialog && !showQueueSheet && !showLyricsDialog && currentPlayback?.track != null && pendingFallback == null) {
        NowPlayingDialog(
            state = currentPlayback,
            serverSupportsTranscode = active.transcode && !currentPlayback.isLocal,
            onDismiss = { showNowPlayingDialog = false },
            onTogglePlayPause = toggleCurrentPlayback,
            onSeekTo = { posMs ->
                submitQueueAction {
                    seekTo(posMs, expectedSeq = currentPlayback.playbackSeq)
                }
            },
            onPrevious = { submitQueueAction { skipPrevious(targetEpoch = snapshot.epoch) } },
            onNext = { submitQueueAction { skipNext(targetEpoch = snapshot.epoch) } },
            onOpenQueue = { showQueueSheet = true },
            onOpenLyrics = { showLyricsDialog = true },
            onRetry = retryPlayback,
            onStop = {
                submitQueueAction {
                    stop(expectedSeq = currentPlayback.playbackSeq)
                }
                showNowPlayingDialog = false
            },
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

    // 重新登录 / 换号登录弹窗
    val mode = reloginMode
    if (mode != null) {
        val isSwitch = mode == ReloginMode.SWITCH
        ReloginOrSwitchAccountDialog(
            profile = active,
            prober = prober,
            coordinator = coordinator,
            prefillUsername = if (isSwitch) "" else active.account.username,
            title = if (isSwitch) "换号登录" else "登录服务器",
            subtitle = if (isSwitch) {
                "使用同一后台的其他个人账号登录。原账号（@${active.account.username}）凭据将清除并锁定隔离，不删除原账号数据。"
            } else {
                "重新登录原账号（@${active.account.username}）可恢复原分区本机数据；输入其他账号则按换号隔离。"
            },
            onDismiss = { reloginMode = null },
            onSuccess = { nextSnapshot, notice ->
                reloginMode = null
                feedbackMessage = notice
                onSnapshotChange(nextSnapshot)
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
                        "后台记录已移除，但部分本地数据目录清理未完全成功"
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
