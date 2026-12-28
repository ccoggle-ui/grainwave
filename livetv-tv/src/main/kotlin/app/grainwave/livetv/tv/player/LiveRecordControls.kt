// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.recordings.MANUAL_RECORDING_DURATION_OPTIONS_MINUTES
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.recordings.recordButtonStateFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.recordings.RecordingConfirmDialog
import app.grainwave.livetv.tv.recordings.RecordingConfirmKind
import app.grainwave.livetv.tv.recordings.RecordingsRefreshGate
import app.grainwave.livetv.tv.recordings.RunningRecordingChoice
import app.grainwave.livetv.tv.recordings.displayTitle
import app.grainwave.livetv.tv.recordings.programmeOnAir
import app.grainwave.livetv.tv.recordings.recordingMinutesLabel
import app.grainwave.livetv.tv.recordings.runningRecordingChoices
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

private val NO_SEARCHING_CHANNEL: StateFlow<Int?> = MutableStateFlow(null)

/** Test tags for the live player's record button. */
internal object LiveRecordTags {
    const val MINI_GUIDE_ROW: String = "live_record_mini_guide_row"
    const val PAUSE_BAR_BUTTON: String = "live_record_pause_bar_button"
}

/** What the record button shows: its state, and what is or would be recorded. */
private data class LiveRecordDisplay(
    val state: RecordButtonState,
    val title: String?,
)

/**
 * Collected inside the button, so a change of state redraws the button and not the player around it.
 * [tickMs] is the guide's 30 second clock: it moves the button on at a programme's end.
 */
@Composable
private fun rememberLiveRecordDisplay(
    recordings: StateFlow<RecordingsUiState>,
    channelId: Int,
    programmes: List<GuideProgrammeDto>,
    tickMs: Long,
    searchingChannelId: StateFlow<Int?>,
): LiveRecordDisplay {
    val display = remember(recordings, searchingChannelId, channelId, programmes, tickMs) {
        combine(recordings, searchingChannelId) { state, searchingId ->
            liveRecordDisplay(state, channelId, programmes, searchingId == channelId)
        }.distinctUntilChanged()
    }
    val initial = remember(display) {
        liveRecordDisplay(recordings.value, channelId, programmes, searchingChannelId.value == channelId)
    }
    return display.collectAsState(initial = initial).value
}

private fun liveRecordDisplay(
    recordings: RecordingsUiState,
    channelId: Int,
    programmes: List<GuideProgrammeDto>,
    searching: Boolean,
): LiveRecordDisplay {
    val nowMs = System.currentTimeMillis()
    val state = if (searching) {
        RecordButtonState.Busy
    } else {
        recordButtonStateFor(recordings, channelId, programmeOnAir(programmes, nowMs), nowMs)
    }
    val title = when (state) {
        is RecordButtonState.Recording -> state.recording.displayTitle()
        is RecordButtonState.Scheduled -> state.recording.displayTitle()
        RecordButtonState.Idle, RecordButtonState.Busy -> programmeOnAir(programmes, nowMs)?.title
    }
    return LiveRecordDisplay(state = state, title = title?.takeIf { it.isNotBlank() })
}

/** The mini-guide's record row. It names what is on air on the channel playing, not the highlighted one. */
@Composable
internal fun LiveRecordMiniGuideRow(
    recordings: StateFlow<RecordingsUiState>,
    channelId: Int,
    channelName: String,
    programmes: List<GuideProgrammeDto>,
    tickMs: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    searchingChannelId: StateFlow<Int?> = NO_SEARCHING_CHANNEL,
) {
    val display = rememberLiveRecordDisplay(recordings, channelId, programmes, tickMs, searchingChannelId)
    LiveRecordButton(
        state = display.state,
        detail = display.title ?: channelName,
        onClick = onClick,
        shape = LiveTvShapes.OptionRowShape,
        restColor = LiveTvColors.RowRest,
        textStyle = LiveTvType.optionRow(),
        minHeight = 40.dp,
        horizontalPadding = 12.dp,
        modifier = modifier.fillMaxWidth().testTag(LiveRecordTags.MINI_GUIDE_ROW),
    )
}

