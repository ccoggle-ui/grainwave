// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * UI state of a team page.
 *
 * A loaded team can have no [channels] and no [nextGames]; both are then empty while [load] is
 * [TeamPageLoadState.Ready].
 */
data class TeamPageUiState(
    val load: TeamPageLoadState = TeamPageLoadState.Loading,
    /** Whether the team draws as followed, pending toggles included. */
    val followed: Boolean = false,
    /** The team's live game and its upcoming ones, live first and then by start time. */
    val nextGames: List<ScheduleGameDto> = emptyList(),
    val hideScores: Boolean = true,
) {
    /** The team once the page has loaded. */
    val team: SportsTeamDto? get() = (load as? TeamPageLoadState.Ready)?.page?.team

    /** The visible channels that carry the team, in the gateway's own order. */
    val channels: List<TeamChannelDto> get() = (load as? TeamPageLoadState.Ready)?.page?.channels.orEmpty()
}

/**
 * One team page's state.
 *
 * A plain class, like [GameDetailViewModel]: the screen owns this instance and the [CoroutineScope]
 * it was built with. While the screen is visible the live scores are re-read every
 * [SPORTS_LIVE_POLL_INTERVAL_MS] and the page every [SPORTS_SCHEDULE_POLL_INTERVAL_MS].
 */
class TeamPageViewModel(
    val league: String,
    val teamId: String,
    private val repository: SportsSource,
    preferences: LiveTvPreferences,
    scope: CoroutineScope,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val vmJob = SupervisorJob(scope.coroutineContext[Job])
    private val vmScope = CoroutineScope(scope.coroutineContext + vmJob)

    private val follows = OptimisticFollows(repository = repository, scope = vmScope)
    private val load = MutableStateFlow<TeamPageLoadState>(TeamPageLoadState.Loading)

    private val _state = MutableStateFlow(TeamPageUiState(hideScores = preferences.current.hideSportsScores))

    /** The page's current UI state. */
    val state: StateFlow<TeamPageUiState> = _state.asStateFlow()

    /** One-shot follow outcomes. */
    val events: SharedFlow<TeamFollowEvent> = follows.events

    private var pollJob: Job? = null

    init {
        vmScope.launch {
            combine(load, preferences.hideSportsScores, follows.changes) { current, hideScores, _ ->
                val page = (current as? TeamPageLoadState.Ready)?.page
                TeamPageUiState(
                    load = current,
                    followed = page != null && follows.isFollowed(page.team),
                    nextGames = page?.let { liveAndUpcomingGames(it.games, clockMs()) }.orEmpty(),
                    hideScores = hideScores,
                )
            }.collect { uiState -> _state.value = uiState }
        }
    }

    /** Tracks whether the page is on screen; visible loads it and starts the poll, hidden cancels both. */
    fun setScreenVisible(visible: Boolean) {
        if (visible == (pollJob != null)) return
        pollJob?.cancel()
        pollJob =
            if (visible) {
                vmScope.launch {
                    repository.teamsSupported.collectLatest { supported ->
                        if (supported) pollWhileVisible() else load.value = TeamPageLoadState.Unsupported
                    }
                }
            } else {
                null
            }
    }

    /** Follows or unfollows the team; the state changes at once and changes back if the write fails. */
    fun toggleFollow() {
        _state.value.team?.let(follows::toggle)
    }

    /** Loads the page again after an error. */
    fun retry() {
        load.value = TeamPageLoadState.Loading
        vmScope.launch { loadPage() }
    }

    /** Cancels this screen's collectors, in-flight loads and poll. Safe to call twice. */
    fun close() {
        vmJob.cancel()
    }

    private suspend fun pollWhileVisible() {
        load.update { if (it is TeamPageLoadState.Ready) it else TeamPageLoadState.Loading }
        loadPage()
        repository.onScreenOpened()
        var sinceLoadMs = 0L
        while (true) {
            delay(SPORTS_LIVE_POLL_INTERVAL_MS)
            val live = repository.refreshLive()
            if (live is GatewayResult.Success) {
                load.update { current ->
                    if (current !is TeamPageLoadState.Ready) return@update current
                    current.copy(page = current.page.copy(games = current.page.games.withLiveStates(live.data.games)))
                }
            }
            sinceLoadMs += SPORTS_LIVE_POLL_INTERVAL_MS
            if (sinceLoadMs >= SPORTS_SCHEDULE_POLL_INTERVAL_MS) {
                sinceLoadMs = 0L
                loadPage()
            }
        }
    }

    /** Reads the page; a failed refresh keeps the page already shown. */
    private suspend fun loadPage() {
        val result = repository.teamPage(league = league, teamId = teamId)
        load.update { current ->
            if (result is TeamPageLoadState.Error && current is TeamPageLoadState.Ready) current else result
        }
    }
}
