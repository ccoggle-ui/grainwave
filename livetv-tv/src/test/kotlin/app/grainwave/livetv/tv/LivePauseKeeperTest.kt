// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftLostReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LivePauseKeeperTest {
    private val paused = LiveTimeshift.Paused(behindMs = 600_000L, limitMs = 1_800_000L)
    private val timeshift = MutableStateFlow<LiveTimeshift>(paused)
    private var ended = 0

    private fun TestScope.keeper() = LivePauseKeeper(backgroundScope) { ended++ }

    private fun LivePauseKeeper.stop(interactive: Boolean = true): Boolean =
        onHostStop(shown = timeshift.value, changes = timeshift, interactive = interactive)

    @Test
    fun aPauseOutlastsAScreensaverThatStartedBeforeTheStop() = runTest {
        val keeper = keeper()
        keeper.onDreamStarted()
        advanceTimeBy(3_000L)
        assertTrue(keeper.stop())

        advanceTimeBy(20 * 60_000L)
        assertEquals(0, ended)
        assertTrue(keeper.onHostStart())
        advanceTimeBy(60_000L)
        assertEquals(0, ended)
    }

    @Test
    fun aPauseOutlastsAScreensaverReportedAfterTheStop() = runTest {
        val keeper = keeper()
        assertTrue(keeper.stop())
        advanceTimeBy(LIVE_PAUSE_GRACE_MS - 1L)
        keeper.onDreamStarted()

        advanceTimeBy(20 * 60_000L)
        assertEquals(0, ended)
        assertTrue(keeper.onHostStart())
    }

    @Test
    fun homeWhilePausedEndsThePauseAfterTheGracePeriod() = runTest {
        val keeper = keeper()
        assertTrue(keeper.stop())

        advanceTimeBy(LIVE_PAUSE_GRACE_MS)
        assertEquals(0, ended)
        runCurrent()
        assertEquals(1, ended)
        assertFalse(keeper.onHostStart())
    }

    @Test
    fun comingBackWithinTheGracePeriodCancelsIt() = runTest {
        val keeper = keeper()
        keeper.stop()
        advanceTimeBy(LIVE_PAUSE_GRACE_MS - 1L)
        assertTrue(keeper.onHostStart())

        advanceTimeBy(60_000L)
        assertEquals(0, ended)
    }

    @Test
    fun anythingPlayingAtTheStopIsNotKeptEvenForAScreensaver() = runTest {
        val keeper = keeper()
        keeper.onDreamStarted()
        val notKept = listOf(
            LiveTimeshift.Live,
            LiveTimeshift.Unavailable,
            LiveTimeshift.BehindLive(behindMs = 5_000L, limitMs = 1_800_000L),
            LiveTimeshift.Switching(resumeRequested = true),
            LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED),
        )
        notKept.forEach { state ->
            timeshift.value = state
            assertFalse("$state", keeper.stop())
        }
        // The caller ends playback itself, so the keeper must not do it a second time.
        advanceTimeBy(60_000L)
        assertEquals(0, ended)
    }

    @Test
    fun aPauseStillBeingSetUpIsKept() = runTest {
        val keeper = keeper()
        keeper.onDreamStarted()
        timeshift.value = LiveTimeshift.Switching(resumeRequested = false)
        assertTrue(keeper.stop())
        runCurrent()

        timeshift.value = paused
        advanceTimeBy(60_000L)
        assertEquals(0, ended)
    }

    @Test
    fun sleepEndsThePauseAtOnce() = runTest {
        // Straight to sleep: the stop itself says so.
        assertFalse(keeper().stop(interactive = false))

        // Sleep after the screensaver, while the activity is already stopped.
        val keeper = keeper()
        keeper.onDreamStarted()
        keeper.stop()
        advanceTimeBy(20 * 60_000L)
        keeper.onScreenOff()
        assertEquals(1, ended)

        // The end of the screensaver may be reported after it, and must not end anything twice.
        keeper.onDreamStopped()
        advanceTimeBy(60_000L)
        assertEquals(1, ended)
    }

    @Test
    fun leavingTheScreensaverForAnotherAppEndsThePause() = runTest {
        val keeper = keeper()
        keeper.onDreamStarted()
        keeper.stop()
        advanceTimeBy(20 * 60_000L)

        keeper.onDreamStopped()
        advanceTimeBy(LIVE_PAUSE_GRACE_MS + 1L)
        assertEquals(1, ended)
    }

    @Test
    fun theScreensaverEndingJustBeforeTheActivityStartsKeepsThePause() = runTest {
        val keeper = keeper()
        keeper.onDreamStarted()
        keeper.stop()
        keeper.onDreamStopped()
        advanceTimeBy(LIVE_PAUSE_GRACE_MS - 1L)
        assertTrue(keeper.onHostStart())

        advanceTimeBy(60_000L)
        assertEquals(0, ended)
    }

    @Test
    fun aScreensaverWhoseEndWasNeverReportedDoesNotKeepTheNextPause() = runTest {
        val keeper = keeper()
        keeper.onDreamStarted()
        keeper.stop()
        keeper.onHostStart()

        assertTrue(keeper.stop())
        advanceTimeBy(LIVE_PAUSE_GRACE_MS + 1L)
        assertEquals(1, ended)
    }

    @Test
    fun aPauseThatStartsPlayingDuringTheScreensaverIsEnded() = runTest {
        val playing = listOf(
            LiveTimeshift.Live,
            LiveTimeshift.Unavailable,
            LiveTimeshift.BehindLive(behindMs = 5_000L, limitMs = 1_800_000L),
            LiveTimeshift.Switching(resumeRequested = true),
        )
        playing.forEachIndexed { index, state ->
            timeshift.value = paused
            val keeper = keeper()
            keeper.onDreamStarted()
            keeper.stop()
            runCurrent()
            timeshift.value = state
            runCurrent()
            assertEquals("$state", index + 1, ended)
            assertFalse(keeper.isKept)
        }
    }

    @Test
    fun aLostPauseStaysForItsMessageButStillEndsWhenTheViewerLeaves() = runTest {
        val keeper = keeper()
        keeper.onDreamStarted()
        keeper.stop()
        timeshift.value = LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED)
        advanceTimeBy(60_000L)
        assertEquals(0, ended)
        assertTrue(keeper.isKept)

        keeper.onDreamStopped()
        advanceTimeBy(LIVE_PAUSE_GRACE_MS + 1L)
        assertEquals(1, ended)
    }

    @Test
    fun cancelForgetsThePauseAndItsTimer() = runTest {
        val keeper = keeper()
        keeper.stop()
        keeper.cancel()
        timeshift.value = LiveTimeshift.Live
        advanceTimeBy(60_000L)
        assertEquals(0, ended)
        assertFalse(keeper.isKept)
    }
}
