// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import app.grainwave.livetv.recordings.capturedWindowIfDifferent

/**
 * The phone Recordings list: Scheduled, In progress and Completed sections, with Play on the playable
 * recordings and Delete on each. A running recording can also be stopped and kept, when the gateway can.
 */
@Composable
internal fun RecordingsPhoneScreen(
    state: RecordingsUiState,
    onPlay: (String) -> Unit,
    onStop: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    hidden: HiddenSet = HiddenSet.EMPTY,
) {
    val visibleState = remember(state, hidden) { filterRecordingsUiState(state, hidden) }
    val bottomExtra = rememberLiveTvBottomContentPadding()
    var pendingDelete by remember { mutableStateOf<RecordingDto?>(null) }
    var runningSheet by remember { mutableStateOf<RecordSheet?>(null) }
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
            pendingIds = visibleState.pendingIds,
            onPlay = onPlay,
            onDelete = { pendingDelete = it },
        )
        recordingSection(
            titleRes = R.string.livetv_phone_recordings_section_in_progress,
            recordings = visibleState.inProgress,
            pendingIds = visibleState.pendingIds,
            onPlay = onPlay,
            onStop = if (visibleState.canStopRecordings) {
                { runningSheet = RecordSheet.ConfirmStop(it) }
            } else {
                null
            },
            onDelete = { runningSheet = RecordSheet.ConfirmDelete(it) },
            phase = RecordingPhase.RUNNING,
        )
        recordingSection(
            titleRes = R.string.livetv_phone_recordings_section_completed,
            recordings = visibleState.completed,
            pendingIds = visibleState.pendingIds,
            onPlay = onPlay,
            onDelete = { pendingDelete = it },
            phase = RecordingPhase.DONE,
        )
    }

    pendingDelete?.let { recording ->
        val label = recording.displayTitle()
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

    runningSheet?.let { sheet ->
        RecordingConfirmDialog(
            sheet = sheet,
            onOption = { option ->
                runningSheet = null
                when (val step = recordOptionStep(sheet, option)) {
                    is RecordStep.Stop -> onStop(step.recordingId)
                    is RecordStep.Delete -> onDelete(step.recordingId)
                    else -> Unit
                }
            },
            onDismiss = { runningSheet = null },
        )
    }
}

private enum class RecordingPhase { SCHEDULED, RUNNING, DONE }

private fun LazyListScope.recordingSection(
    titleRes: Int,
    recordings: List<RecordingDto>,
    pendingIds: Set<String>,
    onPlay: (String) -> Unit,
    onDelete: (RecordingDto) -> Unit,
    onStop: ((RecordingDto) -> Unit)? = null,
    phase: RecordingPhase = RecordingPhase.SCHEDULED,
) {
    if (recordings.isEmpty()) return
    item(key = "section-$titleRes") {
        LiveTvSection(title = stringResource(titleRes)) {
            recordings.forEach { recording ->
                RecordingRow(
                    recording = recording,
                    phase = phase,
                    busy = recording.id in pendingIds,
                    onPlay = { onPlay(recording.id) },
                    onStop = onStop?.let { stop -> { stop(recording) } },
                    onDelete = { onDelete(recording) },
                )
            }
        }
    }
}

@Composable
private fun RecordingRow(
    recording: RecordingDto,
    phase: RecordingPhase,
    busy: Boolean,
    onPlay: () -> Unit,
    onStop: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val startLabel = parseGuideInstantMs(recording.start)
        ?.let { formatPhoneDeviceDateTime(context, it) }
        ?: recording.start
    val captured = remember(recording) { capturedWindowIfDifferent(recording) }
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
                text = recording.displayTitle(),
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
            if (captured != null) {
                Text(
                    text = stringResource(
                        if (phase == RecordingPhase.DONE) {
                            R.string.livetv_phone_recordings_window_done
                        } else {
                            R.string.livetv_phone_recordings_window
                        },
                        formatPhoneDeviceClock(context, captured.startMs),
                        formatPhoneDeviceClock(context, captured.endMs),
                    ),
                    style = LiveTvPhoneText.RowDescription.copy(fontFeatureSettings = "tnum"),
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
            if (onStop != null) {
                LiveTvControlPill(
                    label = stringResource(R.string.livetv_phone_recording_stop_keep),
                    icon = Icons.Outlined.StopCircle,
                    enabled = !busy,
                    onClick = onStop,
                )
            }
            LiveTvControlPill(
                label = stringResource(
                    if (phase == RecordingPhase.RUNNING) {
                        R.string.livetv_phone_recording_cancel_delete
                    } else {
                        R.string.livetv_phone_recordings_delete
                    },
                ),
                icon = Icons.Outlined.DeleteOutline,
                enabled = !busy,
                destructive = true,
                onClick = onDelete,
            )
        }
    }
}
