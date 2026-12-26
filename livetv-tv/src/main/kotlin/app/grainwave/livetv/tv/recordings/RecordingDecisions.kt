// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.recordings

import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingNotice
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.recordings.capturedEndMs
import app.grainwave.livetv.recordings.capturedStartMs
import app.grainwave.livetv.recordings.recordButtonStateFor
import app.grainwave.livetv.recordings.recordingRequestFor

/** How long after a create the list is read once more, so a recording that has just begun shows as running. */
internal const val RECORDING_FOLLOW_UP_REFRESH_MS: Long = 5_000L

/** Shortest time between two list reads caused by changing channel in the player. */
internal const val RECORDINGS_ZAP_REFRESH_INTERVAL_MS: Long = 30_000L

private const val STATUS_SCHEDULED: String = "scheduled"
private const val STATUS_IN_PROGRESS: String = "in_progress"

/** Slack for a gateway clock slightly ahead of this device's when a recording begins at once. */
private const val STARTING_NOW_SLACK_MS: Long = 5_000L

/**
 * Whether the live player offers Record. Only a gateway channel can be recorded: local channels have
 * negative ids, and [channelHidden] covers a channel the player refused to show.
 */
internal fun isRecordButtonVisible(
    channelId: Int?,
    canRecord: Boolean,
    playingRecording: Boolean,
    profileAllowed: Boolean,
    channelHidden: Boolean = false,
): Boolean =
    channelId != null && channelId >= 0 && canRecord && !playingRecording && profileAllowed && !channelHidden

/** The programme on air at [nowMs], or null when the guide has nothing for that moment. */
internal fun programmeOnAir(programmes: List<GuideProgrammeDto>, nowMs: Long): GuideProgrammeDto? =
    programmes.firstOrNull { programme ->
        val start = parseGuideInstantMs(programme.start)
        val end = parseGuideInstantMs(programme.end)
        start != null && end != null && start <= nowMs && nowMs < end
    }

/**
 * The record button's state at [nowMs]. On top of [recordButtonStateFor], a recording that is still
 * `scheduled` though its time has come counts as scheduled without a guide match, which is how a
 * recording by duration looks for its first seconds.
 */
internal fun recordButtonStateAt(
    state: RecordingsUiState,
    channelId: Int,
    programmes: List<GuideProgrammeDto>,
    nowMs: Long,
): RecordButtonState {
    val known = recordButtonStateFor(state, channelId, programmeOnAir(programmes, nowMs), nowMs)
    if (known != RecordButtonState.Idle) return known
    val due = state.scheduled.firstOrNull { recording ->
        val start = recording.capturedStartMs()
        val end = recording.capturedEndMs()
        recording.channelId == channelId && start != null && end != null && start <= nowMs && nowMs < end
    } ?: return RecordButtonState.Idle
    return if (due.id in state.pendingIds) RecordButtonState.Busy else RecordButtonState.Scheduled(due)
}

/** What one press of the player's record button does. */
internal sealed interface RecordPress {
    /** A request is already running. */
    data object Ignored : RecordPress

    data class Create(val request: CreateRecordingRequest) : RecordPress

    /** The guide has nothing on now, so the viewer picks how long to record. */
    data object ChooseDuration : RecordPress

    data class ManageRunning(val recording: RecordingDto) : RecordPress

    data class ManageScheduled(val recording: RecordingDto) : RecordPress
}

/** Resolves a press at [nowMs], which is always the time on air and never the time being watched. */
internal fun recordPressFor(
    state: RecordingsUiState,
    channelId: Int,
    programmes: List<GuideProgrammeDto>,
    padding: RecordingPadding,
    nowMs: Long,
): RecordPress =
    when (val button = recordButtonStateAt(state, channelId, programmes, nowMs)) {
        RecordButtonState.Busy -> RecordPress.Ignored
        is RecordButtonState.Recording -> RecordPress.ManageRunning(button.recording)
        is RecordButtonState.Scheduled -> RecordPress.ManageScheduled(button.recording)
        RecordButtonState.Idle ->
            recordingRequestFor(
                channelId = channelId,
                programme = null,
                programmesOnChannel = programmes,
                nowMs = nowMs,
                padding = padding,
                paddingSupported = state.canPadRecordings,
            )?.let(RecordPress::Create) ?: RecordPress.ChooseDuration
    }

