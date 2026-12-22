// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.LiveTvJson
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.repository.ChannelsError
import app.grainwave.livetv.repository.ChannelsRefreshResult
import app.grainwave.livetv.repository.ChannelsState
import app.grainwave.livetv.session.SiloSessionProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import kotlin.comparisons.nullsLast
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SESSION_SIGNAL = "srv-1|https://silo.example.invalid|acc-1|false"
private const val SCOPE = SESSION_SIGNAL
private const val GATEWAY = "https://silo.example.invalid/livetv"
private const val TOKEN = "token-1"

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelRepositoryTest {

    private val session = FakeSessionProvider(SESSION_SIGNAL)
    private val dao = FakeLiveCacheDao()
    private var clock: Long = 1_000L
    private lateinit var client: HttpClient

    @After
    fun tearDown() {
        if (::client.isInitialized) {
            client.close()
        }
    }

    @Test
    fun `first collection caches the catalog and exposes Favorites, All and the gateway groups`() = runTest {
        val repository = repository { request -> catalog(request) }
        val states = collectStates(repository)

        val state = states.await(::settled)
        assertEquals(
            "the group rail is Favorites, All, then the gateway groups by their own order",
            listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "10", "20"),
            state.groups.map { it.id },
        )
        assertEquals("Favorites is the first virtual group", "Favorites", state.group(ChannelGroupIds.FAVORITES)?.name)
        assertEquals("All is the second virtual group", "All", state.group(ChannelGroupIds.ALL)?.name)
        assertTrue("Favorites is virtual", state.group(ChannelGroupIds.FAVORITES)?.isVirtual == true)
        assertFalse("gateway group 10 is not virtual", state.group("10")?.isVirtual == true)
        assertEquals("gateway group 10 keeps its gateway id", 10, state.group("10")?.gatewayGroupId)

        // "All" is every channel by number, not by catalog order.
        assertEquals("state.channels is All by number", listOf("2", "3", "1"), state.channels.map { it.channelId })
        assertEquals(
            "channelsForGroup(All) matches the emitted state",
            listOf("2", "3", "1"),
            repository.channelsForGroup(ChannelGroupIds.ALL).map { it.channelId },
        )
        assertEquals(
            "channelsForGroup(Favorites) follows the gateway mirror order",
            listOf("3", "1"),
            repository.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
        )

        assertFalse("the first refresh has finished in the awaited state", state.isLoading)
        assertFalse("the gateway did not report stale data", state.stale)
        assertFalse("the rows come from this session's refresh, not from a cached catalog", state.isFromCache)
        assertTrue("the state has channels to draw", state.readyForFirstPaint)

        val meta = dao.getMeta(SCOPE)
        assertNotNull("the catalog meta row was persisted", meta)
        assertEquals("the catalog etag is the 200 body's etag", "v1", meta?.token)
        assertEquals("fetchedAtMs is the injected clock value", 1_000L, meta?.fetchedAtMs)
        assertEquals("the favorites mirror stored /me/favorites' etag", "f1", meta?.favoritesEtag)
        assertEquals("the order mirror stored /me/channel-order's etag", "o1", meta?.channelOrderEtag)
        assertEquals(
            "every catalog channel was persisted",
            listOf("1", "2", "3"),
            dao.getChannels(SCOPE).map { it.channelId }.sorted(),
        )
    }

    @Test
    fun `304 keeps the cached catalog untouched`() = runTest {
        val repository = repository { request -> catalog(request) }
        val states = collectStates(repository)
        states.await(::settled)
        assertEquals("the first refresh stored the catalog at clock 1_000", 1_000L, dao.getMeta(SCOPE)?.fetchedAtMs)

        clock = 5_000L
        assertEquals("the stored etag makes the second refresh a 304", ChannelsRefreshResult.NotModified, repository.refresh())
        advanceUntilIdle()

        assertEquals("a 304 keeps the catalog token", "v1", dao.getMeta(SCOPE)?.token)
        assertEquals("a 304 keeps fetchedAtMs", 1_000L, dao.getMeta(SCOPE)?.fetchedAtMs)
        assertEquals("a 304 keeps the channels in number order", listOf("2", "3", "1"), states.value().channels.map { it.channelId })
        assertEquals(
            "a 304 keeps the favorites in mirror order",
            listOf("3", "1"),
            states.value().channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
        )
        assertFalse("a 304 is a successful revalidation, so nothing is stale", states.value().stale)
    }

    @Test
    fun `a 200 replaces the cached catalog and its etag`() = runTest {
        var etag = "v1"
        val repository = repository { request -> catalog(request, etag = etag) }
        val states = collectStates(repository)
        states.await(::settled)

        clock = 2_000L
        etag = "v2"
        assertEquals("a changed etag makes the revalidation a 200", ChannelsRefreshResult.Updated, repository.refresh())
        advanceUntilIdle()

        assertEquals("the 200 body's etag replaces the cached one", "v2", dao.getMeta(SCOPE)?.token)
        assertEquals("fetchedAtMs is the clock value of the replace", 2_000L, dao.getMeta(SCOPE)?.fetchedAtMs)
    }

    @Test
    fun `favorites keep the caller's order instead of the channel order`() = runTest {
        val repository = repository { request ->
            catalog(request, favorites = listOf("3", "1", "2"))
        }
        val states = collectStates(repository)
        val state = states.await(::settled)

        assertEquals(
            "the Favorites group keeps the gateway's order, not the channel numbers",
            listOf("3", "1", "2"),
            state.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
        )
        assertEquals("favoriteIds keeps the gateway's order", listOf("3", "1", "2"), repository.favoriteIds.value.toList())
        assertEquals(
            "All ignores the favorites order and stays numeric",
            listOf("2", "3", "1"),
            state.channelsForGroup(ChannelGroupIds.ALL).map { it.channelId },
        )
    }

    @Test
    fun `custom channel order drives the gateway group order`() = runTest {
        val repository = repository { request ->
            catalog(request, order = listOf("1", "3"))
        }
        val states = collectStates(repository)
        val state = states.await(::settled)

        // "1" (ESPN) and "3" (FS1) both sit in group 10; the custom order puts ESPN first,
        // which is the reverse of the numeric order.
        assertEquals(
            "group 10 follows the custom channel order",
            listOf("1", "3"),
            state.channelsForGroup("10").map { it.channelId },
        )
        assertEquals(
            "group 20 is untouched by a custom order that names neither of its channels",
            listOf("2"),
            state.channelsForGroup("20").map { it.channelId },
        )
        // "All" stays numeric.
        assertEquals(
            "All stays numeric even while a custom order exists",
            listOf("2", "3", "1"),
            state.channelsForGroup(ChannelGroupIds.ALL).map { it.channelId },
        )
    }

    @Test
    fun `a failed refresh keeps serving the cache and marks it stale`() = runTest {
        var offline = false
        val repository = repository { request ->
            if (offline) throw IOException("connection reset") else catalog(request)
        }
        val states = collectStates(repository)
        assertFalse("the first refresh succeeded, so nothing is stale yet", states.await(::settled).stale)

        offline = true
        val outcome = repository.refresh()

        assertTrue("an IOException makes the refresh fail", outcome is ChannelsRefreshResult.Failed)
        assertTrue(
            "an IOException maps to ChannelsError.Unavailable",
            (outcome as ChannelsRefreshResult.Failed).error is ChannelsError.Unavailable,
        )
        val state = states.await { it.stale && !it.isLoading }
        assertEquals("a failed refresh keeps the cached channels by number", listOf("2", "3", "1"), state.channels.map { it.channelId })
        assertEquals(
            "a failed refresh keeps the cached favorites order",
            listOf("3", "1"),
            state.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
        )
        assertTrue("a failed refresh marks the state stale", state.stale)
        assertTrue("the rows served after a failure come from the cache", state.isFromCache)
        assertTrue("the failure reason is published", state.error is ChannelsError.Unavailable)
        // The cache is still authoritative and unchanged.
        assertEquals("a failed refresh leaves the cached token alone", "v1", dao.getMeta(SCOPE)?.token)
    }

    @Test
    fun `403 livetv_not_enabled becomes ChannelsError NotEnabled`() = runTest {
        val repository = repository {
            respond(
                """{"type":"urn:grainwave:problem:livetv_not_enabled","title":"Live TV not enabled","status":403,"detail":"not enabled","code":"livetv_not_enabled"}""",
                HttpStatusCode.Forbidden,
                headersOf(HttpHeaders.ContentType, "application/problem+json"),
            )
        }
        val states = collectStates(repository)

        assertEquals(
            "a 403 livetv_not_enabled maps to ChannelsError.NotEnabled",
            ChannelsError.NotEnabled,
            (repository.refresh() as ChannelsRefreshResult.Failed).error,
        )
        val state = states.await { it.error != null && !it.isLoading }
        assertTrue("the published error is NotEnabled", state.error is ChannelsError.NotEnabled)
        assertTrue("nothing was cached, so there are no channels", state.channels.isEmpty())
        assertFalse("no channels means no first paint", state.readyForFirstPaint)
    }

    @Test
    fun `setFavorites writes through the gateway and reorders the mirror`() = runTest {
        var putCalls = 0
        val repository = repository { request ->
            if (request.method == HttpMethod.Put) {
                putCalls += 1
                assertNotNull("the PUT carries the mirrored favorites etag in If-Match", request.headers[HttpHeaders.IfMatch])
                jsonOk("""{"etag":"f2","channelIds":["3","2"]}""")
            } else {
                catalog(request)
            }
        }
        val states = collectStates(repository)
        val initial = states.await(::settled)
        assertEquals(
            "the mirror starts as the gateway returned it",
            listOf("3", "1"),
            initial.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
        )

        assertTrue("the PUT succeeded", repository.setFavorites(listOf("3", "2")))
        val state = states.await { it.favoriteIds == setOf("3", "2") && !it.isLoading }

        assertEquals("exactly one PUT reached the gateway", 1, putCalls)
        assertEquals("the favorites mirror was replaced", listOf("3", "2"), dao.getFavorites(SCOPE).map { it.channelId })
        assertEquals("favoriteIds keeps the order the gateway returned", listOf("3", "2"), repository.favoriteIds.value.toList())
        assertEquals(
            "the Favorites group shows the new order",
            listOf("3", "2"),
            state.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
        )
        assertEquals("the PUT's etag replaced the mirrored favorites etag", "f2", dao.getMeta(SCOPE)?.favoritesEtag)
    }

    @Test
    fun `setFavorites reports false when the gateway is unreachable`() = runTest {
        val repository = repository { request ->
            if (request.method == HttpMethod.Put) throw IOException("offline") else catalog(request)
        }
        val states = collectStates(repository)
        states.await(::settled)

        assertFalse("an unreachable gateway makes the PUT fail", repository.setFavorites(listOf("2")))
        assertEquals("the favorites mirror is untouched after a failed PUT", listOf("3", "1"), dao.getFavorites(SCOPE).map { it.channelId })
    }

    @Test
    fun `pending offline restore favorites and order push upstream on next sync instead of reverting`() = runTest {
        var pushedFavorites: String? = null
        var pushedOrder: String? = null
        val repository = repository { request ->
            when {
                request.method == HttpMethod.Put && request.url.encodedPath.endsWith("/me/favorites") -> {
                    pushedFavorites = request.headers[HttpHeaders.IfMatch]
                    jsonOk("""{"etag":"f-restored","channelIds":["2","1"]}""")
                }
                request.method == HttpMethod.Put && request.url.encodedPath.endsWith("/me/channel-order") -> {
                    pushedOrder = request.headers[HttpHeaders.IfMatch]
                    jsonOk("""{"etag":"o-restored","channelIds":["1","3","2"]}""")
                }
                else -> catalog(request)
            }
        }
        dao.upsertMeta(
            LiveCacheMeta(
                scope = SCOPE,
                token = "v1",
                fetchedAtMs = 1_000L,
                stale = false,
                favoritesEtag = ChannelRepository.PENDING_RESTORE_ETAG,
                channelOrderEtag = ChannelRepository.PENDING_RESTORE_ETAG,
            ),
        )
        dao.replaceFavorites(
            SCOPE,
            listOf(
                LiveFavoriteEntity(SCOPE, "2", 0),
                LiveFavoriteEntity(SCOPE, "1", 1),
            ),
        )
        dao.replaceChannelOrder(
            SCOPE,
            listOf(
                LiveChannelOrderEntity(SCOPE, "1", 0),
                LiveChannelOrderEntity(SCOPE, "3", 1),
                LiveChannelOrderEntity(SCOPE, "2", 2),
            ),
        )

        repository.refresh()

        assertEquals(listOf("2", "1"), dao.getFavorites(SCOPE).map { it.channelId })
        assertEquals(listOf("1", "3", "2"), dao.getChannelOrder(SCOPE).map { it.channelId })
        assertEquals("f-restored", dao.getMeta(SCOPE)?.favoritesEtag)
        assertEquals("o-restored", dao.getMeta(SCOPE)?.channelOrderEtag)
        assertEquals("pending restore pushes unconditionally", null, pushedFavorites)
        assertEquals("pending restore pushes unconditionally", null, pushedOrder)
    }

    @Test
    fun `a sports-only group leaves the guide while its channels stay cached and reachable`() = runTest {
        val repository = repository { request -> catalog(request, sportsOnly = true) }
        val states = collectStates(repository)
        val state = states.await(::settled)

        assertEquals(listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "20"), state.groups.map { it.id })
        assertEquals(listOf(0, 1, 2), state.groups.map { it.order })
        assertEquals(listOf("2"), state.channelsForGroup(ChannelGroupIds.ALL).map { it.channelId })
        assertEquals("the All count leaves the group out", 1, state.group(ChannelGroupIds.ALL)?.count)
        assertEquals(listOf("2"), state.guideChannels.map { it.channelId })

        assertEquals(listOf("10"), state.sportsOnlyGroups.map { it.id })
        assertEquals(listOf("3", "1"), state.sportsOnlyGroups.single().channels.map { it.channelId })
        assertEquals("every channel is still in the catalog", listOf("2", "3", "1"), state.channels.map { it.channelId })
        assertEquals(
            "favorites hold sports-only channels like any other",
            listOf("3", "1"),
            state.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
        )
        assertEquals("ESPN", repository.findChannel("1")?.name)
        assertEquals("BBC One", repository.findChannel("2")?.name)
        assertEquals(null, repository.findChannel("99"))
    }

    @Test
    fun `the sports-only flag applies and lifts at the next refresh`() = runTest {
        var etag = "v1"
        var sportsOnly = false
        val repository = repository { request -> catalog(request, etag = etag, sportsOnly = sportsOnly) }
        val states = collectStates(repository)
        val before = states.await(::settled)
        assertTrue("a gateway without the flag has no sports-only group", before.sportsOnlyGroups.isEmpty())
        assertEquals(before.channels, before.channelsForGroup(ChannelGroupIds.ALL))
        assertEquals(before.channels, before.guideChannels)

        etag = "v2"
        sportsOnly = true
        repository.refresh()
        states.await { it.sportsOnlyGroups.isNotEmpty() && it.group("10") == null }

        etag = "v3"
        sportsOnly = false
        repository.refresh()
        val after = states.await { it.sportsOnlyGroups.isEmpty() && !it.isLoading }
        assertEquals("lifting the flag brings back the same guide", before.groups, after.groups)
    }

    @Test
    fun `the cached lineup keeps the sports-only split offline`() = runTest {
        val online = repository { request -> catalog(request, sportsOnly = true) }
        online.refresh()
        client.close()

        val offline = repository { throw IOException("offline") }
        val state = collectStates(offline).await { it.stale && !it.isLoading }

        assertTrue(state.isFromCache)
        assertEquals(listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "20"), state.groups.map { it.id })
        assertEquals(listOf("2"), state.channelsForGroup(ChannelGroupIds.ALL).map { it.channelId })
        assertEquals(listOf("3", "1"), state.sportsOnlyGroups.single().channels.map { it.channelId })
    }

    /** The v10 migration blanks the catalog token so that the flag a v9 cache dropped is fetched. */
    @Test
    fun `a blank catalog token fetches the whole catalog again`() = runTest {
        val repository = repository { request -> catalog(request, sportsOnly = true) }
        repository.refresh()
        dao.replaceCatalog(
            scope = SCOPE,
            meta = dao.getMeta(SCOPE)!!.copy(token = ""),
            groups = dao.getGroups(SCOPE).map { it.copy(sportsOnly = false) },
            channels = dao.getChannels(SCOPE),
        )

        assertEquals(ChannelsRefreshResult.Updated, repository.refresh())

        assertEquals(listOf(10), dao.getGroups(SCOPE).filter { it.sportsOnly }.map { it.groupId })
    }

    /**
     * The state a test may read mirrored values from: channels to draw, no refresh in flight, and
     * rows a refresh of this session produced.
     *
     * `readyForFirstPaint` alone is only `channels.isNotEmpty()`, which the catalog-only state
     * already satisfies, so it never proved that the favorites and the custom order had landed.
     * `!isFromCache` says a revalidation published its result, and it is a trustworthy settled
     * signal only because `ChannelRepository.state` reads the refresh status before the rows it
     * publishes: a state that reports the final status therefore carries the rows that refresh
     * committed. Asserting on the values is left to the test bodies so a regression reports
     * expected against actual instead of timing out here.
     */
    private fun settled(state: ChannelsState): Boolean =
        state.readyForFirstPaint && !state.isLoading && !state.isFromCache

    private fun TestScope.collectStates(repository: ChannelRepository): StateAccumulator {
        val accumulator = StateAccumulator()
        backgroundScope.launch {
            repository.state.collect { accumulator.add(it) }
        }
        return accumulator
    }

    private fun TestScope.repository(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): ChannelRepository {
        client = HttpClient(MockEngine(handler)) {
            install(ContentNegotiation) { json(LiveTvJson) }
            install(HttpTimeout)
        }
        val api = LiveTvApi(
            httpClient = client,
            sessionProvider = session,
            baseUrlProvider = { GATEWAY },
        )
        return ChannelRepository(
            dao = dao,
            api = api,
            sessionProvider = session,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            clockMs = { clock },
        )
    }

    /**
     * Answers the three catalog calls. `/channels` returns 304 when the client sends back the
     * current [etag], which is how the repository's conditional revalidation behaves in the app.
     */
    private fun MockRequestHandleScope.catalog(
        request: HttpRequestData,
        etag: String = "v1",
        stale: Boolean = false,
        favorites: List<String> = listOf("3", "1"),
        order: List<String> = emptyList(),
        sportsOnly: Boolean = false,
    ): HttpResponseData = when (request.url.encodedPath) {
        "/livetv/api/v1/channels" -> {
            val ifNoneMatch = request.headers[HttpHeaders.IfNoneMatch]?.trim('"')
            if (ifNoneMatch == etag) {
                respond("", HttpStatusCode.NotModified)
            } else {
                val body = if (sportsOnly) CHANNELS_BODY.replace("\"order\":0", "\"order\":0,\"sportsOnly\":true") else CHANNELS_BODY
                jsonOk(body.replace("\"etag\":\"v1\"", "\"etag\":\"$etag\"").replace("\"stale\":false", "\"stale\":$stale"))
            }
        }

        "/livetv/api/v1/me/favorites" -> jsonOk(channelIdsJson(etag = "f1", channelIds = favorites))

        "/livetv/api/v1/me/channel-order" -> jsonOk(channelIdsJson(etag = "o1", channelIds = order))

        else -> respond("", HttpStatusCode.NotFound)
    }

    private fun MockRequestHandleScope.jsonOk(body: String): HttpResponseData =
        respond(
            body,
            HttpStatusCode.OK,
            headersOf(HttpHeaders.ContentType, "application/json; charset=utf-8"),
        )

    private fun channelIdsJson(
        etag: String,
        channelIds: List<String>,
    ): String = """{"etag":"$etag","channelIds":${channelIds.joinToString(",", "[", "]") { id -> "\"$id\"" }}}"""

    /**
     * The states [ChannelRepository.state] emitted, plus a way to suspend until the state a test
     * needs has actually arrived.
     *
     * `advanceUntilIdle()` is not a completion barrier here: the revalidation the first collection
     * starts runs inside Ktor's `MockEngine`, which executes the request coroutine on the engine's
     * own dispatcher, so an idle test scheduler says nothing about whether the gateway round trip
     * has finished. Suspending on the state instead of reading [value] after a drain is the explicit
     * signal that the refresh landed; no wall-clock waiting is involved. Once the round trip is
     * back, every remaining emission is virtual-time work again.
     */
    private class StateAccumulator {
        private val states = MutableStateFlow<ChannelsState?>(null)

        fun add(state: ChannelsState) {
            if (states.value != state) {
                states.value = state
            }
        }

        fun value(): ChannelsState = states.value ?: ChannelsState()

        /** Suspends until a state satisfies [predicate] and returns it. */
        suspend fun await(predicate: (ChannelsState) -> Boolean): ChannelsState =
            states.filterNotNull().first(predicate)
    }

    private companion object {
        val CHANNELS_BODY: String =
            """
            {"etag":"v1","stale":false,
             "groups":[{"id":10,"name":"Sports","order":0},{"id":20,"name":"News","order":1}],
             "channels":[
               {"id":1,"number":101.0,"name":"ESPN","tvgId":"espn.us","groupId":10,"logoUrl":"/livetv/api/v1/logos/boxd/1"},
               {"id":2,"number":2.0,"name":"BBC One","groupId":20},
               {"id":3,"number":50.5,"name":"FS1","groupId":10}
             ]}
            """.trimIndent()
    }
}

