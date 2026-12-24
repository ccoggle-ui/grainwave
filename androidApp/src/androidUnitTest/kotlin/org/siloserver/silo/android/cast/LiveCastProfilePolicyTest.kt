// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.cast

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.cast.SiloCastPlaybackState
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.cast.SiloCastTarget

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCastProfilePolicyTest {

    @Test
    fun launchIsRefusedBeforeItGoesOutUnlessTheProfileIsAllowed() = runTest {
        for (access in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
            var sent = false
            var undone = false
            val stands = launchLiveCastIfAllowed(
                gate = FakeGate(access),
                launch = { true.also { sent = true } },
                undo = { undone = true },
            )
            assertFalse("$access", stands)
            assertFalse("$access", sent)
            assertFalse("$access", undone)
        }
    }

    @Test
    fun launchIsTakenBackWhenTheProfileWasRestrictedMeanwhile() = runTest {
        val gate = FakeGate(LiveTvProfileAccess.Allowed)
        var undone = false
        val stands = launchLiveCastIfAllowed(
            gate = gate,
            launch = { true.also { gate.access.value = LiveTvProfileAccess.Blocked } },
            undo = { undone = true },
        )
        assertFalse(stands)
        assertTrue(undone)
    }

    @Test
    fun allowedLaunchStands() = runTest {
        assertTrue(
            launchLiveCastIfAllowed(
                gate = FakeGate(LiveTvProfileAccess.Allowed),
                launch = { true },
                undo = { error("An allowed launch must stand") },
            ),
        )
    }

    @Test
    fun switchToARestrictedProfileStopsTheLiveCastOnly() = runTest {
        val gate = FakeGate(LiveTvProfileAccess.Allowed)
        val stops = watch(gate, MutableStateFlow(RunningLiveCasts(googleCast = false, siloTv = true)))

        gate.access.value = LiveTvProfileAccess.Unknown
        runCurrent()
        assertEquals(emptyList<RunningLiveCasts>(), stops)

        gate.access.value = LiveTvProfileAccess.Blocked
        runCurrent()
        assertEquals(listOf(RunningLiveCasts(googleCast = false, siloTv = true)), stops)
    }

    @Test
    fun switchBetweenAllowedProfilesKeepsTheLiveCast() = runTest {
        val gate = FakeGate(LiveTvProfileAccess.Allowed)
        val stops = watch(gate, MutableStateFlow(RunningLiveCasts(googleCast = true, siloTv = false)))

        gate.access.value = LiveTvProfileAccess.Unknown
        runCurrent()
        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        assertEquals(emptyList<RunningLiveCasts>(), stops)
    }

    @Test
    fun castThatIsNotLiveIsLeftAloneUntilALiveOneAppears() = runTest {
        val running = MutableStateFlow(RunningLiveCasts(googleCast = false, siloTv = false))
        val stops = watch(FakeGate(LiveTvProfileAccess.Blocked), running)
        assertEquals(emptyList<RunningLiveCasts>(), stops)

        running.value = RunningLiveCasts(googleCast = true, siloTv = false)
        runCurrent()
        assertEquals(listOf(running.value), stops)
    }

    @Test
    fun onlyALiveChannelThisPhoneStartedIsItsOwn() {
        val tv = FakeTv()
        tv.connect()
        tv.report("livetv:42", session = "theirs")
        assertFalse(tv.isOwn)

        tv.startLaunch("livetv:42")
        assertFalse("An unsent launch over someone else's channel", tv.isOwn)

        tv.markSent()
        assertTrue("A sent launch", tv.isOwn)
        tv.report("livetv:42", session = "theirs")
        assertNull("Their report is not our launch starting", tv.own.value.playing)

        tv.report("livetv:42", session = "ours")
        assertTrue(tv.isOwn)
        assertEquals("ours", tv.own.value.playing?.sessionId)
    }

    @Test
    fun unsentLaunchOverAMovieIsNotOurs() {
        val tv = FakeTv()
        tv.connect()
        tv.report("movie-1", session = "movie")
        tv.startLaunch("livetv:42")
        assertFalse(tv.isOwn)
        assertNull(tv.own.value.deviceId)
    }

    @Test
    fun aSentMovieIsNotOurs() {
        val tv = FakeTv()
        tv.connect()
        tv.startLaunch("movie-1")
        tv.markSent()
        assertFalse(tv.isOwn)
        tv.report("movie-1", session = "movie")
        assertFalse(tv.isOwn)
    }

    @Test
    fun ownCastSurvivesAReconnect() {
        val tv = playingOwnCast()
        tv.dropLink()
        assertTrue(tv.isOwn)
        tv.restoreLink()
        assertTrue(tv.isOwn)
        tv.report("livetv:42", session = "ours")
        assertTrue(tv.isOwn)
    }

    @Test
    fun channelSomeoneElseStartedDuringAReconnectIsNotOurs() {
        val tv = playingOwnCast()
        tv.dropLink()
        tv.restoreLink()
        tv.report("livetv:42", session = "theirs")
        assertFalse(tv.isOwn)
    }

    @Test
    fun launchLostFromViewByAReconnectIsOursOnceTheTvReportsIt() {
        val tv = FakeTv()
        tv.connect()
        tv.report("movie-1", session = "movie")
        tv.startLaunch("livetv:42")
        tv.markSent()
        tv.dropLink()
        tv.restoreLink()
        tv.report("movie-1", session = "movie")
        assertFalse(tv.isOwn)
        tv.report("livetv:42", session = "ours")
        assertTrue(tv.isOwn)
    }

    @Test
    fun ownCastEndsWhenTheTvStopsLeavesOrIsLeft() {
        fun assertEndsWith(name: String, end: (FakeTv) -> Unit) {
            val tv = playingOwnCast()
            end(tv)
            assertFalse(name, tv.isOwn)
            assertNull(name, tv.own.value.deviceId)
        }
        assertEndsWith("idle") { it.report(null, session = null) }
        assertEndsWith("movie") { it.report("movie-1", session = "movie") }
        assertEndsWith("someone else's channel") { it.report("livetv:7", session = "theirs") }
        assertEndsWith("someone else's launch of the same channel") { it.report("livetv:42", session = "theirs") }
        assertEndsWith("disconnect") { it.disconnect() }
        assertEndsWith("switch to another TV") { it.connect("other-tv") }
    }

    @Test
    fun laterChannelOnTheSameTvIsNotOurs() {
        val tv = playingOwnCast()
        tv.disconnect()
        tv.connect()
        tv.report("livetv:42", session = "theirs")
        assertFalse(tv.isOwn)
    }

    @Test
    fun channelChangeWithinOurSessionIsStillOurs() {
        val tv = playingOwnCast()
        tv.report(null, session = "ours")
        assertTrue(tv.isOwn)
        tv.report("livetv:43", session = "ours")
        assertTrue(tv.isOwn)
    }

    @Test
    fun startedLaunchIsNotClaimedAgainAfterTheTvStopsIt() {
        val tv = FakeTv()
        tv.connect()
        tv.startLaunch("livetv:42")
        tv.markSent()
        tv.report("livetv:42", session = "ours", isLoading = true)
        assertTrue(tv.isOwn)
        assertTrue("The controller still awaits it", tv.state.value.launch != null)
        tv.report(null, session = null)
        assertFalse(tv.isOwn)
    }

    @Test
    fun refusedReplaceKeepsNothing() {
        val tv = FakeTv()
        tv.connect()
        tv.report("livetv:42", session = "theirs")
        tv.startLaunch("livetv:42")
        tv.endLaunch(launched = false)
        assertFalse(tv.isOwn)
        assertEquals(LiveCastOwnership(), tv.own.value)
    }

    @Test
    fun launchTheTvRefusedIsNotOurs() {
        val tv = FakeTv()
        tv.connect()
        tv.startLaunch("livetv:42")
        tv.markSent()
        tv.change { it.copy(launch = null, error = SiloCastText.Verbatim("The TV is still starting the last title.")) }
        assertFalse(tv.isOwn)
        tv.report("livetv:42", session = "theirs")
        assertFalse(tv.isOwn)
    }

    @Test
    fun launchTheControllerStoppedWaitingForIsOursOnceTheTvStartsIt() {
        val tv = FakeTv()
        tv.connect()
        tv.startLaunch("livetv:42")
        tv.markSent()
        tv.change {
            it.copy(launch = null, error = SiloCastText.Res(CommonR.string.cast_remote_error_didNotStart))
        }
        assertFalse(tv.isOwn)
        tv.report("livetv:42", session = "ours")
        assertTrue(tv.isOwn)
    }

    @Test
    fun failedLaunchKeepsTheEarlierCastOnlyWhileItStillPlays() {
        val stillThere = playingOwnCast()
        stillThere.startLaunch("livetv:43")
        stillThere.endLaunch(launched = false)
        assertTrue(stillThere.isOwn)

        val replaced = playingOwnCast()
        replaced.startLaunch("livetv:43")
        replaced.report("movie-1", session = "movie")
        replaced.endLaunch(launched = false)
        assertFalse(replaced.isOwn)
    }

    @Test
    fun dialingTheSameTvAgainForALaunchKeepsTheEarlierCast() {
        val tv = playingOwnCast()
        tv.dropLink()
        tv.beginLaunchWindow()
        tv.change { SiloCastControllerState() }
        tv.change { it.copy(isConnecting = true, connectingDeviceId = "tv") }
        tv.connect()
        tv.endLaunch(launched = false)
        assertTrue(tv.isOwn)

        // A disconnect during the launch leaves the same empty state, but nothing dials again.
        tv.beginLaunchWindow()
        tv.disconnect()
        tv.endLaunch(launched = false)
        assertFalse(tv.isOwn)
    }

    @Test
    fun cancelledLaunchIsOursOnlyIfTheTvStartsItInTime() {
        val sent = cancelledLaunch()
        assertFalse(sent.isOwn)
        sent.report(null, session = null)
        sent.report("livetv:42", session = "ours")
        assertTrue(sent.isOwn)

        val overtaken = cancelledLaunch()
        overtaken.report("movie-2", session = "movie-2")
        overtaken.report("livetv:42", session = "theirs")
        assertFalse(overtaken.isOwn)

        val expired = cancelledLaunch()
        expired.nowMs += SENT_LIVE_LAUNCH_EXPIRY_MS
        expired.report("livetv:42", session = "theirs")
        assertFalse(expired.isOwn)

        val cancelledBeforeTheSend = FakeTv()
        cancelledBeforeTheSend.connect()
        cancelledBeforeTheSend.startLaunch("livetv:42")
        cancelledBeforeTheSend.endLaunch(launched = false)
        assertEquals(LiveCastOwnership(), cancelledBeforeTheSend.own.value)
        cancelledBeforeTheSend.report("livetv:42", session = "theirs")
        assertFalse(cancelledBeforeTheSend.isOwn)
    }

    @Test
    fun undoStopsASentChannelOnceTheTvReportsItAndNeverTheMovieBefore() = runTest {
        val tv = FakeTv()
        tv.connect()
        tv.report("movie-1", session = "movie")
        val gate = FakeGate(LiveTvProfileAccess.Allowed)
        val stoppedWhile = mutableListOf<String?>()
        val stands = launchLiveCastIfAllowed(
            gate = gate,
            launch = {
                tv.startLaunch("livetv:42")
                tv.markSent()
                gate.access.value = LiveTvProfileAccess.Blocked
                tv.endLaunch(launched = true)
                true
            },
            undo = {
                val launchId = checkNotNull(tv.own.value.latestLaunchId)
                backgroundScope.launch {
                    stopOwnLiveCast(tv.state, tv.own, { it.holds(launchId) }) {
                        stoppedWhile += tv.state.value.playbackState?.contentId
                        tv.report(null, session = null)
                    }
                }
            },
        )
        assertFalse(stands)
        advanceTimeBy(5_000)
        assertEquals("The movie is left alone", emptyList<String?>(), stoppedWhile)

        tv.report("livetv:42", session = "ours")
        runCurrent()
        assertEquals(listOf<String?>("livetv:42"), stoppedWhile)
        assertFalse(tv.isOwn)
        assertTrue(tv.own.value.canLetGo(tv.state.value, "tv"))
    }

    @Test
    fun stopIsRepeatedAFewTimesThenGivenUp() = runTest {
        val tv = playingOwnCast()
        var stops = 0
        stopOwnLiveCast(tv.state, tv.own, { it.isRunning }) { stops++ }
        assertEquals(LIVE_CAST_STOP_ATTEMPTS, stops)
        assertTrue(tv.own.value.canLetGo(tv.state.value, "tv"))
    }

    @Test
    fun stopWaitsForTheLinkAndANewReport() = runTest {
        val tv = playingOwnCast()
        tv.dropLink()
        var stops = 0
        val stopping = launch {
            stopOwnLiveCast(tv.state, tv.own, { it.isRunning }) { stops++ }
        }
        advanceTimeBy(5_000)
        tv.restoreLink()
        runCurrent()
        assertEquals("The report is from before the drop", 0, stops)

        tv.report("livetv:42", session = "theirs")
        advanceUntilIdle()
        assertTrue(stopping.isCompleted)
        assertEquals(0, stops)
    }

    @Test
    fun stopLeavesTheTvToAMovieOnItsWay() {
        val tv = playingOwnCast()
        assertTrue(tv.own.value.canStopNow(tv.state.value))
        tv.startLaunch("movie-1")
        tv.markSent()
        assertFalse(tv.own.value.canStopNow(tv.state.value))
        assertFalse(tv.own.value.canLetGo(tv.state.value, "tv"))
        tv.report("movie-1", session = "movie")
        assertFalse(tv.isOwn)
        assertFalse(tv.own.value.canLetGo(tv.state.value, "tv"))
    }

    private fun playingOwnCast() = FakeTv().apply {
        connect()
        startLaunch("livetv:42")
        markSent()
        endLaunch(launched = true)
        report("livetv:42", session = "ours")
        assertTrue(isOwn)
    }

    /** Cancelled between marking the launch sent and hearing from the TV, with a movie still on. */
    private fun cancelledLaunch() = FakeTv().apply {
        connect()
        report("movie-1", session = "movie")
        startLaunch("livetv:42")
        markSent()
        endLaunch(launched = false)
    }

    private fun TestScope.watch(
        gate: LiveTvProfileGate,
        running: MutableStateFlow<RunningLiveCasts>,
    ): List<RunningLiveCasts> {
        val stops = mutableListOf<RunningLiveCasts>()
        backgroundScope.launch { stopLiveCastsWhenDenied(gate, running) { stops += it } }
        runCurrent()
        return stops
    }

    /** Walks through the states [SiloCastController] publishes, feeding each one to the ownership rule. */
    private class FakeTv {
        val state = MutableStateFlow(SiloCastControllerState())
        val own = MutableStateFlow(LiveCastOwnership())
        var nowMs = 1_000L
        val isOwn: Boolean get() = own.value.isRunning

        fun change(next: (SiloCastControllerState) -> SiloCastControllerState) {
            state.value = next(state.value)
            own.value = own.value.observe(state.value, nowMs)
        }

        fun connect(deviceId: String = "tv") = change {
            SiloCastControllerState(
                connectedTarget = SiloCastTarget(
                    deviceId = deviceId, name = "TV", host = "192.0.2.1", port = 1, version = 2,
                ),
            )
        }

        fun disconnect() = change { SiloCastControllerState() }

        fun dropLink() = change { it.copy(isReconnecting = true, launch = null) }

        fun restoreLink() = change { it.copy(isReconnecting = false) }

        fun beginLaunchWindow() {
            own.value = own.value.launchStarting("tv")
        }

        fun startLaunch(contentId: String) {
            beginLaunchWindow()
            change { it.copy(launch = SiloCastPendingLaunch(contentId = contentId), error = null) }
        }

        fun markSent() = change {
            it.copy(
                launch = it.launch?.copy(
                    isSent = true,
                    replacingContentId = it.playbackState?.contentId,
                    replacingSessionId = it.playbackState?.sessionId,
                ),
            )
        }

        /** The launch call returned; one that did not go through also clears the pending launch. */
        fun endLaunch(launched: Boolean) {
            if (!launched) change { it.copy(launch = null) }
            own.value = own.value.launchEnded(state.value, nowMs)
        }

        fun report(contentId: String?, session: String?, isLoading: Boolean = false) {
            val next = playback(contentId, session, isLoading)
            change { it.copy(playbackState = next, launch = it.launch?.reconcile(next), error = null) }
        }

        private fun playback(contentId: String?, session: String?, isLoading: Boolean) = SiloCastPlaybackState(
            contentId = contentId,
            sessionId = session,
            title = "",
            isPlaying = contentId != null && !isLoading,
            isLoading = isLoading,
            isBuffering = false,
            currentTime = 0.0,
            duration = 0.0,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            qualityOptions = emptyList(),
            activeQualityId = "auto",
            isQualitySwitching = false,
            playbackSpeed = 1.0,
            videoGravity = "fit",
            hdrEnabled = false,
            supportsVideoGravity = false,
            supportsHDRToggle = false,
            volume = 1.0,
            isMuted = false,
            hasNextEpisode = false,
        )
    }

    /** [check] waits for a settled answer only when [access] was Allowed first, as during a switch. */
    private class FakeGate(initial: LiveTvProfileAccess) : LiveTvProfileGate {
        private val settles = initial == LiveTvProfileAccess.Allowed
        override val access = MutableStateFlow(initial)

        override suspend fun check(): LiveTvProfileAccess =
            if (settles) access.first { it != LiveTvProfileAccess.Unknown } else access.value

        override suspend fun awaitDenied() {
            access.first { it != LiveTvProfileAccess.Allowed }
        }
    }
}
