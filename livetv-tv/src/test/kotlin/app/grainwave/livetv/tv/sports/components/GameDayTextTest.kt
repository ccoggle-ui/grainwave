// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports.components

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDayTextTest {
    @Test
    fun `a live status splits into clock and period`() {
        assertEquals(GameDayLiveDetail(clock = "4:12", period = "4th"), gameDayLiveDetail("4:12 - 4th"))
        assertEquals(GameDayLiveDetail(clock = "08:45", period = "2nd"), gameDayLiveDetail("2nd 08:45"))
        assertEquals(GameDayLiveDetail(clock = null, period = "Halftime"), gameDayLiveDetail("Halftime"))
        assertEquals(GameDayLiveDetail(clock = null, period = "7:30 PM ET"), gameDayLiveDetail("7:30 PM ET"))
    }

    @Test
    fun `a live status that adds nothing is dropped`() {
        assertNull(gameDayLiveDetail(null))
        assertNull(gameDayLiveDetail(" "))
        assertNull(gameDayLiveDetail("Live"))
    }

    @Test
    fun `a league name shortens to a code`() {
        assertEquals("NBA", gameDayLeagueCode("nba", "NBA"))
        assertEquals("NCAAM", gameDayLeagueCode("mens-college-basketball", "Men's College Basketball"))
        assertEquals("EPL", gameDayLeagueCode("eng.1", "English Premier League"))
        assertEquals("F1", gameDayLeagueCode("f1", "Formula One"))
    }

    @Test
    fun `a start time names its day only when it is not today`() {
        assertEquals("8:00 PM", startLabel("2026-12-21T20:00:00Z"))
        assertEquals("Tue 7:00 PM", startLabel("2026-12-22T19:00:00Z"))
        assertEquals("Jan 4 7:00 PM", startLabel("2027-01-04T19:00:00Z"))
        assertNull(startLabel("soon"))
    }

    @Test
    fun `only a numeric score can trail`() {
        assertTrue(gameDayTrails("88", "91"))
        assertFalse(gameDayTrails("91", "88"))
        assertFalse(gameDayTrails("88", "88"))
        assertFalse(gameDayTrails(null, "91"))
        assertFalse(gameDayTrails("120/4", "91"))
    }

    @Test
    fun `an untracked event is on air only while its programme is`() {
        val event = ScheduleGameDto(id = "1", league = "f1", title = "Race", startUtc = "", state = SportsContract.STATE_UNKNOWN)

        assertEquals(GameDayPhase.UPCOMING, gameDayPhase(event))
        assertEquals(GameDayPhase.ON_AIR, gameDayPhase(event.copy(onNow = true)))
    }

    private fun startLabel(startUtc: String): String? =
        gameDayStartLabel(startUtc, LocalDate.of(2026, 12, 21), ZoneOffset.UTC, Locale.US)
            // Newer JDKs put a narrow no-break space before AM and PM.
            ?.replace('\u202F', ' ')
}
