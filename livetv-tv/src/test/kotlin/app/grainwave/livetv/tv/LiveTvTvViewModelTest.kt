// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import androidx.lifecycle.viewModelScope
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.LiveTvJson
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupChannelCount
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.di.liveTvCoreModule
import app.grainwave.livetv.guide.GuideFocus
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.GuideWindowFetcher
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.tv.di.liveTvTvModule
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.comparisons.nullsLast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.dsl.koinApplication

private const val SESSION_SIGNAL = "srv-1|https://silo.example.invalid|acc-1|false"
private const val GATEWAY = "https://silo.example.invalid/livetv"
private const val TOKEN = "token-1"

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvTvViewModelTest {
    private val mainDispatcher = StandardTestDispatcher()
    private val trackedViewModels = mutableListOf<LiveTvTvViewModel>()
    private lateinit var client: HttpClient

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        trackedViewModels.forEach { it.viewModelScope.cancel() }
        trackedViewModels.clear()
        if (::client.isInitialized) {
            client.close()
        }
        Dispatchers.resetMain()
    }

    @Test
    fun `initial load aligns window to 30 minutes and populates groups and programmes`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:17:00Z")!!
        val expectedWindowStart = parseGuideInstantMs("2026-12-03T18:00:00Z")!!
        val fetcher = FakeGuideWindowFetcher()
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = fetcher)

        val state = viewModel.state.first {
            !it.isLoading && it.channels.isNotEmpty() && it.programmesByChannel.containsKey(2)
        }

        assertEquals(expectedWindowStart, state.windowStartUtcMs)
        assertEquals(
            listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "10", "20"),
            state.groups.map { it.id },
        )
        assertEquals(ChannelGroupIds.ALL, state.selectedGroupId)
        assertEquals(listOf("2", "3", "1"), state.channels.map { it.channelId })
        assertFalse(state.programmesFor(state.channels.first()).isEmpty())
    }

    @Test
    fun `group switch resets rows, focus, and programmes to the selected group`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:00:00Z")!!
        val fetcher = FakeGuideWindowFetcher()
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = fetcher)

        viewModel.state.first { !it.isLoading && it.programmesByChannel.containsKey(1) }
        viewModel.moveFocus(row = 2, column = 0)
        assertEquals("1", viewModel.state.value.focusedChannel?.channelId)

        viewModel.selectGroup("20")

        val switched = viewModel.state.first {
            it.selectedGroupId == "20" && it.programmesByChannel.containsKey(2)
        }
        assertEquals(listOf("2"), switched.channels.map { it.channelId })
        assertEquals(0, switched.focusedPosition.row)
        assertEquals("2026-12-03T18:00:00Z", switched.focusedProgramme?.start)
        assertEquals("2", switched.focusedChannel?.channelId)
        assertFalse("group 20 must not expose channel 1 programmes", switched.programmesByChannel.containsKey(1))
        assertFalse("group 20 must not expose channel 3 programmes", switched.programmesByChannel.containsKey(3))
    }

    @Test
    fun `window shift aligns to 30 minutes and triggers cache load`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:00:00Z")!!
        val shiftedTarget = parseGuideInstantMs("2026-12-04T03:00:00Z")!!
        val fetcher = FakeGuideWindowFetcher()
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = fetcher)

        viewModel.state.first { !it.isLoading && it.programmesByChannel.containsKey(2) }
        fetcher.requests.clear()

        // Shift +9h 15m -> must align down to 03:00 UTC (+9h 00m) and load the new window.
        viewModel.shiftWindow(deltaMs = 9L * 3_600_000L + 15L * 60_000L)

        val shifted = viewModel.state.first { state ->
            state.windowStartUtcMs == shiftedTarget &&
                state.programmesByChannel[2]?.any { it.start == "2026-12-04T03:00:00Z" } == true
        }
        assertEquals(shiftedTarget, shifted.windowStartUtcMs)
        assertTrue(
            "expected fetcher to load 2026-12-04T03:00:00Z window",
            fetcher.requests.any { it.start == "2026-12-04T03:00:00Z" },
        )
    }

    @Test
    fun `favorites group preserves gateway favorites order instead of numeric order`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:00:00Z")!!
        val fetcher = FakeGuideWindowFetcher()
        // Channels are ch1 (101.0), ch2 (2.0), ch3 (50.5); favorites mirror is explicitly [1, 3, 2].
        val viewModel = createViewModel(
            clockMs = { nowMs },
            fetcher = fetcher,
            favorites = listOf("1", "3", "2"),
        )

        viewModel.state.first { !it.isLoading && it.channels.size == 3 }
        viewModel.selectGroup(ChannelGroupIds.FAVORITES)

        val favoritesState = viewModel.state.first {
            it.selectedGroupId == ChannelGroupIds.FAVORITES && it.channels.size == 3
        }
        assertEquals(listOf("1", "3", "2"), favoritesState.channels.map { it.channelId })
        assertEquals(setOf("1", "3", "2"), favoritesState.favoriteIds)
    }

    @Test
    fun `focus prefetch debounces and loads +-2 windows horizontally and +-30 rows vertically`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:00:00Z")!!
        val fetcher = FakeGuideWindowFetcher()
        val viewModel = createViewModel(
            clockMs = { nowMs },
            fetcher = fetcher,
            catalogJson = largeCatalogJson(90),
            focusDebounceMs = 150L,
        )

        // Initial load at row 0 covers channels 1..60 across 5 windows (-2..+2).
        viewModel.state.first { !it.isLoading && it.channels.size == 90 && it.programmesByChannel.containsKey(1) }
        val expectedWindows = listOf(
            "2026-12-03T12:00:00Z",
            "2026-12-03T15:00:00Z",
            "2026-12-03T18:00:00Z",
            "2026-12-03T21:00:00Z",
            "2026-12-04T00:00:00Z",
        )
        // Wait for all 5 horizontal windows of block 0..59 to finish loading before clearing requests.
        viewModel.state.first { state ->
            val progs = state.programmesByChannel[1].orEmpty()
            expectedWindows.all { start -> progs.any { it.start == start } }
        }
        fetcher.requests.clear()

        // Rapid move to row 10 should debounce away without firing fetches.
        viewModel.moveFocus(row = 10, column = 0)
        advanceTimeBy(50L)
        runCurrent()
        assertTrue("focus still moving must not fetch", fetcher.requests.isEmpty())

        // Settling at row 40 puts [40-30, 40+30] = [10, 70], crossing into block 61..90.
        viewModel.moveFocus(row = 40, column = 0)
        advanceTimeBy(200L)
        runCurrent()

        val afterSettle = viewModel.state.first { state ->
            val progs = state.programmesByChannel[61].orEmpty()
            expectedWindows.all { start -> progs.any { it.start == start } }
        }
        assertEquals(40, afterSettle.focusedPosition.row)
        val fetchedStartsForSecondBlock = fetcher.requests
            .filter { 61 in it.channelIds }
            .map { it.start }
            .toSet()
        assertEquals(expectedWindows.toSet(), fetchedStartsForSecondBlock)
    }

    @Test
    fun `activateProgramme emits TuneChannel or RequestReminder and requestPreview updates preview`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:17:00Z")!!
        val fetcher = FakeGuideWindowFetcher()
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = fetcher)
        val effects = CopyOnWriteArrayList<GuideEffect>()
        val collectJob = backgroundScope.launch {
            viewModel.effects.collect { effects.add(it) }
        }

        val state = viewModel.state.first { !it.isLoading && it.programmesByChannel.containsKey(2) }
        val channel2 = state.channels.first { it.channelId == "2" }
        val airingProgramme = GuideProgrammeDto(
            id = "airing-2",
            start = "2026-12-03T18:00:00Z",
            end = "2026-12-03T19:00:00Z",
            title = "Live News",
        )
        val futureProgramme = GuideProgrammeDto(
            id = "future-2",
            start = "2026-12-03T19:00:00Z",
            end = "2026-12-03T20:00:00Z",
            title = "Evening Match",
        )

        viewModel.requestPreview(channel2, futureProgramme)
        assertEquals(channel2, viewModel.state.value.previewChannel)
        assertEquals(futureProgramme, viewModel.state.value.previewProgramme)

        viewModel.activateProgramme(channel2, airingProgramme)
        viewModel.activateProgramme(channel2, futureProgramme)
        runCurrent()

        assertEquals(2, effects.size)
        assertEquals(
            GuideEffect.TuneChannel(channelId = 2, channelName = "BBC One", displayNumber = "2", logoUrl = null),
            effects[0],
        )
        assertEquals(
            GuideEffect.RequestReminder(channelId = "2", channelName = "BBC One", programme = futureProgramme),
            effects[1],
        )
        collectJob.cancel()
    }

    @Test
    fun `requestReminder drops local channel and still emits for gateway channel`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:17:00Z")!!
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = FakeGuideWindowFetcher())
        val effects = CopyOnWriteArrayList<GuideEffect>()
        val collectJob = backgroundScope.launch {
            viewModel.effects.collect { effects.add(it) }
        }

        val state = viewModel.state.first { !it.isLoading && it.programmesByChannel.containsKey(2) }
        val gatewayChannel = state.channels.first { it.channelId == "2" }
        val localChannel = gatewayChannel.copy(channelId = "-7", name = "Local Channel")
        val futureProgramme = GuideProgrammeDto(
            id = "future-2",
            start = "2026-12-03T19:00:00Z",
            end = "2026-12-03T20:00:00Z",
            title = "Evening Match",
        )

        viewModel.requestReminder(localChannel, futureProgramme)
        runCurrent()
        assertTrue("local channel reminder must not emit an effect", effects.isEmpty())

        viewModel.requestReminder(gatewayChannel, futureProgramme)
        runCurrent()
        assertEquals(1, effects.size)
        assertEquals(
            GuideEffect.RequestReminder(channelId = "2", channelName = "BBC One", programme = futureProgramme),
            effects[0],
        )
        collectJob.cancel()
    }

    @Test
    fun `clearPreview drops the preview target and onLongPress emits ShowChannelActions`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:17:00Z")!!
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = FakeGuideWindowFetcher())

        val state = viewModel.state.first { !it.isLoading && it.programmesByChannel.containsKey(2) }
        val channel2 = state.channels.first { it.channelId == "2" }
        val laterProgramme = GuideProgrammeDto(
            id = "later-2",
            start = "2026-12-03T19:00:00Z",
            end = "2026-12-03T20:00:00Z",
            title = "Later",
        )

        viewModel.requestPreview(channel2, laterProgramme)
        viewModel.onAction(GuideAction.ClearPreview)
        assertEquals(null, viewModel.state.value.previewChannel)
        assertEquals(null, viewModel.state.value.previewProgramme)

        viewModel.onLongPress(channel2, laterProgramme)
        assertEquals(
            GuideEffect.ShowChannelActions(channelId = "2", programme = laterProgramme),
            viewModel.effects.first(),
        )
    }

    @Test
    fun `nowUtcMs reads the injected clock`() {
        val nowMs = parseGuideInstantMs("2026-12-03T18:17:00Z")!!
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = FakeGuideWindowFetcher())

        assertEquals(nowMs, viewModel.nowUtcMs)
    }

    @Test
    fun `fullCustomOrder keeps every gateway group in order and replaces only the edited segment`() = runTest(mainDispatcher) {
        val nowMs = parseGuideInstantMs("2026-12-03T18:17:00Z")!!
        val viewModel = createViewModel(clockMs = { nowMs }, fetcher = FakeGuideWindowFetcher())
        viewModel.state.first { it.groups.size == 4 && it.channels.isNotEmpty() }

        // Gateway group "10" holds channels 3 and 1 (by number), group "20" holds channel 2.
        assertEquals(listOf("3", "1", "2"), viewModel.fullCustomOrder("20", listOf("2")))
        assertEquals(listOf("1", "3", "2"), viewModel.fullCustomOrder("10", listOf("1", "3")))
    }

    @Test
    fun `liveTvTvModule starts cleanly alongside liveTvCoreModule`() {
        val application = koinApplication {
            modules(liveTvCoreModule, liveTvTvModule)
        }
        try {
            application.createEagerInstances()
            assertNotNull(application.koin)
        } finally {
            application.close()
        }
    }

    private fun createViewModel(
        clockMs: () -> Long,
        fetcher: FakeGuideWindowFetcher,
        catalogJson: String = DEFAULT_CATALOG_BODY,
        favorites: List<String> = listOf("3", "1"),
        focusDebounceMs: Long = 150L,
    ): LiveTvTvViewModel {
        val dao = FakeLiveCacheDao()
        val session = FakeSessionProvider(SESSION_SIGNAL)
        val engineConfig = MockEngineConfig().apply {
            dispatcher = mainDispatcher
            addHandler { request ->
                when (request.url.encodedPath) {
                    "/livetv/api/v1/channels" -> jsonOk(catalogJson)
                    "/livetv/api/v1/me/favorites" -> jsonOk(channelIdsJson(etag = "f1", channelIds = favorites))
                    "/livetv/api/v1/me/channel-order" -> jsonOk(channelIdsJson(etag = "o1", channelIds = emptyList()))
                    else -> respond("", HttpStatusCode.NotFound)
                }
            }
        }
        client = HttpClient(MockEngine(engineConfig)) {
            install(ContentNegotiation) { json(LiveTvJson) }
            install(HttpTimeout)
        }
        val api = LiveTvApi(
            httpClient = client,
            sessionProvider = session,
            baseUrlProvider = { GATEWAY },
        )
        val repository = ChannelRepository(
            dao = dao,
            api = api,
            sessionProvider = session,
            ioDispatcher = mainDispatcher,
            clockMs = clockMs,
        )
        val cache = GuideWindowCache(clock = clockMs)
        val loader = GuideWindowLoader(cache = cache, fetcher = fetcher, clock = clockMs)
        return LiveTvTvViewModel(
            channelRepository = repository,
            guideChannelSource = repository,
            guideWindowCache = cache,
            guideWindowLoader = loader,
            clockMs = clockMs,
            focusDebounceMs = focusDebounceMs,
            ioDispatcher = mainDispatcher,
        ).also { trackedViewModels += it }
    }

    private fun MockRequestHandleScope.jsonOk(body: String): HttpResponseData =
        respond(
            body,
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, "application/json; charset=utf-8"),
        )

    private fun channelIdsJson(etag: String, channelIds: List<String>): String =
        """{"etag":"$etag","channelIds":${channelIds.joinToString(",", "[", "]") { id -> "\"$id\"" }}}"""

    private fun largeCatalogJson(count: Int): String {
        val channels = (1..count).joinToString(",") { id ->
            """{"id":$id,"number":$id.0,"name":"Channel $id","groupId":10}"""
        }
        return """{"etag":"v1","stale":false,"groups":[{"id":10,"name":"All Sports","order":0}],"channels":[$channels]}"""
    }

    private companion object {
        val DEFAULT_CATALOG_BODY: String =
            """
            {"etag":"v1","stale":false,
             "groups":[{"id":10,"name":"Sports","order":0},{"id":20,"name":"News","order":1}],
             "channels":[
               {"id":1,"number":101.0,"name":"ESPN","tvgId":"espn.us","groupId":10},
               {"id":2,"number":2.0,"name":"BBC One","groupId":20},
               {"id":3,"number":50.5,"name":"FS1","groupId":10}
             ]}
            """.trimIndent()
    }
}

