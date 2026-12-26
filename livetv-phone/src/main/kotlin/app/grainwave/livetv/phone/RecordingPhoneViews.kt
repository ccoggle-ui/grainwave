// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.grainwave.livetv.phone.ui.LiveTvDialogAction
import app.grainwave.livetv.phone.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.phone.ui.LiveTvIndexedDropdownRow
import app.grainwave.livetv.phone.ui.LiveTvPhoneDialog
import app.grainwave.livetv.recordings.RECORDING_PADDING_MINUTE_OPTIONS
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.capturedEndMs

private const val MINUTES_PER_HOUR: Int = 60

/** "None", "5 minutes" or "1 hour". */
@Composable
internal fun recordingMinutesLabel(minutes: Int): String = when {
    minutes == 0 -> stringResource(R.string.livetv_phone_recording_padding_none)
    minutes % MINUTES_PER_HOUR == 0 -> {
        val hours = minutes / MINUTES_PER_HOUR
        pluralStringResource(R.plurals.livetv_phone_recording_hours, hours, hours)
    }
    else -> pluralStringResource(R.plurals.livetv_phone_recording_minutes, minutes, minutes)
}

/** The "Start early" and "End late" rows, for the settings and for one recording. */
@Composable
internal fun RecordingPaddingRows(
    padding: RecordingPadding,
    onChange: (RecordingPadding) -> Unit,
    showStartEarly: Boolean = true,
) {
    val options = RECORDING_PADDING_MINUTE_OPTIONS
    val labels = options.map { recordingMinutesLabel(it) }
    if (showStartEarly) {
        LiveTvIndexedDropdownRow(
            label = stringResource(R.string.livetv_phone_recording_start_early),
            value = recordingMinutesLabel(padding.startMinutes),
            options = labels,
            selectedIndex = options.indexOf(padding.startMinutes),
            onIndexSelected = { index -> onChange(padding.copy(startMinutes = options[index])) },
        )
    }
    LiveTvIndexedDropdownRow(
        label = stringResource(R.string.livetv_phone_recording_end_late),
        value = recordingMinutesLabel(padding.endMinutes),
        options = labels,
        selectedIndex = options.indexOf(padding.endMinutes),
        onIndexSelected = { index -> onChange(padding.copy(endMinutes = options[index])) },
    )
}

@Composable
internal fun recordSheetTitle(sheet: RecordSheet): String = when (sheet) {
    is RecordSheet.PickLength -> stringResource(R.string.livetv_phone_recording_length_title)
    is RecordSheet.Running -> sheet.recording.displayTitle()
        .ifBlank { stringResource(R.string.livetv_phone_recording_state_recording) }
    is RecordSheet.ConfirmStop -> stringResource(R.string.livetv_phone_recording_stop_title)
    is RecordSheet.ConfirmDelete -> stringResource(R.string.livetv_phone_recording_cancel_delete_title)
    is RecordSheet.ConfirmUnschedule -> stringResource(R.string.livetv_phone_recording_cancel_scheduled_title)
}

@Composable
internal fun recordSheetBody(sheet: RecordSheet): String? = when (sheet) {
    is RecordSheet.PickLength -> stringResource(R.string.livetv_phone_recording_length_body, sheet.channelName)
    is RecordSheet.Running -> {
        val context = LocalContext.current
        sheet.recording.capturedEndMs()?.let { endMs ->
            stringResource(R.string.livetv_phone_recording_until, formatPhoneDeviceClock(context, endMs))
        }
    }
    is RecordSheet.ConfirmStop ->
        stringResource(R.string.livetv_phone_recording_stop_body, sheet.recording.displayTitle())
    is RecordSheet.ConfirmDelete ->
        stringResource(R.string.livetv_phone_recording_cancel_delete_body, sheet.recording.displayTitle())
    is RecordSheet.ConfirmUnschedule ->
        stringResource(R.string.livetv_phone_recording_cancel_scheduled_body, sheet.recording.displayTitle())
}

/** Confirms stopping or deleting a running recording outside the player. The safe choice comes first. */
@Composable
internal fun RecordingConfirmDialog(
    sheet: RecordSheet,
    onOption: (RecordOption) -> Unit,
    onDismiss: () -> Unit,
) {
    LiveTvPhoneDialog(
        title = recordSheetTitle(sheet),
        message = recordSheetBody(sheet),
        onDismissRequest = onDismiss,
        actions = recordOptions(sheet).mapIndexed { index, option ->
            LiveTvDialogAction(
                label = stringResource(option.labelRes),
                onClick = { onOption(option) },
                style = when {
                    index == 0 -> LiveTvDialogActionStyle.Primary
                    option.destructive -> LiveTvDialogActionStyle.DestructiveQuiet
                    else -> LiveTvDialogActionStyle.Default
                },
                focusedByDefault = index == 0,
            )
        },
    )
}
