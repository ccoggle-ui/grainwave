// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.api.RecordingsListResponse
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.filterRecordings
import app.grainwave.livetv.hidden.resolveGatewayGroupIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind

/** Why a DVR call did not go through, in the terms the recordings screens explain. */
enum class RecordingFailure {
    /** The per-user cap of scheduled plus completed recordings is full (`recording_limit_reached`). */
    LimitReached,

    /** The request overlaps one of the caller's own recordings (`recording_conflict`). */
    Conflict,

    /** Anything else: offline, the gateway or the backend is down, or the recording is gone. */
    Unavailable,
}

/**
 * The recordings screens' state: the caller's recordings in the three sections the screens show.
 *
 * [pendingIds] are the recordings a stop, delete or play call is running for, so their rows can show
 * they are busy; [pendingCreateChannelIds] tracks channels with an in-flight create call.
 */
data class RecordingsUiState(
    val loading: Boolean = false,
    val listFailed: Boolean = false,
    val scheduled: List<RecordingDto> = emptyList(),
    val inProgress: List<RecordingDto> = emptyList(),
    val completed: List<RecordingDto> = emptyList(),
    val pendingIds: Set<String> = emptySet(),
    val pendingCreateChannelIds: Set<Int> = emptySet(),
    val canPadRecordings: Boolean = false,
    val canStopRecordings: Boolean = false,
) {
    /** True when the caller has no recordings in any section. */
    val isEmpty: Boolean
        get() = scheduled.isEmpty() && inProgress.isEmpty() && completed.isEmpty()
}

/** One-shot outcomes: the player needs [Ready], the screens need the rest for a message. */
sealed interface RecordingsEvent {
    data class Scheduled(
        val recording: RecordingDto,
        val notice: RecordingNotice? = recordingNoticeOf(recording),
    ) : RecordingsEvent

    data class ScheduleFailed(val reason: RecordingFailure) : RecordingsEvent

    data class Stopped(val recording: RecordingDto) : RecordingsEvent

    /** The recording was no longer running (`409 recording_not_active`); a refresh follows. */
    data class StopNotActive(val recordingId: String) : RecordingsEvent

    data class StopFailed(val recordingId: String) : RecordingsEvent

    data class Deleted(val recordingId: String) : RecordingsEvent

    data class DeleteFailed(val recordingId: String) : RecordingsEvent

    /** The signed playback URL is ready; the caller opens the player on it. */
    data class Ready(val recording: RecordingDto, val playback: RecordingPlayResponse) : RecordingsEvent

    data class PlayFailed(val recordingId: String) : RecordingsEvent
}

/**
 * Live-player record button state for a single channel at a given instant; [recordButtonStateFor]
 * decides which one applies.
 */
sealed interface RecordButtonState {
    data object Idle : RecordButtonState

    data class Scheduled(val recording: RecordingDto) : RecordButtonState

    data class Recording(val recording: RecordingDto) : RecordButtonState

    data object Busy : RecordButtonState
}

/**
 * Lists, schedules, stops, deletes and plays the caller's DVR recordings.
 *
 * A plain class over an injected [CoroutineScope] (the same pattern as the sports hub): the screen that
 * hosts it cancels nothing, and the scope lives as long as the app. Every call runs on [scope]; the
 * outcome lands in [state] or [events], so a test awaits the exact state instead of draining a scheduler.
 *
 * Sections: Scheduled (`scheduled`, earliest first), In progress (`in_progress`, earliest first) and
 * Completed (everything else, latest first). Series and recurring rules are not part of this surface.
 *
 * Recordings belong to the signed-in account, not to a profile. All that was read or started for one
 * account lives in a [Session]. It is dropped, and its calls cancelled, so that no late answer reaches
 * the next account:
 * - by the identity barrier's gate, *before* a sign-in, sign-out, server or account switch, or a profile
 *   loaned for a cast, takes effect,
 * - when Live TV is definitely not available, and
 * - when the active profile is blocked.
 *
 * A switch between profiles of one account keeps the session, but [state] stays empty until
 * [profileGate] allows the new profile. A lost connection does none of this.
 */
