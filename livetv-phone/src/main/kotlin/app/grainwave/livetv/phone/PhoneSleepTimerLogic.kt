// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.sleep.LiveSleepTimerChoice
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.sleep.WatchedProgramme

private const val SECOND_MS: Long = 1_000L
private const val MINUTE_MS: Long = 60_000L
private const val MIN_TICK_DELAY_MS: Long = 100L
private const val MINUTES_PER_HOUR: Int = 60

private const val WARNING_STACK_MIN_WIDTH_DP: Float = 480f
private const val WARNING_STACK_FONT_SCALE: Float = 1.4f

/** Remaining time broken down for compact and spoken sleep-timer readouts. */
internal sealed interface SleepTimerRemaining {
    data class Seconds(val seconds: Int) : SleepTimerRemaining

    data class Minutes(val hours: Int, val minutes: Int) : SleepTimerRemaining
}

/** What the player's sleep-timer option pill displays right now. */
internal sealed interface SleepTimerEntryDisplay {
    data object Off : SleepTimerEntryDisplay

    data class Countdown(val remaining: SleepTimerRemaining) : SleepTimerEntryDisplay

    data class EndOfProgramme(val paused: Boolean) : SleepTimerEntryDisplay
}

/** True when the live player should expose the sleep timer option and sheet. */
internal fun showsSleepTimerOption(
    isRecording: Boolean,
    isCasting: Boolean,
): Boolean = !isRecording && !isCasting

/** True when the one-minute sleep timer warning should be drawn over the player. */
internal fun showsSleepTimerWarning(
    state: LiveSleepTimerState,
    isRecording: Boolean,
    isCasting: Boolean,
    inPipMode: Boolean,
): Boolean =
    showsSleepTimerOption(isRecording = isRecording, isCasting = isCasting) &&
        !inPipMode &&
        state is LiveSleepTimerState.Running &&
        state.warning

/**
 * True when the sleep timer sheet should offer "End of programme": either guide data covers the
 * watched position on the current channel, or "End of programme" is already active.
 */
internal fun shouldOfferEndOfProgramme(
    watchedProgramme: WatchedProgramme?,
    currentState: LiveSleepTimerState,
    previewsOther: Boolean,
): Boolean {
    if (previewsOther) return false
    if (watchedProgramme != null) return true
    return (currentState as? LiveSleepTimerState.Running)?.choice == LiveSleepTimerChoice.EndOfProgramme
}

/**
 * True when [LivePlayerPhoneActivity] stopping in PiP or while finishing represents the viewer
 * ending Live TV playback (rather than a PiP replacement, a recording, a config change, or a
 * teardown that has already run).
 */
internal fun shouldEndSleepTimerOnStopFinish(
    begun: Boolean,
    released: Boolean,
    isRecording: Boolean,
    isChangingConfigurations: Boolean,
): Boolean = begun && !released && !isRecording && !isChangingConfigurations

/**
 * True when the screen should tick its own sleep timer readout. The core timer does not tick;
 * the UI ticks only while a surface displaying the readout is visible and counting down.
 */
internal fun shouldTickSleepTimerReadout(
    state: LiveSleepTimerState,
    inPipMode: Boolean,
    controlsVisible: Boolean,
    sheetVisible: Boolean,
): Boolean =
    !inPipMode &&
        state is LiveSleepTimerState.Running &&
        !state.paused &&
        (controlsVisible || sheetVisible || state.warning)

/** Rounds [remainingMs] up to the displayed unit: seconds below 1 minute, whole minutes above. */
internal fun sleepTimerRemainingFromMs(remainingMs: Long): SleepTimerRemaining {
    if (remainingMs <= 0L) return SleepTimerRemaining.Seconds(0)
    val totalSeconds = ((remainingMs + SECOND_MS - 1L) / SECOND_MS).toInt()
    if (totalSeconds < 60) return SleepTimerRemaining.Seconds(totalSeconds)
    val totalMinutes = (totalSeconds + 59) / 60
    return SleepTimerRemaining.Minutes(
        hours = totalMinutes / MINUTES_PER_HOUR,
        minutes = totalMinutes % MINUTES_PER_HOUR,
    )
}

/**
 * Delay until [sleepTimerRemainingFromMs] changes its displayed value, so the UI ticker only wakes
 * when the visible text actually changes.
 */
internal fun nextSleepTimerTickDelayMs(remainingMs: Long): Long {
    if (remainingMs <= 0L) return SECOND_MS
    if (remainingMs <= MINUTE_MS) {
        val shownSeconds = (remainingMs + SECOND_MS - 1L) / SECOND_MS
        val nextBoundaryMs = (shownSeconds - 1L) * SECOND_MS
        return (remainingMs - nextBoundaryMs).coerceAtLeast(MIN_TICK_DELAY_MS)
    }
    val shownMinutes = (remainingMs + MINUTE_MS - 1L) / MINUTE_MS
    val nextBoundaryMs = (shownMinutes - 1L) * MINUTE_MS
    return (remainingMs - nextBoundaryMs).coerceAtLeast(MIN_TICK_DELAY_MS)
}

/** Resolves what the sleep timer pill displays from [state] and the ticked [remainingMs]. */
internal fun sleepTimerEntryDisplay(
    state: LiveSleepTimerState,
    remainingMs: Long,
): SleepTimerEntryDisplay = when (state) {
    LiveSleepTimerState.Off -> SleepTimerEntryDisplay.Off
    is LiveSleepTimerState.Running -> when (state.choice) {
        is LiveSleepTimerChoice.Minutes ->
            SleepTimerEntryDisplay.Countdown(sleepTimerRemainingFromMs(remainingMs))
        LiveSleepTimerChoice.EndOfProgramme ->
            SleepTimerEntryDisplay.EndOfProgramme(paused = state.paused)
    }
}

/** True when [choice] (or `null` for Off) is currently active in [state]. */
internal fun isSleepTimerChoiceSelected(
    state: LiveSleepTimerState,
    choice: LiveSleepTimerChoice?,
): Boolean = when (choice) {
    null -> state is LiveSleepTimerState.Off
    else -> (state as? LiveSleepTimerState.Running)?.choice == choice
}

/**
 * True when the warning card should stack its message above the "Keep watching" button so both stay
 * readable and tappable on narrow windows or at large text sizes (such as 200% font scale).
 */
internal fun shouldStackSleepWarningLayout(
    windowWidthDp: Float,
    fontScale: Float,
): Boolean = windowWidthDp < WARNING_STACK_MIN_WIDTH_DP || fontScale >= WARNING_STACK_FONT_SCALE
