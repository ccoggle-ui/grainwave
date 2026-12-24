// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.reminders.Reminder
import app.grainwave.livetv.reminders.ReminderEvent
import app.grainwave.livetv.reminders.ReminderKind
import app.grainwave.livetv.tv.reminders.watchReminder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What the active profile does to the Live TV destination and to a link waiting to open it. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvProfileRouteTest {

    @Before
    @After
    fun clearPendingRequest() {
        LiveTvLaunch.takeRequest()
    }

    @Test
    fun blockedProfileNeverKeepsTheRoute() {
        for (availability in listOf(LiveTvAvailability.Unknown, LiveTvAvailability.NoGateway)) {
            for (pending in listOf(true, false)) {
                assertFalse(
                    "$availability pending=$pending",
                    keeps(LiveTvProfileAccess.Blocked, settling = true, availability = availability, pending = pending),
                )
            }
        }
    }

    @Test
    fun unknownProfileKeepsTheRouteOnlyWhileSettlingEvenWithALinkPending() {
        for (pending in listOf(true, false)) {
            assertTrue("pending=$pending", keeps(LiveTvProfileAccess.Unknown, settling = true, pending = pending))
            assertFalse("pending=$pending", keeps(LiveTvProfileAccess.Unknown, settling = false, pending = pending))
        }
    }

    @Test
    fun allowedProfileKeepsTheRouteAsDiscoveryAndLinksDecide() {
        val access = LiveTvProfileAccess.Allowed
        assertTrue(keeps(access, availability = LiveTvAvailability.Unknown, pending = false))
        assertTrue(keeps(access, availability = LiveTvAvailability.NoGateway, pending = true))
        assertFalse(keeps(access, availability = LiveTvAvailability.NoGateway, pending = false))
        assertFalse(keeps(access, availability = LiveTvAvailability.NoGateway, pending = true, unavailable = true))
    }

    @Test
    fun blockedLinkIsDroppedAndNotReplayedForTheNextAllowedProfile() = runTest {
        assertTrue(LiveTvLaunch.offer("grainwave://livetv/tune/42"))

        assertEquals(42, LiveTvLaunch.takeRefused(LiveTvProfileAccess.Blocked)?.channelId)

        assertFalse(LiveTvLaunch.hasPending())
        assertNull(LiveTvLaunch.takeRefused(LiveTvProfileAccess.Blocked))
        assertNull(LiveTvLaunch.takeRequestWhenAllowed(FakeProfileGate(LiveTvProfileAccess.Allowed)))
    }

    @Test
    fun linkWaitsForAnUnknownProfileAndOpensOnceItIsAllowed() = runTest {
        val gate = FakeProfileGate(LiveTvProfileAccess.Unknown)
        LiveTvLaunch.offer("grainwave://livetv/tune/42")
        val taken = async { LiveTvLaunch.takeRequestWhenAllowed(gate) }
        runCurrent()

        assertNull(LiveTvLaunch.takeRefused(LiveTvProfileAccess.Unknown))
        assertFalse(taken.isCompleted)
        assertTrue(LiveTvLaunch.hasPending())

        gate.access.value = LiveTvProfileAccess.Allowed
        assertEquals(42, taken.await()?.channelId)
    }

    @Test
    fun linkDroppedAfterTheLimitWhileUnknownIsNotReplayedForALaterProfile() = runTest {
        val gate = FakeProfileGate(LiveTvProfileAccess.Unknown)
        LiveTvLaunch.offer("grainwave://livetv/tune/42")
        composeShell(gate)
        advanceTimeBy(LINK_TIMEOUT_MS + 1)
        assertFalse(LiveTvLaunch.hasPending())

        gate.access.value = LiveTvProfileAccess.Allowed
        assertNull(LiveTvLaunch.takeRequestWhenAllowed(gate))
    }

    @Test
    fun linkAllowedJustBeforeTheLimitStillOpens() = runTest {
        val gate = FakeProfileGate(LiveTvProfileAccess.Unknown)
        LiveTvLaunch.offer("grainwave://livetv/tune/42")
        composeShell(gate)
        advanceTimeBy(LINK_TIMEOUT_MS - 1)
        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        advanceTimeBy(LINK_TIMEOUT_MS - 1)

        assertEquals(42, LiveTvLaunch.takeRequestWhenAllowed(gate)?.channelId)
    }

    @Test
    fun allowedLinkIsDroppedWhenNoGuideOpensItInTime() = runTest {
        LiveTvLaunch.offer("grainwave://livetv/tune/42")
        composeShell(FakeProfileGate(LiveTvProfileAccess.Allowed))
        advanceTimeBy(LINK_TIMEOUT_MS - 1)
        assertTrue(LiveTvLaunch.hasPending())
        advanceTimeBy(2)
        assertFalse(LiveTvLaunch.hasPending())
    }

    @Test
    fun newerLinkIsNotDroppedByTheOlderOnesTimer() = runTest {
        val gate = FakeProfileGate(LiveTvProfileAccess.Unknown)
        LiveTvLaunch.offer("grainwave://livetv/tune/42")
        composeShell(gate)
        advanceTimeBy(LINK_TIMEOUT_MS - 1_000L)
        LiveTvLaunch.offer("grainwave://livetv/tune/42")
        composeShell(gate)

        advanceTimeBy(LINK_TIMEOUT_MS - 1)
        assertTrue(LiveTvLaunch.hasPending())
        advanceTimeBy(2)
        assertFalse(LiveTvLaunch.hasPending())
    }

    @Test
    fun limitCountsOnlyTimeInTheShellAndDoesNotRestartThere() = runTest {
        val gate = FakeProfileGate(LiveTvProfileAccess.Unknown)
        LiveTvLaunch.offer("grainwave://livetv/tune/42")
        advanceTimeBy(LINK_TIMEOUT_MS * 2)
        val firstVisit = composeShell(gate)
        advanceTimeBy(LINK_TIMEOUT_MS - 1_000L)
        firstVisit.cancel()
        advanceTimeBy(LINK_TIMEOUT_MS)
        assertTrue(LiveTvLaunch.hasPending())

        composeShell(gate)
        advanceTimeBy(1_001L)
        assertFalse(LiveTvLaunch.hasPending())
    }

    @Test
    fun castDoesNotOutliveTheProfileItWasValidatedFor() {
        LiveTvLaunch.offerChannel(channelId = 42, castLaunchId = "launch-1")
        assertNull(LiveTvLaunch.takeRefused(LiveTvProfileAccess.Allowed))

        assertEquals("launch-1", LiveTvLaunch.takeRefused(LiveTvProfileAccess.Unknown)?.castLaunchId)
        assertFalse(LiveTvLaunch.hasPending())
    }

    @Test
    fun bannerWatchOpensNothingUnlessTheProfileIsAllowed() {
        val event = ReminderEvent(
            reminder = Reminder(
                kind = ReminderKind.PROGRAMME,
                refId = "epg-1",
                channelId = "42",
                startUtc = "2026-12-23T20:00:00Z",
                title = "News",
            ),
            emittedAtMs = 0L,
        )
        assertFalse(watchReminder(event, FakeProfileGate(LiveTvProfileAccess.Blocked)))
        assertFalse(watchReminder(event, FakeProfileGate(LiveTvProfileAccess.Unknown)))
        assertFalse(LiveTvLaunch.hasPending())

        assertTrue(watchReminder(event, FakeProfileGate(LiveTvProfileAccess.Allowed)))
        assertEquals(42, LiveTvLaunch.takeRequest()?.channelId)
    }

    /** The shell's side of a pending link, as `LiveTvLaunchEffect` runs it. */
    private fun TestScope.composeShell(gate: LiveTvProfileGate): Job {
        val job = backgroundScope.launch { LiveTvLaunch.dropWhenNotOpened(gate, nowMs = { currentTime }) }
        runCurrent()
        return job
    }

    private fun keeps(
        access: LiveTvProfileAccess,
        settling: Boolean = false,
        availability: LiveTvAvailability = LiveTvAvailability.NoGateway,
        pending: Boolean,
        unavailable: Boolean = false,
    ): Boolean = keepsLiveTvRoute(
        profileAccess = access,
        profileSettling = settling,
        availability = availability,
        hasPendingRequest = pending,
        definitivelyUnavailable = unavailable,
    )
}

/** A profile gate that answers whatever [access] holds. */
private class FakeProfileGate(initial: LiveTvProfileAccess) : LiveTvProfileGate {
    override val access = MutableStateFlow(initial)

    override suspend fun check(): LiveTvProfileAccess = access.value

    override suspend fun awaitDenied() {
        access.first { it != LiveTvProfileAccess.Allowed }
    }
}
