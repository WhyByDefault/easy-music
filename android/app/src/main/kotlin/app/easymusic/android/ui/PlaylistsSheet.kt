package app.easymusic.android.ui

import AssetTrack
import PlaylistDetail
import PlaylistSummary
import PlaylistUpdate
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import app.easymusic.android.library.PersonalLibrary
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.ui.components.EasyMusicTextField
import app.easymusic.android.ui.components.EasyMusicTrackRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PlaylistsSheet(
    library: PersonalLibrary,
    epoch: Long,
    profile: SavedServerProfile,
    trackToAdd: PlaybackTrack?,
    initialPlaylistId: String? = null,
    queueTracks: List<PlaybackTrack>,
    onPlay: (playlistId: String, tracks: List<AssetTrack>, index: Int) -> Unit,
    isOffline: Boolean = false,
    downloadedTrackIds: Set<String> = emptySet(),
    onGoToLibrary: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resolver = context.contentResolver
    val publicLabel = stringResource(R.string.a11y_public)
    val privateLabel = stringResource(R.string.a11y_private)
    var public by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf(emptyList<PlaylistSummary>()) }
    var cursor by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<PlaylistDetail?>(null) }
    var draft by remember { mutableStateOf<PlaylistUpdate?>(null) }
    var draftTracks by remember { mutableStateOf(emptyList<AssetTrack>()) }
    var reference by remember { mutableStateOf<PlaylistDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var chooseQueueTracks by remember { mutableStateOf(false) }
    var cover by remember { mutableStateOf<ImageBitmap?>(null) }

    fun submit(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        notice = null
        scope.launch {
            try { block() } finally { busy = false }
        }
    }

    fun <T> read(result: ScopedCallResult<T>): T? = when (result) {
        is ScopedCallResult.Success -> result.value
        is ScopedCallResult.Failure -> {
            error = if (result.error.code == "playlist_version_conflict") {
                context.getString(R.string.fix_playlists_sheet_0)
            } else if (result.error.code == "playlist_track_unavailable") {
                context.getString(R.string.fix_playlists_sheet_1)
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

    var openingPlaylistId by remember(initialPlaylistId) { mutableStateOf(initialPlaylistId) }

    suspend fun openInitialView() {
        val id = openingPlaylistId
        if (id == null) {
            loadPage()
        } else {
            val loaded = read(withContext(Dispatchers.IO) { library.playlist(epoch, profile, id) }) ?: return
            update(loaded)
            openingPlaylistId = null
        }
    }

    LaunchedEffect(initialPlaylistId) { submit { openInitialView() } }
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
                error = context.getString(R.string.fix_playlists_sheet_2)
            } else {
                read(withContext(Dispatchers.IO) { library.setCover(epoch, profile, item.id, item.version, image.first, image.second) })
                    ?.let { update(it, draft?.copy(version = it.playlist.version), draftTracks) }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        val current = detail
        val edit = draft
        notice?.let {
            Text(it, modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp)
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f),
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
                    if (current != null) {
                        TextButton(
                            enabled = !busy,
                            onClick = { detail = null; draft = null; submit { loadPage() } },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.a11y_back)) }
                        Text(
                            text = current.playlist.title,
                            modifier = Modifier.weight(1f).semantics { heading() },
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    } else {
                        Text(
                            text = if (trackToAdd == null) stringResource(R.string.a11y_playlist) else stringResource(R.string.a11y_add_playlist, trackToAdd.title),
                            modifier = Modifier.weight(1f).semantics { heading() },
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.a11y_close)) }
                }
                error?.let {
                    Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                }
                if (error != null && current == null && rows.isEmpty() && !busy) {
                    TextButton(onClick = { submit { openInitialView() } }) {
                        Text(stringResource(R.string.home_reload))
                    }
                }
                if (busy) {
                    Text(stringResource(R.string.a11y_processing), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (openingPlaylistId != null) return@LazyColumn
            if (current == null || edit == null) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = !public,
                            onClick = { if (public) submit { public = false; rows = emptyList(); loadPage() } },
                            label = { Text(stringResource(R.string.a11y_my_playlists)) },
                        )
                        if (trackToAdd == null && (profile.playlistSubscriptions || profile.playlistCopy)) {
                            FilterChip(
                                selected = public,
                                onClick = { if (!public) submit { public = true; rows = emptyList(); loadPage() } },
                                label = { Text(stringResource(R.string.a11y_public_playlists)) },
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            enabled = !busy,
                            onClick = { creating = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.a11y_playlist_create)) }
                    }
                }
                val visible = if (trackToAdd != null) rows.filter { it.owned } else rows
                if (visible.isEmpty() && !busy) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = if (public) stringResource(R.string.a11y_playlist_empty_public) else stringResource(R.string.a11y_playlist_empty),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = if (public) {
                                        stringResource(R.string.a11y_playlist_empty_public_help)
                                    } else {
                                        stringResource(R.string.a11y_playlist_empty_help)
                                    },
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!public) {
                                    Spacer(Modifier.height(8.dp))
                                    TextButton(
                                        enabled = !busy,
                                        onClick = { creating = true },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(stringResource(R.string.a11y_playlist_new)) }
                                }
                            }
                        }
                    }
                }
                itemsIndexed(visible, key = { _, item -> item.id }) { _, item ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy, role = Role.Button, onClickLabel = stringResource(R.string.a11y_playlist_choose, item.title)) {
                                submit {
                                    val full = read(withContext(Dispatchers.IO) { library.playlist(epoch, profile, item.id) }) ?: return@submit
                                    update(full)
                                    if (trackToAdd != null) {
                                        if (full.tracks.none { it.trackId == trackToAdd.trackId }) {
                                            editTracks(full.tracks + AssetTrack(trackToAdd.trackId, trackToAdd.title, trackToAdd.artist, "active"))
                                            notice = context.getString(R.string.a11y_playlist_pending, trackToAdd.title)
                                        } else {
                                            notice = context.getString(R.string.a11y_playlist_contains, trackToAdd.title)
                                        }
                                    }
                                }
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.playlist_play_round),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val badge = buildList {
                                    add(if (item.public) publicLabel else privateLabel)
                                    if (item.subscribed) add(context.getString(R.string.fix_playlists_sheet_3))
                                }.joinToString(" · ")
                                Text(
                                    text = badge,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
                        }
                    }
                }
                item {
                    cursor?.let { next ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            TextButton(
                                enabled = !busy,
                                onClick = { submit { loadPage(next) } },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.a11y_load_more)) }
                        }
                    }
                }
            } else {
                val item = current.playlist
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            cover?.let {
                                Image(
                                    bitmap = it,
                                    contentDescription = context.getString(R.string.fix_playlists_sheet_4),
                                    modifier = Modifier
                                        .size(80.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                            if (item.owned) {
                                EasyMusicTextField(
                                    value = edit.title,
                                    onValueChange = { draft = edit.copy(title = it) },
                                    label = stringResource(R.string.a11y_playlist_title),
                                    enabled = !busy,
                                )
                                EasyMusicTextField(
                                    value = edit.description,
                                    onValueChange = { draft = edit.copy(description = it) },
                                    label = stringResource(R.string.a11y_playlist_description),
                                    enabled = !busy,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    FilterChip(
                                        selected = edit.public,
                                        enabled = !busy,
                                        onClick = { draft = edit.copy(public = !edit.public) },
                                        label = { Text(stringResource(if (edit.public) R.string.a11y_public else R.string.a11y_private)) },
                                    )
                                    TextButton(
                                        enabled = !busy && edit.title.isNotBlank(),
                                        onClick = {
                                            submit {
                                                val newTrack = trackToAdd?.takeIf { track ->
                                                    current.tracks.none { it.trackId == track.trackId }
                                                }
                                                read(withContext(Dispatchers.IO) { library.update(epoch, profile, item.id, edit) })?.let { saved ->
                                                    update(saved)
                                                    notice = if (newTrack != null && saved.tracks.any { it.trackId == newTrack.trackId }) {
                                                        context.getString(R.string.a11y_playlist_added, newTrack.title, saved.playlist.title)
                                                    } else {
                                                        context.getString(R.string.a11y_playlist_saved, saved.playlist.title)
                                                    }
                                                }
                                            }
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(stringResource(R.string.a11y_save_playlist)) }
                                    if (queueTracks.isNotEmpty()) {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = { chooseQueueTracks = true },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(context.getString(R.string.fix_playlists_sheet_5)) }
                                    }
                                    TextButton(
                                        enabled = !busy,
                                        onClick = {
                                            submit { reference = read(withContext(Dispatchers.IO) { library.playlist(epoch, profile, item.id) }) }
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(context.getString(R.string.fix_playlists_sheet_6)) }
                                    TextButton(
                                        enabled = !busy,
                                        onClick = { coverPicker.launch(arrayOf("image/png", "image/jpeg")) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(context.getString(R.string.fix_playlists_sheet_7)) }
                                    if (item.hasCover) {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = {
                                                submit {
                                                    read(withContext(Dispatchers.IO) { library.removeCover(epoch, profile, item.id, item.version) })
                                                        ?.let { update(it, edit.copy(version = it.playlist.version), draftTracks) }
                                                }
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(context.getString(R.string.fix_playlists_sheet_8)) }
                                    }
                                    TextButton(
                                        enabled = !busy,
                                        onClick = { confirmDelete = true },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(context.getString(R.string.fix_playlists_sheet_9), color = MaterialTheme.colorScheme.error) }
                                }
                            } else {
                                Text(
                                    text = item.title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (item.description.isNotBlank()) {
                                    Text(
                                        text = item.description,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (profile.playlistSubscriptions) {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = {
                                                submit {
                                                    if (read(withContext(Dispatchers.IO) { library.subscribe(epoch, profile, item.id, !item.subscribed) }) != null) {
                                                        read(withContext(Dispatchers.IO) { library.playlist(epoch, profile, item.id) })?.let { update(it) }
                                                    }
                                                }
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(if (item.subscribed) context.getString(R.string.fix_playlists_sheet_10) else context.getString(R.string.fix_playlists_sheet_11)) }
                                    }
                                    if (item.public && profile.playlistCopy) {
                                        TextButton(
                                            enabled = !busy,
                                            onClick = {
                                                submit { read(withContext(Dispatchers.IO) { library.copy(epoch, profile, item.id) })?.let { update(it) } }
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) { Text(context.getString(R.string.fix_playlists_sheet_12)) }
                                    }
                                }
                            }
                        }
                    }
                }

                if (draftTracks.isEmpty()) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = context.getString(R.string.fix_playlists_sheet_13),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = context.getString(R.string.fix_playlists_sheet_14),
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
                                    ) { Text(context.getString(R.string.fix_playlists_sheet_15)) }
                                }
                            }
                        }
                    }
                }

                itemsIndexed(draftTracks) { index, track ->
                    val isDownloaded = track.trackId in downloadedTrackIds
                    val unavailable = track.status != "active" || (isOffline && !isDownloaded)
                    val statusLabel = when (track.status) {
                        "delisted" -> context.getString(R.string.fix_playlists_sheet_16)
                        "missing", "unavailable" -> context.getString(R.string.fix_playlists_sheet_17)
                        else -> when {
                            isOffline && isDownloaded -> context.getString(R.string.fix_playlists_sheet_18)
                            isOffline -> context.getString(R.string.fix_playlists_sheet_19)
                            isDownloaded -> context.getString(R.string.fix_playlists_sheet_20)
                            else -> ""
                        }
                    }
                    val subtitle = listOf(track.artist, statusLabel)
                        .filter(String::isNotBlank)
                        .joinToString(" · ")
                        .ifBlank { context.getString(R.string.fix_playlists_sheet_21) }

                    val play = {
                        val playable = draftTracks.withIndex().filter {
                            it.value.status == "active" && (!isOffline || it.value.trackId in downloadedTrackIds)
                        }
                        val start = playable.indexOfFirst { it.index == index }
                        if (start >= 0) onPlay(item.id, playable.map { it.value }, start)
                    }
                    EasyMusicTrackRow(
                        title = track.title,
                        subtitle = subtitle,
                        onClick = play,
                        isUnavailable = unavailable,
                    ) {
                        if (!unavailable) {
                            TextButton(
                                onClick = play,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(context.getString(R.string.fix_playlists_sheet_22), fontSize = 13.sp) }
                        }
                        if (item.owned && !busy) {
                            PlaybackItemMenu(context.getString(R.string.fix_playlists_sheet_23, (index + 1).toString())) { dismiss ->
                                PlaybackMenuAction(context.getString(R.string.fix_playlists_sheet_24), dismiss, {
                                    editTracks(draftTracks.toMutableList().apply { add(index - 1, removeAt(index)) })
                                }, enabled = index > 0)
                                PlaybackMenuAction(context.getString(R.string.fix_playlists_sheet_25), dismiss, {
                                    editTracks(draftTracks.toMutableList().apply { add(index + 1, removeAt(index)) })
                                }, enabled = index < draftTracks.lastIndex)
                                PlaybackMenuAction(context.getString(R.string.fix_playlists_sheet_26), dismiss, { editTracks(draftTracks.toMutableList().apply { removeAt(index) }) })
                            }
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
            title = { Text(context.getString(R.string.fix_playlists_sheet_27)) },
            text = { EasyMusicTextField(value = title, onValueChange = { title = it }, label = stringResource(R.string.a11y_playlist_title)) },
            confirmButton = {
                TextButton(
                    enabled = title.isNotBlank() && !busy,
                    onClick = {
                        submit {
                            val fresh = read(withContext(Dispatchers.IO) { library.create(epoch, profile, title, "") }) ?: return@submit
                            update(fresh)
                            creating = false
                            if (trackToAdd != null) {
                                editTracks(listOf(AssetTrack(trackToAdd.trackId, trackToAdd.title, trackToAdd.artist, "active")))
                                notice = context.getString(R.string.a11y_playlist_pending, trackToAdd.title)
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.a11y_create)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { creating = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.a11y_cancel)) }
            },
        )
    }
    if (confirmDelete && summary != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(context.getString(R.string.fix_playlists_sheet_28)) },
            text = { Text(context.getString(R.string.fix_playlists_sheet_29, (summary.title).toString())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        submit {
                            if (read(withContext(Dispatchers.IO) { library.delete(epoch, profile, summary.id, summary.version) }) != null) {
                                detail = null
                                draft = null
                                loadPage()
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(context.getString(R.string.fix_playlists_sheet_30)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDelete = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.a11y_cancel)) }
            },
        )
    }
    if (chooseQueueTracks) {
        val available = queueTracks.distinctBy { it.trackId }.filter { queued -> draftTracks.none { it.trackId == queued.trackId } }
        var selected by remember { mutableStateOf(emptySet<String>()) }
        val additions = available.filter { it.trackId in selected }
        AlertDialog(
            onDismissRequest = { chooseQueueTracks = false },
            title = { Text(context.getString(R.string.fix_playlists_sheet_31)) },
            text = {
                LazyColumn(Modifier.fillMaxHeight(.55f)) {
                    if (available.isEmpty()) item { Text(context.getString(R.string.fix_playlists_sheet_32)) }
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
            confirmButton = {
                TextButton(
                    enabled = additions.isNotEmpty() && draftTracks.size + additions.size <= 1000,
                    onClick = {
                        val newTracks = additions.map {
                            AssetTrack(it.trackId, it.title, it.artist, "active")
                        }
                        editTracks(draftTracks + newTracks)
                        chooseQueueTracks = false
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(context.getString(R.string.fix_playlists_sheet_33)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { chooseQueueTracks = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.a11y_cancel)) }
            },
        )
    }
    reference?.let { latest ->
        AlertDialog(
            onDismissRequest = { reference = null },
            title = { Text(context.getString(R.string.fix_playlists_sheet_34, (latest.playlist.version).toString())) },
            text = {
                Column {
                    Text(latest.playlist.title)
                    Text(latest.playlist.description)
                    Text(if (latest.playlist.public) context.getString(R.string.fix_playlists_sheet_35) else context.getString(R.string.fix_playlists_sheet_36))
                    Text(latest.tracks.take(10).joinToString("、") { it.title })
                    Text(context.getString(R.string.fix_playlists_sheet_37))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { reference = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(context.getString(R.string.fix_playlists_sheet_38)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { update(latest) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(context.getString(R.string.fix_playlists_sheet_39)) }
            },
        )
    }
}
