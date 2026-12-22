// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.SportsTeamDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** UI state of the team browser. */
sealed interface TeamBrowserUiState {
    /** The catalogue has not answered yet. */
    data object Loading : TeamBrowserUiState

    /** The gateway does not serve a team catalogue. */
    data object Unsupported : TeamBrowserUiState

    /** The catalogue could not be loaded; [error] says why. */
    data class Error(
        val error: SportsError,
    ) : TeamBrowserUiState

    /** The catalogue answered without a single team. */
    data object Empty : TeamBrowserUiState

    /**
     * The leagues and the team grid of [selectedLeague].
     *
     * [SportsTeamDto.followed] of each team is what to draw: it already carries pending toggles.
     * [error] is set when a refresh failed and the last good catalogue is still shown.
     */
    data class Ready(
        val leagues: List<SportsLeagueOption>,
        val selectedLeague: String,
        val teams: List<SportsTeamDto>,
        val error: SportsError? = null,
    ) : TeamBrowserUiState
}

/**
 * The team browser's state: leagues, the selected league's teams and their follow toggles.
 *
 * A plain class, like [SportsHubViewModel]: the screen owns this instance and the [CoroutineScope]
 * it was built with. The catalogue and the follows are read each time the screen becomes visible.
 */
class TeamBrowserViewModel(
    private val repository: SportsSource,
    scope: CoroutineScope,
) {
    private val vmJob = SupervisorJob(scope.coroutineContext[Job])
    private val vmScope = CoroutineScope(scope.coroutineContext + vmJob)

    private val follows = OptimisticFollows(repository = repository, scope = vmScope)
    private val selectedLeague = MutableStateFlow<String?>(null)

    private val _state = MutableStateFlow<TeamBrowserUiState>(TeamBrowserUiState.Loading)

    /** The browser's current UI state. */
    val state: StateFlow<TeamBrowserUiState> = _state.asStateFlow()

    /** One-shot follow outcomes. */
    val events: SharedFlow<TeamFollowEvent> = follows.events

    private var loadJob: Job? = null

    init {
        vmScope.launch {
            combine(
                repository.teamsSupported,
                repository.teamsState,
                selectedLeague,
                follows.changes,
            ) { supported, teams, selected, _ ->
                if (supported) buildUiState(teams, selected) else TeamBrowserUiState.Unsupported
            }.collect { uiState -> _state.value = uiState }
        }
    }

    /** Tracks whether the browser is on screen; visible revalidates the catalogue and the follows. */
    fun setScreenVisible(visible: Boolean) {
        if (visible == (loadJob != null)) return
        loadJob?.cancel()
        loadJob =
            if (visible) {
                vmScope.launch {
                    repository.teamsSupported.collectLatest { supported ->
                        if (supported) {
                            repository.refreshTeams()
                            repository.onScreenOpened()
                        }
                    }
                }
            } else {
                null
            }
    }

    /** Shows the teams of [leagueId]. */
    fun selectLeague(leagueId: String) {
        selectedLeague.value = leagueId
    }

    /** Follows or unfollows [team]; the grid changes at once and changes back if the write fails. */
    fun toggleFollow(team: SportsTeamDto) {
        follows.toggle(team)
    }

    /** Loads the catalogue again after an error. */
    fun retry() {
        vmScope.launch { repository.refreshTeams(force = true) }
    }

    /** Cancels this screen's collectors and in-flight loads. Safe to call twice. */
    fun close() {
        vmJob.cancel()
    }

    private fun buildUiState(
        teams: SportsTeamsState,
        selected: String?,
    ): TeamBrowserUiState =
        when (teams) {
            SportsTeamsState.Loading -> TeamBrowserUiState.Loading
            is SportsTeamsState.Error -> TeamBrowserUiState.Error(teams.error)
            is SportsTeamsState.Ready -> {
                val league = teams.leagues.firstOrNull { it.id == selected } ?: teams.leagues.firstOrNull()
                if (league == null) {
                    TeamBrowserUiState.Empty
                } else {
                    TeamBrowserUiState.Ready(
                        leagues = teams.leagues.map { SportsLeagueOption(id = it.id, name = it.name) },
                        selectedLeague = league.id,
                        teams = league.teams.map { it.copy(followed = follows.isFollowed(it)) },
                        error = teams.error,
                    )
                }
            }
        }
}
