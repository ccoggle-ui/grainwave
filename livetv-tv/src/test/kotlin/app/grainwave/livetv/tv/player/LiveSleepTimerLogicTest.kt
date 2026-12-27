// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.sleep.LiveSleepTimerChoice
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.sleep.WatchedProgramme
import app.grainwave.livetv.tv.LiveTvScreen
import app.grainwave.livetv.zap.LiveKeyMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSleepTimerLogicTest {
    @Test
    fun okKeyDownDismissesWarningAndConsumesRepeatsAndKeyUpEvenAfterWarningClears() {
        listOf(
            LiveKeyMap.KEYCODE_DPAD_CENTER,
            LiveKeyMap.KEYCODE_ENTER,
            LIVE_SLEEP_TIMER_KEYCODE_NUMPAD_ENTER,
        ).forEach { okKey ->
            val guard = SleepTimerWarningKeyGuard()

            assertEquals(
                "key $okKey down",
                SleepTimerWarningKeyOutcome.KeepWatching,
                guard.onKeyEvent(
                    keyCode = okKey,
                    isKeyDown = true,
                    isKeyUp = false,
                    isRepeat = false,
                    warningInteractive = true,
                ),
            )
            // keepWatching() turns the timer off immediately, so warningInteractive is now false.
            assertEquals(
                "key $okKey repeat",
                SleepTimerWarningKeyOutcome.Consume,
                guard.onKeyEvent(
                    keyCode = okKey,
                    isKeyDown = true,
                    isKeyUp = false,
                    isRepeat = true,
                    warningInteractive = false,
                ),
            )
            assertEquals(
                "key $okKey up",
                SleepTimerWarningKeyOutcome.Consume,
                guard.onKeyEvent(
                    keyCode = okKey,
                    isKeyDown = false,
                    isKeyUp = true,
                    isRepeat = false,
                    warningInteractive = false,
                ),
            )
            // The next OK press passes through normally once the warning is gone.
            assertEquals(
                "key $okKey next down",
                SleepTimerWarningKeyOutcome.PassThrough,
                guard.onKeyEvent(
                    keyCode = okKey,
                    isKeyDown = true,
                    isKeyUp = false,
                    isRepeat = false,
                    warningInteractive = false,
                ),
            )
        }
    }

    @Test
    fun nonOkKeysKeepWorkingWhileWarningIsInteractive() {
        val guard = SleepTimerWarningKeyGuard()
        val otherKeys = listOf(
            LiveKeyMap.KEYCODE_DPAD_UP,
            LiveKeyMap.KEYCODE_DPAD_DOWN,
            LIVE_PLAYER_KEYCODE_DPAD_LEFT,
            LIVE_PLAYER_KEYCODE_DPAD_RIGHT,
            LIVE_PLAYER_KEYCODE_BACK,
            LIVE_PLAYER_KEYCODE_MEDIA_PLAY_PAUSE,
            LiveKeyMap.KEYCODE_CHANNEL_UP,
            LiveKeyMap.KEYCODE_INFO,
        )
        otherKeys.forEach { keyCode ->
            assertEquals(
                "key $keyCode down",
                SleepTimerWarningKeyOutcome.PassThrough,
                guard.onKeyEvent(
                    keyCode = keyCode,
                    isKeyDown = true,
                    isKeyUp = false,
                    isRepeat = false,
                    warningInteractive = true,
                ),
            )
            assertEquals(
                "key $keyCode up",
                SleepTimerWarningKeyOutcome.PassThrough,
                guard.onKeyEvent(
                    keyCode = keyCode,
                    isKeyDown = false,
                    isKeyUp = true,
                    isRepeat = false,
                    warningInteractive = true,
                ),
            )
        }
    }

    @Test
    fun okPassesThroughWhenPanelIsOpenOrWarningIsAbsent() {
        val guard = SleepTimerWarningKeyGuard()
        assertEquals(
            SleepTimerWarningKeyOutcome.PassThrough,
            guard.onKeyEvent(
                keyCode = LiveKeyMap.KEYCODE_DPAD_CENTER,
                isKeyDown = true,
                isKeyUp = false,
                isRepeat = false,
                warningInteractive = false,
            ),
        )
        // An unmatched key-up arriving after a warning appeared must not be swallowed.
        assertEquals(
            SleepTimerWarningKeyOutcome.PassThrough,
            guard.onKeyEvent(
                keyCode = LiveKeyMap.KEYCODE_DPAD_CENTER,
                isKeyDown = false,
                isKeyUp = true,
                isRepeat = false,
                warningInteractive = true,
            ),
        )
    }

    @Test
    fun resetClearsConsumedKeyCode() {
        val guard = SleepTimerWarningKeyGuard()
        assertEquals(
            SleepTimerWarningKeyOutcome.KeepWatching,
            guard.onKeyEvent(
                keyCode = LiveKeyMap.KEYCODE_DPAD_CENTER,
                isKeyDown = true,
                isKeyUp = false,
                isRepeat = false,
                warningInteractive = true,
            ),
        )
        guard.reset()
        assertEquals(
            SleepTimerWarningKeyOutcome.PassThrough,
            guard.onKeyEvent(
                keyCode = LiveKeyMap.KEYCODE_DPAD_CENTER,
                isKeyDown = false,
                isKeyUp = true,
                isRepeat = false,
                warningInteractive = false,
            ),
        )
    }

    @Test
    fun warningVisibilityAndInteractivityRespectRecordingsAndOpenPanels() {
        val warningState = LiveSleepTimerState.Running(
            choice = LiveSleepTimerChoice.Minutes(15),
            deadlineElapsedMs = 30_000L,
            pausedRemainingMs = null,
            warning = true,
        )
        val quietState = warningState.copy(warning = false)

        assertTrue(shouldOfferSleepTimer(playingRecording = false))
        assertFalse(shouldOfferSleepTimer(playingRecording = true))

        assertTrue(isSleepTimerWarningVisible(warningState, playingRecording = false))
        assertFalse(isSleepTimerWarningVisible(warningState, playingRecording = true))
        assertFalse(isSleepTimerWarningVisible(quietState, playingRecording = false))
        assertFalse(isSleepTimerWarningVisible(LiveSleepTimerState.Off, playingRecording = false))

        assertTrue(isSleepTimerWarningInteractive(warningState, playingRecording = false, otherPanelOpen = false))
        assertFalse(isSleepTimerWarningInteractive(warningState, playingRecording = false, otherPanelOpen = true))
        assertFalse(isSleepTimerWarningInteractive(warningState, playingRecording = true, otherPanelOpen = false))
    }

    @Test
    fun remainingDisplayUsesSecondsInWarningWindowAndRoundsMinutesUpAboveIt() {
        assertEquals(SleepTimerRemainingDisplay.Seconds(1), sleepTimerRemainingDisplay(0L))
        assertEquals(SleepTimerRemainingDisplay.Seconds(1), sleepTimerRemainingDisplay(1L))
        assertEquals(SleepTimerRemainingDisplay.Seconds(45), sleepTimerRemainingDisplay(44_200L))
        assertEquals(SleepTimerRemainingDisplay.Seconds(60), sleepTimerRemainingDisplay(60_000L))

        assertEquals(SleepTimerRemainingDisplay.Minutes(2), sleepTimerRemainingDisplay(60_001L))
        assertEquals(SleepTimerRemainingDisplay.Minutes(15), sleepTimerRemainingDisplay(15 * 60_000L))
        assertEquals(SleepTimerRemainingDisplay.Minutes(59), sleepTimerRemainingDisplay(59 * 60_000L))
        assertEquals(SleepTimerRemainingDisplay.Hours(1), sleepTimerRemainingDisplay(60 * 60_000L))
        assertEquals(SleepTimerRemainingDisplay.HoursMinutes(1, 30), sleepTimerRemainingDisplay(90 * 60_000L))
    }

    @Test
    fun pickerOptionsIncludeOffFivePresetsAndConditionalEndOfProgramme() {
        val programme = WatchedProgramme(
            id = "p1",
            title = "Evening News",
            startUtcMs = 1_000L,
            endUtcMs = 3_601_000L,
        )

        val withoutProgramme = buildSleepTimerOptionSpecs(LiveSleepTimerState.Off, watchedProgramme = null)
        assertEquals(6, withoutProgramme.size)
        assertTrue((withoutProgramme[0] as SleepTimerOptionSpec.Off).selected)
        assertEquals(
            listOf(15, 30, 45, 60, 90),
            withoutProgramme.drop(1).map { (it as SleepTimerOptionSpec.Minutes).minutes },
        )

        val withProgramme = buildSleepTimerOptionSpecs(
            state = LiveSleepTimerState.Running(
                choice = LiveSleepTimerChoice.Minutes(30),
                deadlineElapsedMs = 1_800_000L,
                pausedRemainingMs = null,
                warning = false,
            ),
            watchedProgramme = programme,
        )
        assertEquals(7, withProgramme.size)
        assertFalse(withProgramme[0].selected)
        assertTrue(withProgramme.filterIsInstance<SleepTimerOptionSpec.Minutes>().first { it.minutes == 30 }.selected)
        val endSpec = withProgramme.last() as SleepTimerOptionSpec.EndOfProgramme
        assertEquals(programme, endSpec.programme)
        assertFalse(endSpec.selected)

        val activeEndWithoutGuide = buildSleepTimerOptionSpecs(
            state = LiveSleepTimerState.Running(
                choice = LiveSleepTimerChoice.EndOfProgramme,
                deadlineElapsedMs = 600_000L,
                pausedRemainingMs = null,
                warning = false,
                channelId = 7,
            ),
            watchedProgramme = null,
        )
        assertEquals(7, activeEndWithoutGuide.size)
        assertTrue((activeEndWithoutGuide.last() as SleepTimerOptionSpec.EndOfProgramme).selected)
    }

    @Test
    fun newOkPressWorksWhenTheFirstReleaseNeverArrived() {
        val guard = SleepTimerWarningKeyGuard()
        fun press(warningInteractive: Boolean) = guard.onKeyEvent(
            keyCode = LiveKeyMap.KEYCODE_DPAD_CENTER,
            isKeyDown = true,
            isKeyUp = false,
            isRepeat = false,
            warningInteractive = warningInteractive,
        )
        assertEquals(SleepTimerWarningKeyOutcome.KeepWatching, press(warningInteractive = true))
        assertEquals(SleepTimerWarningKeyOutcome.PassThrough, press(warningInteractive = false))
    }

    @Test
    fun playbackMoveTransitionsKeepTimerWhileNonPlaybackDestinationsEndIt() {
        val playbackSurfaces =
            listOf(LiveTvScreen.Guide, LiveTvScreen.Player, LiveTvScreen.MultiView, LiveTvScreen.Search)
        for (from in playbackSurfaces) {
            for (to in playbackSurfaces) {
                assertFalse("$from -> $to", shouldEndSleepTimerOnScreenChange(from, to))
            }
        }

        val nonPlaybackScreens = LiveTvScreen.entries.filter { it !in playbackSurfaces }
        for (from in playbackSurfaces) {
            for (to in nonPlaybackScreens) {
                assertTrue("$from -> $to", shouldEndSleepTimerOnScreenChange(from, to))
            }
        }
        assertFalse(shouldEndSleepTimerOnScreenChange(LiveTvScreen.Sports, LiveTvScreen.Player))
        assertFalse(shouldEndSleepTimerOnScreenChange(LiveTvScreen.Sports, LiveTvScreen.SportsGame))
    }

    @Test
    fun disposeAndGuidePreviewSuppressionRules() {
        assertTrue(shouldClearSleepTimerOnDispose(isChangingConfigurations = false))
        assertFalse(shouldClearSleepTimerOnDispose(isChangingConfigurations = true))

        assertFalse(
            shouldSuppressGuidePreview(
                showProScreen = false,
                hostStarted = true,
                pendingMultiView = false,
                suppressPreviewUntilKey = false,
            ),
        )
        assertTrue(
            shouldSuppressGuidePreview(
                showProScreen = false,
                hostStarted = true,
                pendingMultiView = false,
                suppressPreviewUntilKey = true,
            ),
        )
    }
}
