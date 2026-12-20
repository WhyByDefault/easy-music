package app.easymusic.android.ui

import PlaylistSummary
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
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

/**
 * 首页（遵循 M0-H bar.png 基线）：
 * - 顶部统一搜索胶囊与离线下载入口；
 * - 4 频道滑动 Tab（推荐 / 新歌 / 歌单 / 电台），由真实曲库、收藏、歌单与播放历史驱动；
 * - 有可恢复队列时以紧凑续播卡融入首屏，无可用数据时清晰区分加载中、离线不可播与空态。
 */
@Composable
internal fun HomeScreen(
    playback: PlaybackState?,
    catalogTracks: List<PlaybackTrack>,
    playlists: List<PlaylistSummary>,
    recentTracks: List<PlaybackTrack>,
    favoriteTrackIds: Set<String>,
    completeIds: Set<String>,
    isLoading: Boolean,
    isOffline: Boolean,
    canFavorite: Boolean,
    favoriteBusyIds: Set<String>,
    canAddToPlaylist: Boolean,
    onSearchClick: () -> Unit,
    onResume: () -> Unit,
    onPlayTrack: (tracks: List<PlaybackTrack>, index: Int) -> Unit,
    onToggleFavorite: (String, String) -> Unit,
    onAddToPlaylist: (PlaybackTrack) -> Unit,
    onOpenPlaylists: () -> Unit,
    onOpenFeed: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenLibrary: () -> Unit,
    downloadsAvailable: Boolean,
    serverName: String,
    accountLabel: String,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    canResume: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val muted = colors.onSurfaceVariant
    var channel by rememberSaveable { mutableIntStateOf(0) }
    var rotate by rememberSaveable { mutableIntStateOf(0) }
    val channelNames = listOf("推荐", "新歌", "歌单", "电台")

    fun isPlayable(track: PlaybackTrack): Boolean = !isOffline || track.trackId in completeIds

    Column(modifier = modifier.fillMaxWidth()) {
        WorkspaceSearchTopBar(
            isOffline = isOffline,
            onSearchClick = onSearchClick,
            onOpenDownloads = onOpenDownloads,
            downloadsAvailable = downloadsAvailable,
        )

        Text(
            text = stringResource(R.string.home_active_context, serverName, accountLabel),
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )

        Spacer(Modifier.height(6.dp))

        // 4 频道胶囊滑块 Tab（210 ms 过渡，尊重减少动画）
        val sliderOffset by animateDpAsState(
            targetValue = (channel * 74).dp,
            animationSpec = if (reduceMotion) snap() else tween(210),
            label = "频道滑块",
        )
        Box(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 6.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = sliderOffset)
                    .size(width = 68.dp, height = 36.dp)
                    .background(
                        color = colors.primaryContainer,
                        shape = RoundedCornerShape(50),
                    ),
            )
            Row {
                channelNames.forEachIndexed { index, name ->
                    val selected = channel == index
                    val ink by animateColorAsState(
                        targetValue = if (selected) colors.onPrimaryContainer else muted,
                        animationSpec = if (reduceMotion) snap() else tween(175),
                        label = "频道文字颜色",
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 74.dp, height = 48.dp)
                            .selectable(
                                selected = selected,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Tab,
                            ) {
                                channel = index
                                rotate = 0
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = name,
                            fontSize = 16.sp,
                            color = ink,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }

        // 有可恢复队列时以紧凑续播条融入首屏（保留中英文语义与离线拦截）
        val queueTrack = playback?.queue?.currentItem
        if (playback != null && queueTrack != null && playback.status != PlaybackStatus.PLAYING) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                shape = RoundedCornerShape(14.dp),
                color = colors.surface,
            ) {
                val largeFont = LocalDensity.current.fontScale >= 1.5f
                val showResumeAction = playback.status != PlaybackStatus.LOADING &&
                    playback.status != PlaybackStatus.AWAITING_FALLBACK_CONFIRM
                val actionLabel = when (playback.status) {
                    PlaybackStatus.COMPLETED -> R.string.home_replay
                    PlaybackStatus.ERROR -> R.string.home_retry
                    else -> R.string.home_resume
                }
                val resumeAction: @Composable () -> Unit = {
                    Button(
                        onClick = onResume,
                        enabled = canResume,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(21.dp),
                    ) {
                        Text(stringResource(actionLabel), fontSize = 12.sp)
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${stringResource(R.string.home_listening)} · ${queueTrack.title}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface,
                                maxLines = if (largeFont) 3 else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val position = formatDurationMs(playback.queue.positionMs)
                            val duration = playback.queue.durationMs
                            val posLine = if (duration > 0L) {
                                stringResource(R.string.home_position_duration, position, formatDurationMs(duration))
                            } else {
                                stringResource(R.string.home_position, position)
                            }
                            Text(
                                text = if (playback.status == PlaybackStatus.LOADING) {
                                    stringResource(R.string.home_loading_audio)
                                } else {
                                    posLine
                                },
                                fontSize = 12.sp,
                                color = muted,
                            )
                            if (!canResume) {
                                Text(
                                    text = stringResource(R.string.home_offline_unavailable),
                                    fontSize = 12.sp,
                                    color = muted,
                                )
                            }
                        }
                        if (!largeFont && showResumeAction) {
                            Spacer(Modifier.width(10.dp))
                            resumeAction()
                        }
                    }
                    // 大字体下续播信息占用完整行宽，按钮顺延，避免曲名和时间相互挤压。
                    if (largeFont && showResumeAction) {
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.align(Alignment.End)) {
                            resumeAction()
                        }
                    }
                }
            }
        }

        // 频道内容区（全部由真实曲库、收藏、歌单和播放历史驱动）
        AnimatedContent(
            targetState = channel,
            transitionSpec = {
                if (reduceMotion) {
                    fadeIn(snap()) togetherWith fadeOut(snap())
                } else {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(200)) { dir * it / 6 } + fadeIn(tween(175))) togetherWith
                        (slideOutHorizontally(tween(180)) { -dir * it / 6 } + fadeOut(tween(120)))
                }
            },
            label = "首页频道内容",
        ) { section ->
            val sectionTracks = remember(section, catalogTracks, recentTracks, favoriteTrackIds) {
                when (section) {
                    1 -> catalogTracks.reversed()
                    2 -> catalogTracks.sortedByDescending { it.trackId in favoriteTrackIds }
                    3 -> (recentTracks + catalogTracks).distinctBy { it.trackId }
                    else -> catalogTracks
                }
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                if (isLoading && sectionTracks.isEmpty() && playlists.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                } else if (sectionTracks.isEmpty() && (section != 2 || playlists.isEmpty())) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surface,
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (isOffline) "当前离线且暂无已下载曲目" else stringResource(R.string.home_empty_queue),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onOpenLibrary,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.home_browse_library))
                                }
                                if (downloadsAvailable) {
                                    OutlinedButton(
                                        onClick = onOpenDownloads,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.home_open_downloads))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // 1. 顶部横向 158x202dp 渐变大图卡（真实曲目或歌单驱动）
                    val heroLabels = listOf(
                        listOf("为你推荐", "每日精选", "随心听"),
                        listOf("新鲜上架", "曲库新声", "近期入库"),
                        listOf("我的歌单", stringResource(R.string.a11y_home_favorite_ideas), "公开订阅"),
                        listOf("随心漫游", "最近常听", "曲库电台"),
                    )[section]
                    val heroGradients = listOf(
                        listOf(Color(0xFF284B45), Color(0xFF142422)),
                        listOf(Color(0xFF3E3B56), Color(0xFF1C1B28)),
                        listOf(Color(0xFF4B3D30), Color(0xFF201A15)),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        heroLabels.forEachIndexed { cardIndex, cardTitle ->
                            val track = sectionTracks.getOrNull(cardIndex % sectionTracks.size.coerceAtLeast(1))
                            val available = track != null && isPlayable(track)
                            val gradient = heroGradients[(cardIndex + section) % heroGradients.size]
                            Box(
                                modifier = Modifier
                                    .width(158.dp)
                                    .height(202.dp)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(Brush.verticalGradient(gradient))
                                    .clickable {
                                        when {
                                            section == 2 && playlists.isNotEmpty() -> onOpenPlaylists()
                                            section == 3 && cardIndex == 0 -> onOpenFeed()
                                            track != null -> {
                                                val idx = sectionTracks.indexOfFirst { it.trackId == track.trackId }.coerceAtLeast(0)
                                                onPlayTrack(sectionTracks, idx)
                                            }
                                            else -> onOpenLibrary()
                                        }
                                    },
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (section == 2) R.drawable.playlist_play_round else R.drawable.album_light,
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(56.dp),
                                    tint = Color.White.copy(alpha = 0.16f),
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                0f to Color.Black.copy(alpha = 0.36f),
                                                0.48f to Color.Transparent,
                                                1f to Color.Black.copy(alpha = 0.62f),
                                            ),
                                        ),
                                )
                                Text(
                                    text = cardTitle,
                                    modifier = Modifier.padding(12.dp),
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 6.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val subLabel = when {
                                        section == 2 && playlists.isNotEmpty() -> {
                                            playlists[cardIndex % playlists.size].title
                                        }
                                        track == null -> "浏览曲库"
                                        !available -> "未下载"
                                        else -> track.title
                                    }
                                    Text(
                                        text = subLabel,
                                        modifier = Modifier.weight(1f),
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Box(
                                        modifier = Modifier.size(40.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (track != null && !available) {
                                            Text("不可播", color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp)
                                        } else {
                                            Icon(
                                                painter = painterResource(R.drawable.play_arrow_round),
                                                contentDescription = "播放",
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .background(Color.White, RoundedCornerShape(50))
                                                    .padding(4.dp),
                                                tint = Color.Black,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 2. 「今天听点不一样的」+ 换一组 + 最多 3 首歌曲行
                    if (sectionTracks.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        val listHeadings = listOf(stringResource(R.string.a11y_home_recommendations), stringResource(R.string.a11y_home_new_tracks), stringResource(R.string.a11y_home_playlist_tracks), stringResource(R.string.a11y_home_discover))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = listHeadings[section],
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() },
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onBackground,
                            )
                            IconButton(
                                onClick = { rotate++ },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.a11y_refresh),
                                    tint = colors.onBackground,
                                )
                            }
                        }

                        val displayCount = minOf(3, sectionTracks.size)
                        val startOffset = (rotate * 3) % sectionTracks.size
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            repeat(displayCount) { offset ->
                                val idx = (startOffset + offset) % sectionTracks.size
                                val track = sectionTracks[idx]
                                val available = isPlayable(track)
                                val isCurrent = playback?.track?.trackId == track.trackId && playback.status == PlaybackStatus.PLAYING
                                val subtitle = buildString {
                                    append(track.artist)
                                    if (isCurrent) append(" · ").append(stringResource(R.string.home_now_playing))
                                    else if (!available) append(" · 离线不可播")
                                    else if (track.trackId in completeIds) append(" · 已下载")
                                }
                                EasyMusicTrackRow(
                                    title = track.title,
                                    subtitle = subtitle,
                                    onClick = { onPlayTrack(sectionTracks, idx) },
                                    isCurrentPlaying = isCurrent,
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
                                            iconSizeDp = 22,
                                        )
                                    }
                                    if (canAddToPlaylist) {
                                        IconButton(
                                            onClick = { onAddToPlaylist(track) },
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Add,
                                                contentDescription = stringResource(R.string.a11y_add_playlist, track.title),
                                                tint = muted,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 3. 「换个地方听音乐」横向 122dp 方形卡
                        Spacer(Modifier.height(16.dp))
                        val shelfHeadings = listOf(stringResource(R.string.a11y_home_more), stringResource(R.string.a11y_home_more_new), stringResource(R.string.a11y_home_favorite_ideas), stringResource(R.string.a11y_home_radio))
                        Text(
                            text = shelfHeadings[section],
                            modifier = Modifier
                                .padding(vertical = 8.dp)
                                .semantics { heading() },
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onBackground,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val shelfCount = minOf(4, sectionTracks.size)
                            repeat(shelfCount) { k ->
                                val idx = (startOffset + k + 1) % sectionTracks.size
                                val track = sectionTracks[idx]
                                val available = isPlayable(track)
                                Column(
                                    modifier = Modifier
                                        .width(122.dp)
                                        .clickable(enabled = available) { onPlayTrack(sectionTracks, idx) },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(122.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.surfaceVariant)
                                            .alpha(if (available) 1f else 0.45f),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.album_light),
                                            contentDescription = null,
                                            modifier = Modifier.size(40.dp),
                                            tint = muted,
                                        )
                                    }
                                    if (!available) {
                                        Text("离线不可播", fontSize = 11.sp, color = muted)
                                    }
                                    Text(
                                        text = track.title,
                                        modifier = Modifier.padding(top = 6.dp),
                                        fontSize = 14.sp,
                                        color = colors.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        // 4. 「继续探索」底部 2 列探索卡
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "继续探索",
                            modifier = Modifier
                                .padding(vertical = 8.dp)
                                .semantics { heading() },
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onBackground,
                        )
                        val exploreCount = minOf(2, sectionTracks.size)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            repeat(exploreCount) { col ->
                                val idx = (startOffset + col) % sectionTracks.size
                                val track = sectionTracks[idx]
                                val available = isPlayable(track)
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(enabled = available) { onPlayTrack(sectionTracks, idx) },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1.28f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(colors.surfaceVariant)
                                            .alpha(if (available) 1f else 0.45f),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.album_light),
                                            contentDescription = null,
                                            modifier = Modifier.size(44.dp),
                                            tint = muted,
                                        )
                                    }
                                    Text(
                                        text = track.title,
                                        modifier = Modifier.padding(top = 6.dp),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (available) track.artist else "离线不可播",
                                        fontSize = 12.sp,
                                        color = muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (exploreCount == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}
