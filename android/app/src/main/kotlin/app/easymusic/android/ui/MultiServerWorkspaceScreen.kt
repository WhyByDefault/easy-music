package app.easymusic.android.ui

import MemberTrack
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.partition.PartitionUsageSummary
import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.partition.ServerStorageSummary
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionHealth
import app.easymusic.android.ui.components.EasyMusicPrimaryButton
import app.easymusic.android.ui.components.EasyMusicTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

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
 * 多后台主工作区与后台/会话管理：
 * - 顶部账号卡遵循 M0-H 基线：集中展示账号与服务器地址，右侧登录后为描边「退出登录」、未登录/锁定为强调「登录服务器」；
 * - 支持多后台切换、改址核验（同实例保留分区重登、不同实例引导独立添加）、换号登录、设备会话查看与撤销、修改本人密码；
 * - 移除账号本机数据与删除后台均先展示下载占用与未同步待办并二次确认，严格限定本地清除范围。
 */
@Composable
fun MultiServerWorkspaceScreen(
    prober: ServerProber,
    coordinator: SessionCoordinator,
    snapshot: ActiveSessionSnapshot,
    onSnapshotChange: (ActiveSessionSnapshot) -> Unit,
    onAddServer: (prefillAddress: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = snapshot.activeServer ?: return
    val scope = rememberCoroutineScope()

    var tracks by remember { mutableStateOf<List<MemberTrack>>(emptyList()) }
    var isLoadingTracks by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable(active.instanceId, active.account.userId) { mutableStateOf("") }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var requestSeq by remember { mutableLongStateOf(0L) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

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

    fun triggerLoadTracks(targetEpoch: Long, targetProfile: SavedServerProfile) {
        activeJob?.cancel()
        if (!targetProfile.health.allowsProtectedNetwork) {
            tracks = emptyList()
            loadError = null
            isLoadingTracks = false
            return
        }
        val seq = requestSeq + 1L
        requestSeq = seq
        tracks = emptyList()
        loadError = null
        isLoadingTracks = true
        activeJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                coordinator.loadTracks(targetEpoch, targetProfile)
            }
            if (requestSeq != seq || !coordinator.isCurrent(targetEpoch, targetProfile.partitionKey)) {
                return@launch
            }
            isLoadingTracks = false
            when (result) {
                is ScopedCallResult.Success -> {
                    tracks = result.value.items
                    loadError = null
                }
                is ScopedCallResult.Failure -> {
                    loadError = result.error.detail
                    if (result.reauthRequired) {
                        onSnapshotChange(coordinator.currentSnapshot())
                    }
                }
                is ScopedCallResult.StaleDiscarded -> Unit
            }
        }
    }

    fun triggerSearch(rawQuery: String) {
        if (!active.health.allowsProtectedNetwork) {
            feedbackMessage = "当前会话未激活，请先登录服务器"
            return
        }
        val trimmed = rawQuery.trim()
        val currentEpoch = snapshot.epoch
        val currentProfile = active
        if (trimmed.isEmpty()) {
            triggerLoadTracks(currentEpoch, currentProfile)
            return
        }
        activeJob?.cancel()
        val seq = requestSeq + 1L
        requestSeq = seq
        isLoadingTracks = true
        loadError = null
        activeJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                coordinator.searchTracks(currentEpoch, currentProfile, trimmed)
            }
            if (requestSeq != seq || !coordinator.isCurrent(currentEpoch, currentProfile.partitionKey)) {
                return@launch
            }
            isLoadingTracks = false
            when (result) {
                is ScopedCallResult.Success -> {
                    tracks = result.value.items
                    loadError = null
                    onSnapshotChange(coordinator.currentSnapshot())
                }
                is ScopedCallResult.Failure -> {
                    loadError = result.error.detail
                    if (result.reauthRequired) {
                        onSnapshotChange(coordinator.currentSnapshot())
                    }
                }
                is ScopedCallResult.StaleDiscarded -> Unit
            }
        }
    }

    // 切换后台、登录状态或 epoch 变化时，清空旧视图态并按权限决定是否拉取当前分区曲库
    LaunchedEffect(snapshot.epoch, active.instanceId, active.account.userId, active.health) {
        searchQuery = ""
        triggerLoadTracks(snapshot.epoch, active)
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            // 顶部当前账号与后台卡片（遵循 M0-H：右侧同位置登录后描边「退出登录」，退出/失效后主色「登录服务器」）
            CurrentAccountCard(
                active = active,
                onLogoutClick = { showLogoutDialog = true },
                onSignInClick = { reloginMode = ReloginMode.RELOGIN },
            )

            val notice = feedbackMessage
            if (!notice.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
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
            }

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
                                activeJob?.cancel()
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

            Spacer(Modifier.height(16.dp))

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
                return@Column
            }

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
                Spacer(Modifier.height(16.dp))
            }

            // 当前分区隔离搜索
            if (active.health.allowsProtectedNetwork) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EasyMusicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = "搜索当前后台曲库",
                        placeholder = "输入歌名或关键词",
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { triggerSearch(searchQuery) }),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { triggerSearch(searchQuery) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("搜索")
                    }
                }
            }

            if (snapshot.searchHistory.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "本机搜索历史（仅当前账号）",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = { onSnapshotChange(coordinator.clearActiveSearchHistory()) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("清空")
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
                                searchQuery = term
                                triggerSearch(term)
                            },
                            enabled = active.health.allowsProtectedNetwork,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Text(term)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // 当前分区队列摘要
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "当前分区队列（${snapshot.queue.items.size} 首）",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    val queueSummary = if (snapshot.queue.items.isEmpty()) {
                        "暂无队列曲目，可从下方当前后台曲库加入"
                    } else {
                        snapshot.queue.items.joinToString(" · ") { "${it.title} (${it.trackId})" }
                    }
                    Text(
                        text = queueSummary,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!active.health.allowsProtectedNetwork) {
                return@Column
            }

            Spacer(Modifier.height(16.dp))

            // 当前后台曲目列表
            Text(
                text = "当前后台曲库",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))

            when {
                isLoadingTracks -> {
                    Text(
                        text = "正在加载当前后台曲库…",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                loadError != null -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = loadError.orEmpty(),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "离线或后台不可达时无法即时获知账号是否被禁用，可稍后重试或手动切换其他后台。",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                            )
                            Spacer(Modifier.height(10.dp))
                            EasyMusicPrimaryButton(
                                text = "重试加载",
                                onClick = { triggerLoadTracks(snapshot.epoch, active) },
                            )
                        }
                    }
                }
                tracks.isEmpty() -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Text(
                            text = "当前后台暂无匹配曲目",
                            modifier = Modifier.padding(16.dp),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (track in tracks) {
                            val title = track.metadata.title.value
                            val artist = track.metadata.artists?.value?.joinToString(" / ").orEmpty().ifBlank { "未知艺人" }
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = title,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = "$artist · ID: ${track.id}",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            val item = QueueItem(
                                                itemId = UUID.randomUUID().toString(),
                                                trackId = track.id,
                                                title = title,
                                                artist = artist,
                                            )
                                            val nextQueue = QueueSnapshot(
                                                items = snapshot.queue.items + item,
                                                currentIndex = if (snapshot.queue.currentIndex < 0) 0 else snapshot.queue.currentIndex,
                                            )
                                            onSnapshotChange(coordinator.saveActiveQueue(nextQueue))
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text("加入队列")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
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
                activeJob?.cancel()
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
                activeJob?.cancel()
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
                activeJob?.cancel()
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
private fun CurrentAccountCard(
    active: SavedServerProfile,
    onLogoutClick: () -> Unit,
    onSignInClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = active.account.displayName,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "@${active.account.username} · ${active.address.displayUrl}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 遵循 android/DESIGN.md：顶部账号卡右侧同一位置，登录后使用描边「退出登录」，退出/失效后使用主色「登录服务器」。
                if (active.health == SessionHealth.ACTIVE) {
                    OutlinedButton(
                        onClick = onLogoutClick,
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.primary,
                        ),
                    ) {
                        Text("退出登录")
                    }
                } else {
                    Button(
                        onClick = onSignInClick,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("登录服务器")
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            val healthLabel = when (active.health) {
                SessionHealth.ACTIVE -> "会话正常"
                SessionHealth.REAUTH_REQUIRED -> "会话待重新验证（离线下载可用）"
                SessionHealth.SIGNED_OUT -> "已退出登录（本机数据已锁定）"
                SessionHealth.LOCKED -> "会话已撤销或禁用（本机数据已锁定）"
            }
            Text(
                text = "实例 ${active.instanceId.take(12)} · $healthLabel",
                fontSize = 12.sp,
                color = if (active.health == SessionHealth.ACTIVE) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }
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
