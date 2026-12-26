// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftLostReason
import app.grainwave.livetv.zap.LiveKeyMap
import app.grainwave.livetv.zap.ZapDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePlayerKeysTest {
    @Test
    fun channelKeysZapInTheirDirection() {
        assertEquals(
            LivePlayerKeyOutcome.Zap(ZapDirection.UP),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_CHANNEL_UP, digitsPending = false),
        )
        assertEquals(
            LivePlayerKeyOutcome.Zap(ZapDirection.DOWN),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_CHANNEL_DOWN, digitsPending = false),
        )
    }

    @Test
    fun dpadUpDownZapWhileFullscreen() {
        assertEquals(
            LivePlayerKeyOutcome.Zap(ZapDirection.UP),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_DPAD_UP, digitsPending = false),
        )
    }

    @Test
    fun digitsAndNumpadDigitsFeedTheBuffer() {
        assertEquals(LivePlayerKeyOutcome.Digit(7), livePlayerKeyOutcome(LiveKeyMap.KEYCODE_0 + 7, digitsPending = false))
        assertEquals(
            LivePlayerKeyOutcome.Digit(3),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_NUMPAD_0 + 3, digitsPending = true),
        )
    }

    @Test
    fun okOpensTheMiniGuideUnlessANumberIsPending() {
        assertEquals(
            LivePlayerKeyOutcome.OpenMiniGuide,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_DPAD_CENTER, digitsPending = false),
        )
        assertEquals(
            LivePlayerKeyOutcome.CommitNumber,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_ENTER, digitsPending = true),
        )
    }

    @Test
    fun backCancelsAPendingNumberBeforeLeavingThePlayer() {
        assertEquals(
            LivePlayerKeyOutcome.CancelNumber,
            livePlayerKeyOutcome(LIVE_PLAYER_KEYCODE_BACK, digitsPending = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.ReturnToGuide,
            livePlayerKeyOutcome(LIVE_PLAYER_KEYCODE_BACK, digitsPending = false),
        )
    }

    @Test
    fun lastChannelInfoAndGuideKeys() {
        assertEquals(
            LivePlayerKeyOutcome.LastChannel,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_LAST_CHANNEL, digitsPending = false),
        )
        assertEquals(LivePlayerKeyOutcome.ShowBanner, livePlayerKeyOutcome(LiveKeyMap.KEYCODE_INFO, digitsPending = false))
        assertEquals(
            LivePlayerKeyOutcome.ReturnToGuide,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_GUIDE, digitsPending = false),
        )
    }

    @Test
    fun unrelatedKeysAreLeftToThePlatform() {
        assertEquals(LivePlayerKeyOutcome.Unhandled, livePlayerKeyOutcome(LiveKeyMap.KEYCODE_DPAD_CENTER - 1, digitsPending = false))
    }

    @Test
    fun okPausesPlaysOrGoesLiveByState() {
        assertKey(LiveKeyMap.KEYCODE_DPAD_CENTER, LiveTimeshift.Unavailable, LivePlayerKeyOutcome.OpenMiniGuide)
        assertKey(LiveKeyMap.KEYCODE_DPAD_CENTER, LiveTimeshift.Live, LivePlayerKeyOutcome.PauseLive)
        assertKey(LiveKeyMap.KEYCODE_DPAD_CENTER, switching, LivePlayerKeyOutcome.ResumeLive)
        assertKey(LiveKeyMap.KEYCODE_DPAD_CENTER, switchingToPlay, LivePlayerKeyOutcome.ResumeLive)
        assertKey(LiveKeyMap.KEYCODE_ENTER, paused, LivePlayerKeyOutcome.ResumeLive)
        assertKey(LiveKeyMap.KEYCODE_DPAD_CENTER, behindLive, LivePlayerKeyOutcome.PauseLive)
        assertKey(LiveKeyMap.KEYCODE_DPAD_CENTER, lost, LivePlayerKeyOutcome.GoLive)
    }

    @Test
    fun okCommitsAPendingNumberInEveryState() {
        allStates.forEach { timeshift ->
            assertEquals(
                "$timeshift",
                LivePlayerKeyOutcome.CommitNumber,
                livePlayerKeyOutcome(
                    LiveKeyMap.KEYCODE_DPAD_CENTER,
                    digitsPending = true,
                    timeshift = timeshift,
                    pauseBarVisible = true,
                    goLiveFocused = true,
                ),
            )
        }
    }

    @Test
    fun leftOpensTheMiniGuideOnlyAtLive() {
        val back = LivePlayerKeyOutcome.SeekLive(-10_000L)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LiveTimeshift.Unavailable, LivePlayerKeyOutcome.OpenMiniGuide)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LiveTimeshift.Live, LivePlayerKeyOutcome.OpenMiniGuide)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, switching, LivePlayerKeyOutcome.Ignored)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, back)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, behindLive, back)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, lost, LivePlayerKeyOutcome.Ignored)
        assertEquals(
            LivePlayerKeyOutcome.Unhandled,
            livePlayerKeyOutcome(LIVE_PLAYER_KEYCODE_DPAD_LEFT, digitsPending = true, timeshift = LiveTimeshift.Live),
        )
    }

    @Test
    fun rightSeeksForwardOnlyWhilePausedOrBehindLive() {
        val forward = LivePlayerKeyOutcome.SeekLive(10_000L)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LiveTimeshift.Live, LivePlayerKeyOutcome.Unhandled)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, switching, LivePlayerKeyOutcome.Ignored)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, forward)
        assertKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, behindLive, forward)
    }

    @Test
    fun mediaKeysToggleOnlyPlayOrOnlyPause() {
        listOf(LiveTimeshift.Live, switching, paused, behindLive).forEach { timeshift ->
            assertKey(LIVE_PLAYER_KEYCODE_MEDIA_PLAY_PAUSE, timeshift, LivePlayerKeyOutcome.ToggleLive)
            assertKey(LIVE_PLAYER_KEYCODE_MEDIA_PLAY, timeshift, LivePlayerKeyOutcome.ResumeLive)
            assertKey(LIVE_PLAYER_KEYCODE_MEDIA_PAUSE, timeshift, LivePlayerKeyOutcome.PauseLive)
        }
        assertKey(LIVE_PLAYER_KEYCODE_MEDIA_PLAY_PAUSE, lost, LivePlayerKeyOutcome.GoLive)
        assertKey(LIVE_PLAYER_KEYCODE_MEDIA_PLAY, lost, LivePlayerKeyOutcome.GoLive)
        assertKey(LIVE_PLAYER_KEYCODE_MEDIA_PAUSE, lost, LivePlayerKeyOutcome.Ignored)
        assertKey(LIVE_PLAYER_KEYCODE_MEDIA_PLAY_PAUSE, LiveTimeshift.Unavailable, LivePlayerKeyOutcome.Unhandled)
    }

    @Test
    fun downReachesGoToLiveOnlyFromTheVisiblePauseBar() {
        assertKey(LiveKeyMap.KEYCODE_DPAD_DOWN, paused, LivePlayerKeyOutcome.FocusGoLive, barVisible = true)
        assertKey(LiveKeyMap.KEYCODE_DPAD_DOWN, behindLive, LivePlayerKeyOutcome.Zap(ZapDirection.DOWN))
        assertKey(LiveKeyMap.KEYCODE_CHANNEL_DOWN, paused, LivePlayerKeyOutcome.Zap(ZapDirection.DOWN), barVisible = true)
        assertKey(LiveKeyMap.KEYCODE_DPAD_UP, paused, LivePlayerKeyOutcome.Zap(ZapDirection.UP), barVisible = true)
    }

    @Test
    fun goToLiveTakesOkUpDownAndBackButNotLeftOrRight() {
        fun focused(keyCode: Int): LivePlayerKeyOutcome =
            livePlayerKeyOutcome(
                keyCode,
                digitsPending = false,
                timeshift = paused,
                pauseBarVisible = true,
                goLiveFocused = true,
            )
        assertEquals(LivePlayerKeyOutcome.GoLive, focused(LiveKeyMap.KEYCODE_DPAD_CENTER))
        assertEquals(LivePlayerKeyOutcome.LeaveGoLive, focused(LiveKeyMap.KEYCODE_DPAD_UP))
        assertEquals(LivePlayerKeyOutcome.LeaveGoLive, focused(LIVE_PLAYER_KEYCODE_BACK))
        assertEquals(LivePlayerKeyOutcome.Ignored, focused(LiveKeyMap.KEYCODE_DPAD_DOWN))
        assertEquals(LivePlayerKeyOutcome.SeekLive(-10_000L), focused(LIVE_PLAYER_KEYCODE_DPAD_LEFT))
        assertEquals(LivePlayerKeyOutcome.SeekLive(10_000L), focused(LIVE_PLAYER_KEYCODE_DPAD_RIGHT))
    }

    @Test
    fun backHidesThePauseBarOnlyOverPlayingVideo() {
        assertKey(LIVE_PLAYER_KEYCODE_BACK, behindLive, LivePlayerKeyOutcome.HidePauseBar, barVisible = true)
        assertKey(LIVE_PLAYER_KEYCODE_BACK, behindLive, LivePlayerKeyOutcome.ReturnToGuide)
        assertKey(LIVE_PLAYER_KEYCODE_BACK, paused, LivePlayerKeyOutcome.ReturnToGuide, barVisible = true)
        assertKey(LIVE_PLAYER_KEYCODE_BACK, switching, LivePlayerKeyOutcome.ReturnToGuide, barVisible = true)
    }

    @Test
    fun rightAtLiveOpensTheRecordRowOnlyWhenTheChannelCanBeRecorded() {
        listOf(LiveTimeshift.Unavailable, LiveTimeshift.Live).forEach { timeshift ->
            assertEquals(LivePlayerKeyOutcome.OpenRecordRow, recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, timeshift))
        }
        assertEquals(LivePlayerKeyOutcome.SeekLive(10_000L), recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused))
        assertEquals(LivePlayerKeyOutcome.SeekLive(10_000L), recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, behindLive))
        assertEquals(LivePlayerKeyOutcome.Ignored, recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, switching))
        assertEquals(
            LivePlayerKeyOutcome.Unhandled,
            livePlayerKeyOutcome(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, digitsPending = true, recordVisible = true),
        )
    }

    @Test
    fun theRecordKeyWorksInEveryStateButOnlyWhenTheChannelCanBeRecorded() {
        allStates.forEach { timeshift ->
            assertEquals("$timeshift", LivePlayerKeyOutcome.PressRecord, recordKey(LIVE_PLAYER_KEYCODE_MEDIA_RECORD, timeshift))
            assertKey(LIVE_PLAYER_KEYCODE_MEDIA_RECORD, timeshift, LivePlayerKeyOutcome.Unhandled)
        }
    }

    @Test
    fun upAndDownWalkThePauseBarButtonsAndBackLeavesThem() {
        assertEquals(LivePlayerKeyOutcome.FocusGoLive, recordKey(LiveKeyMap.KEYCODE_DPAD_DOWN, paused))
        assertEquals(LivePlayerKeyOutcome.FocusRecord, recordKey(LiveKeyMap.KEYCODE_DPAD_DOWN, paused, goLiveFocused = true))
        assertEquals(LivePlayerKeyOutcome.Ignored, recordKey(LiveKeyMap.KEYCODE_DPAD_DOWN, paused, recordFocused = true))
        assertEquals(LivePlayerKeyOutcome.FocusGoLive, recordKey(LiveKeyMap.KEYCODE_DPAD_UP, paused, recordFocused = true))
        assertEquals(LivePlayerKeyOutcome.LeaveGoLive, recordKey(LiveKeyMap.KEYCODE_DPAD_UP, paused, goLiveFocused = true))
        assertEquals(LivePlayerKeyOutcome.LeaveGoLive, recordKey(LIVE_PLAYER_KEYCODE_BACK, behindLive, recordFocused = true))
    }

    @Test
    fun okOnRecordPressesItWithoutTouchingThePauseAndChannelKeysStillZap() {
        assertEquals(LivePlayerKeyOutcome.PressRecord, recordKey(LiveKeyMap.KEYCODE_DPAD_CENTER, paused, recordFocused = true))
        assertEquals(LivePlayerKeyOutcome.SeekLive(-10_000L), recordKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, recordFocused = true))
        assertEquals(
            LivePlayerKeyOutcome.Zap(ZapDirection.DOWN),
            recordKey(LiveKeyMap.KEYCODE_CHANNEL_DOWN, paused, recordFocused = true),
        )
    }

    /** A key with the record button on screen and, while paused or behind live, the pause bar up. */
    private fun recordKey(
        keyCode: Int,
        timeshift: LiveTimeshift,
        goLiveFocused: Boolean = false,
        recordFocused: Boolean = false,
    ): LivePlayerKeyOutcome =
        livePlayerKeyOutcome(
            keyCode,
            digitsPending = false,
            timeshift = timeshift,
            pauseBarVisible = timeshift is LiveTimeshift.Paused || timeshift is LiveTimeshift.BehindLive,
            goLiveFocused = goLiveFocused,
            recordVisible = true,
            recordFocused = recordFocused,
        )

    private fun assertKey(
        keyCode: Int,
        timeshift: LiveTimeshift,
        expected: LivePlayerKeyOutcome,
        barVisible: Boolean = false,
    ) {
        assertEquals(
            "key $keyCode in $timeshift",
            expected,
            livePlayerKeyOutcome(keyCode, digitsPending = false, timeshift = timeshift, pauseBarVisible = barVisible),
        )
    }

    private companion object {
        val switching = LiveTimeshift.Switching(resumeRequested = false)
        val switchingToPlay = LiveTimeshift.Switching(resumeRequested = true)
        val paused = LiveTimeshift.Paused(behindMs = 60_000L, limitMs = 1_800_000L)
        val behindLive = LiveTimeshift.BehindLive(behindMs = 60_000L, limitMs = 1_800_000L)
        val lost = LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED)
        val allStates: List<LiveTimeshift> =
            listOf(LiveTimeshift.Unavailable, LiveTimeshift.Live, switching, switchingToPlay, paused, behindLive, lost)
    }
}
