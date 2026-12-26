// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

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
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.filterRecordings
import app.grainwave.livetv.hidden.resolveGatewayGroupIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
 * [pendingId] is the recording a stop, delete or play call is running for, so the row can show it
 * is busy; [pendingCreateChannelIds] tracks channels with an in-flight create call.
 */
data class RecordingsUiState(
    val loading: Boolean = false,
    val listFailed: Boolean = false,
    val scheduled: List<RecordingDto> = emptyList(),
    val inProgress: List<RecordingDto> = emptyList(),
    val completed: List<RecordingDto> = emptyList(),
    val pendingId: String? = null,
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
 * Live-player record button state for a single channel at a given instant.
 *
 * Precedence: [Busy] (create for the channel, or stop/delete for its matching recording, in
 * flight) > [Recording] (an `in_progress` recording on this channel covers `nowMs`, even if its
 * programme differs, including during its late-end padding) > [Scheduled] (this exact programme is
 * scheduled on this channel and not running yet) > [Idle].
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
 */
class RecordingsViewModel(
    private val source: RecordingsSource,
    private val scope: CoroutineScope,
    private val profileGate: LiveTvProfileGate,
    private val hiddenChannels: HiddenChannels? = null,
    private val dao: LiveCacheDao? = null,
    private val gatewayScopeProvider: (suspend () -> String)? = null,
    private val availabilityHolder: LiveTvAvailabilityHolder? = null,
) {
    private val gatewayFeatures: StateFlow<Set<String>> =
        availabilityHolder?.features ?: EMPTY_FEATURES

    private val stateLock = Mutex()
    private val createGuardLock = Any()
    private val inFlightCreateChannels = mutableSetOf<Int>()
    private val pendingRowIds = linkedSetOf<String>()
    private var all: List<RecordingDto> = emptyList()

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
        if (hiddenChannels != null) {
            scope.launch {
                hiddenChannels.snapshot.collect {
                    stateLock.withLock {
                        if (all.isNotEmpty()) publishLocked()
                    }
                }
            }
        }
        if (availabilityHolder != null) {
            scope.launch {
                availabilityHolder.features.collect {
                    stateLock.withLock { publishLocked() }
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

    /** Re-reads the caller's recordings and replaces the sections with the answer. */
    fun refresh() {
        scope.launch {
            _state.update { it.copy(loading = true) }
            when (val result = source.list()) {
                is GatewayResult.Success -> stateLock.withLock {
                    all = result.data.recordings
                    publishLocked(loading = false, listFailed = false)
                }

                else -> stateLock.withLock { publishLocked(loading = false, listFailed = true) }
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
        val acquired = synchronized(createGuardLock) {
            if (request.channelId in inFlightCreateChannels) {
                false
            } else {
                inFlightCreateChannels += request.channelId
                true
            }
        }
        if (!acquired) return
        val job = scope.launch {
            stateLock.withLock { publishLocked() }
            when (val result = source.create(request)) {
                is GatewayResult.Success -> {
                    synchronized(createGuardLock) { inFlightCreateChannels -= request.channelId }
                    stateLock.withLock {
                        all = all.filterNot { it.id == result.data.id } + result.data
                        publishLocked()
                    }
                    _events.tryEmit(RecordingsEvent.Scheduled(result.data))
                }

                else -> {
                    synchronized(createGuardLock) { inFlightCreateChannels -= request.channelId }
                    stateLock.withLock { publishLocked() }
                    _events.tryEmit(RecordingsEvent.ScheduleFailed(failureFor(result)))
                }
            }
        }
        job.invokeOnCompletion {
            synchronized(createGuardLock) { inFlightCreateChannels -= request.channelId }
        }
    }

    /**
     * Stops the running recording [recordingId] and keeps what was captured.
     *
     * On success, replaces the row with the server's answer (typically moving it from In progress
     * to Completed). On `409 recording_not_active`, emits [RecordingsEvent.StopNotActive] and
     * refreshes the list so stale UI catches up with the server.
     */
    fun stop(recordingId: String) {
        scope.launch {
            val acquired = stateLock.withLock {
                if (!pendingRowIds.add(recordingId)) {
                    false
                } else {
                    publishLocked()
                    true
                }
            }
            if (!acquired) return@launch
            val result = try {
                source.stop(recordingId)
            } catch (cancelled: CancellationException) {
                stateLock.withLock {
                    pendingRowIds -= recordingId
                    publishLocked()
                }
                throw cancelled
            }
            when (result) {
                is GatewayResult.Success -> {
                    val stopped = result.data
                    stateLock.withLock {
                        pendingRowIds -= recordingId
                        all = all.filterNot { it.id == recordingId || it.id == stopped.id } + stopped
                        publishLocked()
                    }
                    _events.tryEmit(RecordingsEvent.Stopped(stopped))
                }

                is GatewayResult.Problem -> {
                    stateLock.withLock {
                        pendingRowIds -= recordingId
                        publishLocked()
                    }
                    if (result.code == GatewayProblemCodes.RECORDING_NOT_ACTIVE) {
                        _events.tryEmit(RecordingsEvent.StopNotActive(recordingId))
                        refresh()
                    } else {
                        _events.tryEmit(RecordingsEvent.StopFailed(recordingId))
                    }
                }

                else -> {
                    stateLock.withLock {
                        pendingRowIds -= recordingId
                        publishLocked()
                    }
                    _events.tryEmit(RecordingsEvent.StopFailed(recordingId))
                }
            }
        }
    }

    /** Deletes the recording [recordingId]; on success it leaves its section at once. */
    fun delete(recordingId: String) {
        scope.launch {
            stateLock.withLock {
                pendingRowIds += recordingId
                publishLocked()
            }
            val result = try {
                source.delete(recordingId)
            } catch (cancelled: CancellationException) {
                stateLock.withLock {
                    pendingRowIds -= recordingId
                    publishLocked()
                }
                throw cancelled
            }
            when (result) {
                is GatewayResult.Success -> {
                    stateLock.withLock {
                        pendingRowIds -= recordingId
                        all = all.filterNot { it.id == recordingId }
                        publishLocked()
                    }
                    _events.tryEmit(RecordingsEvent.Deleted(recordingId))
                }

                else -> {
                    stateLock.withLock {
                        pendingRowIds -= recordingId
                        publishLocked()
                    }
                    _events.tryEmit(RecordingsEvent.DeleteFailed(recordingId))
                }
            }
        }
    }

    /** Asks the gateway for a signed playback URL for [recordingId]; fails when the profile may not use Live TV. */
    fun play(recordingId: String) {
        scope.launch {
            stateLock.withLock {
                pendingRowIds += recordingId
                publishLocked()
            }
            val result = try {
                if (profileGate.allows()) source.play(recordingId) else null
            } catch (cancelled: CancellationException) {
                stateLock.withLock {
                    pendingRowIds -= recordingId
                    publishLocked()
                }
                throw cancelled
            }
            val recording = stateLock.withLock {
                pendingRowIds -= recordingId
                publishLocked()
                all.firstOrNull { it.id == recordingId }
            }
            when {
                result is GatewayResult.Success && recording != null && profileGate.isAllowedNow() ->
                    _events.tryEmit(RecordingsEvent.Ready(recording, result.data))

                else -> _events.tryEmit(RecordingsEvent.PlayFailed(recordingId))
            }
        }
    }

    private suspend fun publishLocked(
        loading: Boolean = _state.value.loading,
        listFailed: Boolean = _state.value.listFailed,
    ) {
        val visible =
            if (hiddenChannels == null || all.isEmpty()) {
                all
            } else {
                val hidden = hiddenChannels.currentSnapshot()
                val groupIds = resolveGatewayGroupIds(
                    channelIds = all.map { it.channelId },
                    hidden = hidden,
                    dao = dao,
                    gatewayScopeProvider = gatewayScopeProvider,
                )
                filterRecordings(all, hidden, groupIds)
            }
        val features = gatewayFeatures.value
        val pendingChannels = synchronized(createGuardLock) { inFlightCreateChannels.toSet() }
        _state.value = sectionRecordings(visible).copy(
            loading = loading,
            listFailed = listFailed,
            pendingId = pendingRowIds.firstOrNull(),
            pendingCreateChannelIds = pendingChannels,
            canPadRecordings = GatewayFeatureNames.DVR_PADDING in features,
            canStopRecordings = GatewayFeatureNames.DVR_STOP in features,
        )
    }

    private fun failureFor(result: GatewayResult<*>): RecordingFailure =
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
    }
}

/**
 * Pure state machine for a live-player Record button on [channelId] at [nowMs].
 *
 * - Returns [RecordButtonState.Busy] while a create for [channelId] is in flight or while a
 *   stop/delete is in flight for the matching recording.
 * - Returns [RecordButtonState.Recording] when an `in_progress` recording on [channelId] covers
 *   [nowMs] (using `recordStart`/`recordEnd` when present, falling back to `start`/`end`), even if
 *   its programme differs — including during its late-end padding. When back-to-back recordings on
 *   the same channel overlap during padding, prefers the one matching [programmeOnNow].
 * - Returns [RecordButtonState.Scheduled] when a `scheduled` recording on [channelId] matches
 *   [programmeOnNow].
 * - Otherwise returns [RecordButtonState.Idle].
 */
fun recordButtonStateFor(
    state: RecordingsUiState,
    channelId: Int,
    programmeOnNow: GuideProgrammeDto?,
    nowMs: Long,
): RecordButtonState {
    if (channelId in state.pendingCreateChannelIds) return RecordButtonState.Busy

    val coveringInProgress = state.inProgress.filter { recording ->
        recording.channelId == channelId && recording.coversInstant(nowMs)
    }
    if (coveringInProgress.isNotEmpty()) {
        val active = programmeOnNow?.let { prog ->
            coveringInProgress.firstOrNull { it.matchesProgramme(channelId, prog) }
        } ?: coveringInProgress.first()
        return if (state.pendingId == active.id) {
            RecordButtonState.Busy
        } else {
            RecordButtonState.Recording(active)
        }
    }

    if (programmeOnNow != null) {
        val scheduled = state.scheduled.firstOrNull { it.matchesProgramme(channelId, programmeOnNow) }
        if (scheduled != null) {
            return if (state.pendingId == scheduled.id) {
                RecordButtonState.Busy
            } else {
                RecordButtonState.Scheduled(scheduled)
            }
        }
    }

    return RecordButtonState.Idle
}

private fun RecordingDto.coversInstant(nowMs: Long): Boolean {
    val startMs = capturedStartMs() ?: return false
    val endMs = capturedEndMs() ?: return false
    return startMs <= nowMs && nowMs < endMs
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
