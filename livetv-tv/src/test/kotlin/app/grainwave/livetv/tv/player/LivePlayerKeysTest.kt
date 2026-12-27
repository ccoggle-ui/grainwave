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
            LivePauseBarButton.entries.forEach { button ->
                assertEquals(
                    "$timeshift / $button",
                    LivePlayerKeyOutcome.CommitNumber,
                    livePlayerKeyOutcome(
                        LiveKeyMap.KEYCODE_DPAD_CENTER,
                        digitsPending = true,
                        timeshift = timeshift,
                        pauseBarVisible = true,
                        focusedPauseBarButton = button,
                        recordVisible = true,
                        subtitlesVisible = true,
                        fullQualityVisible = true,
                    ),
                )
            }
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
        assertKey(
            LiveKeyMap.KEYCODE_DPAD_DOWN,
            paused,
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.GoLive),
            barVisible = true,
        )
        assertKey(LiveKeyMap.KEYCODE_DPAD_DOWN, behindLive, LivePlayerKeyOutcome.Zap(ZapDirection.DOWN))
        assertKey(LiveKeyMap.KEYCODE_CHANNEL_DOWN, paused, LivePlayerKeyOutcome.Zap(ZapDirection.DOWN), barVisible = true)
        assertKey(LiveKeyMap.KEYCODE_DPAD_UP, paused, LivePlayerKeyOutcome.Zap(ZapDirection.UP), barVisible = true)
    }

    @Test
    fun pauseBarWalksGoToLiveAndAudioWithoutRecordOrSubtitlesAndStopsAtBothEnds() {
        fun barKey(keyCode: Int, focused: LivePauseBarButton, timeshift: LiveTimeshift = paused): LivePlayerKeyOutcome =
            livePlayerKeyOutcome(
                keyCode,
                digitsPending = false,
                timeshift = timeshift,
                pauseBarVisible = true,
                focusedPauseBarButton = focused,
                recordVisible = false,
                subtitlesVisible = false,
            )

        assertEquals(LivePlayerKeyOutcome.Ignored, barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.GoLive))
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.GoLive),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.GoLive),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.Audio),
        )
        assertEquals(LivePlayerKeyOutcome.Ignored, barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.Audio))

        listOf(LivePauseBarButton.GoLive, LivePauseBarButton.Audio).forEach { button ->
            assertEquals("$button Up", LivePlayerKeyOutcome.LeavePauseBar, barKey(LiveKeyMap.KEYCODE_DPAD_UP, button))
            assertEquals("$button Back", LivePlayerKeyOutcome.LeavePauseBar, barKey(LIVE_PLAYER_KEYCODE_BACK, button, behindLive))
            assertEquals("$button Down", LivePlayerKeyOutcome.Ignored, barKey(LiveKeyMap.KEYCODE_DPAD_DOWN, button))
        }
        assertEquals(LivePlayerKeyOutcome.GoLive, barKey(LiveKeyMap.KEYCODE_DPAD_CENTER, LivePauseBarButton.GoLive))
        assertEquals(LivePlayerKeyOutcome.OpenAudio, barKey(LiveKeyMap.KEYCODE_DPAD_CENTER, LivePauseBarButton.Audio))
        assertEquals(LivePlayerKeyOutcome.OpenAudio, barKey(LiveKeyMap.KEYCODE_ENTER, LivePauseBarButton.Audio))
    }

    @Test
    fun pauseBarWalksSubtitlesWithoutRecordAndStopsAtBothEnds() {
        fun barKey(keyCode: Int, focused: LivePauseBarButton): LivePlayerKeyOutcome =
            livePlayerKeyOutcome(
                keyCode,
                digitsPending = false,
                timeshift = paused,
                pauseBarVisible = true,
                focusedPauseBarButton = focused,
                recordVisible = false,
                subtitlesVisible = true,
            )

        assertEquals(LivePlayerKeyOutcome.Ignored, barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.GoLive))
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.GoLive),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Subtitles),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.Audio),
        )
        assertEquals(LivePlayerKeyOutcome.Ignored, barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.Subtitles))
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.Subtitles),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.GoLive),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.Audio),
        )
        assertEquals(LivePlayerKeyOutcome.OpenSubtitles, barKey(LiveKeyMap.KEYCODE_DPAD_CENTER, LivePauseBarButton.Subtitles))
        assertEquals(LivePlayerKeyOutcome.OpenSubtitles, barKey(LiveKeyMap.KEYCODE_ENTER, LivePauseBarButton.Subtitles))
    }

    @Test
    fun pauseBarWalksFullQualityWithoutRecordOrSubtitlesAndStopsAtBothEnds() {
        fun barKey(keyCode: Int, focused: LivePauseBarButton): LivePlayerKeyOutcome =
            livePlayerKeyOutcome(
                keyCode,
                digitsPending = false,
                timeshift = paused,
                pauseBarVisible = true,
                focusedPauseBarButton = focused,
                recordVisible = false,
                subtitlesVisible = false,
                fullQualityVisible = true,
            )

        assertEquals(LivePlayerKeyOutcome.Ignored, barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.GoLive))
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.GoLive),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.FullQuality),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.Audio),
        )
        assertEquals(LivePlayerKeyOutcome.Ignored, barKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, LivePauseBarButton.FullQuality))
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.FullQuality),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.GoLive),
            barKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, LivePauseBarButton.Audio),
        )
        assertEquals(LivePlayerKeyOutcome.PlayFullQuality, barKey(LiveKeyMap.KEYCODE_DPAD_CENTER, LivePauseBarButton.FullQuality))
        assertEquals(LivePlayerKeyOutcome.PlayFullQuality, barKey(LiveKeyMap.KEYCODE_ENTER, LivePauseBarButton.FullQuality))
    }

    @Test
    fun hiddenOptionalButtonFocusFallsBackToUnfocusedPictureKeys() {
        listOf(LivePauseBarButton.Record, LivePauseBarButton.Subtitles, LivePauseBarButton.FullQuality).forEach { hidden ->
            fun staleKey(keyCode: Int): LivePlayerKeyOutcome =
                livePlayerKeyOutcome(
                    keyCode,
                    digitsPending = false,
                    timeshift = paused,
                    pauseBarVisible = true,
                    focusedPauseBarButton = hidden,
                    recordVisible = false,
                    subtitlesVisible = false,
                    fullQualityVisible = false,
                )
            assertEquals("$hidden Left", LivePlayerKeyOutcome.SeekLive(-10_000L), staleKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT))
            assertEquals("$hidden Right", LivePlayerKeyOutcome.SeekLive(10_000L), staleKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT))
            assertEquals("$hidden OK", LivePlayerKeyOutcome.ResumeLive, staleKey(LiveKeyMap.KEYCODE_DPAD_CENTER))
            assertEquals(
                "$hidden Down",
                LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.GoLive),
                staleKey(LiveKeyMap.KEYCODE_DPAD_DOWN),
            )
        }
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
    fun leftAndRightWalkAllFivePauseBarButtonsAndUpOrBackLeavesThem() {
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.GoLive),
            recordKey(LiveKeyMap.KEYCODE_DPAD_DOWN, paused, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.Ignored,
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, LivePauseBarButton.GoLive, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Record),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.GoLive, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.GoLive),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, LivePauseBarButton.Record, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.Record, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Record),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, LivePauseBarButton.Audio, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Subtitles),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.Audio, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, LivePauseBarButton.Subtitles, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.FullQuality),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.Subtitles, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Subtitles),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, LivePauseBarButton.FullQuality, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.Ignored,
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.FullQuality, subtitlesVisible = true, fullQualityVisible = true),
        )
        // Without Full quality, Subtitles is the right end.
        assertEquals(
            LivePlayerKeyOutcome.Ignored,
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.Subtitles, subtitlesVisible = true, fullQualityVisible = false),
        )
        // Without Subtitles, Full quality is reachable straight from Audio.
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.FullQuality),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.Audio, subtitlesVisible = false, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.FocusPauseBar(LivePauseBarButton.Audio),
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_LEFT, paused, LivePauseBarButton.FullQuality, subtitlesVisible = false, fullQualityVisible = true),
        )
        // Without Subtitles or Full quality, Audio is the right end.
        assertEquals(
            LivePlayerKeyOutcome.Ignored,
            recordKey(LIVE_PLAYER_KEYCODE_DPAD_RIGHT, paused, LivePauseBarButton.Audio, subtitlesVisible = false, fullQualityVisible = false),
        )

        LivePauseBarButton.entries.forEach { button ->
            assertEquals(
                "$button Up",
                LivePlayerKeyOutcome.LeavePauseBar,
                recordKey(LiveKeyMap.KEYCODE_DPAD_UP, paused, button, subtitlesVisible = true, fullQualityVisible = true),
            )
            assertEquals(
                "$button Down",
                LivePlayerKeyOutcome.Ignored,
                recordKey(LiveKeyMap.KEYCODE_DPAD_DOWN, paused, button, subtitlesVisible = true, fullQualityVisible = true),
            )
            assertEquals(
                "$button Back",
                LivePlayerKeyOutcome.LeavePauseBar,
                recordKey(LIVE_PLAYER_KEYCODE_BACK, behindLive, button, subtitlesVisible = true, fullQualityVisible = true),
            )
        }
    }

    @Test
    fun okPressesEachPauseBarButtonAndChannelKeysStillZap() {
        assertEquals(
            LivePlayerKeyOutcome.GoLive,
            recordKey(LiveKeyMap.KEYCODE_DPAD_CENTER, paused, LivePauseBarButton.GoLive, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.PressRecord,
            recordKey(LiveKeyMap.KEYCODE_DPAD_CENTER, paused, LivePauseBarButton.Record, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.OpenAudio,
            recordKey(LiveKeyMap.KEYCODE_DPAD_CENTER, paused, LivePauseBarButton.Audio, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.OpenSubtitles,
            recordKey(LiveKeyMap.KEYCODE_DPAD_CENTER, paused, LivePauseBarButton.Subtitles, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.PlayFullQuality,
            recordKey(LiveKeyMap.KEYCODE_DPAD_CENTER, paused, LivePauseBarButton.FullQuality, subtitlesVisible = true, fullQualityVisible = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.PlayFullQuality,
            recordKey(LiveKeyMap.KEYCODE_ENTER, paused, LivePauseBarButton.FullQuality, subtitlesVisible = true, fullQualityVisible = true),
        )
        LivePauseBarButton.entries.forEach { button ->
            assertEquals(
                "$button channel down",
                LivePlayerKeyOutcome.Zap(ZapDirection.DOWN),
                recordKey(LiveKeyMap.KEYCODE_CHANNEL_DOWN, paused, button, subtitlesVisible = true, fullQualityVisible = true),
            )
            assertEquals(
                "$button channel up",
                LivePlayerKeyOutcome.Zap(ZapDirection.UP),
                recordKey(LiveKeyMap.KEYCODE_CHANNEL_UP, paused, button, subtitlesVisible = true, fullQualityVisible = true),
            )
        }
    }

    /** A key with the record button on screen and, while paused or behind live, the pause bar up. */
    private fun recordKey(
        keyCode: Int,
        timeshift: LiveTimeshift,
        focusedButton: LivePauseBarButton? = null,
        subtitlesVisible: Boolean = false,
        fullQualityVisible: Boolean = false,
    ): LivePlayerKeyOutcome =
        livePlayerKeyOutcome(
            keyCode,
            digitsPending = false,
            timeshift = timeshift,
            pauseBarVisible = timeshift is LiveTimeshift.Paused || timeshift is LiveTimeshift.BehindLive,
            focusedPauseBarButton = focusedButton,
            recordVisible = true,
            subtitlesVisible = subtitlesVisible,
            fullQualityVisible = fullQualityVisible,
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
