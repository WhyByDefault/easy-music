package app.easymusic.android.ui.components

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.easymusic.android.R
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 按当前账号分区隔离的有界歌单封面加载器（ADR 0012）。
 *
 * 切换账号或服务器时由上层重建实例，避免不同分区的歌单封面串用。
 */
class PartitionPlaylistCoverLoader(
    private val partitionKey: String,
    private val canFetchOnline: Boolean,
    private val remoteCoverFetch: (playlistId: String) -> ByteArray?,
    private val isStillCurrent: () -> Boolean,
    maxCacheEntries: Int = 64,
) {
    private val cache = object : LruCache<String, ImageBitmap>(maxCacheEntries) {}
    private val missingKeys = Collections.synchronizedSet(mutableSetOf<String>())
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()
    private val fetchSemaphore = Semaphore(4)

    suspend fun load(
        playlistId: String,
        version: Long,
        hasCover: Boolean,
        maxSidePx: Int = 384,
    ): ImageBitmap? {
        if (!hasCover || !canFetchOnline) return null
        val key = "$partitionKey|pl:$playlistId:v$version|$maxSidePx"
        cache.get(key)?.let { return it }
        if (key in missingKeys) return null

        val own = CompletableDeferred<ImageBitmap?>()
        val existing = inFlight.putIfAbsent(key, own)
        if (existing != null) return existing.await()

        return try {
            var invalidPayload = false
            val decoded = withContext(Dispatchers.IO) {
                fetchSemaphore.withPermit {
                    if (!isStillCurrent()) return@withPermit null
                    val bytes = remoteCoverFetch(playlistId) ?: return@withPermit null
                    decodeBoundedCoverBitmap(bytes, maxSidePx).also { bmp ->
                        if (bmp == null) invalidPayload = true
                    }
                }
            }
            if (isStillCurrent()) {
                if (decoded != null) {
                    cache.put(key, decoded)
                    missingKeys.remove(key)
                } else if (invalidPayload) {
                    missingKeys.add(key)
                }
            }
            val result = if (isStillCurrent()) decoded else null
            own.complete(result)
            result
        } catch (c: CancellationException) {
            own.complete(null)
            throw c
        } catch (t: Throwable) {
            own.completeExceptionally(t)
            null
        } finally {
            inFlight.remove(key, own)
        }
    }
}

val LocalPlaylistCoverLoader = staticCompositionLocalOf<PartitionPlaylistCoverLoader?> { null }

/** 读取真实歌单封面，未设置或加载失败时返回 null。 */
@Composable
fun rememberPlaylistCover(
    playlistId: String?,
    version: Long,
    hasCover: Boolean,
    maxSidePx: Int = 384,
): ImageBitmap? {
    val loader = LocalPlaylistCoverLoader.current
    var bitmap by remember(loader, playlistId, version, hasCover, maxSidePx) {
        mutableStateOf<ImageBitmap?>(null)
    }
    LaunchedEffect(loader, playlistId, version, hasCover, maxSidePx) {
        bitmap = if (playlistId != null && hasCover) {
            loader?.load(playlistId, version, hasCover, maxSidePx)
        } else {
            null
        }
    }
    return bitmap
}

/** 翡翠同心唱片纹缺图占位（浅/深主题自适应，无合成样例图）。 */
@Composable
fun EmeraldVinylPlaceholder(
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val bgTop = MaterialTheme.colorScheme.surfaceContainerHighest
    val bgBottom = MaterialTheme.colorScheme.surfaceContainer
    Box(
        modifier = modifier.background(Brush.linearGradient(listOf(bgTop, bgBottom))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = minOf(size.width, size.height) * 0.44f
            for (step in 1..4) {
                val r = maxR * (step / 4f)
                drawCircle(
                    color = accent.copy(alpha = if (step == 1) 0.30f else 0.14f),
                    radius = r,
                    center = center,
                    style = Stroke(width = if (step == 1) 2.2f else 1.5f),
                )
            }
            drawCircle(
                color = accent.copy(alpha = 0.24f),
                radius = maxR * 0.18f,
                center = center,
            )
        }
    }
}

/** 歌单圆角封面：有真实封面时裁切展示，缺图时使用同心翡翠唱片纹占位。 */
@Composable
fun PlaylistArtwork(
    cover: ImageBitmap?,
    cornerRadius: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            EmeraldVinylPlaceholder(modifier = Modifier.fillMaxSize())
        }
    }
}

