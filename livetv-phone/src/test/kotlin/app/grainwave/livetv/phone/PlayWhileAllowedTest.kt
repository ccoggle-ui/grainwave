// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.access.LiveTvProfileAccess
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayWhileAllowedTest {
    private val events = mutableListOf<String>()

    @Test
    fun blockedProfileClosesThePlayerBeforeItBegins() = runTest {
        play(FakeLiveTvProfileGate(LiveTvProfileAccess.Blocked))
        assertEquals(listOf("deny"), events)
    }

    @Test
    fun profileWithNoAnswerClosesThePlayerBeforeItBegins() = runTest {
        play(FakeLiveTvProfileGate(LiveTvProfileAccess.Unknown))
        assertEquals(listOf("deny"), events)
    }

    @Test
    fun coldStartWaitsForTheAnswerBeforePlaying() = runTest {
        val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Unknown, waitsForAnswer = true)
        play(gate)
        assertEquals(emptyList<String>(), events)

        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        assertEquals(listOf("begin"), events)
    }

    @Test
    fun playbackEndsWhenTheProfileStopsBeingAllowed() = runTest {
        for (denied in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
            events.clear()
            val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Allowed)
            play(gate)
            assertEquals(listOf("begin"), events)

            gate.access.value = denied
            runCurrent()
            assertEquals(listOf("begin", "deny"), events)
        }
    }

    private fun TestScope.play(gate: FakeLiveTvProfileGate) {
        backgroundScope.launch {
            playWhileAllowed(gate = gate, begin = { events += "begin" }, deny = { events += "deny" })
        }
        runCurrent()
    }
}
