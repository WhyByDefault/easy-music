package app.easymusic.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.easymusic.android.R
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus

/** 首页只显示当前服务与账号的播放状态，由上层处理导航、切换与播放调度。 */
@Composable
internal fun HomeScreen(
    playback: PlaybackState?,
    onResume: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenLibrary: () -> Unit,
    downloadsAvailable: Boolean,
    serverName: String,
    accountLabel: String,
    modifier: Modifier = Modifier,
    canResume: Boolean = true,
) {
    val track = playback?.queue?.currentItem
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.nav_home),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
        Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.home_current_server),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(serverName, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.home_current_account),
                    modifier = Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(accountLabel, style = MaterialTheme.typography.bodyLarge)
            }
        }

        Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.home_listening),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                if (playback == null || track == null) {
                    Text(
                        stringResource(R.string.home_empty_queue),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(track.title, style = MaterialTheme.typography.bodyLarge)
                    if (track.artist.isNotBlank()) {
                        Text(track.artist, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val position = formatDurationMs(playback.queue.positionMs)
                    val duration = playback.queue.durationMs
                    Text(
                        if (duration > 0L) stringResource(
                            R.string.home_position_duration, position, formatDurationMs(duration),
                        ) else stringResource(R.string.home_position, position),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    when (playback.status) {
                        PlaybackStatus.PLAYING ->
                            Text(stringResource(R.string.home_now_playing), color = MaterialTheme.colorScheme.primary)
                        PlaybackStatus.LOADING ->
                            Text(stringResource(R.string.home_loading_audio), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PlaybackStatus.PAUSED, PlaybackStatus.COMPLETED, PlaybackStatus.IDLE, PlaybackStatus.ERROR -> {
                            val action = when (playback.status) {
                                PlaybackStatus.COMPLETED -> R.string.home_replay
                                PlaybackStatus.ERROR -> R.string.home_retry
                                else -> R.string.home_resume
                            }
                            if (!canResume) {
                                Text(
                                    stringResource(R.string.home_offline_unavailable),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = onResume,
                                enabled = canResume,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text(stringResource(action)) }
                        }
                        PlaybackStatus.AWAITING_FALLBACK_CONFIRM -> Unit
                    }
                }
            }
        }

        OutlinedButton(onClick = onOpenLibrary, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.home_browse_library))
        }
        if (downloadsAvailable) {
            OutlinedButton(onClick = onOpenDownloads, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.home_open_downloads))
            }
        }
    }
}
