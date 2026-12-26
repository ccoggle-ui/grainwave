// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.sleep.LiveSleepTimerChoice
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.sleep.WatchedProgramme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSleepTimerLogicTest {
    private val sampleProgramme = WatchedProgramme(
        id = "prog-1",
        title = "Evening News",
        startUtcMs = 1_765_000_000_000L,
        endUtcMs = 1_765_001_800_000L,
    )

    private fun runningMinutes(
        minutes: Int = 15,
        warning: Boolean = false,
        deadlineElapsedMs: Long = 100_000L,
    ): LiveSleepTimerState.Running = LiveSleepTimerState.Running(
        choice = LiveSleepTimerChoice.Minutes(minutes),
        deadlineElapsedMs = deadlineElapsedMs,
        pausedRemainingMs = null,
        warning = warning,
    )

    private fun runningEndOfProgramme(
        paused: Boolean = false,
        warning: Boolean = false,
    ): LiveSleepTimerState.Running = LiveSleepTimerState.Running(
        choice = LiveSleepTimerChoice.EndOfProgramme,
        deadlineElapsedMs = if (paused) null else 100_000L,
        pausedRemainingMs = if (paused) 600_000L else null,
        warning = warning,
        channelId = 42,
    )

    @Test
    fun sleepTimerOptionHiddenForRecordingsAndWhileCasting() {
        assertTrue(showsSleepTimerOption(isRecording = false, isCasting = false))
        assertFalse(showsSleepTimerOption(isRecording = true, isCasting = false))
        assertFalse(showsSleepTimerOption(isRecording = false, isCasting = true))
        assertFalse(showsSleepTimerOption(isRecording = true, isCasting = true))
    }

    @Test
    fun sleepTimerWarningShowsOnlyWhenWarningActiveOutsidePipRecordingAndCasting() {
        val warningState = runningMinutes(warning = true)
        val quietState = runningMinutes(warning = false)

        assertTrue(
            showsSleepTimerWarning(
                state = warningState,
                isRecording = false,
                isCasting = false,
                inPipMode = false,
            ),
        )
        assertFalse(
            showsSleepTimerWarning(
                state = warningState,
                isRecording = false,
                isCasting = false,
                inPipMode = true,
            ),
        )
        assertFalse(
            showsSleepTimerWarning(
                state = quietState,
                isRecording = false,
                isCasting = false,
                inPipMode = false,
            ),
        )
        assertFalse(
            showsSleepTimerWarning(
                state = LiveSleepTimerState.Off,
                isRecording = false,
                isCasting = false,
                inPipMode = false,
            ),
        )
        assertFalse(
            showsSleepTimerWarning(
                state = warningState,
                isRecording = true,
                isCasting = false,
                inPipMode = false,
            ),
        )
        assertFalse(
            showsSleepTimerWarning(
                state = warningState,
                isRecording = false,
                isCasting = true,
                inPipMode = false,
            ),
        )
    }

    @Test
    fun endOfProgrammeOfferedWithGuideDataOrWhileAlreadySelected() {
        assertTrue(
            shouldOfferEndOfProgramme(
                watchedProgramme = sampleProgramme,
                currentState = LiveSleepTimerState.Off,
                previewsOther = false,
            ),
        )
        assertFalse(
            shouldOfferEndOfProgramme(
                watchedProgramme = null,
                currentState = LiveSleepTimerState.Off,
                previewsOther = false,
            ),
        )
        assertFalse(
            shouldOfferEndOfProgramme(
                watchedProgramme = null,
                currentState = runningMinutes(),
                previewsOther = false,
            ),
        )
        assertTrue(
            shouldOfferEndOfProgramme(
                watchedProgramme = null,
                currentState = runningEndOfProgramme(),
                previewsOther = false,
            ),
        )
        assertFalse(
            shouldOfferEndOfProgramme(
                watchedProgramme = sampleProgramme,
                currentState = LiveSleepTimerState.Off,
                previewsOther = true,
            ),
        )
    }

    @Test
    fun stopFinishEndsSleepTimerOnlyForViewerExitNotReplacementOrConfigChange() {
        assertTrue(
            shouldEndSleepTimerOnStopFinish(
                begun = true,
                released = false,
                isRecording = false,
                isChangingConfigurations = false,
            ),
        )
        // Replacement activity or Fired already called releasePlayerOnce().
        assertFalse(
            shouldEndSleepTimerOnStopFinish(
                begun = true,
                released = true,
                isRecording = false,
                isChangingConfigurations = false,
            ),
        )
        assertFalse(
            shouldEndSleepTimerOnStopFinish(
                begun = true,
                released = false,
                isRecording = true,
                isChangingConfigurations = false,
            ),
        )
        assertFalse(
            shouldEndSleepTimerOnStopFinish(
                begun = true,
                released = false,
                isRecording = false,
                isChangingConfigurations = true,
            ),
        )
        assertFalse(
            shouldEndSleepTimerOnStopFinish(
                begun = false,
                released = false,
                isRecording = false,
                isChangingConfigurations = false,
            ),
        )
    }

    @Test
    fun readoutTicksOnlyWhileVisibleRunningAndNotPaused() {
        val running = runningMinutes(warning = false)
        val warning = runningMinutes(warning = true)
        val paused = runningEndOfProgramme(paused = true)

        assertTrue(shouldTickSleepTimerReadout(running, inPipMode = false, controlsVisible = true, sheetVisible = false))
        assertTrue(shouldTickSleepTimerReadout(running, inPipMode = false, controlsVisible = false, sheetVisible = true))
        assertTrue(shouldTickSleepTimerReadout(warning, inPipMode = false, controlsVisible = false, sheetVisible = false))

        assertFalse(shouldTickSleepTimerReadout(running, inPipMode = false, controlsVisible = false, sheetVisible = false))
        assertFalse(shouldTickSleepTimerReadout(running, inPipMode = true, controlsVisible = true, sheetVisible = true))
        assertFalse(shouldTickSleepTimerReadout(warning, inPipMode = true, controlsVisible = false, sheetVisible = false))
        assertFalse(shouldTickSleepTimerReadout(paused, inPipMode = false, controlsVisible = true, sheetVisible = true))
        assertFalse(shouldTickSleepTimerReadout(LiveSleepTimerState.Off, inPipMode = false, controlsVisible = true, sheetVisible = true))
    }

    @Test
    fun remainingTimeFormatsSecondsBelowOneMinuteAndMinutesAbove() {
        assertEquals(SleepTimerRemaining.Seconds(0), sleepTimerRemainingFromMs(0L))
        assertEquals(SleepTimerRemaining.Seconds(0), sleepTimerRemainingFromMs(-500L))
        assertEquals(SleepTimerRemaining.Seconds(1), sleepTimerRemainingFromMs(1L))
        assertEquals(SleepTimerRemaining.Seconds(1), sleepTimerRemainingFromMs(1_000L))
        assertEquals(SleepTimerRemaining.Seconds(59), sleepTimerRemainingFromMs(59_000L))
        assertEquals(SleepTimerRemaining.Minutes(hours = 0, minutes = 1), sleepTimerRemainingFromMs(59_001L))
        assertEquals(SleepTimerRemaining.Minutes(hours = 0, minutes = 1), sleepTimerRemainingFromMs(60_000L))
        assertEquals(SleepTimerRemaining.Minutes(hours = 0, minutes = 2), sleepTimerRemainingFromMs(60_001L))
        assertEquals(SleepTimerRemaining.Minutes(hours = 0, minutes = 15), sleepTimerRemainingFromMs(900_000L))
        assertEquals(SleepTimerRemaining.Minutes(hours = 1, minutes = 0), sleepTimerRemainingFromMs(3_600_000L))
        assertEquals(SleepTimerRemaining.Minutes(hours = 1, minutes = 30), sleepTimerRemainingFromMs(5_400_000L))
    }

    @Test
    fun nextTickDelayAlignsWithDisplayedUnitBoundaries() {
        assertEquals(1_000L, nextSleepTimerTickDelayMs(0L))
        assertEquals(500L, nextSleepTimerTickDelayMs(1_500L))
        assertEquals(1_000L, nextSleepTimerTickDelayMs(59_000L))
        assertEquals(1_000L, nextSleepTimerTickDelayMs(60_000L))
        assertEquals(100L, nextSleepTimerTickDelayMs(60_001L))
        assertEquals(60_000L, nextSleepTimerTickDelayMs(840_000L))
        assertEquals(100L, nextSleepTimerTickDelayMs(840_001L))
        assertEquals(60_000L, nextSleepTimerTickDelayMs(900_000L))
    }

    @Test
    fun entryDisplayAndChoiceSelectionReflectTimerState() {
        assertEquals(SleepTimerEntryDisplay.Off, sleepTimerEntryDisplay(LiveSleepTimerState.Off, 0L))
        assertTrue(isSleepTimerChoiceSelected(LiveSleepTimerState.Off, choice = null))
        assertFalse(isSleepTimerChoiceSelected(LiveSleepTimerState.Off, LiveSleepTimerChoice.Minutes(15)))

        val fifteen = runningMinutes(minutes = 15)
        assertEquals(
            SleepTimerEntryDisplay.Countdown(SleepTimerRemaining.Minutes(hours = 0, minutes = 15)),
            sleepTimerEntryDisplay(fifteen, 900_000L),
        )
        assertTrue(isSleepTimerChoiceSelected(fifteen, LiveSleepTimerChoice.Minutes(15)))
        assertFalse(isSleepTimerChoiceSelected(fifteen, LiveSleepTimerChoice.Minutes(30)))
        assertFalse(isSleepTimerChoiceSelected(fifteen, choice = null))

        val endOfProg = runningEndOfProgramme(paused = true)
        assertEquals(
            SleepTimerEntryDisplay.EndOfProgramme(paused = true),
            sleepTimerEntryDisplay(endOfProg, 600_000L),
        )
        assertTrue(isSleepTimerChoiceSelected(endOfProg, LiveSleepTimerChoice.EndOfProgramme))
        assertFalse(isSleepTimerChoiceSelected(endOfProg, LiveSleepTimerChoice.Minutes(15)))
    }

    @Test
    fun warningStacksVerticallyOnNarrowWindowsOrLargeFontScale() {
        assertFalse(shouldStackSleepWarningLayout(windowWidthDp = 800f, fontScale = 1.0f))
        assertFalse(shouldStackSleepWarningLayout(windowWidthDp = 640f, fontScale = 1.2f))
        assertTrue(shouldStackSleepWarningLayout(windowWidthDp = 800f, fontScale = 2.0f))
        assertTrue(shouldStackSleepWarningLayout(windowWidthDp = 420f, fontScale = 1.0f))
    }
}
