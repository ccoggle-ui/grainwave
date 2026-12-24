// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.access.LiveTvProfileAccess
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvTuneLinkTest {
    private val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Unknown)
    private val entryAvailable = MutableStateFlow(true)
    private val firstLink = Any()
    private val slot = TuneLinkSlot(firstLink)
    private val pending get() = slot.pending != null
    private var tuned = 0
    private var refused = 0

    @Test
    fun blockedLinkIsConsumedAndNeverTunesForALaterProfile() = runTest {
        gate.access.value = LiveTvProfileAccess.Blocked
        follow()
        assertFalse(pending)
        assertEquals(1, refused)

        gate.access.value = LiveTvProfileAccess.Allowed
        follow()
        assertEquals(0, tuned)
        assertEquals(1, refused)
    }

    @Test
    fun linkDroppedAfterTheLimitWhileUnknownNeverTunesForALaterProfile() = runTest {
        follow()
        advanceTimeBy(TUNE_LINK_STEP_TIMEOUT_MS + 1)
        assertFalse(pending)

        gate.access.value = LiveTvProfileAccess.Allowed
        follow()
        assertEquals(0, tuned)
        assertEquals(0, refused)
    }

    @Test
    fun linkAllowedJustBeforeTheLimitTunes() = runTest {
        follow()
        advanceTimeBy(TUNE_LINK_STEP_TIMEOUT_MS - 1)
        assertTrue(pending)

        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        assertFalse(pending)
        assertEquals(1, tuned)
        assertEquals(0, refused)
    }

    @Test
    fun linkThatWaitedOutUnknownIsRefusedForABlockedProfile() = runTest {
        follow()
        gate.access.value = LiveTvProfileAccess.Blocked
        runCurrent()
        assertFalse(pending)
        assertEquals(0, tuned)
        assertEquals(1, refused)
    }

    @Test
    fun allowedLinkWaitsForAGuideButNotForever() = runTest {
        gate.access.value = LiveTvProfileAccess.Allowed
        entryAvailable.value = false
        follow()
        assertTrue(pending)

        advanceTimeBy(TUNE_LINK_STEP_TIMEOUT_MS + 1)
        assertFalse(pending)
        entryAvailable.value = true
        follow()
        assertEquals(0, tuned)
        assertEquals(0, refused)
    }

    @Test
    fun guideWaitStartsAfreshOnceTheProfileIsAllowed() = runTest {
        entryAvailable.value = false
        follow()
        advanceTimeBy(TUNE_LINK_STEP_TIMEOUT_MS - 1)
        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        advanceTimeBy(TUNE_LINK_STEP_TIMEOUT_MS - 1)
        assertTrue(pending)

        entryAvailable.value = true
        runCurrent()
        assertEquals(1, tuned)
    }

    @Test
    fun changingTabsDoesNotRestartTheLimit() = runTest {
        val wait = newWait()
        val firstTab = follow(wait = wait)
        advanceTimeBy(TUNE_LINK_STEP_TIMEOUT_MS - 1_000L)
        firstTab.cancel()
        runCurrent()

        follow(wait = wait)
        advanceTimeBy(1_001L)
        assertFalse(pending)
        assertEquals(0, tuned)
    }

    @Test
    fun newerLinkIsNotDroppedByTheOlderOnesTimer() = runTest {
        follow()
        advanceTimeBy(TUNE_LINK_STEP_TIMEOUT_MS - 1_000L)
        val newerLink = Any()
        slot.offer(newerLink)
        follow(link = newerLink)

        advanceTimeBy(2_000L)
        assertSame(newerLink, slot.pending)

        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        assertFalse(pending)
        assertEquals(1, tuned)
    }

    @Test
    fun twoShellsComposedAtOnceTuneOnce() = runTest {
        val wait = newWait()
        follow(wait = wait)
        follow(wait = wait)
        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        assertEquals(1, tuned)
    }

    private fun TestScope.newWait() = TuneLinkWait(nowMs = { currentTime })

    private fun TestScope.follow(link: Any = firstLink, wait: TuneLinkWait = newWait()): Job {
        val job = backgroundScope.launch {
            followTuneLink(
                gate = gate,
                entryAvailable = entryAvailable,
                wait = wait,
                claim = { slot.take(link) },
                onTune = { tuned++ },
                onRefused = { refused++ },
            )
        }
        runCurrent()
        return job
    }
}
