// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.favorites

import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.FavoriteListsDao
import app.grainwave.livetv.data.HiddenDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveFavListEntity
import app.grainwave.livetv.data.LiveFavListItemEntity
import app.grainwave.livetv.data.LiveHiddenEntity
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.ChannelsRefreshResult
import app.grainwave.livetv.repository.ChannelsState
import app.grainwave.livetv.repository.CompositeChannelSource
import app.grainwave.livetv.source.SourceCapabilities
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import app.grainwave.livetv.zap.ChannelNavigator
import app.grainwave.livetv.zap.RepositoryZapChannelSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [FavoriteListsRepository] and [CompositeChannelSource] virtual-group integration across
 * the Pro-to-free entitlement transition, hidden-channel filtering, custom-group zapping, and
 * stable per-source channel keying.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteListsProFallbackTest {
    @Test
    fun `Pro to free keeps lists readable and tunable read-only, rejects mutations, deletes nothing, and keeps built-in favorites working`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dao = FakeFavoriteListsDao()
            val entitlements = FakeEntitlements(initialPro = true)
            val hiddenChannels = HiddenChannels(dao = FakeHiddenDao(), scope = backgroundScope)
            val ch10 = gatewayChannel(id = "10", number = 10.0, name = "Alpha News", groupId = 100)
            val ch20 = gatewayChannel(id = "20", number = 20.0, name = "Beta Sports", groupId = 200)
            val ch30 = gatewayChannel(id = "30", number = 30.0, name = "Gamma Sports", groupId = 200)
            val ch40 = gatewayChannel(id = "40", number = 40.0, name = "Delta Movies", groupId = 300)
            val catalog = MutableStateFlow(listOf(ch10, ch20, ch30, ch40))
            val effectiveSource = MutableStateFlow(GATEWAY)

            val repository =
                FavoriteListsRepository(
                    dao = dao,
                    entitlements = entitlements,
                    hiddenChannels = hiddenChannels,
                    effectiveSourceId = effectiveSource,
                    channelsForSource = { catalog },
                    ioDispatcher = dispatcher,
                    clockMs = { 1_000L },
                )

            val gatewayDelegate =
                FakeGuideSource(
                    initialChannels = listOf(ch10, ch20, ch30, ch40),
                    initialFavoriteIds = listOf("10"),
                )
            val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
            preferences.setActiveSourceId(GATEWAY)
            val composite =
                CompositeChannelSource(
                    gateway = gatewayDelegate,
                    preferences = preferences,
                    hiddenChannels = hiddenChannels,
                    favoriteLists = repository,
                ) { FakeGuideSource(emptyList(), emptyList(), SourceCapabilities.LOCAL) }

            // Pro user creates an extra favorites list and a custom group, renames, reorders, and adds channels.
            val weekendId = (repository.createList("Weekend", FavoriteListKind.FAVORITES) as FavoriteListResult.Ok).value
            val sportsId = (repository.createList("Sports", FavoriteListKind.GROUP) as FavoriteListResult.Ok).value
            assertEquals(FavoriteListResult.Ok(Unit), repository.renameList(weekendId, "My Weekend"))
            assertEquals(FavoriteListResult.Ok(Unit), repository.reorderLists(listOf(sportsId, weekendId)))
            assertEquals(FavoriteListResult.Ok(Unit), repository.addChannel(sportsId, GATEWAY, "30"))
            assertEquals(FavoriteListResult.Ok(Unit), repository.addChannel(sportsId, GATEWAY, "10"))
            assertEquals(FavoriteListResult.Ok(Unit), repository.addChannel(sportsId, GATEWAY, "20"))
            assertEquals(FavoriteListResult.Ok(Unit), repository.reorderChannels(sportsId, GATEWAY, listOf("20", "30", "10")))
            assertEquals(FavoriteListResult.Ok(Unit), repository.addChannel(weekendId, ch10))

            val proViews = repository.channelLists.first { it.size == 2 }
            assertEquals(listOf(sportsId, weekendId), proViews.map { it.id })
            assertEquals(listOf("Sports", "My Weekend"), proViews.map { it.name })
            assertEquals(listOf(FavoriteListKind.GROUP, FavoriteListKind.FAVORITES), proViews.map { it.kind })
            assertTrue("lists are editable while Pro", proViews.none { it.isReadOnly })
            assertEquals(listOf("20", "30", "10"), proViews[0].channels.map { it.channelId })
            assertEquals(
                listOf(LiveChannel(20, "Beta Sports"), LiveChannel(30, "Gamma Sports"), LiveChannel(10, "Alpha News")),
                proViews[0].liveChannels,
            )

            val proState = composite.state.first { it.groups.any { g -> g.id == ChannelGroupIds.forList(sportsId) } }
            assertEquals(
                "built-in Favorites stays first, followed by extra lists/custom groups, then All and source groups",
                listOf(
                    ChannelGroupIds.FAVORITES,
                    ChannelGroupIds.forList(sportsId),
                    ChannelGroupIds.forList(weekendId),
                    ChannelGroupIds.ALL,
                    "100",
                    "200",
                    "300",
                ),
                proState.groups.map { it.id },
            )
            assertEquals((0 until proState.groups.size).toList(), proState.groups.map { it.order })

            // Pro ends: reads stay available (read-only), every mutation returns NeedsPro, nothing is deleted.
            entitlements.setPro(false)

            val freeViews = repository.channelLists.first { it.all { view -> view.isReadOnly } }
            assertEquals(listOf("Sports", "My Weekend"), freeViews.map { it.name })
            assertEquals(listOf("20", "30", "10"), freeViews[0].channels.map { it.channelId })
            assertEquals(listOf("10"), freeViews[1].channels.map { it.channelId })

            val freeState = composite.state.first { it.group(ChannelGroupIds.forList(sportsId))?.isReadOnly == true }
            val sportsGroup = freeState.group(ChannelGroupIds.forList(sportsId))
            assertNotNull(sportsGroup)
            assertTrue(sportsGroup!!.isVirtual)
            assertTrue(sportsGroup.isReadOnly)
            assertEquals(FavoriteListKind.GROUP, sportsGroup.listKind)
            assertEquals(listOf("20", "30", "10"), sportsGroup.channels.map { it.channelId })

            // Zapping inside the virtual custom group still follows its exact stored order after Pro ends.
            val navigator =
                ChannelNavigator(
                    RepositoryZapChannelSource(composite) { ChannelGroupIds.forList(sportsId) },
                )
            assertEquals(listOf("20", "30", "10"), navigator.channelIds())
            assertEquals("30", navigator.next("20")?.channelId)
            assertEquals("10", navigator.next("30")?.channelId)
            assertEquals("20", navigator.next("10")?.channelId)
            assertEquals("10", navigator.previous("20")?.channelId)

            // Every mutator returns NeedsPro and leaves DAO rows untouched.
            assertEquals(FavoriteListResult.NeedsPro, repository.createList("Blocked", FavoriteListKind.GROUP))
            assertEquals(FavoriteListResult.NeedsPro, repository.renameList(sportsId, "Blocked Rename"))
            assertEquals(FavoriteListResult.NeedsPro, repository.deleteList(sportsId))
            assertEquals(FavoriteListResult.NeedsPro, repository.reorderLists(listOf(weekendId, sportsId)))
            assertEquals(FavoriteListResult.NeedsPro, repository.addChannel(sportsId, GATEWAY, "40"))
            assertEquals(FavoriteListResult.NeedsPro, repository.addChannel(sportsId, ch40))
            assertEquals(FavoriteListResult.NeedsPro, repository.removeChannel(sportsId, GATEWAY, "20"))
            assertEquals(FavoriteListResult.NeedsPro, repository.removeChannel(sportsId, ch20))
            assertEquals(FavoriteListResult.NeedsPro, repository.reorderChannels(sportsId, GATEWAY, listOf("10", "20", "30")))
            assertEquals(FavoriteListResult.NeedsPro, repository.reorderChannels(sportsId, listOf("10", "20", "30")))

            assertEquals(listOf("Sports", "My Weekend"), dao.getLists().map { it.name })
            assertEquals(
                listOf("20", "30", "10"),
                dao.getItemsForListAndSource(sportsId, GATEWAY).map { it.channelKey },
            )
            assertEquals(
                listOf("10"),
                dao.getItemsForListAndSource(weekendId, GATEWAY).map { it.channelKey },
            )

            // Built-in first favorites list stays free and editable after Pro ends.
            assertTrue(composite.setFavorites(listOf("10", "30")))
            val afterFavToggle = composite.state.first { it.favoriteIds == setOf("10", "30") }
            assertEquals(
                listOf("10", "30"),
                afterFavToggle.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId },
            )
            assertEquals(
                "extra list channels remain untouched by built-in favorites writes",
                listOf("20", "30", "10"),
                afterFavToggle.channelsForGroup(ChannelGroupIds.forList(sportsId)).map { it.channelId },
            )
        }

    @Test
    fun `hidden channels and absent catalog channels are dropped at read time while rows stay stored`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dao = FakeFavoriteListsDao()
            val entitlements = FakeEntitlements(initialPro = true)
            val hiddenChannels = HiddenChannels(dao = FakeHiddenDao(), scope = backgroundScope)
            val ch10 = gatewayChannel(id = "10", number = 10.0, name = "Visible", groupId = 100)
            val ch20 = gatewayChannel(id = "20", number = 20.0, name = "Direct Hidden", groupId = 100)
            val ch30 = gatewayChannel(id = "30", number = 30.0, name = "Group Hidden", groupId = 200)
            val catalog = MutableStateFlow(listOf(ch10, ch20, ch30))
            val effectiveSource = MutableStateFlow(GATEWAY)

            val repository =
                FavoriteListsRepository(
                    dao = dao,
                    entitlements = entitlements,
                    hiddenChannels = hiddenChannels,
                    effectiveSourceId = effectiveSource,
                    channelsForSource = { catalog },
                    ioDispatcher = dispatcher,
                )
            val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
            preferences.setActiveSourceId(GATEWAY)
            val composite =
                CompositeChannelSource(
                    gateway = FakeGuideSource(listOf(ch10, ch20, ch30), emptyList()),
                    preferences = preferences,
                    hiddenChannels = hiddenChannels,
                    favoriteLists = repository,
                ) { FakeGuideSource(emptyList(), emptyList(), SourceCapabilities.LOCAL) }

            val listId = (repository.createList("Mix", FavoriteListKind.FAVORITES) as FavoriteListResult.Ok).value
            repository.addChannel(listId, GATEWAY, "10")
            repository.addChannel(listId, GATEWAY, "20")
            repository.addChannel(listId, GATEWAY, "30")
            repository.addChannel(listId, GATEWAY, "999")

            val initialView = repository.channelLists.first { it.singleOrNull()?.channels?.size == 3 }.single()
            assertEquals("absent channel 999 is dropped", listOf("10", "20", "30"), initialView.channels.map { it.channelId })

            hiddenChannels.hideChannel(GATEWAY, "20")
            hiddenChannels.hideGroup(GATEWAY, "200")

            val filteredView = repository.channelLists.first { it.single().channels.size == 1 }.single()
            assertEquals("directly hidden and hidden-group channels are dropped", listOf("10"), filteredView.channels.map { it.channelId })

            val groupId = ChannelGroupIds.forList(listId)
            val filteredState = composite.state.first { it.channelsForGroup(groupId).map { c -> c.channelId } == listOf("10") }
            assertEquals(listOf("10"), filteredState.channelsForGroup(groupId).map { it.channelId })
            assertEquals(listOf("10"), composite.channelsForGroup(groupId).map { it.channelId })

            assertEquals(
                "all four rows remain in storage so unhiding or catalog recovery restores them",
                listOf("10", "20", "30", "999"),
                dao.getItemsForListAndSource(listId, GATEWAY).map { it.channelKey },
            )

            hiddenChannels.unhideChannel(GATEWAY, "20")
            val restoredView = repository.channelLists.first { it.single().channels.size == 2 }.single()
            assertEquals(listOf("10", "20"), restoredView.channels.map { it.channelId })
        }

    @Test
    fun `local source items key by externalId and survive negative local channelId changes`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dao = FakeFavoriteListsDao()
            val entitlements = FakeEntitlements(initialPro = true)
            val hiddenChannels = HiddenChannels(dao = FakeHiddenDao(), scope = backgroundScope)
            val espn = localChannel(id = "-2", externalId = "ext-espn", name = "ESPN", groupId = 501)
            val cnn = localChannel(id = "-3", externalId = "ext-cnn", name = "CNN", groupId = 502)
            val localCatalog = MutableStateFlow(listOf(espn, cnn))
            val effectiveSource = MutableStateFlow(LOCAL_SOURCE)

            val repository =
                FavoriteListsRepository(
                    dao = dao,
                    entitlements = entitlements,
                    hiddenChannels = hiddenChannels,
                    effectiveSourceId = effectiveSource,
                    channelsForSource = { localCatalog },
                    ioDispatcher = dispatcher,
                )

            val listId = (repository.createList("Local Picks", FavoriteListKind.GROUP) as FavoriteListResult.Ok).value
            assertEquals(FavoriteListResult.Ok(Unit), repository.addChannel(listId, espn))
            assertEquals(FavoriteListResult.Ok(Unit), repository.addChannel(listId, cnn))

            assertEquals(
                "local membership is keyed by externalId, never negative local channelId",
                listOf("ext-espn", "ext-cnn"),
                dao.getItemsForListAndSource(listId, LOCAL_SOURCE).map { it.channelKey },
            )

            val reallocatedEspn = espn.copy(channelId = "-42")
            localCatalog.value = listOf(reallocatedEspn, cnn)

            val resolved =
                repository.channelLists.first {
                    it.singleOrNull()?.channels?.firstOrNull()?.channelId == "-42"
                }.single()
            assertEquals(listOf("-42", "-3"), resolved.channels.map { it.channelId })
            assertFalse(resolved.isReadOnly)
        }

    private fun gatewayChannel(
        id: String,
        number: Double,
        name: String,
        groupId: Int,
    ): LiveChannelEntity =
        LiveChannelEntity(
            scope = GATEWAY,
            channelId = id,
            sortIndex = number.toInt(),
            number = number,
            name = name,
            groupId = groupId,
        )

    private fun localChannel(
        id: String,
        externalId: String,
        name: String,
        groupId: Int,
    ): LiveChannelEntity =
        LiveChannelEntity(
            scope = "src:$LOCAL_SOURCE",
            channelId = id,
            sortIndex = 0,
            number = null,
            name = name,
            groupId = groupId,
            externalId = externalId,
            streamRef = "https://stream.example.invalid/$externalId",
        )

    private companion object {
        val GATEWAY: String = SourceId.GATEWAY.value
        const val LOCAL_SOURCE: String = "src-m3u"
    }
}

