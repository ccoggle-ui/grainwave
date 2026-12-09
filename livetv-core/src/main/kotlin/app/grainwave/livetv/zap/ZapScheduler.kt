// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import kotlinx.coroutines.delay

/**
 * Every wait in the zapping engine, in one seam.
 *
 * The channel-change debounce and the 1500 ms number-entry commit both go through this interface,
 * so a test drives them with virtual or recorded time and never sleeps, and a screen can shorten a
 * wait if it ever needs to.
 */
interface ZapScheduler {
    /** Suspends for [ms]; cancelling the calling job supersedes the wait. */
    suspend fun await(ms: Long)
}

/** Real time: a coroutine suspension of [ms]. */
object SystemZapScheduler : ZapScheduler {
    override suspend fun await(ms: Long) {
        if (ms > 0L) delay(ms)
    }
}
