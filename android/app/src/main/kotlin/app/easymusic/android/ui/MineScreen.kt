package app.easymusic.android.ui

import PlaylistSummary
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import app.easymusic.android.ui.components.EmeraldVinylPlaceholder
import app.easymusic.android.ui.components.PlaylistArtwork
import app.easymusic.android.ui.components.rememberPlaylistCover

/**
 * 「我的」首页（ADR 0012 定稿：方向二无文字顶栏 + 方向四极简目录与双列封面架）：
 * - 顶栏：左侧留白，右侧「＋」新建歌单（离线态切换为「离线」胶囊）+ 小圆头像（点开账号与设置）；
 * - 正文上：3 条无外框细线目录行（我喜欢的音乐 / 离线下载 / 播放历史）；
 * - 正文下：「歌单」+「全部 ›」，下方直接平铺 2 列无外框圆角封面架。
 */
@Composable
internal fun MineScreen(
    displayName: String,
    isOffline: Boolean,
    isReauthRequired: Boolean,
    favoritesEnabled: Boolean,
    favoritesLoaded: Boolean,
    favoritesCount: Int,
    downloadsEnabled: Boolean,
    downloadsCount: Int,
    playlistsEnabled: Boolean,
    playlists: List<PlaylistSummary>,
    playlistsLoading: Boolean,
    playlistsFailed: Boolean,
    onOpenFavorites: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenAllPlaylists: () -> Unit,
    onOpenPlaylistDetail: (String) -> Unit,
    onCreatePlaylist: () -> Unit,
    onOpenSettings: () -> Unit,
    onReauthClick: () -> Unit,
    onRetryPlaylists: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val fallbackInitial = stringResource(R.string.mine_avatar_fallback)
    val avatarInitial = displayName.trim().firstOrNull()?.toString() ?: fallbackInitial
    val settingsCd = stringResource(R.string.mine_account_and_settings)
    val canBrowsePlaylists = !isOffline && !isReauthRequired && playlistsEnabled
    val canCreatePlaylist = canBrowsePlaylists

    Column(modifier = modifier.fillMaxWidth()) {
        // 方向二无文字顶栏：左侧留白，右侧「＋」（或离线胶囊）+ 小圆头像
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))

            if (isOffline) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.secondaryContainer,
                    modifier = Modifier.padding(end = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cloud_off),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = colors.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.home_offline_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            } else if (canCreatePlaylist) {
                IconButton(
                    onClick = onCreatePlaylist,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_add),
                        contentDescription = stringResource(R.string.a11y_playlist_create),
                        modifier = Modifier.size(24.dp),
                        tint = colors.onBackground,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = settingsCd }
                    .clickable(role = Role.Button, onClick = onOpenSettings),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (!isReauthRequired) colors.primary.copy(alpha = 0.14f)
                            else colors.surfaceContainerHighest,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = avatarInitial,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (!isReauthRequired) colors.primary else colors.onSurfaceVariant,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // 会话待重验轻提示条（安全异常仍显式可见）
        if (isReauthRequired) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.mine_playlists_reauth_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onReauthClick,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.mine_reauth_action),
                            color = colors.onErrorContainer,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // 方向四：3 条无外框极简目录行（细线分隔）
        val favoritesUsable = !isOffline && !isReauthRequired && favoritesEnabled
        MineDirectoryRow(
            iconRes = R.drawable.ic_favorite_outline,
            label = stringResource(R.string.mine_dir_favorites),
            countText = if (favoritesUsable && favoritesLoaded && favoritesCount > 0) "$favoritesCount" else null,
            accent = favoritesUsable,
            enabled = favoritesUsable,
            onClick = onOpenFavorites,
        )
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))
        MineDirectoryRow(
            iconRes = R.drawable.download,
            label = stringResource(R.string.mine_dir_downloads),
            countText = if (downloadsEnabled && downloadsCount > 0) "$downloadsCount" else null,
            accent = downloadsEnabled,
            enabled = downloadsEnabled,
            onClick = onOpenDownloads,
        )
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))
        MineDirectoryRow(
            iconRes = R.drawable.ic_history,
            label = stringResource(R.string.mine_dir_history),
            countText = null,
            accent = downloadsEnabled,
            enabled = downloadsEnabled,
            onClick = onOpenHistory,
        )

        Spacer(Modifier.height(22.dp))

        // 方向四下半区：「歌单」标题 + 「全部 ›」
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.mine_section_playlists),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onBackground,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (playlistsEnabled && !isReauthRequired) {
                TextButton(
                    onClick = onOpenAllPlaylists,
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.mine_action_all),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_right),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
        }

        when {
            !playlistsEnabled -> {
                Text(
                    text = stringResource(R.string.mine_playlists_disabled_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
            isOffline || isReauthRequired -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceContainer.copy(alpha = 0.7f))
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_cloud_off),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = colors.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            if (isOffline) R.string.mine_playlists_offline_hint
                            else R.string.mine_playlists_reauth_hint,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            playlistsFailed -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.mine_playlists_failed),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onRetryPlaylists,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.home_reload))
                    }
                }
            }
            playlistsLoading && playlists.isEmpty() -> {
                Text(
                    text = stringResource(R.string.mine_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            playlists.isEmpty() -> {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(modifier = Modifier.size(72.dp).clip(RoundedCornerShape(16.dp))) {
                        EmeraldVinylPlaceholder(modifier = Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.mine_playlists_empty_short),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onCreatePlaylist,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.a11y_playlist_create))
                    }
                }
            }
            else -> {
                // 直接平铺在画布上的无外框 2 列圆角封面架
                val rows = playlists.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    rows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            pair.forEach { playlist ->
                                MinePlaylistShelfCard(
                                    playlist = playlist,
                                    onClick = { onOpenPlaylistDetail(playlist.id) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MineDirectoryRow(
    @DrawableRes iconRes: Int,
    label: String,
    countText: String?,
    accent: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = when {
                !enabled -> colors.onSurfaceVariant.copy(alpha = 0.45f)
                accent -> colors.primary
                else -> colors.onBackground
            },
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = if (enabled) colors.onBackground else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (countText != null) {
            Text(
                text = countText,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = colors.onSurfaceVariant.copy(alpha = 0.55f),
        )
    }
}

@Composable
private fun MinePlaylistShelfCard(
    playlist: PlaylistSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val cover = rememberPlaylistCover(
        playlistId = playlist.id,
        version = playlist.version,
        hasCover = playlist.hasCover,
        maxSidePx = 384,
    )
    val subText = stringResource(
        when {
            !playlist.owned && playlist.subscribed -> R.string.mine_playlist_subscribed_badge
            playlist.public -> R.string.a11y_public
            else -> R.string.a11y_private
        },
    )
    val openLabel = stringResource(R.string.mine_playlist_open_cd, playlist.title)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onClick)
            .padding(bottom = 4.dp),
    ) {
        PlaylistArtwork(
            cover = cover,
            cornerRadius = 14.dp,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = playlist.title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = subText,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
