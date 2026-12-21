package app.easymusic.android.ui

import app.easymusic.android.R
import PlayEventRecord
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.partition.PlayEventStatus
import app.easymusic.android.playhistory.PlayEventCoordinator
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.ui.components.EasyMusicTrackRow
import app.easymusic.android.ui.components.rememberTrackCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private data class HistoryRow(
    val record: PlayEventRecord,
    val title: String,
    val artist: String,
    val coverId: String?,
)

private val historyTimeFmt = DateTimeFormatter.ofPattern("HH:mm")
private val historyDateTimeFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private val historyYearDateTimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private fun formatPlayedAt(raw: String): String {
    val instant = runCatching { Instant.parse(raw) }.getOrNull() ?: return raw
    val zone = ZoneId.systemDefault()
    val local = instant.atZone(zone)
    val today = LocalDate.now(zone)
    val date = local.toLocalDate()
    return when {
        date == today -> "今天 ${local.format(historyTimeFmt)}"
        date == today.minusDays(1) -> "昨天 ${local.format(historyTimeFmt)}"
        date.year == today.year -> local.format(historyDateTimeFmt)
        else -> local.format(historyYearDateTimeFmt)
    }
}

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
    downloadedTrackIds: Set<String> = emptySet(),
    onGoToLibrary: (() -> Unit)? = null,
) {
    val context = LocalContext.current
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
                        val details = withContext(Dispatchers.IO) {
                            page.value.items.map { it.trackId }.distinct().associateWith { trackId ->
                                (catalog.loadTrackDetail(epoch, profile, trackId) as? ScopedCallResult.Success)?.value
                            }
                        }
                        val incoming = page.value.items.map { record ->
                            val track = details[record.trackId]
                            HistoryRow(
                                record = record,
                                title = track?.metadata?.title?.value.orEmpty(),
                                artist = track?.metadata?.artists?.value?.joinToString(" / ").orEmpty(),
                                coverId = track?.metadata?.cover?.value,
                            )
                        }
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = context.getString(R.string.fix_play_history_sheet_0),
                        modifier = Modifier.weight(1f),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(context.getString(R.string.fix_play_history_sheet_1)) }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = context.getString(R.string.fix_play_history_sheet_2, (pending).toString(), (failed).toString()),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (!online) {
                                Text(
                                    text = context.getString(R.string.fix_play_history_sheet_4),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        TextButton(
                            enabled = online && !syncing && pending > 0,
                            onClick = onRequestSync,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (syncing) context.getString(R.string.fix_play_history_sheet_5) else context.getString(R.string.fix_play_history_sheet_6), fontSize = 13.sp)
                        }
                    }
                }
                error?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                }
            }

            if (online && rows.isEmpty() && !loading && error == null) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = context.getString(R.string.fix_play_history_sheet_7),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = context.getString(R.string.fix_play_history_sheet_8),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (onGoToLibrary != null) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        onDismiss()
                                        onGoToLibrary()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(context.getString(R.string.fix_play_history_sheet_9)) }
                            }
                        }
                    }
                }
            }

            items(rows, key = { it.record.eventId }) { row ->
                val isDownloaded = row.record.trackId in downloadedTrackIds
                val availability = when {
                    !online && isDownloaded -> context.getString(R.string.fix_play_history_sheet_10)
                    !online -> context.getString(R.string.fix_play_history_sheet_11)
                    isDownloaded -> context.getString(R.string.fix_play_history_sheet_12)
                    else -> ""
                }
                val timeLabel = formatPlayedAt(row.record.playedAt)
                val subtitle = listOf(row.artist, timeLabel, availability)
                    .filter(String::isNotBlank)
                    .joinToString(" · ")
                EasyMusicTrackRow(
                    title = row.title.ifBlank { context.getString(R.string.fix_play_history_sheet_13) },
                    subtitle = subtitle,
                    cover = rememberTrackCover(row.record.trackId, row.coverId, maxSidePx = 256),
                    onClick = {},
                    isUnavailable = row.title.isBlank() || (!online && !isDownloaded),
                )
            }

            item {
                if (loading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        cursor?.let { next ->
                            TextButton(
                                enabled = !loading,
                                onClick = { load(next) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(context.getString(R.string.fix_play_history_sheet_14)) }
                        }
                        if (error != null) {
                            TextButton(
                                enabled = !loading,
                                onClick = { load(null) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(context.getString(R.string.fix_play_history_sheet_15)) }
                        }
                    }
                }
            }
        }
    }
}
