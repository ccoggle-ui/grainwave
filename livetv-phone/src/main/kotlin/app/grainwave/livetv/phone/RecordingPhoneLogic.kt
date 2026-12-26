// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.content.Context
import androidx.annotation.StringRes
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingNotice
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.isDueAt
import app.grainwave.livetv.recordings.isRunningAt
import app.grainwave.livetv.recordings.recordingRequestFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/*
 * What the phone's recording controls decide, apart from drawing: messages, the player's record
 * button, and the steps that stop or delete a recording.
 */

/** How long after a create that came back scheduled for something on now the list is read again, once. */
internal const val RECORDING_FOLLOW_UP_REFRESH_MS: Long = 5_000L

/** How long a press waits for guide data before the viewer is asked for a length instead. */
internal const val FIND_PROGRAMME_TIMEOUT_MS: Long = 4_000L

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
            if (title.isNotBlank() && (event.recording.isRunningAt(nowMs) || event.recording.isDueAt(nowMs))) {
                PhoneRecordingMessage(R.string.livetv_phone_recording_started, title)
            } else {
                scheduled
            }
        }
    }
}

/**
 * Routes phone recording messages so each message is shown once, in the single RESUMED non-PiP
 * activity (guide or live player), and queued briefly if neither activity is resumed during a
 * transition.
 */
internal class PhoneRecordingMessageRouter(
    private val maxQueued: Int = MAX_QUEUED_MESSAGES,
) {
    private class Host(
        var eligible: Boolean,
        var focused: Boolean,
        var order: Long,
        val deliver: (PhoneRecordingMessage) -> Unit,
    )

    private val lock = Any()
    private val hosts = LinkedHashMap<Any, Host>()
    private val queue = ArrayDeque<PhoneRecordingMessage>()
    private var nextOrder: Long = 0L

    /** Registers a message host and immediately drains queued messages if it is [eligible]. */
    fun register(
        token: Any,
        eligible: Boolean,
        focused: Boolean = false,
        deliver: (PhoneRecordingMessage) -> Unit,
    ) {
        val toDeliver = synchronized(lock) {
            val host = Host(
                eligible = eligible,
                focused = focused,
                order = if (eligible) ++nextOrder else 0L,
                deliver = deliver,
            )
            hosts[token] = host
            if (eligible) drainLocked() else emptyList()
        }
        toDeliver.forEach { (target, msg) -> target(msg) }
    }

    /** Updates [token]'s eligibility (RESUMED and not in PiP) and window focus. */
    fun update(
        token: Any,
        eligible: Boolean,
        focused: Boolean = false,
    ) {
        val toDeliver = synchronized(lock) {
            val host = hosts[token] ?: return
            val becameEligible = eligible && !host.eligible
            val gainedFocus = eligible && focused && !host.focused
            host.eligible = eligible
            host.focused = focused
            if (becameEligible || gainedFocus) {
                host.order = ++nextOrder
            }
            if (eligible) drainLocked() else emptyList()
        }
        toDeliver.forEach { (target, msg) -> target(msg) }
    }

    /** Removes [token] when its screen leaves composition. */
    fun unregister(token: Any) {
        synchronized(lock) { hosts.remove(token) }
    }

    /** Delivers [message] to one eligible host now, or queues it until a host becomes eligible. */
    fun post(message: PhoneRecordingMessage) {
        val target = synchronized(lock) {
            val chosen = chooseHostLocked()
            if (chosen != null) {
                chosen.deliver
            } else {
                if (queue.size >= maxQueued) queue.removeFirst()
                queue.addLast(message)
                null
            }
        }
        target?.invoke(message)
    }

    private fun chooseHostLocked(): Host? {
        val eligible = hosts.values.filter { it.eligible }
        if (eligible.isEmpty()) return null
        return eligible
            .filter { it.focused }
            .maxByOrNull { it.order }
            ?: eligible.maxByOrNull { it.order }
    }

    private fun drainLocked(): List<Pair<(PhoneRecordingMessage) -> Unit, PhoneRecordingMessage>> {
        if (queue.isEmpty()) return emptyList()
        val chosen = chooseHostLocked() ?: return emptyList()
        val drained = queue.map { chosen.deliver to it }
        queue.clear()
        return drained
    }

    private companion object {
        const val MAX_QUEUED_MESSAGES: Int = 8
    }
}

/**
 * Collects [events] once, triggers the single 5-second follow-up refresh for a `scheduled`
 * recording that is already due at arrival time, and posts user-facing messages into [router].
 */
