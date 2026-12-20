package app.easymusic.android.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按有界采样解码封面字节为 ImageBitmap，解码失败时返回 null。
 */
fun decodeBoundedCoverBitmap(
    bytes: ByteArray,
    maxSidePx: Int = 512,
): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSidePx) sample *= 2
    BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )?.asImageBitmap()
}.getOrNull()

/**
 * 在 IO 线程按有界采样解码本地封面文件，无文件或解码失败时返回 null。
 */
@Composable
fun rememberLocalCoverBitmap(
    file: File?,
    maxSidePx: Int = 192,
): ImageBitmap? {
    var image by remember(file?.path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file?.path, maxSidePx) {
        image = withContext(Dispatchers.IO) {
            file?.takeIf { it.isFile }?.let { target ->
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(target.path, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSidePx) sample *= 2
                    BitmapFactory.decodeFile(
                        target.path,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )?.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    return image
}

/**
 * M0-H 基线封面缩略图：有真实封面时裁切展示，无封面时以柔和圆角底色和专辑矢量占位，不使用合成样例图。
 */
@Composable
fun TrackCoverThumbnail(
    cover: ImageBitmap?,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    cornerRadius: Dp = 8.dp,
    isHighlighted: Boolean = false,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val containerColor = if (isHighlighted) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val iconTint = if (isHighlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.album_light),
                contentDescription = null,
                modifier = Modifier.size(size * 0.46f),
                tint = iconTint,
            )
        }
    }
}

/**
 * M0-H 基线公共歌曲行：52 dp 圆角 8 dp 封面、无白卡简洁排版、当前播放仅标题强调色与右侧操作区。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EasyMusicTrackRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cover: ImageBitmap? = null,
    isCurrentPlaying: Boolean = false,
    isUnavailable: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    trailingContent: @Composable RowScope.() -> Unit = {},
) {
    val currentLabel = stringResource(R.string.a11y_current_track)
    val playLabel = stringResource(R.string.a11y_play_track, title)
    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(
            enabled = !isUnavailable,
            role = Role.Button,
            onClickLabel = playLabel,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    } else {
        Modifier.clickable(
            enabled = !isUnavailable,
            role = Role.Button,
            onClickLabel = playLabel,
            onClick = onClick,
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .semantics { if (isCurrentPlaying) stateDescription = currentLabel }
            .then(clickMod)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TrackCoverThumbnail(
            cover = cover,
            size = 52.dp,
            cornerRadius = 8.dp,
            isHighlighted = isCurrentPlaying,
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = if (isCurrentPlaying) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isCurrentPlaying) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onBackground
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = if (isUnavailable) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.width(4.dp))
        trailingContent()
    }
}
