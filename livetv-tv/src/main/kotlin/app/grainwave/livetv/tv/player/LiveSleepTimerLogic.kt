// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.sleep.LiveSleepTimerChoice
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.sleep.WatchedProgramme
import app.grainwave.livetv.tv.LiveTvScreen
import app.grainwave.livetv.zap.LiveKeyMap

/** `android.view.KeyEvent.KEYCODE_NUMPAD_ENTER`, kept as a plain Int for JVM tests. */
internal const val LIVE_SLEEP_TIMER_KEYCODE_NUMPAD_ENTER: Int = 160

private const val SECOND_MS: Long = 1_000L
private const val MINUTE_MS: Long = 60_000L
private const val MINUTES_PER_HOUR: Int = 60

/** True for remote OK/Select/Enter keycodes that confirm "Keep watching" during the sleep warning. */
internal fun isSleepTimerOkKey(keyCode: Int): Boolean =
    keyCode == LiveKeyMap.KEYCODE_DPAD_CENTER ||
        keyCode == LiveKeyMap.KEYCODE_ENTER ||
        keyCode == LIVE_SLEEP_TIMER_KEYCODE_NUMPAD_ENTER

/** What a key event does against the sleep-timer warning interceptor. */
internal enum class SleepTimerWarningKeyOutcome {
    /** Initial OK press while the warning is interactive: dismiss timer and consume event. */
    KeepWatching,

    /** Auto-repeat or release of the OK press that dismissed the warning: consume without acting again. */
    Consume,

    /** Not owned by the sleep-timer warning: let normal key handling run. */
    PassThrough,
}

/**
 * Consumes an OK press across both key-down (including auto-repeats) and key-up when the viewer
 * presses OK to "Keep watching" during the sleep-timer warning.
 *
 * Turning the timer off on key-down clears the warning immediately, so [consumedKeyCode] stays set
 * until the matching key-up arrives; otherwise the key-up would leak to controls underneath
 * (clickable buttons on the pause bar or error card, or multi-view's mini-guide open on key-up).
 */
internal class SleepTimerWarningKeyGuard {
    private var consumedKeyCode: Int? = null

    fun onKeyEvent(
        keyCode: Int,
        isKeyDown: Boolean,
        isKeyUp: Boolean,
        isRepeat: Boolean,
        warningInteractive: Boolean,
    ): SleepTimerWarningKeyOutcome {
        val activeConsumed = consumedKeyCode
        if (activeConsumed != null && keyCode == activeConsumed) {
            if (isKeyUp) {
                consumedKeyCode = null
            }
            if (isKeyUp || isRepeat) return SleepTimerWarningKeyOutcome.Consume
            // A new press: the release of the first one went to another window.
            consumedKeyCode = null
        }
        if (isKeyDown && !isRepeat && warningInteractive && isSleepTimerOkKey(keyCode)) {
            consumedKeyCode = keyCode
            return SleepTimerWarningKeyOutcome.KeepWatching
        }
        return SleepTimerWarningKeyOutcome.PassThrough
    }

    fun reset() {
        consumedKeyCode = null
    }
}

/** Whether the Live TV sleep timer option is offered (withheld while playing a DVR recording). */
internal fun shouldOfferSleepTimer(playingRecording: Boolean): Boolean = !playingRecording

/** Whether the one-minute sleep-timer warning should be shown on screen. */
internal fun isSleepTimerWarningVisible(
    state: LiveSleepTimerState,
    playingRecording: Boolean,
): Boolean = !playingRecording && (state as? LiveSleepTimerState.Running)?.warning == true

/** Whether pressing OK right now means "Keep watching" (warning shown and no other panel open). */
internal fun isSleepTimerWarningInteractive(
    state: LiveSleepTimerState,
    playingRecording: Boolean,
    otherPanelOpen: Boolean,
): Boolean = !otherPanelOpen && isSleepTimerWarningVisible(state, playingRecording)

/** Display bucket for the remaining countdown on a minutes sleep timer. */
internal sealed interface SleepTimerRemainingDisplay {
    data class HoursMinutes(
        val hours: Int,
        val minutes: Int,
    ) : SleepTimerRemainingDisplay

    data class Hours(
        val hours: Int,
    ) : SleepTimerRemainingDisplay

    data class Minutes(
        val minutes: Int,
    ) : SleepTimerRemainingDisplay

    data class Seconds(
        val seconds: Int,
    ) : SleepTimerRemainingDisplay
}

/**
 * Formats [remainingMs] for the compact mini-guide / tile-actions readout.
 *
 * At or under one minute (the warning window) this switches to seconds (60s down to 1s); above one
 * minute it rounds up to whole minutes so a newly selected 30-minute timer reads "30 min" instead
 * of "29 min".
 */
