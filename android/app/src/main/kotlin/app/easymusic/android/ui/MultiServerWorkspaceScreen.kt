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
import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueSnapshot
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

/**
 * 多后台已登录主工作区：
 * - 始终醒目展示当前服务器地址与当前登录个人账号；
 * - 支持一键在已登录的多个后台之间切换或添加新后台；
 * - 切换时取消旧任务并按 epoch/partition 隔离曲目、队列与搜索历史。
 */
@Composable
fun MultiServerWorkspaceScreen(
    coordinator: SessionCoordinator,
    snapshot: ActiveSessionSnapshot,
    onSnapshotChange: (ActiveSessionSnapshot) -> Unit,
    onAddServer: () -> Unit,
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

    fun triggerLoadTracks(targetEpoch: Long, targetProfile: SavedServerProfile) {
        activeJob?.cancel()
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

    // 切换后台或 epoch 变化时，清空旧视图态并拉取当前分区真实曲库
    LaunchedEffect(snapshot.epoch, active.instanceId, active.account.userId) {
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
            // 顶部当前账号与后台卡片
            CurrentAccountCard(
                active = active,
                onAddServer = onAddServer,
            )

            Spacer(Modifier.height(14.dp))

            // 后台切换列表
            Text(
                text = "已登录后台（${snapshot.servers.size}）",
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

            Spacer(Modifier.height(16.dp))

            // 当前分区隔离搜索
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
                                text = if (active.health != SessionHealth.ACTIVE) {
                                    "当前会话已失效，受保护联网操作已停止，请重新登录以恢复同步。"
                                } else {
                                    "离线或后台不可达时无法即时获知账号是否被禁用，可稍后重试或手动切换其他后台。"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                            )
                            Spacer(Modifier.height(10.dp))
                            if (active.health != SessionHealth.ACTIVE) {
                                EasyMusicPrimaryButton(
                                    text = "重新登录",
                                    onClick = onAddServer,
                                )
                            } else {
                                EasyMusicPrimaryButton(
                                    text = "重试加载",
                                    onClick = { triggerLoadTracks(snapshot.epoch, active) },
                                )
                            }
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
}

@Composable
private fun CurrentAccountCard(
    active: SavedServerProfile,
    onAddServer: () -> Unit,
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
                OutlinedButton(
                    onClick = onAddServer,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                ) {
                    Text("添加后台")
                }
            }
            Spacer(Modifier.height(8.dp))
            val healthLabel = when (active.health) {
                SessionHealth.ACTIVE -> "会话正常"
                SessionHealth.REAUTH_REQUIRED -> "会话已过期，请重新登录"
                SessionHealth.LOCKED -> "会话已撤销或禁用"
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
