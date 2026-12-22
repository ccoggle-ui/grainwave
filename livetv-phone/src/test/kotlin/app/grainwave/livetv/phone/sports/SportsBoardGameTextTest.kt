// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.SportsLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words and picks the board draws for a game, above all what hidden scores keep out of them. */
class SportsBoardGameTextTest {
    @Test
    fun `hidden scores leave no digit in the description or the status`() {
        for (game in listOf(live, final)) {
            val spoken = describe(game, hideScores = true)
            val status = sportsTileStatus(game, hideScores = true, labels = LABELS, time = null)

            assertFalse(spoken, (spoken + status).any(Char::isDigit))
            assertFalse("an overtime final gives a close game away", "OT" in spoken + status)
            assertNull(sportsLiveDetail(game, hideScores = true))
            assertFalse(isSportsTeamBehind(game, game.away, hideScores = true))
        }
        assertEquals("NBA, Utah Jazz at Denver Nuggets, Live", describe(live, hideScores = true))
    }

    @Test
    fun `shown scores are read with their teams`() {
        assertEquals("NBA, Utah Jazz 88, Denver Nuggets 91, LIVE - Q4 4:12", describe(live, hideScores = false))
        assertEquals("NBA, Utah Jazz 88, Denver Nuggets 91, Final/OT", describe(final, hideScores = false))
    }

    @Test
    fun `an event is described by its title`() {
        val race = live.copy(leagueName = "", league = "f1", title = "Abu Dhabi Grand Prix", away = null, home = null)

        assertEquals("F1, Abu Dhabi Grand Prix, Live", describe(race, hideScores = true))
    }

    @Test
    fun `the clock splits from the period`() {
        assertEquals(SportsClock("4:12", "4th"), splitSportsClock("4:12 - 4th"))
        assertEquals(SportsClock("4:12", "Q4"), splitSportsClock("Q4 4:12"))
        assertEquals(SportsClock(null, "Halftime"), splitSportsClock("Halftime"))
        assertEquals(SportsClock("0:08.4", null), splitSportsClock("0:08.4"))
    }

    @Test
    fun `the trailing side and the loser are dimmed, and a tie dims nobody`() {
        assertTrue(isSportsTeamBehind(live, live.away, hideScores = false))
        assertFalse(isSportsTeamBehind(live, live.home, hideScores = false))
        assertTrue(isSportsTeamBehind(final, final.away, hideScores = false))
        assertFalse(isSportsTeamBehind(final, final.home, hideScores = false))

        val tied = live.copy(away = live.away?.copy(score = "91"))
        assertFalse(isSportsTeamBehind(tied, tied.away, hideScores = false))
        assertFalse(isSportsTeamBehind(tied, tied.home, hideScores = false))
    }

    @Test
    fun `a logo above 64 px is the large one`() {
        assertEquals(LARGE, sportsLogoUrl(SMALL, LARGE, sizePx = 65f))
        assertEquals(SMALL, sportsLogoUrl(SMALL, LARGE, sizePx = 64f))
        assertEquals(SMALL, sportsLogoUrl(SMALL, null, sizePx = 200f))
        assertEquals(LARGE, sportsLogoUrl(" ", LARGE, sizePx = 24f))
        assertNull(sportsLogoUrl("file:///logo.png", null, sizePx = 24f))
    }

    private fun describe(
        game: ScheduleGameDto,
        hideScores: Boolean,
    ) = describeSportsGame(game, hideScores, LABELS, start = null) { away, home -> "$away at $home" }

    private val live =
        ScheduleGameDto(
            id = "g",
            league = "nba",
            leagueName = "NBA",
            title = "Jazz at Nuggets",
            away = ScheduleTeamDto(name = "Utah Jazz", abbr = "UTA", record = "14-13", score = "88"),
            home = ScheduleTeamDto(name = "Denver Nuggets", abbr = "DEN", record = "19-8", score = "91"),
            startUtc = "2026-12-21T19:00:00Z",
            state = SportsContract.STATE_IN,
            detail = "Q4 4:12",
        )

    private val final =
        live.copy(
            state = SportsContract.STATE_POST,
            detail = "Final/OT",
            away = live.away?.copy(winner = false),
            home = live.home?.copy(winner = true),
        )

    private companion object {
        const val SMALL = "https://example.test/50/uta.png"
        const val LARGE = "https://example.test/500/uta.png"
        val LABELS =
            SportsLabels(
                live = "LIVE",
                liveHidden = "Live",
                final = "Final",
                postponed = "Postponed",
                canceled = "Canceled",
                delayed = "Delayed",
                tbd = "TBD",
            )
    }
}
