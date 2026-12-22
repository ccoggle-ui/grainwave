// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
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
    fun `an untracked game that has started and is on now says on now without scores, clock or remind`() {
        val started =
            live.copy(
                state = SportsContract.STATE_UNKNOWN,
                onNow = true,
                startUtc = "2026-12-21T19:00:00Z",
                detail = "Q4 4:12",
            )
        val atBoundary = started.copy(state = "", startUtc = "2026-12-21T20:00:00Z")

        for (game in listOf(started, atBoundary)) {
            assertTrue(isSportsGameOnAir(game, NOW))
            assertTrue(isSportsGameInProgress(game, NOW))
            assertFalse(isSportsGameLive(game))
            assertFalse(canRemindSportsGame(game, NOW))
            assertNull(sportsLiveDetail(game, hideScores = false))
            assertNull(sportsShownScore(game, game.away, hideScores = false))

            for (hide in listOf(true, false)) {
                assertEquals("On now", sportsStatusLabel(game, hide, LABELS, start = "Mon 7:00 PM", onNow = "On now", nowMs = NOW))
                assertEquals("On now", sportsTileStatus(game, hide, LABELS, time = "7:00 PM", onNow = "On now", nowMs = NOW))
                assertEquals(
                    "NBA, Utah Jazz at Denver Nuggets, On now",
                    describeSportsGame(game, hide, LABELS, start = "Mon 7:00 PM", onNow = "On now", nowMs = NOW) { away, home ->
                        "$away at $home"
                    },
                )
            }
        }
    }

    @Test
    fun `an untracked game before start or off air still shows its start time and allows remind`() {
        val future =
            live.copy(
                state = SportsContract.STATE_UNKNOWN,
                onNow = true,
                startUtc = "2026-12-21T21:00:00Z",
                detail = null,
            )
        val offAir = future.copy(onNow = false, startUtc = "2026-12-21T19:00:00Z")
        val noStart = future.copy(startUtc = "")

        for (game in listOf(future, offAir, noStart)) {
            assertFalse(isSportsGameOnAir(game, NOW))
            assertFalse(isSportsGameInProgress(game, NOW))
            assertTrue(canRemindSportsGame(game, NOW))
            assertEquals("Mon 9:00 PM", sportsStatusLabel(game, hideScores = false, LABELS, start = "Mon 9:00 PM", onNow = "On now", nowMs = NOW))
            assertEquals("9:00 PM", sportsTileStatus(game, hideScores = false, LABELS, time = "9:00 PM", onNow = "On now", nowMs = NOW))
            assertEquals(
                "NBA, Utah Jazz at Denver Nuggets, Mon 9:00 PM",
                describeSportsGame(game, hideScores = false, LABELS, start = "Mon 9:00 PM", onNow = "On now", nowMs = NOW) { away, home ->
                    "$away at $home"
                },
            )
        }
    }

    @Test
    fun `pre and post games with onNow stay unchanged and tracked live games stay live`() {
        val preOnNow = live.copy(state = SportsContract.STATE_PRE, onNow = true, detail = null)
        val postOnNow = final.copy(onNow = true)

        assertFalse(isSportsGameOnAir(preOnNow, NOW))
        assertFalse(isSportsGameInProgress(preOnNow, NOW))
        assertTrue(canRemindSportsGame(preOnNow, NOW))
        assertEquals("Mon 7:00 PM", sportsStatusLabel(preOnNow, hideScores = false, LABELS, start = "Mon 7:00 PM", onNow = "On now", nowMs = NOW))
        assertEquals("7:00 PM", sportsTileStatus(preOnNow, hideScores = false, LABELS, time = "7:00 PM", onNow = "On now", nowMs = NOW))

        assertFalse(isSportsGameOnAir(postOnNow, NOW))
        assertFalse(isSportsGameInProgress(postOnNow, NOW))
        assertFalse(canRemindSportsGame(postOnNow, NOW))
        assertEquals("Final/OT", sportsStatusLabel(postOnNow, hideScores = false, LABELS, start = "Mon 7:00 PM", onNow = "On now", nowMs = NOW))
        assertEquals("Final/OT", sportsTileStatus(postOnNow, hideScores = false, LABELS, time = "7:00 PM", onNow = "On now", nowMs = NOW))

        assertTrue(isSportsGameLive(live))
        assertTrue(isSportsGameInProgress(live, NOW))
        assertFalse(isSportsGameOnAir(live, NOW))
        assertFalse(canRemindSportsGame(live, NOW))
    }

    @Test
    fun `the clock splits from the period`() {
        assertEquals(SportsClock("4:12", "4th"), splitSportsClock("4:12 - 4th"))
        assertEquals(SportsClock("4:12", "Q4"), splitSportsClock("Q4 4:12"))
        assertEquals(SportsClock(null, "Halftime"), splitSportsClock("Halftime"))
        assertEquals(SportsClock("0:08.4", null), splitSportsClock("0:08.4"))
    }

    @Test
    fun `the last minute's clock has no colon`() {
        assertEquals(SportsClock("0.1", "2nd"), splitSportsClock("0.1 - 2nd"))
        assertEquals(SportsClock("38.4", "Q4"), splitSportsClock("Q4 38.4"))
    }

    @Test
    fun `slab names take the same number of lines on both sides`() {
        assertEquals(SportsSlabNames("Patriots", "Chiefs", lines = 1), sportsSlabNames("Patriots", "Chiefs", lineLength = 14))
        assertEquals(
            SportsSlabNames("New England\nPatriots", "Kansas City\nChiefs", lines = 2),
            sportsSlabNames("New England Patriots", "Kansas City Chiefs", lineLength = 14),
        )
        assertEquals("a single word cannot break", 1, sportsSlabNames("Timberwolves", "Heat", lineLength = 10).lines)
    }

    @Test
    fun `a text shrinks to keep its lines, then wraps, and is cut only for a word too long`() {
        fun fit(
            line: Float,
            word: Float,
            lineScaleMin: Float = 1f,
        ) = sportsTextFit(line, word, maxWidth = 100f, lineScaleMin = lineScaleMin, scaleMin = 0.5f)

        assertEquals(SportsTextFit(1f, wraps = true), fit(line = 100f, word = 60f))
        assertEquals(SportsTextFit(1f, wraps = true), fit(line = 125f, word = 60f))
        assertEquals(SportsTextFit(0.8f, wraps = true), fit(line = 125f, word = 60f, lineScaleMin = 0.8f))
        assertEquals("not below the smallest scale", SportsTextFit(1f, wraps = true), fit(line = 250f, word = 60f, lineScaleMin = 0f))
        assertEquals(SportsTextFit(0.8f, wraps = true), fit(line = 400f, word = 125f))
        assertEquals(SportsTextFit(0.5f, wraps = false), fit(line = 400f, word = 250f))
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

    @Test
    fun `a dark logo is tried first and the size rule still picks what follows`() {
        assertEquals(listOf(DARK, SMALL), sportsLogoUrls(SMALL, LARGE, DARK, sizePx = 64f))
        assertEquals(listOf(DARK, LARGE), sportsLogoUrls(SMALL, LARGE, DARK, sizePx = 65f))
        assertEquals(listOf(SMALL), sportsLogoUrls(SMALL, null, logoDark = null, sizePx = 24f))
        assertEquals(emptyList<String>(), sportsLogoUrls(null, null, logoDark = " ", sizePx = 24f))
    }

    @Test
    fun `the ground behind a logo picks its version, and is neutral for a logo lost on its own colour`() {
        val espn = "https://a.espncdn.com/combiner/i?img=/i/teamlogos"

        fun urls(
            paint: SportsTeamPaint,
            sizePx: Float = 160f,
            dark: String = DARK,
        ) = sportsLogoUrls(SMALL, LARGE, dark, sizePx, paint.ground)

        val raptors = sportsTeamPaint("#D91244", "#000000", "$espn/nba/500/tor.png&w=64&h=64")
        assertEquals(raptors.slab, raptors.ground)
        assertEquals(listOf(DARK, LARGE), urls(raptors))

        val chiefs = sportsTeamPaint("#E31837", "#FFB612", "$espn/nfl/500/kc.png&w=64&h=64")
        assertEquals("a light slab keeps the usual logo", listOf(LARGE), urls(chiefs))

        val pirates = sportsTeamPaint("#000000", "#FDB827", "$espn/mlb/500/pit.png&w=64&h=64")
        assertEquals("the edge keeps the colour", sportsTeamPaint("#000000", "#FDB827").slab, pirates.slab)
        assertEquals(SportsBoardColors.CardRaised, pirates.ground)
        assertEquals(SportsBoardColors.Text, pirates.onGround)
        assertEquals(listOf(DARK, LARGE), urls(pirates))

        assertEquals(
            "a slot larger than the image asks for more pixels",
            "$espn/nba/500-dark/tor.png&w=320&h=320",
            urls(raptors, sizePx = 161f, dark = "$espn/nba/500-dark/tor.png&w=160&h=160").first(),
        )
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
        const val DARK = "https://example.test/500-dark/uta.png"
        val NOW: Long = requireNotNull(parseGuideInstantMs("2026-12-21T20:00:00Z"))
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
