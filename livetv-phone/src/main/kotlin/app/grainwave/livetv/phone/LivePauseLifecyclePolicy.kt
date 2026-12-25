// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveTimeshift

/**
 * True while live-pause timeshift is active and should publish a phone media session and
 * notification. Ordinary live playback, recordings, unavailable channels, and lost sessions do not.
 */
internal fun LiveTimeshift.shouldPublishMediaSession(): Boolean = when (this) {
    is LiveTimeshift.Switching,
    is LiveTimeshift.Paused,
    is LiveTimeshift.BehindLive,
    -> true
    LiveTimeshift.Unavailable,
    LiveTimeshift.Live,
    is LiveTimeshift.Lost,
    -> false
}

/** What [LivePlayerPhoneActivity.onStop] should do for a non-finishing, non-PiP live session. */
internal enum class LiveStopAction {
    /** Stop playback and remember the active channel to retune on the next [onStart]. */
    STOP_AND_REMEMBER,

    /** Already paused: keep the timeshift session alive as it is. */
    KEEP_PAUSE,

    /**
     * Keep the timeshift session alive, but call holdPause() first: a play press from before the stop
     * no longer counts, and a hand-over that fails now stays paused. Only a later press starts sound.
     */
    HOLD_PAUSE,
}

/**
 * Pure [LivePlayerPhoneActivity.onStop] policy for live TV (when the activity is neither finishing
 * nor in PiP nor playing a recording).
 */
internal fun decideLiveOnStop(timeshift: LiveTimeshift): LiveStopAction = when (timeshift) {
    is LiveTimeshift.Paused -> LiveStopAction.KEEP_PAUSE
    is LiveTimeshift.Switching,
    is LiveTimeshift.BehindLive,
    -> LiveStopAction.HOLD_PAUSE
    LiveTimeshift.Live,
    LiveTimeshift.Unavailable,
    is LiveTimeshift.Lost,
    -> LiveStopAction.STOP_AND_REMEMBER
}

/**
 * True when a pause kept across [LivePlayerPhoneActivity.onStop] has turned back into live TV, which
 * has no notification to stop it with and so must not play on behind a stopped activity.
 *
 * A lost pause has already stopped the player and keeps its message for when the viewer returns.
 */
internal fun mustStopWhileActivityStopped(timeshift: LiveTimeshift): Boolean = when (timeshift) {
    LiveTimeshift.Live,
    LiveTimeshift.Unavailable,
    -> true
    is LiveTimeshift.Switching,
    is LiveTimeshift.Paused,
    is LiveTimeshift.BehindLive,
    is LiveTimeshift.Lost,
    -> false
}

/** What [LivePlayerPhoneActivity.onStart] should do for a non-PiP live session. */
internal sealed interface LiveStartAction {
    /** Nothing extra to do (initial start, already live, or session lost while stopped). */
    data object None : LiveStartAction

    /** Retune [channel] after playback was stopped in [onStop]. */
    data class Retune(
        val channel: LiveChannel,
    ) : LiveStartAction

    /** Keep the active timeshift session without retuning and reattach the video surface. */
    data object ReattachTimeshift : LiveStartAction
}

/**
 * Pure [LivePlayerPhoneActivity.onStart] policy for live TV (when the activity has begun, is not
 * released, is not in PiP, and is not playing a recording).
 */
internal fun decideLiveOnStart(
    timeshift: LiveTimeshift,
    stoppedLiveChannel: LiveChannel?,
    keptPauseAcrossStop: Boolean,
): LiveStartAction = when (timeshift) {
    is LiveTimeshift.Switching,
    is LiveTimeshift.Paused,
    is LiveTimeshift.BehindLive,
    -> if (keptPauseAcrossStop) LiveStartAction.ReattachTimeshift else LiveStartAction.None
    is LiveTimeshift.Lost -> LiveStartAction.None
    LiveTimeshift.Live,
    LiveTimeshift.Unavailable,
    -> if (stoppedLiveChannel != null) LiveStartAction.Retune(stoppedLiveChannel) else LiveStartAction.None
}
