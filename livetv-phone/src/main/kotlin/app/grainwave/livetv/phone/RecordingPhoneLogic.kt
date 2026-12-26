// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.content.Context
import androidx.annotation.StringRes
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingNotice
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.recordings.capturedEndMs
import app.grainwave.livetv.recordings.capturedStartMs
import app.grainwave.livetv.recordings.recordButtonStateFor

/*
 * What the phone's recording controls decide, apart from drawing: messages, the player's record
 * button, and the steps that stop or delete a recording.
 */

private const val STATUS_IN_PROGRESS: String = "in_progress"

/** The title a recording is shown under, or its channel's name when it has none. */
internal fun RecordingDto.displayTitle(): String = title.orEmpty().ifBlank { channelName.orEmpty() }

// --- Messages ---

/** A message about a recording: its string, and the one value that string takes, if any. */
internal data class PhoneRecordingMessage(
    @param:StringRes val textRes: Int,
    val value: String? = null,
) {
    fun text(context: Context): String =
        if (value == null) context.getString(textRes) else context.getString(textRes, value)
}

/** What to tell the viewer about [event], or null when the screen itself already shows the outcome. */
internal fun recordingMessageFor(
    event: RecordingsEvent,
    nowMs: Long,
    formatTime: (Long) -> String,
): PhoneRecordingMessage? = when (event) {
    is RecordingsEvent.Scheduled -> scheduledMessage(event, nowMs, formatTime)
    is RecordingsEvent.ScheduleFailed -> PhoneRecordingMessage(
        when (event.reason) {
            RecordingFailure.LimitReached -> R.string.livetv_phone_recording_limit_reached
            RecordingFailure.Conflict -> R.string.livetv_phone_recording_conflict
            RecordingFailure.Unavailable -> R.string.livetv_phone_recording_schedule_failed
        },
    )
    is RecordingsEvent.Stopped -> PhoneRecordingMessage(R.string.livetv_phone_recording_stopped)
    is RecordingsEvent.StopNotActive -> PhoneRecordingMessage(R.string.livetv_phone_recording_stop_not_active)
    is RecordingsEvent.StopFailed -> PhoneRecordingMessage(R.string.livetv_phone_recording_stop_failed)
    is RecordingsEvent.DeleteFailed -> PhoneRecordingMessage(R.string.livetv_phone_recording_delete_failed)
    is RecordingsEvent.PlayFailed -> PhoneRecordingMessage(R.string.livetv_phone_recording_play_failed)
    is RecordingsEvent.Deleted,
    is RecordingsEvent.Ready,
    -> null
}

private fun scheduledMessage(
    event: RecordingsEvent.Scheduled,
    nowMs: Long,
    formatTime: (Long) -> String,
): PhoneRecordingMessage {
    val scheduled = PhoneRecordingMessage(R.string.livetv_phone_recording_scheduled)
    return when (val notice = event.notice) {
        is RecordingNotice.StartsLate -> notice.recordStartMs
            ?.let { PhoneRecordingMessage(R.string.livetv_phone_recording_starts_late, formatTime(it)) }
            ?: scheduled
        RecordingNotice.PaddingShortened ->
            PhoneRecordingMessage(R.string.livetv_phone_recording_padding_shortened)
        null -> {
            val title = event.recording.displayTitle()
            if (title.isNotBlank() && event.recording.recordsAt(nowMs)) {
                PhoneRecordingMessage(R.string.livetv_phone_recording_started, title)
            } else {
                scheduled
            }
        }
    }
}

/** The server may still answer `scheduled` for a programme that is on, so its times count too. */
private fun RecordingDto.recordsAt(nowMs: Long): Boolean {
    if (status == STATUS_IN_PROGRESS) return true
    val endMs = capturedEndMs() ?: return false
    val hasStarted = listOfNotNull(parseGuideInstantMs(start), capturedStartMs()).any { it <= nowMs }
    return hasStarted && nowMs < endMs
}

// --- Extra time for one recording ---

/** Which extra time the viewer can choose for one recording. */
internal enum class RecordingPaddingChoice {
    NONE,

    /** The programme is already on, so an early start means nothing. */
    END_ONLY,
    START_AND_END,
}

