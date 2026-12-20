package app.easymusic.android.ui

import androidx.compose.material3.IconToggleButton
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import MemberTrack
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.easymusic.android.R
import app.easymusic.android.lyrics.LyricDocument
import app.easymusic.android.lyrics.LyricText
import app.easymusic.android.lyrics.lyricPosition
import app.easymusic.android.lyrics.seekPositionForLyric
import app.easymusic.android.partition.QueueRepeatMode
import app.easymusic.android.playback.AudioEffectPreset
import app.easymusic.android.playback.AudioEffectState
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.formatAudioMimeLabel
import app.easymusic.android.playback.formatMediaBytes
import app.easymusic.android.ui.components.TrackCoverThumbnail
import app.easymusic.android.ui.components.createBlurredBackdropBitmap
import app.easymusic.android.ui.components.extractCoverTone
import app.easymusic.android.ui.components.rememberTrackCover
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

internal val PlayerSurface = Color(0xFF202223)
internal val LyricAccentDark = Color(0xFF78BAFF)
internal val LyricAccentLight = Color(0xFF0059AC)
internal val LyricFontSizesSp = listOf(16, 18, 20, 22)

internal sealed interface LyricsLoadState {
    data object Loading : LyricsLoadState
    data object Stale : LyricsLoadState
    data class Loaded(val lyrics: LyricDocument) : LyricsLoadState
    data class Failed(val reauthRequired: Boolean = false) : LyricsLoadState
}

internal enum class LyricStyleOption(
    val background: Color,
    val ink: Color,
    val accent: Color,
) {
    FOLLOW_PLAYER(PlayerSurface, Color.White, LyricAccentDark),
    DARK_LIGHTWEIGHT(Color(0xFF16191D), Color.White, LyricAccentDark),
    LIGHT_LIGHTWEIGHT(Color(0xFFF4F5F6), Color(0xFF202124), LyricAccentLight),
}

internal enum class ListeningModeOption(
    val labelRes: Int,
    val descriptionRes: Int,
    val shuffle: Boolean,
    val repeatMode: QueueRepeatMode,
) {
    DEFAULT_ORDER(R.string.a11y_mode_order, R.string.a11y_mode_order_description, false, QueueRepeatMode.OFF),
    LIST_REPEAT(R.string.a11y_mode_repeat, R.string.a11y_mode_repeat_description, false, QueueRepeatMode.ALL),
    RANDOM_ROAM(R.string.a11y_mode_shuffle, R.string.a11y_mode_shuffle_description, true, QueueRepeatMode.ALL),
    SINGLE_LOOP(R.string.a11y_mode_single, R.string.a11y_mode_single_description, false, QueueRepeatMode.ONE);

    companion object {
        fun fromQueue(shuffle: Boolean, repeatMode: QueueRepeatMode): ListeningModeOption = when {
            repeatMode == QueueRepeatMode.ONE -> SINGLE_LOOP
            shuffle -> RANDOM_ROAM
            repeatMode == QueueRepeatMode.ALL -> LIST_REPEAT
            else -> DEFAULT_ORDER
        }
    }
}

internal enum class PlayerBottomSheet {
    LYRIC_TOOLS,
    LYRIC_FONT,
    LYRIC_OFFSET,
    LYRIC_STYLE,
    LISTENING_MODE,
    AUDIO_EFFECT,
    MORE,
    QUALITY,
    SLEEP_TIMER,
}

/**
 * 可复用的收藏心形按钮（迷你条、播放器封面页与歌词页共用）。
 */
@Composable
internal fun FavoriteHeartButton(
    trackTitle: String,
    isFavorite: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    inactiveTint: Color = LocalContentColor.current,
    favoriteTint: Color = MaterialTheme.colorScheme.primary,
    iconSizeDp: Int = 24,
) {
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(isFavorite, reduceMotion) {
        if (isFavorite && !reduceMotion) {
            pulse.snapTo(0.86f)
            pulse.animateTo(1f, spring(0.32f, 500f))
        } else {
            pulse.snapTo(1f)
        }
    }
    val favoriteLabel = stringResource(R.string.a11y_favorite_track, trackTitle)
    IconToggleButton(
        checked = isFavorite,
        onCheckedChange = { onClick() },
        enabled = enabled,
        modifier = modifier
            .size(48.dp)
            .scale(pulse.value),
    ) {
        Icon(
            imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = favoriteLabel,
            modifier = Modifier.size(iconSizeDp.dp),
            tint = when {
                !enabled -> inactiveTint.copy(alpha = 0.38f)
                isFavorite -> favoriteTint
                else -> inactiveTint
            },
        )
    }
}

/**
 * 逐字高亮渲染：依据真实字形边界做水平裁剪着色，支持自动换行与居中对齐。
 */
@Composable
internal fun KaraokeText(
    text: String,
    progress: Float,
    accent: Color,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    fontSizeSp: Int = 18,
    normalColor: Color = Color.White,
    centered: Boolean = false,
) {
    if (text.isEmpty()) return
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (reduceMotion) snap() else tween(160, easing = LinearEasing),
        label = "逐字进度",
    )
    Text(
        text = text,
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val textLayout = layout ?: return@drawWithContent
                if (text.isEmpty() || animatedProgress <= 0f) return@drawWithContent
                if (animatedProgress >= 0.999f) {
                    drawRect(accent, blendMode = BlendMode.SrcIn)
                    return@drawWithContent
                }
                val charProgress = animatedProgress.coerceIn(0f, 0.99999f) * text.length
                val charIndex = charProgress.toInt().coerceIn(0, text.lastIndex)
                val box = textLayout.getBoundingBox(charIndex)
                val row = textLayout.getLineForOffset(charIndex)
                val top = textLayout.getLineTop(row)
                val right = box.left + box.width * (charProgress - charIndex)
                if (row > 0) {
                    clipRect(bottom = top) {
                        drawRect(accent, blendMode = BlendMode.SrcIn)
                    }
                }
                clipRect(top = top, right = right, bottom = textLayout.getLineBottom(row)) {
                    drawRect(accent, blendMode = BlendMode.SrcIn)
                }
            },
        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        onTextLayout = { layout = it },
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp + 8).sp,
        color = normalColor,
        fontWeight = FontWeight.Bold,
    )
}

