// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftLostReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePauseLifecyclePolicyTest {
    private val channel = LiveChannel(id = 42, name = "News")

    @Test
    fun mediaSessionPublishesOnlyWhileTimeshiftIsActive() {
        assertFalse(LiveTimeshift.Unavailable.shouldPublishMediaSession())
        assertFalse(LiveTimeshift.Live.shouldPublishMediaSession())
        assertFalse(LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED).shouldPublishMediaSession())
        assertFalse(LiveTimeshift.Lost(LiveTimeshiftLostReason.FAILED).shouldPublishMediaSession())

        assertTrue(LiveTimeshift.Switching(resumeRequested = false).shouldPublishMediaSession())
        assertTrue(LiveTimeshift.Switching(resumeRequested = true).shouldPublishMediaSession())
        assertTrue(LiveTimeshift.Paused(behindMs = 5_000L, limitMs = 600_000L).shouldPublishMediaSession())
        assertTrue(LiveTimeshift.BehindLive(behindMs = 5_000L, limitMs = 600_000L).shouldPublishMediaSession())
    }

    @Test
    fun onStopKeepsAPauseAsItIs() {
        assertEquals(
            LiveStopAction.KEEP_PAUSE,
            decideLiveOnStop(LiveTimeshift.Paused(behindMs = 12_000L, limitMs = 600_000L)),
        )
    }

    @Test
    fun onStopHoldsEverythingThatCouldStillStartSound() {
        // Play was pressed while switching, and then Home.
        assertEquals(
            LiveStopAction.HOLD_PAUSE,
            decideLiveOnStop(LiveTimeshift.Switching(resumeRequested = true)),
        )
        // The hand-over may still fail, which would otherwise play live again.
        assertEquals(
            LiveStopAction.HOLD_PAUSE,
            decideLiveOnStop(LiveTimeshift.Switching(resumeRequested = false)),
        )
        assertEquals(
            LiveStopAction.HOLD_PAUSE,
            decideLiveOnStop(LiveTimeshift.BehindLive(behindMs = 20_000L, limitMs = 600_000L)),
        )
    }

    @Test
    fun aPauseThatTurnsBackIntoLiveIsStoppedWhileTheActivityIsStopped() {
        assertTrue(mustStopWhileActivityStopped(LiveTimeshift.Live))
        assertTrue(mustStopWhileActivityStopped(LiveTimeshift.Unavailable))

        assertFalse(mustStopWhileActivityStopped(LiveTimeshift.Switching(resumeRequested = true)))
        assertFalse(mustStopWhileActivityStopped(LiveTimeshift.Paused(behindMs = 5_000L, limitMs = 600_000L)))
        assertFalse(mustStopWhileActivityStopped(LiveTimeshift.BehindLive(behindMs = 5_000L, limitMs = 600_000L)))
        assertFalse(mustStopWhileActivityStopped(LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED)))
    }

    @Test
    fun onStopStopsAndRemembersChannelForLiveUnavailableAndLost() {
        assertEquals(
            LiveStopAction.STOP_AND_REMEMBER,
            decideLiveOnStop(LiveTimeshift.Live),
        )
        assertEquals(
            LiveStopAction.STOP_AND_REMEMBER,
            decideLiveOnStop(LiveTimeshift.Unavailable),
        )
        assertEquals(
            LiveStopAction.STOP_AND_REMEMBER,
            decideLiveOnStop(LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED)),
        )
        assertEquals(
            LiveStopAction.STOP_AND_REMEMBER,
            decideLiveOnStop(LiveTimeshift.Lost(LiveTimeshiftLostReason.FAILED)),
        )
    }

    @Test
    fun onStartReattachesWithoutRetuningWhenPauseWasKept() {
        assertEquals(
            LiveStartAction.ReattachTimeshift,
            decideLiveOnStart(
                timeshift = LiveTimeshift.Switching(resumeRequested = false),
                stoppedLiveChannel = channel,
                keptPauseAcrossStop = true,
            ),
        )
        assertEquals(
            LiveStartAction.ReattachTimeshift,
            decideLiveOnStart(
                timeshift = LiveTimeshift.Paused(behindMs = 15_000L, limitMs = 600_000L),
                stoppedLiveChannel = channel,
                keptPauseAcrossStop = true,
            ),
        )
        assertEquals(
            LiveStartAction.ReattachTimeshift,
            decideLiveOnStart(
                timeshift = LiveTimeshift.BehindLive(behindMs = 15_000L, limitMs = 600_000L),
                stoppedLiveChannel = channel,
                keptPauseAcrossStop = true,
            ),
        )
    }

    @Test
    fun onStartRetunesStoppedLiveChannelAndDoesNotRetuneLost() {
        assertEquals(
            LiveStartAction.Retune(channel),
            decideLiveOnStart(
                timeshift = LiveTimeshift.Unavailable,
                stoppedLiveChannel = channel,
                keptPauseAcrossStop = false,
            ),
        )
        assertEquals(
            LiveStartAction.None,
            decideLiveOnStart(
                timeshift = LiveTimeshift.Unavailable,
                stoppedLiveChannel = null,
                keptPauseAcrossStop = false,
            ),
        )
        assertEquals(
            LiveStartAction.None,
            decideLiveOnStart(
                timeshift = LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED),
                stoppedLiveChannel = channel,
                keptPauseAcrossStop = true,
            ),
        )
    }
}
