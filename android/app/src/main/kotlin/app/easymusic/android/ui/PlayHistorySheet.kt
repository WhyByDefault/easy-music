package app.easymusic.android.ui

import PlayEventRecord
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.partition.PlayEventStatus
import app.easymusic.android.playhistory.PlayEventCoordinator
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class HistoryRow(val record: PlayEventRecord, val title: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayHistorySheet(
    playEvents: PlayEventCoordinator,
    catalog: CatalogBrowser,
    epoch: Long,
    profile: SavedServerProfile,
    online: Boolean,
    onRequestSync: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf(emptyList<HistoryRow>()) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(0) }
    var syncing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }

    fun load(next: String?) {
        if (!online || loading) return
        loading = true
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { playEvents.loadHistory(epoch, profile, limit = 20, cursor = next) }
                when (page) {
                    is ScopedCallResult.Success -> {
                        val titles = withContext(Dispatchers.IO) {
                            page.value.items.map { it.trackId }.distinct().associateWith { trackId ->
                                (catalog.loadTrackDetail(epoch, profile, trackId) as? ScopedCallResult.Success)
                                    ?.value?.metadata?.title?.value.orEmpty()
                            }
                        }
                        val incoming = page.value.items.map { HistoryRow(it, titles[it.trackId].orEmpty()) }
                        rows = if (next == null) incoming else (rows + incoming).distinctBy { it.record.eventId }
                        cursor = page.value.nextCursor
                        error = null
                    }
                    is ScopedCallResult.Failure -> error = page.error.detail
                    ScopedCallResult.StaleDiscarded -> Unit
                }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(playEvents, epoch, profile.partitionKey, online) {
        val changes = Channel<Unit>(Channel.CONFLATED)
        val listener: () -> Unit = { changes.trySend(Unit) }
        playEvents.addListener(listener)
        changes.trySend(Unit)
        if (online) load(null)
        try {
            for (change in changes) {
                val entries = withContext(Dispatchers.IO) { playEvents.entries(epoch, profile) }
                val wasSyncing = syncing
                syncing = playEvents.isSyncing(epoch, profile)
                pending = entries.count { it.status == PlayEventStatus.PENDING }
                failed = entries.count { it.status == PlayEventStatus.FAILED }
                if (wasSyncing && !syncing) load(null)
            }
        } finally {
            playEvents.removeListener(listener)
            changes.close()
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.85f).padding(horizontal = 16.dp)) {
            item {
                Text("播放历史", style = MaterialTheme.typography.titleLarge)
                Text("待同步 $pending 条 · 已拒绝 $failed 条")
                TextButton(enabled = online && !syncing && pending > 0, onClick = onRequestSync) {
                    Text(if (syncing) "正在同步…" else "同步待报记录")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!online) Text("连网后可回读服务端历史")
            }
            items(rows, key = { it.record.eventId }) { row ->
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text(row.title.ifBlank { "曲目暂不可用" })
                    Text(row.record.playedAt, style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                if (online && rows.isEmpty() && !loading && error == null) Text("暂无有效播放历史")
                if (loading) Text("正在读取…")
                cursor?.let { next -> TextButton(enabled = !loading, onClick = { load(next) }) { Text("加载更多") } }
                if (error != null) TextButton(enabled = !loading, onClick = { load(null) }) { Text("重试读取") }
                TextButton(onClick = onDismiss) { Text("收起") }
            }
        }
    }
}
