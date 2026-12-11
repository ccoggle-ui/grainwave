// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide single-flight lock for source refreshes, keyed by source id.
 *
 * Two entry points refresh a local source: the guide repository's stale
 * auto-refresh ([app.grainwave.livetv.repository.LocalChannelRepository]) and
 * the Settings/worker refresh ([SourceRefreshRunner]). Both write the same
 * staging table, so they must never run at the same time for the same source.
 * The one shared instance (bound as a single in `SourceModule`) serializes
 * them per source: a second refresh of a source whose refresh is already
 * running suspends until the first finishes, then proceeds with its own run.
 * Refreshes of different sources never block each other.
 *
 * Cancellation-safe: [Mutex.withLock] releases the lock when the block
 * completes, throws, or is cancelled, and a caller cancelled while waiting
 * for the lock never acquires it — the running refresh is unaffected.
 *
 * The lock is not reentrant: [block] must not call [withSourceLock] again for
 * the same source id (neither refresh entry point nests).
 *
 * The map holds one [Mutex] per distinct source id ever refreshed on this
 * device — bounded by the number of configured sources.
 */
class RefreshCoordinator {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Runs [block] under the [Mutex] for [sourceId], waiting for any in-flight block for that source. */
    suspend fun <T> withSourceLock(
        sourceId: String,
        block: suspend () -> T,
    ): T {
        val mutex = locks.computeIfAbsent(sourceId) { Mutex() }
        return mutex.withLock { block() }
    }
}
