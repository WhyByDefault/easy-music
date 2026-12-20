package app.easymusic.android.ui

import AssetTrack
import FavoritePage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import app.easymusic.android.R
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.ui.components.EasyMusicTrackRow
import kotlinx.coroutines.launch

/** 展示当前账号的在线收藏。调用方切换账号时关闭面板。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoritesSheet(
    load: suspend (cursor: String?) -> ScopedCallResult<FavoritePage>,
    remove: suspend (trackId: String) -> ScopedCallResult<Unit>,
    onPlay: (AssetTrack) -> Unit,
    onDismiss: () -> Unit,
    isOffline: Boolean = false,
    downloadedTrackIds: Set<String> = emptySet(),
    onGoToLibrary: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var resultNotice by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf(emptyList<AssetTrack>()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(emptySet<String>()) }
    var removeFailed by remember { mutableStateOf<String?>(null) }

    suspend fun loadPage(cursor: String?) {
        loading = true
        loadFailed = false
        try {
            when (val result = load(cursor)) {
                is ScopedCallResult.Success -> {
                    tracks = (if (cursor == null) result.value.items else tracks + result.value.items)
                        .distinctBy(AssetTrack::trackId)
                    nextCursor = result.value.nextCursor?.takeIf { it != cursor }
                }
                is ScopedCallResult.Failure -> loadFailed = true
                ScopedCallResult.StaleDiscarded -> Unit
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { loadPage(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        resultNotice?.let { notice ->
            Text(notice, modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite })
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.a11y_my_favorites),
                        modifier = Modifier.weight(1f).semantics { heading() },
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.a11y_close)) }
                }
            }

            if (tracks.isEmpty() && nextCursor == null && !loading && !loadFailed) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = stringResource(R.string.a11y_favorites_empty),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.a11y_favorites_empty_help),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (onGoToLibrary != null) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        onDismiss()
                                        onGoToLibrary()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.a11y_visit_library)) }
                            }
                        }
                    }
                }
            }

            items(tracks, key = AssetTrack::trackId) { track ->
                val isDownloaded = track.trackId in downloadedTrackIds
                val statusLabel = when (track.status) {
                    "active" -> when {
                        isOffline && isDownloaded -> "可离线播放"
                        isOffline -> "离线不可播"
                        isDownloaded -> "已离线"
                        else -> ""
                    }
                    "delisted" -> "已下架"
                    "missing" -> "曲目缺失"
                    else -> "暂不可用"
                }
                val unavailable = track.status != "active" || (isOffline && !isDownloaded)
                val subtitle = buildList {
                    if (track.artist.isNotBlank()) add(track.artist)
                    if (statusLabel.isNotBlank()) add(statusLabel)
                    if (removeFailed == track.trackId) add("取消收藏失败，请重试")
                }.joinToString(" · ")

                val removeLabel = stringResource(R.string.a11y_remove_favorite, track.title)
                EasyMusicTrackRow(
                    title = track.title,
                    subtitle = subtitle.ifBlank { "未知艺人" },
                    onClick = { if (!unavailable) onPlay(track) },
                    isUnavailable = unavailable,
                ) {
                    TextButton(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = removeLabel },
                        enabled = !loading && track.trackId !in removing,
                        onClick = {
                            removing = removing + track.trackId
                            if (removeFailed == track.trackId) removeFailed = null
                            scope.launch {
                                try {
                                    when (remove(track.trackId)) {
                                        is ScopedCallResult.Success -> {
                                            tracks = tracks.filterNot { it.trackId == track.trackId }
                                            resultNotice = context.getString(R.string.a11y_favorite_removed, track.title)
                                        }
                                        is ScopedCallResult.Failure -> {
                                            removeFailed = track.trackId
                                            resultNotice = context.getString(R.string.a11y_remove_failed, track.title)
                                        }
                                        ScopedCallResult.StaleDiscarded -> Unit
                                    }
                                } finally {
                                    removing = removing - track.trackId
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.a11y_remove_favorite_short), fontSize = 13.sp) }
                }
            }

            item {
                if (loading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                } else if (loadFailed || nextCursor != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (loadFailed) {
                            Text(
                                text = "收藏读取失败，请重试",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        TextButton(
                            enabled = removing.isEmpty(),
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = {
                                loading = true
                                scope.launch { loadPage(nextCursor) }
                            },
                        ) { Text(if (loadFailed) "重试" else stringResource(R.string.a11y_load_more)) }
                    }
                }
            }
        }
    }
}
