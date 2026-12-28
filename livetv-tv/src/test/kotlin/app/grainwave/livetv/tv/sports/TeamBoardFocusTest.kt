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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun `duplicate channel and next-game ids get unique layout keys`() {
        val layout = page(games = listOf("1", "1", "2"), channels = listOf("a", "a"))

        assertEquals(layout.focusable.size, layout.focusable.distinct().size)
        assertEquals(layout.items.size, layout.items.distinct().size)
        assertEquals(listOf("channel:a", "channel:a#2"), layout.focusable.filter { it.startsWith("channel:") })
        assertEquals(listOf("game:1", "game:1#2", "game:2"), layout.focusable.filter { it.startsWith("game:") })
        assertTrue(layout.itemIndex("channel:a") >= 0)
        assertTrue(layout.itemIndex("channel:a#2") > layout.itemIndex("channel:a"))
        assertTrue(layout.itemIndex("game:1#2") > layout.itemIndex("game:1"))
        assertEquals("channel:a#2", target("channel:a#2", null, layout))
        assertEquals("channel:a", target("channel:a#2", layout, page(games = listOf("1"), channels = listOf("a"))))
    }

    @Test
    fun `remembered place settles only once its content finished loading or it is present`() {
        val loading = teamPageLayout(TeamPageUiState(load = TeamPageLoadState.Loading), emptySet())
        val error =
            teamPageLayout(
                TeamPageUiState(load = TeamPageLoadState.Error(app.grainwave.livetv.sports.SportsError.Unavailable())),
                emptySet(),
            )
        assertFalse(shouldSettleTeamBoardPlace("channel:a", loading))
        assertFalse(shouldSettleTeamBoardPlace("channel:a", error))

        val partial =
            TeamBoardLayout(
                focusable = listOf("channel:a"),
                items = listOf("channel:a"),
                initial = "channel:a",
                loadingKeyPrefixes = setOf("info:odds"),
            )
        assertFalse(shouldSettleTeamBoardPlace("info:odds", partial))
        assertTrue(shouldSettleTeamBoardPlace("channel:a", partial))
        assertTrue(shouldSettleTeamBoardPlace("info:injury-0-0", partial))

        val finishedMissing = partial.copy(loadingKeyPrefixes = emptySet())
        assertTrue(shouldSettleTeamBoardPlace("info:odds", finishedMissing))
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
        channels: List<String> = listOf("a"),
    ): TeamBoardLayout =
        teamPageLayout(
            TeamPageUiState(
                load =
                    TeamPageLoadState.Ready(
                        SportsTeamPage(
                            team = SportsTeamDto(id = "2", league = "nfl", name = "Buffalo Bills"),
                            channels = channels.map { TeamChannelDto(id = it) },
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
