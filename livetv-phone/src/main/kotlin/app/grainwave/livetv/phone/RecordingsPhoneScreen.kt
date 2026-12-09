// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordingsUiState

/**
 * The phone Recordings list: Scheduled, In progress and Completed sections, with Play on the playable
 * recordings and Delete on each. The same section rules as the TV screen.
 *
 * Stateless. The caller passes the ViewModel's state and the actions; the root shows the outcomes as
 * snackbars.
 */
@Composable
internal fun RecordingsPhoneScreen(
    state: RecordingsUiState,
    onPlay: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backLabel = stringResource(R.string.livetv_phone_back)
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.livetv_phone_recordings_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics { contentDescription = backLabel },
                    ) {
                        BackGlyph(color = MaterialTheme.colorScheme.onSurface)
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            if (state.listFailed) {
                item(key = "load-failed") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.livetv_phone_recordings_load_failed),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(text = stringResource(R.string.livetv_phone_recordings_retry))
                        }
                    }
                }
            } else if (state.isEmpty && !state.loading) {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.livetv_phone_recordings_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            recordingSection(
                titleRes = R.string.livetv_phone_recordings_section_scheduled,
                recordings = state.scheduled,
                pendingId = state.pendingId,
                onPlay = onPlay,
                onDelete = onDelete,
            )
            recordingSection(
                titleRes = R.string.livetv_phone_recordings_section_in_progress,
                recordings = state.inProgress,
                pendingId = state.pendingId,
                onPlay = onPlay,
                onDelete = onDelete,
            )
            recordingSection(
                titleRes = R.string.livetv_phone_recordings_section_completed,
                recordings = state.completed,
                pendingId = state.pendingId,
                onPlay = onPlay,
                onDelete = onDelete,
            )
        }
    }
}

/** One section: a header and a row per recording. An empty section draws nothing. */
private fun LazyListScope.recordingSection(
    titleRes: Int,
    recordings: List<RecordingDto>,
    pendingId: String?,
    onPlay: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    if (recordings.isEmpty()) return
    item(key = "section-$titleRes") {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
        )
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
    val startLabel = parseGuideInstantMs(recording.start)?.let(::formatPhoneDateTime) ?: recording.start
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = recording.title.orEmpty().ifBlank { recording.channelName.orEmpty() },
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = listOf(recording.channelName.orEmpty(), startLabel).filter { it.isNotBlank() }.joinToString(" - "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recording.playable) {
                TextButton(
                    onClick = onPlay,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.livetv_phone_recordings_play))
                }
            }
            TextButton(
                onClick = onDelete,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.livetv_phone_recordings_delete))
            }
        }
    }
}
