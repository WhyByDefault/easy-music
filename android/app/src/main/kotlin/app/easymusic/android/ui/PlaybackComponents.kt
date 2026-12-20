package app.easymusic.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.FallbackConfirmation
import app.easymusic.android.playback.NetworkRoute
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.QualityPreferences
import app.easymusic.android.playback.formatAudioMimeLabel
import app.easymusic.android.playback.formatMediaBytes
import java.util.Locale

/**
 * 悬浮迷你播放条（遵循 M0-H 基线，常驻底部导航上方，展示当前曲目、实际音质档位与播放控制）。
 */
@Composable
fun MiniPlayerBar(
    state: PlaybackState,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = state.track ?: return
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(onClick = onExpand),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = track.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    val qualityBadge = state.actualQualityDisplay()
                    if (!qualityBadge.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = qualityBadge,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                val subtitle = when (state.status) {
                    PlaybackStatus.LOADING -> if (state.playWhenReady) "正在加载音频…" else "正在加载 · 已暂停"
                    PlaybackStatus.AWAITING_FALLBACK_CONFIRM -> "等待确认超预算音质回退…"
                    PlaybackStatus.ERROR -> state.errorDetail ?: "播放失败"
                    PlaybackStatus.COMPLETED -> "${track.artist} · 已播完"
                    PlaybackStatus.PLAYING, PlaybackStatus.PAUSED -> {
                        val posText = formatDurationMs(state.positionMs)
                        val durText = if (state.durationMs > 0L) formatDurationMs(state.durationMs) else "--:--"
                        "${track.artist} · $posText / $durText"
                    }
                    PlaybackStatus.IDLE -> track.artist
                }
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = if (state.status == PlaybackStatus.ERROR) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(8.dp))

            when (state.status) {
                PlaybackStatus.ERROR, PlaybackStatus.COMPLETED -> {
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(if (state.status == PlaybackStatus.COMPLETED) "重播" else "重试")
                    }
                }
                PlaybackStatus.LOADING, PlaybackStatus.PLAYING, PlaybackStatus.PAUSED -> {
                    Button(
                        onClick = onTogglePlayPause,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        val willPlay = if (state.status == PlaybackStatus.LOADING) state.playWhenReady else state.status == PlaybackStatus.PLAYING
                        Text(if (willPlay) "暂停" else "播放")
                    }
                }
                PlaybackStatus.AWAITING_FALLBACK_CONFIRM -> {
                    OutlinedButton(
                        onClick = onExpand,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("确认")
                    }
                }
                PlaybackStatus.IDLE -> Unit
            }
        }
    }
}

/**
 * 基础播放控制面板：展示曲目信息、实际交付档位（X-Quality）、进度拖动条与实时切换播放音质。
 */
