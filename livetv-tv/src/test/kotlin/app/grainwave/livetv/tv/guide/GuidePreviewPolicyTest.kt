// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidePreviewPolicyTest {
    private val gib = 1024L * 1024L * 1024L

    private data class Case(
        val name: String,
        val totalMemBytes: Long,
        val dwellMs: Long,
        val channelAiring: Boolean,
        val expected: Boolean,
    )

    @Test
    fun truthTable() {
        val cases = listOf(
            Case("1.5 GiB low RAM, long dwell, airing", gib * 3 / 2, 900L, true, false),
            Case("4 GiB, dwell 500 ms, airing", 4 * gib, 500L, true, false),
            Case("4 GiB, dwell 900 ms, airing", 4 * gib, 900L, true, true),
            Case("4 GiB, dwell 900 ms, future programme", 4 * gib, 900L, false, false),
            Case("exactly 2 GiB, dwell 800 ms, airing", 2 * gib, 800L, true, true),
            Case("2 GiB minus one byte, dwell 800 ms, airing", 2 * gib - 1, 800L, true, false),
            Case("4 GiB, dwell 799 ms, airing", 4 * gib, 799L, true, false),
            Case("4 GiB, dwell 800 ms, not airing", 4 * gib, 800L, false, false),
        )
        for (case in cases) {
            assertEquals(
                case.name,
                case.expected,
                GuidePreviewPolicy.isEnabled(case.totalMemBytes, case.dwellMs, case.channelAiring),
            )
        }
    }

    @Test
    fun lowRamNeverPreviewsEvenAfterLongDwell() {
        assertFalse(GuidePreviewPolicy.isEnabled(totalMemBytes = gib, dwellMs = 60_000L, channelAiring = true))
    }

    @Test
    fun airingIsStartInclusiveAndEndExclusive() {
        val programme = GuideProgrammeDto(
            id = "p1",
            start = "2026-12-04T10:00:00Z",
            end = "2026-12-04T10:30:00Z",
            title = "Match",
        )
        val start = Instant.parse("2026-12-04T10:00:00Z").toEpochMilli()
        val end = Instant.parse("2026-12-04T10:30:00Z").toEpochMilli()
        assertTrue(GuidePreviewPolicy.isAiring(programme, start))
        assertTrue(GuidePreviewPolicy.isAiring(programme, end - 1))
        assertFalse(GuidePreviewPolicy.isAiring(programme, end))
        assertFalse(GuidePreviewPolicy.isAiring(programme, start - 1))
    }
}
