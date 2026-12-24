// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.filterRecordings
import app.grainwave.livetv.hidden.resolveGatewayGroupIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * [pendingId] is the recording a delete or play call is running for, so the row can show it is busy.
 */
data class RecordingsUiState(
    val loading: Boolean = false,
    val listFailed: Boolean = false,
    val scheduled: List<RecordingDto> = emptyList(),
    val inProgress: List<RecordingDto> = emptyList(),
    val completed: List<RecordingDto> = emptyList(),
    val pendingId: String? = null,
) {
    /** True when the caller has no recordings in any section. */
    val isEmpty: Boolean
        get() = scheduled.isEmpty() && inProgress.isEmpty() && completed.isEmpty()
}

/** One-shot outcomes: the player needs [Ready], the screens need the rest for a message. */
sealed interface RecordingsEvent {
    data class Scheduled(val recording: RecordingDto) : RecordingsEvent

    data class ScheduleFailed(val reason: RecordingFailure) : RecordingsEvent

    data class Deleted(val recordingId: String) : RecordingsEvent

    data class DeleteFailed(val recordingId: String) : RecordingsEvent

    /** The signed playback URL is ready; the caller opens the player on it. */
    data class Ready(val recording: RecordingDto, val playback: RecordingPlayResponse) : RecordingsEvent

    data class PlayFailed(val recordingId: String) : RecordingsEvent
}

/**
 * Lists, schedules, deletes and plays the caller's DVR recordings.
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
) {
    private val stateLock = Mutex()
    private var all: List<RecordingDto> = emptyList()

    private val _state = MutableStateFlow(RecordingsUiState())

    /** The sectioned list and the busy row, as the screens draw them. */
    val state: StateFlow<RecordingsUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RecordingsEvent>(extraBufferCapacity = EVENT_BUFFER)

    /** One-shot outcomes. A collector must attach before the call it waits for. */
    val events: SharedFlow<RecordingsEvent> = _events.asSharedFlow()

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
    }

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

    /** Schedules [request]; on success the recording joins its section at once. */
    fun schedule(request: CreateRecordingRequest) {
        scope.launch {
            when (val result = source.create(request)) {
                is GatewayResult.Success -> {
                    stateLock.withLock {
                        all = all.filterNot { it.id == result.data.id } + result.data
                        publishLocked()
                    }
                    _events.tryEmit(RecordingsEvent.Scheduled(result.data))
                }

                else -> _events.tryEmit(RecordingsEvent.ScheduleFailed(failureFor(result)))
            }
        }
    }

    /** Deletes the recording [recordingId]; on success it leaves its section at once. */
    fun delete(recordingId: String) {
        scope.launch {
            stateLock.withLock { publishLocked(pendingId = recordingId) }
            when (source.delete(recordingId)) {
                is GatewayResult.Success -> {
                    stateLock.withLock {
                        all = all.filterNot { it.id == recordingId }
                        publishLocked(pendingId = null)
                    }
                    _events.tryEmit(RecordingsEvent.Deleted(recordingId))
                }

                else -> {
                    stateLock.withLock { publishLocked(pendingId = null) }
                    _events.tryEmit(RecordingsEvent.DeleteFailed(recordingId))
                }
            }
        }
    }

    /** Asks the gateway for a signed playback URL for [recordingId]; fails when the profile may not use Live TV. */
    fun play(recordingId: String) {
        scope.launch {
            stateLock.withLock { publishLocked(pendingId = recordingId) }
            val result = if (profileGate.allows()) source.play(recordingId) else null
            val recording = stateLock.withLock {
                publishLocked(pendingId = null)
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
        pendingId: String? = _state.value.pendingId,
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
        _state.value = sectionRecordings(visible).copy(
            loading = loading,
            listFailed = listFailed,
            pendingId = pendingId,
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
    }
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