private class FakeEntitlements(initialPro: Boolean) : Entitlements {
    private val _isPro = MutableStateFlow(initialPro)
    override val isPro: StateFlow<Boolean> = _isPro

    fun setPro(pro: Boolean) {
        _isPro.value = pro
    }
}

private class FakeFavoriteListsDao : FavoriteListsDao {
    private var nextId: Long = 1L
    private val lists = MutableStateFlow<List<LiveFavListEntity>>(emptyList())
    private val items = MutableStateFlow<List<LiveFavListItemEntity>>(emptyList())

    override fun observeLists(): Flow<List<LiveFavListEntity>> =
        lists.map { rows -> rows.sortedWith(compareBy<LiveFavListEntity> { it.position }.thenBy { it.id }) }

    override fun observeItemsForSource(sourceId: String): Flow<List<LiveFavListItemEntity>> =
        items.map { rows ->
            rows
                .filter { it.sourceId == sourceId }
                .sortedWith(
                    compareBy<LiveFavListItemEntity> { it.listId }
                        .thenBy { it.position }
                        .thenBy { it.channelKey },
                )
        }

    override suspend fun getLists(): List<LiveFavListEntity> =
        lists.value.sortedWith(compareBy<LiveFavListEntity> { it.position }.thenBy { it.id })

