package app.easymusic.android.ui

import androidx.compose.material3.IconToggleButton
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import MemberTrack
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.material3.HorizontalDivider
import app.easymusic.android.R
import app.easymusic.android.lyrics.LyricDocument
import app.easymusic.android.lyrics.LyricText
import app.easymusic.android.lyrics.isInLyricIntro
import app.easymusic.android.lyrics.lyricPosition
import app.easymusic.android.lyrics.seekPositionForLyric
import app.easymusic.android.lyrics.splitCreditMoments
import app.easymusic.android.partition.QueueRepeatMode
import app.easymusic.android.playback.AudioEffectPreset
import app.easymusic.android.playback.AudioEffectState
import app.easymusic.android.playback.NetworkRoute
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.formatAudioMimeLabel
import app.easymusic.android.playback.formatMediaBytes
import app.easymusic.android.ui.components.TrackCoverThumbnail
import app.easymusic.android.ui.components.analyzeCoverAtmosphere
import app.easymusic.android.ui.components.createBlurredBackdropBitmap
import app.easymusic.android.ui.components.rememberTrackCover
import kotlinx.coroutines.launch
import kotlin.math.abs

internal val PlayerSurface = Color(0xFF141A18)
internal val OnBrandEmeraldDark = Color(0xFF003824)
internal val LyricAccentDark = Color(0xFF65E7AB)
internal val LyricAccentLight = Color(0xFF007A50)
internal val LyricFontSizesSp = listOf(15, 16, 18, 20)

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
    val isLight: Boolean,
) {
    FOLLOW_PLAYER(PlayerSurface, Color.White, LyricAccentDark, isLight = false),
    DARK_LIGHTWEIGHT(Color(0xFF121516), Color(0xFFF5F7F9), LyricAccentDark, isLight = false),
    LIGHT_LIGHTWEIGHT(Color(0xFFF5F7F9), Color(0xFF171717), LyricAccentLight, isLight = true),
    PAPER_EDITORIAL(Color(0xFFF5F1E8), Color(0xFF1B1A17), LyricAccentLight, isLight = true),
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
            .scale(pulse.value)
            .semantics { contentDescription = favoriteLabel },
    ) {
        Icon(
            painter = painterResource(if (isFavorite) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_outline),
            contentDescription = null,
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
    maxLines: Int = Int.MAX_VALUE,
) {
    if (text.isEmpty()) return
    var layout by remember(text, fontSizeSp) { mutableStateOf<TextLayoutResult?>(null) }
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = if (reduceMotion) snap() else tween(140, easing = LinearEasing),
        label = "逐字进度",
    )
    Text(
        text = text,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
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
        lineHeight = (fontSizeSp + 9).sp,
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
    // 无逐字时间时限制线性擦除上限为 12s，避免尾奏长空白导致最后一句龟速变色
    val span = (nextMomentAtMs - momentAtMs).coerceIn(1_000L, 12_000L)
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
    val atmosphere = remember(coverBitmap) { analyzeCoverAtmosphere(coverBitmap) }
    val blurredBackdrop = remember(coverBitmap) { coverBitmap?.let { createBlurredBackdropBitmap(it) } }
    val baseColor by animateColorAsState(
        targetValue = atmosphere.baseTone,
        animationSpec = if (reduceMotion) snap() else tween(380, easing = FastOutSlowInEasing),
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
                        painter = painterResource(R.drawable.ic_chevron_down),
                        contentDescription = stringResource(R.string.a11y_collapse),
                        modifier = Modifier.size(26.dp),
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
                            alpha = 0.78f
                        },
                    contentScale = ContentScale.Crop,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = atmosphere.topScrimAlpha),
                            0.40f to baseColor.copy(alpha = atmosphere.midScrimAlpha),
                            0.76f to Color.Black.copy(alpha = atmosphere.bottomScrimAlpha * 0.78f),
                            1f to Color.Black.copy(alpha = atmosphere.bottomScrimAlpha),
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
                        coverBitmap = coverBitmap,
                        lyricOverlayAlpha = atmosphere.lyricOverlayAlpha,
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
                        onPrevious = onPrevious,
                        onNext = onNext,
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
    val album = detailTrack?.metadata?.album?.value?.takeIf { it.isNotBlank() } ?: track.album ?: stringResource(R.string.player_unknown_album)
    val genre = detailTrack?.metadata?.genre?.value?.takeIf { it.isNotBlank() }
    val actualQuality = playback.playerActualQualityLabel() ?: stringResource(
        if (playback.status == PlaybackStatus.LOADING) R.string.player_quality_checking else R.string.player_quality_pending,
    )
    val requestedQuality = playback.requestedQuality?.playerLabel() ?: "—"
    val route = if (playback.networkRoute == NetworkRoute.WIFI) "Wi-Fi" else stringResource(R.string.player_quality_cellular)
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
                    VinylMissingCoverPlaceholder(isPlaying = false, reduceMotion = true)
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
            DetailMetaRow(stringResource(R.string.a11y_requested_quality), stringResource(R.string.player_quality_with_route, requestedQuality, route))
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
                    contentPadding = PaddingValues(horizontal = 0.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("${stringResource(R.string.a11y_change_quality)}  ›", color = LyricAccentDark, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
    val labelWeight = if (LocalDensity.current.fontScale >= 1.3f) 0.4f else 0.29f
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
            modifier = Modifier.weight(labelWeight),
        )
        Text(
            text = value,
            fontSize = 14.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            color = Color.White,
            modifier = Modifier.weight(1f - labelWeight),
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
    val isError = playback.status == PlaybackStatus.ERROR
    val willPlay = when (playback.status) {
        PlaybackStatus.LOADING -> playback.playWhenReady
        PlaybackStatus.PLAYING -> true
        else -> false
    }
    val canSeek = durationMs > 0L && playback.status in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)
    val currentFraction = if (isDraggingSlider) {
        dragFraction
    } else if (durationMs > 0L) {
        (playback.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val coverScale by animateFloatAsState(
        targetValue = if (!isError && willPlay) 1f else 0.92f,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.72f, stiffness = 280f),
        label = "封面播放缩放",
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val shortLargeText = maxHeight < 700.dp && fontScale >= 1.4f
        val veryShort = maxHeight < 680.dp && fontScale < 1.4f
        val compact = maxHeight < 700.dp || fontScale >= 1.4f
        val maxCover = when {
            // 短屏大字优先为歌词、进度及五键播控留出高度。
            shortLargeText -> if (fontScale >= 1.8f) 112.dp else 156.dp
            veryShort -> 196.dp
            compact -> 256.dp
            else -> (maxWidth - 48.dp).coerceAtMost(356.dp)
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(when {
                veryShort || shortLargeText -> 48.dp
                compact -> 54.dp
                else -> 72.dp
            }))

            // 方向 A（ADR 0010）：18dp 独立圆角封面 + 内描边 + 柔化阴影 + 播停弹性缩放
            val coverShape = RoundedCornerShape(18.dp)
            Box(
                modifier = Modifier
                    .size(maxCover)
                    .then(coverGestureModifier)
                    .graphicsLayer {
                        scaleX = coverScale
                        scaleY = coverScale
                        alpha = (1f - pageSideOffset) * (1f - pageSideOffset)
                        translationY = if (reduceMotion) 0f else feedCoverOffsetPx * 0.30f
                    }
                    .shadow(
                        elevation = if (!isError && willPlay) 24.dp else 10.dp,
                        shape = coverShape,
                        ambientColor = Color.Black,
                        spotColor = Color.Black,
                    )
                    .clip(coverShape)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), coverShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = stringResource(R.string.a11y_open_lyrics),
                        onClick = onJumpToLyrics,
                    ),
            ) {
                AnimatedContent(
                    targetState = track.trackId to coverBitmap,
                    contentKey = { it.first },
                    transitionSpec = {
                        if (reduceMotion) {
                            fadeIn(snap()) togetherWith fadeOut(snap())
                        } else if (isFeedMode) {
                            (slideInVertically(tween(270)) { feedDirection * it } + fadeIn(tween(150))) togetherWith
                                (slideOutVertically(tween(270)) { -feedDirection * it } + fadeOut(tween(240)))
                        } else {
                            fadeIn(tween(260)) togetherWith fadeOut(tween(220))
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
                        VinylMissingCoverPlaceholder(
                            isPlaying = !isError && willPlay,
                            reduceMotion = reduceMotion,
                        )
                    }
                }
            }

            if (!compact) {
                Spacer(Modifier.weight(1f))
            } else {
                Spacer(Modifier.height(if (veryShort || shortLargeText) 12.dp else 18.dp))
            }

            // 曲目信息、音质轻徽标、固定高度双行歌词微胶囊、工具行、触感进度条与 5 键播控
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .graphicsLayer {
                        alpha = detailsAlpha
                        translationY = if (reduceMotion) 0f else (1f - detailsAlpha) * 12.dp.toPx()
                    },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            modifier = if (reduceMotion) Modifier else Modifier.basicMarquee(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 23.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                        val badgeText = playback.playerActualQualityLabel()
                        Row(
                            modifier = Modifier.padding(top = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = track.artist,
                                fontSize = 14.5.sp,
                                color = Color.White.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!badgeText.isNullOrBlank()) {
                                Text("·", color = Color.White.copy(alpha = 0.45f), fontSize = 13.sp)
                                Text(
                                    text = badgeText,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isError) Color(0xFFFFB4AB) else LyricAccentDark,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    FavoriteHeartButton(
                        trackTitle = track.title,
                        isFavorite = isFavorite,
                        enabled = canFavorite && !favoriteBusy,
                        onClick = onToggleFavorite,
                        reduceMotion = reduceMotion,
                        inactiveTint = Color.White,
                        favoriteTint = LyricAccentDark,
                        iconSizeDp = 25,
                    )
                }

                if (isError && !playback.errorDetail.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x38C62828))
                            .border(1.dp, Color(0x55FFB4AB), RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button, onClick = onRetryPlayback)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = playback.errorDetail,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            color = Color(0xFFFFDAD6),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = stringResource(R.string.a11y_retry_play),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFFFB4AB),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // 固定最小 68dp 的双行歌词预览微胶囊（播放失败时不显示前奏三点）
                DualLineLyricsPreview(
                    trackTitle = track.title,
                    trackArtist = track.artist,
                    lyricsState = lyricsState,
                    positionMs = playback.positionMs,
                    durationMs = playback.durationMs,
                    offsetMs = offsetMs,
                    showWordTiming = showWordTiming,
                    showBilingual = showBilingual,
                    isPlaying = playback.status == PlaybackStatus.PLAYING,
                    playbackFailed = isError,
                    reduceMotion = reduceMotion,
                    onClick = onJumpToLyrics,
                )

                // 操作图标行 + 触感进度条 + 5 键播控
                Column(
                    modifier = Modifier.graphicsLayer {
                        alpha = controlsAlpha
                        translationY = if (reduceMotion) 0f else (1f - controlsAlpha) * 10.dp.toPx()
                    },
                ) {
                    Spacer(Modifier.height(16.dp))

                    // 4 按钮功能行（两端 -12dp 光学对齐微胶囊边缘，保留完整 48dp 热区）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompositionLocalProvider(LocalContentColor provides Color.White.copy(alpha = 0.84f)) {
                            PlayerMediaIconButton(
                                iconRes = R.drawable.thin_list,
                                contentDescription = stringResource(R.string.a11y_add_playlist, track.title),
                                iconSizeDp = 23,
                                reduceMotion = reduceMotion,
                                modifier = Modifier.offset(x = (-12).dp),
                                onClick = onAddToPlaylistClick,
                            )

                            IconButton(
                                onClick = { onOpenSheet(PlayerBottomSheet.AUDIO_EFFECT) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                val effectActive = audioEffectState.active
                                val effectText = if (audioEffectState.preset == AudioEffectPreset.OFF || !audioEffectState.supported) "关闭" else "开启"
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.thin_wave),
                                        contentDescription = stringResource(R.string.player_effect_current, audioEffectState.preset.playerLabel()),
                                        modifier = Modifier.size(21.dp),
                                        tint = if (effectActive) LyricAccentDark else LocalContentColor.current,
                                    )
                                    Text(
                                        text = effectText,
                                        fontSize = 9.sp,
                                        lineHeight = 10.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (effectActive) LyricAccentDark else Color.White.copy(alpha = 0.84f),
                                    )
                                }
                            }

                            IconButton(
                                onClick = onDownloadClick,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Box(modifier = Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(R.drawable.thin_download),
                                        contentDescription = stringResource(
                                            if (isDownloaded) R.string.home_status_downloaded else R.string.player_download_action,
                                        ),
                                        modifier = Modifier.size(24.dp),
                                    )
                                    if (isDownloaded) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_check_circle),
                                            contentDescription = null,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .size(13.dp)
                                                .background(baseColor, CircleShape),
                                            tint = LyricAccentDark,
                                        )
                                    }
                                }
                            }

                            PlayerMediaIconButton(
                                iconRes = R.drawable.thin_more,
                                contentDescription = stringResource(R.string.a11y_more_actions),
                                iconSizeDp = 23,
                                reduceMotion = reduceMotion,
                                modifier = Modifier.offset(x = 12.dp),
                                onClick = { onOpenSheet(PlayerBottomSheet.MORE) },
                            )
                        }
                    }

                    // 触感细轨进度条（拖动时放大拇指并显示时间气泡，禁用态隐藏圆点）
                    val progressLabel = stringResource(R.string.a11y_playback_progress)
                    val timeStyle = TextStyle(fontFeatureSettings = "tnum")
                    Box(modifier = Modifier.fillMaxWidth()) {
                        if (isDraggingSlider && canSeek) {
                            Surface(
                                color = Color.White,
                                contentColor = Color(0xFF111413),
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .offset(y = (-26).dp),
                            ) {
                                Text(
                                    text = formatDurationMs((dragFraction * durationMs).toLong()),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = timeStyle,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                )
                            }
                        }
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
                                thumb = {
                                    val thumbSize by animateDpAsState(
                                        targetValue = if (isDraggingSlider) 16.dp else 11.dp,
                                        animationSpec = if (reduceMotion) snap() else tween(120),
                                        label = "进度点尺寸",
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(thumbSize)
                                            .alpha(if (canSeek) 1f else 0f)
                                            .shadow(if (canSeek) 4.dp else 0.dp, CircleShape)
                                            .background(Color.White, CircleShape),
                                    )
                                },
                                track = { sliderState ->
                                    Canvas(modifier = Modifier.fillMaxWidth().height(8.dp)) {
                                        val y = size.height / 2f
                                        val x = size.width * sliderState.value.coerceIn(0f, 1f)
                                        drawLine(
                                            color = Color.White.copy(alpha = if (canSeek) 0.24f else 0.14f),
                                            start = Offset(0f, y),
                                            end = Offset(size.width, y),
                                            strokeWidth = 3.dp.toPx(),
                                            cap = StrokeCap.Round,
                                        )
                                        if (canSeek && x > 0f) {
                                            drawLine(
                                                color = LyricAccentDark,
                                                start = Offset(0f, y),
                                                end = Offset(x, y),
                                                strokeWidth = 3.dp.toPx(),
                                                cap = StrokeCap.Round,
                                            )
                                        }
                                    }
                                },
                            )
                        }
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
                        Text(formatDurationMs(displayPos), fontSize = 11.5.sp, style = timeStyle, color = Color.White.copy(alpha = if (canSeek) 0.78f else 0.45f))
                        Text(
                            text = if (durationMs > 0L) formatDurationMs(durationMs) else "--:--",
                            fontSize = 11.5.sp,
                            style = timeStyle,
                            color = Color.White.copy(alpha = if (canSeek) 0.78f else 0.45f),
                        )
                    }

                    // 底部 5 键播控：两端 -12dp 光学对齐，主播放键高对比白圆
                    val mode = ListeningModeOption.fromQueue(playback.queue.shuffle, playback.queue.repeatMode)
                    val modeLabel = stringResource(R.string.a11y_mode_current, stringResource(mode.labelRes))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 18.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onCyclePlayMode,
                            modifier = Modifier
                                .offset(x = (-12).dp)
                                .size(48.dp)
                                .semantics { contentDescription = modeLabel },
                        ) {
                            Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(R.drawable.repeat_light),
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                    tint = if (mode == ListeningModeOption.DEFAULT_ORDER) {
                                        Color.White.copy(alpha = 0.72f)
                                    } else {
                                        LyricAccentDark
                                    },
                                )
                                val badge = when (mode) {
                                    ListeningModeOption.SINGLE_LOOP -> "1"
                                    ListeningModeOption.RANDOM_ROAM -> stringResource(R.string.player_shuffle_glyph)
                                    ListeningModeOption.LIST_REPEAT -> stringResource(R.string.player_repeat_glyph)
                                    ListeningModeOption.DEFAULT_ORDER -> null
                                }
                                if (badge != null) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(15.dp)
                                            .background(LyricAccentDark, CircleShape)
                                            .border(1.dp, Color(0xFF141819), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = badge,
                                            fontSize = 8.5.sp,
                                            lineHeight = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = OnBrandEmeraldDark,
                                        )
                                    }
                                }
                            }
                        }

                        PlayerMediaIconButton(
                            iconRes = R.drawable.fast_rewind_round,
                            contentDescription = stringResource(R.string.a11y_previous),
                            iconSizeDp = 36,
                            enabled = canPrevious,
                            reduceMotion = reduceMotion,
                            onClick = onPrevious,
                        )

                        Surface(
                            color = Color.White,
                            contentColor = Color(0xFF111413),
                            shape = CircleShape,
                            shadowElevation = 8.dp,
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
                                modifier = Modifier.size(64.dp),
                                onClick = if (isError) onRetryPlayback else onTogglePlayPause,
                            )
                        }

                        PlayerMediaIconButton(
                            iconRes = R.drawable.fast_forward_round,
                            contentDescription = stringResource(R.string.a11y_next),
                            iconSizeDp = 36,
                            enabled = canNext,
                            reduceMotion = reduceMotion,
                            onClick = onNext,
                        )

                        PlayerMediaIconButton(
                            iconRes = R.drawable.playlist_play_round,
                            contentDescription = stringResource(R.string.a11y_queue),
                            iconSizeDp = 28,
                            reduceMotion = reduceMotion,
                            modifier = Modifier.offset(x = 12.dp),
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
    trackTitle: String,
    trackArtist: String,
    lyricsState: LyricsLoadState,
    positionMs: Long,
    durationMs: Long,
    offsetMs: Long,
    showWordTiming: Boolean,
    showBilingual: Boolean,
    isPlaying: Boolean,
    playbackFailed: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
            .clickable(onClickLabel = stringResource(R.string.a11y_open_lyrics), onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        when (lyricsState) {
            LyricsLoadState.Loading -> {
                Text(stringResource(R.string.a11y_lyric_loading), fontSize = 14.sp, color = Color.White.copy(alpha = 0.72f))
            }

            is LyricsLoadState.Failed, LyricsLoadState.Stale -> {
                Text(stringResource(R.string.a11y_lyric_failed), fontSize = 14.sp, color = Color.White.copy(alpha = 0.72f))
            }

            is LyricsLoadState.Loaded -> when (val doc = lyricsState.lyrics) {
                LyricDocument.Missing -> {
                    Text(stringResource(R.string.a11y_lyric_missing), fontSize = 14.sp, color = Color.White.copy(alpha = 0.72f))
                }

                is LyricDocument.Plain -> {
                    val previewLines = remember(doc.text) {
                        doc.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(2).toList()
                    }
                    Column {
                        Text(
                            text = previewLines.getOrElse(0) { stringResource(R.string.a11y_lyric_missing) },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (previewLines.size > 1) {
                            Text(
                                text = previewLines[1],
                                modifier = Modifier.padding(top = 3.dp),
                                fontSize = 12.5.sp,
                                color = Color.White.copy(alpha = 0.68f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                is LyricDocument.Timed -> {
                    val split = remember(trackTitle, trackArtist, doc.moments) {
                        splitCreditMoments(trackTitle, trackArtist, doc.moments)
                    }
                    val bodyMoments = split.body
                    val bodyDoc = remember(bodyMoments) { LyricDocument.Timed(bodyMoments) }
                    val inIntro = !playbackFailed && isInLyricIntro(bodyMoments, positionMs, offsetMs)

                    if (playbackFailed) {
                        Text(
                            text = stringResource(R.string.a11y_playback_error_lyric_hint),
                            fontSize = 13.5.sp,
                            color = Color.White.copy(alpha = 0.74f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (inIntro) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            InterludeDots(
                                color = LyricAccentDark,
                                playing = isPlaying,
                                reduceMotion = reduceMotion,
                            )
                            Text(
                                text = stringResource(R.string.a11y_intro_hint),
                                fontSize = 12.5.sp,
                                color = Color.White.copy(alpha = 0.70f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val activeIndex = bodyDoc.activeIndex(positionMs, offsetMs).coerceAtLeast(0)
                        val lyricTime = lyricPosition(positionMs, offsetMs)
                        val currentMoment = bodyMoments[activeIndex]
                        val nextMoment = bodyMoments.getOrNull(activeIndex + 1)
                        val nextAtMs = nextMoment?.atMs
                            ?: durationMs.takeIf { it > currentMoment.atMs }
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
                            label = "胶囊双行歌词",
                        ) { index ->
                            val moment = bodyMoments[index.coerceIn(bodyMoments.indices)]
                            val line = moment.lines.first()
                            val secondLine = when {
                                showBilingual && moment.lines.size > 1 -> moment.lines[1].text
                                index + 1 < bodyMoments.size -> bodyMoments[index + 1].lines.first().text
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
                                        fontSizeSp = 15,
                                        normalColor = Color.White,
                                        maxLines = 1,
                                    )
                                } else {
                                    Text(
                                        text = line.text,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (secondLine.isNotBlank()) {
                                    Text(
                                        text = secondLine,
                                        modifier = Modifier.padding(top = 3.dp),
                                        fontSize = 12.5.sp,
                                        color = Color.White.copy(alpha = 0.68f),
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
}

@Composable
private fun PlayerLyricsPage(
    playback: PlaybackState,
    coverBitmap: ImageBitmap?,
    lyricOverlayAlpha: Float,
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
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    reduceMotion: Boolean,
) {
    val track = playback.track ?: return
    val lightLyrics = lyricStyle.isLight
    val lyricInk = lyricStyle.ink
    val secondaryInk = if (lightLyrics) lyricInk.copy(alpha = 0.72f) else lyricInk.copy(alpha = 0.68f)
    val accent = lyricStyle.accent
    val fontSizeSp = LyricFontSizesSp[fontStep.coerceIn(LyricFontSizesSp.indices)]
    val backgroundColor = if (lyricStyle == LyricStyleOption.FOLLOW_PLAYER) {
        Color.Black.copy(alpha = lyricOverlayAlpha)
    } else {
        lyricStyle.background
    }
    val durationMs = playback.durationMs.coerceAtLeast(0L)
    val progress = if (durationMs > 0L) (playback.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val canSeek = durationMs > 0L && playback.status in setOf(PlaybackStatus.PLAYING, PlaybackStatus.PAUSED)
    val isError = playback.status == PlaybackStatus.ERROR
    val willPlay = when (playback.status) {
        PlaybackStatus.LOADING -> playback.playWhenReady
        PlaybackStatus.PLAYING -> true
        else -> false
    }
    val effectivePlaying = !isError && willPlay
    val trackKey = "${playback.partitionKey?.shortTag.orEmpty()}:${track.trackId}:${playback.playbackSeq}"
    var following by rememberSaveable(trackKey) { mutableStateOf(true) }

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
            Spacer(Modifier.statusBarsPadding().height(58.dp))

            // 顶部紧凑曲目栏（保留 40dp 微型封面缩略图，确保收藏热区完整 48×48dp 不被顶栏裁切）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (lightLyrics) Color(0x14000000) else Color(0x22FFFFFF))
                        .border(1.dp, lyricInk.copy(alpha = 0.14f), RoundedCornerShape(8.dp)),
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
                            modifier = Modifier.size(20.dp),
                            tint = lyricInk.copy(alpha = 0.55f),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        modifier = if (reduceMotion) Modifier else Modifier.basicMarquee(),
                        fontSize = 17.sp,
                        color = lyricInk,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.artist,
                        color = secondaryInk,
                        fontSize = 13.sp,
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
                        favoriteTint = accent,
                        iconSizeDp = 24,
                    )
                }
            }

            // 歌词主体区域
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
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
                            Text(stringResource(R.string.a11y_lyric_failed), color = secondaryInk, fontSize = 15.sp)
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = onRetryLyrics,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .border(1.dp, accent.copy(alpha = 0.45f), CircleShape),
                            ) {
                                Text(stringResource(R.string.a11y_lyric_retry), color = accent, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    is LyricsLoadState.Loaded -> when (val doc = lyricsState.lyrics) {
                        LyricDocument.Missing -> {
                            Text(
                                text = stringResource(R.string.a11y_lyric_missing),
                                color = secondaryInk,
                                fontSize = 15.sp,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }

                        is LyricDocument.Plain -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 24.dp, vertical = 20.dp),
                                horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.a11y_lyric_untimed),
                                    fontSize = 12.5.sp,
                                    color = secondaryInk,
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
                                trackTitle = track.title,
                                trackArtist = track.artist,
                                positionMs = playback.positionMs,
                                durationMs = durationMs,
                                offsetMs = offsetMs,
                                lyricInk = lyricInk,
                                accent = accent,
                                fontSizeSp = fontSizeSp,
                                centered = centered,
                                showWordTiming = showWordTiming,
                                showBilingual = showBilingual,
                                isLightStyle = lightLyrics,
                                isPlaying = playback.status == PlaybackStatus.PLAYING,
                                playbackFailed = isError,
                                following = following,
                                onFollowingChange = { following = it },
                                canSeek = canSeek,
                                onSeekTo = onSeekTo,
                                reduceMotion = reduceMotion,
                            )

                            // 手动翻看歌词时出现克制的「回到当前句」药丸（保持驻留，由用户决定何时恢复跟随）
                            androidx.compose.animation.AnimatedVisibility(
                                visible = !following,
                                enter = if (reduceMotion) fadeIn(snap()) else fadeIn(tween(180)),
                                exit = if (reduceMotion) fadeOut(snap()) else fadeOut(tween(140)),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 14.dp),
                            ) {
                                Surface(
                                    color = if (lightLyrics) Color(0xFF1B1A17) else Color(0xD91A1E20),
                                    contentColor = Color.White,
                                    shape = CircleShape,
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                                        .clip(CircleShape)
                                        .heightIn(min = 48.dp)
                                        .clickable(role = Role.Button) { following = true },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_back_to_current),
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = if (lightLyrics) LyricAccentDark else accent,
                                        )
                                        Text(
                                            text = stringResource(R.string.a11y_back_to_current, formatDurationMs(playback.positionMs)),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            style = TextStyle(fontFeatureSettings = "tnum"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 歌词页底栏上方 2dp 隐式迷你进度细线
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(lyricInk.copy(alpha = 0.14f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(2.dp)
                        .background(accent),
                )
            }

            // 底部单手工具栏：「词」工具 / 样式卡 / 品牌强调圆键播放暂停
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val toolsLabel = stringResource(R.string.a11y_lyric_tools)
                CompositionLocalProvider(LocalContentColor provides lyricInk) {
                    IconButton(
                        onClick = onOpenTools,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = toolsLabel },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(23.dp)
                                .border(1.5.dp, lyricInk.copy(alpha = 0.88f), RoundedCornerShape(6.dp))
                                .clearAndSetSemantics {},
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(stringResource(R.string.player_lyric_tools_glyph), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = lyricInk)
                        }
                    }

                    PlayerMediaIconButton(
                        iconRes = R.drawable.lyric_style,
                        contentDescription = stringResource(R.string.a11y_lyric_style),
                        iconSizeDp = 25,
                        reduceMotion = reduceMotion,
                        onClick = onOpenStyle,
                    )
                }

                Spacer(Modifier.weight(1f))

                CompositionLocalProvider(LocalContentColor provides lyricInk) {
                    PlayerMediaIconButton(
                        iconRes = R.drawable.fast_rewind_round,
                        contentDescription = stringResource(R.string.a11y_previous),
                        iconSizeDp = 24,
                        reduceMotion = reduceMotion,
                        onClick = onPrevious,
                    )
                }

                Surface(
                    color = accent,
                    contentColor = if (lightLyrics) Color.White else OnBrandEmeraldDark,
                    shape = CircleShape,
                    shadowElevation = 4.dp,
                ) {
                    PlayerMediaIconButton(
                        iconRes = if (effectivePlaying) R.drawable.pause_round else R.drawable.play_arrow_round,
                        contentDescription = when {
                            isError -> stringResource(R.string.a11y_retry_play)
                            effectivePlaying -> stringResource(R.string.a11y_pause)
                            else -> stringResource(R.string.a11y_play)
                        },
                        iconSizeDp = 30,
                        reduceMotion = reduceMotion,
                        modifier = Modifier.size(52.dp),
                        onClick = if (isError) onRetryPlayback else onTogglePlayPause,
                    )
                }

                CompositionLocalProvider(LocalContentColor provides lyricInk) {
                    PlayerMediaIconButton(
                        iconRes = R.drawable.fast_forward_round,
                        contentDescription = stringResource(R.string.a11y_next),
                        iconSizeDp = 24,
                        reduceMotion = reduceMotion,
                        onClick = onNext,
                    )
                }
            }
        }
    }
}

@Composable
private fun TimedLyricsScrollArea(
    document: LyricDocument.Timed,
    trackTitle: String,
    trackArtist: String,
    positionMs: Long,
    durationMs: Long,
    offsetMs: Long,
    lyricInk: Color,
    accent: Color,
    fontSizeSp: Int,
    centered: Boolean,
    showWordTiming: Boolean,
    showBilingual: Boolean,
    isLightStyle: Boolean,
    isPlaying: Boolean,
    playbackFailed: Boolean,
    following: Boolean,
    onFollowingChange: (Boolean) -> Unit,
    canSeek: Boolean,
    onSeekTo: (Long) -> Unit,
    reduceMotion: Boolean,
) {
    val split = remember(trackTitle, trackArtist, document.moments) {
        splitCreditMoments(trackTitle, trackArtist, document.moments)
    }
    val bodyDoc = remember(split.body) { LyricDocument.Timed(split.body) }
    val activeIndex = bodyDoc.activeIndex(positionMs, offsetMs)
    // 播放失败时严禁呈现前奏三点动画，避免误导用户以为音频已开始加载/播放
    val inIntro = !playbackFailed && isInLyricIntro(split.body, positionMs, offsetMs)
    val initialIndex = activeIndex.coerceIn(0, split.body.lastIndex.coerceAtLeast(0))
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    val lyricTime = lyricPosition(positionMs, offsetMs)

    // 手动拖动后立即暂停自动跟随并保持驻留，直到点击歌词行、「回到当前句」或读屏自定义动作。
    LaunchedEffect(isDragged) {
        if (isDragged) {
            onFollowingChange(false)
        }
    }
    LaunchedEffect(activeIndex, inIntro, following, isDragged, reduceMotion) {
        if (following && !isDragged && split.body.isNotEmpty()) {
            val target = when {
                inIntro -> 0
                activeIndex >= 0 -> (activeIndex + (if (split.credits.isNotEmpty()) 1 else 0)).coerceAtLeast(0)
                else -> 0
            }
            if (reduceMotion) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
        }
    }

    val followActionLabel = stringResource(if (following) R.string.a11y_pause_follow else R.string.a11y_resume_follow)
    val currentLabel = stringResource(R.string.a11y_current_lyric)
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction(followActionLabel) {
                        onFollowingChange(!following)
                        true
                    },
                )
            }
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.11f to Color.Black,
                        0.80f to Color.Black,
                        1f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentPadding = PaddingValues(top = 120.dp, bottom = 280.dp, start = 20.dp, end = 20.dp),
    ) {
        // 制作信息分层置顶：不进入卡拉 OK 主高亮
        if (split.credits.isNotEmpty()) {
            item(key = "credits") {
                LyricCredits(split.credits, lyricInk, accent, isLightStyle, centered)
            }
        }

        // 前奏三点呼吸律动
        if (inIntro) {
            item(key = "intro_dots") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                    contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart,
                ) {
                    InterludeDots(
                        color = accent,
                        playing = isPlaying,
                        reduceMotion = reduceMotion,
                    )
                }
            }
        }

        itemsIndexed(split.body, key = { index, moment -> "${moment.atMs}_$index" }) { index, moment ->
            val current = !inIntro && index == activeIndex
            val nextAtMs = split.body.getOrNull(index + 1)?.atMs
                ?: durationMs.takeIf { it > moment.atMs }
                ?: (moment.atMs + 4000L)
            // 使用真实字号阶梯替代 scale(1.18)，保持折行清晰不糊边
            val displaySize = if (current) fontSizeSp + 4 else fontSizeSp
            // 暗幕仍可能混入亮色封面，未唱歌词使用更高不透明度保留对比。
            val inactiveAlpha = when {
                !following -> if (isLightStyle) 0.78f else 0.74f
                isLightStyle -> 0.62f
                else -> 0.66f
            }
            val lines = if (showBilingual) moment.lines else moment.lines.take(1)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .semantics { if (current) stateDescription = currentLabel }
                    .clickable(enabled = canSeek, onClickLabel = stringResource(R.string.a11y_seek_lyric)) {
                        onSeekTo(seekPositionForLyric(moment.atMs, offsetMs))
                        onFollowingChange(true)
                    }
                    .padding(vertical = 10.dp),
                horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                lines.forEachIndexed { lineIndex, lyricLine ->
                    val isPrimary = lineIndex == 0
                    if (isPrimary) {
                        if (current && showWordTiming) {
                            val progress = computeLineKaraokeProgress(lyricLine, moment.atMs, nextAtMs, lyricTime)
                            KaraokeText(
                                text = lyricLine.text,
                                progress = progress,
                                accent = accent,
                                reduceMotion = reduceMotion,
                                fontSizeSp = displaySize,
                                normalColor = lyricInk,
                                centered = centered,
                            )
                        } else {
                            Text(
                                text = lyricLine.text,
                                fontSize = displaySize.sp,
                                lineHeight = (displaySize + 9).sp,
                                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                                color = if (current) lyricInk else lyricInk.copy(alpha = inactiveAlpha),
                                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                            )
                        }
                    } else {
                        val biSize = (fontSizeSp - 3).coerceIn(12, 16)
                        // 译文通过字号与字重区分层级。
                        val biAlpha = when {
                            current -> if (isLightStyle) 0.80f else 0.76f
                            !following -> if (isLightStyle) 0.68f else 0.62f
                            isLightStyle -> 0.62f
                            else -> 0.64f
                        }
                        if (current && showWordTiming && lyricLine.words.isNotEmpty()) {
                            val progress = computeLineKaraokeProgress(lyricLine, moment.atMs, nextAtMs, lyricTime)
                            KaraokeText(
                                text = lyricLine.text,
                                progress = progress,
                                accent = accent,
                                reduceMotion = reduceMotion,
                                modifier = Modifier.padding(top = 4.dp),
                                fontSizeSp = biSize,
                                normalColor = lyricInk.copy(alpha = biAlpha),
                                centered = centered,
                            )
                        } else {
                            Text(
                                text = lyricLine.text,
                                modifier = Modifier.padding(top = 4.dp),
                                fontSize = biSize.sp,
                                lineHeight = (biSize + 6).sp,
                                fontWeight = FontWeight.Normal,
                                color = lyricInk.copy(alpha = biAlpha),
                                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricCredits(credits: List<String>, ink: Color, accent: Color, light: Boolean, centered: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var clipped by remember(credits) { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Text(
            text = remember(credits) { credits.joinToString("  ·  ") },
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = ink.copy(alpha = if (light) 0.62f else 0.66f),
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
        )
        if (clipped || expanded) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(
                    stringResource(if (expanded) R.string.player_credits_collapse else R.string.player_credits_expand),
                    color = accent,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = ink.copy(alpha = 0.12f))
    }
}

@Composable
private fun InterludeDots(
    color: Color,
    playing: Boolean,
    reduceMotion: Boolean,
) {
    val transition = rememberInfiniteTransition(label = "间奏三点")
    val phase = if (playing && !reduceMotion) {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 3f,
            animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
            label = "相位",
        ).value
    } else {
        0f
    }
    val interludeLabel = stringResource(R.string.a11y_interlude)
    Row(
        modifier = Modifier.semantics { contentDescription = interludeLabel },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { idx ->
            val d = abs(phase - idx).coerceIn(0f, 1.5f)
            val active = if (playing && !reduceMotion) (1f - d / 1.5f).coerceIn(0f, 1f) else 0.45f
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .graphicsLayer {
                        val s = 0.85f + active * 0.25f
                        scaleX = s
                        scaleY = s
                    }
                    .alpha(0.30f + active * 0.70f)
                    .background(color, CircleShape),
            )
        }
    }
}

@Composable
internal fun VinylMissingCoverPlaceholder(
    isPlaying: Boolean,
    reduceMotion: Boolean,
) {
    val transition = rememberInfiniteTransition(label = "唱片旋转")
    val angle = if (isPlaying && !reduceMotion) {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing), RepeatMode.Restart),
            label = "角度",
        ).value
    } else {
        0f
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF23302B), Color(0xFF101513)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        val coverWidth = maxWidth
        val compact = coverWidth < 180.dp
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 18.dp),
        ) {
            Canvas(
                modifier = Modifier
                    .size(if (compact) coverWidth * 0.55f else 164.dp)
                    .graphicsLayer { rotationZ = angle },
            ) {
                val c = center
                val maxR = size.minDimension / 2f
                for (step in 1..4) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.08f + step * 0.02f),
                        radius = maxR * (step / 4f),
                        center = c,
                        style = Stroke(width = 1.4.dp.toPx()),
                    )
                }
                drawCircle(
                    color = LyricAccentDark.copy(alpha = 0.28f),
                    radius = maxR * 0.18f,
                    center = c,
                )
            }
            if (coverWidth >= 100.dp) {
                Text(
                    text = stringResource(R.string.a11y_no_cover),
                    fontSize = 11.5.sp,
                    letterSpacing = 1.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = Color.White.copy(alpha = 0.52f),
                )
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
