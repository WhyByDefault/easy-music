package app.easymusic.android.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import app.easymusic.android.R
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.easymusic.android.ui.components.createBlurredBackdropBitmap
import app.easymusic.android.ui.components.extractCoverTone
import app.easymusic.android.ui.components.rememberTrackCover
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.lyrics.LYRIC_OFFSET_STEP_MS
import app.easymusic.android.lyrics.LyricDocument
import app.easymusic.android.lyrics.MAX_LYRIC_OFFSET_MS
import app.easymusic.android.playback.AudioEffectPreset
import app.easymusic.android.playback.AudioEffectState
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.PlaybackState
import java.util.Locale

/**
 * M0-H 播放器底部弹层集合：
 * 歌词工具（字号/对齐/逐字/双语/时间偏移）、歌词样式卡、听歌模式、音效预设、播放器更多操作、音质选择与睡眠定时。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerModalSheets(
    sheet: PlayerBottomSheet,
    playback: PlaybackState,
    lyricsState: LyricsLoadState,
    offsetMs: Long,
    onOffsetChange: (Long) -> Unit,
    lyricStyle: LyricStyleOption,
    onLyricStyleChange: (LyricStyleOption) -> Unit,
    fontStep: Int,
    onFontStepChange: (Int) -> Unit,
    lyricCentered: Boolean,
    onLyricCenteredChange: (Boolean) -> Unit,
    showWordTiming: Boolean,
    onShowWordTimingChange: (Boolean) -> Unit,
    showBilingual: Boolean,
    onShowBilingualChange: (Boolean) -> Unit,
    audioEffectState: AudioEffectState,
    onSelectAudioEffect: (AudioEffectPreset) -> Unit,
    serverSupportsTranscode: Boolean,
    onSelectQuality: (AudioQuality) -> Unit,
    onSelectListeningMode: (ListeningModeOption) -> Unit,
    onSelectSleepTimer: (Int?) -> Unit,
    onStopAfterCurrent: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenDetailsPage: () -> Unit,
    onStopPlayback: () -> Unit,
    onSwitchSheet: (PlayerBottomSheet) -> Unit,
    onDismiss: () -> Unit,
) {
    val track = playback.track ?: return
    val useDarkLyricSheet = sheet in setOf(
        PlayerBottomSheet.LYRIC_TOOLS,
        PlayerBottomSheet.LYRIC_FONT,
        PlayerBottomSheet.LYRIC_OFFSET,
        PlayerBottomSheet.LYRIC_STYLE,
    )
    val sheetScheme = if (useDarkLyricSheet) {
        DarkColorScheme.copy(
            primary = Color(0xFF38D78D),
            surface = Color(0xFF1A1B1E),
            surfaceContainerHigh = Color(0xFF1A1B1E),
        )
    } else {
        MaterialTheme.colorScheme
    }

    MaterialTheme(colorScheme = sheetScheme) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState()),
            ) {
                val headingText = when (sheet) {
                    PlayerBottomSheet.LYRIC_TOOLS -> stringResource(R.string.a11y_lyric_tools)
                    PlayerBottomSheet.LYRIC_FONT -> stringResource(R.string.a11y_lyric_font)
                    PlayerBottomSheet.LYRIC_OFFSET -> stringResource(R.string.a11y_lyric_offset)
                    PlayerBottomSheet.LYRIC_STYLE -> stringResource(R.string.a11y_lyric_style)
                    PlayerBottomSheet.LISTENING_MODE -> stringResource(R.string.a11y_listening_mode)
                    PlayerBottomSheet.AUDIO_EFFECT -> "音效"
                    PlayerBottomSheet.MORE -> track.title
                    PlayerBottomSheet.QUALITY -> stringResource(R.string.a11y_quality)
                    PlayerBottomSheet.SLEEP_TIMER -> stringResource(R.string.a11y_sleep_timer)
                }
                Text(
                    text = headingText,
                    modifier = Modifier.padding(vertical = 12.dp).semantics { heading() },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                val itemColors = ListItemDefaults.colors(containerColor = Color.Transparent)
                val fontSizeNames = listOf(
                    stringResource(R.string.a11y_font_small),
                    stringResource(R.string.a11y_font_standard),
                    stringResource(R.string.a11y_font_large),
                    stringResource(R.string.a11y_font_xlarge),
                )

                when (sheet) {
                    PlayerBottomSheet.LYRIC_TOOLS -> {
                        val sizeName = fontSizeNames[fontStep.coerceIn(0, 3)]
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_lyric_font)) },
                            trailingContent = { Text("$sizeName · ${if (lyricCentered) stringResource(R.string.a11y_align_center) else stringResource(R.string.a11y_align_left)}  ›") },
                            colors = itemColors,
                            modifier = Modifier.clickable { onSwitchSheet(PlayerBottomSheet.LYRIC_FONT) },
                        )
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_word_timing), modifier = Modifier.clearAndSetSemantics {}) },
                            trailingContent = {
                                val label = stringResource(R.string.a11y_word_timing)
                                Switch(
                                    checked = showWordTiming,
                                    onCheckedChange = onShowWordTimingChange,
                                    modifier = Modifier.semantics { contentDescription = label },
                                )
                            },
                            colors = itemColors,
                        )
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_bilingual), modifier = Modifier.clearAndSetSemantics {}) },
                            trailingContent = {
                                val label = stringResource(R.string.a11y_bilingual)
                                Switch(
                                    checked = showBilingual,
                                    onCheckedChange = onShowBilingualChange,
                                    modifier = Modifier.semantics { contentDescription = label },
                                )
                            },
                            colors = itemColors,
                        )
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_lyric_offset)) },
                            trailingContent = { Text("${formatLyricOffsetShort(offsetMs)}  ›") },
                            colors = itemColors,
                            modifier = Modifier.clickable { onSwitchSheet(PlayerBottomSheet.LYRIC_OFFSET) },
                        )
                        Spacer(Modifier.height(14.dp))
                    }

                    PlayerBottomSheet.LYRIC_FONT -> {
                        ChoiceRow(
                            names = fontSizeNames,
                            selected = fontStep.coerceIn(0, 3),
                            onChoose = onFontStepChange,
                        )
                        Text(
                            text = stringResource(R.string.a11y_lyric_alignment),
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        ChoiceRow(
                            names = listOf(stringResource(R.string.a11y_align_left), stringResource(R.string.a11y_align_center)),
                            selected = if (lyricCentered) 1 else 0,
                            onChoose = { onLyricCenteredChange(it == 1) },
                        )
                        Spacer(Modifier.height(16.dp))
                    }

                    PlayerBottomSheet.LYRIC_OFFSET -> {
                        Text(
                            text = stringResource(R.string.a11y_lyric_offset_value, formatLyricOffsetDetail(offsetMs)),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ChoiceRow(
                            names = listOf(stringResource(R.string.a11y_offset_later), stringResource(R.string.a11y_offset_reset), stringResource(R.string.a11y_offset_earlier)),
                            selected = -1,
                            onChoose = { index ->
                                val next = when (index) {
                                    0 -> (offsetMs - LYRIC_OFFSET_STEP_MS).coerceAtLeast(-MAX_LYRIC_OFFSET_MS)
                                    1 -> 0L
                                    else -> (offsetMs + LYRIC_OFFSET_STEP_MS).coerceAtMost(MAX_LYRIC_OFFSET_MS)
                                }
                                onOffsetChange(next)
                            },
                        )
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.a11y_done))
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    PlayerBottomSheet.LYRIC_STYLE -> {
                        val previewLines = remember(lyricsState) { extractStylePreviewLines(lyricsState) }
                        val coverPreview = rememberTrackCover(track.trackId, track.coverId, maxSidePx = 256)
                        LyricStyleCardsRow(
                            title = track.title,
                            previewLines = previewLines,
                            coverBitmap = coverPreview,
                            selected = lyricStyle,
                            onChoose = { chosen ->
                                onLyricStyleChange(chosen)
                                onDismiss()
                            },
                        )
                    }

                    PlayerBottomSheet.LISTENING_MODE -> {
                        val currentMode = ListeningModeOption.fromQueue(playback.queue.shuffle, playback.queue.repeatMode)
                        for (mode in ListeningModeOption.entries) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 58.dp)
                                    .selectable(selected = mode == currentMode, role = Role.RadioButton) {
                                        onSelectListeningMode(mode)
                                        onDismiss()
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(mode.labelRes), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        stringResource(mode.descriptionRes),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                RadioButton(selected = mode == currentMode, onClick = null)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    PlayerBottomSheet.AUDIO_EFFECT -> {
                        Text(
                            text = audioEffectState.statusNote,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        for (preset in AudioEffectPreset.entries) {
                            val selectable = preset == AudioEffectPreset.OFF || audioEffectState.supported
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 58.dp)
                                    .clickable(enabled = selectable) {
                                        onSelectAudioEffect(preset)
                                        onDismiss()
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = preset.label,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (selectable) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                                        },
                                    )
                                    Text(
                                        text = preset.description,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                RadioButton(
                                    selected = audioEffectState.preset == preset,
                                    enabled = selectable,
                                    onClick = null,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    PlayerBottomSheet.MORE -> {
                        val timer = playback.sleepTimer
                        val timerSummary = when {
                            timer == null -> "关闭"
                            timer.minutes == null -> "播完当前"
                            else -> "${timer.minutes} 分钟"
                        }
                        val qualitySummary = playback.actualQualityDisplay()
                            ?: playback.selectedQuality?.shortLabel
                            ?: "-"

                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_add_playlist, track.title)) },
                            colors = itemColors,
                            modifier = Modifier.clickable {
                                onDismiss()
                                onAddToPlaylist()
                            },
                        )
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_queue)) },
                            trailingContent = { Text(stringResource(R.string.a11y_queue_track_count, playback.queue.items.size)) },
                            colors = itemColors,
                            modifier = Modifier.clickable {
                                onDismiss()
                                onOpenQueue()
                            },
                        )
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_open_details)) },
                            supportingContent = { Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = itemColors,
                            modifier = Modifier.clickable {
                                onDismiss()
                                onOpenDetailsPage()
                            },
                        )
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_quality)) },
                            trailingContent = { Text(qualitySummary) },
                            colors = itemColors,
                            modifier = Modifier.clickable(enabled = !playback.isLocal) {
                                onSwitchSheet(PlayerBottomSheet.QUALITY)
                            },
                        )
                        ListItem(
                            headlineContent = { Text(stringResource(R.string.a11y_sleep_timer)) },
                            trailingContent = { Text(timerSummary) },
                            colors = itemColors,
                            modifier = Modifier.clickable {
                                onSwitchSheet(PlayerBottomSheet.SLEEP_TIMER)
                            },
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        ListItem(
                            headlineContent = {
                                Text("停止播放", color = MaterialTheme.colorScheme.error)
                            },
                            colors = itemColors,
                            modifier = Modifier.clickable {
                                onDismiss()
                                onStopPlayback()
                            },
                        )
                        Spacer(Modifier.height(14.dp))
                    }

                    PlayerBottomSheet.QUALITY -> {
                        if (playback.isLocal) {
                            Text(
                                text = "当前正在播放本机离线下载文件（${playback.actualQualityDisplay() ?: "离线"}），无需切换在线音质。",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 16.dp),
                            )
                        } else {
                            Text(
                                text = if (serverSupportsTranscode) {
                                    "当前后台支持在线转码，选择后将从当前位置切流。"
                                } else {
                                    "当前后台未开启在线转码，压缩档位无法直传时将在回退原音前请您确认。"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                            for (quality in AudioQuality.DISPLAY_ORDER) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .clickable {
                                            onSelectQuality(quality)
                                            onDismiss()
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(quality.label, fontSize = 15.sp)
                                    }
                                    RadioButton(selected = playback.selectedQuality == quality, onClick = null)
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }

                    PlayerBottomSheet.SLEEP_TIMER -> {
                        val currentTimer = playback.sleepTimer
                        val minuteOptions = listOf(15, 30, 60)
                        for (minutes in minuteOptions) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 54.dp)
                                    .clickable {
                                        onSelectSleepTimer(minutes)
                                        onDismiss()
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("$minutes 分钟后暂停", modifier = Modifier.weight(1f), fontSize = 15.sp)
                                RadioButton(selected = currentTimer?.minutes == minutes, onClick = null)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .clickable {
                                    onStopAfterCurrent()
                                    onDismiss()
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("播完当前曲目后暂停", modifier = Modifier.weight(1f), fontSize = 15.sp)
                            RadioButton(selected = currentTimer != null && currentTimer.minutes == null, onClick = null)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .clickable {
                                    onSelectSleepTimer(null)
                                    onDismiss()
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("关闭睡眠定时", modifier = Modifier.weight(1f), fontSize = 15.sp)
                            RadioButton(selected = currentTimer == null, onClick = null)
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricStyleCardsRow(
    title: String,
    previewLines: List<String>,
    coverBitmap: ImageBitmap?,
    selected: LyricStyleOption,
    onChoose: (LyricStyleOption) -> Unit,
) {
    val followBlur = remember(coverBitmap) { coverBitmap?.let { createBlurredBackdropBitmap(it) } }
    val followTone = remember(coverBitmap) { coverBitmap?.let(::extractCoverTone) ?: PlayerSurface }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LyricStyleOption.entries.forEach { option ->
            val ink = option.ink
            val shape = RoundedCornerShape(10.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .selectable(selected = selected == option, role = Role.RadioButton) { onChoose(option) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.65f)
                        .clearAndSetSemantics {}
                        .clip(shape)
                        .background(if (option == LyricStyleOption.FOLLOW_PLAYER) followTone else option.background)
                        .border(
                            width = 2.dp,
                            color = if (selected == option) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = shape,
                        ),
                ) {
                    if (option == LyricStyleOption.FOLLOW_PLAYER && followBlur != null) {
                        Image(
                            bitmap = followBlur,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            alpha = 0.68f,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(followTone.copy(alpha = 0.34f)),
                        )
                    }
                    Column(modifier = Modifier.padding(9.dp)) {
                        Text(
                            text = title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = ink,
                        )
                        Spacer(Modifier.height(12.dp))
                        previewLines.take(4).forEachIndexed { lineIndex, text ->
                            Text(
                                text = text,
                                fontSize = 9.sp,
                                lineHeight = 20.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (lineIndex == 1) option.accent else ink.copy(alpha = 0.74f),
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(when (option) {
                        LyricStyleOption.FOLLOW_PLAYER -> R.string.a11y_style_follow
                        LyricStyleOption.DARK_LIGHTWEIGHT -> R.string.a11y_style_dark
                        LyricStyleOption.LIGHT_LIGHTWEIGHT -> R.string.a11y_style_light
                    }),
                    modifier = Modifier.padding(top = 8.dp),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    names: List<String>,
    selected: Int,
    onChoose: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        names.forEachIndexed { index, name ->
            val isSelected = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(
                        width = 1.dp,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                        },
                        shape = RoundedCornerShape(10.dp),
                    )
                    .then(if (selected < 0) Modifier.clickable(role = Role.Button) { onChoose(index) }
                        else Modifier.selectable(selected = isSelected, role = Role.RadioButton) { onChoose(index) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = name,
                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 2.dp),
                    fontSize = 14.sp,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }
        }
    }
}

private fun extractStylePreviewLines(lyricsState: LyricsLoadState): List<String> {
    val loaded = (lyricsState as? LyricsLoadState.Loaded)?.lyrics
    val realLines = when (loaded) {
        is LyricDocument.Timed -> loaded.moments.mapNotNull { it.lines.firstOrNull()?.text?.takeIf(String::isNotBlank) }.take(4)
        is LyricDocument.Plain -> loaded.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(4).toList()
        else -> emptyList()
    }
    return if (realLines.isNotEmpty()) realLines else listOf("样式预览", "高亮歌词示例", "跟随播放进度", "清晰易读排版")
}

@Composable
private fun formatLyricOffsetShort(offsetMs: Long): String = when {
    offsetMs == 0L -> stringResource(R.string.a11y_lyric_offset_normal)
    offsetMs > 0L -> String.format(Locale.US, "+%.1fs", offsetMs / 1000f)
    else -> String.format(Locale.US, "%.1fs", offsetMs / 1000f)
}

@Composable
private fun formatLyricOffsetDetail(offsetMs: Long): String = when {
    offsetMs == 0L -> stringResource(R.string.a11y_lyric_offset_normal)
    offsetMs > 0L -> stringResource(R.string.a11y_lyric_offset_advance, offsetMs / 1000f)
    else -> stringResource(R.string.a11y_lyric_offset_delay, -offsetMs / 1000f)
}
