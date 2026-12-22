// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.GuideResponse
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * LRU cache of aligned guide windows, holding at most [maxEntries] of them.
 *
 * Idea adapted from vantaflow/ultra-tv @837b94e7 `ui/guide/GuideProgrammeCache.kt` (MIT):
 * an entry that a request touches stays hot, a window outside every cached entry replaces the
 * coldest one, and a channel-view token change bumps [generation] so every entry becomes stale
 * at once. This adaptation keeps fixed 60-channel x 3-hour windows instead of growing ranges: a
 * hit refreshes recency, a miss is inserted at the newest position, and the oldest entry is
 * evicted when the map is over [maxEntries].
 *
 * Two differences from the JellyLive original:
 * - **A TTL.** Entries expire [ttlMs] after they were fetched. JellyLive's cache had no time TTL,
 *   so a stale window survived `Live TV` leaving the screen and only a channel-view token change
 *   or an explicit `removeWhere` cleared it (see JellyfinClient
 *   `docs/results/category-colours-chromecast4k.md`, "Guide Window Cache Behaviour"). Programmes
 *   move, are edited and are added while a user watches, so a fixed window must not be trusted
 *   for longer than the gateway's own 15-minute guide refresh ([DEFAULT_TTL_MS]).
 * - **ETag invalidation.** When a re-fetch of a window returns a different guide ETag than the one
 *   that window was cached with, the gateway's guide changed: every other entry is dropped instead
 *   of waiting out its own TTL. The gateway's per-representation ETag embeds the backend snapshot
 *   ETag (`Endpoints/GatewayEndpoints.cs` `ComputeGuideRepresentationETag`), so it can only be
 *   compared per identical window request, which is exactly what this does.
 *
 * Every method is thread-safe: the guide loader may put from a background coroutine while the
 * UI reads the same cache while rebuilding the grid.
 */