@Composable
fun NowPlayingDialog(
    state: PlaybackState,
    serverSupportsTranscode: Boolean,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenLyrics: () -> Unit,
    onRetry: () -> Unit,
    onStop: () -> Unit,
    onSelectQuality: (AudioQuality) -> Unit,
) {
    val track = state.track ?: return
    val itemId = state.queue.currentItem?.itemId
    var isDragging by remember(itemId) { mutableStateOf(false) }
    var dragFraction by remember(itemId) { mutableFloatStateOf(0f) }

    val durationMs = state.durationMs.coerceAtLeast(0L)
    val canSeek = durationMs > 0L && state.status in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)
    val currentFraction = if (isDragging) {
        dragFraction
    } else if (durationMs > 0L) {
        (state.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = track.title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = listOfNotNull(track.artist, track.album).joinToString(" · "),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                // 实际交付音质与流信息
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        val actualText = state.actualQualityDisplay() ?: if (state.status == PlaybackStatus.LOADING) "检测中…" else "待播放"
                        val requestedText = state.requestedQuality?.label ?: "-"
                        Text(
                            text = "实际档位：$actualText",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Spacer(Modifier.height(4.dp))
                        val formatInfo = buildList {
                            add("请求偏好：$requestedText（${state.networkRoute.label}）")
                            if (!state.contentType.isNullOrBlank()) {
                                add(formatAudioMimeLabel(state.contentType))
                            }
                            if (state.contentLengthBytes > 0L) {
                                add(formatMediaBytes(state.contentLengthBytes))
                            }
                        }.joinToString(" · ")
                        Text(
                            text = formatInfo,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        if (!state.notice.isNullOrBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = state.notice,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }

                if (state.status == PlaybackStatus.ERROR && !state.errorDetail.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = state.errorDetail,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(12.dp))

                // 进度条与拖动定位
                key(itemId) {
                    Slider(
                        value = currentFraction,
                        onValueChange = { value ->
                            isDragging = true
                            dragFraction = value
                        },
                        onValueChangeFinished = {
                            if (canSeek && isDragging) {
                                onSeekTo((dragFraction * durationMs).toLong())
                            }
                            isDragging = false
                        },
                        modifier = Modifier.semantics { contentDescription = "播放进度" },
                        enabled = canSeek,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val displayPos = if (isDragging && durationMs > 0L) {
                        (dragFraction * durationMs).toLong()
                    } else {
                        state.positionMs
                    }
                    Text(formatDurationMs(displayPos), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        if (durationMs > 0L) formatDurationMs(durationMs) else "--:--",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = onPrevious,
                        enabled = state.canSkipPrevious,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("上一首") }
                    TextButton(
                        onClick = onNext,
                        enabled = state.canSkipNext,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("下一首") }
                    TextButton(
                        onClick = { onSeekTo((state.positionMs + 10_000L).coerceAtMost(durationMs)) },
                        enabled = canSeek && state.positionMs < durationMs,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("快进 10 秒") }
                }

                Spacer(Modifier.height(10.dp))

                // 播放控制按钮行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.status in setOf(PlaybackStatus.LOADING, PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)) {
                        Button(
                            onClick = onTogglePlayPause,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            val willPlay = if (state.status == PlaybackStatus.LOADING) state.playWhenReady else state.status == PlaybackStatus.PLAYING
                            Text(if (willPlay) "暂停" else "继续播放")
                        }
                    } else {
                        Button(
                            onClick = onRetry,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("重新播放")
                        }
                    }
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("停止")
                    }
                }

                Spacer(Modifier.height(14.dp))

                if (!state.isLocal) {
                    // 本次播放切换音质
                    Text(
                        text = if (serverSupportsTranscode) {
                            "切换本次播放音质"
                        } else {
                            "切换本次播放音质（该后台未开启在线转码，低码率将提示确认回退）"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (quality in AudioQuality.DISPLAY_ORDER) {
                            val selected = state.selectedQuality == quality
                            if (selected) {
                                Button(
                                    onClick = { onSelectQuality(quality) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text(quality.shortLabel, fontSize = 12.sp)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSelectQuality(quality) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text(quality.shortLabel, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("收起")
            }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = onOpenLyrics,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("歌词") }
                TextButton(
                    onClick = onOpenQueue,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("播放队列") }
            }
        },
    )
}

/**
 * 超预算音质回退确认弹窗：
 * 当请求的压缩档位不可用（409 transcode_disabled / 503 transcode_busy / transcode_failed）
 * 且回退至原音会超出用户当前音质流量预算时，必须先经用户明确确认再播放。
 */
@Composable
fun QualityFallbackConfirmDialog(
    pending: FallbackConfirmation,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("确认超预算回退音质") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "曲目：${pending.track.title} · ${pending.track.artist}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "当前请求档位为 ${pending.requestedQuality.label}，但${pending.reasonDetail}。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        val formatLabel = formatAudioMimeLabel(pending.fallbackContentType)
                        val sizeLabel = formatMediaBytes(pending.fallbackBytes)
                        Text(
                            text = "若回退至 ${pending.fallbackQuality.label}（$formatLabel · $sizeLabel），将超出您当前选择的音质流量预算。",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("确认使用${pending.fallbackQuality.shortLabel}播放")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("取消")
            }
        },
    )
}

/**
 * 本机独立音质偏好卡片（Wi-Fi / 蜂窝网络 / 下载三种独立偏好）。
 */
@Composable
fun QualityPreferencesCard(
    preferences: QualityPreferences,
    currentRoute: NetworkRoute,
    serverSupportsTranscode: Boolean,
    onUpdatePreferences: (QualityPreferences) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "本机音质偏好",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "当前网络：${currentRoute.label}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (serverSupportsTranscode) {
                    "当前后台支持在线 AAC 转码，按网络环境独立生效。"
                } else {
                    "当前后台未开启在线转码；选定压缩档位若无法直传，回退原音前会先请您确认。"
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            QualityRowSelector(
                label = "Wi-Fi 播放",
                selected = preferences.wifi,
                onSelect = { onUpdatePreferences(preferences.copy(wifi = it)) },
            )
            Spacer(Modifier.height(8.dp))
            QualityRowSelector(
                label = "蜂窝网络播放",
                selected = preferences.cellular,
                onSelect = { onUpdatePreferences(preferences.copy(cellular = it)) },
            )
            Spacer(Modifier.height(8.dp))
            QualityRowSelector(
                label = "离线下载",
                selected = preferences.download,
                onSelect = { onUpdatePreferences(preferences.copy(download = it)) },
            )
        }
    }
}

@Composable
private fun QualityRowSelector(
    label: String,
    selected: AudioQuality,
    onSelect: (AudioQuality) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "$label：${selected.label}",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (q in AudioQuality.DISPLAY_ORDER) {
                if (q == selected) {
                    Button(
                        onClick = {},
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(q.shortLabel, fontSize = 12.sp)
                    }
                } else {
                    OutlinedButton(
                        onClick = { onSelect(q) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(q.shortLabel, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
