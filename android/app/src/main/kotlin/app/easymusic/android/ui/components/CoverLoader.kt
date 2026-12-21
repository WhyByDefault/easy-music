package app.easymusic.android.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 按当前账号分区隔离的有界封面加载器。
 *
 * 切换账号或服务器时重建实例，旧分区的内存缓存与迟到请求结果不会跨账号复用。
 */
class PartitionCoverLoader(
    private val partitionKey: String,
    private val canFetchOnline: Boolean,
    private val localCoverLookup: (trackId: String) -> File?,
    private val remoteCoverFetch: (coverId: String) -> ByteArray?,
    private val isStillCurrent: () -> Boolean,
    maxCacheEntries: Int = 96,
) {
    private val cache = object : LruCache<String, ImageBitmap>(maxCacheEntries) {}
    private val missingKeys = Collections.synchronizedSet(mutableSetOf<String>())
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<ImageBitmap?>>()
    private val fetchSemaphore = Semaphore(4)

    suspend fun load(
        trackId: String?,
        coverId: String?,
        maxSidePx: Int = 256,
    ): ImageBitmap? {
        val localFile = trackId?.let(localCoverLookup)?.takeIf { it.isFile }
        val key = when {
            localFile != null -> "$partitionKey|file:${localFile.path}|$maxSidePx"
            !coverId.isNullOrBlank() -> "$partitionKey|cover:$coverId|$maxSidePx"
            else -> return null
        }
        cache.get(key)?.let { return it }
        if (localFile == null && (!canFetchOnline || key in missingKeys)) return null

        val own = CompletableDeferred<ImageBitmap?>()
        val existing = inFlight.putIfAbsent(key, own)
        if (existing != null) {
            return existing.await()
        }
        return try {
            var invalidRemotePayload = false
            val decoded = withContext(Dispatchers.IO) {
                if (localFile != null) {
                    decodeBoundedFileBitmap(localFile, maxSidePx)
                } else if (!coverId.isNullOrBlank() && canFetchOnline && isStillCurrent()) {
                    fetchSemaphore.withPermit {
                        if (!isStillCurrent()) return@withPermit null
                        val bytes = remoteCoverFetch(coverId) ?: return@withPermit null
                        decodeBoundedCoverBitmap(bytes, maxSidePx).also { bitmap ->
                            if (bitmap == null) invalidRemotePayload = true
                        }
                    }
                } else {
                    null
                }
            }
            if (isStillCurrent()) {
                if (decoded != null) {
                    cache.put(key, decoded)
                    missingKeys.remove(key)
                } else if (invalidRemotePayload && localFile == null && canFetchOnline) {
                    // 仅对已返回但无法解码的坏图片写入 missingKeys；临时网络/服务失败允许后续重试。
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

    private fun decodeBoundedFileBitmap(file: File, maxSidePx: Int): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSidePx) sample *= 2
        BitmapFactory.decodeFile(
            file.path,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )?.asImageBitmap()
    }.getOrNull()
}

val LocalCoverLoader = staticCompositionLocalOf<PartitionCoverLoader?> { null }

/**
 * 便捷读取曲目封面：优先本地已下载封面，未命中则按受保护接口有界拉取并缓存。
 */
@Composable
fun rememberTrackCover(
    trackId: String?,
    coverId: String?,
    maxSidePx: Int = 256,
): ImageBitmap? {
    val loader = LocalCoverLoader.current
    var bitmap by remember(loader, trackId, coverId, maxSidePx) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(loader, trackId, coverId, maxSidePx) {
        bitmap = loader?.load(trackId, coverId, maxSidePx)
    }
    return bitmap
}

/**
 * 方向 A「澄净声场」封面氛围分析结果（ADR 0010）：
 * 含亮度钳制主底色、平均相对亮度与自适应遮罩强度，解决亮色封面发灰与撞顶栏问题。
 */
data class CoverAtmosphere(
    val baseTone: Color,
    val avgLuminance: Float,
    val topScrimAlpha: Float,
    val midScrimAlpha: Float,
    val bottomScrimAlpha: Float,
    val lyricOverlayAlpha: Float,
)

private val AtmosphereFallbackBase = Color(0xFF141A18)

fun analyzeCoverAtmosphere(image: ImageBitmap?): CoverAtmosphere {
    if (image == null) {
        return CoverAtmosphere(
            baseTone = AtmosphereFallbackBase,
            avgLuminance = 0.08f,
            topScrimAlpha = 0.34f,
            midScrimAlpha = 0.24f,
            bottomScrimAlpha = 0.72f,
            lyricOverlayAlpha = 0.56f,
        )
    }
    return runCatching {
        val bitmap = image.asAndroidBitmap()
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return@runCatching CoverAtmosphere(AtmosphereFallbackBase, 0.08f, 0.34f, 0.24f, 0.72f, 0.56f)
        }
        val bins = FloatArray(24)
        val rgb = Array(24) { FloatArray(3) }
        val hsv = FloatArray(3)
        var lumSum = 0f
        var lumCount = 0
        for (y in 0 until 32) {
            val py = (bitmap.height * y / 32).coerceIn(0, bitmap.height - 1)
            for (x in 0 until 32) {
                val px = (bitmap.width * x / 32).coerceIn(0, bitmap.width - 1)
                val c = Color(bitmap.getPixel(px, py))
                lumSum += c.luminance()
                lumCount++
                val hi = maxOf(c.red, c.green, c.blue)
                val lo = minOf(c.red, c.green, c.blue)
                if (hi < 0.14f || hi - lo < 0.055f) continue
                android.graphics.Color.colorToHSV(c.toArgb(), hsv)
                val i = ((hsv[0] / 15f).toInt() % 24).coerceIn(0, 23)
                val w = (hi - lo) * (0.5f + y / 32f)
                bins[i] += w
                rgb[i][0] += c.red * w
                rgb[i][1] += c.green * w
                rgb[i][2] += c.blue * w
            }
        }
        val avgLum = (lumSum / lumCount.coerceAtLeast(1)).coerceIn(0f, 1f)
        val best = bins.indices.maxByOrNull { bins[it] } ?: 0
        var baseTone = if (bins[best] >= 1f) {
            val values = rgb[best]
            val maxVal = maxOf(values[0], values[1], values[2]).coerceAtLeast(1e-4f)
            val factor = 0.42f / maxVal
            Color(
                red = (0.045f + values[0] * factor).coerceIn(0f, 1f),
                green = (0.045f + values[1] * factor).coerceIn(0f, 1f),
                blue = (0.045f + values[2] * factor).coerceIn(0f, 1f),
            )
        } else {
            AtmosphereFallbackBase
        }
        // 严格亮度钳制 <= 0.055，确保白色前景文本与未唱歌词稳定达 WCAG AA
        var guard = 0
        while (baseTone.luminance() > 0.055f && guard < 40) {
            baseTone = lerp(baseTone, Color.Black, 0.08f)
            guard++
        }
        baseTone = lerp(baseTone, Color(0xFF141819), 0.25f)
        val brightnessBoost = ((avgLum - 0.18f) / 0.55f).coerceIn(0f, 1f)
        CoverAtmosphere(
            baseTone = baseTone,
            avgLuminance = avgLum,
            topScrimAlpha = 0.34f + brightnessBoost * 0.24f,
            midScrimAlpha = 0.20f + brightnessBoost * 0.30f,
            bottomScrimAlpha = 0.68f + brightnessBoost * 0.16f,
            lyricOverlayAlpha = 0.36f + brightnessBoost * 0.24f,
        )
    }.getOrDefault(CoverAtmosphere(AtmosphereFallbackBase, 0.08f, 0.38f, 0.30f, 0.74f, 0.60f))
}

/**
 * 从真实封面提取低亮度主色调，对齐 M0-H 原型播放器取色策略并保证白色前景可读。
 */
fun extractCoverTone(image: ImageBitmap): Color? = runCatching {
    val bitmap = image.asAndroidBitmap()
    if (bitmap.width <= 0 || bitmap.height <= 0) return@runCatching null
    val bins = FloatArray(24)
    val rgb = Array(24) { FloatArray(3) }
    val hsv = FloatArray(3)
    for (y in 0 until 32) {
        val py = (bitmap.height * y / 32).coerceIn(0, bitmap.height - 1)
        for (x in 0 until 32) {
            val px = (bitmap.width * x / 32).coerceIn(0, bitmap.width - 1)
            val c = Color(bitmap.getPixel(px, py))
            val hi = maxOf(c.red, c.green, c.blue)
            val lo = minOf(c.red, c.green, c.blue)
            if (hi < 0.14f || hi - lo < 0.055f) continue
            android.graphics.Color.colorToHSV(c.toArgb(), hsv)
            val i = ((hsv[0] / 15f).toInt() % 24).coerceIn(0, 23)
            val w = (hi - lo) * (0.5f + y / 32f)
            bins[i] += w
            rgb[i][0] += c.red * w
            rgb[i][1] += c.green * w
            rgb[i][2] += c.blue * w
        }
    }
    val best = bins.indices.maxByOrNull { bins[it] } ?: return@runCatching null
    if (bins[best] < 1f) return@runCatching null
    val values = rgb[best]
    val maxVal = maxOf(values[0], values[1], values[2]).coerceAtLeast(1e-4f)
    val factor = 0.47f / maxVal
    var result = Color(
        red = (0.055f + values[0] * factor).coerceIn(0f, 1f),
        green = (0.055f + values[1] * factor).coerceIn(0f, 1f),
        blue = (0.055f + values[2] * factor).coerceIn(0f, 1f),
    )
    var guard = 0
    while (result.luminance() > 0.085f && guard < 32) {
        result = lerp(result, Color.Black, 0.07f)
        guard++
    }
    lerp(result, Color(0xFF464950), 0.32f)
}.getOrNull()

/**
 * 为播放器背景与歌词样式预览生成低分辨率柔化位图，兼容 API 26–30（无需硬件 Blur）。
 */
fun createBlurredBackdropBitmap(
    image: ImageBitmap,
    sidePx: Int = 64,
    radius: Int = 4,
    passes: Int = 2,
): ImageBitmap = runCatching {
    val src = image.asAndroidBitmap()
    val w = sidePx.coerceAtLeast(16)
    val h = (sidePx * src.height.toFloat() / src.width.coerceAtLeast(1)).toInt().coerceIn(16, 96)
    val scaled = Bitmap.createScaledBitmap(src, w, h, true)
    val working = IntArray(w * h)
    val temp = IntArray(w * h)
    scaled.getPixels(working, 0, w, 0, 0, w, h)
    if (scaled != src) scaled.recycle()

    repeat(passes) {
        // 水平均值模糊
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                var r = 0
                var g = 0
                var b = 0
                var count = 0
                for (dx in -radius..radius) {
                    val nx = (x + dx).coerceIn(0, w - 1)
                    val p = working[rowOffset + nx]
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                    count++
                }
                temp[rowOffset + x] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
            }
        }
        // 垂直均值模糊
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0
                var g = 0
                var b = 0
                var count = 0
                for (dy in -radius..radius) {
                    val ny = (y + dy).coerceIn(0, h - 1)
                    val p = temp[ny * w + x]
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                    count++
                }
                working[y * w + x] = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
            }
        }
    }

    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(working, 0, w, 0, 0, w, h)
    out.asImageBitmap()
}.getOrDefault(image)
