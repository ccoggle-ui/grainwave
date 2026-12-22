// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — todo 11 caps this work to five named files; the fake DAO/writer/fetcher live with their owner test.
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupChannelCount
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.source.FetchResponse
import app.grainwave.livetv.source.ParsedChannel
import app.grainwave.livetv.source.ParsedProgramme
import app.grainwave.livetv.source.SourceCapabilities
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceWriter
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The local catalog adapter over a fake [LiveCacheDao]: source-scoped state with LOCAL
 * capabilities, duplicate-number file order, local-only favorites, the structural absence of any
 * gateway API, and the no-gateway case where the old gateway error state never surfaces.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalChannelRepositoryTest {

    private val scopeA = "src:src-a"
    private val scopeB = "src:src-b"

    @Test
    fun `state is scoped to the one source and carries LOCAL capabilities`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedGroup(scopeA, groupId = 101, sortIndex = 0, name = "News")
        dao.seedGroup(scopeB, groupId = 202, sortIndex = 0, name = "Other Source Group")
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 5.0, name = "Beta")
        dao.seedChannel(scopeB, id = "-9", sortIndex = 0, number = 1.0, name = "Foreign Channel", groupId = 202)
        val repository = LocalChannelRepository(sourceId = SOURCE_A, dao = dao)

        val state = repository.state.first { it.readyForFirstPaint }

        assertEquals(SourceCapabilities.LOCAL, state.capabilities)
        assertEquals("only this source's channels are emitted", listOf("-2"), state.channels.map { it.channelId })
        assertEquals(
            "Favorites and All come first, then this source's groups",
            listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "101"),
            state.groups.map { it.id },
        )
        assertEquals("the group carries its stable-hash id as the gateway group id", 101, state.group("101")?.gatewayGroupId)
        assertNull("the other source's group is not present", state.group("202"))
        assertNull("no gateway error surfaces on the local path", state.error)
    }

    @Test
    fun `duplicate channel numbers keep file order and unnumbered channels come last`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedGroup(scopeA, groupId = 101, sortIndex = 0, name = "News")
        // Same number 7.0 in reverse file order vs names: Zulu is first in the file.
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 7.0, name = "Zulu")
        dao.seedChannel(scopeA, id = "-3", sortIndex = 1, number = 7.0, name = "Mike")
        dao.seedChannel(scopeA, id = "-4", sortIndex = 2, number = 7.0, name = "Alpha")
        dao.seedChannel(scopeA, id = "-5", sortIndex = 9, number = 3.0, name = "Earlier Number")
        dao.seedChannel(scopeA, id = "-6", sortIndex = 0, number = null, name = "Unnumbered")
        val repository = LocalChannelRepository(sourceId = SOURCE_A, dao = dao)

        val state = repository.state.first { it.readyForFirstPaint }

        assertEquals(
            "by number, duplicates by file order (sortIndex), unnumbered last",
            listOf("-5", "-2", "-3", "-4", "-6"),
            state.channels.map { it.channelId },
        )
        assertEquals(
            listOf("-5", "-2", "-3", "-4", "-6"),
            state.channelsForGroup(ChannelGroupIds.ALL).map { it.channelId },
        )
    }

    @Test
    fun `first emission is a bounded page with full group counts and the full catalog follows`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedGroup(scopeA, groupId = 101, sortIndex = 0, name = "News")
        dao.seedGroup(scopeA, groupId = 102, sortIndex = 1, name = "Sports")
        // 300 channels numbered in file order: the first page is the lowest-numbered 120.
        for (index in 0 until 300) {
            dao.seedChannel(
                scopeA,
                id = "-${index + 2}",
                sortIndex = index,
                number = (index + 1).toDouble(),
                name = "Channel ${index + 1}",
                groupId = if (index < 200) 101 else 102,
            )
        }
        val repository =
            LocalChannelRepository(
                sourceId = SOURCE_A,
                dao = dao,
                ioDispatcher = StandardTestDispatcher(testScheduler),
            )

        // The full catalog must not be queried until the guide reports first paint: collect
        // in the background, settle the first page, and prove the full-catalog flow has not
        // been collected yet, then release the gate and prove the full emission follows.
        val emissions = mutableListOf<ChannelsState>()
        backgroundScope.launch { repository.state.take(2).collect { emissions.add(it) } }
        runCurrent()

        assertEquals("only the bounded first page is delivered before first paint", 1, emissions.size)
        assertEquals(
            "the full-catalog query is not issued before the first page is consumed",
            0,
            dao.observeChannelsCollections,
        )

        repository.onGuideFirstPaint()
        runCurrent()

        assertEquals("the full catalog follows once first paint is reported", 2, emissions.size)
        val first = emissions[0]
        val expectedPageIds = (0 until LocalChannelRepository.FIRST_PAINT_CHANNEL_LIMIT).map { "-${it + 2}" }

        assertEquals(
            "the first paint loads at most the bounded page, not the whole catalog",
            expectedPageIds,
            first.channels.map { it.channelId },
        )
        assertEquals("the All group still reports the full catalog size", 300, first.group(ChannelGroupIds.ALL)?.count)
        assertEquals(200, first.group("101")?.count)
        assertEquals(100, first.group("102")?.count)
        assertTrue(
            "real groups carry no rows in the bounded emission",
            first.channelsForGroup("101").isEmpty(),
        )

        val full = emissions[1]
        assertEquals("the full catalog follows the bounded page", 300, full.channels.size)
        assertEquals(300, full.group(ChannelGroupIds.ALL)?.channels?.size)
        assertEquals(200, full.channelsForGroup("101").size)
        assertEquals(
            "the first page is the prefix of the full display order",
            expectedPageIds,
            full.channels.take(LocalChannelRepository.FIRST_PAINT_CHANNEL_LIMIT).map { it.channelId },
        )
    }

    /**
     * The bounded page is queried at construction on the injected dispatcher, so the Room work
     * overlaps whatever the collecting thread does next (first composition on a cold open)
     * instead of starting only when the first collector arrives.
     */
    @Test
    fun `the first page is queried at construction and reused by the first collector`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 1.0, name = "One")
        val repository =
            LocalChannelRepository(
                sourceId = SOURCE_A,
                dao = dao,
                ioDispatcher = StandardTestDispatcher(testScheduler),
            )
        advanceUntilIdle()

        assertEquals("the bounded page query starts at construction, before any collection", 1, dao.firstChannelsCalls)
        val state = repository.state.first { it.readyForFirstPaint }
        assertEquals(listOf("-2"), state.channels.map { it.channelId })
        assertEquals("collecting reuses the warmed page instead of re-querying", 1, dao.firstChannelsCalls)
    }

    @Test
    fun `firstPageWarmUp retries after a transient failure`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 1.0, name = "One")
        dao.failNextFirstChannels = true
        val repository =
            LocalChannelRepository(
                sourceId = SOURCE_A,
                dao = dao,
                ioDispatcher = StandardTestDispatcher(testScheduler),
            )
        advanceUntilIdle()

        assertEquals("the eager warm-up runs once at construction", 1, dao.firstChannelsCalls)

        val recovered = repository.state.first { it.readyForFirstPaint }
        assertEquals("the failed warm-up is cleared so the collector retries", 2, dao.firstChannelsCalls)
        assertEquals(listOf("-2"), recovered.channels.map { it.channelId })
    }

    @Test
    fun `loadFavoriteChannels chunks queries to stay under SQLite bind limit`() = runTest {
        val dao = FakeLiveCacheDao()
        for (index in 0 until 1_950) {
            val id = "-${index + 2}"
            dao.seedChannel(scopeA, id = id, sortIndex = index, number = (index + 1).toDouble(), name = "Ch $index")
            dao.seedFavorite(scopeA, channelId = id, position = index)
        }
        val repository = LocalChannelRepository(sourceId = SOURCE_A, dao = dao)

        val state = repository.state.first { it.readyForFirstPaint }

        assertEquals(1_950, state.favoriteIds.size)
        assertTrue(
            "expected chunked getChannelsByIds calls <= 900, got ${dao.getChannelsByIdsBatchSizes}",
            dao.getChannelsByIdsBatchSizes.isNotEmpty() && dao.getChannelsByIdsBatchSizes.all { it <= 900 },
        )
        assertEquals(listOf(900, 900, 150), dao.getChannelsByIdsBatchSizes)
    }

    @Test
    fun `a failed refresh backs off automatic cold-start refreshes across instances`() = runTest {
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val dao = FakeLiveCacheDao()
        dao.seedSource(source(id = "src-a", playlistUrl = PLAYLIST_URL, lastRefreshMs = null))
        var fetchCalls = 0
        val failingFactory: (app.grainwave.livetv.source.SourceConfig) -> SourceFetcher = { _ ->
            object : SourceFetcher {
                override suspend fun open(url: String, headers: Map<String, String>): FetchResponse {
                    fetchCalls++
                    throw IOException("offline")
                }
            }
        }

        // First cold start attempts refresh and fails -> records 5-minute backoff.
        LocalChannelRepository(
            sourceId = SOURCE_A,
            dao = dao,
            importer = SourceImporter(ioDispatcher = ioDispatcher),
            writer = RecordingWriter(),
            fetcherFactory = failingFactory,
            scope = backgroundScope,
            ioDispatcher = ioDispatcher,
            clockMs = { NOW_MS },
        )
        runCurrent()
        assertEquals(1, fetchCalls)

        // Second cold start 1 minute later must skip auto-refresh due to persisted backoff.
        LocalChannelRepository(
            sourceId = SOURCE_A,
            dao = dao,
            importer = SourceImporter(ioDispatcher = ioDispatcher),
            writer = RecordingWriter(),
            fetcherFactory = failingFactory,
            scope = backgroundScope,
            ioDispatcher = ioDispatcher,
            clockMs = { NOW_MS + 60_000L },
        )
        runCurrent()
        assertEquals(1, fetchCalls)

        // Third cold start after the 5-minute backoff expires retries once.
        LocalChannelRepository(
            sourceId = SOURCE_A,
            dao = dao,
            importer = SourceImporter(ioDispatcher = ioDispatcher),
            writer = RecordingWriter(),
            fetcherFactory = failingFactory,
            scope = backgroundScope,
            ioDispatcher = ioDispatcher,
            clockMs = { NOW_MS + LocalChannelRepository.INITIAL_BACKOFF_MS + 1_000L },
        )
        runCurrent()
        assertEquals(2, fetchCalls)
    }

    @Test
    fun `the loaded preferences snapshot exposes the active source only after a collection`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        assertNull(preferences.currentActiveSourceIdIfLoaded)

        preferences.setActiveSourceId("src-a")
        assertNull("an edit alone does not load the snapshot", preferences.currentActiveSourceIdIfLoaded)

        preferences.state.first()
        assertEquals("src-a", preferences.currentActiveSourceIdIfLoaded)
    }

    @Test
    fun `the composite resolves the active delegate on its scope before any collector arrives`() = runTest {
        val gateway = FakeGuideSource(ChannelsState(error = ChannelsError.NoGateway))
        val local =
            FakeGuideSource(
                ChannelsState(
                    channels = listOf(entity(scopeA, "-2", 0, 1.0, "Local One")),
                    capabilities = SourceCapabilities.LOCAL,
                ),
            )
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        var factoryCalls = 0
        CompositeChannelSource(gateway = gateway, preferences = preferences, scope = backgroundScope) { sourceId ->
            factoryCalls += 1
            assertEquals(SOURCE_A, sourceId)
            local
        }
        runCurrent()

        assertEquals("the local delegate is constructed on the scope, before collection", 1, factoryCalls)
    }

    @Test
    fun `setFavorites writes only this source's scope`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 1.0, name = "One")
        dao.seedChannel(scopeA, id = "-3", sortIndex = 1, number = 2.0, name = "Two")
        dao.seedFavorite(scopeB, channelId = "-9", position = 0)
        val repository = LocalChannelRepository(sourceId = SOURCE_A, dao = dao)

        assertTrue(repository.setFavorites(listOf("-3", "-2")))

        assertEquals(
            "this source's favorites were replaced in the given order",
            listOf("-3", "-2"),
            dao.getFavorites(scopeA).map { it.channelId },
        )
        assertEquals(
            "the other source's favorites are untouched",
            listOf("-9"),
            dao.getFavorites(scopeB).map { it.channelId },
        )
        assertTrue("no gateway-session scope gained favorites", dao.getFavorites("no-session").isEmpty())
        val state = repository.state.first { it.favoriteIds == setOf("-3", "-2") }
        assertEquals(listOf("-3", "-2"), state.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId })
    }

    @Test
    fun `the repository has no gateway API anywhere in its constructor or fields`() {
        val apiFieldTypes =
            LocalChannelRepository::class.java.declaredFields.map { it.type } +
                LocalChannelRepository::class.java.declaredConstructors.flatMap { it.parameterTypes.toList() }
        assertTrue(
            "no LiveTvApi field or constructor parameter exists, so no gateway call is possible",
            apiFieldTypes.none { LiveTvApi::class.java.isAssignableFrom(it) },
        )
    }

    @Test
    fun `with a local source active the composite emits local channels and never touches the gateway`() = runTest {
        val gateway = FakeGuideSource(ChannelsState(error = ChannelsError.NoGateway))
        val local =
            FakeGuideSource(
                ChannelsState(
                    channels = listOf(entity(scopeA, "-2", 0, 1.0, "Local One")),
                    capabilities = SourceCapabilities.LOCAL,
                ),
            )
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId("src-a")
        val composite =
            CompositeChannelSource(gateway = gateway, preferences = preferences) { sourceId ->
                assertEquals(SOURCE_A, sourceId)
                local
            }

        val state = composite.state.first { it.readyForFirstPaint }

        assertEquals(SourceCapabilities.LOCAL, state.capabilities)
        assertNull("the gateway NoGateway error never surfaces on the local path", state.error)
        assertTrue(composite.setFavorites(listOf("-2")))
        assertEquals(ChannelsRefreshResult.Updated, composite.refresh())
        assertEquals(listOf(listOf("-2")), local.setFavoritesCalls)
        assertEquals(1, local.refreshCalls)
        assertTrue("the gateway delegate was never used", gateway.setFavoritesCalls.isEmpty())
        assertEquals(0, gateway.refreshCalls)

        preferences.setActiveSourceId("gateway")
        assertTrue(composite.setFavorites(listOf("42")))
        assertEquals(listOf(listOf("42")), gateway.setFavoritesCalls)
    }

    @Test
    fun `with gateway stored but unavailable the composite falls back to the first enabled local source`() =
        runTest {
            val gateway = FakeGuideSource(ChannelsState(error = ChannelsError.NoGateway))
            val local =
                FakeGuideSource(
                    ChannelsState(
                        channels = listOf(entity(scopeA, "-2", 0, 1.0, "Local One")),
                        capabilities = SourceCapabilities.LOCAL,
                    ),
                )
            val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
            preferences.setActiveSourceId("gateway")
            val resolver =
                EffectiveSourceResolver(
                    availability = flowOf(LiveTvAvailability.NoGateway),
                    hasEnabledLocalSource = flowOf(true),
                    firstEnabledLocalSourceId = { "src-a" },
                )
            val composite =
                CompositeChannelSource(
                    gateway = gateway,
                    preferences = preferences,
                    effectiveSourceResolver = resolver,
                ) { sourceId ->
                    assertEquals(SOURCE_A, sourceId)
                    local
                }

            val state = composite.state.first { it.readyForFirstPaint }

            assertEquals(SourceCapabilities.LOCAL, state.capabilities)
            assertEquals(listOf("-2"), state.channels.map { it.channelId })
            assertNull("the gateway NoGateway error never surfaces on the fallback path", state.error)
            assertTrue(composite.setFavorites(listOf("-2")))
            assertEquals(ChannelsRefreshResult.Updated, composite.refresh())
            assertEquals(listOf(listOf("-2")), local.setFavoritesCalls)
            assertEquals(1, local.refreshCalls)
            assertTrue("the gateway delegate was never used", gateway.setFavoritesCalls.isEmpty())
            assertEquals(0, gateway.refreshCalls)
            assertEquals(
                "the stored active source is never rewritten by the fallback",
                "gateway",
                preferences.activeSourceId.first(),
            )
        }

    @Test
    fun `refresh re-runs the importer with the stored selected groups`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedSource(
            source(
                id = "src-a",
                playlistUrl = PLAYLIST_URL,
                selectedGroupsJson = """["News"]""",
                lastRefreshMs = NOW_MS,
            ),
        )
        val writer = RecordingWriter()
        val fetcher = FakeFetcher(PLAYLIST_URL, playlistBody())
        val repository =
            LocalChannelRepository(
                sourceId = SOURCE_A,
                dao = dao,
                importer = SourceImporter(),
                writer = writer,
                fetcherFactory = { fetcher },
            )

        assertEquals(ChannelsRefreshResult.Updated, repository.refresh())

        assertEquals(listOf(PLAYLIST_URL), fetcher.openedUrls)
        val replace = writer.replaceCalls.single()
        assertEquals(SOURCE_A, replace.sourceId)
        assertEquals("only the stored selected group was imported", listOf("News One"), replace.channels.map { it.name })
    }

    @Test
    fun `a failed refresh reports unavailable and leaves the writer untouched`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedSource(source(id = "src-a", playlistUrl = PLAYLIST_URL, lastRefreshMs = NOW_MS))
        val writer = RecordingWriter()
        val repository =
            LocalChannelRepository(
                sourceId = SOURCE_A,
                dao = dao,
                importer = SourceImporter(),
                writer = writer,
                fetcherFactory = { _ -> FailingFetcher() },
            )

        val outcome = repository.refresh()

        assertTrue(outcome is ChannelsRefreshResult.Failed)
        assertTrue((outcome as ChannelsRefreshResult.Failed).error is ChannelsError.Unavailable)
        assertTrue("no catalog write happened", writer.replaceCalls.isEmpty())
        assertTrue("no EPG staging happened", writer.totalCalls == 0)
    }

    @Test
    fun `init triggers one foreground refresh only when the source is stale`() = runTest {
        // The importer must share the repository's test-scheduler dispatcher: its default
        // Dispatchers.IO hop is invisible to runCurrent, so the refresh would not settle.
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val staleDao = FakeLiveCacheDao()
        staleDao.seedSource(
            source(id = "src-a", playlistUrl = PLAYLIST_URL, lastRefreshMs = NOW_MS - 13L * 60L * 60L * 1000L),
        )
        val staleWriter = RecordingWriter()
        LocalChannelRepository(
            sourceId = SOURCE_A,
            dao = staleDao,
            importer = SourceImporter(ioDispatcher = ioDispatcher),
            writer = staleWriter,
            fetcherFactory = { FakeFetcher(PLAYLIST_URL, playlistBody()) },
            scope = backgroundScope,
            ioDispatcher = ioDispatcher,
            clockMs = { NOW_MS },
        )
        // runCurrent, not advanceUntilIdle: advanceUntilIdle stops once only backgroundScope work
        // remains, so it would never run the init launch. The refresh chain is delay-free, so
        // runCurrent settles it deterministically at the current virtual time.
        runCurrent()
        assertEquals("a stale source refreshed once on init", 1, staleWriter.replaceCalls.size)

        val freshDao = FakeLiveCacheDao()
        freshDao.seedSource(source(id = "src-a", playlistUrl = PLAYLIST_URL, lastRefreshMs = NOW_MS))
        val freshWriter = RecordingWriter()
        LocalChannelRepository(
            sourceId = SOURCE_A,
            dao = freshDao,
            importer = SourceImporter(ioDispatcher = ioDispatcher),
            writer = freshWriter,
            fetcherFactory = { FakeFetcher(PLAYLIST_URL, playlistBody()) },
            scope = backgroundScope,
            ioDispatcher = ioDispatcher,
            clockMs = { NOW_MS },
        )
        runCurrent()
        assertTrue("a fresh source did not refresh on init", freshWriter.replaceCalls.isEmpty())
    }

    @Test
    fun `the enabled-local-source probe tracks enabled non-gateway rows`() = runTest {
        val dao = FakeLiveCacheDao()
        dao.seedSource(source(id = "gateway", kind = "GATEWAY", enabled = true))
        dao.seedSource(source(id = "src-off", kind = "M3U", enabled = false))
        val probe = EnabledLocalSourceProbe(dao)

        assertFalse(probe.hasEnabledLocalSource.first())

        dao.seedSource(source(id = "src-a", kind = "M3U", enabled = true))
        assertFalse(probe.lastKnown)
        assertTrue(probe.hasEnabledLocalSource.first { it })
        assertTrue("a later collector can start from the last answer", probe.lastKnown)
    }

    private fun entity(
        scope: String,
        id: String,
        sortIndex: Int,
        number: Double?,
        name: String,
        groupId: Int = 101,
    ): LiveChannelEntity =
        LiveChannelEntity(
            scope = scope,
            channelId = id,
            sortIndex = sortIndex,
            number = number,
            name = name,
            groupId = groupId,
            externalId = "ext-$id",
            streamRef = "http://stream.example.invalid/$id",
        )

    private fun source(
        id: String,
        kind: String = "M3U",
        enabled: Boolean = true,
        playlistUrl: String? = PLAYLIST_URL,
        selectedGroupsJson: String? = null,
        lastRefreshMs: Long? = null,
    ): LiveSourceEntity =
        LiveSourceEntity(
            sourceId = id,
            kind = kind,
            label = id,
            playlistUrl = playlistUrl,
            epgUrl = null,
            credentialRef = null,
            enabled = enabled,
            headersJson = "{}",
            hideAdultGroups = false,
            adultKeywordsJson = "[]",
            tlsPinSha256 = null,
            selectedGroupsJson = selectedGroupsJson,
            lastRefreshMs = lastRefreshMs,
            lastRefreshError = null,
            epgMatchedCount = 0,
            channelCount = 0,
            createdAtMs = 0L,
        )

    private fun playlistBody(): ByteArray =
        """
        #EXTM3U
        #EXTINF:-1 group-title="News",News One
        http://stream.example.invalid/news-one
        #EXTINF:-1 group-title="Sports",Sport One
        http://stream.example.invalid/sport-one
        """.trimIndent().toByteArray(Charsets.UTF_8)

    private companion object {
        val SOURCE_A: SourceId = SourceId("src-a")
        const val PLAYLIST_URL: String = "https://example.invalid/list.m3u8"
        const val NOW_MS: Long = 1_000_000_000_000L
    }

    /** In-memory [LiveCacheDao] with per-table flows, mirroring Room's scope filtering. */
    private class FakeLiveCacheDao : LiveCacheDao {
        private val metas = MutableStateFlow<Map<String, LiveCacheMeta>>(emptyMap())
        private val groups = MutableStateFlow<List<LiveGroupEntity>>(emptyList())
        private val channels = MutableStateFlow<List<LiveChannelEntity>>(emptyList())
        private val favorites = MutableStateFlow<List<LiveFavoriteEntity>>(emptyList())
        private val channelOrder = MutableStateFlow<List<LiveChannelOrderEntity>>(emptyList())
        private val sources = MutableStateFlow<List<LiveSourceEntity>>(emptyList())

        /** How many times a collector has consumed [observeChannels] (the full-catalog query). */
        var observeChannelsCollections: Int = 0
            private set

        /**
         * How many times the bounded first-page query has run. The interface default
         * [getFirstChannels] always calls [getNumberedFirstChannels] exactly once, so the
         * counter lives there and still counts one per first-page read.
         */
        var firstChannelsCalls: Int = 0
            private set

        var failNextFirstChannels: Boolean = false

        val getChannelsByIdsBatchSizes = mutableListOf<Int>()

        fun seedGroup(scope: String, groupId: Int, sortIndex: Int, name: String) {
            groups.value += LiveGroupEntity(scope = scope, groupId = groupId, sortIndex = sortIndex, name = name)
        }

        fun seedChannel(scope: String, id: String, sortIndex: Int, number: Double?, name: String, groupId: Int = 101) {
            channels.value +=
                LiveChannelEntity(
                    scope = scope,
                    channelId = id,
                    sortIndex = sortIndex,
                    number = number,
                    name = name,
                    groupId = groupId,
                    externalId = "ext-$id",
                    streamRef = "http://stream.example.invalid/$id",
                )
        }

        fun seedFavorite(scope: String, channelId: String, position: Int) {
            favorites.value += LiveFavoriteEntity(scope = scope, channelId = channelId, position = position)
        }

        fun seedSource(entity: LiveSourceEntity) {
            sources.value = sources.value.filterNot { it.sourceId == entity.sourceId } + entity
        }

        override fun observeMeta(scope: String): Flow<LiveCacheMeta?> =
            metas.map { it[scope] }

        override fun observeGroups(scope: String): Flow<List<LiveGroupEntity>> =
            groups.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.sortIndex } }

        override fun observeChannels(scope: String): Flow<List<LiveChannelEntity>> =
            channels
                .map { rows -> rows.filter { it.scope == scope }.sortedBy { it.sortIndex } }
                .onEach { observeChannelsCollections += 1 }

        override fun observeFavorites(scope: String): Flow<List<LiveFavoriteEntity>> =
            favorites.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.position } }

        override fun observeChannelOrder(scope: String): Flow<List<LiveChannelOrderEntity>> =
            channelOrder.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.position } }

        override suspend fun getMeta(scope: String): LiveCacheMeta? = metas.value[scope]

        override suspend fun getGroups(scope: String): List<LiveGroupEntity> =
            groups.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

        override suspend fun getChannels(scope: String): List<LiveChannelEntity> =
            channels.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

        override suspend fun getFavorites(scope: String): List<LiveFavoriteEntity> =
            favorites.value.filter { it.scope == scope }.sortedBy { it.position }

        override suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity> =
            channelOrder.value.filter { it.scope == scope }.sortedBy { it.position }

        override fun observeHasEnabledLocalSource(): Flow<Boolean> =
            sources.map { rows -> rows.any { it.enabled && it.kind != "GATEWAY" } }

        override fun observeLocalSourceIds(): Flow<List<String>> =
            sources.map { rows -> rows.filter { it.kind != "GATEWAY" }.map { it.sourceId } }

        override suspend fun getSource(sourceId: String): LiveSourceEntity? =
            sources.value.firstOrNull { it.sourceId == sourceId }

        override suspend fun getChannel(scope: String, channelId: String): LiveChannelEntity? =
            channels.value.firstOrNull { it.scope == scope && it.channelId == channelId }

        override suspend fun getNumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
            firstChannelsCalls += 1
            if (failNextFirstChannels) {
                failNextFirstChannels = false
                throw IOException("transient sqlite error")
            }
            val numbered =
                channels.value.filter { it.scope == scope && it.number != null }
                    .sortedWith(LocalChannelRepository.LOCAL_ORDER)
            // SQLite treats a negative LIMIT as unlimited; mirror it (take() would throw).
            return if (limit < 0) numbered else numbered.take(limit)
        }

        override suspend fun getUnnumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
            val unnumbered =
                channels.value.filter { it.scope == scope && it.number == null }
                    .sortedWith(LocalChannelRepository.LOCAL_ORDER)
            return if (limit < 0) unnumbered else unnumbered.take(limit)
        }

        override suspend fun getChannelsByIds(scope: String, channelIds: List<String>): List<LiveChannelEntity> {
            getChannelsByIdsBatchSizes.add(channelIds.size)
            val wanted = channelIds.toSet()
            return channels.value.filter { it.scope == scope && it.channelId in wanted }
        }

        override suspend fun getGroupChannelCounts(scope: String): List<LiveGroupChannelCount> =
            channels.value.filter { it.scope == scope }
                .groupBy { it.groupId }
                .map { (groupId, rows) -> LiveGroupChannelCount(groupId = groupId, channelCount = rows.size) }

        override suspend fun getChannelCount(scope: String): Int =
            channels.value.count { it.scope == scope }

        override suspend fun upsertMeta(meta: LiveCacheMeta) {
            metas.value = metas.value + (meta.scope to meta)
        }

        override suspend fun insertGroups(rows: List<LiveGroupEntity>) {
            val keys = rows.map { it.scope to it.groupId }.toSet()
            groups.value = groups.value.filterNot { (it.scope to it.groupId) in keys } + rows
        }

        override suspend fun insertChannels(rows: List<LiveChannelEntity>) {
            val keys = rows.map { it.scope to it.channelId }.toSet()
            channels.value = channels.value.filterNot { (it.scope to it.channelId) in keys } + rows
        }

        override suspend fun insertFavorites(rows: List<LiveFavoriteEntity>) {
            val keys = rows.map { it.scope to it.channelId }.toSet()
            favorites.value = favorites.value.filterNot { (it.scope to it.channelId) in keys } + rows
        }

        override suspend fun insertChannelOrder(rows: List<LiveChannelOrderEntity>) {
            val keys = rows.map { it.scope to it.channelId }.toSet()
            channelOrder.value = channelOrder.value.filterNot { (it.scope to it.channelId) in keys } + rows
        }

        override suspend fun deleteGroups(scope: String) {
            groups.value = groups.value.filterNot { it.scope == scope }
        }

        override suspend fun deleteChannels(scope: String) {
            channels.value = channels.value.filterNot { it.scope == scope }
        }

        override suspend fun deleteFavorites(scope: String) {
            favorites.value = favorites.value.filterNot { it.scope == scope }
        }

        override suspend fun deleteChannelOrder(scope: String) {
            channelOrder.value = channelOrder.value.filterNot { it.scope == scope }
        }

        override suspend fun updateFavoritesEtag(scope: String, etag: String?) {
            val current = metas.value[scope] ?: return
            metas.value = metas.value + (scope to current.copy(favoritesEtag = etag))
        }

        override suspend fun updateChannelOrderEtag(scope: String, etag: String?) {
            val current = metas.value[scope] ?: return
            metas.value = metas.value + (scope to current.copy(channelOrderEtag = etag))
        }
    }

    private class FakeFetcher(
        private val url: String,
        private val body: ByteArray,
    ) : SourceFetcher {
        val openedUrls = mutableListOf<String>()

        override suspend fun open(url: String, headers: Map<String, String>): FetchResponse {
            openedUrls.add(url)
            check(url == this.url) { "unexpected url" }
            return FetchResponse(200, ByteArrayInputStream(body), url)
        }
    }

    private class FailingFetcher : SourceFetcher {
        override suspend fun open(url: String, headers: Map<String, String>): FetchResponse =
            throw IOException("offline")
    }

    private class RecordingWriter : SourceWriter {
        data class ReplaceCall(
            val sourceId: SourceId,
            val channels: List<ParsedChannel>,
            val groups: List<String>,
        )

        val replaceCalls = mutableListOf<ReplaceCall>()

        val totalCalls: Int get() = replaceCalls.size

        override suspend fun replaceCatalog(sourceId: SourceId, channels: List<ParsedChannel>, groups: List<String>) {
            replaceCalls.add(ReplaceCall(sourceId, channels, groups))
        }

        override suspend fun stageProgrammes(sourceId: SourceId, batch: List<ParsedProgramme>) = Unit

        override suspend fun commitProgrammeSwap(sourceId: SourceId, matchedExternalIds: Set<String>, nowMs: Long) = Unit

        override suspend fun clearProgrammeStaging(sourceId: SourceId) = Unit

        override suspend fun updateSourceMetadata(
            sourceId: SourceId,
            lastRefreshMs: Long?,
            lastRefreshError: String?,
            epgMatchedCount: Int?,
            channelCount: Int?,
        ) = Unit
    }

    private class FakeGuideSource(initial: ChannelsState) : GuideChannelSource {
        private val stateFlow = MutableStateFlow(initial)

        val setFavoritesCalls = mutableListOf<List<String>>()
        var refreshCalls: Int = 0

        override val state: Flow<ChannelsState> = stateFlow

        override suspend fun setFavorites(channelIds: List<String>): Boolean {
            setFavoritesCalls.add(channelIds)
            return true
        }

        override suspend fun refresh(): ChannelsRefreshResult {
            refreshCalls += 1
            return ChannelsRefreshResult.Updated
        }
    }
}
