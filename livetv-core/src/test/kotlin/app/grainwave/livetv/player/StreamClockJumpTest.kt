// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamClockJumpTest {
    private val jump = StreamClockJump()

    /** How early the frame at [frameMs] is, by the position it is timed with. */
    private fun early(
        frameMs: Long,
        positionMs: Long,
        nowMs: Long,
    ): Long = frameMs - jump.positionFor(frameMs * 1_000L, positionMs * 1_000L, nowMs) / 1_000L

    @Test
    fun `without a jump every frame keeps the player's own position`() {
        for (i in 0L..500L) assertEquals(100L, early(i * 40L + 100L, i * 40L, i * 40L))
        // Frames thrown away after a hiccup, or a jump forward, are Media3's business.
        assertEquals(-900L, early(20_100L, 21_000L, 21_000L))
        assertEquals(9_000L, early(30_010L, 21_010L, 21_010L))
    }

    @Test
    fun `frames from before the jump play on when the sound jumps back first`() {
        assertEquals(400L, early(24_600L, 24_200L, 0L))
        // The position jumps back 12 s; the old frames stay due, instead of 12 s early.
        assertEquals(390L, early(24_600L, 12_210L, 10L), 10L)
        assertEquals(190L, early(24_640L, 12_450L, 250L), 10L)
        // The first repeated frame is timed with the real position again.
        assertEquals(190L, early(12_650L, 12_460L, 260L))
        assertEquals(200L, early(12_690L, 12_490L, 290L))
    }

    @Test
    fun `repeated frames play on when the video jumps back first`() {
        assertEquals(20L, early(24_640L, 24_620L, 0L))
        assertEquals(30L, early(12_650L, 24_620L, 10L), 20L)
        assertEquals(30L, early(12_690L, 24_660L, 50L), 20L)
        assertEquals(30L, early(12_730L, 12_700L, 90L))
    }

    @Test
    fun `a second jump works like the first`() {
        early(24_600L, 24_200L, 0L)
        early(24_600L, 12_200L, 10L)
        early(12_650L, 12_250L, 60L)
        assertEquals(400L, early(20_000L, 19_600L, 7_410L))
        assertEquals(400L, early(20_000L, 9_600L, 7_420L), 10L)
        assertEquals(400L, early(10_010L, 9_610L, 7_430L))
    }

    @Test
    fun `a jump that only the sound makes is given up, and a seek forgets it`() {
        early(24_600L, 24_200L, 0L)
        assertEquals(400L, early(24_600L, 12_200L, 10L), 10L)
        assertEquals(12_400L, early(29_610L, 17_210L, 10L + StreamClockJump.GIVE_UP_AFTER_MS))

        early(29_610L, 5_000L, 6_000L)
        jump.reset()
        assertEquals(100L, early(3_100L, 3_000L, 6_010L))
    }

    private fun assertEquals(
        expected: Long,
        actual: Long,
        within: Long,
    ) = assertEquals(expected.toDouble(), actual.toDouble(), within.toDouble())
}
