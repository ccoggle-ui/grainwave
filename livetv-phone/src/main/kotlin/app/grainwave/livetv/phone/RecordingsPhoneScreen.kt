// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterRecordingsUiState
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvErrorState
import app.grainwave.livetv.phone.ui.LiveTvLoadingState
import app.grainwave.livetv.phone.ui.LiveTvPageScaffold
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneConfirmDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvSection
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.recordings.RecordingsUiState

/**
 * The phone Recordings list: Scheduled, In progress and Completed sections, with Play on the playable
 * recordings and Delete on each.
 */
@Composable
internal fun RecordingsPhoneScreen(
    state: RecordingsUiState,
    onPlay: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    hidden: HiddenSet = HiddenSet.EMPTY,
) {
    val visibleState = remember(state, hidden) { filterRecordingsUiState(state, hidden) }
    val bottomExtra = rememberLiveTvBottomContentPadding()
    var pendingDelete by remember { mutableStateOf<RecordingDto?>(null) }
    LiveTvPageScaffold(
        title = stringResource(R.string.livetv_phone_recordings_title),
        onBackClick = onBack,
        backDescription = stringResource(R.string.livetv_phone_back),
        modifier = modifier,
        bottomExtraPadding = bottomExtra,
    ) {
        if (visibleState.loading && visibleState.isEmpty) {
            item(key = "loading") {
                Box(modifier = Modifier.fillParentMaxSize().padding(bottom = bottomExtra)) {
                    LiveTvLoadingState()
                }
            }
        } else if (visibleState.listFailed) {
            item(key = "load-failed") {
                Box(modifier = Modifier.fillParentMaxSize().padding(bottom = bottomExtra)) {
                    LiveTvErrorState(
                        message = stringResource(R.string.livetv_phone_recordings_load_failed),
                        onRetry = onRetry,
                        retryLabel = stringResource(R.string.livetv_phone_recordings_retry),
                    )
                }
            }
        } else if (visibleState.isEmpty) {
            item(key = "empty") {
                Box(modifier = Modifier.fillParentMaxSize().padding(bottom = bottomExtra)) {
                    LiveTvEmptyState(
                        title = stringResource(R.string.livetv_phone_recordings_empty),
                        icon = Icons.Outlined.VideoLibrary,
                    )
                }
            }
        }
        recordingSection(
            titleRes = R.string.livetv_phone_recordings_section_scheduled,
            recordings = visibleState.scheduled,
            pendingId = visibleState.pendingId,
            onPlay = onPlay,
            onDelete = { pendingDelete = it },
        )
        recordingSection(
            titleRes = R.string.livetv_phone_recordings_section_in_progress,
            recordings = visibleState.inProgress,
            pendingId = visibleState.pendingId,
            onPlay = onPlay,
            onDelete = { pendingDelete = it },
        )
        recordingSection(
            titleRes = R.string.livetv_phone_recordings_section_completed,
            recordings = visibleState.completed,
            pendingId = visibleState.pendingId,
            onPlay = onPlay,
            onDelete = { pendingDelete = it },
        )
    }

    pendingDelete?.let { recording ->
        val label = recording.title.orEmpty().ifBlank { recording.channelName.orEmpty() }
        LiveTvPhoneConfirmDialog(
            title = stringResource(R.string.livetv_phone_recordings_delete_confirm_title),
            body = stringResource(R.string.livetv_phone_recordings_delete_confirm_body, label),
            confirmLabel = stringResource(R.string.livetv_phone_recordings_delete),
            dismissLabel = stringResource(R.string.livetv_phone_recordings_delete_cancel),
            destructive = true,
            icon = Icons.Outlined.DeleteOutline,
            onConfirm = {
                pendingDelete = null
                onDelete(recording.id)
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

private fun LazyListScope.recordingSection(
    titleRes: Int,
    recordings: List<RecordingDto>,
    pendingId: String?,
    onPlay: (String) -> Unit,
    onDelete: (RecordingDto) -> Unit,
) {
    if (recordings.isEmpty()) return
    item(key = "section-$titleRes") {
        LiveTvSection(title = stringResource(titleRes)) {
            recordings.forEach { recording ->
                RecordingRow(
                    recording = recording,
                    busy = pendingId == recording.id,
                    onPlay = { onPlay(recording.id) },
                    onDelete = { onDelete(recording) },
                )
            }
        }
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liveTvRowDivider(show = true)
            .padding(
                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                vertical = LiveTvPhoneDimens.RowVerticalPadding,
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = recording.title.orEmpty().ifBlank { recording.channelName.orEmpty() },
                style = LiveTvPhoneText.RowLabel,
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(recording.channelName.orEmpty(), startLabel)
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                style = LiveTvPhoneText.RowDescription.copy(fontFeatureSettings = "tnum"),
                color = LiveTvPhoneColors.SecondaryText,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recording.playable) {
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_phone_recordings_play),
                    onClick = onPlay,
                    kind = LiveTvButtonKind.Primary,
                    fullWidth = false,
                    compact = true,
                    enabled = !busy,
                    icon = Icons.Outlined.PlayArrow,
                )
            }
            LiveTvControlPill(
                label = stringResource(R.string.livetv_phone_recordings_delete),
                icon = Icons.Outlined.DeleteOutline,
                enabled = !busy,
                destructive = true,
                onClick = onDelete,
            )
        }
    }
}
