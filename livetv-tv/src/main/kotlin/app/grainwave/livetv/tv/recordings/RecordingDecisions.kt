// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.recordings

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.guide.guideWindowStartUtcMs
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingNotice
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.recordings.isDueAt
import app.grainwave.livetv.recordings.isRunningAt
import app.grainwave.livetv.recordings.recordButtonStateFor
import app.grainwave.livetv.recordings.recordingRequestFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long after a create the list is read once more, so a recording that has just begun shows as running. */
internal const val RECORDING_FOLLOW_UP_REFRESH_MS: Long = 5_000L

/** Shortest time between two list reads caused by changing channel in the player. */
internal const val RECORDINGS_ZAP_REFRESH_INTERVAL_MS: Long = 30_000L

/** How long a press waits for guide data before the viewer is asked for a duration instead. */
internal const val FIND_PROGRAMME_TIMEOUT_MS: Long = 4_000L

/** Half-second pause after a delete or its focus hand-off, so a double press cannot delete two rows. */
internal const val DELETE_DOUBLE_PRESS_GUARD_MS: Long = 500L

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

/** What one press of the player's record button does. */
internal sealed interface RecordPress {
    /** A request is already running. */
    data object Ignored : RecordPress

    data class Create(val request: CreateRecordingRequest) : RecordPress

    /** The loaded guide has nothing on now, so look it up once before offering a duration. */
    data object FindProgramme : RecordPress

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
    when (val button = recordButtonStateFor(state, channelId, programmeOnAir(programmes, nowMs), nowMs)) {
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
            )?.let(RecordPress::Create) ?: RecordPress.FindProgramme
    }

/**
 * Single-flight on-air programme lookup for the TV live player's record button.
 *
 * Keeps at most one lookup job running, refuses a second start while one runs, cancels on zap or
 * player teardown, and re-checks the current channel before scheduling or opening the duration picker.
 */