/** What can be done with a running recording. */
internal enum class RunningRecordingChoice { Continue, StopAndKeep, CancelAndDelete }

/** The choices for a running recording, safe one first. An older gateway cannot stop and keep. */
internal fun runningRecordingChoices(canStop: Boolean): List<RunningRecordingChoice> =
    RunningRecordingChoice.entries.filter { it != RunningRecordingChoice.StopAndKeep || canStop }

/** Which padding a "Record with extra time" on a programme can change. */
internal enum class RecordingPaddingChoice { None, EndOnly, StartAndEnd }

/**
 * Asks [recordingRequestFor] itself what it would send, so the menu never offers a value the request
 * drops: a programme already on air starts now, and one without a usable id takes no padding.
 */
internal fun recordingPaddingChoiceFor(
    channelId: Int,
    programme: GuideProgrammeDto?,
    programmesOnChannel: List<GuideProgrammeDto>,
    nowMs: Long,
    canPad: Boolean,
): RecordingPaddingChoice {
    if (!canPad) return RecordingPaddingChoice.None
    val probe = recordingRequestFor(
        channelId = channelId,
        programme = programme,
        programmesOnChannel = programmesOnChannel,
        nowMs = nowMs,
        padding = RecordingPadding(startMinutes = 1, endMinutes = 1),
        paddingSupported = true,
    )
    return when {
        probe?.padEndMinutes == null -> RecordingPaddingChoice.None
        probe.padStartMinutes == 0 -> RecordingPaddingChoice.EndOnly
        else -> RecordingPaddingChoice.StartAndEnd
    }
}

/** The sentence an outcome is told in. */
internal enum class RecordingMessageKind(val isError: Boolean = false) {
    Scheduled,

    /** [RecordingMessage.detail] is the recording's title. */
    RecordingNow,

    /** [RecordingMessage.detail] is the time it starts. */
    StartsLate,
    PaddingShortened,
    Conflict(isError = true),
    LimitReached(isError = true),
    Unavailable(isError = true),
    Stopped,
    StopNotActive,
    StopFailed(isError = true),
    Deleted,
    DeleteFailed(isError = true),
    PlayFailed(isError = true),
}

internal data class RecordingMessage(
    val kind: RecordingMessageKind,
    val detail: String? = null,
)

/** The message for [event], or null when the event says nothing by itself. */
internal fun recordingMessageFor(
    event: RecordingsEvent,
    nowMs: Long,
    formatTime: (Long) -> String,
): RecordingMessage? =
    when (event) {
        is RecordingsEvent.Scheduled -> scheduledMessage(event, nowMs, formatTime)
        is RecordingsEvent.ScheduleFailed -> RecordingMessage(
            when (event.reason) {
                RecordingFailure.Conflict -> RecordingMessageKind.Conflict
                RecordingFailure.LimitReached -> RecordingMessageKind.LimitReached
                RecordingFailure.Unavailable -> RecordingMessageKind.Unavailable
            },
        )
        is RecordingsEvent.Stopped -> RecordingMessage(RecordingMessageKind.Stopped)
        is RecordingsEvent.StopNotActive -> RecordingMessage(RecordingMessageKind.StopNotActive)
        is RecordingsEvent.StopFailed -> RecordingMessage(RecordingMessageKind.StopFailed)
        is RecordingsEvent.Deleted -> RecordingMessage(RecordingMessageKind.Deleted)
        is RecordingsEvent.DeleteFailed -> RecordingMessage(RecordingMessageKind.DeleteFailed)
        is RecordingsEvent.PlayFailed -> RecordingMessage(RecordingMessageKind.PlayFailed)
        is RecordingsEvent.Ready -> null
    }

