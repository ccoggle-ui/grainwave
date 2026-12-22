// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.LiveTvJson
import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.GroupOverrideDao
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupChannelCount
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveGroupOverrideEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.FetchResponse
import app.grainwave.livetv.source.ParsedChannel
import app.grainwave.livetv.source.ParsedProgramme
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.SourceWriter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.ByteArrayInputStream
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
class GroupOverridesTest {

    @Test
    fun `applyGroupOverrides orders positioned groups first then server order and renames`() {
        val groups =
            listOf(
                virtualGroup(ChannelGroupIds.FAVORITES, "Favorites", 0),
                virtualGroup(ChannelGroupIds.ALL, "All", 1),
                serverGroup(10, "Sports", 2),
                serverGroup(20, "News", 3),
                serverGroup(30, "Movies", 4),
                serverGroup(40, "Kids", 5),
            )
        val overrides =
            listOf(
                LiveGroupOverrideEntity(SCOPE, groupId = 30, position = 0, displayName = "Cinema"),
                LiveGroupOverrideEntity(SCOPE, groupId = 10, position = 1, displayName = "  Live Sports  "),
                LiveGroupOverrideEntity(SCOPE, groupId = 40, displayName = "   "),
            )

        val result = applyGroupOverrides(groups, overrides)

        assertEquals(
            listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "30", "10", "20", "40"),
            result.map { it.id },
        )
        assertEquals(
            listOf("Favorites", "All", "Cinema", "Live Sports", "News", "Kids"),
            result.map { it.name },
        )
        assertEquals(listOf(0, 1, 2, 3, 4, 5), result.map { it.order })
    }

    @Test
    fun `applyGroupOverrides ignores missing groups, preserves ties, supports negative ids, leaves virtual groups untouched`() {
        val customList =
            ChannelGroupView(
                id = ChannelGroupIds.forList(7L),
                name = "Weekend",
                order = 2,
                isVirtual = false,
                listId = 7L,
                listKind = FavoriteListKind.GROUP,
            )
        val groups =
            listOf(
                virtualGroup(ChannelGroupIds.FAVORITES, "Favorites", 0),
                virtualGroup(ChannelGroupIds.ALL, "All", 1),
                customList,
                serverGroup(-5, "Merged Sports", 3),
                serverGroup(10, "News", 4),
                serverGroup(20, "Docs", 5),
            )
        val overrides =
            listOf(
                // Missing group (positive and negative)
                LiveGroupOverrideEntity(SCOPE, groupId = 999, position = 0, displayName = "Ghost"),
                // Custom list numeric id must not match list:7
                LiveGroupOverrideEntity(SCOPE, groupId = 7, position = 0, displayName = "Hacked"),
                // Negative merged group id moves first and renames
                LiveGroupOverrideEntity(SCOPE, groupId = -5, position = 0, displayName = "All Sports"),
                // Tie at position 0 keeps original server order (merged -5 before 20)
                LiveGroupOverrideEntity(SCOPE, groupId = 20, position = 0),
            )

        val result = applyGroupOverrides(groups, overrides)

        assertEquals(
            listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "list:7", "-5", "20", "10"),
            result.map { it.id },
        )
        assertEquals(
            listOf("Favorites", "All", "Weekend", "All Sports", "Docs", "News"),
            result.map { it.name },
        )
        assertEquals(-5, result[3].gatewayGroupId)
        assertEquals("Weekend", result[2].name)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), result.map { it.order })
    }

    @Test
    fun `reconcileGroupOverrides deletes after 3 counted misses and resets on reappear`() {
        val initial =
            listOf(
                LiveGroupOverrideEntity(SCOPE, groupId = -2, position = 0, missedRefreshes = 0),
                LiveGroupOverrideEntity(SCOPE, groupId = 10, position = 1, missedRefreshes = 2),
            )

        // Miss 1 for -2, group 10 reappears (resets from 2 -> 0)
        val step1 = reconcileGroupOverrides(initial, presentGroupIds = setOf(10), isRefreshCountable = true)
        assertEquals(emptyList<Int>(), step1.deletedGroupIds)
        assertEquals(
            mapOf(-2 to 1, 10 to 0),
            step1.upserts.associate { it.groupId to it.missedRefreshes },
        )

        // Stale or failed refresh does not change anything
        val stale = reconcileGroupOverrides(step1.upserts, presentGroupIds = emptySet(), isRefreshCountable = false)
        assertTrue(stale.upserts.isEmpty())
        assertTrue(stale.deletedGroupIds.isEmpty())

        // Miss 2 for -2
        val step2 = reconcileGroupOverrides(step1.upserts, presentGroupIds = setOf(10), isRefreshCountable = true)
        assertEquals(emptyList<Int>(), step2.deletedGroupIds)
        assertEquals(listOf(-2 to 2), step2.upserts.map { it.groupId to it.missedRefreshes })

        // Miss 3 for -2 -> deleted
        val step3 = reconcileGroupOverrides(step2.upserts, presentGroupIds = setOf(10), isRefreshCountable = true)
        assertEquals(listOf(-2), step3.deletedGroupIds)
        assertTrue(step3.upserts.isEmpty())
    }

    @Test
    fun `GroupOverrideRepository manages position, order, rename, reset and resetAll`() = runTest {
        val dao = FakeGroupOverrideDao()
        val repo = GroupOverrideRepository(dao = dao, ioDispatcher = StandardTestDispatcher(testScheduler))

        repo.rename(SCOPE, -3, "Sports Mix")
        repo.setPosition(SCOPE, -3, 2)
        repo.setOrder(SCOPE, listOf(20, -3, 10))
        repo.rename(SCOPE, 10, "Local News")
        // Blank rename clears name while keeping position
        repo.rename(SCOPE, 10, "   ")
        // Null rename on name-only row deletes it
        repo.rename(SCOPE, 50, "Temp")
        repo.rename(SCOPE, 50, null)

        val rows = repo.observeOverrides(SCOPE).first()
        assertEquals(listOf(20, -3, 10), rows.map { it.groupId })
        assertEquals(listOf(0, 1, 2), rows.map { it.position })
        assertEquals("Sports Mix", rows.first { it.groupId == -3 }.displayName)
        assertNull(rows.first { it.groupId == 10 }.displayName)
        assertNull(rows.firstOrNull { it.groupId == 50 })

        repo.setPosition(SCOPE, 20, null)
        assertNull(dao.get(SCOPE, 20))

        repo.reset(SCOPE, -3)
        assertNull(dao.get(SCOPE, -3))

        repo.resetAll(SCOPE)
        assertTrue(repo.observeOverrides(SCOPE).first().isEmpty())
    }

    @Test
    fun `setOrder keeps the saved position of a group it does not list`() = runTest {
        val dao = FakeGroupOverrideDao()
        val repo = GroupOverrideRepository(dao = dao, ioDispatcher = StandardTestDispatcher(testScheduler))
        repo.setOrder(SCOPE, listOf(10, 20, 30))
        repo.rename(SCOPE, 20, "Match Day")

        // Group 20 is sports-only now, so the editor lists the other two only.
        repo.setOrder(SCOPE, listOf(30, 10))

        val rows = repo.observeOverrides(SCOPE).first()
        assertEquals(mapOf(30 to 0, 20 to 1, 10 to 2), rows.associate { it.groupId to it.position })
        assertEquals("Match Day", dao.get(SCOPE, 20)?.displayName)
    }

    @Test
    fun `gateway refresh skips stale and failed refreshes and deletes orphan on 3rd non-stale success`() = runTest {
        val cacheDao = FakeCacheDao()
        val overrideDao = FakeGroupOverrideDao()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        overrideDao.upsert(
            LiveGroupOverrideEntity(SCOPE, groupId = -7, position = 0, displayName = "Merged Away"),
        )
        overrideDao.upsert(
            LiveGroupOverrideEntity(SCOPE, groupId = 10, position = 1, displayName = "Pro Sports"),
        )

        var nextResponse: () -> Pair<HttpStatusCode, String> = {
            HttpStatusCode.OK to gatewayBody(etag = "e1", stale = true, includeMerged = false)
        }
        val client =
            HttpClient(MockEngine { request ->
                when (request.url.encodedPath) {
                    "/livetv/api/v1/channels" -> {
                        val (status, body) = nextResponse()
                        respond(
                            content = body,
                            status = status,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                        )
                    }

                    "/livetv/api/v1/me/favorites",
                    "/livetv/api/v1/me/channel-order",
                    -> respond(
                        content = """{"etag":"u1","channelIds":[]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )

                    else -> respond("", HttpStatusCode.NotFound)
                }
            }) {
                install(ContentNegotiation) { json(LiveTvJson) }
            }
        try {
            val api =
                LiveTvApi(
                    httpClient = client,
                    sessionProvider = FakeSessionProvider(),
                    baseUrlProvider = { "https://silo.example.invalid/livetv" },
                )
            val repo =
                ChannelRepository(
                    dao = cacheDao,
                    api = api,
                    sessionProvider = FakeSessionProvider(),
                    ioDispatcher = dispatcher,
                    clockMs = { 1_000L },
                    groupOverrideDao = overrideDao,
                )

            // 1. Stale response -> does not count
            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertEquals(0, overrideDao.get(SCOPE, -7)?.missedRefreshes)

            // 2. Failed response -> does not count
            nextResponse = { HttpStatusCode.ServiceUnavailable to "" }
            assertTrue(repo.refresh() is ChannelsRefreshResult.Failed)
            assertEquals(0, overrideDao.get(SCOPE, -7)?.missedRefreshes)

            // 3. First non-stale success without -7 -> miss 1
            nextResponse = { HttpStatusCode.OK to gatewayBody(etag = "e2", stale = false, includeMerged = false) }
            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertEquals(1, overrideDao.get(SCOPE, -7)?.missedRefreshes)

            // 4. Reappears on non-stale success -> reset to 0
            nextResponse = { HttpStatusCode.OK to gatewayBody(etag = "e3", stale = false, includeMerged = true) }
            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertEquals(0, overrideDao.get(SCOPE, -7)?.missedRefreshes)

            // 5. Three consecutive non-stale misses -> deleted
            nextResponse = { HttpStatusCode.OK to gatewayBody(etag = "e4", stale = false, includeMerged = false) }
            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertEquals(1, overrideDao.get(SCOPE, -7)?.missedRefreshes)

            nextResponse = { HttpStatusCode.OK to gatewayBody(etag = "e5", stale = false, includeMerged = false) }
            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertEquals(2, overrideDao.get(SCOPE, -7)?.missedRefreshes)

            nextResponse = { HttpStatusCode.OK to gatewayBody(etag = "e6", stale = false, includeMerged = false) }
            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertNull(overrideDao.get(SCOPE, -7))
            assertEquals("Pro Sports", overrideDao.get(SCOPE, 10)?.displayName)

            val emitted = repo.state.first { it.group("10") != null }
            assertEquals("Pro Sports", emitted.group("10")?.name)
            assertEquals("Favorites", emitted.group(ChannelGroupIds.FAVORITES)?.name)
            assertEquals("All", emitted.group(ChannelGroupIds.ALL)?.name)
        } finally {
            client.close()
        }
    }

    @Test
    fun `local first paint applies overrides without counting misses and 3 successful refreshes drop orphan`() = runTest {
        val localScope = "src:src-a"
        val cacheDao = FakeCacheDao()
        val overrideDao = FakeGroupOverrideDao()
        cacheDao.seedGroup(localScope, groupId = 101, sortIndex = 0, name = "Sports")
        cacheDao.seedGroup(localScope, groupId = 102, sortIndex = 1, name = "News")
        cacheDao.seedChannel(localScope, id = "-2", sortIndex = 0, number = 1.0, name = "One", groupId = 101)
        cacheDao.seedChannel(localScope, id = "-3", sortIndex = 1, number = 2.0, name = "Two", groupId = 102)
        overrideDao.upsert(LiveGroupOverrideEntity(localScope, groupId = 102, position = 0, displayName = "Top News"))
        overrideDao.upsert(LiveGroupOverrideEntity(localScope, groupId = 999, position = 1, displayName = "Gone"))

        var playlistEnabled = true
        val playlistBody =
            """
            #EXTM3U
            #EXTINF:-1 group-title="Sports",One
            https://example.invalid/1
            """.trimIndent()
        val writer =
            object : SourceWriter {
                override suspend fun replaceCatalog(
                    sourceId: SourceId,
                    channels: List<ParsedChannel>,
                    groups: List<String>,
                ) {
                    val s = "src:${sourceId.value}"
                    cacheDao.deleteChannels(s)
                    cacheDao.deleteGroups(s)
                    cacheDao.seedGroup(s, groupId = 101, sortIndex = 0, name = "Sports")
                    cacheDao.seedChannel(s, id = "-2", sortIndex = 0, number = 1.0, name = "One", groupId = 101)
                }

                override suspend fun stageProgrammes(sourceId: SourceId, batch: List<ParsedProgramme>) = Unit

                override suspend fun commitProgrammeSwap(
                    sourceId: SourceId,
                    matchedExternalIds: Set<String>,
                    nowMs: Long,
                ) = Unit

                override suspend fun clearProgrammeStaging(sourceId: SourceId) = Unit

                override suspend fun updateSourceMetadata(
                    sourceId: SourceId,
                    lastRefreshMs: Long?,
                    lastRefreshError: String?,
                    epgMatchedCount: Int?,
                    channelCount: Int?,
                ) = Unit
            }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo =
            LocalChannelRepository(
                sourceId = SourceId("src-a"),
                dao = cacheDao,
                importer = SourceImporter(ioDispatcher = dispatcher),
                writer = writer,
                fetcherFactory = {
                    object : SourceFetcher {
                        override suspend fun open(
                            url: String,
                            headers: Map<String, String>,
                        ): FetchResponse =
                            FetchResponse(
                                status = 200,
                                body = ByteArrayInputStream(playlistBody.toByteArray(Charsets.UTF_8)),
                                finalUrl = url,
                            )
                    }
                },
                configProvider = { id ->
                    SourceConfig(
                        id = id,
                        kind = SourceKind.M3U,
                        label = "Local",
                        playlistUrl = "https://example.invalid/list.m3u",
                        epgUrl = null,
                        credentialRef = null,
                        enabled = playlistEnabled,
                        headers = emptyMap(),
                        hideAdultGroups = false,
                        lastRefreshMs = null,
                        channelCount = 0,
                        createdAtMs = 0L,
                    )
                },
                ioDispatcher = dispatcher,
                groupOverrideDao = overrideDao,
            )

        // First paint applies overrides and does not count misses.
        val firstPaint = repo.state.first()
        assertEquals(listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "102", "101"), firstPaint.groups.map { it.id })
        assertEquals("Top News", firstPaint.group("102")?.name)
        assertNull(firstPaint.group("999"))
        assertEquals(0, overrideDao.get(localScope, 999)?.missedRefreshes)

        // Failed refresh does not count misses.
        playlistEnabled = false
        assertTrue(repo.refresh() is ChannelsRefreshResult.Failed)
        assertEquals(0, overrideDao.get(localScope, 999)?.missedRefreshes)

        // 3 successful refreshes drop orphan 999 (and 102, which is no longer in the playlist).
        playlistEnabled = true
        assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
        assertEquals(1, overrideDao.get(localScope, 999)?.missedRefreshes)
        assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
        assertEquals(2, overrideDao.get(localScope, 999)?.missedRefreshes)
        assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
        assertNull(overrideDao.get(localScope, 999))
        assertNull(overrideDao.get(localScope, 102))
    }

    @Test
    fun `reconcile preserves a rename landing between read and write`() = runTest {
        val dao = FakeGroupOverrideDao()
        val repo = GroupOverrideRepository(dao = dao, ioDispatcher = StandardTestDispatcher(testScheduler))
        dao.upsert(LiveGroupOverrideEntity(SCOPE, groupId = -7, position = 0, displayName = "Old Name"))

        dao.onAfterGetForScope = { repo.rename(SCOPE, -7, "New Name") }
        repo.reconcile(SCOPE, presentGroupIds = setOf(10), isRefreshCountable = true)

        val row = dao.get(SCOPE, -7)
        assertEquals("New Name", row?.displayName)
        assertEquals(0, row?.position)
        assertEquals(1, row?.missedRefreshes)
    }

    @Test
    fun `reconcile does not resurrect overrides cleared by resetAll between read and write`() = runTest {
        val dao = FakeGroupOverrideDao()
        val repo = GroupOverrideRepository(dao = dao, ioDispatcher = StandardTestDispatcher(testScheduler))
        dao.upsert(LiveGroupOverrideEntity(SCOPE, groupId = -7, position = 0, displayName = "Old Name"))
        dao.upsert(LiveGroupOverrideEntity(SCOPE, groupId = 10, position = 1, displayName = "Sports", missedRefreshes = 2))

        dao.onAfterGetForScope = { repo.resetAll(SCOPE) }
        repo.reconcile(SCOPE, presentGroupIds = setOf(10), isRefreshCountable = true)

        assertTrue(dao.getForScope(SCOPE).isEmpty())
    }

    @Test
    fun `reconcile chunks updates and deletes under SQLite bind limit`() = runTest {
        val dao = FakeGroupOverrideDao()
        val repo = GroupOverrideRepository(dao = dao, ioDispatcher = StandardTestDispatcher(testScheduler))
        dao.upsertAll(
            (1..1_050).map { id ->
                LiveGroupOverrideEntity(SCOPE, groupId = id, position = id, missedRefreshes = 0)
            },
        )

        repo.reconcile(SCOPE, presentGroupIds = emptySet(), isRefreshCountable = true)
        assertEquals(listOf(900, 150), dao.updateBatchSizes)

        repo.reconcile(SCOPE, presentGroupIds = emptySet(), isRefreshCountable = true)
        repo.reconcile(SCOPE, presentGroupIds = emptySet(), isRefreshCountable = true)
        assertEquals(listOf(900, 150), dao.deleteBatchSizes)
        assertTrue(dao.getForScope(SCOPE).isEmpty())
    }

    @Test
    fun `repeated 304 responses do not delete an override after a single missing 200`() = runTest {
        val cacheDao = FakeCacheDao()
        val overrideDao = FakeGroupOverrideDao()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        overrideDao.upsert(
            LiveGroupOverrideEntity(SCOPE, groupId = -7, position = 0, displayName = "Merged Away"),
        )
        overrideDao.upsert(
            LiveGroupOverrideEntity(SCOPE, groupId = 10, position = 1, displayName = "Pro Sports"),
        )

        var forceInitial304 = false
        var serverEtag = "e1"
        val client =
            HttpClient(MockEngine { request ->
                when (request.url.encodedPath) {
                    "/livetv/api/v1/channels" -> {
                        val ifNoneMatch = request.headers[HttpHeaders.IfNoneMatch]?.trim('"')
                        if (forceInitial304) {
                            forceInitial304 = false
                            respond("", HttpStatusCode.NotModified)
                        } else if (ifNoneMatch == serverEtag) {
                            respond("", HttpStatusCode.NotModified)
                        } else {
                            respond(
                                content = gatewayBody(etag = serverEtag, stale = false, includeMerged = false),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }

                    "/livetv/api/v1/me/favorites",
                    "/livetv/api/v1/me/channel-order",
                    -> respond(
                        content = """{"etag":"u1","channelIds":[]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )

                    else -> respond("", HttpStatusCode.NotFound)
                }
            }) {
                install(ContentNegotiation) { json(LiveTvJson) }
            }
        try {
            val api =
                LiveTvApi(
                    httpClient = client,
                    sessionProvider = FakeSessionProvider(),
                    baseUrlProvider = { "https://silo.example.invalid/livetv" },
                )
            val repo =
                ChannelRepository(
                    dao = cacheDao,
                    api = api,
                    sessionProvider = FakeSessionProvider(),
                    ioDispatcher = dispatcher,
                    clockMs = { 1_000L },
                    groupOverrideDao = overrideDao,
                )

            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertEquals(1, overrideDao.get(SCOPE, -7)?.missedRefreshes)

            repeat(4) {
                assertEquals(ChannelsRefreshResult.NotModified, repo.refresh())
            }
            assertEquals(1, overrideDao.get(SCOPE, -7)?.missedRefreshes)
            assertEquals("Merged Away", overrideDao.get(SCOPE, -7)?.displayName)

            // Retry path after a 304 on a blank cache token reconciles on the 200 retry.
            cacheDao.upsertMeta(cacheDao.getMeta(SCOPE)!!.copy(token = ""))
            forceInitial304 = true
            serverEtag = "e2"
            assertEquals(ChannelsRefreshResult.Updated, repo.refresh())
            assertEquals(2, overrideDao.get(SCOPE, -7)?.missedRefreshes)
        } finally {
            client.close()
        }
    }

    private fun virtualGroup(id: String, name: String, order: Int): ChannelGroupView =
        ChannelGroupView(id = id, name = name, order = order, isVirtual = true)

    private fun serverGroup(groupId: Int, name: String, order: Int): ChannelGroupView =
        ChannelGroupView(id = groupId.toString(), name = name, order = order, gatewayGroupId = groupId)

    private fun gatewayBody(
        etag: String,
        stale: Boolean,
        includeMerged: Boolean,
    ): String {
        val mergedGroup = if (includeMerged) """,{"id":-7,"name":"Merged","order":1}""" else ""
        val mergedChannel =
            if (includeMerged) """,{"id":2,"number":2.0,"name":"Two","groupId":-7}""" else ""
        return """
            {"etag":"$etag","stale":$stale,
             "groups":[{"id":10,"name":"Sports","order":0}$mergedGroup],
             "channels":[{"id":1,"number":1.0,"name":"One","groupId":10}$mergedChannel]}
        """.trimIndent()
    }

    private class FakeSessionProvider : SiloSessionProvider {
        override val activeServerUrl: Flow<String?> = MutableStateFlow("https://silo.example.invalid")
        override val sessionSignals: Flow<String?> = MutableStateFlow(SCOPE)

        override fun currentServerUrl(): String = "https://silo.example.invalid"

        override suspend fun currentAccessToken(): String? = "token-1"

        override suspend fun refreshAccessToken(failedToken: String?): String? = "token-1"
    }

    private class FakeGroupOverrideDao : GroupOverrideDao {
        private val rows = MutableStateFlow<List<LiveGroupOverrideEntity>>(emptyList())
        var onAfterGetForScope: (suspend () -> Unit)? = null
        val updateBatchSizes = mutableListOf<Int>()
        val deleteBatchSizes = mutableListOf<Int>()

        override fun observeForScope(scope: String): Flow<List<LiveGroupOverrideEntity>> =
            rows.map { list -> sortedForScope(list, scope) }

        override suspend fun getForScope(scope: String): List<LiveGroupOverrideEntity> {
            val snapshot = sortedForScope(rows.value, scope)
            val hook = onAfterGetForScope
            if (hook != null) {
                onAfterGetForScope = null
                hook()
            }
            return snapshot
        }

        override suspend fun get(scope: String, groupId: Int): LiveGroupOverrideEntity? =
            rows.value.firstOrNull { it.scope == scope && it.groupId == groupId }

        override suspend fun upsert(row: LiveGroupOverrideEntity) {
            rows.value = rows.value.filterNot { it.scope == row.scope && it.groupId == row.groupId } + row
        }

        override suspend fun upsertAll(rows: List<LiveGroupOverrideEntity>) {
            var current = this.rows.value
            for (row in rows) {
                current = current.filterNot { it.scope == row.scope && it.groupId == row.groupId } + row
            }
            this.rows.value = current
        }

        override suspend fun updateMissedRefreshes(
            scope: String,
            groupIds: List<Int>,
            missedRefreshes: Int,
        ) {
            updateBatchSizes.add(groupIds.size)
            val idSet = groupIds.toSet()
            rows.value =
                rows.value.map { row ->
                    if (row.scope == scope && row.groupId in idSet) {
                        row.copy(missedRefreshes = missedRefreshes)
                    } else {
                        row
                    }
                }
        }

        override suspend fun delete(scope: String, groupId: Int) {
            rows.value = rows.value.filterNot { it.scope == scope && it.groupId == groupId }
        }

        override suspend fun deleteOrphaned(
            scope: String,
            groupIds: List<Int>,
            minMissedRefreshes: Int,
        ) {
            deleteBatchSizes.add(groupIds.size)
            val idSet = groupIds.toSet()
            rows.value =
                rows.value.filterNot { row ->
                    row.scope == scope && row.groupId in idSet && row.missedRefreshes >= minMissedRefreshes
                }
        }

        override suspend fun deleteForScope(scope: String) {
            rows.value = rows.value.filterNot { it.scope == scope }
        }

        private fun sortedForScope(list: List<LiveGroupOverrideEntity>, scope: String): List<LiveGroupOverrideEntity> =
            list.filter { it.scope == scope }
                .sortedWith(compareBy({ if (it.position == null) 1 else 0 }, { it.position ?: 0 }, { it.groupId }))
    }

    private class FakeCacheDao : LiveCacheDao {
        private val metaFlow = MutableStateFlow<LiveCacheMeta?>(null)
        private val groupsFlow = MutableStateFlow<List<LiveGroupEntity>>(emptyList())
        private val channelsFlow = MutableStateFlow<List<LiveChannelEntity>>(emptyList())
        private val favoritesFlow = MutableStateFlow<List<LiveFavoriteEntity>>(emptyList())
        private val orderFlow = MutableStateFlow<List<LiveChannelOrderEntity>>(emptyList())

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
    }
}
