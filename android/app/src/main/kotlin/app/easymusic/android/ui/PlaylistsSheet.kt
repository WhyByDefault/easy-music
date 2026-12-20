package app.easymusic.android.ui

import AssetTrack
import PlaylistDetail
import PlaylistSummary
import PlaylistUpdate
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.easymusic.android.library.PersonalLibrary
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistsSheet(
    library: PersonalLibrary,
    epoch: Long,
    profile: SavedServerProfile,
    trackToAdd: PlaybackTrack?,
    queueTracks: List<PlaybackTrack>,
    onPlay: (AssetTrack) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    var public by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf(emptyList<PlaylistSummary>()) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<PlaylistDetail?>(null) }
    var draft by remember { mutableStateOf<PlaylistUpdate?>(null) }
    var draftTracks by remember { mutableStateOf(emptyList<AssetTrack>()) }
    var reference by remember { mutableStateOf<PlaylistDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var chooseQueueTracks by remember { mutableStateOf(false) }
    var cover by remember { mutableStateOf<ImageBitmap?>(null) }

    fun submit(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { block() } finally { busy = false }
        }
    }

    fun <T> read(result: ScopedCallResult<T>): T? = when (result) {
        is ScopedCallResult.Success -> result.value
        is ScopedCallResult.Failure -> {
            error = if (result.error.code == "playlist_version_conflict") {
                "歌单已有更新，已保留当前编辑。请查看最新版本。"
            } else if (result.error.code == "playlist_track_unavailable") {
                "部分曲目已不可添加，请调整待保存曲目后重试。"
            } else result.error.detail
            null
        }
        ScopedCallResult.StaleDiscarded -> null
    }

    suspend fun loadPage(next: String? = null) {
        val page = read(withContext(Dispatchers.IO) { library.playlists(epoch, profile, public, next) }) ?: return
        rows = if (next == null) page.items else (rows + page.items).distinctBy { it.id }
        cursor = page.nextCursor
    }

    fun update(detailToShow: PlaylistDetail, pending: PlaylistUpdate? = null, tracks: List<AssetTrack> = detailToShow.tracks) {
        detail = detailToShow
        draft = pending ?: detailToShow.playlist.let {
            PlaylistUpdate(it.version, it.title, it.description, it.public, detailToShow.tracks.map(AssetTrack::trackId))
        }
        draftTracks = tracks
        reference = null
    }

    fun editTracks(tracks: List<AssetTrack>) {
        draftTracks = tracks
        draft = draft?.copy(trackIds = tracks.map(AssetTrack::trackId))
    }

    LaunchedEffect(Unit) { submit { loadPage() } }
    val summary = detail?.playlist
    LaunchedEffect(summary?.id, summary?.version, summary?.hasCover) {
        cover = null
        val item = summary?.takeIf { it.hasCover } ?: return@LaunchedEffect
        cover = withContext(Dispatchers.IO) {
            val result = library.cover(epoch, profile, item.id) as? ScopedCallResult.Success ?: return@withContext null
            val bytes = result.value
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 256) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.asImageBitmap()
        }
    }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val item = summary ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        submit {
            val image = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = resolver.getType(uri)?.takeIf { it == "image/png" || it == "image/jpeg" } ?: return@runCatching null
                    val bytes = resolver.openInputStream(uri)?.use { PersonalLibrary.readBounded(it, PersonalLibrary.MAX_COVER_BYTES) }
                        ?: return@runCatching null
                    mime to bytes
                }.getOrNull()
            }
            if (image == null) {
                error = "请选择不超过 4 MB 的 PNG 或 JPEG 图片"
            } else {
                read(withContext(Dispatchers.IO) { library.setCover(epoch, profile, item.id, item.version, image.first, image.second) })
                    ?.let { update(it, draft?.copy(version = it.playlist.version), draftTracks) }
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val current = detail
        val edit = draft
        LazyColumn(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                Row {
                    Text(if (trackToAdd == null) "歌单" else "加入歌单", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("收起") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) Text("正在处理…")
            }
            if (current == null || edit == null) {
                item {
                    FilterChip(selected = !public, onClick = { if (public) submit { public = false; rows = emptyList(); loadPage() } },
                        label = { Text("我的歌单") })
                    if (trackToAdd == null && (profile.playlistSubscriptions || profile.playlistCopy)) {
                        FilterChip(selected = public, onClick = { if (!public) submit { public = true; rows = emptyList(); loadPage() } },
                            label = { Text("公开歌单") })
                    }
                    TextButton(enabled = !busy, onClick = { creating = true }) { Text("新建歌单") }
                }
                val visible = if (trackToAdd != null) rows.filter { it.owned } else rows
                itemsIndexed(visible, key = { _, item -> item.id }) { _, item ->
                    TextButton(enabled = !busy, onClick = {
                        submit {
                            val full = read(withContext(Dispatchers.IO) { library.playlist(epoch, profile, item.id) }) ?: return@submit
                            update(full)
                            if (trackToAdd != null && full.tracks.none { it.trackId == trackToAdd.trackId }) {
                                editTracks(full.tracks + AssetTrack(trackToAdd.trackId, trackToAdd.title, trackToAdd.artist, "active"))
                            }
                        }
                    }) { Text(item.title + if (item.subscribed) " · 已订阅" else "") }
                }
                item {
                    if (rows.isEmpty() && !busy) Text("暂无歌单")
                    cursor?.let { next -> TextButton(enabled = !busy, onClick = { submit { loadPage(next) } }) { Text("加载更多") } }
                }
            } else {
                val item = current.playlist
                item {
                    TextButton(enabled = !busy, onClick = { detail = null; draft = null; submit { loadPage() } }) { Text("返回歌单列表") }
                    cover?.let { Image(it, contentDescription = "歌单封面", modifier = Modifier.size(80.dp)) }
                    if (item.owned) {
                        OutlinedTextField(edit.title, { draft = edit.copy(title = it) }, enabled = !busy, label = { Text("标题") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(edit.description, { draft = edit.copy(description = it) }, enabled = !busy, label = { Text("说明") }, modifier = Modifier.fillMaxWidth())
                        FilterChip(selected = edit.public, enabled = !busy, onClick = { draft = edit.copy(public = !edit.public) }, label = { Text(if (edit.public) "公开" else "私密") })
                        TextButton(enabled = !busy && edit.title.isNotBlank(), onClick = {
                            submit { read(withContext(Dispatchers.IO) { library.update(epoch, profile, item.id, edit) })?.let { update(it) } }
                        }) { Text("保存修改") }
                        if (queueTracks.isNotEmpty()) TextButton(enabled = !busy, onClick = { chooseQueueTracks = true }) {
                            Text("从播放队列添加")
                        }
                        TextButton(enabled = !busy, onClick = {
                            submit { reference = read(withContext(Dispatchers.IO) { library.playlist(epoch, profile, item.id) }) }
                        }) { Text("查看最新版本") }
                        TextButton(enabled = !busy, onClick = { coverPicker.launch(arrayOf("image/png", "image/jpeg")) }) { Text("更换封面") }
                        if (item.hasCover) TextButton(enabled = !busy, onClick = {
                            submit {
                                read(withContext(Dispatchers.IO) { library.removeCover(epoch, profile, item.id, item.version) })
                                    ?.let { update(it, edit.copy(version = it.playlist.version), draftTracks) }
                            }
                        }) { Text("移除封面") }
                        TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("删除歌单") }
                    } else {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Text(item.description)
                        if (profile.playlistSubscriptions) TextButton(enabled = !busy, onClick = {
                            submit {
                                if (read(withContext(Dispatchers.IO) { library.subscribe(epoch, profile, item.id, !item.subscribed) }) != null) {
                                    read(withContext(Dispatchers.IO) { library.playlist(epoch, profile, item.id) })?.let { update(it) }
                                }
                            }
                        }) { Text(if (item.subscribed) "取消订阅" else "订阅") }
                        if (item.public && profile.playlistCopy) TextButton(enabled = !busy, onClick = {
                            submit { read(withContext(Dispatchers.IO) { library.copy(epoch, profile, item.id) })?.let { update(it) } }
                        }) { Text("复制为私密歌单") }
                    }
                }
                itemsIndexed(draftTracks) { index, track ->
                    Row {
                        Column(Modifier.weight(1f)) {
                            Text(track.title)
                            Text(when (track.status) {
                                "delisted" -> "已下架"
                                "missing", "unavailable" -> "暂不可播放"
                                else -> track.artist
                            })
                        }
                        if (track.status == "active") TextButton(onClick = { onPlay(track) }) { Text("播放") }
                        if (item.owned && !busy) PlaybackItemMenu("歌单第 ${index + 1} 项，更多操作") { dismiss ->
                            PlaybackMenuAction("上移", dismiss, {
                                editTracks(draftTracks.toMutableList().apply { add(index - 1, removeAt(index)) })
                            }, enabled = index > 0)
                            PlaybackMenuAction("下移", dismiss, {
                                editTracks(draftTracks.toMutableList().apply { add(index + 1, removeAt(index)) })
                            }, enabled = index < draftTracks.lastIndex)
                            PlaybackMenuAction("移除", dismiss, { editTracks(draftTracks.toMutableList().apply { removeAt(index) }) })
                        }
                    }
                }
            }
        }
    }

    if (creating) {
        var title by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("新建私密歌单") },
            text = { OutlinedTextField(title, { title = it }, label = { Text("标题") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = title.isNotBlank() && !busy, onClick = {
                    submit {
                        val fresh = read(withContext(Dispatchers.IO) { library.create(epoch, profile, title, "") }) ?: return@submit
                        update(fresh)
                        creating = false
                        if (trackToAdd != null) editTracks(listOf(AssetTrack(trackToAdd.trackId, trackToAdd.title, trackToAdd.artist, "active")))
                    }
                }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("取消") } },
        )
    }
    if (confirmDelete && summary != null) {
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("删除歌单？") },
            text = { Text("将删除「${summary.title}」及其曲序。") },
            confirmButton = { TextButton(onClick = {
                confirmDelete = false
                submit {
                    if (read(withContext(Dispatchers.IO) { library.delete(epoch, profile, summary.id, summary.version) }) != null) {
                        detail = null
                        draft = null
                        loadPage()
                    }
                }
            }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
    if (chooseQueueTracks) {
        val available = queueTracks.distinctBy { it.trackId }.filter { queued -> draftTracks.none { it.trackId == queued.trackId } }
        var selected by remember { mutableStateOf(emptySet<String>()) }
        val additions = available.filter { it.trackId in selected }
        AlertDialog(
            onDismissRequest = { chooseQueueTracks = false },
            title = { Text("从播放队列添加曲目") },
            text = {
                LazyColumn(Modifier.fillMaxHeight(.55f)) {
                    if (available.isEmpty()) item { Text("队列曲目已在歌单中") }
                    itemsIndexed(available, key = { _, track -> track.trackId }) { _, track ->
                        FilterChip(
                            selected = track.trackId in selected,
                            onClick = {
                                selected = if (track.trackId in selected) selected - track.trackId
                                else selected + track.trackId
                            },
                            label = { Text(track.title) },
                        )
                    }
                }
            },
            confirmButton = { TextButton(enabled = additions.isNotEmpty() && draftTracks.size + additions.size <= 1000, onClick = {
                val newTracks = additions.map {
                    AssetTrack(it.trackId, it.title, it.artist, "active")
                }
                editTracks(draftTracks + newTracks)
                chooseQueueTracks = false
            }) { Text("加入待保存修改") } },
            dismissButton = { TextButton(onClick = { chooseQueueTracks = false }) { Text("取消") } },
        )
    }
    reference?.let { latest ->
        AlertDialog(onDismissRequest = { reference = null }, title = { Text("最新歌单 · 版本 ${latest.playlist.version}") },
            text = {
                Column {
                    Text(latest.playlist.title)
                    Text(latest.playlist.description)
                    Text(if (latest.playlist.public) "公开" else "私密")
                    Text(latest.tracks.take(10).joinToString("、") { it.title })
                    Text("当前编辑仍可返回查看。")
                }
            },
            confirmButton = { TextButton(onClick = { reference = null }) { Text("返回编辑") } },
            dismissButton = { TextButton(onClick = { update(latest) }) { Text("放弃编辑并载入") } },
        )
    }
}
