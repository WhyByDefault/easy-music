package app.easymusic.android.ui

import CatalogLyrics
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R
import app.easymusic.android.downloads.DownloadDisplayState
import app.easymusic.android.downloads.DownloadEntry
import app.easymusic.android.downloads.DownloadErrorCode
import app.easymusic.android.downloads.DownloadStartResult
import app.easymusic.android.downloads.DownloadStatus
import app.easymusic.android.downloads.resolveDownloadDisplayState
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.ui.components.EasyMusicTextField
import app.easymusic.android.ui.components.TrackCoverThumbnail
import app.easymusic.android.ui.components.rememberLocalCoverBitmap

internal data class DownloadFeedback(
    val id: Long,
    val message: String,
    val isError: Boolean = false,
    val retryRemoveEntry: DownloadEntry? = null,
    val focusTrackId: String? = null,
)

internal fun downloadStartFeedbackMessage(
    context: Context,
    trackTitle: String,
    result: DownloadStartResult,
    isResume: Boolean = false,
): String = when (result) {
    DownloadStartResult.STARTED -> if (isResume) {
        context.getString(R.string.download_feedback_resumed, trackTitle)
    } else {
        context.getString(R.string.download_feedback_started, trackTitle)
    }
    DownloadStartResult.ALREADY_ACTIVE -> context.getString(R.string.download_feedback_already_active, trackTitle)
    DownloadStartResult.ALREADY_COMPLETED -> context.getString(R.string.download_feedback_already_completed, trackTitle)
    DownloadStartResult.OFFLINE -> context.getString(R.string.download_feedback_offline, trackTitle)
    DownloadStartResult.QUEUE_FULL -> context.getString(R.string.download_feedback_queue_full)
    DownloadStartResult.INVALID_OR_STALE -> context.getString(R.string.download_feedback_start_failed, trackTitle)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadsSheet(
    epoch: Long,
    partitionKey: PartitionKey,
    entries: List<DownloadEntry>,
    canDownload: Boolean,
    feedback: DownloadFeedback?,
    onDismissFeedback: () -> Unit,
    onDeleteCanceled: (DownloadEntry) -> Unit,
    onPlay: (PlaybackTrack) -> Unit,
    onEnqueue: (PlaybackTrack, Boolean) -> Unit,
    onResume: (DownloadEntry) -> Unit,
    onCancel: (DownloadEntry) -> Unit,
    onRemove: (DownloadEntry) -> Unit,
    onClearCache: () -> Unit,
    onDismiss: () -> Unit,
    onGoToLibrary: (() -> Unit)? = null,
) {
    var query by remember(epoch, partitionKey) { mutableStateOf("") }
    var pendingRemoval by remember(epoch, partitionKey) { mutableStateOf<DownloadEntry?>(null) }
    var lyricsEntry by remember(epoch, partitionKey) { mutableStateOf<DownloadEntry?>(null) }

    val headingFocusRequester = remember(epoch, partitionKey) { FocusRequester() }
    val searchFocusRequester = remember(epoch, partitionKey) { FocusRequester() }
    val feedbackFocusRequester = remember(epoch, partitionKey) { FocusRequester() }
    val rowFocusRequesters = remember(epoch, partitionKey) { HashMap<String, FocusRequester>() }
    var lastHandledFeedbackId by remember(epoch, partitionKey) { mutableStateOf<Long?>(null) }
    val clearSearch = {
        query = ""
        runCatching { searchFocusRequester.requestFocus() }
        Unit
    }

    LaunchedEffect(feedback?.id) {
        val currentId = feedback?.id
        if (currentId != null && currentId != lastHandledFeedbackId) {
            lastHandledFeedbackId = currentId
            runCatching { feedbackFocusRequester.requestFocus() }
        }
    }

    val trimmedQuery = query.trim()
    val filtered = entries.filter {
        trimmedQuery.isEmpty() ||
            it.track.title.contains(trimmedQuery, ignoreCase = true) ||
            it.track.artist.contains(trimmedQuery, ignoreCase = true)
    }
    val completed = entries.count { it.status == DownloadStatus.COMPLETED }
    val activeCount = entries.count {
        val state = resolveDownloadDisplayState(it, canDownload)
        state == DownloadDisplayState.QUEUED || state == DownloadDisplayState.DOWNLOADING
    }
    val failedCount = entries.count {
        it.status == DownloadStatus.PAUSED && (it.errorCode != null || !it.errorDetail.isNullOrBlank())
    }
    val used = entries.sumOf { it.downloadedBytes }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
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
                    Text(
                        text = stringResource(R.string.download_sheet_title),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(headingFocusRequester)
                            .focusable()
                            .semantics { heading() },
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.a11y_close)) }
                }

                if (feedback != null) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = if (feedback.isError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = feedback.message,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(feedbackFocusRequester)
                                    .focusable()
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (feedback.isError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            )
                            val feedbackActionColor = if (feedback.isError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                feedback.retryRemoveEntry?.let { entry ->
                                    TextButton(
                                        onClick = { onRemove(entry) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.download_action_retry),
                                            color = feedbackActionColor,
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        val targetTrackId = feedback.focusTrackId
                                        onDismissFeedback()
                                        val rowTarget = targetTrackId?.takeIf { id ->
                                            filtered.any { it.track.trackId == id }
                                        }?.let { rowFocusRequesters[it] }
                                        if (rowTarget == null || runCatching { rowTarget.requestFocus() }.isFailure) {
                                            runCatching { headingFocusRequester.requestFocus() }
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.download_action_dismiss_feedback),
                                        color = feedbackActionColor,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(
                                    R.string.download_summary_count_size,
                                    completed,
                                    formatDownloadSize(used),
                                ),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (activeCount > 0 || failedCount > 0) {
                                val detail = when {
                                    activeCount > 0 && failedCount > 0 -> stringResource(
                                        R.string.download_summary_active_failed,
                                        activeCount,
                                        failedCount,
                                    )
                                    activeCount > 0 -> stringResource(R.string.download_summary_active, activeCount)
                                    else -> stringResource(R.string.download_summary_failed, failedCount)
                                }
                                Text(
                                    text = detail,
                                    fontSize = 13.sp,
                                    color = if (failedCount > 0) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
                            }
                            Text(
                                text = stringResource(
                                    if (canDownload) {
                                        R.string.download_summary_online_hint
                                    } else {
                                        R.string.download_summary_offline_hint
                                    },
                                ),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = onClearCache,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.download_clear_cache), fontSize = 13.sp)
                        }
                    }
                }
                if (entries.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EasyMusicTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = stringResource(R.string.download_search_label),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(searchFocusRequester),
                        )
                        if (query.isNotEmpty()) {
                            Spacer(Modifier.width(4.dp))
                            TextButton(
                                onClick = clearSearch,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.download_search_clear), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = stringResource(
                                    if (entries.isEmpty()) R.string.download_empty_title else R.string.download_no_match_title,
                                ),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = stringResource(
                                    if (entries.isEmpty()) R.string.download_empty_body else R.string.download_no_match_body,
                                ),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (entries.isNotEmpty() && trimmedQuery.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = clearSearch,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.download_search_clear))
                                }
                            } else if (entries.isEmpty() && canDownload && onGoToLibrary != null) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        onDismiss()
                                        onGoToLibrary()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.download_go_to_library))
                                }
                            }
                        }
                    }
                }
            }

            items(filtered, key = { it.track.trackId }) { entry ->
                val rowFocusRequester = rowFocusRequesters.getOrPut(entry.track.trackId) { FocusRequester() }
                DownloadItemCard(
                    entry = entry,
                    canDownload = canDownload,
                    focusRequester = rowFocusRequester,
                    onPlay = { onPlay(entry.track) },
                    onEnqueue = { next -> onEnqueue(entry.track, next) },
                    onResume = { onResume(entry) },
                    onCancel = { onCancel(entry) },
                    onRequestDelete = { pendingRemoval = entry },
                    onShowLyrics = { lyricsEntry = entry },
                )
            }
        }
    }

    pendingRemoval?.let { entry ->
        AlertDialog(
            onDismissRequest = {
                pendingRemoval = null
                onDeleteCanceled(entry)
            },
            title = { Text(stringResource(R.string.download_delete_dialog_title)) },
            text = { Text(stringResource(R.string.download_delete_dialog_body, entry.track.title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoval = null
                        onRemove(entry)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.download_action_delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingRemoval = null
                        onDeleteCanceled(entry)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.download_action_cancel)) }
            },
        )
    }

    lyricsEntry?.let { entry ->
        val lines = entry.lyrics?.savedLyricLines().orEmpty()
        AlertDialog(
            onDismissRequest = { lyricsEntry = null },
            title = { Text(entry.track.title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(lines) { line -> Text(line) }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { lyricsEntry = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.a11y_close)) }
            },
        )
    }
}

