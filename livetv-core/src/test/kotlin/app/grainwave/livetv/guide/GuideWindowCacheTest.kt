// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.GuideResponse
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the two behaviours this port adds to the JellyLive cache (a 15-minute TTL and ETag
 * invalidation) plus the invariants it keeps (LRU capacity, boundary merge, request chunking).
 *
 * The clock is a mutable `var` the cache reads through `() -> Long`, so expiry is tested by moving
 * time instead of sleeping.
 */
class GuideWindowCacheTest {
    private var now = 0L
    private val clock = { now }

    @Test
    fun `lru keeps at most twelve windows and evicts the coldest`() {
        val cache = GuideWindowCache(clock = clock)

        repeat(GuideWindowCache.MAX_ENTRIES + 1) { index ->
            cache.put(GuideWindowCache.Key.of(windowStart(index), listOf(1)), entry(windowStart(index), "guide-v1"))
        }

        assertEquals(GuideWindowCache.MAX_ENTRIES, cache.size())
        assertNull(cache.get(GuideWindowCache.Key.of(windowStart(0), listOf(1))))
        assertNotNull(cache.get(GuideWindowCache.Key.of(windowStart(1), listOf(1))))
        assertNotNull(
            cache.get(GuideWindowCache.Key.of(windowStart(GuideWindowCache.MAX_ENTRIES), listOf(1))),
        )
    }

    @Test
    fun `window keys normalize the channel set`() {
        val cache = GuideWindowCache(clock = clock)
        cache.put(GuideWindowCache.Key.of(0L, listOf(11, 10, 11)), entry(0L, "guide-v1"))

        assertNotNull(cache.get(GuideWindowCache.Key.of(0L, listOf(10, 11))))
        assertEquals(listOf(10, 11), cache.snapshot().single().first.channelIds)
    }

    @Test
    fun `entries expire fifteen minutes after fetch`() {
        val cache = GuideWindowCache(clock = clock)
        val key = GuideWindowCache.Key.of(0L, listOf(7))
        cache.put(key, entry(0L, "guide-v1"))

        now = GuideWindowCache.DEFAULT_TTL_MS - 1
        assertNotNull("a window inside the TTL is served", cache.get(key))

        now = GuideWindowCache.DEFAULT_TTL_MS
        assertNull("a window at the TTL is expired", cache.get(key))
        assertEquals("the expired entry is kept for its ETag", 1, cache.size())

        now = 2 * GuideWindowCache.DEFAULT_TTL_MS
        assertNull("an entry stays expired", cache.get(key))
    }

    @Test
    fun `a changed etag drops every other window`() {
        val cache = GuideWindowCache(clock = clock)
        val first = GuideWindowCache.Key.of(0L, listOf(1))
        val second = GuideWindowCache.Key.of(windowStart(1), listOf(1))
        cache.put(first, entry(0L, "guide-v1"))
        cache.put(second, entry(windowStart(1), "guide-v1"))
        assertEquals(2, cache.size())
        assertEquals(0L, cache.generation)

        cache.put(first, entry(0L, "guide-v2"))

        assertEquals("only the refetched window survives", 1, cache.size())
        assertNull(cache.get(second))
        assertEquals("guide-v2", cache.peek(first)?.etag)
        assertEquals(1L, cache.generation)
    }

    @Test
    fun `an unchanged etag keeps the other windows`() {
        val cache = GuideWindowCache(clock = clock)
        val first = GuideWindowCache.Key.of(0L, listOf(1))
        val second = GuideWindowCache.Key.of(windowStart(1), listOf(1))
        cache.put(first, entry(0L, "guide-v1"))
        cache.put(second, entry(windowStart(1), "guide-v1"))

        cache.put(first, entry(0L, "guide-v1"))

        assertEquals(2, cache.size())
        assertEquals(0L, cache.generation)
    }

    @Test
    fun `invalidate all empties the cache and bumps the generation`() {
        val cache = GuideWindowCache(clock = clock)
        cache.put(GuideWindowCache.Key.of(0L, listOf(1)), entry(0L, "guide-v1"))

        cache.invalidateAll()

        assertEquals(0, cache.size())
        assertEquals(1L, cache.generation)
    }

    @Test
    fun `overlapping windows merge without duplicates in chronological order`() {
        val boundaryStraddler =
            programme("p2", windowStart(1) - THIRTY_MINUTES, windowStart(1) + THIRTY_MINUTES)
        val earlier =
            GuideWindowSlice(
                startUtcMs = 0L,
                endUtcMs = windowStart(1),
                programmesByChannelId =
                    mapOf(
                        5 to listOf(programme("p1", 0L, THIRTY_MINUTES), boundaryStraddler),
                    ),
            )
        val later =
            GuideWindowSlice(
                startUtcMs = windowStart(1),
                endUtcMs = windowStart(2),
                programmesByChannelId =
                    mapOf(
                        5 to
                            listOf(
                                boundaryStraddler,
                                programme("p3", windowStart(1) + THIRTY_MINUTES, windowStart(2)),
                            ),
                    ),
            )

        val merged = mergeGuideWindows(listOf(later, earlier))

        assertEquals(listOf("p1", "p2", "p3"), merged.getValue(5).map { it.id })
    }

