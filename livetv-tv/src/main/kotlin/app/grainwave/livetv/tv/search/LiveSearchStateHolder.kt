// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.search

import androidx.compose.runtime.Immutable
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.guide.parseGuideInstantMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Gateway search call: the trimmed query in, the gateway result out. Wired to `LiveTvApi.search` by `liveSearchModule`. */
typealias LiveSearchFn = suspend (query: String) -> GatewayResult<SearchResponse>

/** Quiet period after the last keystroke before the gateway is called. */
const val LIVE_SEARCH_DEBOUNCE_MS: Long = 300L

/** Result cap sent to `/search`. */
const val LIVE_SEARCH_LIMIT: Int = 25

/** What the search screen shows. [query] is the raw field text, so the field never lags the typist. */
@Immutable
data class LiveSearchUiState(
    val query: String = "",
    val status: LiveSearchStatus = LiveSearchStatus.Idle,
)

@Immutable
sealed interface LiveSearchStatus {
    /** Blank query: nothing searched. */
    data object Idle : LiveSearchStatus

    /** A query is waiting out the debounce window or in flight. */
    data object Searching : LiveSearchStatus

    data class Results(
        val channels: List<ChannelDto>,
        val programmes: List<SearchProgrammeHitDto>,
    ) : LiveSearchStatus

    /** The gateway answered with no channels and no programmes. */
    data object Empty : LiveSearchStatus

    /** The gateway call failed; [code] is the gateway problem code, or `network` for a transport error. */
    data class Error(val code: String) : LiveSearchStatus
}

/** What selecting a programme card does. */
enum class SearchProgrammeAction {
    /** Airing now: tune to it. */
    Watch,

    /** Starts later: request a reminder. */
    Reminder,

    /** Already ended, or its times do not parse: nothing to do. */
    Unavailable,
}

/** Classifies [programme] against [nowMs]. A programme that is airing exactly at its end is over. */
fun programmeActionFor(programme: GuideProgrammeDto, nowMs: Long): SearchProgrammeAction {
    val start = parseGuideInstantMs(programme.start) ?: return SearchProgrammeAction.Unavailable
    val end = parseGuideInstantMs(programme.end) ?: return SearchProgrammeAction.Unavailable
    return when {
        nowMs < start -> SearchProgrammeAction.Reminder
        nowMs < end -> SearchProgrammeAction.Watch
        else -> SearchProgrammeAction.Unavailable
    }
}

/**
 * Query state for the TV search screen. Each keystroke restarts a [debounceMs] delay on [scope];
 * only the last query inside a quiet window reaches [search]. A query that is superseded while in
 * flight is cancelled and its result is dropped.
 *
 * The scope and [clock] are injected so tests drive the window with virtual time.
 */
class LiveSearchStateHolder(
    private val search: LiveSearchFn,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val debounceMs: Long = LIVE_SEARCH_DEBOUNCE_MS,
) {
    private val _state = MutableStateFlow(LiveSearchUiState())
    val state: StateFlow<LiveSearchUiState> = _state.asStateFlow()

    private var pending: Job? = null

    fun onQueryChange(text: String) {
        pending?.cancel()
        pending = null
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            _state.value = LiveSearchUiState(query = text, status = LiveSearchStatus.Idle)
            return
        }
        _state.value = LiveSearchUiState(query = text, status = LiveSearchStatus.Searching)
        pending = scope.launch {
            delay(debounceMs)
            val result = search(trimmed)
            ensureActive()
            _state.value = LiveSearchUiState(query = text, status = result.toStatus())
        }
    }

    /** What selecting [hit] does, judged against the injected clock. */
    fun programmeAction(hit: SearchProgrammeHitDto): SearchProgrammeAction =
        programmeActionFor(hit.programme, clock())

    private fun GatewayResult<SearchResponse>.toStatus(): LiveSearchStatus = when (this) {
        is GatewayResult.Success ->
            if (data.channels.isEmpty() && data.programmes.isEmpty()) {
                LiveSearchStatus.Empty
            } else {
                LiveSearchStatus.Results(data.channels, data.programmes)
            }
        is GatewayResult.Problem -> LiveSearchStatus.Error(code)
        is GatewayResult.NetworkError -> LiveSearchStatus.Error(NETWORK_ERROR_CODE)
        GatewayResult.NotModified -> LiveSearchStatus.Error(UNEXPECTED_NOT_MODIFIED_CODE)
    }

    private companion object {
        const val NETWORK_ERROR_CODE = "network"

        // Search sends no If-None-Match, so a 304 means the gateway misbehaved; surface it as an error.
        const val UNEXPECTED_NOT_MODIFIED_CODE = "not_modified"
    }
}
