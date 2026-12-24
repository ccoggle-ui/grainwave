// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.data.LiveLocalIdEntity
import app.grainwave.livetv.data.LiveProgrammeEntity
import app.grainwave.livetv.data.LiveProgrammeStagingEntity
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.data.ProgrammeDao
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import app.grainwave.livetv.zap.LastChannelStore
import app.grainwave.livetv.zap.LastChannelTracker
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The local guide adapter over fake Room DAOs: negative-id resolution, window overlap, the
 * DTO mapping (negative keys, pipe-split categories), fetcher routing, and the two
 * invalidations (active-source switch and programme-stamp change) the composite owns.
 */
class LocalGuideLoaderTest {
    @Test
    fun `window resolves a negative local id to its external programmes and pipe-split categories`() =
        runTest {
            val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
            val programmes =
                FakeProgrammeDao().apply {
                    this.programmes +=
                        programme(
                            "src-a",
                            "ch1",
                            START_MS + 30 * MINUTE_MS,
                            START_MS + HOUR_MS,
                            title = "Morning News",
                            desc = "Headlines",
                            categoryText = "News|World",
                        )
                    this.programmes +=
                        programme(
                            "src-a",
                            "ch1",
                            START_MS + HOUR_MS,
                            START_MS + 2 * HOUR_MS,
                            title = "Film",
                            categoryText = "Movie",
                        )
                }
            val loader = LocalGuideLoader(localIds, programmes)

            val window =
                loader.window(SOURCE_A, listOf(-2), formatGuideInstantUtc(START_MS), formatGuideInstantUtc(END_MS))

            assertEquals(setOf(-2), window.keys)
            assertEquals(
                listOf(
                    GuideProgrammeDto(
                        id = "ch1@${START_MS + 30 * MINUTE_MS}",
                        start = formatGuideInstantUtc(START_MS + 30 * MINUTE_MS),
                        end = formatGuideInstantUtc(START_MS + HOUR_MS),
                        title = "Morning News",
                        desc = "Headlines",
                        category = listOf("News", "World"),
                    ),
                    GuideProgrammeDto(
                        id = "ch1@${START_MS + HOUR_MS}",
                        start = formatGuideInstantUtc(START_MS + HOUR_MS),
                        end = formatGuideInstantUtc(START_MS + 2 * HOUR_MS),
                        title = "Film",
                        category = listOf("Movie"),
                    ),
                ),
                window.getValue(-2),
            )
        }

