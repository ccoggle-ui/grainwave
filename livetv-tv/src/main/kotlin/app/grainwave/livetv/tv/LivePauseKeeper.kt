// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.player.LiveTimeshift
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * How long a pause is kept behind a stopped activity while nothing says the screensaver is showing.
 * The stop can arrive before the news that the screensaver started, and the news that it ended can
 * arrive before the activity starts again.
 */
internal const val LIVE_PAUSE_GRACE_MS: Long = 5_000L

/**
 * True when a stopping activity may keep this pause for the screensaver: the picture is held, or is
 * about to be and nobody has pressed Play again. Anything playing ends with the activity.
 */
internal fun LiveTimeshift.canOutliveStop(): Boolean = when (this) {
    is LiveTimeshift.Paused -> true
    is LiveTimeshift.Switching -> !resumeRequested
    LiveTimeshift.Unavailable,
    LiveTimeshift.Live,
    is LiveTimeshift.BehindLive,
    is LiveTimeshift.Lost,
    -> false
}

/**
 * True when a kept pause has turned into something that plays, or into nothing at all, which must not
 * go on behind a stopped activity. A lost pause has already stopped the player and freed its slot, and
 * keeps its message for when the viewer returns.
 */
internal fun LiveTimeshift.endsKeptPause(): Boolean = this !is LiveTimeshift.Lost && !canOutliveStop()

/**
 * Decides whether a live pause outlives the activity's stop. It does only for the screensaver, which
 * covers the app without the viewer having left it; Home, another app or real sleep end it.
 *
 * Android has no public way to ask whether the screensaver is showing, only broadcasts for its start
 * and end, and their order against the activity's stop and start is not fixed. A pause that is kept
 * without a running screensaver is therefore on a [graceMs] timer, so every kept pause ends in
 * [onHostStart], [cancel] or [onEnd]. Android may freeze the app behind a long screensaver and delay
 * those broadcasts, so the gateway's own limit (buffer plus 5 minutes) is then what ends a pause the
 * viewer left.
 *
 * Main thread only. Works from callbacks and [scope], because a stopped activity does not recompose.
 */
internal class LivePauseKeeper(
    private val scope: CoroutineScope,
    private val graceMs: Long = LIVE_PAUSE_GRACE_MS,
    /** Ends the kept pause and frees its stream slot. Never called for a pause that was not kept. */
    private val onEnd: () -> Unit,
) {
    private var dreaming: Boolean = false
    private var graceJob: Job? = null
    private var watchJob: Job? = null

    /** True from a stop that kept the pause until the activity starts again or the pause ends. */
    var isKept: Boolean = false
        private set

    /**
     * The activity stopped with [shown] on the fullscreen player. Returns true when the pause is kept;
     * the caller ends playback itself otherwise. [changes] is watched for as long as the pause is kept.
     *
     * @param interactive false when the TV itself is going to sleep. It stays true for a screensaver.
     */
    fun onHostStop(
        shown: LiveTimeshift,
        changes: Flow<LiveTimeshift>,
        interactive: Boolean,
    ): Boolean {
        cancel()
        if (!interactive || !shown.canOutliveStop()) return false
        isKept = true
        watchJob = scope.launch { changes.collect { if (it.endsKeptPause()) end() } }
        if (!dreaming) startGrace()
        return true
    }

    /** The activity is starting, so no screensaver covers it. Returns true when a kept pause is still there. */
    fun onHostStart(): Boolean {
        val kept = isKept
        // The end of the screensaver may be reported late, or not at all to a process that was frozen.
        dreaming = false
        cancel()
        return kept
    }

    fun onDreamStarted() {
        dreaming = true
        graceJob?.cancel()
        graceJob = null
    }

    /** The screensaver ended: the activity starts next, unless the viewer went elsewhere or the TV sleeps. */
    fun onDreamStopped() {
        dreaming = false
        if (isKept) startGrace()
    }

    fun onScreenOff() {
        end()
    }

    /** Forgets a kept pause without ending it, for an owner that is releasing the player itself. */
    fun cancel() {
        isKept = false
        graceJob?.cancel()
        graceJob = null
        watchJob?.cancel()
        watchJob = null
    }

    private fun startGrace() {
        graceJob?.cancel()
        graceJob = scope.launch {
            delay(graceMs)
            end()
        }
    }

    private fun end() {
        if (!isKept) return
        cancel()
        onEnd()
    }
}
