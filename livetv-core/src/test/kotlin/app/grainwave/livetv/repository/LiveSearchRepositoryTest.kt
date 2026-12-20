// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.api.SearchResponse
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
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Search routing over a fake [LiveCacheDao]: a local active source searches only its own
 * `"src:<id>"` rows (negative ids preserved, the gateway never called), while the gateway
 * source delegates to the gateway search unchanged, Problems included.
 */
class LiveSearchRepositoryTest {

    private val scopeA = "src:src-a"
    private val scopeB = "src:src-b"

    @Test
    fun `local active searches only the active source case-insensitively and never calls the gateway`() =
        runTest {
            val dao = SearchFakeLiveCacheDao()
            dao.seedChannel(
                scopeA,
                id = "-2",
                sortIndex = 0,
                number = 5.0,
                name = "Beta News",
                groupId = 101,
                tvgId = "beta.tv",
                logoUrl = "https://example.invalid/beta.png",
            )
            dao.seedChannel(scopeA, id = "-3", sortIndex = 1, number = 6.0, name = "SPORTS Tonight")
            dao.seedChannel(scopeA, id = "-4", sortIndex = 2, number = 7.0, name = "Other")
            dao.seedChannel(scopeB, id = "-9", sortIndex = 0, number = 1.0, name = "News Foreign")
            val gateway = RecordingGatewaySearch(GatewayResult.Success(SearchResponse()))
            val repository =
                LiveSearchRepository(
                    gatewaySearch = gateway::search,
                    preferences = preferences(activeSourceId = "src-a"),
                    dao = dao,
                )

            val news = searchSuccess(repository.search("news"))

            assertEquals(
                "only the active source's matching row, with its negative id and fields preserved",
                listOf(
                    ChannelDto(
                        id = -2,
                        number = 5.0,
                        name = "Beta News",
                        tvgId = "beta.tv",
                        groupId = 101,
                        logoUrl = "https://example.invalid/beta.png",
                    ),
                ),
                news.channels,
            )
            assertTrue("a local source has no programme hits", news.programmes.isEmpty())
            assertEquals(listOf(-3), searchSuccess(repository.search("sports")).channels.map { it.id })
            assertTrue("the gateway search was never invoked", gateway.calls.isEmpty())
        }

    @Test
    fun `local active matches the printed channel number text`() = runTest {
        val dao = SearchFakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 7.0, name = "Seven")
        dao.seedChannel(scopeA, id = "-3", sortIndex = 1, number = 8.0, name = "Eight")
        val gateway = RecordingGatewaySearch(GatewayResult.Success(SearchResponse()))
        val repository =
            LiveSearchRepository(
                gatewaySearch = gateway::search,
                preferences = preferences(activeSourceId = "src-a"),
                dao = dao,
            )

        assertEquals(listOf(-2), searchSuccess(repository.search("7")).channels.map { it.id })
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `gateway active delegates unchanged and returns the gateway result including a Problem`() = runTest {
        val gatewayResult =
            GatewayResult.Success(
                SearchResponse(
                    channels = listOf(ChannelDto(id = 42, name = "Gateway News", groupId = 1)),
                    programmes =
                        listOf(
                            SearchProgrammeHitDto(
                                channelId = 42,
                                programme =
                                    GuideProgrammeDto(
                                        id = "p1",
                                        start = "2026-01-01T10:00:00Z",
                                        end = "2026-01-01T11:00:00Z",
                                        title = "News Hour",
                                    ),
                            ),
                        ),
                ),
            )
        val gateway = RecordingGatewaySearch(gatewayResult)
        val repository =
            LiveSearchRepository(
                gatewaySearch = gateway::search,
                preferences = preferences(activeSourceId = "gateway"),
                dao = SearchFakeLiveCacheDao(),
            )

        assertSame("the gateway result is returned unchanged", gatewayResult, repository.search("News", limit = 10))
        assertEquals(listOf("News" to 10), gateway.calls)

        val problem = GatewayResult.Problem(status = 0, code = "no_gateway", title = "No gateway configured")
        gateway.result = problem

        assertSame(problem, repository.search("News", limit = 10))
        assertEquals(listOf("News" to 10, "News" to 10), gateway.calls)
    }

