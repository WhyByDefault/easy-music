package app.easymusic.android.ui

import CatalogLyrics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.lyrics.LYRIC_OFFSET_STEP_MS
import app.easymusic.android.lyrics.LyricDocument
import app.easymusic.android.lyrics.MAX_LYRIC_OFFSET_MS
import app.easymusic.android.lyrics.lyricPosition
import app.easymusic.android.lyrics.playbackLyrics
import app.easymusic.android.lyrics.seekPositionForLyric
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface LyricsPanelState {
    data object Loading : LyricsPanelState
    data object Stale : LyricsPanelState
    data class Loaded(val lyrics: LyricDocument) : LyricsPanelState
    data class Failed(val reauthRequired: Boolean = false) : LyricsPanelState
}

@Composable
internal fun PlaybackLyricsDialog(
    playback: PlaybackState,
    epoch: Long,
    profile: SavedServerProfile,
    catalogBrowser: CatalogBrowser,
    useSavedLyrics: Boolean = false,
    savedLyrics: CatalogLyrics? = null,
    offsetMs: Long,
    isCurrent: () -> Boolean,
    onSessionChanged: () -> Unit,
    onOffsetChange: (Long) -> Unit,
    onSeek: (Long) -> Unit,
    onTogglePlayback: () -> Unit,
    onRetryPlayback: () -> Unit,
    onDismiss: () -> Unit,
) {
    val track = playback.track ?: return
    var attempt by remember(epoch, track.trackId, playback.playbackSeq) { mutableIntStateOf(0) }
    var panel by remember(epoch, track.trackId, playback.playbackSeq, attempt) {
        mutableStateOf<LyricsPanelState>(LyricsPanelState.Loading)
    }
    var showTools by remember(epoch, track.trackId) { mutableStateOf(false) }
    var showBilingual by remember { mutableStateOf(true) }
    var showWordTiming by remember { mutableStateOf(true) }
    var following by remember(epoch, track.trackId) { mutableStateOf(true) }

    LaunchedEffect(epoch, profile.partitionKey, track.trackId, playback.playbackSeq, attempt, useSavedLyrics, savedLyrics) {
        val result = if (useSavedLyrics) {
            LyricsPanelState.Loaded(savedLyrics.playbackLyrics())
        } else withContext(Dispatchers.IO) {
            when (val detail = catalogBrowser.loadTrackDetail(epoch, profile, track.trackId)) {
                is ScopedCallResult.Success -> if (detail.value.id == track.trackId) {
                    LyricsPanelState.Loaded(detail.value.metadata.lyrics.playbackLyrics())
                } else {
                    LyricsPanelState.Failed()
                }
                is ScopedCallResult.Failure -> LyricsPanelState.Failed(detail.reauthRequired)
                ScopedCallResult.StaleDiscarded -> LyricsPanelState.Stale
            }
        }
        if (!isCurrent()) return@LaunchedEffect
        panel = result
        if (result is LyricsPanelState.Failed && result.reauthRequired || result == LyricsPanelState.Stale) {
            onSessionChanged()
        }
    }

    val document = (panel as? LyricsPanelState.Loaded)?.lyrics
    val timed = document as? LyricDocument.Timed
    val canSeek = playback.durationMs > 0L && playback.status in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("返回播放器") }
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp)) {
                    when (val result = panel) {
                        LyricsPanelState.Loading -> CircularProgressIndicator(
                            modifier = Modifier.align(Alignment.Center).semantics { contentDescription = "正在加载歌词" },
                        )
                        is LyricsPanelState.Failed, LyricsPanelState.Stale -> Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("暂时无法读取歌词")
                            TextButton(onClick = { attempt++ }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("重试歌词")
                            }
                        }
                        is LyricsPanelState.Loaded -> when (val lyrics = result.lyrics) {
                            LyricDocument.Missing -> Text("暂无歌词", modifier = Modifier.align(Alignment.Center))
                            is LyricDocument.Plain -> Column(
                                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("歌词无可用时间轴", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(lyrics.text, style = MaterialTheme.typography.titleMedium)
                            }
                            is LyricDocument.Timed -> key(epoch, track.trackId, playback.playbackSeq) {
                                TimedLyricsList(
                                    document = lyrics,
                                    positionMs = playback.positionMs,
                                    offsetMs = offsetMs,
                                    showBilingual = showBilingual,
                                    showWordTiming = showWordTiming,
                                    following = following,
                                    onFollowingChange = { following = it },
                                    canSeek = canSeek,
                                    onSeek = onSeek,
                                )
                            }
                        }
                    }
                }

                if (timed != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = { showTools = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("歌词工具") }
                        FilterChip(
                            selected = following,
                            onClick = { following = !following },
                            modifier = Modifier.heightIn(min = 48.dp),
                            label = { Text("跟随播放") },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatDurationMs(playback.positionMs),
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val retryPlayback = playback.status == PlaybackStatus.ERROR
                    Button(
                        onClick = if (retryPlayback) onRetryPlayback else onTogglePlayback,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(when {
                            retryPlayback -> "重试播放"
                            playback.playWhenReady -> "暂停"
                            else -> "播放"
                        })
                    }
                }
            }
        }
    }

    if (showTools && timed != null) {
        LyricsToolsDialog(
            offsetMs = offsetMs,
            showBilingual = showBilingual,
            onShowBilingual = { showBilingual = it },
            showWordTiming = showWordTiming,
            onShowWordTiming = { showWordTiming = it },
            onOffsetChange = onOffsetChange,
            onDismiss = { showTools = false },
        )
    }
}