    override suspend fun getList(listId: Long): LiveFavListEntity? = lists.value.firstOrNull { it.id == listId }

    override suspend fun maxListPosition(): Int? = lists.value.maxOfOrNull { it.position }

    override suspend fun getItemsForListAndSource(
        listId: Long,
        sourceId: String,
    ): List<LiveFavListItemEntity> =
        items.value
            .filter { it.listId == listId && it.sourceId == sourceId }
            .sortedWith(compareBy<LiveFavListItemEntity> { it.position }.thenBy { it.channelKey })

    override suspend fun insertList(list: LiveFavListEntity): Long {
        val id = if (list.id == 0L) nextId++ else list.id
        lists.value = lists.value + list.copy(id = id)
        return id
    }

    override suspend fun renameList(
        listId: Long,
        name: String,
    ): Int {
        var updated = 0
        lists.value =
            lists.value.map { row ->
                if (row.id == listId) {
                    updated++
                    row.copy(name = name)
                } else {
                    row
                }
            }
        return updated
    }

    override suspend fun deleteList(listId: Long): Int {
        val before = lists.value.size
        lists.value = lists.value.filterNot { it.id == listId }
        items.value = items.value.filterNot { it.listId == listId }
        return before - lists.value.size
    }

    override suspend fun updateListPosition(
        listId: Long,
        position: Int,
    ) {
        lists.value = lists.value.map { row -> if (row.id == listId) row.copy(position = position) else row }
    }

