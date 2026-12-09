// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.recordings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.tv.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Live TV Recordings screen: the caller's recordings in Scheduled, In progress and Completed
 * sections, with Play on the playable ones and Delete on each.
 *
 * Entry point. It refreshes the list on entry, forwards the ViewModel's play outcome to [onPlay] (the
 * root opens the player on the signed URL), and shows a line for a failed play or delete. Back is the
 * root's [app.grainwave.livetv.tv.LiveTvBackHandler], as on every Live TV screen other than the guide.
 */
@Composable
fun RecordingsTvScreen(
    viewModel: RecordingsViewModel,
    onPlay: (RecordingDto, RecordingPlayResponse) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    var noticeRes by remember { mutableStateOf<Int?>(null) }
    val currentOnPlay by rememberUpdatedState(onPlay)

    LaunchedEffect(viewModel) {
        viewModel.refresh()
        viewModel.events.collect { event ->
            when (event) {
                is RecordingsEvent.Ready -> currentOnPlay(event.recording, event.playback)
                is RecordingsEvent.PlayFailed -> noticeRes = R.string.livetv_recording_play_failed
                is RecordingsEvent.DeleteFailed -> noticeRes = R.string.livetv_recording_delete_failed
                else -> Unit
            }
        }
    }

    RecordingsTvContent(
        state = state,
        notice = noticeRes?.let { stringResource(it) },
        onPlay = viewModel::play,
        onDelete = viewModel::delete,
        onRetry = viewModel::refresh,
        modifier = modifier,
    )
}

/**
 * The stateless recordings list. Everything it shows comes from [state] and [notice]; a UI test drives
 * it with a fixed state and the callbacks it passes in.
 */
@Composable
internal fun RecordingsTvContent(
    state: RecordingsUiState,
    notice: String?,
    onPlay: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 48.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "title") {
            Text(
                text = stringResource(R.string.livetv_recordings_title),
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        if (notice != null) {
            item(key = "notice") {
                Text(text = notice, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (state.listFailed) {
            item(key = "load-failed") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.livetv_recordings_load_failed),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Button(onClick = onRetry) {
                        Text(text = stringResource(R.string.livetv_recordings_retry))
                    }
                }
            }
        } else if (state.isEmpty && !state.loading) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.livetv_recordings_empty),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        recordingSection(
            titleRes = R.string.livetv_recordings_section_scheduled,
            recordings = state.scheduled,
            pendingId = state.pendingId,
            onPlay = onPlay,
            onDelete = onDelete,
        )
        recordingSection(
            titleRes = R.string.livetv_recordings_section_in_progress,
            recordings = state.inProgress,
            pendingId = state.pendingId,
            onPlay = onPlay,
            onDelete = onDelete,
        )
        recordingSection(
            titleRes = R.string.livetv_recordings_section_completed,
            recordings = state.completed,
            pendingId = state.pendingId,
            onPlay = onPlay,
            onDelete = onDelete,
        )
    }
}

/** One section: a header and a row per recording. An empty section draws nothing, not even its header. */
private fun LazyListScope.recordingSection(
    titleRes: Int,
    recordings: List<RecordingDto>,
    pendingId: String?,
    onPlay: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    if (recordings.isEmpty()) return
    item(key = "section-$titleRes") {
        Text(text = stringResource(titleRes), style = MaterialTheme.typography.titleSmall)
    }
    items(recordings, key = { recording -> recording.id }) { recording ->
        RecordingRow(
            recording = recording,
            busy = pendingId == recording.id,
            onPlay = { onPlay(recording.id) },
            onDelete = { onDelete(recording.id) },
        )
    }
}

@Composable
private fun RecordingRow(
    recording: RecordingDto,
    busy: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = recording.title.orEmpty().ifBlank { recording.channelName.orEmpty() },
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
        )
        Text(
            text = listOf(recording.channelName.orEmpty(), formatRecordingWindow(recording.start, recording.end))
                .filter { it.isNotBlank() }
                .joinToString(separator = " - "),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (recording.playable) {
                Button(onClick = onPlay, enabled = !busy) {
                    Text(text = stringResource(R.string.livetv_recordings_play))
                }
            }
            Button(onClick = onDelete, enabled = !busy) {
                Text(text = stringResource(R.string.livetv_recordings_delete))
            }
        }
    }
}

/** The local day and time window of a recording, as `EEE HH:mm - EEE HH:mm`; empty when a time does not parse. */
internal fun formatRecordingWindow(startUtc: String, endUtc: String): String {
    val start = parseGuideInstantMs(startUtc) ?: return ""
    val end = parseGuideInstantMs(endUtc) ?: return ""
    val format = SimpleDateFormat("EEE HH:mm", Locale.getDefault())
    return "${format.format(Date(start))} - ${format.format(Date(end))}"
}
