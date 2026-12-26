// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

/**
 * Host-supplied hook for closing another local video player (such as Silo's solo film window)
 * before local Live TV or recording playback begins.
 *
 * Keeps `:livetv-phone` independent of `androidApp`; the phone host binds this in Koin.
 */
fun interface LiveTvOtherVideo {
    /** Ends any other local video window (saving its progress) so Live TV is the only video. */
    fun closeForLiveTv()
}

/**
 * True when [LivePlayerPhoneActivity.begin] represents a fresh playback launch that must close any
 * other video window, and false when Android only recreated an already-running Live TV activity.
 */
internal fun shouldCloseOtherVideoOnBegin(restoredFromState: Boolean): Boolean = !restoredFromState

/**
 * How [LivePlayerPhoneActivity] finishes when another video starts:
 * - [FINISH_AND_REMOVE_TASK] when this activity is the root of its own task (e.g. Android split it
 *   into a separate PiP task, or it remained in that task after expanding back to fullscreen), so
 *   no empty Live TV task lingers in Recents while `MainActivity`'s task stays untouched.
 * - [FINISH_ACTIVITY] when it shares `MainActivity`'s task (`launchMode="singleTop"`, default
 *   `taskAffinity`, launched without `FLAG_ACTIVITY_NEW_TASK`), so `MainActivity` is never removed.
 */
internal enum class LivePlayerFinishMode {
    FINISH_ACTIVITY,
    FINISH_AND_REMOVE_TASK,
}

internal fun livePlayerFinishModeForOtherVideo(isTaskRoot: Boolean): LivePlayerFinishMode =
    if (isTaskRoot) LivePlayerFinishMode.FINISH_AND_REMOVE_TASK else LivePlayerFinishMode.FINISH_ACTIVITY

/**
 * Tracks live phone player activity instances by reference identity.
 *
 * Android can destroy a previous activity seconds after a replacement opens, so removal matches by
 * identity (`===`) and [closeAll] snapshots and clears before invoking [close] to stay safe if
 * [close] detaches re-entrantly. Main thread only.
 */
internal class ActiveLivePlayerHosts<T : Any> {
    private val active = mutableListOf<T>()

    val isEmpty: Boolean get() = active.isEmpty()

    fun attach(host: T) {
        if (active.none { it === host }) {
            active.add(host)
        }
    }

    fun detach(host: T) {
        active.removeAll { it === host }
    }

    fun closeAll(close: (T) -> Unit) = closeAllExcept(keep = null, close = close)

    fun closeAllExcept(keep: T?, close: (T) -> Unit) {
        val others = active.filter { it !== keep }
        active.removeAll { it !== keep }
        others.forEach(close)
    }
}

/**
 * Entry point the host phone app calls when its own video player opens, so any open Live TV /
 * recording activity, PiP window, or backgrounded paused-live session tears down first.
 *
 * Main thread only.
 */
object LiveTvPhonePlayerWindow {
    private val hosts = ActiveLivePlayerHosts<LivePlayerPhoneActivity>()

    internal fun attach(activity: LivePlayerPhoneActivity) {
        hosts.attach(activity)
    }

    internal fun detach(activity: LivePlayerPhoneActivity) {
        hosts.detach(activity)
    }

    /**
     * Closes a live channel or recording left in Picture in Picture when another one opens. Android
     * gives the window its own task, so the new player is a second activity instead of a new intent.
     * Replacing a live player is a channel change rather than ending Live TV, so the replaced
     * activity does not clear the Live TV sleep timer.
     */
    internal fun closeOthers(activity: LivePlayerPhoneActivity) {
        hosts.closeAllExcept(activity, LivePlayerPhoneActivity::closeForReplacement)
    }

    /**
     * Closes every open phone Live TV / recording player window through its full teardown
     * (stopping the stream, releasing any paused-live media service/notification, and finishing
     * the activity).
     */
    fun closeForOtherVideo() {
        hosts.closeAll(LivePlayerPhoneActivity::closeForOtherVideo)
    }
}
