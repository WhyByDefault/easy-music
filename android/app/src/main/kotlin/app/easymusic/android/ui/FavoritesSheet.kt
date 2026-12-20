package app.easymusic.android.ui

import AssetTrack
import FavoritePage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.easymusic.android.session.ScopedCallResult
import kotlinx.coroutines.launch

/** 展示当前账号的在线收藏。调用方切换账号时关闭面板。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoritesSheet(
    load: suspend (cursor: String?) -> ScopedCallResult<FavoritePage>,
    remove: suspend (trackId: String) -> ScopedCallResult<Unit>,
    onPlay: (AssetTrack) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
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
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.86f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("收藏", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("收起") }
                }
                if (tracks.isEmpty() && nextCursor == null && !loading && !loadFailed) {
                    Text("暂无收藏，可从曲库加入喜欢的曲目")
                }
            }
            items(tracks, key = AssetTrack::trackId) { track ->
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val status = when (track.status) {
                            "active" -> ""
                            "delisted" -> "已下架"
                            "missing" -> "曲目缺失"
                            else -> "暂不可用"
                        }
                        val label = listOf(track.artist, status).filter(String::isNotBlank).joinToString(" · ")
                        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.bodySmall)
                        if (removeFailed == track.trackId) {
                            Text("取消收藏失败，请重试", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (track.status == "active") {
                        TextButton(
                            modifier = Modifier.semantics { contentDescription = "播放 ${track.title}" },
                            onClick = { onPlay(track) },
                        ) { Text("播放") }
                    }
                    TextButton(
                        modifier = Modifier.semantics { contentDescription = "取消收藏 ${track.title}" },
                        enabled = !loading && track.trackId !in removing,
                        onClick = {
                            removing = removing + track.trackId
                            if (removeFailed == track.trackId) removeFailed = null
                            scope.launch {
                                try {
                                    when (remove(track.trackId)) {
                                        is ScopedCallResult.Success -> tracks = tracks.filterNot { it.trackId == track.trackId }
                                        is ScopedCallResult.Failure -> removeFailed = track.trackId
                                        ScopedCallResult.StaleDiscarded -> Unit
                                    }
                                } finally {
                                    removing = removing - track.trackId
                                }
                            }
                        },
                    ) { Text("取消收藏") }
                }
                HorizontalDivider()
            }
            item {
                if (loading) {
                    CircularProgressIndicator()
                } else if (loadFailed || nextCursor != null) {
                    if (loadFailed) Text("收藏读取失败，请重试", color = MaterialTheme.colorScheme.error)
                    TextButton(
                        enabled = removing.isEmpty(),
                        onClick = {
                            loading = true
                            scope.launch { loadPage(nextCursor) }
                        },
                    ) { Text(if (loadFailed) "重试" else "加载更多") }
                }
            }
        }
    }
}