/** 歌单可见性 / 订阅状态小徽章（图标 + 文字双重语义）。 */
@Composable
fun PlaylistStatusBadge(
    isPublic: Boolean,
    subscribed: Boolean = false,
    onHeroTint: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val container = when {
        subscribed -> colors.primary.copy(alpha = if (onHeroTint) 0.18f else 0.12f)
        isPublic -> colors.secondaryContainer.copy(alpha = if (onHeroTint) 0.82f else 0.88f)
        else -> colors.surfaceContainerHighest.copy(alpha = if (onHeroTint) 0.78f else 0.92f)
    }
    val contentTint = if (subscribed) colors.primary else colors.onSurfaceVariant
    val iconRes = if (isPublic) R.drawable.ic_globe else R.drawable.ic_lock
    val text = stringResource(
        when {
            subscribed -> R.string.playlist_badge_subscribed
            isPublic -> R.string.playlist_badge_public
            else -> R.string.playlist_badge_private
        },
    )
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = contentTint,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = contentTint,
                maxLines = 1,
            )
        }
    }
}

/** 播放中三柱均衡律动（尊重系统减少动画设置）。 */
@Composable
fun PlayingBarsIndicator(
    isPlaying: Boolean,
    reduceMotion: Boolean,
    color: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "eq")
    val bar1 by if (isPlaying && !reduceMotion) {
        infinite.animateFloat(
            initialValue = 0.28f,
            targetValue = 0.96f,
            animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "b1",
        )
    } else remember { mutableFloatStateOf(0.45f) }
    val bar2 by if (isPlaying && !reduceMotion) {
        infinite.animateFloat(
            initialValue = 0.92f,
            targetValue = 0.30f,
            animationSpec = infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "b2",
        )
    } else remember { mutableFloatStateOf(0.80f) }
    val bar3 by if (isPlaying && !reduceMotion) {
        infinite.animateFloat(
            initialValue = 0.42f,
            targetValue = 0.90f,
            animationSpec = infiniteRepeatable(tween(370, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "b3",
        )
    } else remember { mutableFloatStateOf(0.55f) }

    Row(
        modifier = modifier.height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        listOf(bar1, bar2, bar3).forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height((14f * fraction).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color),
            )
        }
    }
}

/** 提取封面主色调，用于歌单详情页头部柔和氛围渐变（亮/暗主题均保证 WCAG AA 可读性）。 */
fun extractPlaylistHeroTint(image: ImageBitmap?, isDark: Boolean): Color {
    val fallback = if (isDark) Color(0xFF1A2923) else Color(0xFFDDEAE4)
    if (image == null) return fallback
    return runCatching {
        val src = image.asAndroidBitmap()
        if (src.width <= 0 || src.height <= 0) return@runCatching fallback
        val scaled = Bitmap.createScaledBitmap(src, 24, 24, true)
        val bins = FloatArray(24)
        val rgb = Array(24) { FloatArray(3) }
        val hsv = FloatArray(3)
        for (y in 0 until 24) {
            for (x in 0 until 24) {
                val c = Color(scaled.getPixel(x, y))
                val hi = maxOf(c.red, c.green, c.blue)
                val lo = minOf(c.red, c.green, c.blue)
                if (hi < 0.14f || hi - lo < 0.05f) continue
                android.graphics.Color.colorToHSV(c.toArgb(), hsv)
                val i = ((hsv[0] / 15f).toInt() % 24).coerceIn(0, 23)
                val w = hi - lo
                bins[i] += w
                rgb[i][0] += c.red * w
                rgb[i][1] += c.green * w
                rgb[i][2] += c.blue * w
            }
        }
        if (scaled != src) scaled.recycle()
        val best = bins.indices.maxByOrNull { bins[it] } ?: return@runCatching fallback
        if (bins[best] < 0.6f) return@runCatching fallback
        val v = rgb[best]
        val maxV = maxOf(v[0], v[1], v[2]).coerceAtLeast(1e-4f)
        var raw = Color(
            red = (v[0] / maxV).coerceIn(0f, 1f),
            green = (v[1] / maxV).coerceIn(0f, 1f),
            blue = (v[2] / maxV).coerceIn(0f, 1f),
        )
        if (isDark) {
            var guard = 0
            while (raw.luminance() > 0.075f && guard < 36) {
                raw = lerp(raw, Color(0xFF151718), 0.12f)
                guard++
            }
            lerp(raw, Color(0xFF151718), 0.18f)
        } else {
            lerp(raw, Color(0xFFF5F7F9), 0.80f)
        }
    }.getOrDefault(fallback)
}