    override suspend fun insertItem(item: LiveFavListItemEntity) {
        val exists =
            items.value.any {
                it.listId == item.listId && it.sourceId == item.sourceId && it.channelKey == item.channelKey
            }
        if (!exists) items.value = items.value + item
    }

    override suspend fun deleteItem(
        listId: Long,
        sourceId: String,
        channelKey: String,
    ): Int {
        val before = items.value.size
        items.value =
            items.value.filterNot {
                it.listId == listId && it.sourceId == sourceId && it.channelKey == channelKey
            }
        return before - items.value.size
    }

    override suspend fun updateItemPosition(
        listId: Long,
        sourceId: String,
        channelKey: String,
        position: Int,
    ) {
        items.value =
            items.value.map { row ->
                if (row.listId == listId && row.sourceId == sourceId && row.channelKey == channelKey) {
                    row.copy(position = position)
                } else {
                    row
                }
            }
    }
}

private class FakeHiddenDao : HiddenDao {
    private val rows = MutableStateFlow<List<LiveHiddenEntity>>(emptyList())

    override fun observeAll(): Flow<List<LiveHiddenEntity>> = rows

    override suspend fun getAll(): List<LiveHiddenEntity> = rows.value

    override suspend fun getForSource(sourceId: String): List<LiveHiddenEntity> =
        rows.value.filter { it.sourceId == sourceId }