/** The pause bar's record button, beside "Go to live". */
@Composable
internal fun LiveRecordPauseBarButton(
    recordings: StateFlow<RecordingsUiState>,
    channelId: Int,
    programmes: List<GuideProgrammeDto>,
    tickMs: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    searchingChannelId: StateFlow<Int?> = NO_SEARCHING_CHANNEL,
) {
    val display = rememberLiveRecordDisplay(recordings, channelId, programmes, tickMs, searchingChannelId)
    LiveRecordButton(
        state = display.state,
        detail = null,
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        restColor = Color.White.copy(alpha = 0.14f),
        textStyle = LiveTvType.dialogButton(),
        minHeight = 44.dp,
        horizontalPadding = 16.dp,
        modifier = modifier.testTag(LiveRecordTags.PAUSE_BAR_BUTTON),
    )
}

/** While busy the button keeps focus and only ignores presses, so focus never jumps away under the viewer. */
@Composable
private fun LiveRecordButton(
    state: RecordButtonState,
    detail: String?,
    onClick: () -> Unit,
    shape: Shape,
    restColor: Color,
    textStyle: TextStyle,
    minHeight: Dp,
    horizontalPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val busy = state == RecordButtonState.Busy
    val recording = state is RecordButtonState.Recording
    val contentAlpha = if (busy) 0.45f else 1f
    val content = (if (focused) LiveTvColors.Ink else LiveTvColors.Paper).copy(alpha = contentAlpha)
    val currentOnClick by rememberUpdatedState(onClick)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .height(minHeight)
            .clip(shape)
            .background(if (focused) LiveTvColors.Paper else restColor)
            .border(1.dp, if (focused) Color.Transparent else LiveTvColors.RowBorder, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = { if (!busy) currentOnClick() },
            )
            .then(if (busy) Modifier.semantics { disabled() } else Modifier)
            .padding(horizontal = horizontalPadding),
    ) {
        Icon(
            imageVector = when (state) {
                is RecordButtonState.Recording -> Icons.Filled.FiberManualRecord
                is RecordButtonState.Scheduled -> Icons.Outlined.Schedule
                RecordButtonState.Idle, RecordButtonState.Busy -> Icons.Outlined.FiberManualRecord
            },
            contentDescription = null,
            tint = when {
                recording && focused -> LiveTvColors.DestructiveRedOnPlatter
                recording -> LiveTvColors.Stop
                else -> content
            },
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(
                when (state) {
                    is RecordButtonState.Recording -> R.string.livetv_player_recording
                    is RecordButtonState.Scheduled -> R.string.livetv_recording_scheduled
                    RecordButtonState.Idle, RecordButtonState.Busy -> R.string.livetv_channel_actions_record
                },
            ),
            style = textStyle,
            color = content,
            maxLines = 1,
        )
        if (detail != null) {
            Text(
                text = detail,
                style = LiveTvType.rowDetail(),
                color = when {
                    focused -> LiveTvColors.Ink.copy(alpha = 0.7f * contentAlpha)
                    else -> LiveTvColors.SecondaryText.copy(alpha = 0.75f * contentAlpha)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** An open recording dialog over the player. */
internal sealed interface LiveRecordDialog {
    /** The guide has nothing on now: how long to record [channelName]. */
    data class ChooseDuration(val channelId: Int, val channelName: String) : LiveRecordDialog

    /** Continue, stop and keep (when [canStop]), or cancel and delete. */
    data class Running(val recording: RecordingDto, val canStop: Boolean) : LiveRecordDialog

    data class Confirm(val kind: RecordingConfirmKind, val recording: RecordingDto) : LiveRecordDialog
}

/** Draws [dialog]. Back closes it from any step, which leaves the recording as it is. */
@Composable
internal fun LiveRecordDialogs(
    dialog: LiveRecordDialog,
    onChange: (LiveRecordDialog?) -> Unit,
    onRecordFor: (LiveRecordDialog.ChooseDuration, minutes: Int) -> Unit,
    onStop: (recordingId: String) -> Unit,
    onDelete: (recordingId: String) -> Unit,
) {
    when (dialog) {
        is LiveRecordDialog.ChooseDuration -> LiveTvOptionDialog(
            title = stringResource(R.string.livetv_recording_duration_title),
            eyebrow = dialog.channelName.takeIf { it.isNotBlank() },
            options = MANUAL_RECORDING_DURATION_OPTIONS_MINUTES.map { minutes ->
                LiveTvDialogOption(
                    key = "duration_$minutes",
                    title = recordingMinutesLabel(minutes),
                    onClick = {
                        onChange(null)
                        onRecordFor(dialog, minutes)
                    },
                )
            },
            onDismiss = { onChange(null) },
        )

        is LiveRecordDialog.Running -> LiveTvOptionDialog(
            title = dialog.recording.displayTitle() ?: stringResource(R.string.livetv_player_recording),
            eyebrow = stringResource(R.string.livetv_player_recording),
            options = runningRecordingChoices(dialog.canStop).map { choice ->
                LiveTvDialogOption(
                    key = choice.name,
                    title = stringResource(
                        when (choice) {
                            RunningRecordingChoice.Continue -> R.string.livetv_recording_continue
                            RunningRecordingChoice.StopAndKeep -> R.string.livetv_recording_stop_and_keep
                            RunningRecordingChoice.CancelAndDelete -> R.string.livetv_recording_cancel_and_delete
                        },
                    ),
                    icon = when (choice) {
                        RunningRecordingChoice.Continue -> Icons.Filled.FiberManualRecord
                        RunningRecordingChoice.StopAndKeep -> Icons.Outlined.Stop
                        RunningRecordingChoice.CancelAndDelete -> Icons.Outlined.Delete
                    },
                    onClick = {
                        onChange(
                            when (choice) {
                                RunningRecordingChoice.Continue -> null
                                RunningRecordingChoice.StopAndKeep ->
                                    LiveRecordDialog.Confirm(RecordingConfirmKind.StopAndKeep, dialog.recording)
                                RunningRecordingChoice.CancelAndDelete ->
                                    LiveRecordDialog.Confirm(RecordingConfirmKind.CancelAndDelete, dialog.recording)
                            },
                        )
                    },
                )
            },
            onDismiss = { onChange(null) },
        )

        is LiveRecordDialog.Confirm -> RecordingConfirmDialog(
            kind = dialog.kind,
            recordingTitle = dialog.recording.displayTitle(),
            onConfirm = {
                onChange(null)
                when (dialog.kind) {
                    RecordingConfirmKind.StopAndKeep -> onStop(dialog.recording.id)
                    RecordingConfirmKind.CancelAndDelete,
                    RecordingConfirmKind.CancelScheduled,
                    -> onDelete(dialog.recording.id)
                }
            },
            onDismiss = { onChange(null) },
        )
    }
}

/**
 * Reads the recordings list when the player opens, when the activity resumes, when Live TV becomes
 * available again after an account or server switch, and after a channel change at most once per
 * 30 seconds. There is no polling.
 */
@Composable
internal fun LiveRecordRefresh(
    channelId: Int?,
    availabilityKey: String?,
    onRefresh: () -> Unit,
) {
    val gate = remember { RecordingsRefreshGate() }
    val currentOnRefresh by rememberUpdatedState(onRefresh)
    val currentAvailabilityKey by rememberUpdatedState(availabilityKey)
    var lastAvailabilityKey by remember { mutableStateOf(availabilityKey) }
    val lifecycle = (LocalContext.current.findActivity() as? LifecycleOwner)?.lifecycle
    DisposableEffect(lifecycle) {
        fun refresh() {
            if (currentAvailabilityKey == null) return
            gate.onRefreshed(SystemClock.elapsedRealtime())
            currentOnRefresh()
        }
        if (lifecycle == null) {
            refresh()
            return@DisposableEffect onDispose {}
        }
        // A resumed activity replays ON_RESUME to a new observer, which is the read on opening.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(availabilityKey) {
        val previous = lastAvailabilityKey
        lastAvailabilityKey = availabilityKey
        if (availabilityKey != null && previous != availabilityKey) {
            gate.onRefreshed(SystemClock.elapsedRealtime())
            currentOnRefresh()
        }
    }
    LaunchedEffect(channelId) {
        if (channelId != null && currentAvailabilityKey != null && gate.tryAfterZap(SystemClock.elapsedRealtime())) {
            currentOnRefresh()
        }
    }
}
