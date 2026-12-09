// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.osd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniGuideIdleTimerTest {
    private var nowMs = 1_000L
    private val timer = MiniGuideIdleTimer(timeoutMs = 8_000L, clockMs = { nowMs })

    @Test
    fun remainingCountsDownFromTheTimeout() {
        assertEquals(8_000L, timer.remainingMs())
        nowMs += 3_000L
        assertEquals(5_000L, timer.remainingMs())
        assertFalse(timer.isExpired())
    }

    @Test
    fun expiresAtTheTimeoutAndStaysExpired() {
        nowMs += 8_000L
        assertEquals(0L, timer.remainingMs())
        assertTrue(timer.isExpired())
        nowMs += 1_000L
        assertTrue(timer.isExpired())
    }

    @Test
    fun activityRestartsTheWindow() {
        nowMs += 7_000L
        timer.onActivity()
        nowMs += 7_000L
        assertFalse(timer.isExpired())
        assertEquals(1_000L, timer.remainingMs())
    }

    @Test
    fun remainingNeverGoesNegative() {
        nowMs += 60_000L
        assertEquals(0L, timer.remainingMs())
    }

    @Test
    fun defaultTimeoutIsEightSeconds() {
        val defaultTimer = MiniGuideIdleTimer(clockMs = { nowMs })
        assertEquals(MINI_GUIDE_IDLE_TIMEOUT_MS, defaultTimer.remainingMs())
        assertEquals(8_000L, MINI_GUIDE_IDLE_TIMEOUT_MS)
    }
}