class RecordingsViewModel(
    private val source: RecordingsSource,
    private val scope: CoroutineScope,
    private val profileGate: LiveTvProfileGate,
    identityTransitions: IdentityTransitionBarrier,
    private val hiddenChannels: HiddenChannels? = null,
    private val dao: LiveCacheDao? = null,
    private val gatewayScopeProvider: (suspend () -> String)? = null,
    private val availabilityHolder: LiveTvAvailabilityHolder? = null,
) {
    /** One running call: a stop, delete or play of [recordingId], or a create on [channelId]. */
    private class Operation(
        val recordingId: String? = null,
        val channelId: Int? = null,
    ) {
        fun collidesWith(other: Operation): Boolean =
            recordingId == other.recordingId && channelId == other.channelId
    }

    /** What belongs to one account; guarded by [lock]. Every call made for it runs in [calls]. */
    private class Session(val calls: CoroutineScope) {
        var all: List<RecordingDto> = emptyList()
        var groupIds: Map<Int, Int> = emptyMap()
        val operations = mutableListOf<Operation>()
        var runningReads: Int = 0
        var wasRead: Boolean = false
        var hasLoadedList: Boolean = false
        var listFailed: Boolean = false
        var version: Long = 0L
        var latestReadVersion: Long = 0L
        var latestMutationVersion: Long = 0L

        fun markMutated() {
            latestMutationVersion = ++version
        }

        fun acceptList(answer: GatewayResult<RecordingsListResponse>) {
            if (answer is GatewayResult.Success) {
                all = answer.data.recordings
                hasLoadedList = true
                listFailed = false
            } else if (!hasLoadedList && all.isEmpty()) {
                listFailed = true
            }
        }
    }

    private val gatewayFeatures: StateFlow<Set<String>> =
        availabilityHolder?.features ?: EMPTY_FEATURES

    /** Guards [current] and what it holds, and writes to [_state] and [_events]. Never held while suspended. */
    private val lock = Any()
    private var identityEpoch: Long = 0L
    private var current: Session = newSession()

    private val _identityGeneration = MutableStateFlow(0L)

    /** Increments on every account, server, profile or availability transition that invalidates prior UI events. */
    val identityGeneration: StateFlow<Long> = _identityGeneration.asStateFlow()

    /** The channels in the list; their groups are looked up again when what is hidden changes. */
    private val listedChannelIds = MutableStateFlow<Set<Int>>(emptySet())

    /** Whether [publish] last found the profile allowed. */
    private val drawnAllowed = MutableStateFlow(false)

    private val _state = MutableStateFlow(
        RecordingsUiState(
            canPadRecordings = GatewayFeatureNames.DVR_PADDING in gatewayFeatures.value,
            canStopRecordings = GatewayFeatureNames.DVR_STOP in gatewayFeatures.value,
        ),
    )

    /** The sectioned list, busy markers, and DVR capability flags, as the screens draw them. */
    val state: StateFlow<RecordingsUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RecordingsEvent>(extraBufferCapacity = EVENT_BUFFER)

    /** One-shot outcomes. A collector must attach before the call it waits for. */
    val events: SharedFlow<RecordingsEvent> = _events.asSharedFlow()

    /** True while the active gateway advertises [GatewayFeatureNames.DVR_PADDING]. */
    val canPadRecordings: Flow<Boolean> =
        gatewayFeatures.map { GatewayFeatureNames.DVR_PADDING in it }.distinctUntilChanged()

    /** True while the active gateway advertises [GatewayFeatureNames.DVR_STOP]. */
    val canStopRecordings: Flow<Boolean> =
        gatewayFeatures.map { GatewayFeatureNames.DVR_STOP in it }.distinctUntilChanged()

    init {
        // The profile gate was built first, so its own part of the barrier's gate has run before this one.
        identityTransitions.installGate { transition ->
            when {
                !transition.affectsCurrentIdentity -> Unit
                transition.kind == IdentityTransitionKind.PROFILE_SWITCH -> {
                    synchronized(lock) {
                        bumpIdentityEpochLocked()
                        publish()
                    }
                }
                else -> {
                    val wasRead = dropSession()
                    // A loan can leave the Live TV screens up, and then nothing else reads the list again.
                    if (wasRead && transition.kind in PROFILE_LOANS) refresh()
                }
            }
        }
        scope.launch {
            profileGate.access.collect { access -> if (access == LiveTvProfileAccess.Blocked) dropSession() }
        }
        scope.launch {
            // Compared with what was drawn, not just collected: a switch that is allowed at once is no
            // change to a collector, though [publish] has already hidden the rows for it.
            while (true) {
                combine(profileGate.access, drawnAllowed) { access, drawn ->
                    (access == LiveTvProfileAccess.Allowed) != drawn
                }.first { outdated -> outdated }
                publish()
            }
        }
        if (availabilityHolder != null) {
            scope.launch {
                availabilityHolder.features.collect { features ->
                    synchronized(lock) {
                        _state.value = _state.value.copy(
                            canPadRecordings = GatewayFeatureNames.DVR_PADDING in features,
                            canStopRecordings = GatewayFeatureNames.DVR_STOP in features,
                        )
                    }
                }
            }
            scope.launch {
                availabilityHolder.availability.collect { availability ->
                    when (availability) {
                        LiveTvAvailability.NotEnabled, LiveTvAvailability.NoGateway -> dropSession()
                        // Unknown can also mean "being looked up again" within one session.
                        LiveTvAvailability.Unknown, is LiveTvAvailability.Enabled -> Unit
                    }
                }
            }
        }
        if (hiddenChannels != null) {
            scope.launch {
                combine(hiddenChannels.snapshot, listedChannelIds) { _, channelIds -> channelIds }
                    .collect { channelIds ->
                        tryLearnGroups(synchronized(lock) { current }, channelIds)
                        publish()
                    }
            }
        }
    }

    /**
     * Read-only flow of the live-player record button state for [channelId] and [programmeOnNow]
     * at [nowMs], updated whenever [state] changes.
     */
    fun recordButtonState(
        channelId: Int,
        programmeOnNow: GuideProgrammeDto?,
        nowMs: Long,
    ): Flow<RecordButtonState> =
        state
            .map { current -> recordButtonStateFor(current, channelId, programmeOnNow, nowMs) }
            .distinctUntilChanged()

    /**
     * Reactive flow of the live-player record button state driven by [channelId], [programmeOnNow]
     * and [nowMs] flows. Emits [RecordButtonState.Idle] when [channelId] is null.
     */
    fun recordButtonState(
        channelId: Flow<Int?>,
        programmeOnNow: Flow<GuideProgrammeDto?>,
        nowMs: Flow<Long>,
    ): Flow<RecordButtonState> =
        combine(state, channelId, programmeOnNow, nowMs) { current, id, programme, now ->
            if (id == null) {
                RecordButtonState.Idle
            } else {
                recordButtonStateFor(current, id, programme, now)
            }
        }.distinctUntilChanged()

    /**
     * Re-reads the caller's recordings and replaces the sections with the answer. Like every call here
     * it first waits for [profileGate]'s answer, and does not reach the gateway when that is no.
     */
    fun refresh() {
        val (session, readVersion) = synchronized(lock) { reserveReadLocked(current) }
        launchRead(session, readVersion)
    }

    private fun reserveReadLocked(session: Session): Pair<Session, Long> {
        session.wasRead = true
        session.runningReads++
        val readVersion = ++session.version
        session.latestReadVersion = readVersion
        publish()
        return session to readVersion
    }

    private fun launchRead(session: Session, readVersion: Long) {
        session.calls.launch {
            val answer = ask {
                source.list().also { read ->
                    if (read is GatewayResult.Success) {
                        learnGroups(session, read.data.recordings.map { it.channelId })
                    }
                }
            }
            var followUpReadVersion: Long? = null
            if (answer != null) {
                synchronized(lock) {
                    if (session !== current) return@launch
                    if (readVersion == session.version) {
                        session.acceptList(answer)
                    } else if (session.latestMutationVersion > session.latestReadVersion) {
                        followUpReadVersion = reserveReadLocked(session).second
                    }
                }
            }
            followUpReadVersion?.let { nextVersion -> launchRead(session, nextVersion) }
        }.invokeOnCompletion {
            synchronized(lock) {
                session.runningReads--
                publish()
            }
        }
    }

    /**
     * Schedules [request]; on success the recording joins its section at once.
     *
     * Guards against double presses: a second create for the same `channelId` while one is already
     * in flight is dropped silently.
     */
    fun schedule(request: CreateRecordingRequest) {
        operate(
            operation = Operation(channelId = request.channelId),
            call = { session ->
                source.create(request).also { answer ->
                    if (answer is GatewayResult.Success) tryLearnGroups(session, listOf(answer.data.channelId))
                }
            },
            finish = { answer ->
                if (answer is GatewayResult.Success) {
                    all = all.filterNot { it.id == answer.data.id } + answer.data
                    listFailed = false
                    markMutated()
                    RecordingsEvent.Scheduled(answer.data)
                } else {
                    RecordingsEvent.ScheduleFailed(failureFor(answer))
                }
            },
        )
    }

    /**
     * Stops the running recording [recordingId] and keeps what was captured.
     *
     * On success, replaces the row with the server's answer (typically moving it from In progress
     * to Completed). On `409 recording_not_active`, emits [RecordingsEvent.StopNotActive] and
     * refreshes the list so stale UI catches up with the server.
     *
     * One recording has at most one stop, delete or play running; a second one is dropped silently.
     */
    fun stop(recordingId: String) {
        operate(
            operation = Operation(recordingId = recordingId),
            call = { source.stop(recordingId) },
            finish = { answer ->
                when {
                    answer is GatewayResult.Success -> {
                        all = all.filterNot { it.id == recordingId || it.id == answer.data.id } + answer.data
                        listFailed = false
                        markMutated()
                        RecordingsEvent.Stopped(answer.data)
                    }

                    answer is GatewayResult.Problem && answer.code == GatewayProblemCodes.RECORDING_NOT_ACTIVE ->
                        RecordingsEvent.StopNotActive(recordingId)

                    else -> RecordingsEvent.StopFailed(recordingId)
                }
            },
        )
    }

    /** Deletes the recording [recordingId]; on success it leaves its section at once. Guarded like [stop]. */
    fun delete(recordingId: String) {
        operate(
            operation = Operation(recordingId = recordingId),
            call = { source.delete(recordingId) },
            finish = { answer ->
                if (answer is GatewayResult.Success) {
                    all = all.filterNot { it.id == recordingId }
                    markMutated()
                    RecordingsEvent.Deleted(recordingId)
                } else {
                    RecordingsEvent.DeleteFailed(recordingId)
                }
            },
        )
    }

    /**
     * Asks the gateway for a signed playback URL for [recordingId]; fails when the profile may not use
     * Live TV. Guarded like [stop].
     */
    fun play(recordingId: String) {
        operate(
            operation = Operation(recordingId = recordingId),
            call = { source.play(recordingId) },
            finish = { answer ->
                val recording = all.firstOrNull { it.id == recordingId }
                if (answer is GatewayResult.Success && recording != null && profileGate.isAllowedNow()) {
                    RecordingsEvent.Ready(recording, answer.data)
                } else {
                    RecordingsEvent.PlayFailed(recordingId)
                }
            },
        )
    }

    /**
     * Runs [call] as [operation], unless one it collides with is running. [finish] applies the answer
     * (null when the profile was refused) to the session and names the event to emit; it is skipped
     * when the session was dropped in the meantime.
     *
     * The busy mark is removed together with the answer. When there is none, the job's completion
     * handler removes it: that runs however the job ends, even if it never started.
     */
    private fun <T> operate(
        operation: Operation,
        call: suspend (Session) -> GatewayResult<T>,
        finish: Session.(GatewayResult<T>?) -> RecordingsEvent,
    ) {
        val (session, startEpoch) = synchronized(lock) {
            if (current.operations.any { it.collidesWith(operation) }) return
            current.also {
                it.operations += operation
                publish()
            } to identityEpoch
        }
        session.calls.launch {
            val answer = ask {
                if (synchronized(lock) { session !== current || startEpoch != identityEpoch }) {
                    null
                } else {
                    call(session)
                }
            }
            val event = synchronized(lock) {
                if (session !== current) return@launch
                session.operations -= operation
                val sameIdentity = startEpoch == identityEpoch
                val outcome = if (sameIdentity || answer != null) session.finish(answer) else null
                publish()
                if (sameIdentity && outcome != null) _events.tryEmit(outcome)
                outcome
            }
            if (event is RecordingsEvent.StopNotActive) refresh()
        }.invokeOnCompletion {
            synchronized(lock) {
                if (session.operations.remove(operation)) publish()
            }
        }
    }

    /** The answer of [call], or null when the profile is refused. An unexpected exception is a failed call. */
    private suspend fun <T> ask(call: suspend () -> GatewayResult<T>?): GatewayResult<T>? =
        try {
            if (profileGate.allows()) {
                // The wait may have outlasted the session; the call would then go out as the next account.
                currentCoroutineContext().ensureActive()
                call()
            } else {
                null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            GatewayResult.NetworkError(failure)
        }

    private fun newSession(): Session =
        Session(CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])))

    private fun bumpIdentityEpochLocked() {
        identityEpoch++
        _identityGeneration.value = identityEpoch
    }

    /** Forgets the current session and cancels its calls. True when its list was ever asked for. */
    private fun dropSession(): Boolean {
        val dropped = synchronized(lock) {
            bumpIdentityEpochLocked()
            current.also {
                current = newSession()
                publish()
            }
        }
        dropped.calls.cancel()
        return dropped.wasRead
    }

    /** Looks up the groups of [channelIds], which decide whether a recording is on a hidden channel. */
    private suspend fun learnGroups(
        session: Session,
        channelIds: Collection<Int>,
    ) {
        val hidden = hiddenChannels?.currentSnapshot() ?: return
        val learned = resolveGatewayGroupIds(
            channelIds = channelIds,
            hidden = hidden,
            dao = dao,
            gatewayScopeProvider = gatewayScopeProvider,
        )
        synchronized(lock) { session.groupIds += learned }
    }

    /** [learnGroups] where a failed lookup must not hide what the gateway did. The next read tries again. */
    private suspend fun tryLearnGroups(
        session: Session,
        channelIds: Collection<Int>,
    ) {
        try {
            learnGroups(session, channelIds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    /** Draws [state] from the current session; without rows or busy marks unless the profile is allowed. */
    private fun publish() {
        synchronized(lock) {
            val session = current
            val shown = profileGate.isAllowedNow()
            val hidden = hiddenChannels?.snapshot?.value
            val visible = when {
                !shown -> emptyList()
                hidden == null -> session.all
                else -> filterRecordings(session.all, hidden, session.groupIds)
            }
            val operations = if (shown) session.operations.toList() else emptyList()
            val previous = _state.value
            _state.value = sectionRecordings(visible).copy(
                loading = session.runningReads > 0,
                listFailed = shown && session.listFailed,
                pendingIds = operations.mapNotNull { it.recordingId }.toSet(),
                pendingCreateChannelIds = operations.mapNotNull { it.channelId }.toSet(),
                canPadRecordings = previous.canPadRecordings,
                canStopRecordings = previous.canStopRecordings,
            )
            drawnAllowed.value = shown
            listedChannelIds.value = session.all.map { it.channelId }.toSet()
        }
    }

    private fun failureFor(result: GatewayResult<*>?): RecordingFailure =
        when {
            result is GatewayResult.Problem && result.code == GatewayProblemCodes.RECORDING_LIMIT_REACHED ->
                RecordingFailure.LimitReached

            result is GatewayResult.Problem && result.code == GatewayProblemCodes.RECORDING_CONFLICT ->
                RecordingFailure.Conflict

            else -> RecordingFailure.Unavailable
        }

    private companion object {
        const val EVENT_BUFFER: Int = 16
        val EMPTY_FEATURES: StateFlow<Set<String>> = MutableStateFlow(emptySet())
        val PROFILE_LOANS: Set<IdentityTransitionKind> =
            setOf(IdentityTransitionKind.TEMPORARY_SCOPE_BEGIN, IdentityTransitionKind.TEMPORARY_SCOPE_END)
    }
}

/**
 * How far this device's clock and the gateway's may disagree when a recording's status is held against
 * the time. They differ by a few seconds; the rest covers a start or stop the list does not show yet.
 */
const val RECORDING_CLOCK_SLACK_MS: Long = 30_000L

/**
 * True when the gateway reports this recording as running and it has not ended by [nowMs]. A start that
 * still lies ahead only means this device's clock is behind.
 */
fun RecordingDto.isRunningAt(nowMs: Long): Boolean =
    status == STATUS_IN_PROGRESS && capturedEndMs()?.let { nowMs < it + RECORDING_CLOCK_SLACK_MS } == true

/**
 * True when this recording is listed as scheduled though its capture starts about [nowMs] or has
 * started, so it is or will be running in a moment, and the list is worth another read.
 */
fun RecordingDto.isDueAt(nowMs: Long): Boolean {
    if (status != STATUS_SCHEDULED) return false
    val startMs = capturedStartMs() ?: return false
    val endMs = capturedEndMs() ?: return false
    return startMs <= nowMs + RECORDING_CLOCK_SLACK_MS && nowMs < endMs
}

/**
 * The live player's Record button on [channelId] at [nowMs] on this device's clock: the first of these
 * that applies.
 *
 * 1. [RecordButtonState.Busy] while a create for [channelId] is in flight.
 * 2. [RecordButtonState.Recording] for a recording on [channelId] that [isRunningAt] [nowMs], even if its
 *    programme differs, as it does during late-end padding. Of several, the one of [programmeOnNow] comes
 *    first, then one that has not reached its end.
 * 3. [RecordButtonState.Scheduled] for the scheduled recording of [programmeOnNow], else for one on
 *    [channelId] that [isDueAt] [nowMs], which needs no programme. A later one does not count.
 * 4. [RecordButtonState.Idle].
 *
 * In place of 2 and 3 it is [RecordButtonState.Busy] while a stop, delete or play of that recording is in
 * flight.
 */
fun recordButtonStateFor(
    state: RecordingsUiState,
    channelId: Int,
    programmeOnNow: GuideProgrammeDto?,
    nowMs: Long,
): RecordButtonState {
    if (channelId in state.pendingCreateChannelIds) return RecordButtonState.Busy

    fun List<RecordingDto>.ofProgrammeOnNow(): RecordingDto? =
        programmeOnNow?.let { programme -> firstOrNull { it.matchesProgramme(channelId, programme) } }

    val running = state.inProgress.filter { it.channelId == channelId && it.isRunningAt(nowMs) }
    val active = running.ofProgrammeOnNow()
        ?: running.firstOrNull { recording -> recording.capturedEndMs()?.let { nowMs < it } == true }
        ?: running.firstOrNull()
    if (active != null) {
        return if (active.id in state.pendingIds) RecordButtonState.Busy else RecordButtonState.Recording(active)
    }

    val scheduled = state.scheduled.ofProgrammeOnNow()
        ?: state.scheduled.firstOrNull { it.channelId == channelId && it.isDueAt(nowMs) }
        ?: return RecordButtonState.Idle
    return if (scheduled.id in state.pendingIds) RecordButtonState.Busy else RecordButtonState.Scheduled(scheduled)
}

private fun RecordingDto.matchesProgramme(channelId: Int, programme: GuideProgrammeDto): Boolean {
    if (this.channelId != channelId) return false
    val progStart = parseGuideInstantMs(programme.start) ?: return false
    val progEnd = parseGuideInstantMs(programme.end) ?: return false
    val recStart = parseGuideInstantMs(start) ?: return false
    val recEnd = parseGuideInstantMs(end) ?: return false
    return (recStart == progStart && recEnd == progEnd) ||
        (recEnd == progEnd && recStart >= progStart && recStart < progEnd)
}

/**
 * Splits [recordings] into the screens' three sections. Pure, so the section rules are pinned by a test.
 *
 * `scheduled` and `in_progress` run earliest first, because the next thing to happen is what the viewer
 * looks for. Everything else (`completed`, `stopped`, `failed`) is Completed, latest first.
 */
internal fun sectionRecordings(recordings: List<RecordingDto>): RecordingsUiState {
    fun startMs(recording: RecordingDto): Long = parseGuideInstantMs(recording.start) ?: Long.MAX_VALUE

    val scheduled = recordings
        .filter { it.status == STATUS_SCHEDULED }
        .sortedBy(::startMs)
    val inProgress = recordings
        .filter { it.status == STATUS_IN_PROGRESS }
        .sortedBy(::startMs)
    val completed = recordings
        .filter { it.status != STATUS_SCHEDULED && it.status != STATUS_IN_PROGRESS }
        .sortedByDescending(::startMs)
    return RecordingsUiState(scheduled = scheduled, inProgress = inProgress, completed = completed)
}

private const val STATUS_SCHEDULED: String = "scheduled"
private const val STATUS_IN_PROGRESS: String = "in_progress"
