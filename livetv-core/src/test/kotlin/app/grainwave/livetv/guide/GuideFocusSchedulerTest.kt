// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.guide

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The scheduler is what keeps D-pad scrolling cheap: only a focus that stops for the debounce is
 * fetched. Virtual time drives the debounce, so nothing here sleeps.
 */
class GuideFocusSchedulerTest {
    @Test
    fun `only the focus that settles is acted on`() = runTest {
        val settled = mutableListOf<GuideFocus>()
        val scheduler =
            GuideFocusScheduler(scope = backgroundScope, debounceMs = DEBOUNCE_MS) { settled.add(it) }
        runCurrent()

        scheduler.onFocus(GuideFocus(row = 0, column = 0))
        advanceTimeBy(50L)
        scheduler.onFocus(GuideFocus(row = 1, column = 0))
        advanceTimeBy(50L)
        scheduler.onFocus(GuideFocus(row = 2, column = 0))
        runCurrent()
        assertTrue("no fetch while the focus is still moving", settled.isEmpty())

        advanceTimeBy(DEBOUNCE_MS + 50L)
        runCurrent()

        assertEquals(listOf(GuideFocus(row = 2, column = 0)), settled)
        scheduler.cancel()
    }

    @Test
    fun `a repeated focus does not fetch twice`() = runTest {
        val settled = mutableListOf<GuideFocus>()
        val scheduler =
            GuideFocusScheduler(scope = backgroundScope, debounceMs = DEBOUNCE_MS) { settled.add(it) }
        runCurrent()

        scheduler.onFocus(GuideFocus(row = 3, column = 1))
        advanceTimeBy(DEBOUNCE_MS + 50L)
        runCurrent()
        scheduler.onFocus(GuideFocus(row = 3, column = 1))
        advanceTimeBy(DEBOUNCE_MS + 50L)
        runCurrent()

        assertEquals(1, settled.size)
        scheduler.cancel()
    }

    @Test
    fun `a new focus cancels an in-flight settle`() = runTest {
        val started = CompletableDeferred<GuideFocus>()
        var cancelled = false
        val scheduler =
            GuideFocusScheduler(scope = backgroundScope, debounceMs = DEBOUNCE_MS) { focus ->
                started.complete(focus)
                try {
                    awaitCancellation()
                } catch (cancelledException: CancellationException) {
                    cancelled = true
                    throw cancelledException
                }
            }
        runCurrent()

        scheduler.onFocus(GuideFocus(row = 0, column = 0))
        advanceTimeBy(DEBOUNCE_MS + 50L)
        runCurrent()
        assertEquals(GuideFocus(row = 0, column = 0), started.await())

        scheduler.onFocus(GuideFocus(row = 9, column = 0))
        advanceTimeBy(DEBOUNCE_MS + 50L)
        runCurrent()

        assertTrue("the in-flight settle was cancelled", cancelled)
        scheduler.cancel()
    }

    @Test
    fun `cancel stops delivery`() = runTest {
        val settled = mutableListOf<GuideFocus>()
        val scheduler =
            GuideFocusScheduler(scope = backgroundScope, debounceMs = DEBOUNCE_MS) { settled.add(it) }
        runCurrent()

        scheduler.cancel()
        scheduler.onFocus(GuideFocus(row = 5, column = 5))
        advanceTimeBy(500L)
        runCurrent()

        assertTrue("a cancelled scheduler delivers nothing", settled.isEmpty())
    }

    private companion object {
        const val DEBOUNCE_MS: Long = 150L
    }
}