internal fun computeLineKaraokeProgress(
    line: LyricText,
    momentAtMs: Long,
    nextMomentAtMs: Long,
    lyricTimeMs: Long,
): Float {
    if (line.text.isEmpty()) return 0f
    if (line.words.isNotEmpty()) {
        val wordIndex = line.words.indexOfLast { it.atMs <= lyricTimeMs }
        if (wordIndex < 0) return 0f
        val currentWord = line.words[wordIndex]
        val nextWordAtMs = line.words.getOrNull(wordIndex + 1)?.atMs ?: nextMomentAtMs
        val wordFraction = if (nextWordAtMs > currentWord.atMs) {
            ((lyricTimeMs - currentWord.atMs).toFloat() / (nextWordAtMs - currentWord.atMs).toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        val charCursor = currentWord.start + (currentWord.endExclusive - currentWord.start) * wordFraction
        return (charCursor / line.text.length.toFloat()).coerceIn(0f, 1f)
    }
    val span = (nextMomentAtMs - momentAtMs).coerceAtLeast(1000L)
    return ((lyricTimeMs - momentAtMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
}

/**
 * M0-H 3 页全屏播放器覆盖层（页 0 资料与音质 / 页 1 封面与播放控制 / 页 2 双语逐字歌词），
 * 与「刷歌」模式共用同一外壳，支持连续上拖展开与下拉收起。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullscreenPlayerOverlay(
    playback: PlaybackState,
    fraction: Float,
    screenHeightPx: Int,
    isFeedMode: Boolean,
    feedDirection: Int,
    feedCoverOffsetPx: Float,
    pagerState: PagerState,
    coverBitmap: ImageBitmap?,
    detailTrack: MemberTrack?,
    lyricsState: LyricsLoadState,
    onRetryLyrics: () -> Unit,
    offsetMs: Long,
    lyricStyle: LyricStyleOption,
    fontStep: Int,
    lyricCentered: Boolean,
    showWordTiming: Boolean,
    showBilingual: Boolean,
    isFavorite: Boolean,
    canFavorite: Boolean,
    favoriteBusy: Boolean,
    onToggleFavorite: () -> Unit,
    isDownloaded: Boolean,
    onDownloadClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    audioEffectState: AudioEffectState,
    onOpenSheet: (PlayerBottomSheet) -> Unit,
    onClose: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRetryPlayback: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevious: () -> Unit,
    canPrevious: Boolean,
    onNext: () -> Unit,
    canNext: Boolean,
    onOpenQueue: () -> Unit,
    onPlayQueueItem: (String) -> Unit,
    onCyclePlayMode: () -> Unit,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    feedSwipeModifier: Modifier = Modifier,
    collapseDragModifier: Modifier = Modifier,
) {
    val track = playback.track ?: return
    val scope = rememberCoroutineScope()
    val extractedTone = remember(coverBitmap) { coverBitmap?.let(::extractCoverTone) }
    val blurredBackdrop = remember(coverBitmap) { coverBitmap?.let { createBlurredBackdropBitmap(it) } }
    val baseColor by androidx.compose.animation.animateColorAsState(
        targetValue = extractedTone ?: PlayerSurface,
        animationSpec = if (reduceMotion) snap() else tween(360),
        label = "封面取色",
    )
    val lyricInk = lyricStyle.ink

    fun phase(begin: Float, end: Float): Float = ((fraction - begin) / (end - begin)).coerceIn(0f, 1f)
    val detailsAlpha = if (reduceMotion) 1f else phase(0.16f, 0.82f)
    val controlsAlpha = if (reduceMotion) 1f else phase(0.34f, 0.96f)
    val pageSideOffset = abs(pagerState.currentPage + pagerState.currentPageOffsetFraction - 1f).coerceIn(0f, 1f)

    // 固定顶栏：收起箭头、3 点页指示器、听歌模式入口；在刷歌模式下顶栏区域仍支持下拉收起。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(2f)
            .graphicsLayer {
                translationY = screenHeightPx * (1f - fraction)
                alpha = controlsAlpha
            },
    ) {
        val topInk = if (pagerState.currentPage == 2) lyricInk else Color.White
        CompositionLocalProvider(LocalContentColor provides topInk) {
            Row(
                modifier = Modifier
                    .statusBarsPadding()
                    .fillMaxWidth()
                    .then(collapseDragModifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.a11y_collapse),
                        modifier = Modifier.size(28.dp),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val pageLabels = listOf(
                        stringResource(R.string.a11y_page_details),
                        stringResource(R.string.a11y_page_cover),
                        stringResource(R.string.a11y_page_lyrics),
                    )
                    repeat(3) { index ->
                        val activePage = pagerState.currentPage == index
                        val pillWidth by animateDpAsState(
                            targetValue = if (activePage) 14.dp else 5.dp,
                            animationSpec = if (reduceMotion) snap() else tween(180),
                            label = "页指示器",
                        )
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = pageLabels[index] }
                                .selectable(
                                    selected = activePage,
                                    role = Role.Tab,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    scope.launch {
                                        if (reduceMotion) pagerState.scrollToPage(index)
                                        else pagerState.animateScrollToPage(index)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(width = pillWidth, height = 4.dp)
                                    .background(
                                        color = LocalContentColor.current.copy(alpha = if (activePage) 1f else 0.45f),
                                        shape = RoundedCornerShape(50),
                                    ),
                            )
                        }
                    }
                }

                IconButton(
                    onClick = { onOpenSheet(PlayerBottomSheet.LISTENING_MODE) },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.widgets_light),
                        contentDescription = stringResource(R.string.a11y_listening_mode),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }

    // 主全屏画布与 3 页 HorizontalPager
    Surface(
        color = Color.Transparent,
        contentColor = Color.White,
        modifier = modifier
            .fillMaxSize()
            .zIndex(1f)
            .graphicsLayer {
                translationY = size.height * (1f - fraction)
                clip = true
            }
            .pointerInput(Unit) {
                // 拦截底层点击穿透，避免误触后台工作区
            },
    ) {
        Box(modifier = Modifier.fillMaxSize().background(baseColor)) {
            if (blurredBackdrop != null) {
                Image(
                    bitmap = blurredBackdrop,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.18f
                            scaleY = 1.18f
                            alpha = 0.62f + pageSideOffset * 0.08f
                        },
                    contentScale = ContentScale.Crop,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.26f),
                            0.44f to baseColor.copy(alpha = 0.29f),
                            0.68f to Color.Black.copy(alpha = 0.24f),
                            1f to baseColor.copy(alpha = 0.54f),
                        ),
                    ),
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = fraction >= 0.99f,
            ) { pageIndex ->
                when (pageIndex) {
                    0 -> PlayerDetailsPage(
                        playback = playback,
                        coverBitmap = coverBitmap,
                        detailTrack = detailTrack,
                        onOpenQualitySheet = { onOpenSheet(PlayerBottomSheet.QUALITY) },
                        onPlayQueueItem = onPlayQueueItem,
                    )

                    1 -> PlayerCoverPage(
                        playback = playback,
                        coverBitmap = coverBitmap,
                        baseColor = baseColor,
                        pageSideOffset = pageSideOffset,
                        detailsAlpha = detailsAlpha,
                        controlsAlpha = controlsAlpha,
                        isFeedMode = isFeedMode,
                        feedDirection = feedDirection,
                        feedCoverOffsetPx = feedCoverOffsetPx,
                        coverGestureModifier = if (isFeedMode) feedSwipeModifier else collapseDragModifier,
                        lyricsState = lyricsState,
                        offsetMs = offsetMs,
                        showWordTiming = showWordTiming,
                        showBilingual = showBilingual,
                        isFavorite = isFavorite,
                        canFavorite = canFavorite,
                        favoriteBusy = favoriteBusy,
                        onToggleFavorite = onToggleFavorite,
                        isDownloaded = isDownloaded,
                        onDownloadClick = onDownloadClick,
                        onAddToPlaylistClick = onAddToPlaylistClick,
                        audioEffectState = audioEffectState,
                        onOpenSheet = onOpenSheet,
                        onJumpToLyrics = {
                            scope.launch {
                                if (reduceMotion) pagerState.scrollToPage(2)
                                else pagerState.animateScrollToPage(2)
                            }
                        },
                        onTogglePlayPause = onTogglePlayPause,
                        onRetryPlayback = onRetryPlayback,
                        onSeekTo = onSeekTo,
                        onPrevious = onPrevious,
                        canPrevious = canPrevious,
                        onNext = onNext,
                        canNext = canNext,
                        onOpenQueue = onOpenQueue,
                        onCyclePlayMode = onCyclePlayMode,
                        reduceMotion = reduceMotion,
                    )

                    else -> PlayerLyricsPage(
                        playback = playback,
                        lyricsState = lyricsState,
                        onRetryLyrics = onRetryLyrics,
                        offsetMs = offsetMs,
                        lyricStyle = lyricStyle,
                        fontStep = fontStep,
                        centered = lyricCentered,
                        showWordTiming = showWordTiming,
                        showBilingual = showBilingual,
                        isFavorite = isFavorite,
                        canFavorite = canFavorite,
                        favoriteBusy = favoriteBusy,
                        onToggleFavorite = onToggleFavorite,
                        onSeekTo = onSeekTo,
                        onTogglePlayPause = onTogglePlayPause,
                        onRetryPlayback = onRetryPlayback,
                        onOpenTools = { onOpenSheet(PlayerBottomSheet.LYRIC_TOOLS) },
                        onOpenStyle = { onOpenSheet(PlayerBottomSheet.LYRIC_STYLE) },
                        reduceMotion = reduceMotion,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerDetailsPage(
    playback: PlaybackState,
    coverBitmap: ImageBitmap?,
    detailTrack: MemberTrack?,
    onOpenQualitySheet: () -> Unit,
    onPlayQueueItem: (String) -> Unit,
) {
    val track = playback.track ?: return
    val artists = detailTrack?.metadata?.artists?.value?.joinToString(" / ")?.ifBlank { track.artist } ?: track.artist
    val album = detailTrack?.metadata?.album?.value?.takeIf { it.isNotBlank() } ?: track.album ?: "未知专辑"
    val genre = detailTrack?.metadata?.genre?.value?.takeIf { it.isNotBlank() }
    val actualQuality = playback.actualQualityDisplay()
        ?: if (playback.status == PlaybackStatus.LOADING) "检测中…" else "待播放"
    val requestedQuality = playback.requestedQuality?.label ?: "-"
    val durationText = if (playback.durationMs > 0L) formatDurationMs(playback.durationMs) else "--:--"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding(),
    ) {
        Spacer(Modifier.statusBarsPadding().height(54.dp))
        Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
            Text(
                text = track.title,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = artists,
                modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                fontSize = 15.sp,
                color = Color.White.copy(alpha = 0.82f),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth(0.72f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                if (coverBitmap != null) {
                    Image(
                        bitmap = coverBitmap,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.album_light),
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = Color.White.copy(alpha = 0.45f),
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Text(stringResource(R.string.a11y_page_details), modifier = Modifier.semantics { heading() }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Spacer(Modifier.height(10.dp))

            DetailMetaRow(stringResource(R.string.a11y_artist), artists)
            DetailMetaRow(stringResource(R.string.a11y_album), album)
            if (genre != null) {
                DetailMetaRow(stringResource(R.string.a11y_genre), genre)
            }
            DetailMetaRow(stringResource(R.string.a11y_duration), durationText)
            DetailMetaRow(stringResource(R.string.a11y_actual_quality), actualQuality)
            DetailMetaRow(stringResource(R.string.a11y_requested_quality), "$requestedQuality（${playback.networkRoute.label}）")
            if (!playback.contentType.isNullOrBlank()) {
                val formatLabel = buildString {
                    append(formatAudioMimeLabel(playback.contentType))
                    if (playback.contentLengthBytes > 0L) {
                        append(" · ")
                        append(formatMediaBytes(playback.contentLengthBytes))
                    }
                }
                DetailMetaRow(stringResource(R.string.a11y_audio_stream), formatLabel)
            }
            if (!playback.notice.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = playback.notice,
                    fontSize = 13.sp,
                    color = Color.White.copy(alpha = 0.78f),
                )
            }
            if (!playback.isLocal) {
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onOpenQualitySheet,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.a11y_change_quality), color = LyricAccentDark, fontSize = 14.sp)
                }
            }

            val currentItemId = playback.queue.currentItem?.itemId
            val upcoming = playback.queue.items.filter { it.itemId != currentItemId }.take(6)
            if (upcoming.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))
                Text(stringResource(R.string.a11y_current_queue_tracks), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                Spacer(Modifier.height(8.dp))
                for (item in upcoming) {
                    val queueIndex = playback.queue.items.indexOfFirst { it.itemId == item.itemId } + 1
                    val itemLabel = stringResource(R.string.a11y_queue_item, queueIndex, item.title)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.a11y_queue_play, queueIndex)) { onPlayQueueItem(item.itemId) }
                            .semantics { contentDescription = itemLabel }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val itemCover = rememberTrackCover(item.trackId, item.coverId, maxSidePx = 192)
                        TrackCoverThumbnail(
                            cover = itemCover,
                            size = 44.dp,
                            cornerRadius = 6.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                modifier = Modifier.clearAndSetSemantics {},
                                fontSize = 15.sp,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.artist,
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.68f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            color = Color.White.copy(alpha = 0.65f),
            modifier = Modifier.width(64.dp),
        )
        Text(
            text = value,
            fontSize = 14.sp,
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerCoverPage(
    playback: PlaybackState,
    coverBitmap: ImageBitmap?,
    baseColor: Color,
    pageSideOffset: Float,
    detailsAlpha: Float,
    controlsAlpha: Float,
    isFeedMode: Boolean,
    feedDirection: Int,
    feedCoverOffsetPx: Float,
    coverGestureModifier: Modifier,
    lyricsState: LyricsLoadState,
    offsetMs: Long,
    showWordTiming: Boolean,
    showBilingual: Boolean,
    isFavorite: Boolean,
    canFavorite: Boolean,
    favoriteBusy: Boolean,
    onToggleFavorite: () -> Unit,
    isDownloaded: Boolean,
    onDownloadClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    audioEffectState: AudioEffectState,
    onOpenSheet: (PlayerBottomSheet) -> Unit,
    onJumpToLyrics: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRetryPlayback: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevious: () -> Unit,
    canPrevious: Boolean,
    onNext: () -> Unit,
    canNext: Boolean,
    onOpenQueue: () -> Unit,
    onCyclePlayMode: () -> Unit,
    reduceMotion: Boolean,
) {
    val track = playback.track ?: return
    val itemId = playback.queue.currentItem?.itemId ?: track.trackId
    var isDraggingSlider by remember(itemId) { mutableStateOf(false) }
    var dragFraction by remember(itemId) { mutableFloatStateOf(0f) }

    val durationMs = playback.durationMs.coerceAtLeast(0L)
    val canSeek = durationMs > 0L && playback.status in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)
    val currentFraction = if (isDraggingSlider) {
        dragFraction
    } else if (durationMs > 0L) {
        (playback.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // 大字体额外预留控制区空间，极小屏仍可滚动访问全部操作。
        val controlsHeight = 390.dp + 160.dp * (fontScale - 1f)
        val topScrimHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
            64.dp + 12.dp * (fontScale - 1f)
        val coverHeight = (maxHeight - controlsHeight).coerceIn(minOf(180.dp, maxWidth), maxWidth)
        val extraSpace = (maxHeight - maxWidth - controlsHeight).coerceIn(0.dp, 84.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
        ) {
            // 常规高度保留方形封面，紧凑高度为控制区留出空间。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(coverHeight)
                    .then(coverGestureModifier)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = stringResource(R.string.a11y_open_lyrics),
                        onClick = onJumpToLyrics,
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = (1f - pageSideOffset) * (1f - pageSideOffset)
                            translationY = if (reduceMotion) 0f else feedCoverOffsetPx * 0.30f
                            clip = true
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Black.copy(alpha = 0.36f), Color.Transparent),
                                    startY = 0f,
                                    endY = topScrimHeight.toPx() + 24.dp.toPx(),
                                ),
                            )
                            drawRect(
                                Brush.verticalGradient(
                                    0.58f to Color.Black,
                                    0.79f to Color.Black.copy(alpha = 0.74f),
                                    1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                            if (pageSideOffset > 0f) {
                                val edge = (pageSideOffset * 0.85f).coerceAtMost(0.48f)
                                drawRect(
                                    Brush.horizontalGradient(
                                        0f to Color.Transparent,
                                        edge to Color.Black,
                                        1f - edge to Color.Black,
                                        1f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        },
                ) {
                    AnimatedContent(
                        targetState = track.trackId to coverBitmap,
                        transitionSpec = {
                            if (reduceMotion) {
                                fadeIn(snap()) togetherWith fadeOut(snap())
                            } else if (isFeedMode) {
                                (slideInVertically(tween(270)) { feedDirection * it } + fadeIn(tween(150))) togetherWith
                                    (slideOutVertically(tween(270)) { -feedDirection * it } + fadeOut(tween(240)))
                            } else {
                                fadeIn(tween(220)) togetherWith fadeOut(tween(220))
                            }
                        },
                        label = "封面切换",
                    ) { (_, bitmap) ->
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.radialGradient(
                                            colors = listOf(Color(0xFF3A3D42), PlayerSurface),
                                        ),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.album_light),
                                    contentDescription = null,
                                    modifier = Modifier.size(92.dp),
                                    tint = Color.White.copy(alpha = 0.28f),
                                )
                            }
                        }
                    }
                }

                // 刷歌模式不再在封面顶部叠放遮挡封面文字的常驻「刷歌」标签（对齐 M0-H feed.png）
            }

            Spacer(Modifier.height(extraSpace * 0.62f + 4.dp))

            // 曲目信息、双行歌词、工具行、进度条与播放控制
            Column(
                modifier = Modifier
                    .padding(horizontal = 28.dp)
                    .graphicsLayer {
                        alpha = detailsAlpha
                        translationY = if (reduceMotion) 0f else (1f - detailsAlpha) * 12.dp.toPx()
                    },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = track.title,
                        modifier = Modifier
                            .weight(1f)
                            .then(if (reduceMotion) Modifier else Modifier.basicMarquee()),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                    )
                    FavoriteHeartButton(
                        trackTitle = track.title,
                        isFavorite = isFavorite,
                        enabled = canFavorite && !favoriteBusy,
                        onClick = onToggleFavorite,
                        reduceMotion = reduceMotion,
                        inactiveTint = Color.White,
                        favoriteTint = Color(0xFF00C878),
                        iconSizeDp = 26,
                    )
                }

                Text(
                    text = track.artist,
                    modifier = Modifier.padding(top = 2.dp),
                    fontSize = 15.sp,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (playback.status == PlaybackStatus.ERROR && !playback.errorDetail.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = playback.errorDetail,
                        fontSize = 13.sp,
                        color = Color(0xFFFFB4AB),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(12.dp))

                // 双行歌词预览（点击进入页 2 歌词页）
                DualLineLyricsPreview(
                    lyricsState = lyricsState,
                    positionMs = playback.positionMs,
                    durationMs = playback.durationMs,
                    offsetMs = offsetMs,
                    showWordTiming = showWordTiming,
                    showBilingual = showBilingual,
                    reduceMotion = reduceMotion,
                    onClick = onJumpToLyrics,
                )

                // 操作图标行 + 细线进度条 + 5 键播控
                Column(
                    modifier = Modifier.graphicsLayer {
                        alpha = controlsAlpha
                        translationY = if (reduceMotion) 0f else (1f - controlsAlpha) * 10.dp.toPx()
                    },
                ) {
                    Spacer(Modifier.height(22.dp + extraSpace * 0.28f))

                    // 4 按钮功能行（加入歌单 / 音效 / 下载 / 更多）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompositionLocalProvider(LocalContentColor provides Color.White.copy(alpha = 0.84f)) {
                            PlayerMediaIconButton(
                                iconRes = R.drawable.thin_list,
                                contentDescription = stringResource(R.string.a11y_add_playlist, track.title),
                                iconSizeDp = 24,
                                reduceMotion = reduceMotion,
                                onClick = onAddToPlaylistClick,
                            )

                            IconButton(
                                onClick = { onOpenSheet(PlayerBottomSheet.AUDIO_EFFECT) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                val effectActive = audioEffectState.active
                                val effectText = if (audioEffectState.preset == AudioEffectPreset.OFF || !audioEffectState.supported) "Off" else "On"
                                if (fontScale >= 1.5f) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.thin_wave),
                                            contentDescription = "音效，当前${audioEffectState.preset.label}",
                                            modifier = Modifier.size(24.dp),
                                            tint = if (effectActive) LyricAccentDark else LocalContentColor.current,
                                        )
                                        Text(
                                            text = effectText,
                                            fontSize = 9.sp,
                                            lineHeight = 11.sp,
                                            maxLines = 1,
                                            color = if (effectActive) LyricAccentDark else Color.White,
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                                        Icon(
                                            painter = painterResource(R.drawable.thin_wave),
                                            contentDescription = "音效，当前${audioEffectState.preset.label}",
                                            modifier = Modifier.size(25.dp),
                                            tint = if (effectActive) LyricAccentDark else LocalContentColor.current,
                                        )
                                        Text(
                                            text = effectText,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .offset(x = 3.dp, y = 1.dp),
                                            fontSize = 9.sp,
                                            lineHeight = 10.sp,
                                            maxLines = 1,
                                            color = if (effectActive) LyricAccentDark else Color.White,
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = onDownloadClick,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Box(modifier = Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(R.drawable.thin_download),
                                        contentDescription = if (isDownloaded) "已下载" else "下载歌曲",
                                        modifier = Modifier.size(25.dp),
                                    )
                                    if (isDownloaded) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .size(13.dp)
                                                .background(baseColor, RoundedCornerShape(50)),
                                            tint = Color.White,
                                        )
                                    }
                                }
                            }

                            PlayerMediaIconButton(
                                iconRes = R.drawable.thin_more,
                                contentDescription = stringResource(R.string.a11y_more_actions),
                                iconSizeDp = 24,
                                reduceMotion = reduceMotion,
                                onClick = { onOpenSheet(PlayerBottomSheet.MORE) },
                            )
                        }
                    }

                    // M0-H 极简细线进度条（拖动时不与后台进度回写打架）
                    val progressLabel = stringResource(R.string.a11y_playback_progress)
                    key(itemId) {
                        Slider(
                            value = currentFraction,
                            onValueChange = { value ->
                                isDraggingSlider = true
                                dragFraction = value
                            },
                            onValueChangeFinished = {
                                if (canSeek && isDraggingSlider) {
                                    onSeekTo((dragFraction * durationMs).toLong())
                                }
                                isDraggingSlider = false
                            },
                            enabled = canSeek,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .semantics { contentDescription = progressLabel },
                            thumb = { Spacer(Modifier.size(1.dp)) },
                            track = { sliderState ->
                                Canvas(modifier = Modifier.fillMaxWidth().height(8.dp)) {
                                    val y = size.height / 2f
                                    val x = size.width * sliderState.value.coerceIn(0f, 1f)
                                    drawLine(
                                        color = Color.White.copy(alpha = 0.36f),
                                        start = Offset(0f, y),
                                        end = Offset(size.width, y),
                                        strokeWidth = 1.4.dp.toPx(),
                                    )
                                    drawLine(
                                        color = Color.White,
                                        start = Offset(0f, y),
                                        end = Offset(x, y),
                                        strokeWidth = 1.4.dp.toPx(),
                                    )
                                }
                            },
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset(y = (-8).dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val displayPos = if (isDraggingSlider && durationMs > 0L) {
                            (dragFraction * durationMs).toLong()
                        } else {
                            playback.positionMs
                        }
                        Text(formatDurationMs(displayPos), fontSize = 12.sp, color = Color.White.copy(alpha = 0.85f))
                        Text(
                            text = if (durationMs > 0L) formatDurationMs(durationMs) else "--:--",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }

                    // 底部 5 键播控（播放模式 / 上一首 / 播放暂停 / 下一首 / 播放队列）
                    val mode = ListeningModeOption.fromQueue(playback.queue.shuffle, playback.queue.repeatMode)
                    val isError = playback.status == PlaybackStatus.ERROR
                    val willPlay = when (playback.status) {
                        PlaybackStatus.LOADING -> playback.playWhenReady
                        PlaybackStatus.PLAYING -> true
                        else -> false
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onCyclePlayMode,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.repeat_light),
                                    contentDescription = stringResource(R.string.a11y_mode_current, stringResource(mode.labelRes)),
                                    modifier = Modifier.size(25.dp),
                                    tint = if (mode == ListeningModeOption.DEFAULT_ORDER) {
                                        Color.White.copy(alpha = 0.72f)
                                    } else {
                                        Color.White
                                    },
                                )
                                val badge = when (mode) {
                                    ListeningModeOption.SINGLE_LOOP -> "1"
                                    ListeningModeOption.RANDOM_ROAM -> "随"
                                    ListeningModeOption.LIST_REPEAT -> "全"
                                    ListeningModeOption.DEFAULT_ORDER -> null
                                }
                                if (badge != null) {
                                    Text(
                                        text = badge,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = LyricAccentDark,
                                        modifier = Modifier.align(Alignment.BottomEnd),
                                    )
                                }
                            }
                        }

                        PlayerMediaIconButton(
                            iconRes = R.drawable.fast_rewind_round,
                            contentDescription = stringResource(R.string.a11y_previous),
                            iconSizeDp = 42,
                            enabled = canPrevious,
                            reduceMotion = reduceMotion,
                            onClick = onPrevious,
                        )

                        PlayerMediaIconButton(
                            iconRes = if (!isError && willPlay) R.drawable.pause_round else R.drawable.play_arrow_round,
                            contentDescription = when {
                                isError -> stringResource(R.string.a11y_retry_play)
                                willPlay -> stringResource(R.string.a11y_pause)
                                else -> stringResource(R.string.a11y_play)
                            },
                            iconSizeDp = 62,
                            reduceMotion = reduceMotion,
                            onClick = if (isError) onRetryPlayback else onTogglePlayPause,
                        )

                        PlayerMediaIconButton(
                            iconRes = R.drawable.fast_forward_round,
                            contentDescription = stringResource(R.string.a11y_next),
                            iconSizeDp = 42,
                            enabled = canNext,
                            reduceMotion = reduceMotion,
                            onClick = onNext,
                        )

                        PlayerMediaIconButton(
                            iconRes = R.drawable.playlist_play_round,
                            contentDescription = stringResource(R.string.a11y_queue),
                            iconSizeDp = 32,
                            reduceMotion = reduceMotion,
                            onClick = onOpenQueue,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DualLineLyricsPreview(
    lyricsState: LyricsLoadState,
    positionMs: Long,
    durationMs: Long,
    offsetMs: Long,
    showWordTiming: Boolean,
    showBilingual: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(onClickLabel = stringResource(R.string.a11y_open_lyrics), onClick = onClick),
    ) {
        when (lyricsState) {
            LyricsLoadState.Loading -> {
                Text(stringResource(R.string.a11y_lyric_loading), fontSize = 15.sp, color = Color.White.copy(alpha = 0.65f))
            }

            is LyricsLoadState.Failed, LyricsLoadState.Stale -> {
                Text(stringResource(R.string.a11y_lyric_failed), fontSize = 15.sp, color = Color.White.copy(alpha = 0.65f))
            }

            is LyricsLoadState.Loaded -> when (val doc = lyricsState.lyrics) {
                LyricDocument.Missing -> {
                    Text(stringResource(R.string.a11y_lyric_missing), fontSize = 15.sp, color = Color.White.copy(alpha = 0.65f))
                }

                is LyricDocument.Plain -> {
                    val previewLines = remember(doc.text) {
                        doc.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(2).toList()
                    }
                    Column {
                        Text(
                            text = previewLines.getOrElse(0) { "暂无歌词" },
                            fontSize = 16.sp,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (previewLines.size > 1) {
                            Text(
                                text = previewLines[1],
                                modifier = Modifier.padding(top = 6.dp),
                                fontSize = 14.sp,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                is LyricDocument.Timed -> {
                    val activeIndex = doc.activeIndex(positionMs, offsetMs).coerceAtLeast(0)
                    val lyricTime = lyricPosition(positionMs, offsetMs)
                    val currentMoment = doc.moments[activeIndex]
                    val nextMoment = doc.moments.getOrNull(activeIndex + 1)
                    val nextAtMs = nextMoment?.atMs ?: durationMs.takeIf { it > currentMoment.atMs }
                        ?: (currentMoment.atMs + 4000L)
                    val primaryLine = currentMoment.lines.first()
                    val secondaryText = when {
                        showBilingual && currentMoment.lines.size > 1 -> currentMoment.lines[1].text
                        nextMoment != null -> nextMoment.lines.first().text
                        else -> ""
                    }
                    AnimatedContent(
                        targetState = activeIndex,
                        transitionSpec = {
                            if (reduceMotion) {
                                fadeIn(snap()) togetherWith fadeOut(snap())
                            } else {
                                (slideInVertically { it / 2 } + fadeIn()) togetherWith
                                    (slideOutVertically { -it / 2 } + fadeOut())
                            }
                        },
                        label = "双行歌词滚动",
                    ) { index ->
                        val moment = doc.moments[index.coerceIn(doc.moments.indices)]
                        val line = moment.lines.first()
                        val secondLine = when {
                            showBilingual && moment.lines.size > 1 -> moment.lines[1].text
                            index + 1 < doc.moments.size -> doc.moments[index + 1].lines.first().text
                            else -> secondaryText
                        }
                        Column {
                            if (showWordTiming && index == activeIndex) {
                                val progress = computeLineKaraokeProgress(primaryLine, currentMoment.atMs, nextAtMs, lyricTime)
                                KaraokeText(
                                    text = line.text,
                                    progress = progress,
                                    accent = LyricAccentDark,
                                    reduceMotion = reduceMotion,
                                    fontSizeSp = 17,
                                    normalColor = Color.White,
                                )
                            } else {
                                Text(
                                    text = line.text,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (secondLine.isNotBlank()) {
                                Text(
                                    text = secondLine,
                                    modifier = Modifier.padding(top = 6.dp),
                                    fontSize = 15.sp,
                                    color = Color.White.copy(alpha = 0.72f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerLyricsPage(
    playback: PlaybackState,
    lyricsState: LyricsLoadState,
    onRetryLyrics: () -> Unit,
    offsetMs: Long,
    lyricStyle: LyricStyleOption,
    fontStep: Int,
    centered: Boolean,
    showWordTiming: Boolean,
    showBilingual: Boolean,
    isFavorite: Boolean,
    canFavorite: Boolean,
    favoriteBusy: Boolean,
    onToggleFavorite: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onRetryPlayback: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenStyle: () -> Unit,
    reduceMotion: Boolean,
) {
    val track = playback.track ?: return
    val lightLyrics = lyricStyle == LyricStyleOption.LIGHT_LIGHTWEIGHT
    val lyricInk = lyricStyle.ink
    val accent = lyricStyle.accent
    val fontSizeSp = LyricFontSizesSp[fontStep.coerceIn(LyricFontSizesSp.indices)]
    val backgroundColor = if (lyricStyle == LyricStyleOption.FOLLOW_PLAYER) Color.Transparent else lyricStyle.background
    val canSeek = playback.durationMs > 0L && playback.status in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)
    val trackKey = "${playback.partitionKey?.shortTag.orEmpty()}:${track.trackId}:${playback.playbackSeq}"
    var following by remember(trackKey) { mutableStateOf(true) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            Spacer(Modifier.statusBarsPadding().height(50.dp))

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 8.dp),
                    ) {
                        Text(
                            text = track.title,
                            fontSize = 23.sp,
                            color = lyricInk,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.artist,
                            color = lyricInk.copy(alpha = 0.68f),
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    CompositionLocalProvider(LocalContentColor provides lyricInk) {
                        FavoriteHeartButton(
                            trackTitle = track.title,
                            isFavorite = isFavorite,
                            enabled = canFavorite && !favoriteBusy,
                            onClick = onToggleFavorite,
                            reduceMotion = reduceMotion,
                            inactiveTint = lyricInk,
                            favoriteTint = if (lightLyrics) LightColorScheme.primary else DarkColorScheme.primary,
                            iconSizeDp = 25,
                        )
                    }
                }

                // 歌词主体区域
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (lyricsState) {
                        LyricsLoadState.Loading -> {
                            val loadingLabel = stringResource(R.string.a11y_lyric_loading)
                            CircularProgressIndicator(
                                color = accent,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .semantics { contentDescription = loadingLabel },
                            )
                        }

                        is LyricsLoadState.Failed, LyricsLoadState.Stale -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(stringResource(R.string.a11y_lyric_failed), color = lyricInk.copy(alpha = 0.8f), fontSize = 15.sp)
                                Spacer(Modifier.height(6.dp))
                                TextButton(
                                    onClick = onRetryLyrics,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.a11y_lyric_retry), color = accent)
                                }
                            }
                        }

                        is LyricsLoadState.Loaded -> when (val doc = lyricsState.lyrics) {
                            LyricDocument.Missing -> {
                                Text(
                                    text = stringResource(R.string.a11y_lyric_missing),
                                    color = lyricInk.copy(alpha = 0.7f),
                                    fontSize = 16.sp,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }

                            is LyricDocument.Plain -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = 8.dp, vertical = 20.dp),
                                    horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.a11y_lyric_untimed),
                                        fontSize = 13.sp,
                                        color = lyricInk.copy(alpha = 0.65f),
                                    )
                                    Text(
                                        text = doc.text,
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = (fontSizeSp + 10).sp,
                                        color = lyricInk,
                                        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                                    )
                                }
                            }

                            is LyricDocument.Timed -> key(trackKey) {
                                TimedLyricsScrollArea(
                                    document = doc,
                                    positionMs = playback.positionMs,
                                    durationMs = playback.durationMs,
                                    offsetMs = offsetMs,
                                    lyricInk = lyricInk,
                                    accent = accent,
                                    fontSizeSp = fontSizeSp,
                                    centered = centered,
                                    showWordTiming = showWordTiming,
                                    showBilingual = showBilingual,
                                    following = following,
                                    onFollowingChange = { following = it },
                                    canSeek = canSeek,
                                    onSeekTo = onSeekTo,
                                    reduceMotion = reduceMotion,
                                )
                            }
                        }
                    }
                }

                // 歌词页底部工具栏：对齐 M0-H lrc.png（「词」工具、歌词样式卡、右下高对比圆形播放键）
                val isError = playback.status == PlaybackStatus.ERROR
                val willPlay = when (playback.status) {
                    PlaybackStatus.LOADING -> playback.playWhenReady
                    PlaybackStatus.PLAYING -> true
                    else -> false
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val toolsLabel = stringResource(R.string.a11y_lyric_tools)
                    CompositionLocalProvider(LocalContentColor provides lyricInk) {
                        IconButton(
                            onClick = onOpenTools,
                            modifier = Modifier.size(48.dp).semantics { contentDescription = toolsLabel },
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .border(1.3.dp, lyricInk.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                                    .clearAndSetSemantics {},
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("词", fontSize = 12.sp, lineHeight = 16.sp, color = lyricInk)
                            }
                        }

                        PlayerMediaIconButton(
                            iconRes = R.drawable.lyric_style,
                            contentDescription = stringResource(R.string.a11y_lyric_style),
                            iconSizeDp = 26,
                            reduceMotion = reduceMotion,
                            onClick = onOpenStyle,
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    Surface(
                        color = lyricInk,
                        contentColor = if (lightLyrics) Color.White else Color.Black,
                        shape = RoundedCornerShape(50),
                    ) {
                        PlayerMediaIconButton(
                            iconRes = if (!isError && willPlay) R.drawable.pause_round else R.drawable.play_arrow_round,
                            contentDescription = when {
                                isError -> stringResource(R.string.a11y_retry_play)
                                willPlay -> stringResource(R.string.a11y_pause)
                                else -> stringResource(R.string.a11y_play)
                            },
                            iconSizeDp = 36,
                            reduceMotion = reduceMotion,
                            onClick = if (isError) onRetryPlayback else onTogglePlayPause,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimedLyricsScrollArea(
    document: LyricDocument.Timed,
    positionMs: Long,
    durationMs: Long,
    offsetMs: Long,
    lyricInk: Color,
    accent: Color,
    fontSizeSp: Int,
    centered: Boolean,
    showWordTiming: Boolean,
    showBilingual: Boolean,
    following: Boolean,
    onFollowingChange: (Boolean) -> Unit,
    canSeek: Boolean,
    onSeekTo: (Long) -> Unit,
    reduceMotion: Boolean,
) {
    val activeIndex = document.activeIndex(positionMs, offsetMs)
    val initialIndex = activeIndex.coerceIn(0, document.moments.lastIndex)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    val lyricTime = lyricPosition(positionMs, offsetMs)

    // 手动翻看歌词时立即停止跟随，停止拖动 3.2 秒后自动恢复（对齐 M0-H lrc.png）
    LaunchedEffect(isDragged, following) {
        if (isDragged) {
            onFollowingChange(false)
        } else if (!following) {
            delay(3200L)
            onFollowingChange(true)
        }
    }
    LaunchedEffect(activeIndex, following, isDragged) {
        if (following && !isDragged && activeIndex in document.moments.indices) {
            if (reduceMotion) {
                listState.scrollToItem(activeIndex)
            } else {
                listState.animateScrollToItem(activeIndex)
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.11f to Color.Black,
                        0.84f to Color.Black,
                        1f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentPadding = PaddingValues(top = 116.dp, bottom = 360.dp),
    ) {
        itemsIndexed(document.moments, key = { _, moment -> moment.atMs }) { index, moment ->
            val current = index == activeIndex
            val nextAtMs = document.moments.getOrNull(index + 1)?.atMs
                ?: durationMs.takeIf { it > moment.atMs }
                ?: (moment.atMs + 4000L)
            val emphasis by animateFloatAsState(
                targetValue = if (current && !reduceMotion) 1.18f else 1f,
                animationSpec = if (reduceMotion) snap() else tween(220),
                label = "逐行强调",
            )
            val ink = if (current) lyricInk else lyricInk.copy(alpha = 0.62f)
            val lines = if (showBilingual) moment.lines else moment.lines.take(1)

            val currentLabel = stringResource(R.string.a11y_current_lyric)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { if (current) stateDescription = currentLabel }
                    .clickable(enabled = canSeek, onClickLabel = stringResource(R.string.a11y_seek_lyric)) {
                        onSeekTo(seekPositionForLyric(moment.atMs, offsetMs))
                        onFollowingChange(true)
                    }
                    .padding(horizontal = 8.dp, vertical = 11.dp),
                horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                lines.forEachIndexed { lineIndex, lyricLine ->
                    val isPrimary = lineIndex == 0
                    val lineModifier = if (isPrimary) {
                        Modifier
                            .fillMaxWidth(0.84f)
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(if (centered) 0.5f else 0f, 0.5f)
                                scaleX = emphasis
                                scaleY = emphasis
                            }
                    } else {
                        Modifier
                            .fillMaxWidth(0.88f)
                            .padding(top = 6.dp)
                    }
                    val lineSize = if (isPrimary) fontSizeSp else (fontSizeSp - 3).coerceAtLeast(13)
                    val shouldKaraoke = current && showWordTiming && (isPrimary || lyricLine.words.isNotEmpty())
                    if (shouldKaraoke) {
                        val progress = computeLineKaraokeProgress(lyricLine, moment.atMs, nextAtMs, lyricTime)
                        KaraokeText(
                            text = lyricLine.text,
                            progress = progress,
                            accent = accent,
                            reduceMotion = reduceMotion,
                            modifier = lineModifier,
                            fontSizeSp = lineSize,
                            normalColor = if (isPrimary) lyricInk else lyricInk.copy(alpha = 0.72f),
                            centered = centered,
                        )
                    } else {
                        Text(
                            text = lyricLine.text,
                            modifier = lineModifier,
                            fontSize = lineSize.sp,
                            lineHeight = (lineSize + 8).sp,
                            color = if (isPrimary) ink else ink.copy(alpha = 0.74f),
                            fontWeight = if (current && isPrimary) FontWeight.Bold else FontWeight.Medium,
                            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlayerMediaIconButton(
    iconRes: Int,
    contentDescription: String,
    iconSizeDp: Int,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val touchSize = maxOf(48, iconSizeDp)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(touchSize.dp).semantics { this.contentDescription = contentDescription },
    ) {
        Crossfade(
            targetState = iconRes,
            animationSpec = if (reduceMotion) snap() else tween(130),
            label = "媒体按钮切换",
        ) { resId ->
            Icon(
                painter = painterResource(resId),
                contentDescription = null,
                modifier = Modifier.size(iconSizeDp.dp),
                tint = if (enabled) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.35f),
            )
        }
    }
}
