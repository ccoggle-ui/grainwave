// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.access.LiveTvProfileAccess
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvVideoExclusivityTest {
    @Test
    fun freshLaunchClosesOtherVideoWhileStateRestorationDoesNot() {
        assertTrue(shouldCloseOtherVideoOnBegin(restoredFromState = false))
        assertFalse(shouldCloseOtherVideoOnBegin(restoredFromState = true))
    }

    @Test
    fun finishModeRemovesTaskOnlyWhenActivityIsTaskRoot() {
        assertEquals(
            LivePlayerFinishMode.FINISH_AND_REMOVE_TASK,
            livePlayerFinishModeForOtherVideo(isTaskRoot = true),
        )
        assertEquals(
            LivePlayerFinishMode.FINISH_ACTIVITY,
            livePlayerFinishModeForOtherVideo(isTaskRoot = false),
        )
    }

    @Test
    fun closeAllClosesEveryAttachedHostOnceAndHandlesReentrantDetach() {
        val hosts = ActiveLivePlayerHosts<Any>()
        val first = Any()
        val second = Any()
        hosts.attach(first)
        hosts.attach(first) // idempotent
        hosts.attach(second)

        val closed = mutableListOf<Any>()
        hosts.closeAll { host ->
            hosts.detach(host)
            closed += host
        }

        assertEquals(listOf(first, second), closed)
        assertTrue(hosts.isEmpty)

        hosts.closeAll { closed += it }
        assertEquals(2, closed.size)
    }

    @Test
    fun openingAPlayerClosesTheOthersAndKeepsItself() {
        val hosts = ActiveLivePlayerHosts<Any>()
        val inPictureInPicture = Any()
        val opening = Any()
        hosts.attach(inPictureInPicture)
        hosts.attach(opening)

        val closed = mutableListOf<Any>()
        hosts.closeAllExcept(opening) { closed += it }
        assertEquals(listOf(inPictureInPicture), closed)

        hosts.closeAll { closed += it }
        assertEquals(listOf(inPictureInPicture, opening), closed)
    }

    @Test
    fun detachingOldInstanceNeverRemovesNewerReplacement() {
        val hosts = ActiveLivePlayerHosts<Any>()
        val oldInstance = Any()
        val newInstance = Any()
        hosts.attach(oldInstance)
        hosts.attach(newInstance)
        hosts.detach(oldInstance)

        val closed = mutableListOf<Any>()
        hosts.closeAll { closed += it }
        assertEquals(listOf(newInstance), closed)
    }

    @Test
    fun refusedProfileNeverClosesOtherVideo() = runTest {
        for (denied in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
            val gate = FakeLiveTvProfileGate(denied)
            var closedOtherVideo = 0
            var deniedCount = 0

            backgroundScope.launch {
                playWhileAllowed(
                    gate = gate,
                    begin = {
                        if (shouldCloseOtherVideoOnBegin(restoredFromState = false)) {
                            closedOtherVideo++
                        }
                    },
                    deny = { deniedCount++ },
                )
            }
            runCurrent()

            assertEquals(0, closedOtherVideo)
            assertEquals(1, deniedCount)
        }
    }

    @Test
    fun coldStartClosesOtherVideoOnlyOnceProfileIsAllowed() = runTest {
        val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Unknown, waitsForAnswer = true)
        var closedOtherVideo = 0

        backgroundScope.launch {
            playWhileAllowed(
                gate = gate,
                begin = {
                    if (shouldCloseOtherVideoOnBegin(restoredFromState = false)) {
                        closedOtherVideo++
                    }
                },
                deny = {},
            )
        }
        runCurrent()
        assertEquals(0, closedOtherVideo)

        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        assertEquals(1, closedOtherVideo)
    }

    @Test
    fun waitingPlayerClosedByFilmNeverClosesFilmIfGateLaterAllows() = runTest {
        val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Unknown, waitsForAnswer = true)
        val hosts = ActiveLivePlayerHosts<Any>()
        val host = Any()
        var released = false
        var closedOtherVideo = 0

        hosts.attach(host)
        backgroundScope.launch {
            playWhileAllowed(
                gate = gate,
                begin = {
                    if (!released && shouldCloseOtherVideoOnBegin(restoredFromState = false)) {
                        closedOtherVideo++
                    }
                },
                deny = { released = true },
            )
        }
        runCurrent()

        // Film starts while Live TV is still waiting for the profile gate.
        hosts.closeAll {
            hosts.detach(it)
            released = true
        }
        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()

        assertEquals(0, closedOtherVideo)
    }
}