internal fun sleepTimerRemainingDisplay(remainingMs: Long): SleepTimerRemainingDisplay {
    val safeMs = remainingMs.coerceAtLeast(0L)
    if (safeMs <= MINUTE_MS) {
        return SleepTimerRemainingDisplay.Seconds(sleepTimerWarningSeconds(safeMs))
    }
    val totalMinutes = ((safeMs + MINUTE_MS - 1L) / MINUTE_MS).toInt()
    val hours = totalMinutes / MINUTES_PER_HOUR
    val minutes = totalMinutes % MINUTES_PER_HOUR
    return when {
        hours > 0 && minutes > 0 -> SleepTimerRemainingDisplay.HoursMinutes(hours = hours, minutes = minutes)
        hours > 0 -> SleepTimerRemainingDisplay.Hours(hours = hours)
        else -> SleepTimerRemainingDisplay.Minutes(minutes = totalMinutes)
    }
}

/** Whole seconds shown in the one-minute warning banner (clamped to 1..60 while running). */
internal fun sleepTimerWarningSeconds(remainingMs: Long): Int =
    ((remainingMs.coerceAtLeast(0L) + SECOND_MS - 1L) / SECOND_MS).coerceIn(1L, 60L).toInt()

/** One row in the TV sleep-timer option sheet. */
internal sealed interface SleepTimerOptionSpec {
    val key: String
    val selected: Boolean

    data class Off(
        override val selected: Boolean,
    ) : SleepTimerOptionSpec {
        override val key: String = KEY

        companion object {
            const val KEY: String = "off"
        }
    }

    data class Minutes(
        val minutes: Int,
        override val selected: Boolean,
    ) : SleepTimerOptionSpec {
        override val key: String = "minutes_$minutes"
    }

    data class EndOfProgramme(
        val programme: WatchedProgramme?,
        override val selected: Boolean,
    ) : SleepTimerOptionSpec {
        override val key: String = KEY

        companion object {
            const val KEY: String = "end_of_programme"
        }
    }
}

/**
 * Builds the option list for the TV sleep-timer sheet: Off, the five minute presets, and
 * "End of programme" when [watchedProgramme] is available (or already selected).
 */
internal fun buildSleepTimerOptionSpecs(
    state: LiveSleepTimerState,
    watchedProgramme: WatchedProgramme?,
): List<SleepTimerOptionSpec> {
    val activeChoice = (state as? LiveSleepTimerState.Running)?.choice
    return buildList {
        add(SleepTimerOptionSpec.Off(selected = state is LiveSleepTimerState.Off))
        for (minutes in LiveSleepTimerChoice.PRESET_MINUTES) {
            add(
                SleepTimerOptionSpec.Minutes(
                    minutes = minutes,
                    selected = activeChoice == LiveSleepTimerChoice.Minutes(minutes),
                ),
            )
        }
        val endOfProgrammeActive = activeChoice == LiveSleepTimerChoice.EndOfProgramme
        if (watchedProgramme != null || endOfProgrammeActive) {
            add(
                SleepTimerOptionSpec.EndOfProgramme(
                    programme = watchedProgramme,
                    selected = endOfProgrammeActive,
                ),
            )
        }
    }
}

/**
 * True when switching Live TV screens from [from] to [to] leaves Live TV playback surfaces
 * (fullscreen player, guide preview, multi-view) for a non-playback destination and should call
 * `LiveSleepTimer.onPlaybackEnded()`.
 *
 * Transitions among [LiveTvScreen.Guide], [LiveTvScreen.Player], and [LiveTvScreen.MultiView] only
 * move playback and must keep the timer running. [LiveTvScreen.Search] is a way to change channel, so
 * it keeps the timer as well.
 */
internal fun shouldEndSleepTimerOnScreenChange(
    from: LiveTvScreen,
    to: LiveTvScreen,
): Boolean =
    from.keepsSleepTimer() && !to.keepsSleepTimer()

private fun LiveTvScreen.keepsSleepTimer(): Boolean =
    this == LiveTvScreen.Guide || this == LiveTvScreen.Player || this == LiveTvScreen.MultiView ||
        this == LiveTvScreen.Search

/**
 * True when leaving `LiveTvHome` composition means the viewer left Live TV for good (switching
 * tabs, starting a film/show, or closing the activity), not an Activity configuration change.
 */
internal fun shouldClearSleepTimerOnDispose(isChangingConfigurations: Boolean): Boolean = !isChangingConfigurations

/** True when the guide preview must stay stopped and not tune a stream. */
internal fun shouldSuppressGuidePreview(
    showProScreen: Boolean,
    hostStarted: Boolean,
    pendingMultiView: Boolean,
    suppressPreviewUntilKey: Boolean,
): Boolean = showProScreen || !hostStarted || pendingMultiView || suppressPreviewUntilKey
