package app.easymusic.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.easymusic.android.partition.QueueRepeatMode
import app.easymusic.android.playback.PlaybackController
import app.easymusic.android.playback.PlaybackState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackQueueSheet(
    state: PlaybackState,
    epoch: Long,
    submit: (PlaybackController.() -> Unit) -> Unit,
    onDismiss: () -> Unit,
    offlineTrackIds: Set<String>? = null,
) {
    val queue = state.queue
    val current = queue.currentItem
    val timer = state.sleepTimer
    val timerLabel = when {
        timer == null -> "睡眠定时"
        timer.minutes == null -> "定时：播完当前"
        else -> "定时：${timer.minutes} 分钟"
    }
    var confirmClear by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.86f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "播放队列 · ${queue.items.size} 首",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("收起") }
                }
                if (current != null) {
                    Text(
                        text = "当前 · ${current.title}  ${formatDurationMs(state.positionMs)}",
                        modifier = Modifier.padding(top = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = queue.shuffle,
                        enabled = queue.items.isNotEmpty(),
                        onClick = { submit { setShuffle(!queue.shuffle, targetEpoch = epoch) } },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text("随机播放") },
                    )
                    QueueOptionsButton(
                        label = queue.repeatMode.displayLabel,
                        enabled = queue.items.isNotEmpty(),
                    ) { dismiss ->
                        for (mode in QueueRepeatMode.entries) {
                            PlaybackMenuAction(
                                label = mode.displayLabel,
                                dismiss = dismiss,
                                onSelect = { submit { setRepeatMode(mode, targetEpoch = epoch) } },
                                enabled = mode != queue.repeatMode,
                            )
                        }
                    }
                }
                QueueOptionsButton(label = timerLabel, enabled = current != null || timer != null) { dismiss ->
                    for (minutes in listOf(15, 30, 60)) {
                        PlaybackMenuAction("$minutes 分钟", dismiss, { submit { setSleepTimer(minutes, targetEpoch = epoch) } })
                    }
                    PlaybackMenuAction("播完当前", dismiss, { submit { stopAfterCurrentTrack(targetEpoch = epoch) } })
                    PlaybackMenuAction(
                        label = "关闭定时",
                        dismiss = dismiss,
                        onSelect = { submit { setSleepTimer(null, targetEpoch = epoch) } },
                        enabled = timer != null,
                    )
                }

                if (queue.items.isEmpty()) {
                    Text(
                        text = "队列为空，可从曲库播放或加入曲目",
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row {
                        TextButton(
                            onClick = { submit { undoQueueMove(targetEpoch = epoch) } },
                            enabled = state.canUndoQueueMove,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("撤销移动") }
                        TextButton(
                            onClick = { confirmClear = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("清空队列") }
                    }
                    HorizontalDivider()
                }
            }

            itemsIndexed(queue.items, key = { _, item -> item.itemId }) { index, item ->
                val selected = item.itemId == current?.itemId
                val titleColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable(onClickLabel = "播放队列第 ${index + 1} 项") {
                                submit { playQueueItem(item.itemId, targetEpoch = epoch) }
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        Text(item.title, color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = buildString {
                                if (selected) append("当前队列项 · ")
                                append(item.artist)
                                if (offlineTrackIds != null && item.trackId !in offlineTrackIds) append(" · 离线不可播")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PlaybackItemMenu(label = "队列第 ${index + 1} 项，${item.title}，更多操作") { dismiss ->
                        PlaybackMenuAction(
                            label = "上移",
                            dismiss = dismiss,
                            onSelect = { submit { moveQueueItem(item.itemId, index - 1, targetEpoch = epoch) } },
                            enabled = index > 0,
                        )
                        PlaybackMenuAction(
                            label = "下移",
                            dismiss = dismiss,
                            onSelect = { submit { moveQueueItem(item.itemId, index + 1, targetEpoch = epoch) } },
                            enabled = index < queue.items.lastIndex,
                        )
                        PlaybackMenuAction("移出队列", dismiss, { submit { removeQueueItem(item.itemId, targetEpoch = epoch) } })
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空播放队列？") },
            text = { Text("当前播放将停止。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    submit { clearQueue(targetEpoch = epoch) }
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
internal fun PlaybackItemMenu(
    label: String,
    content: @Composable (dismiss: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        ) {
            Text("⋮", modifier = Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            content { expanded = false }
        }
    }
}

@Composable
internal fun PlaybackMenuAction(
    label: String,
    dismiss: () -> Unit,
    onSelect: () -> Unit,
    enabled: Boolean = true,
) {
    DropdownMenuItem(
        text = { Text(label) },
        enabled = enabled,
        onClick = {
            dismiss()
            onSelect()
        },
    )
}

@Composable
private fun QueueOptionsButton(
    label: String,
    enabled: Boolean,
    content: @Composable (dismiss: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(label) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            content { expanded = false }
        }
    }
}

private val QueueRepeatMode.displayLabel: String
    get() = when (this) {
        QueueRepeatMode.OFF -> "关闭循环"
        QueueRepeatMode.ALL -> "列表循环"
        QueueRepeatMode.ONE -> "单曲循环"
    }