private fun scheduledMessage(
    event: RecordingsEvent.Scheduled,
    nowMs: Long,
    formatTime: (Long) -> String,
): RecordingMessage {
    val recording = event.recording
    return when (val notice = event.notice) {
        is RecordingNotice.StartsLate ->
            notice.recordStartMs?.let { RecordingMessage(RecordingMessageKind.StartsLate, formatTime(it)) }
                ?: RecordingMessage(RecordingMessageKind.Scheduled)
        RecordingNotice.PaddingShortened -> RecordingMessage(RecordingMessageKind.PaddingShortened)
        null -> {
            val title = recording.displayTitle()
            if (title != null && (recording.status == STATUS_IN_PROGRESS || recording.beginsBy(nowMs))) {
                RecordingMessage(RecordingMessageKind.RecordingNow, title)
            } else {
                RecordingMessage(RecordingMessageKind.Scheduled)
            }
        }
    }
}

/** The title to show for a recording: its own, else its channel's name, else null. */
internal fun RecordingDto.displayTitle(): String? =
    title?.trim()?.takeIf { it.isNotEmpty() } ?: channelName?.trim()?.takeIf { it.isNotEmpty() }

/** True when a fresh recording is still `scheduled` though it begins about now, so the list goes stale in seconds. */
internal fun needsFollowUpRefresh(recording: RecordingDto, nowMs: Long): Boolean =
    recording.status == STATUS_SCHEDULED && recording.beginsBy(nowMs)

private fun RecordingDto.beginsBy(nowMs: Long): Boolean {
    val programmeStart = parseGuideInstantMs(start)
    val captureStart = capturedStartMs()
    return (programmeStart != null && programmeStart <= nowMs) ||
        (captureStart != null && captureStart <= nowMs + STARTING_NOW_SLACK_MS)
}

/** Limits the list reads caused by changing channel; opening the player and resuming always read. */
internal class RecordingsRefreshGate(
    private val intervalMs: Long = RECORDINGS_ZAP_REFRESH_INTERVAL_MS,
) {
    private var lastMs: Long? = null

    fun onRefreshed(nowMs: Long) {
        lastMs = nowMs
    }

    /** True, and counted as a read, when the last one is at least [intervalMs] ago. */
    fun tryAfterZap(nowMs: Long): Boolean {
        val last = lastMs
        if (last != null && nowMs - last < intervalMs) return false
        lastMs = nowMs
        return true
    }
}

/** A row of the Recordings list the viewer acted on, and the order of the rows at that moment. */
internal data class RecordingRowAction(
    val recordingId: String,
    val rowsBefore: List<String>,
    /** True for "Stop and keep", which moves the row to Completed instead of removing it. */
    val keeps: Boolean,
)

/** Every row id, top to bottom. */
internal fun RecordingsUiState.rowIds(): List<String> = (scheduled + inProgress + completed).map { it.id }

/**
 * The row that takes focus once [action] shows in [state], or null while nothing has changed yet: the
 * same recording after a stop, else the next row, else the one before.
 */
internal fun rowToFocusAfter(action: RecordingRowAction, state: RecordingsUiState): String? {
    val rows = state.rowIds()
    if (action.recordingId in rows) {
        return action.recordingId.takeIf { id -> action.keeps && state.completed.any { it.id == id } }
    }
    val index = action.rowsBefore.indexOf(action.recordingId)
    if (index < 0) return null
    return action.rowsBefore.drop(index + 1).firstOrNull { it in rows }
        ?: action.rowsBefore.take(index).lastOrNull { it in rows }
}

/** The position of [recordingId] in the list as it is drawn, with one header per section that has rows. */
internal fun listIndexOf(recordingId: String, state: RecordingsUiState): Int {
    var index = 0
    for (section in listOf(state.scheduled, state.inProgress, state.completed)) {
        if (section.isEmpty()) continue
        val inSection = section.indexOfFirst { it.id == recordingId }
        if (inSection >= 0) return index + 1 + inSection
        index += section.size + 1
    }
    return -1
}
