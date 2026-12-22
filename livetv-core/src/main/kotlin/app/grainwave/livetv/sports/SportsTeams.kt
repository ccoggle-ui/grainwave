// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.SportsTeamPageResponse
import app.grainwave.livetv.api.SportsTeamsResponse
import app.grainwave.livetv.api.TeamChannelDto

/** One league of the team catalogue; [teams] is ordered by name. */
data class SportsTeamLeague(
    val id: String,
    val name: String,
    val teams: List<SportsTeamDto>,
)

/** One team with the channels that carry it and its games in the schedule window. */
data class SportsTeamPage(
    val team: SportsTeamDto,
    val channels: List<TeamChannelDto> = emptyList(),
    val games: List<ScheduleGameDto> = emptyList(),
)

/** The team catalogue the repository holds in memory. */
sealed interface SportsTeamsState {
    /** The catalogue has not answered yet. */
    data object Loading : SportsTeamsState

    /** The latest catalogue, priority leagues first; [error] is set when only its refresh failed. */
    data class Ready(
        val leagues: List<SportsTeamLeague>,
        val error: SportsError? = null,
    ) : SportsTeamsState

    /** The first load failed and there is nothing to fall back on. */
    data class Error(
        val error: SportsError,
    ) : SportsTeamsState

    /** The leagues when [Ready], or an empty list otherwise. */
    val leaguesOrEmpty: List<SportsTeamLeague>
        get() = (this as? Ready)?.leagues.orEmpty()
}

/** Load state of one team's page. */
sealed interface TeamPageLoadState {
    /** The page has not answered yet. */
    data object Loading : TeamPageLoadState

    /** The gateway does not serve team pages. */
    data object Unsupported : TeamPageLoadState

    /** The team; its channels and games may each be empty. */
    data class Ready(
        val page: SportsTeamPage,
    ) : TeamPageLoadState

    /** The page could not be loaded; [error] says why. */
    data class Error(
        val error: SportsError,
    ) : TeamPageLoadState
}

/** One-shot outcomes of a follow toggle on the team browser or a team page. */
sealed interface TeamFollowEvent {
    /** The follow write landed. */
    data class Updated(
        val league: String,
        val teamId: String,
        val following: Boolean,
    ) : TeamFollowEvent

    /** The follow write failed and the toggle was rolled back. */
    data class Failed(
        val league: String,
        val teamId: String,
    ) : TeamFollowEvent
}

/**
 * Maps the `/sports/teams` wrapper onto the leagues the screens draw. This and [toTeamPage] are the
 * only readers of the two wrapper types.
 *
 * A league without teams is dropped, and an id the gateway leaves out on one level is taken from the
 * other.
 */
internal fun SportsTeamsResponse.toTeamLeagues(): List<SportsTeamLeague> =
    leagues
        .mapNotNull { league ->
            val id =
                league.id.ifBlank { league.teams.firstOrNull { it.league.isNotBlank() }?.league }
                    ?: return@mapNotNull null
            val teams =
                league.teams
                    .filter { it.id.isNotBlank() }
                    .map { if (it.league.isBlank()) it.copy(league = id) else it }
                    .sortedWith(compareBy<SportsTeamDto> { it.name.lowercase() }.thenBy { it.id })
            if (teams.isEmpty()) return@mapNotNull null
            SportsTeamLeague(id = id, name = league.name.ifBlank { id.uppercase() }, teams = teams)
        }.sortedWith(compareBy<SportsTeamLeague> { SportsLeagues.rankOf(it.id) }.thenBy { it.name })

/** Maps the team page wrapper, taking [league] and [teamId] from the request when it omits them. */
internal fun SportsTeamPageResponse.toTeamPage(
    league: String,
    teamId: String,
): SportsTeamPage =
    SportsTeamPage(
        team = team.copy(id = team.id.ifBlank { teamId }, league = team.league.ifBlank { league }),
        channels = channels,
        games = games,
    )

/** The entry of [followed] that stands for this team, or null when it is not followed. */
internal fun SportsTeamDto.followIn(followed: List<FollowedTeam>): FollowedTeam? {
    val candidates = followed.filter { it.league.equals(league, ignoreCase = true) }
    if (candidates.isEmpty()) return null
    val side = ScheduleTeamDto(espnId = id, name = name, abbr = abbr)
    return candidates.firstOrNull { teamMatchesFollow(team = side, league = league, followed = listOf(it)) }
}
