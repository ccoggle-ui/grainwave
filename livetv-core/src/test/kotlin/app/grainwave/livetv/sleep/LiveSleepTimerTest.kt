// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sleep

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.player.LiveClock
import app.grainwave.livetv.player.LiveDelay
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftLostReason
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSleepTimerTest {
    private val clock = FakeClock(elapsed = 10_000L, wall = BASE_WALL_MS)
    private val waits = FakeDelay()

    @Test
    fun `off by default and exposes standard minute presets`() =
        withTimer { timer, events ->
            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(0L, timer.remainingMs())
            assertEquals(listOf(15, 30, 45, 60, 90), LiveSleepTimerChoice.PRESET_MINUTES)
            assertEquals(
                listOf(15, 30, 45, 60, 90).map(LiveSleepTimerChoice::Minutes),
                LiveSleepTimerChoice.MINUTE_PRESETS,
            )
            assertTrue(events.isEmpty())
        }

    @Test
    fun `minutes timer warns at 60 seconds and fires once at the deadline`() =
        withTimer { timer, events ->
            timer.chooseMinutes(15)

            val initial = timer.state.value as LiveSleepTimerState.Running
            assertEquals(LiveSleepTimerChoice.Minutes(15), initial.choice)
            assertEquals(clock.elapsed + 15 * MINUTE_MS, initial.deadlineElapsedMs)
            assertFalse(initial.warning)
            assertFalse(initial.paused)
            assertEquals(listOf(14 * MINUTE_MS), waits.recorded)

            clock.advance(14 * MINUTE_MS)
            waits.releaseNext()

            val warning = timer.state.value as LiveSleepTimerState.Running
            assertTrue(warning.warning)
            assertEquals(MINUTE_MS, timer.remainingMs())
            assertEquals(listOf(14 * MINUTE_MS, MINUTE_MS), waits.recorded)
            assertTrue(events.isEmpty())

            clock.advance(MINUTE_MS)
            waits.releaseNext()

            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.Minutes(15))), events)

            // Rechecking after fire must never fire a second time.
            clock.advance(MINUTE_MS)
            timer.recheck()
            assertEquals(1, events.size)
        }

    @Test
    fun `frozen app waking past the deadline fires at once via recheck and via late delay`() =
        withTimer { timer, events ->
            // Case 1: device slept past deadline while coroutine delay was frozen; wake triggers recheck().
            timer.chooseMinutes(15)
            clock.advanceElapsedOnly(20 * MINUTE_MS)

            timer.recheck()

            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.Minutes(15))), events)
            // Even if the stale wait later wakes up, it must not fire again.
            waits.releaseAll()
            assertEquals(1, events.size)

            // Case 2: delay itself resumes late after the deadline passed (skips waiting 60s for warning).
            timer.chooseMinutes(30)
            clock.advance(45 * MINUTE_MS)
            waits.releaseNext()

            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(
                listOf(
                    LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.Minutes(15)),
                    LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.Minutes(30)),
                ),
                events,
            )
        }

    @Test
    fun `frozen app waking inside the warning window warns immediately and fires on time`() =
        withTimer { timer, events ->
            timer.chooseMinutes(15)
            clock.advanceElapsedOnly(14 * MINUTE_MS + 30_000L)

            timer.recheck()

            val state = timer.state.value as LiveSleepTimerState.Running
            assertTrue(state.warning)
            assertEquals(30_000L, timer.remainingMs())
            assertEquals(30_000L, waits.recorded.last())
            assertTrue(events.isEmpty())

            clock.advance(30_000L)
            waits.releaseNext()

            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(1, events.size)
        }

    @Test
    fun `minutes timer keeps running while paused and fires to end the paused session`() =
        withTimer { timer, events ->
            timer.chooseMinutes(15)
            timer.updateTimeshift(LiveTimeshift.Paused(behindMs = 10_000L, limitMs = 30 * MINUTE_MS))

            val running = timer.state.value as LiveSleepTimerState.Running
            assertFalse(running.paused)
            assertNotNull(running.deadlineElapsedMs)

            clock.advance(14 * MINUTE_MS)
            waits.releaseNext()
            assertTrue((timer.state.value as LiveSleepTimerState.Running).warning)

            clock.advance(MINUTE_MS)
            waits.releaseNext()

            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.Minutes(15))), events)
        }

    @Test
    fun `keepWatching and turnOff cancel the timer and racing wakeups never fire`() =
        withTimer { timer, events ->
            // Non-cancellable delay simulates a wakeup already queued on the dispatcher when cancel runs.
            val racyDelay = NonCancellableFakeDelay()
            val racyTimer = LiveSleepTimer(scope = backgroundScope, clock = clock, delay = racyDelay)
            val racyEvents = mutableListOf<LiveSleepTimerEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                racyTimer.events.collect { racyEvents += it }
            }

            racyTimer.chooseMinutes(15)
            clock.advance(14 * MINUTE_MS)
            racyDelay.releaseNext()
            assertTrue((racyTimer.state.value as LiveSleepTimerState.Running).warning)

            // Deadline arrives, user presses Keep watching, and the stale delay resumes right after.
            clock.advance(MINUTE_MS)
            racyTimer.keepWatching()
            racyDelay.releaseAll()

            assertEquals(LiveSleepTimerState.Off, racyTimer.state.value)
            assertTrue(racyEvents.isEmpty())

            // Same race with turnOff().
            racyTimer.chooseMinutes(15)
            clock.advance(20 * MINUTE_MS)
            racyTimer.turnOff()
            racyDelay.releaseAll()
            assertEquals(LiveSleepTimerState.Off, racyTimer.state.value)
            assertTrue(racyEvents.isEmpty())

            // Same race when replacing an old timer with a new one right at the old deadline.
            racyTimer.chooseMinutes(15)
            clock.advance(15 * MINUTE_MS)
            racyTimer.chooseMinutes(30)
            racyDelay.releaseFirst()
            assertEquals(
                LiveSleepTimerChoice.Minutes(30),
                (racyTimer.state.value as LiveSleepTimerState.Running).choice,
            )
            assertTrue(racyEvents.isEmpty())

            racyTimer.turnOff()
            racyDelay.releaseAll()
            assertTrue(racyEvents.isEmpty())

            collector.cancel()
            assertTrue(events.isEmpty())
            assertEquals(LiveSleepTimerState.Off, timer.state.value)
        }

    @Test
    fun `fired event reaches a running host and is not replayed to a host that starts later`() =
        runTest(UnconfinedTestDispatcher()) {
            val timer = LiveSleepTimer(scope = backgroundScope, clock = clock, delay = waits)
            val runningHostEvents = mutableListOf<LiveSleepTimerEvent>()
            val runningJob = backgroundScope.launch {
                timer.events.collect { runningHostEvents += it }
            }

            timer.chooseMinutes(15)
            clock.advance(15 * MINUTE_MS)
            waits.releaseNext()

            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.Minutes(15))), runningHostEvents)
            runningJob.cancel()

            // A host that starts collecting later must not receive the earlier fire event.
            val lateHostEvents = mutableListOf<LiveSleepTimerEvent>()
            val lateJob = backgroundScope.launch {
                timer.events.collect { lateHostEvents += it }
            }
            assertTrue(lateHostEvents.isEmpty())
            lateJob.cancel()
        }

    @Test
    fun `end of programme requires valid guide data covering the watched time`() =
        withTimer { timer, _ ->
            assertNull(timer.watchedProgrammeFor(emptyList()))

            val invalid = programme(id = "bad", startMs = BASE_WALL_MS + MINUTE_MS, endMs = BASE_WALL_MS)
            assertFalse(timer.chooseEndOfProgramme(channelId = 7, programme = invalid))
            assertEquals(LiveSleepTimerState.Off, timer.state.value)

            val ended = programme(id = "old", startMs = BASE_WALL_MS - 30 * MINUTE_MS, endMs = BASE_WALL_MS)
            assertNull(timer.watchedProgrammeFor(listOf(ended)))
            assertFalse(timer.chooseEndOfProgramme(channelId = 7, programme = ended))
            assertEquals(LiveSleepTimerState.Off, timer.state.value)

            val active = programme(id = "now", startMs = BASE_WALL_MS - 10 * MINUTE_MS, endMs = BASE_WALL_MS + 20 * MINUTE_MS)
            val watched = timer.watchedProgrammeFor(listOf(ended, active))
            assertNotNull(watched)
            assertEquals("now", watched?.id)
            assertEquals(BASE_WALL_MS + 20 * MINUTE_MS, watched?.endUtcMs)
        }

    @Test
    fun `end of programme warns immediately when fewer than 60 seconds remain`() =
        withTimer { timer, events ->
            val endingSoon = programme(
                id = "soon",
                startMs = BASE_WALL_MS - 29 * MINUTE_MS,
                endMs = BASE_WALL_MS + 45_000L,
            )

            assertTrue(timer.chooseEndOfProgramme(channelId = 7, programme = endingSoon))

            val running = timer.state.value as LiveSleepTimerState.Running
            assertEquals(LiveSleepTimerChoice.EndOfProgramme, running.choice)
            assertTrue(running.warning)
            assertEquals(45_000L, timer.remainingMs())
            assertEquals(listOf(45_000L), waits.recorded)
            assertTrue(events.isEmpty())

            clock.advance(45_000L)
            waits.releaseNext()

            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.EndOfProgramme)), events)
        }

    @Test
    fun `end of programme follows behind-live position and seeks`() =
        withTimer { timer, events ->
            // Programme ends 10 minutes from live wall time, viewer is 5 minutes behind live -> 15 minutes left.
            val prog = programme(
                id = "p1",
                startMs = BASE_WALL_MS - 20 * MINUTE_MS,
                endMs = BASE_WALL_MS + 10 * MINUTE_MS,
            )
            val behind5m = LiveTimeshift.BehindLive(behindMs = 5 * MINUTE_MS, limitMs = 30 * MINUTE_MS)

            assertTrue(timer.chooseEndOfProgramme(channelId = 4, programme = prog, timeshift = behind5m))
            assertEquals(15 * MINUTE_MS, timer.remainingMs())

            // At live end time (+10 min), viewer still has 5 minutes of the programme left.
            clock.advance(10 * MINUTE_MS)
            timer.recheck()
            assertEquals(5 * MINUTE_MS, timer.remainingMs())
            assertTrue(events.isEmpty())

            // Viewer seeks forward 4m30s (now 30s behind live, so 30s remain -> warns at once).
            timer.updateTimeshift(LiveTimeshift.BehindLive(behindMs = 30_000L, limitMs = 30 * MINUTE_MS))
            val warning = timer.state.value as LiveSleepTimerState.Running
            assertTrue(warning.warning)
            assertEquals(30_000L, timer.remainingMs())

            // Viewer presses Go Live (jumps past the programme's end -> one more minute, with the warning).
            timer.updateTimeshift(LiveTimeshift.Live)
            assertTrue((timer.state.value as LiveSleepTimerState.Running).warning)
            assertEquals(MINUTE_MS, timer.remainingMs())
            assertTrue(events.isEmpty())

            // Neither a guide refresh nor a small drift changes that minute.
            timer.onGuideProgrammesUpdated(channelId = 4, programmes = listOf(prog))
            assertEquals(MINUTE_MS, timer.remainingMs())
            clock.advance(58_000L)
            timer.updateTimeshift(LiveTimeshift.BehindLive(behindMs = 1_000L, limitMs = 30 * MINUTE_MS))
            assertEquals(3_000L, timer.remainingMs())
            clock.advance(2_500L)
            timer.updateTimeshift(LiveTimeshift.Live)
            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.EndOfProgramme)), events)
        }

    @Test
    fun `going live from a pause after the programme ended warns before stopping`() =
        withTimer { timer, events ->
            val prog = programme(
                id = "p1",
                startMs = BASE_WALL_MS - 10 * MINUTE_MS,
                endMs = BASE_WALL_MS + 10 * MINUTE_MS,
            )
            assertTrue(timer.chooseEndOfProgramme(channelId = 4, programme = prog))
            clock.advance(20 * MINUTE_MS)
            timer.updateTimeshift(LiveTimeshift.Paused(behindMs = 18 * MINUTE_MS, limitMs = 60 * MINUTE_MS))
            assertEquals(8 * MINUTE_MS, timer.remainingMs())

            timer.updateTimeshift(LiveTimeshift.Live)
            assertTrue((timer.state.value as LiveSleepTimerState.Running).warning)
            assertEquals(MINUTE_MS, timer.remainingMs())
            assertTrue(events.isEmpty())

            timer.keepWatching()
            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            clock.advance(2 * MINUTE_MS)
            waits.releaseAll()
            assertTrue(events.isEmpty())
        }

    @Test
    fun `end of programme waits while paused and resumes with remaining time intact`() =
        withTimer { timer, events ->
            val prog = programme(
                id = "p1",
                startMs = BASE_WALL_MS - 10 * MINUTE_MS,
                endMs = BASE_WALL_MS + 10 * MINUTE_MS,
            )
            assertTrue(timer.chooseEndOfProgramme(channelId = 4, programme = prog))

            // Play 2 minutes (8 minutes remaining), then pause.
            clock.advance(2 * MINUTE_MS)
            timer.updateTimeshift(LiveTimeshift.Switching(resumeRequested = false))
            var paused = timer.state.value as LiveSleepTimerState.Running
            assertTrue(paused.paused)
            assertNull(paused.deadlineElapsedMs)
            assertEquals(8 * MINUTE_MS, paused.pausedRemainingMs)
            assertFalse(paused.warning)

            // 20 minutes pass while paused (well past original guide end); timer must wait and not fire.
            clock.advance(20 * MINUTE_MS)
            timer.updateTimeshift(LiveTimeshift.Paused(behindMs = 20 * MINUTE_MS, limitMs = 60 * MINUTE_MS))
            timer.recheck()
            paused = timer.state.value as LiveSleepTimerState.Running
            assertTrue(paused.paused)
            assertEquals(8 * MINUTE_MS, timer.remainingMs())
            assertTrue(events.isEmpty())

            // A lost pause also stays waiting until the viewer either leaves or goes live.
            clock.advance(MINUTE_MS)
            timer.updateTimeshift(LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED))
            assertTrue((timer.state.value as LiveSleepTimerState.Running).paused)
            assertEquals(8 * MINUTE_MS, timer.remainingMs())
            assertTrue(events.isEmpty())

            // Resuming 20 minutes behind live (after 20m pause + 1m lost = 21m behind) restores 8 minutes.
            timer.updateTimeshift(LiveTimeshift.BehindLive(behindMs = 21 * MINUTE_MS, limitMs = 60 * MINUTE_MS))
            val resumed = timer.state.value as LiveSleepTimerState.Running
            assertFalse(resumed.paused)
            assertEquals(8 * MINUTE_MS, timer.remainingMs())

            clock.advance(7 * MINUTE_MS)
            waits.releaseNext()
            assertTrue((timer.state.value as LiveSleepTimerState.Running).warning)

            clock.advance(MINUTE_MS)
            waits.releaseNext()
            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.EndOfProgramme)), events)
        }

    @Test
    fun `end of programme follows guide end moving later or earlier`() =
        withTimer { timer, events ->
            val startMs = BASE_WALL_MS - 50 * MINUTE_MS
            val originalEndMs = BASE_WALL_MS + 30_000L
            val prog = programme(id = "game-1", startMs = startMs, endMs = originalEndMs)

            assertTrue(timer.chooseEndOfProgramme(channelId = 9, programme = prog))
            assertTrue((timer.state.value as LiveSleepTimerState.Running).warning)

            // Overtime extends the programme by 15 minutes -> leaves warning and moves deadline.
            val extended = programme(id = "game-1", startMs = startMs, endMs = originalEndMs + 15 * MINUTE_MS)
            timer.onGuideProgrammesUpdated(channelId = 9, programmes = listOf(extended))

            val afterExtend = timer.state.value as LiveSleepTimerState.Running
            assertFalse(afterExtend.warning)
            assertEquals(15 * MINUTE_MS + 30_000L, timer.remainingMs())

            // Guide update for another channel is ignored.
            val otherChannelShort = programme(id = "game-1", startMs = startMs, endMs = BASE_WALL_MS + 5_000L)
            timer.onGuideProgrammesUpdated(channelId = 10, programmes = listOf(otherChannelShort))
            assertEquals(15 * MINUTE_MS + 30_000L, timer.remainingMs())

            // Guide window dropping the programme (e.g. while behind live) keeps the current end time.
            val nextProg = programme(id = "next", startMs = originalEndMs + 15 * MINUTE_MS, endMs = originalEndMs + 75 * MINUTE_MS)
            timer.onGuideProgrammesUpdated(channelId = 9, programmes = listOf(nextProg))
            assertEquals(15 * MINUTE_MS + 30_000L, timer.remainingMs())

            // Guide moves end earlier (matched by start time even if id changed) past current position -> fires at once.
            clock.advance(2 * MINUTE_MS)
            val shortened = programme(id = "game-1-revised", startMs = startMs, endMs = BASE_WALL_MS + MINUTE_MS)
            timer.onGuideProgrammesUpdated(channelId = 9, programmes = listOf(shortened))

            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertEquals(listOf(LiveSleepTimerEvent.Fired(LiveSleepTimerChoice.EndOfProgramme)), events)
        }

    @Test
    fun `guide end moving while end of programme is paused updates held remaining time`() =
        withTimer { timer, events ->
            val startMs = BASE_WALL_MS - 10 * MINUTE_MS
            val endMs = BASE_WALL_MS + 10 * MINUTE_MS
            val prog = programme(id = "p-paused", startMs = startMs, endMs = endMs)

            assertTrue(timer.chooseEndOfProgramme(channelId = 5, programme = prog))
            timer.updateTimeshift(LiveTimeshift.Paused(behindMs = 0L, limitMs = 30 * MINUTE_MS))
            assertEquals(10 * MINUTE_MS, timer.remainingMs())

            val extended = programme(id = "p-paused", startMs = startMs, endMs = endMs + 5 * MINUTE_MS)
            timer.onGuideProgrammesUpdated(channelId = 5, programmes = listOf(extended))

            val paused = timer.state.value as LiveSleepTimerState.Running
            assertTrue(paused.paused)
            assertFalse(paused.warning)
            assertEquals(15 * MINUTE_MS, paused.pausedRemainingMs)
            assertEquals(15 * MINUTE_MS, timer.remainingMs())
            assertTrue(events.isEmpty())
        }

    @Test
    fun `channel change keeps minutes timer and clears end of programme`() =
        withTimer { timer, events ->
            timer.chooseMinutes(30)
            timer.onChannelChanged(channelId = 2)
            assertEquals(
                LiveSleepTimerChoice.Minutes(30),
                (timer.state.value as LiveSleepTimerState.Running).choice,
            )

            val prog = programme(id = "p1", startMs = BASE_WALL_MS - 5 * MINUTE_MS, endMs = BASE_WALL_MS + 25 * MINUTE_MS)
            assertTrue(timer.chooseEndOfProgramme(channelId = 2, programme = prog))

            // Reporting the same channel (e.g. Tuning -> Playing) keeps it.
            timer.onChannelChanged(channelId = 2)
            assertEquals(
                LiveSleepTimerChoice.EndOfProgramme,
                (timer.state.value as LiveSleepTimerState.Running).choice,
            )

            // Changing to another channel clears End of programme without firing.
            timer.onChannelChanged(channelId = 3)
            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertTrue(events.isEmpty())
        }

    @Test
    fun `multi-view end of programme belongs to its tile and survives focus moves`() =
        withTimer { timer, events ->
            val prog = programme(id = "p1", startMs = BASE_WALL_MS - 5 * MINUTE_MS, endMs = BASE_WALL_MS + 25 * MINUTE_MS)
            assertTrue(timer.chooseEndOfProgramme(channelId = 10, programme = prog, tileSlot = 1))

            // Removing or replacing a different tile keeps it (just like moving focus does).
            timer.onTileRemoved(tileSlot = 0)
            timer.onTileReplaced(tileSlot = 2, newChannelId = 99)
            assertEquals(1, (timer.state.value as LiveSleepTimerState.Running).tileSlot)

            // Replacing its tile with another channel clears it.
            timer.onTileReplaced(tileSlot = 1, newChannelId = 11)
            assertEquals(LiveSleepTimerState.Off, timer.state.value)
            assertTrue(events.isEmpty())

            // Removing its tile clears it.
            assertTrue(timer.chooseEndOfProgramme(channelId = 10, programme = prog, tileSlot = 1))
            timer.onTileRemoved(tileSlot = 1)
            assertEquals(LiveSleepTimerState.Off, timer.state.value)

            // Leaving multi-view keeps End of programme only when its tile is promoted to fullscreen.
            assertTrue(timer.chooseEndOfProgramme(channelId = 10, programme = prog, tileSlot = 1))
            timer.onLeftMultiView(survivingSlot = 1)
            val fullscreen = timer.state.value as LiveSleepTimerState.Running
            assertEquals(LiveSleepTimerChoice.EndOfProgramme, fullscreen.choice)
            assertNull(fullscreen.tileSlot)

            // Entering multi-view attaches a fullscreen End of programme to its channel's slot.
            timer.onEnteredMultiView(mapOf(0 to 10, 1 to 20))
            assertEquals(0, (timer.state.value as LiveSleepTimerState.Running).tileSlot)

            // Promoting another tile clears it.
            timer.onLeftMultiView(survivingSlot = 1)
            assertEquals(LiveSleepTimerState.Off, timer.state.value)

            // Minutes timer survives tile removal, replacement and exiting multi-view.
            timer.chooseMinutes(45)
            timer.onTileRemoved(tileSlot = 0)
            timer.onTileReplaced(tileSlot = 0, newChannelId = 12)
            timer.onLeftMultiView(survivingSlot = null)
            assertEquals(
                LiveSleepTimerChoice.Minutes(45),
                (timer.state.value as LiveSleepTimerState.Running).choice,
            )
            assertTrue(events.isEmpty())
        }

    @Test
    fun `viewer ending playback, signing out, or profile restriction clears the timer without firing`() =
        runTest(UnconfinedTestDispatcher()) {
            val profileAccess = MutableStateFlow(LiveTvProfileAccess.Allowed)
            val sessionSignals = MutableStateFlow<String?>("srv|https://silo.test|acc1|false")
            val timer =
                LiveSleepTimer(
                    scope = backgroundScope,
                    clock = clock,
                    delay = waits,
                    profileAccess = profileAccess,
                    sessionSignals = sessionSignals,
                )
            val events = mutableListOf<LiveSleepTimerEvent>()
            val collector = backgroundScope.launch {
                timer.events.collect { events += it }
            }

            timer.chooseMinutes(15)
            timer.onPlaybackEnded()
            assertEquals(LiveSleepTimerState.Off, timer.state.value)

            // Sign-out clears an active timer.
            timer.chooseMinutes(30)
            sessionSignals.value = null
            assertEquals(LiveSleepTimerState.Off, timer.state.value)

            // Profile withheld clears an active timer.
            sessionSignals.value = "srv|https://silo.test|acc1|false"
            timer.chooseMinutes(60)
            profileAccess.value = LiveTvProfileAccess.Blocked
            assertEquals(LiveSleepTimerState.Off, timer.state.value)

            waits.releaseAll()
            assertTrue(events.isEmpty())
            collector.cancel()
        }

    private fun withTimer(block: TestScope.(LiveSleepTimer, MutableList<LiveSleepTimerEvent>) -> Unit) =
        runTest(UnconfinedTestDispatcher()) {
            val timer = LiveSleepTimer(scope = backgroundScope, clock = clock, delay = waits)
            val events = mutableListOf<LiveSleepTimerEvent>()
            val collector = backgroundScope.launch {
                timer.events.collect { events += it }
            }
            try {
                block(timer, events)
            } finally {
                collector.cancel()
            }
        }

    private fun programme(
        id: String,
        startMs: Long,
        endMs: Long,
        title: String = "Show",
    ): GuideProgrammeDto =
        GuideProgrammeDto(
            id = id,
            start = formatGuideInstantUtc(startMs),
            end = formatGuideInstantUtc(endMs),
            title = title,
        )

    private class FakeClock(
        var elapsed: Long,
        var wall: Long,
    ) : LiveClock {
        override fun elapsedMs(): Long = elapsed

        override fun wallMs(): Long = wall

        fun advance(ms: Long) {
            elapsed += ms
            wall += ms
        }

        fun advanceElapsedOnly(ms: Long) {
            elapsed += ms
        }
    }

    private class FakeDelay : LiveDelay {
        val recorded: MutableList<Long> = mutableListOf()
        private val pending: ArrayDeque<Continuation<Unit>> = ArrayDeque()

        override suspend fun await(ms: Long) {
            recorded += ms
            suspendCancellableCoroutine<Unit> { cont ->
                pending.addLast(cont)
                cont.invokeOnCancellation { pending.remove(cont) }
            }
        }

        fun releaseNext() {
            if (pending.isNotEmpty()) {
                pending.removeFirst().resume(Unit)
            }
        }

        fun releaseAll() {
            while (pending.isNotEmpty()) {
                pending.removeFirst().resume(Unit)
            }
        }
    }

    /**
     * Ignores cancellation on purpose so tests can exercise a delay resuming right after a
     * concurrent cancel/replace raced ahead of it.
     */
    private class NonCancellableFakeDelay : LiveDelay {
        private val pending: ArrayDeque<Continuation<Unit>> = ArrayDeque()

        override suspend fun await(ms: Long) {
            kotlin.coroutines.suspendCoroutine<Unit> { cont ->
                pending.addLast(cont)
            }
        }

        fun releaseFirst() {
            if (pending.isNotEmpty()) {
                pending.removeFirst().resume(Unit)
            }
        }

        fun releaseNext() {
            releaseFirst()
        }

        fun releaseAll() {
            while (pending.isNotEmpty()) {
                pending.removeFirst().resume(Unit)
            }
        }
    }

    private companion object {
        const val MINUTE_MS: Long = 60_000L
        const val BASE_WALL_MS: Long = 1_765_000_000_000L
    }
}