class GuideWindowCache(
    private val maxEntries: Int = MAX_ENTRIES,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Identifies one aligned window: one [startUtcMs] and the exact channel set of the request.
     *
     * The gateway's guide ETag covers the channel set too, so two windows over different channel
     * sets are different entries even at the same start. Use [of] so the id list is normalized
     * (deduplicated and sorted) and `[10, 11]` and `[11, 10]` share one entry.
     */
    data class Key private constructor(
        val startUtcMs: Long,
        val channelIds: List<Int>,
    ) {
        companion object {
            /** Normalizes [channelIds] and builds the key for the window starting at [startUtcMs]. */
            fun of(
                startUtcMs: Long,
                channelIds: Iterable<Int>,
            ): Key = Key(startUtcMs, channelIds.distinct().sorted())

            /** The key for [channelIds] aligned down to the [windowHours]-window that holds [timeMs]. */
            fun at(
                timeMs: Long,
                channelIds: Iterable<Int>,
                windowHours: Int = GUIDE_WINDOW_HOURS,
            ): Key = of(guideWindowStartUtcMs(timeMs, windowHours), channelIds)
        }
    }

    // Access order: iteration starts at the least recently used entry.
    private val entries = LinkedHashMap<Key, GuideWindowEntry>(maxEntries + 1, 0.75f, true)
    private var _generation = 0L
    private val _configVersion = MutableStateFlow(0L)

    /** Incremented whenever every entry is dropped, so a reader knows to rebuild its grid. */
    @get:Synchronized
    val generation: Long get() = _generation

    /** Incremented when a source configuration change requires reloading cached guide windows. */
    val configVersion: StateFlow<Long> = _configVersion.asStateFlow()

    /** The number of cached windows, expired ones included; `:livetv-core` keeps at most 12. */
    @Synchronized
    fun size(): Int = entries.size

    /**
     * The cached window for [key] when it is still fresh, marking it the most recently used one.
     *
     * An expired entry is left in the map (its ETag is what proves the guide changed on the next
     * fetch) but is not returned, so callers treat it as a miss.
     */
    @Synchronized
    fun get(key: Key): GuideWindowEntry? {
        val entry = entries[key] ?: return null
        return entry.takeIf { it.isFreshAt(clock(), ttlMs) }
    }

    /** The cached window for [key] regardless of its TTL, for revalidation and stale fallback. */
    @Synchronized
    fun peek(key: Key): GuideWindowEntry? = entries[key]

    /**
     * Stores [entry] for [key] and evicts the least recently used entries over [maxEntries].
     *
     * When [key] already held an entry with a different non-null ETag, the guide changed under the
     * cache: every other window is dropped (and [generation] bumped) so the grid cannot mix two
     * guide snapshots. [entry] itself is kept.
     */
    @Synchronized
    fun put(
        key: Key,
        entry: GuideWindowEntry,
    ) {
        val previous = entries[key]
        val guideChanged =
            previous != null &&
                previous.etag != null &&
                entry.etag != null &&
                previous.etag != entry.etag
        if (guideChanged) {
            entries.clear()
            _generation++
        }
        entries[key] = entry
        while (entries.size > maxEntries) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    /**
     * Extends the TTL of the entry for [key] to [fetchedAtMs] without re-downloading it, the
     * `304 Not Modified` path.
     *
     * @return the refreshed entry, or `null` when nothing is cached for [key] any more.
     */
    @Synchronized
    fun touch(
        key: Key,
        fetchedAtMs: Long = clock(),
    ): GuideWindowEntry? {
        val entry = entries[key] ?: return null
        val refreshed = entry.copy(fetchedAtMs = fetchedAtMs)
        entries[key] = refreshed
        return refreshed
    }

    /** Drops every entry matching [predicate] (used to refresh one row window after recording). */
    @Synchronized
    fun removeWhere(predicate: (Key) -> Boolean) {
        val iterator = entries.keys.iterator()
        var removed = false
        while (iterator.hasNext()) {
            if (predicate(iterator.next())) {
                iterator.remove()
                removed = true
            }
        }
        if (removed) _generation++
    }

    /** Drops every entry, e.g. after a sign-out, a channel-catalog change or a user's guide change. */
    @Synchronized
    fun invalidateAll() {
        if (entries.isEmpty()) return
        entries.clear()
        _generation++
    }

    /** Drops cached windows and notifies open guides to reload windows without refreshing sources. */
    fun invalidateForSourceChange() {
        invalidateAll()
        _configVersion.value = _configVersion.value + 1L
    }

    /** A point-in-time copy of every cached window, oldest first. */
    @Synchronized
    fun snapshot(): List<Pair<Key, GuideWindowEntry>> = entries.entries.map { it.key to it.value }

    companion object {
        /** At most 12 windows: the focused row window, its neighbours, and their time windows. */
        const val MAX_ENTRIES: Int = 12

        /** 15 minutes, matching the gateway's default guide refresh interval. */
        const val DEFAULT_TTL_MS: Long = 15L * 60L * 1_000L
    }
}

/**
 * One cached guide window: `[startUtcMs, endUtcMs)` of programmes keyed by channel id, the guide
 * ETag it was fetched with, and when that happened.
 */
data class GuideWindowEntry(
    val startUtcMs: Long,
    val endUtcMs: Long,
    val programmesByChannelId: Map<Int, List<GuideProgrammeDto>>,
    val etag: String?,
    val fetchedAtMs: Long,
) {
    /** [programmesByChannelId] with the times parsed: once per loaded window, by whichever merge needs it first. */
    internal val timedProgrammes: Map<Int, List<TimedProgramme>> by lazy { programmesByChannelId.withTimes() }

    /** `true` when this entry was fetched less than [ttlMs] before [nowMs]. */
    fun isFreshAt(
        nowMs: Long,
        ttlMs: Long,
    ): Boolean = nowMs - fetchedAtMs < ttlMs
}

/**
 * The gateway call the loader makes for one window request, so tests can answer without HTTP.
 *
 * `start` and `end` are the ISO-8601 UTC bounds of the window, `channelIds` at most
 * [GUIDE_MAX_CHANNELS_PER_REQUEST] ids, and `ifNoneMatch` the ETag of the window being
 * revalidated.
 */
fun interface GuideWindowFetcher {
    suspend fun fetch(
        start: String,
        end: String,
        channelIds: List<Int>,
        ifNoneMatch: String?,
    ): GatewayResult<GuideResponse>
}

/** Outcome of one [GuideWindowLoader.window] call. */
sealed interface GuideWindowLoad {
    /**
     * Programmes merged across the windows the call needed, keyed by channel id and chronological.
     *
     * [stale] is `true` when the data is known to be old: the gateway marked its guide snapshot
     * stale, or a refresh failed and expired cache entries were served instead.
     */
    data class Loaded(
        val programmesByChannelId: Map<Int, List<GuideProgrammeDto>>,
        val stale: Boolean,
    ) : GuideWindowLoad

    /** Nothing could be loaded and nothing was cached: [status] `0` means a transport failure. */
    data class Failed(
        val status: Int,
        val code: String,
    ) : GuideWindowLoad
}

/**
 * Loads guide windows through [cache], one request per [maxChannelsPerRequest] channels.
 *
 * A window is a [GuideWindowCache.Key]: the [GUIDE_WINDOW_HOURS]-aligned start plus a channel set.
 * A cached, fresh window is served without a request; an expired one is revalidated with its ETag
 * (a `304` only extends the TTL) and replaced otherwise. A failed refresh falls back to the expired
 * entry and reports [GuideWindowLoad.Loaded.stale]. Concurrent loads of the same window share one
 * request.
 */
class GuideWindowLoader(
    private val cache: GuideWindowCache,
    private val fetcher: GuideWindowFetcher,
    private val windowHours: Int = GUIDE_WINDOW_HOURS,
    private val maxChannelsPerRequest: Int = GUIDE_MAX_CHANNELS_PER_REQUEST,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class RefCountedMutex {
        val mutex = Mutex()
        var holders: Int = 0
    }

    /** One ref-counted mutex per in-flight window key, so two callers never fetch the same window twice at once. */
    private val loadLocks = ConcurrentHashMap<GuideWindowCache.Key, RefCountedMutex>()

    /**
     * Programmes of the window that holds [startUtcMs] for [channelIds], merged and chronological.
     *
     * [startUtcMs] is aligned down to [guideWindowStartUtcMs] first, so a caller that passes the
     * current time and one that passes the grid's window start hit the same entry.
     */
    suspend fun window(
        startUtcMs: Long,
        channelIds: List<Int>,
        forceRefresh: Boolean = false,
    ): GuideWindowLoad {
        val start = guideWindowStartUtcMs(startUtcMs, windowHours)
        if (channelIds.isEmpty()) {
            return GuideWindowLoad.Loaded(emptyMap(), stale = false)
        }

        val entries = ArrayList<GuideWindowEntry>()
        var stale = false
        var failure: GuideWindowLoad.Failed? = null
        for (chunk in guideChannelChunks(channelIds, maxChannelsPerRequest)) {
            when (val chunkLoad = windowChunk(start, chunk, forceRefresh)) {
                is ChunkLoad.Loaded -> {
                    entries.add(chunkLoad.entry)
                    stale = stale || chunkLoad.stale
                }

                is ChunkLoad.Failed -> if (failure == null) failure = chunkLoad.asFailure()
            }
        }

        if (entries.isEmpty() && failure != null) return failure
        return GuideWindowLoad.Loaded(mergeTimedWindows(entries.map { it.timedProgrammes }), stale)
    }

    private suspend fun windowChunk(
        startUtcMs: Long,
        channelIds: List<Int>,
        forceRefresh: Boolean,
    ): ChunkLoad {
        val key = GuideWindowCache.Key.of(startUtcMs, channelIds)
        val lock = acquireLock(key)
        return try {
            lock.mutex.withLock {
                if (!forceRefresh) {
                    val fresh = cache.get(key)
                    if (fresh != null) return@withLock ChunkLoad.Loaded(fresh, stale = false)
                }
                // Still needed for its ETag and for the stale-on-failed-refresh fallback.
                val cached = cache.peek(key)

                val endUtcMs = guideWindowEndUtcMs(startUtcMs, windowHours)
                val result =
                    fetcher.fetch(
                        start = formatGuideInstantUtc(startUtcMs),
                        end = formatGuideInstantUtc(endUtcMs),
                        channelIds = channelIds,
                        // A forced refresh must not be answered from the gateway's copy either.
                        ifNoneMatch = if (forceRefresh) null else cached?.etag,
                    )

                when (result) {
                    is GatewayResult.Success -> {
                        val entry =
                            GuideWindowEntry(
                                startUtcMs = startUtcMs,
                                endUtcMs = endUtcMs,
                                // The gateway keys the programmes object by channel id as a JSON string.
                                programmesByChannelId =
                                    result.data.programmes
                                        .mapNotNull { (rawChannelId, programmes) ->
                                            rawChannelId.toIntOrNull()?.let { channelId -> channelId to programmes }
                                        }.toMap(),
                                etag = result.etag,
                                fetchedAtMs = clock(),
                            )
                        cache.put(key, entry)
                        ChunkLoad.Loaded(entry, stale = result.data.stale)
                    }

                    is GatewayResult.NotModified -> {
                        // A 304 only proves the window is unchanged, which extends its TTL.
                        val refreshed = cache.touch(key)
                        if (refreshed != null) {
                            ChunkLoad.Loaded(refreshed, stale = false)
                        } else {
                            ChunkLoad.Failed(status = HTTP_NOT_MODIFIED, code = CODE_NOT_MODIFIED)
                        }
                    }

                    is GatewayResult.Problem ->
                        cached?.let { ChunkLoad.Loaded(it, stale = true) }
                            ?: ChunkLoad.Failed(result.status, result.code)

                    is GatewayResult.NetworkError ->
                        cached?.let { ChunkLoad.Loaded(it, stale = true) }
                            ?: ChunkLoad.Failed(status = 0, code = CODE_NETWORK_ERROR)
                }
            }
        } finally {
            releaseLock(key, lock)
        }
    }

    private fun acquireLock(key: GuideWindowCache.Key): RefCountedMutex =
        loadLocks.compute(key) { _, existing ->
            (existing ?: RefCountedMutex()).also { it.holders++ }
        }!!

    private fun releaseLock(
        key: GuideWindowCache.Key,
        lock: RefCountedMutex,
    ) {
        loadLocks.computeIfPresent(key) { _, current ->
            if (current === lock) {
                current.holders--
                if (current.holders <= 0) null else current
            } else {
                current
            }
        }
    }

    internal fun activeLockCount(): Int = loadLocks.size

    private sealed interface ChunkLoad {
        data class Loaded(
            val entry: GuideWindowEntry,
            val stale: Boolean,
        ) : ChunkLoad

        data class Failed(
            val status: Int,
            val code: String,
        ) : ChunkLoad {
            fun asFailure(): GuideWindowLoad.Failed = GuideWindowLoad.Failed(status = status, code = code)
        }
    }

    private companion object {
        const val HTTP_NOT_MODIFIED: Int = 304
        const val CODE_NOT_MODIFIED: String = "guide_not_modified"
        const val CODE_NETWORK_ERROR: String = "network_error"
    }
}