private data class RecordedGuideRequest(
    val start: String,
    val end: String,
    val channelIds: List<Int>,
)

private class FakeGuideWindowFetcher : GuideWindowFetcher {
    val requests = CopyOnWriteArrayList<RecordedGuideRequest>()

    override suspend fun fetch(
        start: String,
        end: String,
        channelIds: List<Int>,
        ifNoneMatch: String?,
    ): GatewayResult<GuideResponse> {
        requests.add(RecordedGuideRequest(start = start, end = end, channelIds = channelIds))
        val startMs = parseGuideInstantMs(start) ?: 0L
        val endMs = formatGuideInstantUtc(startMs + 3_600_000L)
        val programmes = channelIds.associate { id ->
            id.toString() to listOf(
                GuideProgrammeDto(
                    id = "prog-$start-$id",
                    start = start,
                    end = endMs,
                    title = "Show $id @ $start",
                ),
            )
        }
        return GatewayResult.Success(GuideResponse(programmes = programmes, stale = false), etag = "guide-v1")
    }
}

private class FakeSessionProvider(
    private val signal: String,
) : SiloSessionProvider {
    override val activeServerUrl: Flow<String?> = MutableStateFlow("https://silo.example.invalid")
    override val sessionSignals: Flow<String?> = MutableStateFlow(signal)

    override fun currentServerUrl(): String = "https://silo.example.invalid"

    override suspend fun currentAccessToken(): String = TOKEN

    override suspend fun refreshAccessToken(failedToken: String?): String = TOKEN
}