internal fun CoroutineScope.collectPhoneRecordingEvents(
    events: Flow<RecordingsEvent>,
    router: PhoneRecordingMessageRouter,
    onRefresh: () -> Unit,
    formatTime: (Long) -> String,
    clockMs: () -> Long = System::currentTimeMillis,
    followUpDelayMs: Long = RECORDING_FOLLOW_UP_REFRESH_MS,
): Job = launch(start = CoroutineStart.UNDISPATCHED) {
    var followUp: Job? = null
    events.collect { event ->
        val nowMs = clockMs()
        if (event is RecordingsEvent.Scheduled && event.recording.isDueAt(nowMs)) {
            followUp?.cancel()
            followUp = launch {
                delay(followUpDelayMs)
                onRefresh()
            }
        }
        recordingMessageFor(event, nowMs, formatTime)?.let(router::post)
    }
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

/** Outcome of a Record action from the phone guide (programme details or channel actions sheet). */
internal sealed interface GuideRecordDecision {
    data class Schedule(val request: CreateRecordingRequest) : GuideRecordDecision

    data object ProgrammeEnded : GuideRecordDecision

    data object NothingOnAir : GuideRecordDecision
}

/**
 * Builds the request for a guide Record action. When a specific [programme] was chosen, it is never
 * replaced silently by the next programme if it ended while the sheet was open.
 */
internal fun guideRecordDecision(
    channelId: Int,
    programme: GuideProgrammeDto?,
    programmesOnChannel: List<GuideProgrammeDto>,
    nowMs: Long,
    padding: RecordingPadding,
    paddingSupported: Boolean,
): GuideRecordDecision {
    val request = recordingRequestFor(
        channelId = channelId,
        programme = programme,
        programmesOnChannel = programmesOnChannel,
        nowMs = nowMs,
        padding = padding,
        paddingSupported = paddingSupported,
        fallbackToOnNow = false,
    )
    return when {
        request != null -> GuideRecordDecision.Schedule(request)
        programme != null -> GuideRecordDecision.ProgrammeEnded
        else -> GuideRecordDecision.NothingOnAir
    }
}

// --- The player's record button ---

/**
 * True when the live player offers recording for [channelId]. The player shows its recording screen
 * instead of the live one while a recording plays, so that case never gets here.
 */
internal fun showsRecordButton(
    channelId: Int?,
    sourceCanRecord: Boolean,
    liveTvAvailable: Boolean,
    channelHidden: Boolean,
    profileAllowed: Boolean,
    inPipMode: Boolean,
): Boolean =
    channelId != null &&
        capabilitiesForChannel(channelId.toString()).canRecord &&
        sourceCanRecord &&
        liveTvAvailable &&
        profileAllowed &&
        !channelHidden &&
        !inPipMode

/**
 * Single-flight on-air programme lookup for the phone live player's record button.
 *
 * Keeps at most one lookup job running, refuses a second start while one runs, cancels on channel
 * change or player teardown, and re-checks the current channel before scheduling or opening the
 * manual-length sheet.
 */
internal class PhoneProgrammeRecordLookup(
    private val scope: CoroutineScope,
    private val findProgrammes: suspend (channelId: Int, nowMs: Long) -> List<GuideProgrammeDto>,
    private val currentChannelId: () -> Int?,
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

    /** Starts a lookup for [channelId], or returns false when one is already in flight. */
    fun start(
        channelId: Int,
        channelName: String,
        padding: RecordingPadding,
        paddingSupported: Boolean,
    ): Boolean {
        if (job?.isActive == true) return false
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                val found = withTimeoutOrNull(timeoutMs) {
                    findProgrammes(channelId, clockMs())
                }.orEmpty()
                ensureActive()
                if (currentChannelId() != channelId) return@launch
                val request = recordingRequestFor(
                    channelId = channelId,
                    programme = null,
                    programmesOnChannel = found,
                    nowMs = clockMs(),
                    padding = padding,
                    paddingSupported = paddingSupported,
                )
                if (request != null) {
                    onSchedule(request)
                } else {
                    onNoProgramme(channelId, channelName)
                }
            } finally {
                if (job === self) {
                    job = null
                    _searchingChannelId.value = null
                }
            }
        }
        job = launched
        _searchingChannelId.value = channelId
        launched.start()
        return true
    }

    /** Cancels any active lookup and clears the busy state immediately. */
    fun cancel() {
        val active = job
        job = null
        _searchingChannelId.value = null
        active?.cancel()
    }
}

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

    /** Records a refresh triggered outside [shouldRefresh] (such as availability recovery). */
    fun markRefreshed(nowMs: Long) {
        lastRefreshMs = nowMs
    }

    /** True when the list should be read now for [channelId]; a direct source's channel never needs it. */
    fun shouldRefresh(
        trigger: RecordingsRefreshTrigger,
        channelId: Int?,
        nowMs: Long,
        sourceCanRecord: Boolean = true,
        liveTvAvailable: Boolean = true,
    ): Boolean {
        if (!sourceCanRecord || !liveTvAvailable) return false
        if (channelId == null || !capabilitiesForChannel(channelId.toString()).canRecord) return false
        val last = lastRefreshMs
        if (last != null && nowMs - last < trigger.minGapMs) return false
        lastRefreshMs = nowMs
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