/** The extra time to offer for recording [programme]; the gateway pads only programmes it can look up. */
internal fun recordingPaddingChoice(
    programme: GuideProgrammeDto?,
    nowMs: Long,
    canPad: Boolean,
): RecordingPaddingChoice {
    if (!canPad || programme == null || programme.id.isBlank()) return RecordingPaddingChoice.NONE
    val startMs = parseGuideInstantMs(programme.start) ?: return RecordingPaddingChoice.NONE
    val endMs = parseGuideInstantMs(programme.end) ?: return RecordingPaddingChoice.NONE
    return when {
        endMs <= nowMs -> RecordingPaddingChoice.NONE
        startMs <= nowMs -> RecordingPaddingChoice.END_ONLY
        else -> RecordingPaddingChoice.START_AND_END
    }
}

/** The programme a Record action on [selected] records: [onNow] when [selected] is missing or over. */
internal fun programmeToRecord(
    selected: GuideProgrammeDto?,
    onNow: GuideProgrammeDto?,
    nowMs: Long,
): GuideProgrammeDto? =
    selected?.takeIf { programme -> parseGuideInstantMs(programme.end)?.let { it > nowMs } == true } ?: onNow

// --- The player's record button ---

/**
 * True when the live player offers recording for [channelId]. The player shows its recording screen
 * instead of the live one while a recording plays, so that case never gets here.
 */
internal fun showsRecordButton(
    channelId: Int?,
    channelHidden: Boolean,
    profileAllowed: Boolean,
    inPipMode: Boolean,
): Boolean =
    channelId != null &&
        capabilitiesForChannel(channelId.toString()).canRecord &&
        profileAllowed &&
        !channelHidden &&
        !inPipMode

/**
 * [recordButtonStateFor], plus two cases it cannot see: a recording the server says is running although
 * this device's clock has not reached its start, and a manual recording on a channel without guide data
 * that is accepted but not running yet.
 */
internal fun playerRecordState(
    state: RecordingsUiState,
    channelId: Int,
    programmeOnNow: GuideProgrammeDto?,
    nowMs: Long,
): RecordButtonState {
    val known = recordButtonStateFor(state, channelId, programmeOnNow, nowMs)
    if (known != RecordButtonState.Idle) return known

    fun List<RecordingDto>.onChannel() = filter { recording ->
        recording.channelId == channelId && recording.capturedEndMs()?.let { nowMs < it } == true
    }
    state.inProgress.onChannel().firstOrNull()?.let { running ->
        return if (running.id in state.pendingIds) RecordButtonState.Busy else RecordButtonState.Recording(running)
    }
    if (programmeOnNow != null) return RecordButtonState.Idle
    val waiting = state.scheduled.onChannel().firstOrNull { it.shouldHaveStartedBy(nowMs) }
        ?: return RecordButtonState.Idle
    return if (waiting.id in state.pendingIds) RecordButtonState.Busy else RecordButtonState.Scheduled(waiting)
}

/** True when a recording still listed as scheduled ought to be running, so the list is worth one more read. */
internal fun RecordingDto.shouldHaveStartedBy(nowMs: Long): Boolean =
    capturedStartMs()?.let { it <= nowMs } == true

// Everything beside the label in the top bar of a player, with room left for a readable channel name.
private const val RECORD_LABEL_FIXED_DP: Float = 480f
private const val RECORD_LABEL_TEXT_DP: Float = 62f

/** Whether the top bar has room for the record button's text beside the channel name and other buttons. */
internal fun recordButtonShowsLabel(windowWidthDp: Float, fontScale: Float): Boolean =
    windowWidthDp >= RECORD_LABEL_FIXED_DP + RECORD_LABEL_TEXT_DP * fontScale

/** What the player's side sheet asks, after a press on the record button or on one of its options. */
internal sealed interface RecordSheet {
    /** No guide data, so the viewer says for how long. */
    data class PickLength(val channelId: Int, val channelName: String) : RecordSheet

    data class Running(val recording: RecordingDto) : RecordSheet

    data class ConfirmStop(val recording: RecordingDto) : RecordSheet

    data class ConfirmDelete(val recording: RecordingDto) : RecordSheet

    data class ConfirmUnschedule(val recording: RecordingDto) : RecordSheet
}

internal enum class RecordOption(
    @param:StringRes val labelRes: Int,
    val destructive: Boolean = false,
) {
    CONTINUE_RECORDING(R.string.livetv_phone_recording_continue),
    STOP_AND_KEEP(R.string.livetv_phone_recording_stop_keep),
    CANCEL_AND_DELETE(R.string.livetv_phone_recording_cancel_delete, destructive = true),
    KEEP_SCHEDULED(R.string.livetv_phone_recording_keep_scheduled),
    CANCEL_SCHEDULED(R.string.livetv_phone_recording_cancel_scheduled, destructive = true),
}

