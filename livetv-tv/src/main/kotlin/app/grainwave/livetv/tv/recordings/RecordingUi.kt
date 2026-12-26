// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.recordings

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.grainwave.livetv.recordings.RECORDING_PADDING_MINUTE_OPTIONS
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialog
import app.grainwave.livetv.tv.ui.LiveTvDialogAction
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.tv.ui.LiveTvPickerOption
import app.grainwave.livetv.tv.ui.LiveTvSettingsPickerSheet
import app.grainwave.livetv.tv.ui.LiveTvType
import java.util.Date

/** How long a recording message stays on screen. */
internal const val RECORDING_MESSAGE_TIMEOUT_MS: Long = 6_000L

private const val MINUTES_PER_HOUR: Int = 60

/** Test tags for the shared recording messages. */
internal object RecordingUiTags {
    const val MESSAGE: String = "recording_message"
}

/** A time of day in the device's 12 or 24 hour clock. */
internal fun formatRecordingTime(epochMs: Long, context: Context): String =
    DateFormat.getTimeFormat(context).format(Date(epochMs))

@Composable
internal fun recordingMessageText(message: RecordingMessage): String {
    val detail = message.detail.orEmpty()
    return when (message.kind) {
        RecordingMessageKind.Scheduled -> stringResource(R.string.livetv_recording_scheduled)
        RecordingMessageKind.RecordingNow -> stringResource(R.string.livetv_recording_now, detail)
        RecordingMessageKind.StartsLate -> stringResource(R.string.livetv_recording_starts_late, detail)
        RecordingMessageKind.PaddingShortened -> stringResource(R.string.livetv_recording_padding_shortened)
        RecordingMessageKind.ProgrammeEnded -> stringResource(R.string.livetv_recording_programme_ended)
        RecordingMessageKind.Conflict -> stringResource(R.string.livetv_recording_conflict)
        RecordingMessageKind.LimitReached -> stringResource(R.string.livetv_recording_limit_reached)
        RecordingMessageKind.Unavailable -> stringResource(R.string.livetv_recording_schedule_failed)
        RecordingMessageKind.Stopped -> stringResource(R.string.livetv_recording_stopped)
        RecordingMessageKind.StopNotActive -> stringResource(R.string.livetv_recording_stop_not_active)
        RecordingMessageKind.StopFailed -> stringResource(R.string.livetv_recording_stop_failed)
        RecordingMessageKind.Deleted -> stringResource(R.string.livetv_recording_deleted)
        RecordingMessageKind.DeleteFailed -> stringResource(R.string.livetv_recording_delete_failed)
        RecordingMessageKind.PlayFailed -> stringResource(R.string.livetv_recording_play_failed)
    }
}

/** A brief card over the picture or the guide. Takes no focus and no keys. */
@Composable
internal fun RecordingMessageCard(message: RecordingMessage, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Text(
        text = recordingMessageText(message),
        style = LiveTvType.optionRow(),
        color = LiveTvColors.Paper,
        textAlign = TextAlign.Center,
        modifier = modifier
            .widthIn(max = 440.dp)
            .clip(shape)
            .background(LiveTvColors.Smoke)
            .border(1.dp, LiveTvColors.PanelStroke, shape)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(RecordingUiTags.MESSAGE),
    )
}

/** "None", "5 minutes" or "1 hour". */
@Composable
internal fun recordingMinutesLabel(minutes: Int): String =
    when {
        minutes == 0 -> stringResource(R.string.livetv_recording_padding_none)
        minutes % MINUTES_PER_HOUR == 0 -> {
            val hours = minutes / MINUTES_PER_HOUR
            pluralStringResource(R.plurals.livetv_recording_hours, hours, hours)
        }
        else -> pluralStringResource(R.plurals.livetv_recording_minutes, minutes, minutes)
    }

/** The value list for one padding setting, used by settings and by a single recording. */
@Composable
internal fun RecordingPaddingPicker(
    title: String,
    selectedMinutes: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    LiveTvSettingsPickerSheet(
        title = title,
        chooseOptionText = stringResource(R.string.livetv_settings_picker_choose_option),
        backToCloseText = stringResource(R.string.livetv_settings_picker_back_to_close),
        options = RECORDING_PADDING_MINUTE_OPTIONS.map { minutes ->
            LiveTvPickerOption(id = minutes.toString(), label = recordingMinutesLabel(minutes))
        },
        selectedId = selectedMinutes.toString(),
        onSelect = { id -> id.toIntOrNull()?.let(onSelect) },
        onDismiss = onDismiss,
    )
}

private const val PADDING_ROW_START: String = "start_early"
private const val PADDING_ROW_END: String = "end_late"
private const val PADDING_ROW_RECORD: String = "record"