    @Test
    fun `window starts tile the requested horizon`() {
        val starts = guideWindowStartsUtcMs(fromUtcMs = 1_000L, hours = 6L)

        assertEquals(listOf(0L, windowStart(1), windowStart(2)), starts)
        assertEquals(0L, guideWindowStartUtcMs(windowStart(1) - 1))
        assertEquals(windowStart(1), guideWindowEndUtcMs(0L))
    }

    @Test
    fun `channel chunks cap each request at sixty ids`() {
        val chunks = guideChannelChunks((1..135).toList())

        assertEquals(listOf(60, 60, 15), chunks.map { it.size })
        assertEquals((1..135).toList(), chunks.flatten())
        assertTrue(guideChannelChunks(emptyList()).isEmpty())
    }

    @Test
    fun `iso timestamps round-trip`() {
        assertEquals("1970-01-01T00:00:00Z", formatGuideInstantUtc(0L))
        assertEquals("1969-12-31T23:59:59Z", formatGuideInstantUtc(-1_000L))
        assertEquals(0L, parseGuideInstantMs("1970-01-01T00:00:00Z"))
        assertEquals(-1_000L, parseGuideInstantMs("1969-12-31T23:59:59Z"))

        val instant = GUIDE_REFERENCE_MS
        assertEquals(instant, parseGuideInstantMs(formatGuideInstantUtc(instant)))
        assertEquals(instant, parseGuideInstantMs("2025-12-15T12:00:00+00:00"))
        assertEquals(instant, parseGuideInstantMs("2025-12-15T13:00:00+01:00"))
        assertEquals(instant + 500L, parseGuideInstantMs("2025-12-15T12:00:00.500Z"))
        assertNull(parseGuideInstantMs("not a timestamp"))
        assertNull(parseGuideInstantMs("2025-12-15T12:00:00X"))
    }

    @Test
    fun `loader splits a wide group into sixty channel requests then serves the cache`() = runTest {
        val cache = GuideWindowCache(clock = clock)
        val fetcher =
            RecordingFetcher { channelIds, _ ->
                GatewayResult.Success(guideResponse(channelIds), etag = "guide-v1")
            }
        val loader = GuideWindowLoader(cache = cache, fetcher = fetcher, clock = clock)

        val first = loader.window(startUtcMs = 1_000L, channelIds = (1..135).toList())
        val second = loader.window(startUtcMs = 1_000L, channelIds = (1..135).toList())

        assertEquals(listOf(60, 60, 15), fetcher.requests.map { it.channelIds.size })
        assertEquals(listOf("1", "61", "121"), fetcher.requests.map { it.channelIds.first().toString() })
        assertEquals(3, cache.size())
        assertTrue("the first load is fresh", first is GuideWindowLoad.Loaded && !first.stale)
        assertEquals(135, (second as GuideWindowLoad.Loaded).programmesByChannelId.size)
        assertEquals("the second load is a cache hit", 3, fetcher.requests.size)
        assertEquals("2025-12-15T12:00:00Z", formatGuideInstantUtc(GUIDE_REFERENCE_MS))
    }

    @Test
    fun `loader extends the ttl when the gateway answers not modified`() = runTest {
        val cache = GuideWindowCache(clock = clock)
        val key = GuideWindowCache.Key.of(0L, listOf(1))
        cache.put(
            key,
            entry(0L, "guide-v1", mapOf(1 to listOf(programme("p1", 0L, THIRTY_MINUTES)))),
        )
        val fetcher = RecordingFetcher { _, _ -> GatewayResult.NotModified }
        val loader = GuideWindowLoader(cache = cache, fetcher = fetcher, clock = clock)

        assertNotNull("a fresh window is served without a request", cache.get(key))
        assertTrue(fetcher.requests.isEmpty())

        now = GuideWindowCache.DEFAULT_TTL_MS
        val load = loader.window(startUtcMs = 0L, channelIds = listOf(1))

        assertEquals("guide-v1", fetcher.requests.single().ifNoneMatch)
        assertEquals(setOf(1), (load as GuideWindowLoad.Loaded).programmesByChannelId.keys)
        assertEquals(now, cache.peek(key)!!.fetchedAtMs)
        assertNotNull("the 304 refreshed the TTL", cache.get(key))
    }