internal class PlayerProgrammeLookup(
    private val scope: CoroutineScope,
    private val findProgrammes: suspend (channelId: Int, nowMs: Long) -> List<GuideProgrammeDto>,
    private val isChannelStillCurrent: (channelId: Int) -> Boolean,
    private val onSchedule: (CreateRecordingRequest) -> Unit,
    private val onNoProgramme: (channelId: Int, channelName: String) -> Unit,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = FIND_PROGRAMME_TIMEOUT_MS,
) {
    private val _searchingChannelId = MutableStateFlow<Int?>(null)
    val searchingChannelId: StateFlow<Int?> = _searchingChannelId.asStateFlow()

    private var job: Job? = null

    val isRunning: Boolean
        get() = job?.isActive == true

    /** Starts a lookup for [channelId], or returns false when one is already in flight or [scope] is cancelled. */
    fun start(
        channelId: Int,
        channelName: String,
        padding: RecordingPadding,
        paddingSupported: Boolean,
    ): Boolean {
        if (job?.isActive == true || !scope.isActive) return false
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            val request = withTimeoutOrNull(timeoutMs) {
                val firstFetchAt = clockMs()
                val firstFound = loadProgrammes(channelId, firstFetchAt)
                val afterFirst = clockMs()
                val firstRequest = recordingRequestFor(
                    channelId = channelId,
                    programme = null,
                    programmesOnChannel = firstFound,
                    nowMs = afterFirst,
                    padding = padding,
                    paddingSupported = paddingSupported,
                )
                if (firstRequest != null ||
                    guideWindowStartUtcMs(afterFirst) == guideWindowStartUtcMs(firstFetchAt)
                ) {
                    firstRequest
                } else {
                    val secondFound = loadProgrammes(channelId, afterFirst)
                    recordingRequestFor(
                        channelId = channelId,
                        programme = null,
                        programmesOnChannel = secondFound,
                        nowMs = clockMs(),
                        padding = padding,
                        paddingSupported = paddingSupported,
                    )
                }
            }
            ensureActive()
            if (!isChannelStillCurrent(channelId)) return@launch
            if (request != null) {
                onSchedule(request)
            } else {
                onNoProgramme(channelId, channelName)
            }
        }
        job = launched
        _searchingChannelId.value = channelId
        launched.invokeOnCompletion {
            if (job === launched) {
                job = null
                _searchingChannelId.value = null
            }
        }
        launched.start()
        return true
    }

    private suspend fun loadProgrammes(channelId: Int, atMs: Long): List<GuideProgrammeDto> =
        try {
            findProgrammes(channelId, atMs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

    /** Cancels any active lookup and clears the busy state immediately. */
    fun cancel() {
        val active = job
        job = null
        _searchingChannelId.value = null
        active?.cancel()
    }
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

/** The target programme and editable padding for "Record with extra time", decided once on open. */
internal data class RecordPaddingPlan(
    val programme: GuideProgrammeDto,
    val choice: RecordingPaddingChoice,
)

/**
 * Resolves the programme "Record with extra time" will record: [selected] if it has not ended at
 * [nowMs], otherwise the programme on air now. Returns null when extra time cannot be offered.
 */
internal fun recordPaddingPlanFor(
    channelId: Int,
    selected: GuideProgrammeDto?,
    programmesOnChannel: List<GuideProgrammeDto>,
    nowMs: Long,
    canPad: Boolean,
): RecordPaddingPlan? {
    if (!canPad) return null
    val target = selected?.takeIf { parseGuideInstantMs(it.end)?.let { end -> end > nowMs } == true }
        ?: programmeOnAir(programmesOnChannel, nowMs)
        ?: return null
    val choice = recordingPaddingChoiceFor(
        channelId = channelId,
        programme = target,
        programmesOnChannel = programmesOnChannel,
        nowMs = nowMs,
        canPad = true,
    )
    return if (choice == RecordingPaddingChoice.None) null else RecordPaddingPlan(target, choice)
}

/** Outcome of a Record or "Record with extra time" action from the TV guide. */
internal sealed interface GuideRecordDecision {
    data class Schedule(val request: CreateRecordingRequest) : GuideRecordDecision

    data object ProgrammeEnded : GuideRecordDecision

    data object NothingOnAir : GuideRecordDecision
}

/**
 * Builds the request for a guide Record action. Plain Record passes [fallbackToOnNow] = true so a
 * past cell records what is on air now; "Record with extra time" passes false so a programme that
 * ended while the dialog was open is not replaced silently by the next.
 */
internal fun guideRecordDecision(
    channelId: Int,
    programme: GuideProgrammeDto?,
    programmesOnChannel: List<GuideProgrammeDto>,
    nowMs: Long,
    padding: RecordingPadding,
    paddingSupported: Boolean,
    fallbackToOnNow: Boolean,
): GuideRecordDecision {
    val request = recordingRequestFor(
        channelId = channelId,
        programme = programme,
        programmesOnChannel = programmesOnChannel,
        nowMs = nowMs,
        padding = padding,
        paddingSupported = paddingSupported,
        fallbackToOnNow = fallbackToOnNow,
    )
    return when {
        request != null -> GuideRecordDecision.Schedule(request)
        !fallbackToOnNow && programme != null -> GuideRecordDecision.ProgrammeEnded
        else -> GuideRecordDecision.NothingOnAir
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
    ProgrammeEnded,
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
            if (title != null && (recording.isRunningAt(nowMs) || recording.isDueAt(nowMs))) {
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
 * The row that takes focus once [action] shows in [state], or null while nothing focusable is ready:
 * the same recording after a stop, else the next non-busy row, else the non-busy row before, else
 * the first non-busy row that has appeared. Busy rows are never picked.
 */
internal fun rowToFocusAfter(action: RecordingRowAction, state: RecordingsUiState): String? {
    val rows = state.rowIds()
    if (action.recordingId in rows) {
        return action.recordingId.takeIf { id ->
            action.keeps && id !in state.pendingIds && state.completed.any { it.id == id }
        }
    }
    val focusable = rows.filterNot { it in state.pendingIds }
    if (focusable.isEmpty()) return null
    val focusableSet = focusable.toSet()
    val index = action.rowsBefore.indexOf(action.recordingId)
    if (index < 0) return focusable.first()
    return action.rowsBefore.drop(index + 1).firstOrNull { it in focusableSet }
        ?: action.rowsBefore.take(index).lastOrNull { it in focusableSet }
        ?: focusable.first()
}

/** The Recordings list was opened from the player; [recordingId] is the recording that played, if one did. */
data class RecordingsEntry(val recordingId: String?)

/** The row to focus on such an entry: the one that played, else the first. Null when there are no rows. */
internal fun rowToFocusOnEntry(entry: RecordingsEntry, state: RecordingsUiState): String? {
    val rows = state.rowIds()
    return entry.recordingId?.takeIf { it in rows } ?: rows.firstOrNull()
}

/** Which action on a row a focus hand-off asks for. */
internal enum class RecordingRowFocusButton {
    Primary,
    Stop,
    Delete,
}

/** The concrete button on a row that receives focus. */
internal enum class ResolvedRowFocusButton {
    Play,
    StopAndKeep,
    CancelAndDelete,
    Delete,
}

/** A focus hand-off target on the TV Recordings list. */
internal data class RecordingFocusTarget(
    val recordingId: String,
    val button: RecordingRowFocusButton = RecordingRowFocusButton.Primary,
    val afterDelete: Boolean = false,
    val restoreAfterFailure: Boolean = false,
)

/** Which button on [recordingId] takes focus for [requested] in [state], or null when absent. */
internal fun resolvedFocusButton(
    recordingId: String,
    requested: RecordingRowFocusButton,
    state: RecordingsUiState,
): ResolvedRowFocusButton? {
    val scheduled = state.scheduled.firstOrNull { it.id == recordingId }
    if (scheduled != null) {
        return when (requested) {
            RecordingRowFocusButton.Delete -> ResolvedRowFocusButton.Delete
            RecordingRowFocusButton.Primary, RecordingRowFocusButton.Stop ->
                if (scheduled.playable) ResolvedRowFocusButton.Play else ResolvedRowFocusButton.Delete
        }
    }
    val running = state.inProgress.firstOrNull { it.id == recordingId }
    if (running != null) {
        return when (requested) {
            RecordingRowFocusButton.Delete -> ResolvedRowFocusButton.CancelAndDelete
            RecordingRowFocusButton.Stop -> when {
                state.canStopRecordings -> ResolvedRowFocusButton.StopAndKeep
                running.playable -> ResolvedRowFocusButton.Play
                else -> ResolvedRowFocusButton.CancelAndDelete
            }
            RecordingRowFocusButton.Primary -> when {
                running.playable -> ResolvedRowFocusButton.Play
                state.canStopRecordings -> ResolvedRowFocusButton.StopAndKeep
                else -> ResolvedRowFocusButton.CancelAndDelete
            }
        }
    }
    val completed = state.completed.firstOrNull { it.id == recordingId }
    if (completed != null) {
        return when (requested) {
            RecordingRowFocusButton.Delete -> ResolvedRowFocusButton.Delete
            RecordingRowFocusButton.Primary, RecordingRowFocusButton.Stop ->
                if (completed.playable) ResolvedRowFocusButton.Play else ResolvedRowFocusButton.Delete
        }
    }
    return null
}

/** True when focusing [target] after a delete actually lands on a direct Delete button. */
internal fun shouldArmDeleteGuardOnFocus(
    target: RecordingFocusTarget,
    state: RecordingsUiState,
): Boolean =
    target.afterDelete &&
        resolvedFocusButton(target.recordingId, target.button, state) == ResolvedRowFocusButton.Delete

/**
 * Returns focus to the failed row's action when focus was lost from it and the viewer did not move
 * on; returns null if a row still has focus, the viewer navigated away, a dialog is open, or the
 * row is missing or busy.
 */
internal fun rowFocusTargetOnFailure(
    failedRecordingId: String,
    isDelete: Boolean,
    state: RecordingsUiState,
    focusedRowId: String?,
    viewerMovedOn: Boolean,
    dialogOpen: Boolean = false,
): RecordingFocusTarget? {
    if (viewerMovedOn || dialogOpen || focusedRowId != null) return null
    if (failedRecordingId in state.pendingIds) return null
    if (failedRecordingId !in state.rowIds()) return null
    return RecordingFocusTarget(
        recordingId = failedRecordingId,
        button = if (isDelete) RecordingRowFocusButton.Delete else RecordingRowFocusButton.Stop,
        afterDelete = false,
        restoreAfterFailure = true,
    )
}

/** Clears a pending [RecordingRowAction] when its stop or delete call failed. */
internal fun clearRowActionOnFailure(
    current: RecordingRowAction?,
    failedRecordingId: String,
): RecordingRowAction? =
    if (current?.recordingId == failedRecordingId) null else current

/**
 * Ignores direct deletes for [guardMs] after a delete or its focus hand-off, so a double press on
 * OK cannot delete a second row when focus lands on the next row's Delete button.
 */
internal class DeleteDoublePressGuard(
    private val guardMs: Long = DELETE_DOUBLE_PRESS_GUARD_MS,
) {
    private var blockedUntilMs: Long = Long.MIN_VALUE

    /** Arms the guard for [guardMs] from [nowMs], never shortening an existing window. */
    fun blockFrom(nowMs: Long) {
        val until = nowMs + guardMs
        if (until > blockedUntilMs) blockedUntilMs = until
    }

    /** Clears the guard, e.g. on DeleteFailed so the viewer can retry right away. */
    fun reset() {
        blockedUntilMs = Long.MIN_VALUE
    }

    /** True when a direct delete at [nowMs] may proceed; arms the guard when it does. */
    fun tryDelete(nowMs: Long): Boolean {
        if (nowMs < blockedUntilMs) return false
        blockFrom(nowMs)
        return true
    }
}

/**
 * Emits a non-null key whenever gateway Live TV is enabled for an allowed profile and active
 * session, and null otherwise. Account switches, server switches and gateway recoveries produce a
 * new non-null emission without polling.
 */
internal fun recordingsAvailabilitySignal(
    availability: Flow<LiveTvAvailability>,
    sessionSignals: Flow<String?>,
    profileAccess: Flow<LiveTvProfileAccess>,
): Flow<String?> =
    combine(availability, sessionSignals, profileAccess) { avail, session, access ->
        if (avail is LiveTvAvailability.Enabled &&
            session != null &&
            access == LiveTvProfileAccess.Allowed
        ) {
            "${avail.gatewayBaseUrl}|$session"
        } else {
            null
        }
    }.distinctUntilChanged()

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
