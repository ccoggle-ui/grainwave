// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.api.GuideProgrammeDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBannerModelTest {
    @Test
    fun aZapShowsTheBannerAndTheTimerForTheSameShowHidesIt() {
        val shown = LiveBannerVisibility().shown()
        assertTrue(shown.visible)
        assertFalse(shown.expired(shown.sequence).visible)
    }

    @Test
    fun aStaleTimerCannotHideTheBannerOfANewerZap() {
        val firstZap = LiveBannerVisibility().shown()
        val secondZap = firstZap.shown()
        val afterStaleTimer = secondZap.expired(firstZap.sequence)
        assertTrue(afterStaleTimer.visible)
    }

    @Test
    fun timeoutIsFourSeconds() {
        assertEquals(4_000L, LIVE_BANNER_TIMEOUT_MS)
    }

    @Test
    fun nowAndNextAreChosenByTheClock() {
        val programmes = listOf(
            programme("a", "2026-12-04T10:00:00Z", "2026-12-04T10:30:00Z", "Morning"),
            programme("b", "2026-12-04T10:30:00Z", "2026-12-04T11:00:00Z", "Midday"),
            programme("c", "2026-12-04T11:00:00Z", "2026-12-04T12:00:00Z", "Afternoon"),
        )
        val nowMs = millis("2026-12-04T10:45:00Z")
        val nowNext = liveNowNext(programmes, nowMs)

        assertEquals("Midday", nowNext.now?.title)
        assertEquals("Afternoon", nowNext.next?.title)
        assertEquals(0.5f, nowNext.now!!.progressAt(nowMs), 0.0001f)
    }

    @Test
    fun badTimesAreSkippedAndAnEmptyGuideGivesNothing() {
        val programmes = listOf(
            programme("x", "not a time", "2026-12-04T10:30:00Z", "Broken"),
            programme("y", "2026-12-04T10:30:00Z", "2026-12-04T10:00:00Z", "Backwards"),
        )
        val nowNext = liveNowNext(programmes, millis("2026-12-04T10:15:00Z"))

        assertNull(nowNext.now)
        assertNull(nowNext.next)
    }

    @Test
    fun programmeHistoryKeepsRecentEndedProgrammesAcrossGuideWindowsAndPrunesOlderThanTwoHours() {
        val initial = mergeProgrammeHistory(
            previous = emptyList(),
            incoming = listOf(
                programme("a", "2026-12-04T08:00:00Z", "2026-12-04T09:00:00Z", "Early"),
                programme("b", "2026-12-04T09:00:00Z", "2026-12-04T10:30:00Z", "Morning"),
                programme("c", "2026-12-04T10:30:00Z", "2026-12-04T11:30:00Z", "Midday"),
            ),
            nowMs = millis("2026-12-04T10:45:00Z"),
        )
        // Guide advances past 11:30, dropping Early and Morning; at 11:45 Early ended >2h ago, Morning <2h ago.
        val afterWindowRoll = mergeProgrammeHistory(
            previous = initial,
            incoming = listOf(
                programme("c", "2026-12-04T10:30:00Z", "2026-12-04T11:30:00Z", "Midday Updated"),
                programme("d", "2026-12-04T11:30:00Z", "2026-12-04T12:30:00Z", "Afternoon"),
            ),
            nowMs = millis("2026-12-04T11:45:00Z"),
        )

        assertEquals(listOf("Morning", "Midday Updated", "Afternoon"), afterWindowRoll.map { it.title })
        assertEquals("Morning", liveProgrammeTitleAt(afterWindowRoll, millis("2026-12-04T10:00:00Z")))
        assertNull(liveProgrammeTitleAt(afterWindowRoll, millis("2026-12-04T08:30:00Z")))

        // Empty refresh keeps programmes within the last 2 hours and prunes older ones.
        val afterEmptyRefresh = mergeProgrammeHistory(
            previous = afterWindowRoll,
            incoming = emptyList(),
            nowMs = millis("2026-12-04T12:45:00Z"),
        )
        assertEquals(listOf("Midday Updated", "Afternoon"), afterEmptyRefresh.map { it.title })
    }

    private fun programme(
        id: String,
        start: String,
        end: String,
        title: String,
    ) = GuideProgrammeDto(id = id, start = start, end = end, title = title)

    private fun millis(iso: String): Long = requireNotNull(app.grainwave.livetv.guide.parseGuideInstantMs(iso))
}
