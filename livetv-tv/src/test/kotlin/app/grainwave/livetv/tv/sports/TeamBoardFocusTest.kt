// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.sports.SportsLeagueOption
import app.grainwave.livetv.sports.SportsTeamPage
import app.grainwave.livetv.sports.TeamBrowserUiState
import app.grainwave.livetv.sports.TeamPageLoadState
import app.grainwave.livetv.sports.TeamPageUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class TeamBoardFocusTest {
    @Test
    fun `focus goes to the neighbor of a game that ended`() {
        val before = page(games = listOf("1", "2", "3"))

        assertEquals(TeamBoardKeys.game("3"), target(TeamBoardKeys.game("2"), before, page(games = listOf("1", "3"))))
        assertEquals(TeamBoardKeys.game("2"), target(TeamBoardKeys.game("3"), before, page(games = listOf("1", "2"))))
        assertEquals(TeamBoardKeys.channel("a"), target(TeamBoardKeys.game("3"), before, page(games = emptyList())))
    }

    @Test
    fun `Reveal hands focus to the first game`() {
        val before = page(games = listOf("1", "2"))
        val now = page(games = listOf("1", "2"), revealed = setOf("1", "2"))

        assertEquals(TeamBoardKeys.game("1"), target(TeamBoardKeys.REVEAL, before, now))
    }

    @Test
    fun `another league keeps the position in the grid`() {
        val before = browser("nfl", listOf("1", "2", "3"))
        val now = browser("nba", listOf("2", "5"))

        assertEquals("team:nba:5", target("team:nfl:2", before, now))
        assertEquals(TeamBoardKeys.league("nba"), target(TeamBoardKeys.league("nba"), before, now))
    }

    @Test
    fun `a team that is gone on the way back falls back to its league's tab`() {
        assertEquals(TeamBoardKeys.league("nfl"), target("team:nfl:9", null, browser("nfl", listOf("1"))))
    }

    private fun target(
        wanted: String,
        before: TeamBoardLayout?,
        now: TeamBoardLayout,
    ): String = teamBoardFocusTarget(wanted, before, now)

    private fun browser(
        league: String,
        teamIds: List<String>,
    ): TeamBoardLayout =
        teamBrowserLayout(
            TeamBrowserUiState.Ready(
                leagues = listOf(SportsLeagueOption("nfl", "NFL"), SportsLeagueOption("nba", "NBA")),
                selectedLeague = league,
                teams = teamIds.map { SportsTeamDto(id = it, league = league, name = "Team $it") },
            ),
        )

    private fun page(
        games: List<String>,
        revealed: Set<String> = emptySet(),
    ): TeamBoardLayout =
        teamPageLayout(
            TeamPageUiState(
                load =
                    TeamPageLoadState.Ready(
                        SportsTeamPage(
                            team = SportsTeamDto(id = "2", league = "nfl", name = "Buffalo Bills"),
                            channels = listOf(TeamChannelDto(id = "a")),
                        ),
                    ),
                nextGames =
                    games.map {
                        ScheduleGameDto(
                            id = it,
                            league = "nfl",
                            title = "Game $it",
                            startUtc = "2026-12-05T18:00:00Z",
                            state = SportsContract.STATE_IN,
                        )
                    },
                hideScores = true,
            ),
            revealed,
        )
}
