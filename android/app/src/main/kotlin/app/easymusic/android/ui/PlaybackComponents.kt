package app.easymusic.android.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.FallbackConfirmation
import app.easymusic.android.playback.NetworkRoute
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.QualityPreferences
import app.easymusic.android.playback.formatAudioMimeLabel
import app.easymusic.android.playback.formatMediaBytes
import app.easymusic.android.ui.components.TrackCoverThumbnail
import app.easymusic.android.ui.components.extractCoverTone
import java.util.Locale

/** 首页、曲库和我的共享播放入口。 */
@Composable
fun MiniPlayerBar(
    state: PlaybackState,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onOpenQueue: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    coverBitmap: ImageBitmap? = null,
    hideCover: Boolean = false,
    expandModifier: Modifier = Modifier,
    horizontalSwipeModifier: Modifier = Modifier,
    showFavorite: Boolean = false,
    isFavorite: Boolean = false,
    favoriteBusy: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    currentLyricLine: String? = null,
    unavailable: Boolean = false,
    onOpenDownloads: () -> Unit = {},
    swipePreview: String? = null,
    reduceMotion: Boolean = false,
) {
    val track = state.track ?: return
    val colors = MaterialTheme.colorScheme
    val coverTone = remember(coverBitmap) { coverBitmap?.let(::extractCoverTone) }
    val surface = coverTone?.let { lerp(colors.surface, it, 0.06f) } ?: colors.surface
    val progress = if (state.durationMs > 0L) (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
    val fontScale = LocalDensity.current.fontScale
    val caption = swipePreview ?: when {
        unavailable -> stringResource(R.string.mini_unavailable)
        state.status == PlaybackStatus.AWAITING_FALLBACK_CONFIRM -> stringResource(R.string.mini_confirm)
        state.status == PlaybackStatus.ERROR -> stringResource(R.string.mini_retry)
        state.status == PlaybackStatus.LOADING -> stringResource(
            if (state.playWhenReady) R.string.a11y_audio_loading else R.string.a11y_audio_loading_paused,
        )
        state.status == PlaybackStatus.PAUSED && state.durationMs > 0 ->
            listOf(
                track.artist.takeIf { fontScale < 1.4f && it.isNotBlank() },
                "${formatDurationMs(state.positionMs)} / ${formatDurationMs(state.durationMs)}",
            ).filterNotNull().joinToString(" · ")
        state.status == PlaybackStatus.PLAYING && !currentLyricLine.isNullOrBlank() -> "♪  $currentLyricLine"
        else -> track.artist
    }
    val playing = state.playWhenReady && state.status in setOf(PlaybackStatus.PLAYING, PlaybackStatus.LOADING)
    val (icon, action, onAction) = when {
        unavailable -> Triple(R.drawable.thin_download, R.string.mini_downloads, onOpenDownloads)
        state.status == PlaybackStatus.ERROR -> Triple(R.drawable.thin_retry, R.string.a11y_retry, onRetry)
        state.status == PlaybackStatus.COMPLETED -> Triple(R.drawable.play_arrow_round, R.string.a11y_replay, onRetry)
        state.status == PlaybackStatus.AWAITING_FALLBACK_CONFIRM -> Triple(R.drawable.play_arrow_round, R.string.mini_confirm, onExpand)
        playing -> Triple(R.drawable.pause_round, R.string.a11y_pause, onTogglePlayPause)
        else -> Triple(R.drawable.play_arrow_round, R.string.a11y_play, onTogglePlayPause)
    }
    BoxWithConstraints(modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp)) {
        val compact = maxWidth < 344.dp || fontScale >= 1.4f
        val shape = RoundedCornerShape(18.dp)
        Surface(
            shape = shape,
            color = surface,
            shadowElevation = 5.dp,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
        ) {
            Box {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 66.dp)
                        .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .then(expandModifier).then(horizontalSwipeModifier)
                            .clickable(onClickLabel = stringResource(R.string.a11y_expand), onClick = onExpand),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(46.dp).clip(RoundedCornerShape(11.dp))) {
                            if (!hideCover) {
                                if (coverBitmap == null) {
                                    VinylMissingCoverPlaceholder(isPlaying = false, reduceMotion = true)
                                } else {
                                    TrackCoverThumbnail(cover = coverBitmap, size = 46.dp, cornerRadius = 11.dp)
                                }
                            }
                        }
                        Column(Modifier.padding(start = 10.dp, end = 2.dp)) {
                            Text(track.title, fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (caption.isNotBlank()) {
                                Text(caption, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1,
                                    color = if (state.status == PlaybackStatus.ERROR && !unavailable) colors.error else colors.onSurfaceVariant,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (showFavorite && !compact && !unavailable) {
                        FavoriteHeartButton(track.title, isFavorite, !favoriteBusy, onToggleFavorite,
                            reduceMotion = reduceMotion, inactiveTint = colors.onSurface,
                            favoriteTint = colors.primary, iconSizeDp = 20)
                    }
                    IconButton(onClick = onAction, modifier = Modifier.size(48.dp)) {
                        Box(Modifier.size(34.dp).background(colors.onSurface.copy(alpha = 0.08f), CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(painterResource(icon), stringResource(action), Modifier.size(20.dp))
                            if (state.status == PlaybackStatus.LOADING && !unavailable) {
                                CircularProgressIndicator(modifier = Modifier.fillMaxSize(), strokeWidth = 2.dp)
                            }
                        }
                    }
                    IconButton(onClick = onOpenQueue, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.thin_queue), stringResource(R.string.a11y_queue), Modifier.size(22.dp))
                    }
                }
                if (state.durationMs > 0L) {
                    Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 18.dp, vertical = 4.dp)
                        .fillMaxWidth().height(2.dp).background(colors.outlineVariant, CircleShape)) {
                        Box(Modifier.fillMaxWidth(progress).height(2.dp).background(colors.primary, CircleShape))
                    }
                }
            }
        }
    }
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
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(context.getString(R.string.fix_playback_components_0)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = context.getString(R.string.fix_playback_components_1, (pending.track.title).toString(), (pending.track.artist).toString()),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = context.getString(R.string.fix_playback_components_2, (pending.requestedQuality.label).toString(), (pending.reasonDetail).toString()),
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
                            text = context.getString(R.string.fix_playback_components_3, (pending.fallbackQuality.label).toString(), (formatLabel).toString(), (sizeLabel).toString()),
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
                Text(context.getString(R.string.fix_playback_components_4, (pending.fallbackQuality.shortLabel).toString()))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(context.getString(R.string.fix_playback_components_5))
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
    val context = LocalContext.current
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
                    text = context.getString(R.string.fix_playback_components_6),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = context.getString(R.string.fix_playback_components_7, (currentRoute.label).toString()),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (serverSupportsTranscode) {
                    context.getString(R.string.fix_playback_components_8)
                } else {
                    context.getString(R.string.fix_playback_components_9)
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            QualityRowSelector(
                label = context.getString(R.string.fix_playback_components_10),
                selected = preferences.wifi,
                onSelect = { onUpdatePreferences(preferences.copy(wifi = it)) },
            )
            Spacer(Modifier.height(8.dp))
            QualityRowSelector(
                label = context.getString(R.string.fix_playback_components_11),
                selected = preferences.cellular,
                onSelect = { onUpdatePreferences(preferences.copy(cellular = it)) },
            )
            Spacer(Modifier.height(8.dp))
            QualityRowSelector(
                label = context.getString(R.string.fix_playback_components_12),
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
