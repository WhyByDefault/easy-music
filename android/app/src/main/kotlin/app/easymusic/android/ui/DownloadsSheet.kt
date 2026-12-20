package app.easymusic.android.ui

import CatalogLyrics
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.easymusic.android.downloads.DownloadEntry
import app.easymusic.android.downloads.DownloadStatus
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.PlaybackTrack
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("下载", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("收起") }
                }
                Text("已下载 $completed 首 · 共占用 ${formatDownloadSize(used)}")
                TextButton(onClick = onClearCache) { Text("清除播放缓存") }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("搜索下载") },
                    singleLine = true,
                )
                if (filtered.isEmpty()) {
                    Text(
                        if (entries.isEmpty()) "暂无下载" else "没有匹配的下载",
                        Modifier.padding(vertical = 12.dp),
                    )
                }
            }
            items(filtered, key = { it.track.trackId }) { entry ->
                val isComplete = entry.status == DownloadStatus.COMPLETED
                val inProgress = entry.status in setOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING)
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DownloadCover(entry.coverFile)
                    Column(Modifier.weight(1f)) {
                        Text(entry.track.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${entry.track.artist} · ${entry.quality.shortLabel}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            when (entry.status) {
                                DownloadStatus.QUEUED -> "排队中"
                                DownloadStatus.DOWNLOADING -> "下载中 · ${formatDownloadSize(entry.downloadedBytes)}"
                                DownloadStatus.PAUSED -> "已暂停 · ${formatDownloadSize(entry.downloadedBytes)}"
                                DownloadStatus.COMPLETED -> "可离线播放 · ${formatDownloadSize(entry.downloadedBytes)}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        entry.errorDetail?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    when {
                        isComplete -> TextButton(onClick = { onPlay(entry.track) }) { Text("播放") }
                        inProgress -> TextButton(onClick = { onCancel(entry) }) { Text("取消下载") }
                        else -> TextButton(onClick = { onResume(entry) }, enabled = canDownload) { Text("继续下载") }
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
                TextButton(onClick = {
                    pendingRemoval = null
                    onRemove(entry)
                }) { Text("删除下载") }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("取消") } },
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
            confirmButton = { TextButton(onClick = { lyricsEntry = null }) { Text("关闭") } },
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
                    TextButton(onClick = { onChoose(quality) }, modifier = Modifier.fillMaxWidth()) {
                        Text(quality.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun DownloadCover(file: File?) {
    var image by remember(file) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file) {
        image = withContext(Dispatchers.IO) {
            file?.let {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(it.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@let null
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 192) sample *= 2
                BitmapFactory.decodeFile(
                    it.path, BitmapFactory.Options().apply { inSampleSize = sample },
                )?.asImageBitmap()
            }
        }
    }
    image?.let { Image(it, contentDescription = null, modifier = Modifier.size(48.dp)) }
}

private fun CatalogLyrics.savedLyricLines(): List<String> =
    lines?.mapNotNull { it.text.takeIf(String::isNotBlank) }?.takeIf { it.isNotEmpty() }
        ?: value.lineSequence().filter(String::isNotBlank).toList()

private fun formatDownloadSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
