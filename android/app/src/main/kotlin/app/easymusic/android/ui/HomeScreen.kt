package app.easymusic.android.ui

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.ui.components.EasyMusicTrackRow
import app.easymusic.android.ui.components.rememberTrackCover

/**
 * 首页与曲库共用的 M0-H 顶栏：搜索胶囊 + 离线标识（离线态显示）+ 右侧离线下载入口。
 */
@Composable
internal fun WorkspaceSearchTopBar(
    isOffline: Boolean,
    onSearchClick: () -> Unit,
    onOpenDownloads: () -> Unit,
    downloadsAvailable: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val searchLabel = stringResource(R.string.home_search_library)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.onBackground.copy(alpha = 0.055f))
                .clickable(onClickLabel = searchLabel, onClick = onSearchClick)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.home_search_hint),
                fontSize = 15.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isOffline) {
            Text(
                text = stringResource(R.string.home_offline_label),
                modifier = Modifier.padding(start = 10.dp),
                color = colors.onSurfaceVariant,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        if (downloadsAvailable) {
            IconButton(
                onClick = onOpenDownloads,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.download),
                    contentDescription = stringResource(R.string.home_open_downloads),
                    modifier = Modifier.size(24.dp),
                    tint = colors.onBackground,
                )
            }
        }
    }
}

@Composable
internal fun HomeScreen(
    accountLabel: String,
    playback: PlaybackState?,
    catalogTracks: List<PlaybackTrack>,
    recentTracks: List<PlaybackTrack>,
    favoriteTrackIds: Set<String>,
    completeIds: Set<String>,
    isLoading: Boolean,
    catalogFailed: Boolean,
    historyFailed: Boolean,
    isOffline: Boolean,
    canFavorite: Boolean,
    favoriteBusyIds: Set<String>,
    canAddToPlaylist: Boolean,
    onSearchClick: () -> Unit,
    onPlayTrack: (tracks: List<PlaybackTrack>, index: Int, section: String) -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onAddToPlaylist: (PlaybackTrack) -> Unit,
    onOpenFavorites: (() -> Unit)?,
    onOpenPlaylists: (() -> Unit)?,
    onOpenDownloads: () -> Unit,
    onOpenLibrary: () -> Unit,
    onRetry: () -> Unit,
    downloadsAvailable: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val muted = colors.onSurfaceVariant
    val currentId = playback?.track?.trackId
    val selection = remember(catalogTracks, recentTracks, currentId) {
        homeCatalogSelection(catalogTracks, recentTracks, currentId)
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WorkspaceSearchTopBar(isOffline, onSearchClick, onOpenDownloads, downloadsAvailable)
        Text(accountLabel, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onOpenFavorites != null || onOpenPlaylists != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                onOpenFavorites?.let {
                    OutlinedButton(it, Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.home_favorites))
                    }
                }
                onOpenPlaylists?.let {
                    OutlinedButton(it, Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.home_playlists))
                    }
                }
            }
        }
        if (catalogFailed || historyFailed) {
            HomeLoadFailure(
                label = stringResource(
                    when {
                        catalogFailed && historyFailed -> R.string.home_load_failed
                        catalogFailed -> R.string.home_catalog_failed
                        else -> R.string.home_history_failed
                    },
                ),
                onRetry = onRetry,
            )
        }
        if (recentTracks.isNotEmpty()) {
            HomeHeading(stringResource(R.string.home_recent_tracks))
            RecentTrackGallery(recentTracks, isOffline, completeIds) { onPlayTrack(recentTracks, it, "recent") }
        }
        if (selection.isNotEmpty()) {
            HomeHeading(stringResource(R.string.home_catalog_selection))
            Column {
                selection.forEachIndexed { index, track ->
                    val available = !isOffline || track.trackId in completeIds
                    val playing = track.trackId == currentId && playback?.status == PlaybackStatus.PLAYING
                    val status = when {
                        playing -> stringResource(R.string.home_now_playing)
                        !available -> stringResource(R.string.home_status_offline_unplayable)
                        track.trackId in completeIds -> stringResource(R.string.home_status_downloaded)
                        else -> ""
                    }
                    EasyMusicTrackRow(
                        title = track.title,
                        subtitle = listOf(track.artist, status).filter { it.isNotBlank() }.joinToString(" · "),
                        cover = rememberTrackCover(track.trackId, track.coverId, maxSidePx = 256),
                        onClick = { onPlayTrack(selection, index, "catalog") },
                        isCurrentPlaying = playing,
                        isUnavailable = !available,
                    ) {
                        if (canFavorite) {
                            FavoriteHeartButton(
                                trackTitle = track.title,
                                isFavorite = track.trackId in favoriteTrackIds,
                                enabled = track.trackId !in favoriteBusyIds,
                                onClick = { onToggleFavorite(track.trackId, track.title) },
                                reduceMotion = reduceMotion,
                                inactiveTint = muted,
                                favoriteTint = colors.primary,
                                iconSizeDp = 22,
                            )
                        }
                        if (canAddToPlaylist) {
                            IconButton(onClick = { onAddToPlaylist(track) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Default.Add, stringResource(R.string.a11y_add_playlist, track.title), tint = muted)
                            }
                        }
                    }
                }
            }
        }
        if (isLoading && recentTracks.isEmpty() && selection.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (recentTracks.isEmpty() && selection.isEmpty() && !catalogFailed && !historyFailed) {
            Text(
                stringResource(
                    when {
                        catalogTracks.isNotEmpty() -> R.string.home_no_other_tracks
                        isOffline -> R.string.home_offline_empty
                        else -> R.string.home_catalog_empty
                    },
                ),
                color = muted,
            )
            OutlinedButton(onClick = if (isOffline && downloadsAvailable) onOpenDownloads else onOpenLibrary) {
                Text(stringResource(if (isOffline && downloadsAvailable) R.string.home_open_downloads else R.string.home_browse_library))
            }
        }
    }
}

@Composable
internal fun HomeLoadFailure(label: String, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        TextButton(onRetry, Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.home_reload))
        }
    }
}

@Composable
private fun HomeHeading(label: String) {
    Text(label, Modifier.semantics { heading() }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun RecentTrackGallery(
    tracks: List<PlaybackTrack>,
    isOffline: Boolean,
    completeIds: Set<String>,
    onPlay: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        tracks.forEachIndexed { index, track ->
            key(track.trackId) {
                val cover = rememberTrackCover(track.trackId, track.coverId, maxSidePx = 384)
                Column(
                    Modifier.width(126.dp).clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) { onPlay(index) },
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier.size(126.dp).clip(RoundedCornerShape(14.dp)).background(colors.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (cover != null) {
                            Image(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(painterResource(R.drawable.album_light), null, Modifier.size(38.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                    Text(track.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (isOffline && track.trackId !in completeIds) stringResource(R.string.home_status_offline_unplayable) else track.artist,
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
