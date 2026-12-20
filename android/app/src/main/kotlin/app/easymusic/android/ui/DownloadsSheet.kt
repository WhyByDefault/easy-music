package app.easymusic.android.ui

import CatalogLyrics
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.downloads.DownloadEntry
import app.easymusic.android.downloads.DownloadStatus
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.ui.components.EasyMusicTextField
import app.easymusic.android.ui.components.EasyMusicTrackRow
import app.easymusic.android.ui.components.rememberLocalCoverBitmap

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadsSheet(
    entries: List<DownloadEntry>,
    canDownload: Boolean,
    onPlay: (PlaybackTrack) -> Unit,
    onEnqueue: (PlaybackTrack, Boolean) -> Unit,
    onResume: (DownloadEntry) -> Unit,
    onCancel: (DownloadEntry) -> Unit,
    onRemove: (DownloadEntry) -> Unit,
    onClearCache: () -> Unit,
    onDismiss: () -> Unit,
    onGoToLibrary: (() -> Unit)? = null,
) {
    var query by remember { mutableStateOf("") }
    var pendingRemoval by remember { mutableStateOf<DownloadEntry?>(null) }
    var lyricsEntry by remember { mutableStateOf<DownloadEntry?>(null) }
    val filtered = entries.filter {
        it.track.title.contains(query.trim(), ignoreCase = true) ||
            it.track.artist.contains(query.trim(), ignoreCase = true)
    }
    val completed = entries.count { it.status == DownloadStatus.COMPLETED }
    val used = entries.sumOf { it.downloadedBytes }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f),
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
                        text = "离线下载",
                        modifier = Modifier.weight(1f),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("收起") }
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
                                text = "已下载 $completed 首 · 共占用 ${formatDownloadSize(used)}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (canDownload) {
                                    "已完成曲目断网也可直接播放"
                                } else {
                                    "当前处于离线模式，仅已完成曲目可离线播放"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = onClearCache,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("清除播放缓存", fontSize = 13.sp) }
                    }
                }
                if (entries.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    EasyMusicTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = "搜索下载",
                    )
                }
            }

            if (filtered.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = if (entries.isEmpty()) "暂无离线下载" else "没有匹配的下载",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (entries.isEmpty()) {
                                    "可在曲库或播放器中选择曲目下载，完成后离线也能播放。"
                                } else {
                                    "换个关键词试试，或清空搜索查看全部已下载曲目。"
                                },
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (entries.isEmpty() && canDownload && onGoToLibrary != null) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        onDismiss()
                                        onGoToLibrary()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("去曲库下载") }
                            }
                        }
                    }
                }
            }

            items(filtered, key = { it.track.trackId }) { entry ->
                val isComplete = entry.status == DownloadStatus.COMPLETED
                val inProgress = entry.status in setOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING)
                val cover = rememberLocalCoverBitmap(entry.coverFile)
                val statusText = when (entry.status) {
                    DownloadStatus.QUEUED -> "排队中 · 离线不可播"
                    DownloadStatus.DOWNLOADING -> "下载中 · ${formatDownloadSize(entry.downloadedBytes)}"
                    DownloadStatus.PAUSED -> "已暂停 · ${formatDownloadSize(entry.downloadedBytes)} · 离线不可播"
                    DownloadStatus.COMPLETED -> "可离线播放 · ${formatDownloadSize(entry.downloadedBytes)}"
                }
                val subtitle = buildList {
                    add("${entry.track.artist} · ${entry.quality.shortLabel}")
                    add(statusText)
                    entry.errorDetail?.takeIf(String::isNotBlank)?.let(::add)
                }.joinToString(" · ")

                EasyMusicTrackRow(
                    title = entry.track.title,
                    subtitle = subtitle,
                    cover = cover,
                    onClick = { if (isComplete) onPlay(entry.track) },
                    isUnavailable = !isComplete && !canDownload,
                ) {
                    when {
                        isComplete -> TextButton(
                            onClick = { onPlay(entry.track) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("播放", fontSize = 13.sp) }
                        inProgress -> TextButton(
                            onClick = { onCancel(entry) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("取消", fontSize = 13.sp) }
                        else -> TextButton(
                            onClick = { onResume(entry) },
                            enabled = canDownload,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("继续", fontSize = 13.sp) }
                    }
                    PlaybackItemMenu(label = "${entry.track.title}，更多下载操作") { dismiss ->
                        if (isComplete) {
                            PlaybackMenuAction("下一首播放", dismiss, { onEnqueue(entry.track, true) })
                            PlaybackMenuAction("加入队列", dismiss, { onEnqueue(entry.track, false) })
                            if (entry.lyrics != null) {
                                PlaybackMenuAction("查看已保存歌词", dismiss, { lyricsEntry = entry })
                            }
                        }
                        if (!inProgress) {
                            PlaybackMenuAction("删除下载", dismiss, { pendingRemoval = entry })
                        }
                    }
                }
            }
        }
    }

    pendingRemoval?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("删除下载？") },
            text = { Text("删除「${entry.track.title}」在当前设备的下载。仍可访问的曲目可以重新下载。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoval = null
                        onRemove(entry)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("删除下载") }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRemoval = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("取消") }
            },
        )
    }

    lyricsEntry?.let { entry ->
        val lines = entry.lyrics?.savedLyricLines().orEmpty()
        AlertDialog(
            onDismissRequest = { lyricsEntry = null },
            title = { Text(entry.track.title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(lines) { line -> Text(line) }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { lyricsEntry = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("关闭") }
            },
        )
    }
}

@Composable
internal fun DownloadQualityDialog(
    track: PlaybackTrack,
    preferred: AudioQuality,
    supportsTranscode: Boolean,
    onChoose: (AudioQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    val available = if (supportsTranscode) AudioQuality.entries else listOf(AudioQuality.ORIGINAL)
    val ordered = available.sortedBy { it != preferred }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("下载「${track.title}」") },
        text = {
            Column {
                ordered.forEach { quality ->
                    TextButton(
                        onClick = { onChoose(quality) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(quality.label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("取消") }
        },
    )
}

private fun CatalogLyrics.savedLyricLines(): List<String> =
    lines?.mapNotNull { it.text.takeIf(String::isNotBlank) }?.takeIf { it.isNotEmpty() }
        ?: value.lineSequence().filter(String::isNotBlank).toList()

private fun formatDownloadSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