/** The choices of [sheet] in order. The one that changes nothing is always first. */
internal fun recordOptions(sheet: RecordSheet): List<RecordOption> = when (sheet) {
    is RecordSheet.PickLength -> emptyList()
    is RecordSheet.Running ->
        listOf(RecordOption.CONTINUE_RECORDING, RecordOption.STOP_AND_KEEP, RecordOption.CANCEL_AND_DELETE)
    is RecordSheet.ConfirmStop -> listOf(RecordOption.CONTINUE_RECORDING, RecordOption.STOP_AND_KEEP)
    is RecordSheet.ConfirmDelete -> listOf(RecordOption.CONTINUE_RECORDING, RecordOption.CANCEL_AND_DELETE)
    is RecordSheet.ConfirmUnschedule -> listOf(RecordOption.KEEP_SCHEDULED, RecordOption.CANCEL_SCHEDULED)
}

/** What a press on the record button, or on an option in its sheet, leads to. */
internal sealed interface RecordStep {
    data object None : RecordStep

    data object CloseSheet : RecordStep

    data class OpenSheet(val sheet: RecordSheet) : RecordStep

    data class Schedule(val request: CreateRecordingRequest) : RecordStep

    /** The player holds no guide data for now, so look it up before asking for a length. */
    data object FindProgramme : RecordStep

    data class Stop(val recordingId: String) : RecordStep

    data class Delete(val recordingId: String) : RecordStep
}

/** The step for a press on the record button; [request] records the programme on now, if it is known. */
internal fun recordPressStep(
    button: RecordButtonState,
    request: CreateRecordingRequest?,
    canStop: Boolean,
): RecordStep = when (button) {
    RecordButtonState.Busy -> RecordStep.None
    RecordButtonState.Idle -> request?.let { RecordStep.Schedule(it) } ?: RecordStep.FindProgramme
    is RecordButtonState.Scheduled -> RecordStep.OpenSheet(RecordSheet.ConfirmUnschedule(button.recording))
    is RecordButtonState.Recording -> RecordStep.OpenSheet(
        // Without a stop call only deletion is left, so there is nothing to choose between first.
        if (canStop) RecordSheet.Running(button.recording) else RecordSheet.ConfirmDelete(button.recording),
    )
}

/** The step for choosing [option] in [sheet]. Only a confirmation leads to a stop or a deletion. */
internal fun recordOptionStep(sheet: RecordSheet, option: RecordOption): RecordStep = when (option) {
    RecordOption.CONTINUE_RECORDING, RecordOption.KEEP_SCHEDULED -> RecordStep.CloseSheet
    RecordOption.STOP_AND_KEEP -> when (sheet) {
        is RecordSheet.Running -> RecordStep.OpenSheet(RecordSheet.ConfirmStop(sheet.recording))
        is RecordSheet.ConfirmStop -> RecordStep.Stop(sheet.recording.id)
        else -> RecordStep.CloseSheet
    }
    RecordOption.CANCEL_AND_DELETE -> when (sheet) {
        is RecordSheet.Running -> RecordStep.OpenSheet(RecordSheet.ConfirmDelete(sheet.recording))
        is RecordSheet.ConfirmDelete -> RecordStep.Delete(sheet.recording.id)
        else -> RecordStep.CloseSheet
    }
    RecordOption.CANCEL_SCHEDULED -> when (sheet) {
        is RecordSheet.ConfirmUnschedule -> RecordStep.Delete(sheet.recording.id)
        else -> RecordStep.CloseSheet
    }
}

// --- When the player re-reads the recordings ---

/** Why the player wants a fresh list, and how old the last read must be for it. */
internal enum class RecordingsRefreshTrigger(val minGapMs: Long) {
    /** Opening the player tunes and resumes at once; the gap keeps that to one read. */
    RESUMED(2_000L),
    TUNED(30_000L),
}

/** Decides when the live player re-reads the recordings list. There is no steady polling. */
internal class RecordingsRefreshPolicy {
    private var lastRefreshMs: Long? = null

    /** True when the list should be read now for [channelId]; a direct source's channel never needs it. */
    fun shouldRefresh(trigger: RecordingsRefreshTrigger, channelId: Int?, nowMs: Long): Boolean {
        if (channelId == null || !capabilitiesForChannel(channelId.toString()).canRecord) return false
        val last = lastRefreshMs
        if (last != null && nowMs - last < trigger.minGapMs) return false
        lastRefreshMs = nowMs
        return true
    }
}