/**
 * "Record with extra time": both values for this one recording, starting from [initial], then Record.
 * Back in a value list returns to the row it was opened from.
 */
@Composable
internal fun RecordWithPaddingDialog(
    programmeTitle: String?,
    choice: RecordingPaddingChoice,
    initial: RecordingPadding,
    onRecord: (RecordingPadding) -> Unit,
    onDismiss: () -> Unit,
) {
    var padding by remember { mutableStateOf(initial) }
    var editingRow by remember { mutableStateOf<String?>(null) }
    var lastRow by remember { mutableStateOf<String?>(null) }
    val startLabel = stringResource(R.string.livetv_recording_start_early)
    val endLabel = stringResource(R.string.livetv_recording_end_late)

    fun edit(row: String) {
        lastRow = row
        editingRow = row
    }

    when (editingRow) {
        PADDING_ROW_START -> RecordingPaddingPicker(
            title = startLabel,
            selectedMinutes = padding.startMinutes,
            onSelect = { minutes ->
                padding = padding.copy(startMinutes = minutes)
                editingRow = null
            },
            onDismiss = { editingRow = null },
        )

        PADDING_ROW_END -> RecordingPaddingPicker(
            title = endLabel,
            selectedMinutes = padding.endMinutes,
            onSelect = { minutes ->
                padding = padding.copy(endMinutes = minutes)
                editingRow = null
            },
            onDismiss = { editingRow = null },
        )

        else -> {
            val startValue = recordingMinutesLabel(padding.startMinutes)
            val endValue = recordingMinutesLabel(padding.endMinutes)
            val recordLabel = stringResource(R.string.livetv_channel_actions_record)
            LiveTvOptionDialog(
                title = programmeTitle?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.livetv_channel_actions_record_with_padding),
                eyebrow = stringResource(R.string.livetv_channel_actions_record_with_padding)
                    .takeIf { !programmeTitle.isNullOrBlank() },
                options = buildList {
                    if (choice == RecordingPaddingChoice.StartAndEnd) {
                        add(
                            LiveTvDialogOption(
                                key = PADDING_ROW_START,
                                title = startLabel,
                                subtitle = startValue,
                                onClick = { edit(PADDING_ROW_START) },
                            ),
                        )
                    }
                    add(
                        LiveTvDialogOption(
                            key = PADDING_ROW_END,
                            title = endLabel,
                            subtitle = endValue,
                            onClick = { edit(PADDING_ROW_END) },
                        ),
                    )
                    add(
                        LiveTvDialogOption(
                            key = PADDING_ROW_RECORD,
                            title = recordLabel,
                            icon = Icons.Outlined.FiberManualRecord,
                            onClick = { onRecord(padding) },
                        ),
                    )
                },
                onDismiss = onDismiss,
                initialFocusKey = lastRow,
            )
        }
    }
}

/** What a confirmation is about. */
internal enum class RecordingConfirmKind { StopAndKeep, CancelAndDelete, CancelScheduled }

/** The confirmation before a recording is stopped or deleted. The way out comes first and has focus. */
@Composable
internal fun RecordingConfirmDialog(
    kind: RecordingConfirmKind,
    recordingTitle: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(
        when (kind) {
            RecordingConfirmKind.StopAndKeep -> R.string.livetv_recording_stop_confirm_title
            RecordingConfirmKind.CancelAndDelete -> R.string.livetv_recording_cancel_confirm_title
            RecordingConfirmKind.CancelScheduled -> R.string.livetv_recording_scheduled
        },
    )
    val body = stringResource(
        when (kind) {
            RecordingConfirmKind.StopAndKeep -> R.string.livetv_recording_stop_confirm_body
            RecordingConfirmKind.CancelAndDelete -> R.string.livetv_recording_cancel_confirm_body
            RecordingConfirmKind.CancelScheduled -> R.string.livetv_recording_cancel_scheduled_body
        },
    )
    LiveTvDialog(
        title = title,
        message = listOfNotNull(recordingTitle, body).joinToString(separator = "\n"),
        onDismissRequest = onDismiss,
        width = 520.dp,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(
                    if (kind == RecordingConfirmKind.CancelScheduled) {
                        R.string.livetv_recording_keep_scheduled
                    } else {
                        R.string.livetv_recording_continue
                    },
                ),
                onClick = onDismiss,
            ),
            if (kind == RecordingConfirmKind.StopAndKeep) {
                LiveTvDialogAction(
                    label = stringResource(R.string.livetv_recording_stop_and_keep),
                    onClick = onConfirm,
                    style = LiveTvDialogActionStyle.Primary,
                )
            } else {
                LiveTvDialogAction(
                    label = stringResource(R.string.livetv_recording_cancel_and_delete),
                    onClick = onConfirm,
                    style = LiveTvDialogActionStyle.Destructive,
                )
            },
        ),
    )
}
