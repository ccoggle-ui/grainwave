// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupChannelCount
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.GuideEffectSink
import app.grainwave.livetv.guide.GuideStateMachine
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.GuideWindowFetcher
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.SourceId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EmptyChannelGroupsTest {

    @Test
    fun `gateway catalog drops a group with no channels`() = runTest {
        val dao = FakeDao()
        dao.seedGroup(SCOPE, groupId = 10, sortIndex = 0, name = "Sports")
        dao.seedGroup(SCOPE, groupId = 20, sortIndex = 1, name = "Empty")
        dao.seedGroup(SCOPE, groupId = 30, sortIndex = 2, name = "News")
        dao.seedChannel(SCOPE, id = "1", sortIndex = 0, number = 1.0, name = "One", groupId = 10)
        dao.seedChannel(SCOPE, id = "2", sortIndex = 1, number = 2.0, name = "Two", groupId = 30)
        dao.seedMeta(LiveCacheMeta(scope = SCOPE, token = "v1", fetchedAtMs = 1_000L, stale = false))
        val client = HttpClient(MockEngine { respond("", HttpStatusCode.ServiceUnavailable) })
        try {
            val api =
                LiveTvApi(
                    httpClient = client,
                    sessionProvider = FakeSessionProvider(),
                    baseUrlProvider = { "https://silo.example.invalid/livetv" },
                )
            val repository =
                ChannelRepository(
                    dao = dao,
                    api = api,
                    sessionProvider = FakeSessionProvider(),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    clockMs = { 1_000L },
                )

            val state = repository.state.first { candidate -> candidate.groups.any { it.id == "10" } }

            assertEquals(
                "the empty gateway group is dropped while virtual groups stay",
                listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "10", "30"),
                state.groups.map { it.id },
            )
            assertNull(state.group("20"))
            assertTrue(state.group(ChannelGroupIds.FAVORITES)?.isVirtual == true)
            assertTrue(state.group(ChannelGroupIds.ALL)?.isVirtual == true)
        } finally {
            client.close()
        }
    }

    @Test
    fun `local first paint keeps a group with a positive count and drops a zero-count group`() = runTest {
        val dao = FakeDao()
        val localScope = "src:src-a"
        dao.seedGroup(localScope, groupId = 101, sortIndex = 0, name = "Sports")
        dao.seedGroup(localScope, groupId = 102, sortIndex = 1, name = "Empty")
        dao.seedChannel(localScope, id = "-2", sortIndex = 0, number = 1.0, name = "One", groupId = 101)
        val repository =
            LocalChannelRepository(
                sourceId = SourceId("src-a"),
                dao = dao,
                ioDispatcher = StandardTestDispatcher(testScheduler),
            )

        val first = repository.state.first()

        assertEquals(
            listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "101"),
            first.groups.map { it.id },
        )
        val sports = first.group("101")
        assertTrue("first paint still carries an empty channel list for a real group", sports?.channels?.isEmpty() == true)
        assertEquals(1, sports?.totalCount)
        assertEquals(1, sports?.count)
        assertNull("a group with zero channels is dropped from first paint", first.group("102"))
    }

    @Test
    fun `selected group that disappears falls back to All`() = runTest {
        val source = MutableChannelSource(fallbackCatalog(includeSports = true))
        val cache = GuideWindowCache(clock = { NOW_MS })
        val loader = GuideWindowLoader(cache = cache, fetcher = EmptyGuideFetcher(), clock = { NOW_MS })
        val machine =
            GuideStateMachine(
                scope = backgroundScope,
                channelRepository = source,
                guideWindowCache = cache,
                guideWindowLoader = loader,
                clockMs = { NOW_MS },
                ioDispatcher = StandardTestDispatcher(testScheduler),
                effects = NoOpEffectSink(),
            )

        machine.state.first { state -> state.groups.any { it.id == "10" } }
        machine.selectGroup("10")
        machine.state.first { state -> state.selectedGroupId == "10" }

        source.catalog.value = fallbackCatalog(includeSports = false)

        val fallback =
            machine.state.first { state ->
                state.selectedGroupId == ChannelGroupIds.ALL && state.groups.none { it.id == "10" }
            }
        assertEquals(ChannelGroupIds.ALL, fallback.selectedGroupId)
        assertEquals(listOf("1", "2"), fallback.channels.map { it.channelId })
    }

    private fun fallbackCatalog(includeSports: Boolean): ChannelsState {
        val one = channel("1", groupId = 10)
        val two = channel("2", groupId = 20)
        val groups =
            buildList {
                add(
                    ChannelGroupView(
                        id = ChannelGroupIds.FAVORITES,
                        name = "Favorites",
                        order = size,
                        isVirtual = true,
                    ),
                )
                add(
                    ChannelGroupView(
                        id = ChannelGroupIds.ALL,
                        name = "All",
                        order = size,
                        channels = listOf(one, two),
                        isVirtual = true,
                    ),
                )
                if (includeSports) {
                    add(
                        ChannelGroupView(
                            id = "10",
                            name = "Sports",
                            order = size,
                            channels = listOf(one),
                            gatewayGroupId = 10,
                        ),
                    )
                }
                add(
                    ChannelGroupView(
                        id = "20",
                        name = "News",
                        order = size,
                        channels = listOf(two),
                        gatewayGroupId = 20,
                    ),
                )
            }
        return ChannelsState(groups = groups, channels = listOf(one, two))
    }

    private fun channel(id: String, groupId: Int): LiveChannelEntity =
        LiveChannelEntity(
            scope = "scope",
            channelId = id,
            sortIndex = id.toInt(),
            number = id.toDouble(),
            name = "Channel $id",
            groupId = groupId,
        )

    private class MutableChannelSource(initial: ChannelsState) : GuideChannelSource {
        val catalog = MutableStateFlow(initial)
        override val state: Flow<ChannelsState> = catalog

        override suspend fun setFavorites(channelIds: List<String>): Boolean = true

        override suspend fun refresh(): ChannelsRefreshResult = ChannelsRefreshResult.NotModified
    }

    private class EmptyGuideFetcher : GuideWindowFetcher {
        override suspend fun fetch(
            start: String,
            end: String,
            channelIds: List<Int>,
            ifNoneMatch: String?,
        ): GatewayResult<GuideResponse> = GatewayResult.Success(GuideResponse(programmes = emptyMap(), stale = false))
    }

    private class NoOpEffectSink : GuideEffectSink {
        override fun tuneChannel(channelId: Int, channelName: String, displayNumber: String, logoUrl: String?) = Unit

        override fun requestReminder(channelId: String, channelName: String, programme: GuideProgrammeDto) = Unit

        override fun showChannelActions(channelId: String, programme: GuideProgrammeDto?) = Unit
    }

    private class FakeSessionProvider : SiloSessionProvider {
        override val activeServerUrl: Flow<String?> = MutableStateFlow("https://silo.example.invalid")
        override val sessionSignals: Flow<String?> = MutableStateFlow(SCOPE)

        override fun currentServerUrl(): String = "https://silo.example.invalid"

        override suspend fun currentAccessToken(): String? = "token-1"

        override suspend fun refreshAccessToken(failedToken: String?): String? = "token-1"
    }

    /** In-memory [LiveCacheDao]: this module has no Robolectric and no `room-testing` artifact. */
    private class FakeDao : LiveCacheDao {
        private val metaFlow = MutableStateFlow<LiveCacheMeta?>(null)
        private val groupsFlow = MutableStateFlow<List<LiveGroupEntity>>(emptyList())
        private val channelsFlow = MutableStateFlow<List<LiveChannelEntity>>(emptyList())
        private val favoritesFlow = MutableStateFlow<List<LiveFavoriteEntity>>(emptyList())
        private val orderFlow = MutableStateFlow<List<LiveChannelOrderEntity>>(emptyList())

        fun seedMeta(meta: LiveCacheMeta) {
            metaFlow.value = meta
        }

        fun seedGroup(scope: String, groupId: Int, sortIndex: Int, name: String) {
            groupsFlow.value += LiveGroupEntity(scope = scope, groupId = groupId, sortIndex = sortIndex, name = name)
        }

        fun seedChannel(
            scope: String,
            id: String,
            sortIndex: Int,
            number: Double?,
            name: String,
            groupId: Int,
        ) {
            channelsFlow.value +=
                LiveChannelEntity(
                    scope = scope,
                    channelId = id,
                    sortIndex = sortIndex,
                    number = number,
                    name = name,
                    groupId = groupId,
                )
        }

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

        override suspend fun getMeta(scope: String): LiveCacheMeta? =
            metaFlow.value?.takeIf { it.scope == scope }

        override suspend fun getGroups(scope: String): List<LiveGroupEntity> =
            groupsFlow.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

        override suspend fun getChannels(scope: String): List<LiveChannelEntity> =
            channelsFlow.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

        override suspend fun getFavorites(scope: String): List<LiveFavoriteEntity> =
            favoritesFlow.value.filter { it.scope == scope }.sortedBy { it.position }

        override suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity> =
            orderFlow.value.filter { it.scope == scope }.sortedBy { it.position }

        override suspend fun upsertMeta(meta: LiveCacheMeta) {
            metaFlow.value = meta
        }

        override suspend fun insertGroups(groups: List<LiveGroupEntity>) {
            groupsFlow.value += groups
        }

        override suspend fun insertChannels(channels: List<LiveChannelEntity>) {
            channelsFlow.value += channels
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

        override fun observeHasEnabledLocalSource(): Flow<Boolean> = flowOf(false)

        override fun observeLocalSourceIds(): Flow<List<String>> = flowOf(emptyList())

        override suspend fun getSource(sourceId: String): LiveSourceEntity? = null

        override suspend fun getChannel(scope: String, channelId: String): LiveChannelEntity? =
            channelsFlow.value.firstOrNull { it.scope == scope && it.channelId == channelId }

        override suspend fun getNumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
            val numbered =
                channelsFlow.value.filter { it.scope == scope && it.number != null }
                    .sortedWith(LocalChannelRepository.LOCAL_ORDER)
            return if (limit < 0) numbered else numbered.take(limit)
        }

        override suspend fun getUnnumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
            val unnumbered =
                channelsFlow.value.filter { it.scope == scope && it.number == null }
                    .sortedWith(LocalChannelRepository.LOCAL_ORDER)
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
    }

    private companion object {
        const val SCOPE: String = "srv-1|https://silo.example.invalid|acc-1|false"
        const val NOW_MS: Long = 1_796_400_000_000L
    }
}