private class FakeSessionProvider(
    private val signal: String,
    private val token: String? = TOKEN,
) : SiloSessionProvider {
    override val activeServerUrl: Flow<String?> = MutableStateFlow("https://silo.example.invalid")
    override val sessionSignals: Flow<String?> = MutableStateFlow(signal)

    override fun currentServerUrl(): String = "https://silo.example.invalid"

    override suspend fun currentAccessToken(): String? = token

    override suspend fun refreshAccessToken(failedToken: String?): String? = token
}

/** In-memory [LiveCacheDao]: this module has no Robolectric and no `room-testing` artifact. */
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

    override suspend fun getGroups(scope: String): List<LiveGroupEntity> = groupsFlow.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

    override suspend fun getChannels(scope: String): List<LiveChannelEntity> = channelsFlow.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

    override suspend fun getFavorites(scope: String): List<LiveFavoriteEntity> = favoritesFlow.value.filter { it.scope == scope }.sortedBy { it.position }

    override suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity> = orderFlow.value.filter { it.scope == scope }.sortedBy { it.position }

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
        channelsFlow.value =
            channelsFlow.value.filterNot { (it.scope to it.channelId) in replaced } + channels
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

    override suspend fun updateFavoritesEtag(
        scope: String,
        etag: String?,
    ) {
        val current = metaFlow.value
        if (current != null && current.scope == scope) {
            metaFlow.value = current.copy(favoritesEtag = etag)
        }
    }

    override suspend fun updateChannelOrderEtag(
        scope: String,
        etag: String?,
    ) {
        val current = metaFlow.value
        if (current != null && current.scope == scope) {
            metaFlow.value = current.copy(channelOrderEtag = etag)
        }
    }
}
