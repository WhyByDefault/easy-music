package app.easymusic.android.ui

import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import app.easymusic.android.R
import androidx.compose.ui.res.stringResource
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.platform.LocalContext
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
    val context = LocalContext.current
    val itemIds = queue.items.map { it.itemId }
    var previousIds by remember { mutableStateOf(itemIds) }
    var queueNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(itemIds) {
        if (itemIds != previousIds) {
            queueNotice = if (itemIds.size == previousIds.size) {
                val changedIndex = itemIds.indices.first { itemIds[it] != previousIds[it] }
                context.getString(R.string.a11y_queue_position_changed, changedIndex + 1, queue.items[changedIndex].title)
            } else {
                context.getString(R.string.a11y_queue_count_changed, itemIds.size)
            }
            previousIds = itemIds
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        queueNotice?.let {
            Text(it, modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite })
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.86f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.a11y_queue_heading, queue.items.size),
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.a11y_close)) }
                }
                if (current != null) {
                    val currentTitle = stringResource(R.string.a11y_queue_now, current.title)
                    Text(
                        text = "$currentTitle  ${formatDurationMs(state.positionMs)}",
                        modifier = Modifier.padding(top = 4.dp).clearAndSetSemantics { contentDescription = currentTitle },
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
                        label = { Text(stringResource(R.string.a11y_shuffle)) },
                    )
                    QueueOptionsButton(
                        label = queue.repeatMode.displayLabel(),
                        enabled = queue.items.isNotEmpty(),
                    ) { dismiss ->
                        for (mode in QueueRepeatMode.entries) {
                            PlaybackMenuAction(
                                label = mode.displayLabel(),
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
                        text = stringResource(R.string.a11y_queue_empty),
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row {
                        TextButton(
                            onClick = { submit { undoQueueMove(targetEpoch = epoch) } },
                            enabled = state.canUndoQueueMove,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.a11y_queue_undo)) }
                        TextButton(
                            onClick = { confirmClear = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.a11y_clear_queue)) }
                    }
                    HorizontalDivider()
                }
            }

            itemsIndexed(queue.items, key = { _, item -> item.itemId }) { index, item ->
                val selected = item.itemId == current?.itemId
                val itemLabel = stringResource(R.string.a11y_queue_item, index + 1, item.title)
                val currentLabel = stringResource(R.string.a11y_queue_current)
                val offlineLabel = stringResource(R.string.a11y_queue_offline)
                val titleColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = itemLabel
                                if (selected) stateDescription = currentLabel
                            }
                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.a11y_queue_play, index + 1)) {
                                submit { playQueueItem(item.itemId, targetEpoch = epoch) }
                            }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        Text(item.title, modifier = Modifier.clearAndSetSemantics {}, color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = buildString {
                                if (selected) append("$currentLabel · ")
                                append(item.artist)
                                if (offlineTrackIds != null && item.trackId !in offlineTrackIds) append(" · $offlineLabel")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PlaybackItemMenu(label = stringResource(R.string.a11y_queue_more, index + 1, item.title)) { dismiss ->
                        PlaybackMenuAction(
                            label = stringResource(R.string.a11y_queue_move_up_item, itemLabel),
                            dismiss = dismiss,
                            onSelect = { submit { moveQueueItem(item.itemId, index - 1, targetEpoch = epoch) } },
                            enabled = index > 0,
                        )
                        PlaybackMenuAction(
                            label = stringResource(R.string.a11y_queue_move_down_item, itemLabel),
                            dismiss = dismiss,
                            onSelect = { submit { moveQueueItem(item.itemId, index + 1, targetEpoch = epoch) } },
                            enabled = index < queue.items.lastIndex,
                        )
                        PlaybackMenuAction(stringResource(R.string.a11y_queue_remove_item, itemLabel), dismiss, { submit { removeQueueItem(item.itemId, targetEpoch = epoch) } })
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

@Composable
private fun QueueRepeatMode.displayLabel(): String = stringResource(when (this) {
    QueueRepeatMode.OFF -> R.string.a11y_repeat_off
    QueueRepeatMode.ALL -> R.string.a11y_repeat_all
    QueueRepeatMode.ONE -> R.string.a11y_repeat_one
})
