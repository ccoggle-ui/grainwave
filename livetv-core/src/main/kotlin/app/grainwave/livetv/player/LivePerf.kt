// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.player

import android.os.Build
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

/**
 * Performance markers for the live player.
 *
 * A mark is a single line in logcat:
 *
 * ```
 * adb logcat -s LivePerf
 * ```
 *
 * carrying the marker name, the channel id when there is one, and
 * [SystemClock.elapsedRealtime], so the device harness can compute elapsed time
 * between a zap and the first frame. [beginAsyncSection] emits the same markers to
 * `adb shell atrace`/perfetto instead of logcat.
 *
 * Markers are measurement only: they never change the behaviour of the code around
 * them, and they carry no user data, no signed stream URL and no token — only the
 * channel id and the marker name.
 */
object LivePerf {
    const val TAG: String = "LivePerf"

    /** Emitted when a tune starts, before the signed URL is requested. */
    const val TUNE_START: String = "tune_start"

    /** Emitted when the first frame of the tuned channel is playing. */
    const val FIRST_FRAME: String = "first_frame"

    /** Emitted when an already-playing channel runs out of buffer and refills. */
    const val REBUFFER: String = "rebuffer"

    /** A test can collect what [mark] would log to avoid touching android.util.Log. */
    @Volatile
    var markMatcher: ((String, Int?) -> Boolean)? = null

    @Volatile
    var markCount: Int = 0
        private set

    /**
     * Logs [name] with [channelId] (when known) and the current
     * [SystemClock.elapsedRealtime] under [TAG].
     *
     * Logcat then carries exactly `<name> ch=<id> <elapsedRealtime>` on the
     * `LivePerf` tag, which the device harness parses; a new marker is only a call
     * site of this method.
     */
    fun mark(
        name: String,
        channelId: Int? = null,
    ) {
        markCount++
        val matcher = markMatcher
        if (matcher != null) {
            matcher.invoke(name, channelId)
            return
        }
        val suffix = if (channelId != null) " ch=$channelId" else ""
        Log.i(TAG, "$name$suffix ${SystemClock.elapsedRealtime()}")
    }

    /** Forgets collected marks; tests only. */
    fun resetForTest() {
        markMatcher = null
        markCount = 0
    }

    /** Cookie returned by [beginSection] when no trace section was opened. */
    const val NO_SECTION: Int = 0

    /**
     * Hands out the token of a new trace section.
     *
     * Perfetto pairs an async begin/end by (name, cookie), and a single fixed cookie
     * made two sections with the same name indistinguishable. Every begin gets its
     * own token so an overlapping or repeated section can never be paired with the
     * wrong end.
     */
    private val sectionTokens: AtomicInteger = AtomicInteger(1)

    private fun nextToken(): Int {
        val token = sectionTokens.getAndIncrement()
        return if (token == NO_SECTION) NO_SECTION else token
    }

    /**
     * Opens a synchronous trace section on the calling thread; close it with
     * [endSection] on the same thread before any enclosing trace section exits.
     *
     * Synchronous sections use `Trace.beginSection` / `Trace.endSection`, which are
     * thread-local stack-based calls: they must never span across suspension points
     * or Compose frames, because an enclosing `Compose` / `Choreographer#doFrame`
     * `Trace.endSection()` would pop them early. For ViewModel-to-UI intervals (such
     * as `init` -> `onPlaced`), use [beginAsyncSection] and [endAsyncSection].
     */
    fun beginSection(name: String): Int {
        val token = nextToken()
        if (token == NO_SECTION) return NO_SECTION
        Trace.beginSection(name)
        return token
    }

    /** Closes the synchronous section opened by [beginSection] on this thread. */
    fun endSection(token: Int) {
        if (token == NO_SECTION) return
        Trace.endSection()
    }

    /**
     * Opens an asynchronous trace section that may be closed from any thread or a
     * later frame with [endAsyncSection].
     *
     * Uses platform `Trace.beginAsyncSection` (`atrace`/`ftrace`), so it spans across
     * Compose frames and coroutines without colliding with synchronous Compose trace
     * sections on the main thread stack.
     */
    fun beginAsyncSection(name: String): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return NO_SECTION
        val token = nextToken()
        if (token == NO_SECTION) return NO_SECTION
        Trace.beginAsyncSection(name, token)
        return token
    }

    /** Closes the async trace section [name] opened with [token]; [NO_SECTION] is ignored. */
    fun endAsyncSection(
        name: String,
        token: Int,
    ) {
        if (token == NO_SECTION) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Trace.endAsyncSection(name, token)
        }
    }
}