private class FakeLiveCacheDao : LiveCacheDao {
    private val metaFlow = MutableStateFlow<LiveCacheMeta?>(null)
    private val groupsFlow = MutableStateFlow<List<LiveGroupEntity>>(emptyList())
    private val channelsFlow = MutableStateFlow<List<LiveChannelEntity>>(emptyList())
    private val favoritesFlow = MutableStateFlow<List<LiveFavoriteEntity>>(emptyList())
    private val orderFlow = MutableStateFlow<List<LiveChannelOrderEntity>>(emptyList())

    override fun observeMeta(scope: String): Flow<LiveCacheMeta?> =
        metaFlow.map { meta -> meta?.takeIf { it.scope == scope } }

    override fun observeGroups(scope: String): Flow<List<LiveGroupEntity>> =
        groupsFlow.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.sortIndex } }

    override fun observeChannels(scope: String): Flow<List<LiveChannelEntity>> =
        channelsFlow.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.sortIndex } }

    override fun observeFavorites(scope: String): Flow<List<LiveFavoriteEntity>> =
        favoritesFlow.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.position } }

    override fun observeChannelOrder(scope: String): Flow<List<LiveChannelOrderEntity>> =
        orderFlow.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.position } }

    override suspend fun getMeta(scope: String): LiveCacheMeta? = metaFlow.value?.takeIf { it.scope == scope }

    override suspend fun getGroups(scope: String): List<LiveGroupEntity> =
        groupsFlow.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

    override suspend fun getChannels(scope: String): List<LiveChannelEntity> =
        channelsFlow.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

    override suspend fun getFavorites(scope: String): List<LiveFavoriteEntity> =
        favoritesFlow.value.filter { it.scope == scope }.sortedBy { it.position }

    override suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity> =
        orderFlow.value.filter { it.scope == scope }.sortedBy { it.position }

    override fun observeHasEnabledLocalSource(): Flow<Boolean> = flowOf(false)

    override fun observeLocalSourceIds(): Flow<List<String>> = flowOf(emptyList())

    override suspend fun getSource(sourceId: String): LiveSourceEntity? = null

    override suspend fun getChannel(scope: String, channelId: String): LiveChannelEntity? =
        channelsFlow.value.firstOrNull { it.scope == scope && it.channelId == channelId }

    override suspend fun getNumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
        val numbered =
            channelsFlow.value.filter { it.scope == scope && it.number != null }
                .sortedWith(
                    compareBy(nullsLast<Double>()) { channel: LiveChannelEntity -> channel.number }
                        .thenBy { it.sortIndex }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )
        // SQLite treats a negative LIMIT as unlimited; mirror it (take() would throw).
        return if (limit < 0) numbered else numbered.take(limit)
    }

    override suspend fun getUnnumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
        val unnumbered =
            channelsFlow.value.filter { it.scope == scope && it.number == null }
                .sortedWith(
                    compareBy<LiveChannelEntity> { it.sortIndex }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )
        return if (limit < 0) unnumbered else unnumbered.take(limit)
    }

    override suspend fun getChannelsByIds(scope: String, channelIds: List<String>): List<LiveChannelEntity> {
        val wanted = channelIds.toSet()
        return channelsFlow.value.filter { it.scope == scope && it.channelId in wanted }
    }

    override suspend fun getGroupChannelCounts(scope: String): List<LiveGroupChannelCount> =
        channelsFlow.value.filter { it.scope == scope }
            .groupBy { it.groupId }
            .map { (groupId, rows) -> LiveGroupChannelCount(groupId = groupId, channelCount = rows.size) }

    override suspend fun getChannelCount(scope: String): Int =
        channelsFlow.value.count { it.scope == scope }

    override suspend fun upsertMeta(meta: LiveCacheMeta) {
        metaFlow.value = meta
    }

    override suspend fun insertGroups(groups: List<LiveGroupEntity>) {
        groupsFlow.value += groups
    }

    override suspend fun insertChannels(channels: List<LiveChannelEntity>) {
        val replaced = channels.map { it.scope to it.channelId }.toSet()
        channelsFlow.value = channelsFlow.value.filterNot { (it.scope to it.channelId) in replaced } + channels
    }

    override suspend fun insertFavorites(favorites: List<LiveFavoriteEntity>) {
        favoritesFlow.value += favorites
    }

    override suspend fun insertChannelOrder(order: List<LiveChannelOrderEntity>) {
        orderFlow.value += order
    }

    override suspend fun deleteGroups(scope: String) {
        groupsFlow.value = groupsFlow.value.filterNot { it.scope == scope }
    }

    override suspend fun deleteChannels(scope: String) {
        channelsFlow.value = channelsFlow.value.filterNot { it.scope == scope }
    }

    override suspend fun deleteFavorites(scope: String) {
        favoritesFlow.value = favoritesFlow.value.filterNot { it.scope == scope }
    }

    override suspend fun deleteChannelOrder(scope: String) {
        orderFlow.value = orderFlow.value.filterNot { it.scope == scope }
    }

    override suspend fun updateFavoritesEtag(scope: String, etag: String?) {
        val current = metaFlow.value
        if (current != null && current.scope == scope) {
            metaFlow.value = current.copy(favoritesEtag = etag)
        }
    }

    override suspend fun updateChannelOrderEtag(scope: String, etag: String?) {
        val current = metaFlow.value
        if (current != null && current.scope == scope) {
            metaFlow.value = current.copy(channelOrderEtag = etag)
        }
    }
}