    override suspend fun insert(row: LiveHiddenEntity) {
        val exists = rows.value.any { it.sourceId == row.sourceId && it.kind == row.kind && it.key == row.key }
        if (!exists) rows.value = rows.value + row
    }

    override suspend fun insertAll(rows: List<LiveHiddenEntity>) {
        for (row in rows) insert(row)
    }

    override suspend fun delete(
        sourceId: String,
        kind: String,
        key: String,
    ) {
        this.rows.value = this.rows.value.filterNot { it.sourceId == sourceId && it.kind == kind && it.key == key }
    }

    override suspend fun deleteForSource(sourceId: String) {
        rows.value = rows.value.filterNot { it.sourceId == sourceId }
    }

    override suspend fun deleteAll() {
        rows.value = emptyList()
    }
}

private class FakeGuideSource(
    initialChannels: List<LiveChannelEntity>,
    initialFavoriteIds: List<String>,
    private val capabilities: SourceCapabilities = SourceCapabilities.GATEWAY,
) : GuideChannelSource {
    private val channels = initialChannels
    private val stateFlow = MutableStateFlow(buildState(initialFavoriteIds))

    override val state: Flow<ChannelsState> = stateFlow

    override fun channelsForGroup(groupId: String): List<LiveChannelEntity> =
        stateFlow.value.channelsForGroup(groupId)

    override suspend fun setFavorites(channelIds: List<String>): Boolean {
        stateFlow.value = buildState(channelIds)
        return true
    }

    override suspend fun refresh(): ChannelsRefreshResult = ChannelsRefreshResult.Updated

    private fun buildState(favoriteIds: List<String>): ChannelsState {
        val byId = channels.associateBy { it.channelId }
        val favoriteChannels = favoriteIds.mapNotNull { byId[it] }
        val groupIds = channels.map { it.groupId }.distinct().sorted()
        val groups =
            buildList {
                add(
                    ChannelGroupView(
                        id = ChannelGroupIds.FAVORITES,
                        name = "Favorites",
                        order = size,
                        channels = favoriteChannels,
                        isVirtual = true,
                    ),
                )
                add(
                    ChannelGroupView(
                        id = ChannelGroupIds.ALL,
                        name = "All",
                        order = size,
                        channels = channels,
                        isVirtual = true,
                    ),
                )
                for (groupId in groupIds) {
                    add(
                        ChannelGroupView(
                            id = groupId.toString(),
                            name = "Group $groupId",
                            order = size,
                            channels = channels.filter { it.groupId == groupId },
                            gatewayGroupId = groupId,
                        ),
                    )
                }
            }
        return ChannelsState(
            groups = groups,
            channels = channels,
            favoriteIds = favoriteChannels.mapTo(LinkedHashSet()) { it.channelId },
            capabilities = capabilities,
        )
    }
}