    @Test
    fun `gateway stored but unavailable searches the first enabled local source without calling the gateway`() =
        runTest {
            val dao = SearchFakeLiveCacheDao()
            dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 5.0, name = "Beta News", groupId = 101)
            val gateway = RecordingGatewaySearch(GatewayResult.Success(SearchResponse()))
            val repository =
                LiveSearchRepository(
                    gatewaySearch = gateway::search,
                    preferences = preferences(activeSourceId = "gateway"),
                    dao = dao,
                    effectiveSourceResolver =
                        EffectiveSourceResolver(
                            availability = flowOf(LiveTvAvailability.NotEnabled),
                            hasEnabledLocalSource = flowOf(true),
                            firstEnabledLocalSourceId = { "src-a" },
                        ),
                )

            val news = searchSuccess(repository.search("news"))

            assertEquals(
                "the fallback local source's matching row, with its negative id preserved",
                listOf(-2),
                news.channels.map { it.id },
            )
            assertTrue("the gateway search was never invoked", gateway.calls.isEmpty())
        }

    @Test
    fun `local active respects the limit`() = runTest {
        val dao = SearchFakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 1.0, name = "News A")
        dao.seedChannel(scopeA, id = "-3", sortIndex = 1, number = 2.0, name = "News B")
        dao.seedChannel(scopeA, id = "-4", sortIndex = 2, number = 3.0, name = "News C")
        val gateway = RecordingGatewaySearch(GatewayResult.Success(SearchResponse()))
        val repository =
            LiveSearchRepository(
                gatewaySearch = gateway::search,
                preferences = preferences(activeSourceId = "src-a"),
                dao = dao,
            )

        assertEquals(listOf(-2, -3), searchSuccess(repository.search("news", limit = 2)).channels.map { it.id })
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `local active with no match returns a successful empty result`() = runTest {
        val dao = SearchFakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 1.0, name = "News A")
        val gateway = RecordingGatewaySearch(GatewayResult.Success(SearchResponse()))
        val repository =
            LiveSearchRepository(
                gatewaySearch = gateway::search,
                preferences = preferences(activeSourceId = "src-a"),
                dao = dao,
            )

        assertEquals(SearchResponse(), searchSuccess(repository.search("zzzz")))
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `a blank query returns a successful empty result without searching`() = runTest {
        val dao = SearchFakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "-2", sortIndex = 0, number = 1.0, name = "News A")
        val gateway = RecordingGatewaySearch(GatewayResult.Success(SearchResponse()))
        val repository =
            LiveSearchRepository(
                gatewaySearch = gateway::search,
                preferences = preferences(activeSourceId = "src-a"),
                dao = dao,
            )

        assertEquals(SearchResponse(), searchSuccess(repository.search("   ")))
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `a row with a non-numeric id is skipped`() = runTest {
        val dao = SearchFakeLiveCacheDao()
        dao.seedChannel(scopeA, id = "not-a-number", sortIndex = 0, number = 1.0, name = "News Broken")
        dao.seedChannel(scopeA, id = "-5", sortIndex = 1, number = 2.0, name = "News Good")
        val gateway = RecordingGatewaySearch(GatewayResult.Success(SearchResponse()))
        val repository =
            LiveSearchRepository(
                gatewaySearch = gateway::search,
                preferences = preferences(activeSourceId = "src-a"),
                dao = dao,
            )

        assertEquals(listOf(-5), searchSuccess(repository.search("news")).channels.map { it.id })
        assertTrue(gateway.calls.isEmpty())
    }

    private fun searchSuccess(result: GatewayResult<SearchResponse>): SearchResponse {
        assertTrue(result is GatewayResult.Success)
        return (result as GatewayResult.Success).data
    }

    private suspend fun preferences(activeSourceId: String): LiveTvPreferences {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        preferences.setActiveSourceId(activeSourceId)
        return preferences
    }

    private class RecordingGatewaySearch(var result: GatewayResult<SearchResponse>) {
        val calls = mutableListOf<Pair<String, Int>>()

        suspend fun search(query: String, limit: Int): GatewayResult<SearchResponse> {
            calls.add(query to limit)
            return result
        }
    }

    /**
     * Minimal in-memory [LiveCacheDao] mirroring Room's scope filtering and `sortIndex` order
     * for the channel reads this repository makes; tables the search never reads stay empty.
     */
    private class SearchFakeLiveCacheDao : LiveCacheDao {
        private val channels = MutableStateFlow<List<LiveChannelEntity>>(emptyList())

        fun seedChannel(
            scope: String,
            id: String,
            sortIndex: Int,
            number: Double?,
            name: String,
            groupId: Int = 101,
            tvgId: String? = null,
            logoUrl: String? = null,
        ) {
            channels.value +=
                LiveChannelEntity(
                    scope = scope,
                    channelId = id,
                    sortIndex = sortIndex,
                    number = number,
                    name = name,
                    tvgId = tvgId,
                    groupId = groupId,
                    logoUrl = logoUrl,
                    externalId = "ext-$id",
                    streamRef = "http://stream.example.invalid/$id",
                )
        }

        override fun observeMeta(scope: String): Flow<LiveCacheMeta?> = flowOf(null)

        override fun observeGroups(scope: String): Flow<List<LiveGroupEntity>> = flowOf(emptyList())

        override fun observeChannels(scope: String): Flow<List<LiveChannelEntity>> =
            channels.map { rows -> rows.filter { it.scope == scope }.sortedBy { it.sortIndex } }

        override fun observeFavorites(scope: String): Flow<List<LiveFavoriteEntity>> = flowOf(emptyList())

        override fun observeChannelOrder(scope: String): Flow<List<LiveChannelOrderEntity>> = flowOf(emptyList())

        override suspend fun getMeta(scope: String): LiveCacheMeta? = null

        override suspend fun getGroups(scope: String): List<LiveGroupEntity> = emptyList()

        override suspend fun getChannels(scope: String): List<LiveChannelEntity> =
            channels.value.filter { it.scope == scope }.sortedBy { it.sortIndex }

        override suspend fun getFavorites(scope: String): List<LiveFavoriteEntity> = emptyList()

        override suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity> = emptyList()

        override suspend fun upsertMeta(meta: LiveCacheMeta) = Unit

        override suspend fun insertGroups(rows: List<LiveGroupEntity>) = Unit

        override suspend fun insertChannels(rows: List<LiveChannelEntity>) {
            val keys = rows.map { it.scope to it.channelId }.toSet()
            channels.value = channels.value.filterNot { (it.scope to it.channelId) in keys } + rows
        }

        override suspend fun insertFavorites(rows: List<LiveFavoriteEntity>) = Unit

        override suspend fun insertChannelOrder(rows: List<LiveChannelOrderEntity>) = Unit

        override suspend fun deleteGroups(scope: String) = Unit

        override suspend fun deleteChannels(scope: String) {
            channels.value = channels.value.filterNot { it.scope == scope }
        }

        override suspend fun deleteFavorites(scope: String) = Unit

        override suspend fun deleteChannelOrder(scope: String) = Unit

        override suspend fun updateFavoritesEtag(scope: String, etag: String?) = Unit

        override suspend fun updateChannelOrderEtag(scope: String, etag: String?) = Unit

        override fun observeHasEnabledLocalSource(): Flow<Boolean> = flowOf(false)

        override fun observeLocalSourceIds(): Flow<List<String>> = flowOf(emptyList())

        override suspend fun getSource(sourceId: String): LiveSourceEntity? = null

        override suspend fun getChannel(scope: String, channelId: String): LiveChannelEntity? =
            channels.value.firstOrNull { it.scope == scope && it.channelId == channelId }

        override suspend fun getNumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
            val numbered =
                channels.value.filter { it.scope == scope && it.number != null }.sortedBy { it.sortIndex }
            return if (limit < 0) numbered else numbered.take(limit)
        }

        override suspend fun getUnnumberedFirstChannels(scope: String, limit: Int): List<LiveChannelEntity> {
            val unnumbered =
                channels.value.filter { it.scope == scope && it.number == null }.sortedBy { it.sortIndex }
            return if (limit < 0) unnumbered else unnumbered.take(limit)
        }

        override suspend fun getChannelsByIds(scope: String, channelIds: List<String>): List<LiveChannelEntity> {
            val wanted = channelIds.toSet()
            return channels.value.filter { it.scope == scope && it.channelId in wanted }
        }

        override suspend fun getGroupChannelCounts(scope: String): List<LiveGroupChannelCount> =
            channels.value.filter { it.scope == scope }
                .groupBy { it.groupId }
                .map { (groupId, rows) -> LiveGroupChannelCount(groupId = groupId, channelCount = rows.size) }

        override suspend fun getChannelCount(scope: String): Int =
            channels.value.count { it.scope == scope }
    }
}