@Composable
private fun DownloadItemCard(
    entry: DownloadEntry,
    canDownload: Boolean,
    focusRequester: FocusRequester,
    onPlay: () -> Unit,
    onEnqueue: (Boolean) -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRequestDelete: () -> Unit,
    onShowLyrics: () -> Unit,
) {
    val displayState = resolveDownloadDisplayState(entry, canDownload)
    val isComplete = displayState == DownloadDisplayState.COMPLETED
    val inProgress = entry.status == DownloadStatus.QUEUED || entry.status == DownloadStatus.DOWNLOADING
    val cover = rememberLocalCoverBitmap(entry.coverFile)

    val statusLabel = when (displayState) {
        DownloadDisplayState.WAITING_FOR_NETWORK -> stringResource(R.string.download_status_waiting_network)
        DownloadDisplayState.QUEUED -> stringResource(R.string.download_status_queued)
        DownloadDisplayState.DOWNLOADING -> stringResource(R.string.download_status_downloading)
        DownloadDisplayState.PAUSED -> stringResource(R.string.download_status_paused)
        DownloadDisplayState.CANCELED -> stringResource(R.string.download_status_canceled)
        DownloadDisplayState.FAILED -> stringResource(R.string.download_status_failed)
        DownloadDisplayState.COMPLETED -> stringResource(R.string.download_status_completed)
    }

    val offlineUnavailableLabel = stringResource(R.string.download_status_offline_unavailable)
    val progressLabel = when {
        isComplete -> formatDownloadSize(entry.downloadedBytes)
        entry.totalBytes > 0L && entry.downloadedBytes > 0L -> {
            val rawPercent = ((entry.downloadedBytes * 100L) / entry.totalBytes).toInt()
            val percent = rawPercent.coerceIn(0, 99)
            stringResource(
                R.string.download_progress_of,
                formatDownloadSize(entry.downloadedBytes),
                formatDownloadSize(entry.totalBytes),
                percent,
            )
        }
        entry.downloadedBytes > 0L -> stringResource(
            R.string.download_status_kept_progress,
            formatDownloadSize(entry.downloadedBytes),
        )
        else -> null
    }

    val errorText = when (entry.errorCode) {
        DownloadErrorCode.QUALITY_UNAVAILABLE -> stringResource(R.string.download_error_quality)
        DownloadErrorCode.RANGE_OR_VERSION_MISMATCH -> stringResource(R.string.download_error_range)
        DownloadErrorCode.LENGTH_MISMATCH -> stringResource(R.string.download_error_length)
        DownloadErrorCode.UNAUTHORIZED -> stringResource(R.string.download_error_unauthorized)
        DownloadErrorCode.BACKEND_UNAVAILABLE -> stringResource(R.string.download_error_backend)
        DownloadErrorCode.STORAGE_FAILED -> stringResource(R.string.download_error_storage)
        DownloadErrorCode.UNKNOWN -> stringResource(R.string.download_error_unknown)
        null -> entry.errorDetail?.takeIf(String::isNotBlank)
    }

    val statusColor = when (displayState) {
        DownloadDisplayState.COMPLETED -> MaterialTheme.colorScheme.primary
        DownloadDisplayState.FAILED -> MaterialTheme.colorScheme.error
        DownloadDisplayState.WAITING_FOR_NETWORK -> MaterialTheme.colorScheme.error
        DownloadDisplayState.DOWNLOADING, DownloadDisplayState.QUEUED -> MaterialTheme.colorScheme.primary
        DownloadDisplayState.CANCELED, DownloadDisplayState.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val showDeterminateProgress = !isComplete && entry.totalBytes > 0L && entry.downloadedBytes > 0L
    val showIndeterminateProgress = displayState == DownloadDisplayState.DOWNLOADING && entry.totalBytes <= 0L

    val hasError = entry.errorCode != null || !entry.errorDetail.isNullOrBlank()
    val statusLine = buildList {
        add(statusLabel)
        if (displayState == DownloadDisplayState.WAITING_FOR_NETWORK) {
            when {
                entry.status == DownloadStatus.QUEUED -> add(stringResource(R.string.download_status_queued))
                hasError -> add(stringResource(R.string.download_status_failed))
                entry.wasCanceled -> add(stringResource(R.string.download_status_canceled))
            }
        }
        progressLabel?.let(::add)
    }.joinToString(" · ")
    val accessibilityState = if (isComplete) statusLine else "$statusLine · $offlineUnavailableLabel"

    val playLabel = stringResource(R.string.download_a11y_play_track, entry.track.title)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .focusable()
            .semantics { stateDescription = accessibilityState }
            .then(
                if (isComplete) {
                    Modifier.clickable(role = Role.Button, onClickLabel = playLabel, onClick = onPlay)
                } else {
                    Modifier
                },
            ),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackCoverThumbnail(
                    cover = cover,
                    size = 52.dp,
                    cornerRadius = 8.dp,
                    isHighlighted = displayState == DownloadDisplayState.DOWNLOADING,
                )

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.track.title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${entry.track.artist} · ${entry.quality.shortLabel}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = statusLine,
                        fontSize = 13.sp,
                        color = statusColor,
                    )
                    if (!isComplete) {
                        Text(
                            text = offlineUnavailableLabel,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Spacer(Modifier.width(4.dp))

                when {
                    isComplete -> TextButton(
                        onClick = onPlay,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = playLabel },
                    ) { Text(stringResource(R.string.download_action_play), fontSize = 13.sp) }
                    inProgress -> {
                        val cancelLabel = stringResource(R.string.download_a11y_cancel_track, entry.track.title)
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = cancelLabel },
                        ) { Text(stringResource(R.string.download_action_cancel), fontSize = 13.sp) }
                    }
                    else -> {
                        val isRetry = displayState == DownloadDisplayState.FAILED
                        val actionLabel = stringResource(
                            if (isRetry) R.string.download_a11y_retry_track else R.string.download_a11y_resume_track,
                            entry.track.title,
                        )
                        TextButton(
                            onClick = onResume,
                            enabled = canDownload,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = actionLabel },
                        ) {
                            Text(
                                text = stringResource(
                                    if (isRetry) R.string.download_action_retry else R.string.download_action_resume,
                                ),
                                fontSize = 13.sp,
                            )
                        }
                    }
                }

                PlaybackItemMenu(label = stringResource(R.string.download_a11y_more_actions, entry.track.title)) { dismiss ->
                    if (isComplete) {
                        PlaybackMenuAction(stringResource(R.string.a11y_next_in_queue), dismiss, { onEnqueue(true) })
                        PlaybackMenuAction(stringResource(R.string.a11y_append_queue), dismiss, { onEnqueue(false) })
                        if (entry.lyrics != null) {
                            PlaybackMenuAction(stringResource(R.string.download_action_saved_lyrics), dismiss, onShowLyrics)
                        }
                    }
                    if (!inProgress) {
                        PlaybackMenuAction(stringResource(R.string.download_action_delete), dismiss, onRequestDelete)
                    }
                }
            }

            if (showDeterminateProgress) {
                val fraction = (entry.downloadedBytes.toFloat() / entry.totalBytes.toFloat()).coerceIn(0f, 0.99f)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (showIndeterminateProgress) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (!isComplete && !errorText.isNullOrBlank() &&
                (displayState == DownloadDisplayState.FAILED || displayState == DownloadDisplayState.WAITING_FOR_NETWORK)
            ) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = errorText,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
internal fun DownloadQualityDialog(
    track: PlaybackTrack,
    preferred: AudioQuality,
    supportsTranscode: Boolean,
    onChoose: (AudioQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    val available = if (supportsTranscode) AudioQuality.entries else listOf(AudioQuality.ORIGINAL)
    val ordered = available.sortedBy { it != preferred }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.download_quality_dialog_title, track.title)) },
        text = {
            Column {
                ordered.forEach { quality ->
                    TextButton(
                        onClick = { onChoose(quality) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(quality.label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.download_action_cancel)) }
        },
    )
}

private fun CatalogLyrics.savedLyricLines(): List<String> =
    lines?.mapNotNull { it.text.takeIf(String::isNotBlank) }?.takeIf { it.isNotEmpty() }
        ?: value.lineSequence().filter(String::isNotBlank).toList()

internal fun formatDownloadSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