    @Test
    fun `loader serves the expired window when a refresh fails`() = runTest {
        val cache = GuideWindowCache(clock = clock)
        val key = GuideWindowCache.Key.of(0L, listOf(1))
        cache.put(
            key,
            entry(0L, "guide-v1", mapOf(1 to listOf(programme("p1", 0L, THIRTY_MINUTES)))),
        )
        now = GuideWindowCache.DEFAULT_TTL_MS + 1
        val loader =
            GuideWindowLoader(
                cache = cache,
                fetcher = RecordingFetcher { _, _ ->
                    GatewayResult.Problem(status = 503, code = "guide_unavailable")
                },
                clock = clock,
            )

        val load = loader.window(startUtcMs = 0L, channelIds = listOf(1))

        assertTrue(load is GuideWindowLoad.Loaded && load.stale)
        assertEquals(
            listOf("p1"),
            (load as GuideWindowLoad.Loaded).programmesByChannelId.getValue(1).map { it.id },
        )
    }

    @Test
    fun `loader reports failure when nothing is cached`() = runTest {
        val loader =
            GuideWindowLoader(
                cache = GuideWindowCache(clock = clock),
                fetcher = RecordingFetcher { _, _ -> GatewayResult.NetworkError(IOException("offline")) },
                clock = clock,
            )

        val load = loader.window(startUtcMs = 0L, channelIds = listOf(1))

        assertEquals(GuideWindowLoad.Failed(status = 0, code = "network_error"), load)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `loader keeps in-use mutexes across many concurrent keys and deduplicates fetches`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val callsForKey1 = AtomicInteger(0)
        val fetcher =
            RecordingFetcher { channelIds, _ ->
                if (channelIds == listOf(1)) {
                    callsForKey1.incrementAndGet()
                    gate.await()
                }
                GatewayResult.Success(guideResponse(channelIds), etag = "guide-v1")
            }
        val loader = GuideWindowLoader(cache = GuideWindowCache(clock = clock), fetcher = fetcher, clock = clock)

        val firstKey1 = async { loader.window(startUtcMs = 0L, channelIds = listOf(1)) }
        runCurrent()
        // Trigger many other distinct window keys while key 1 is still in flight.
        val others = (2..40).map { ch -> async { loader.window(startUtcMs = 0L, channelIds = listOf(ch)) } }
        runCurrent()
        val secondKey1 = async { loader.window(startUtcMs = 0L, channelIds = listOf(1)) }
        runCurrent()

        gate.complete(Unit)
        others.awaitAll()
        val firstResult = firstKey1.await()
        val secondResult = secondKey1.await()

        assertTrue(firstResult is GuideWindowLoad.Loaded)
        assertTrue(secondResult is GuideWindowLoad.Loaded)
        assertEquals("in-use mutex must not be cleared while key 1 is in flight", 1, callsForKey1.get())
        assertEquals("idle mutexes are released after all loads complete", 0, loader.activeLockCount())
    }

    private fun entry(
        startUtcMs: Long,
        etag: String?,
        programmes: Map<Int, List<GuideProgrammeDto>> = emptyMap(),
    ) = GuideWindowEntry(
        startUtcMs = startUtcMs,
        endUtcMs = guideWindowEndUtcMs(startUtcMs),
        programmesByChannelId = programmes,
        etag = etag,
        fetchedAtMs = now,
    )

    private fun guideResponse(channelIds: List<Int>) =
        GuideResponse(
            programmes =
                channelIds.associate { channelId ->
                    channelId.toString() to
                        listOf(programme("p$channelId", windowStart(0), windowStart(0) + THIRTY_MINUTES))
                },
        )

    private fun programme(
        id: String,
        startMs: Long,
        endMs: Long,
    ) = GuideProgrammeDto(
        id = id,
        start = formatGuideInstantUtc(startMs),
        end = formatGuideInstantUtc(endMs),
        title = "Programme $id",
    )

    /** The start of the [index]th [GUIDE_WINDOW_HOURS] window after the epoch. */
    private fun windowStart(index: Int): Long = index * GUIDE_WINDOW_HOURS * HOUR_MS

    /** Records every request and answers from [answer], so a test can assert chunking and ETags. */
    private class RecordingFetcher(
        private val answer: suspend (channelIds: List<Int>, ifNoneMatch: String?) -> GatewayResult<GuideResponse>,
    ) : GuideWindowFetcher {
        val requests = mutableListOf<Request>()

        data class Request(
            val start: String,
            val end: String,
            val channelIds: List<Int>,
            val ifNoneMatch: String?,
        )

        override suspend fun fetch(
            start: String,
            end: String,
            channelIds: List<Int>,
            ifNoneMatch: String?,
        ): GatewayResult<GuideResponse> {
            requests.add(Request(start, end, channelIds, ifNoneMatch))
            return answer(channelIds, ifNoneMatch)
        }
    }

    private companion object {
        const val HOUR_MS: Long = 3_600_000L
        const val THIRTY_MINUTES: Long = 30L * 60L * 1_000L

        /** 2025-12-15T12:00:00Z, in the middle of a guide window and clear of any DST edge. */
        const val GUIDE_REFERENCE_MS: Long = 1_765_800_000_000L
    }
}