@Composable
private fun TimedLyricsList(
    document: LyricDocument.Timed,
    positionMs: Long,
    offsetMs: Long,
    showBilingual: Boolean,
    showWordTiming: Boolean,
    following: Boolean,
    onFollowingChange: (Boolean) -> Unit,
    canSeek: Boolean,
    onSeek: (Long) -> Unit,
) {
    val state = rememberLazyListState()
    val isDragged by state.interactionSource.collectIsDraggedAsState()
    val activeIndex = document.activeIndex(positionMs, offsetMs)
    val time = lyricPosition(positionMs, offsetMs)

    LaunchedEffect(isDragged) {
        if (isDragged) onFollowingChange(false)
    }
    LaunchedEffect(activeIndex, following, isDragged) {
        if (following && !isDragged) state.scrollToItem((activeIndex - 1).coerceAtLeast(0))
    }

    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 12.dp),
    ) {
        itemsIndexed(document.moments, key = { _, moment -> moment.atMs }) { index, moment ->
            val current = index == activeIndex
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { if (current) stateDescription = "当前歌词" }
                    .clickable(enabled = canSeek, onClickLabel = "跳转到这一句") {
                        onSeek(seekPositionForLyric(moment.atMs, offsetMs))
                        onFollowingChange(true)
                    }
                    .padding(vertical = 12.dp, horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val lines = if (showBilingual) moment.lines else moment.lines.take(1)
                for ((lineIndex, line) in lines.withIndex()) {
                    val timed = current && showWordTiming && line.words.isNotEmpty()
                    val foreground = MaterialTheme.colorScheme
                    val textColor = when {
                        current && timed -> foreground.onSurface
                        current -> foreground.primary
                        else -> foreground.onSurfaceVariant
                    }
                    val text = buildAnnotatedString {
                        append(line.text)
                        if (timed) {
                            for (word in line.words) {
                                if (word.atMs > time) break
                                addStyle(SpanStyle(color = foreground.primary), word.start, word.endExclusive)
                            }
                        }
                    }
                    Text(
                        text = text,
                        color = textColor,
                        style = if (lineIndex == 0) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                        fontWeight = if (current && lineIndex == 0) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsToolsDialog(
    offsetMs: Long,
    showBilingual: Boolean,
    onShowBilingual: (Boolean) -> Unit,
    showWordTiming: Boolean,
    onShowWordTiming: (Boolean) -> Unit,
    onOffsetChange: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val timing = when {
        offsetMs > 0 -> "歌词提前 ${offsetMs} 毫秒"
        offsetMs < 0 -> "歌词延后 ${-offsetMs} 毫秒"
        else -> "歌词偏移 0 毫秒"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("歌词工具") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("逐字高亮", modifier = Modifier.weight(1f))
                    Switch(
                        checked = showWordTiming,
                        onCheckedChange = onShowWordTiming,
                        modifier = Modifier.semantics { contentDescription = "逐字高亮" },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("双语歌词", modifier = Modifier.weight(1f))
                    Switch(
                        checked = showBilingual,
                        onCheckedChange = onShowBilingual,
                        modifier = Modifier.semantics { contentDescription = "双语歌词" },
                    )
                }
                Text(timing)
                TextButton(
                    onClick = { onOffsetChange(offsetMs + LYRIC_OFFSET_STEP_MS) },
                    enabled = offsetMs < MAX_LYRIC_OFFSET_MS,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("提前 0.1 秒") }
                TextButton(
                    onClick = { onOffsetChange(offsetMs - LYRIC_OFFSET_STEP_MS) },
                    enabled = offsetMs > -MAX_LYRIC_OFFSET_MS,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("延后 0.1 秒") }
                TextButton(
                    onClick = { onOffsetChange(0L) },
                    enabled = offsetMs != 0L,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("重置偏移") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("完成") }
        },
    )
}