    @Test
    fun `window resolves all requested ids in one batch instead of one scan per channel`() = runTest {
        val localIds =
            FakeLocalChannelIdDao().apply {
                add("src-a", "ch1", -2)
                add("src-a", "ch2", -3)
                add("src-a", "ch3", -4)
            }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, END_MS, title = "One")
                this.programmes += programme("src-a", "ch2", START_MS, END_MS, title = "Two")
                this.programmes += programme("src-a", "ch3", START_MS, END_MS, title = "Three")
            }
        val loader = LocalGuideLoader(localIds, programmes)

        val window =
            loader.window(
                SOURCE_A,
                listOf(-2, -3, -4),
                formatGuideInstantUtc(START_MS),
                formatGuideInstantUtc(END_MS),
            )

        assertEquals(listOf("One"), window.getValue(-2).map { it.title })
        assertEquals(listOf("Two"), window.getValue(-3).map { it.title })
        assertEquals(listOf("Three"), window.getValue(-4).map { it.title })
        assertEquals("no per-channel id scan runs", 0, localIds.findByLocalIdCalls)
        assertEquals("the id table is queried once for the whole window", 1, localIds.findByLocalIdsCalls)
    }

    @Test
    fun `window includes straddlers and excludes programmes that only touch the edges`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes +=
                    programme("src-a", "ch1", START_MS - 2 * HOUR_MS, START_MS, title = "EndsAtStart")
                this.programmes +=
                    programme("src-a", "ch1", START_MS - HOUR_MS, START_MS + 30 * MINUTE_MS, title = "StraddlesStart")
                this.programmes +=
                    programme("src-a", "ch1", START_MS + 30 * MINUTE_MS, START_MS + HOUR_MS, title = "Inside")
                this.programmes +=
                    programme("src-a", "ch1", END_MS - 30 * MINUTE_MS, END_MS + HOUR_MS, title = "StraddlesEnd")
                this.programmes +=
                    programme("src-a", "ch1", END_MS, END_MS + HOUR_MS, title = "StartsAtEnd")
            }
        val loader = LocalGuideLoader(localIds, programmes)

        val window =
            loader.window(SOURCE_A, listOf(-2), formatGuideInstantUtc(START_MS), formatGuideInstantUtc(END_MS))

        assertEquals(
            listOf("StraddlesStart", "Inside", "StraddlesEnd"),
            window.getValue(-2).map { it.title },
        )
    }

    @Test
    fun `unknown and other-source local ids map to empty lists without crashing`() = runTest {
        val localIds =
            FakeLocalChannelIdDao().apply {
                add("src-a", "ch1", -2)
                add("src-b", "ch9", -7)
            }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, END_MS, title = "Only")
                this.programmes += programme("src-b", "ch9", START_MS, END_MS, title = "OtherSource")
            }
        val loader = LocalGuideLoader(localIds, programmes)

        val window =
            loader.window(
                SOURCE_A,
                listOf(-2, -99, -7),
                formatGuideInstantUtc(START_MS),
                formatGuideInstantUtc(END_MS),
            )

        assertEquals(listOf("Only"), window.getValue(-2).map { it.title })
        assertEquals(emptyList<GuideProgrammeDto>(), window.getValue(-99))
        assertEquals("another source's id is unknown here", emptyList<GuideProgrammeDto>(), window.getValue(-7))
    }

    @Test
    fun `window queries external ids in batches of at most five hundred`() = runTest {
        val localIds = FakeLocalChannelIdDao()
        repeat(501) { index -> localIds.add("src-a", "ch$index", -2 - index) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch500", START_MS, END_MS, title = "Last")
            }
        val loader = LocalGuideLoader(localIds, programmes)

        val window =
            loader.window(
                SOURCE_A,
                (0..500).map { -2 - it },
                formatGuideInstantUtc(START_MS),
                formatGuideInstantUtc(END_MS),
            )

        assertEquals(listOf(500, 1), programmes.queries.map { it.ids.size })
        assertEquals(listOf("Last"), window.getValue(-502).map { it.title })
    }

    @Test
    fun `local fetcher serves negative string keys with no etag and not stale`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, END_MS, title = "Show")
            }
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val fetcher = LocalGuideWindowFetcher(LocalGuideLoader(localIds, programmes), preferences)

        val result =
            fetcher.fetch(formatGuideInstantUtc(START_MS), formatGuideInstantUtc(END_MS), listOf(-2), "ignored")

        val success = result as GatewayResult.Success<GuideResponse>
        assertNull(success.etag)
        assertEquals(false, success.data.stale)
        assertEquals(setOf("-2"), success.data.programmes.keys)
        assertEquals(listOf("Show"), success.data.programmes.getValue("-2").map { it.title })
    }

    @Test
    fun `guide window loader caches local programmes under negative int keys`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, END_MS, title = "Show")
            }
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val cache = GuideWindowCache()
        val composite =
            newComposite(
                gateway = RecordingGatewayFetcher(),
                loader = LocalGuideLoader(localIds, programmes),
                cache = cache,
                tracker = LastChannelTracker(FakeLastChannelStore(), FakeLiveTvProfileGate()),
                preferences = preferences,
            )
        val loader = GuideWindowLoader(cache = cache, fetcher = composite)

        val first = loader.window(START_MS, listOf(-2)) as GuideWindowLoad.Loaded
        val queriesAfterFirst = programmes.queries.size
        val second = loader.window(START_MS, listOf(-2)) as GuideWindowLoad.Loaded

        assertEquals(setOf(-2), first.programmesByChannelId.keys)
        assertEquals(listOf("ch1@$START_MS"), first.programmesByChannelId.getValue(-2).map { it.id })
        assertEquals(setOf(-2), second.programmesByChannelId.keys)
        assertEquals("second load is a cache hit", queriesAfterFirst, programmes.queries.size)
    }

    @Test
    fun `composite routes positive-only requests to the gateway untouched`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes = FakeProgrammeDao()
        val canned =
            GatewayResult.Success(
                GuideResponse(programmes = mapOf("3" to listOf(gatewayProgramme(3)))),
                etag = "gw-etag",
            )
        val gateway = RecordingGatewayFetcher { canned }
        val composite =
            newComposite(
                gateway = gateway,
                loader = LocalGuideLoader(localIds, programmes),
                cache = GuideWindowCache(),
                tracker = LastChannelTracker(FakeLastChannelStore(), FakeLiveTvProfileGate()),
                preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            )

        val result =
            composite.fetch(formatGuideInstantUtc(START_MS), formatGuideInstantUtc(END_MS), listOf(3, 7), "e1")

        assertSame("the gateway result is returned as-is", canned, result)
        assertEquals(1, gateway.requests.size)
        assertEquals(listOf(3, 7), gateway.requests.single().channelIds)
        assertEquals("e1", gateway.requests.single().ifNoneMatch)
        assertEquals(formatGuideInstantUtc(START_MS), gateway.requests.single().start)
        assertEquals(0, localIds.findByLocalIdCalls)
        assertTrue(programmes.queries.isEmpty())
    }

    @Test
    fun `composite splits mixed requests per id and merges the programmes`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, END_MS, title = "Local Show")
            }
        val gateway = RecordingGatewayFetcher()
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val composite =
            newComposite(
                gateway = gateway,
                loader = LocalGuideLoader(localIds, programmes),
                cache = GuideWindowCache(),
                tracker = LastChannelTracker(FakeLastChannelStore(), FakeLiveTvProfileGate()),
                preferences = preferences,
            )

        val result =
            composite.fetch(formatGuideInstantUtc(START_MS), formatGuideInstantUtc(END_MS), listOf(-2, 5), null)
                .successData()

        assertEquals(setOf("-2", "5"), result.programmes.keys)
        assertEquals(listOf("Local Show"), result.programmes.getValue("-2").map { it.title })
        assertEquals(listOf(5), gateway.requests.single().channelIds)
        assertEquals(listOf(listOf("ch1")), programmes.queries.map { it.ids })
    }

    @Test
    fun `active source change invalidates the cache and clears the last channel tracker`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val store = FakeLastChannelStore()
        val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())
        val cache = GuideWindowCache()
        newComposite(
            gateway = RecordingGatewayFetcher(),
            loader = LocalGuideLoader(FakeLocalChannelIdDao(), FakeProgrammeDao()),
            cache = cache,
            tracker = tracker,
            preferences = preferences,
        )
        // runCurrent, not advanceUntilIdle: advanceUntilIdle stops once only backgroundScope work
        // remains, so it would never run the composite's collector and the switch below would be
        // replayed to it as its initial emission instead of a change.
        runCurrent() // settles the collector on the initial "gateway" emission (not a change)
        assertEquals(0, store.clearCalls)

        seedCache(cache)
        tracker.record("10")
        tracker.record("20")
        preferences.setActiveSourceId("src-a")
        runCurrent()

        assertEquals("cache dropped on switch", 0, cache.size())
        assertEquals(1L, cache.generation)
        assertNull(tracker.previous.value)
        assertNull(store.stored)
        assertEquals(1, store.clearCalls)

        // The A -> B switch behaves the same, and re-selecting the same source does not.
        seedCache(cache)
        tracker.record("10")
        tracker.record("-2")
        preferences.setActiveSourceId("src-b")
        runCurrent()

        assertEquals(0, cache.size())
        assertNull(cache.snapshot().firstOrNull())
        assertNull(tracker.previous.value)
        assertEquals(2, store.clearCalls)

        seedCache(cache)
        tracker.record("10")
        tracker.record("20")
        preferences.setActiveSourceId("src-b")
        runCurrent()

        assertEquals("unchanged source invalidates nothing", 1, cache.size())
        assertEquals("10", tracker.previous.value)
        assertEquals(2, store.clearCalls)
    }

    @Test
    fun `programme stamp change invalidates before serving while an unchanged stamp does not`() =
        runTest {
            val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
            val programmes =
                FakeProgrammeDao().apply {
                    this.programmes +=
                        programme("src-a", "ch1", START_MS, START_MS + HOUR_MS, title = "Before Swap")
                }
            val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
            preferences.setActiveSourceId("src-a")
            val store = FakeLastChannelStore()
            val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())
            val cache = GuideWindowCache()
            val composite =
                newComposite(
                    gateway = RecordingGatewayFetcher(),
                    loader = LocalGuideLoader(localIds, programmes),
                    cache = cache,
                    tracker = tracker,
                    preferences = preferences,
                )
            runCurrent()
            seedCache(cache)
            tracker.record("10")
            tracker.record("20")
            val startIso = formatGuideInstantUtc(START_MS)
            val endIso = formatGuideInstantUtc(END_MS)

            composite.fetch(startIso, endIso, listOf(-2), null) // first sight: records the stamp only
            composite.fetch(startIso, endIso, listOf(-2), null) // unchanged stamp
            assertEquals("unchanged stamp keeps the cache", 1, cache.size())
            assertEquals("unchanged stamp keeps the tracker", "10", tracker.previous.value)
            assertEquals(0, store.clearCalls)

            // Simulated commitProgrammeSwap: the source's programmes are replaced wholesale.
            programmes.programmes.clear()
            programmes.programmes +=
                programme("src-a", "ch1", START_MS, START_MS + HOUR_MS, title = "After Swap")
            programmes.programmes +=
                programme(
                    "src-a",
                    "ch1",
                    START_MS + HOUR_MS,
                    START_MS + 2 * HOUR_MS,
                    title = "Added By Swap",
                )
            val generationBefore = cache.generation

            val served = composite.fetch(startIso, endIso, listOf(-2), null).successData()

            assertEquals(
                listOf("After Swap", "Added By Swap"),
                served.programmes.getValue("-2").map { it.title },
            )
            assertEquals("cache was cleared before the fresh fetch was served", 0, cache.size())
            assertEquals(generationBefore + 1, cache.generation)
            assertNull(tracker.previous.value)
            assertEquals(1, store.clearCalls)

            seedCache(cache)
            tracker.record("10")
            tracker.record("20")
            composite.fetch(startIso, endIso, listOf(-2), null)
            assertEquals("the new stamp is now the recorded one", 1, cache.size())
            assertEquals("10", tracker.previous.value)
            assertEquals(1, store.clearCalls)
        }

    @Test
    fun `stamps are tracked per slice so another window does not invalidate`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, START_MS + HOUR_MS, title = "Early")
                this.programmes +=
                    programme("src-a", "ch1", END_MS, END_MS + HOUR_MS, title = "Late")
            }
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val store = FakeLastChannelStore()
        val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())
        val cache = GuideWindowCache()
        val composite =
            newComposite(
                gateway = RecordingGatewayFetcher(),
                loader = LocalGuideLoader(localIds, programmes),
                cache = cache,
                tracker = tracker,
                preferences = preferences,
            )
        runCurrent()
        composite.fetch(formatGuideInstantUtc(START_MS), formatGuideInstantUtc(END_MS), listOf(-2), null)
        composite.fetch(formatGuideInstantUtc(END_MS), formatGuideInstantUtc(END_MS + 3 * HOUR_MS), listOf(-2), null)
        seedCache(cache)
        tracker.record("10")
        tracker.record("20")

        composite.fetch(formatGuideInstantUtc(START_MS), formatGuideInstantUtc(END_MS), listOf(-2), null)

        assertEquals("a different slice's stamp must not drop the cache", 1, cache.size())
        assertEquals("10", tracker.previous.value)
        assertEquals(0, store.clearCalls)
    }

    @Test
    fun `mixed request with local stamp change avoids gateway 304 and preserves gateway rows`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, START_MS + HOUR_MS, title = "Local Before")
            }
        val gateway =
            RecordingGatewayFetcher { channelIds ->
                GatewayResult.Success(
                    GuideResponse(
                        programmes =
                            channelIds.associate {
                                it.toString() to listOf(gatewayProgramme(it))
                            },
                    ),
                    etag = "gw-v1",
                )
            }
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val cache = GuideWindowCache()
        val composite =
            newComposite(
                gateway = gateway,
                loader = LocalGuideLoader(localIds, programmes),
                cache = cache,
                tracker = LastChannelTracker(FakeLastChannelStore(), FakeLiveTvProfileGate()),
                preferences = preferences,
            )
        runCurrent()
        val startIso = formatGuideInstantUtc(START_MS)
        val endIso = formatGuideInstantUtc(END_MS)

        // First fetch records the stamp.
        composite.fetch(startIso, endIso, listOf(-2, 5), null)
        // Change local programmes so stamp changes.
        programmes.programmes.clear()
        programmes.programmes += programme("src-a", "ch1", START_MS, START_MS + HOUR_MS, title = "Local After")
        programmes.programmes += programme("src-a", "ch1", START_MS + HOUR_MS, START_MS + 2 * HOUR_MS, title = "Local Extra")

        val merged = composite.fetch(startIso, endIso, listOf(-2, 5), "gw-v1").successData()

        assertNull("stamp change clears ifNoneMatch so gateway sends fresh rows", gateway.requests.last().ifNoneMatch)
        assertEquals(setOf("-2", "5"), merged.programmes.keys)
        assertEquals(listOf("Local After", "Local Extra"), merged.programmes.getValue("-2").map { it.title })
        assertEquals(listOf("Gateway 5"), merged.programmes.getValue("5").map { it.title })
    }

    @Test
    fun `mixed request falling back after gateway 304 and local stamp change preserves cached gateway rows`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes =
            FakeProgrammeDao().apply {
                this.programmes += programme("src-a", "ch1", START_MS, START_MS + HOUR_MS, title = "Local Before")
            }
        var returnNotModified = false
        val gateway =
            RecordingGatewayFetcher { channelIds ->
                if (returnNotModified) {
                    GatewayResult.NotModified
                } else {
                    GatewayResult.Success(
                        GuideResponse(
                            programmes =
                                channelIds.associate {
                                    it.toString() to listOf(gatewayProgramme(it))
                                },
                        ),
                        etag = "gw-v1",
                    )
                }
            }
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val cache = GuideWindowCache()
        val composite =
            newComposite(
                gateway = gateway,
                loader = LocalGuideLoader(localIds, programmes),
                cache = cache,
                tracker = LastChannelTracker(FakeLastChannelStore(), FakeLiveTvProfileGate()),
                preferences = preferences,
            )
        runCurrent()
        val startIso = formatGuideInstantUtc(START_MS)
        val endIso = formatGuideInstantUtc(END_MS)

        // Seed cache via GuideWindowLoader so the previous gateway entry exists in cache.
        val loader = GuideWindowLoader(cache = cache, fetcher = composite)
        loader.window(START_MS, listOf(-2, 5))

        // Change local programmes and force gateway to answer 304 even with null ifNoneMatch.
        programmes.programmes.clear()
        programmes.programmes += programme("src-a", "ch1", START_MS, START_MS + HOUR_MS, title = "Local After")
        programmes.programmes += programme("src-a", "ch1", START_MS + HOUR_MS, START_MS + 2 * HOUR_MS, title = "Local Extra")
        returnNotModified = true

        val merged = composite.fetch(startIso, endIso, listOf(-2, 5), "gw-v1") as GatewayResult.Success<GuideResponse>

        assertEquals(setOf("-2", "5"), merged.data.programmes.keys)
        assertEquals(listOf("Local After", "Local Extra"), merged.data.programmes.getValue("-2").map { it.title })
        assertEquals(listOf("Gateway 5"), merged.data.programmes.getValue("5").map { it.title })
        assertEquals("gw-v1", merged.etag)
    }

    @Test
    fun `stamp maps in LocalGuideLoader and CompositeGuideWindowFetcher stay bounded`() = runTest {
        val localIds = FakeLocalChannelIdDao().apply { add("src-a", "ch1", -2) }
        val programmes = FakeProgrammeDao()
        val loader = LocalGuideLoader(localIds, programmes)
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val composite =
            newComposite(
                gateway = RecordingGatewayFetcher(),
                loader = loader,
                cache = GuideWindowCache(),
                tracker = LastChannelTracker(FakeLastChannelStore(), FakeLiveTvProfileGate()),
                preferences = preferences,
            )
        runCurrent()

        repeat(LocalGuideLoader.MAX_STAMPS + 20) { index ->
            val startIso = formatGuideInstantUtc(START_MS + index * HOUR_MS)
            val endIso = formatGuideInstantUtc(START_MS + (index + 1) * HOUR_MS)
            composite.fetch(startIso, endIso, listOf(-2), null)
        }

        assertEquals(LocalGuideLoader.MAX_STAMPS, loader.stampCacheSize())
        assertEquals(CompositeGuideWindowFetcher.MAX_STAMPS, composite.stampCacheSize())
    }

    private fun TestScope.newComposite(
        gateway: GuideWindowFetcher,
        loader: LocalGuideLoader,
        cache: GuideWindowCache,
        tracker: LastChannelTracker,
        preferences: LiveTvPreferences,
    ): CompositeGuideWindowFetcher =
        CompositeGuideWindowFetcher(
            gatewayFetcher = gateway,
            localFetcher = LocalGuideWindowFetcher(loader, preferences),
            cache = cache,
            lastChannelTracker = tracker,
            preferences = preferences,
            scope = backgroundScope,
        )

    private fun GatewayResult<GuideResponse>.successData(): GuideResponse {
        val success =
            this as? GatewayResult.Success<GuideResponse> ?: error("expected Success, was $this")
        return success.data
    }

    private fun seedCache(cache: GuideWindowCache) {
        cache.put(
            GuideWindowCache.Key.of(START_MS, listOf(-2)),
            GuideWindowEntry(
                startUtcMs = START_MS,
                endUtcMs = END_MS,
                programmesByChannelId =
                    mapOf(
                        -2 to
                            listOf(
                                GuideProgrammeDto(
                                    id = "stale",
                                    start = formatGuideInstantUtc(START_MS),
                                    end = formatGuideInstantUtc(END_MS),
                                    title = "Stale",
                                ),
                            ),
                    ),
                etag = "stale-etag",
                fetchedAtMs = 0L,
            ),
        )
    }

    private fun programme(
        sourceId: String,
        externalId: String,
        startUtcMs: Long,
        endUtcMs: Long,
        title: String,
        desc: String? = null,
        categoryText: String = "",
    ) = LiveProgrammeEntity(
        sourceId = sourceId,
        channelExternalId = externalId,
        startUtcMs = startUtcMs,
        endUtcMs = endUtcMs,
        title = title,
        desc = desc,
        categoryText = categoryText,
    )

    private class RecordingGatewayFetcher(
        private val answer: (List<Int>) -> GatewayResult<GuideResponse> = { channelIds ->
            GatewayResult.Success(
                GuideResponse(
                    programmes =
                        channelIds.associate {
                            it.toString() to listOf(LocalGuideLoaderTest.gatewayProgramme(it))
                        },
                ),
                etag = "gw-etag",
            )
        },
    ) : GuideWindowFetcher {
        data class Request(
            val start: String,
            val end: String,
            val channelIds: List<Int>,
            val ifNoneMatch: String?,
        )

        val requests = mutableListOf<Request>()

        override suspend fun fetch(
            start: String,
            end: String,
            channelIds: List<Int>,
            ifNoneMatch: String?,
        ): GatewayResult<GuideResponse> {
            requests += Request(start, end, channelIds, ifNoneMatch)
            return answer(channelIds)
        }
    }

    /** In-memory [ProgrammeDao] with the real overlap query and the inherited staging swap. */
    private class FakeProgrammeDao : ProgrammeDao {
        val programmes: MutableList<LiveProgrammeEntity> = mutableListOf()
        private val staging: MutableList<LiveProgrammeStagingEntity> = mutableListOf()

        data class WindowQuery(
            val sourceId: String,
            val ids: List<String>,
            val windowStart: Long,
            val windowEnd: Long,
        )

        val queries = mutableListOf<WindowQuery>()

        override suspend fun getProgrammesInWindow(
            sourceId: String,
            ids: List<String>,
            windowStart: Long,
            windowEnd: Long,
        ): List<LiveProgrammeEntity> {
            queries += WindowQuery(sourceId, ids, windowStart, windowEnd)
            return programmes
                .filter { programme ->
                    programme.sourceId == sourceId &&
                        programme.channelExternalId in ids &&
                        programme.endUtcMs > windowStart &&
                        programme.startUtcMs < windowEnd
                }
                .sortedWith(compareBy<LiveProgrammeEntity>({ it.channelExternalId }, { it.startUtcMs }))
        }

        override suspend fun insertStaging(programmes: List<LiveProgrammeStagingEntity>) {
            staging += programmes
        }

        override suspend fun deleteEndedBefore(cutoffMs: Long) {
            programmes.removeAll { it.endUtcMs < cutoffMs }
        }

        override suspend fun distinctSourceIds(): List<String> = programmes.map { it.sourceId }.distinct()

        override suspend fun deleteEndedBeforeForSource(sourceId: String, cutoffMs: Long) {
            programmes.removeAll { it.sourceId == sourceId && it.endUtcMs < cutoffMs }
        }

        override suspend fun clearStaging(sourceId: String) {
            staging.removeAll { it.sourceId == sourceId }
        }

        override suspend fun deleteProgrammesForSource(sourceId: String) {
            programmes.removeAll { it.sourceId == sourceId }
        }

        override suspend fun insertStagedIntoProgrammes(sourceId: String) {
            programmes +=
                staging
                    .filter { it.sourceId == sourceId }
                    .map { row ->
                        LiveProgrammeEntity(
                            sourceId = row.sourceId,
                            channelExternalId = row.channelExternalId,
                            startUtcMs = row.startUtcMs,
                            endUtcMs = row.endUtcMs,
                            title = row.title,
                            desc = row.desc,
                            categoryText = row.categoryText,
                            iconUrl = row.iconUrl,
                        )
                    }
        }
    }

    /** In-memory [LocalChannelIdDao]; only the lookups the loader makes are exercised. */
    private class FakeLocalChannelIdDao : LocalChannelIdDao {
        private val rows = LinkedHashMap<Pair<String, String>, LiveLocalIdEntity>()

        var findByLocalIdCalls: Int = 0
            private set

        var findByLocalIdsCalls: Int = 0
            private set

        fun add(sourceId: String, externalId: String, localId: Int) {
            rows[sourceId to externalId] = LiveLocalIdEntity(sourceId, externalId, localId)
        }

        override suspend fun minLocalIdAcrossAllSources(): Int? = rows.values.minOfOrNull { it.localId }

        override suspend fun getCounterRow(): LiveLocalIdEntity? = rows["__counter" to ""]

        override suspend fun updateCounter(localId: Int) {
            val key = "__counter" to ""
            rows[key]?.let { rows[key] = it.copy(localId = localId) }
        }

        override suspend fun find(sourceId: String, externalId: String): LiveLocalIdEntity? =
            rows[sourceId to externalId]

        override suspend fun findByExternalIds(
            sourceId: String,
            externalIds: List<String>,
        ): List<LiveLocalIdEntity> = externalIds.mapNotNull { rows[sourceId to it] }

        override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? {
            findByLocalIdCalls++
            return rows.values.firstOrNull { it.localId == localId && it.sourceId != "__counter" }
        }

        override suspend fun findByLocalIds(localIds: List<Int>): List<LiveLocalIdEntity> {
            findByLocalIdsCalls++
            val wanted = localIds.toSet()
            return rows.values.filter { it.localId in wanted && it.sourceId != "__counter" }
        }

        override suspend fun insert(row: LiveLocalIdEntity) {
            rows[row.sourceId to row.externalId] = row
        }

        override suspend fun insertAll(newRows: List<LiveLocalIdEntity>) {
            newRows.forEach { row -> rows[row.sourceId to row.externalId] = row }
        }

        override suspend fun deleteForSource(sourceId: String) {
            rows.keys.filter { it.first == sourceId }.forEach { rows.remove(it) }
        }
    }

    /** In-memory [LastChannelStore] that counts clears so a test can pin them exactly. */
    private class FakeLastChannelStore : LastChannelStore {
        var stored: String? = null

        var clearCalls: Int = 0
            private set

        override suspend fun load(): String? = stored

        override suspend fun save(channelId: String?) {
            if (channelId == null) clearCalls++
            stored = channelId
        }
    }

    private companion object {
        fun gatewayProgramme(channelId: Int) = GuideProgrammeDto(
            id = "gw-$channelId",
            start = formatGuideInstantUtc(START_MS),
            end = formatGuideInstantUtc(END_MS),
            title = "Gateway $channelId",
        )

        val SOURCE_A: SourceId = SourceId("src-a")
        const val HOUR_MS: Long = 3_600_000L
        const val MINUTE_MS: Long = 60_000L

        /** 2025-12-15T12:00:00Z, aligned to a 3-hour guide window. */
        const val START_MS: Long = 1_765_800_000_000L
        const val END_MS: Long = START_MS + 3 * HOUR_MS
    }
}
