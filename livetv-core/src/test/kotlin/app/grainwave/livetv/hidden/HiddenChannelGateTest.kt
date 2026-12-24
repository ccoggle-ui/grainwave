// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.hidden

import androidx.media3.common.Player
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.data.HiddenDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveHiddenEntity
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LivePlayerEngine
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.player.LiveStreamIssue
import app.grainwave.livetv.player.LiveStreamSource
import app.grainwave.livetv.player.MultiViewPlayerPool
import app.grainwave.livetv.player.MultiViewTileState
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.ChannelsState
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM unit tests for [HiddenChannels], [HiddenChannelGate], pure catalog/search filtering, and
 * playback refusal in [LivePlayerController] and [MultiViewPlayerPool].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HiddenChannelGateTest {
    @Before
    fun setUp() {
        LivePerf.markMatcher = { _, _ -> true }
    }

    @After
    fun tearDown() {
        LivePerf.resetForTest()
    }

    @Test
    fun `hidden channel is refused for gateway and local sources`() = runTest {
        val dao = FakeHiddenDao()
        val hiddenChannels = HiddenChannels(dao = dao, scope = backgroundScope)
        val lookup =
            FakeHiddenChannelLookup(
                mapOf(
                    42 to ResolvedChannelIdentity(GATEWAY, channelKey = "42", groupId = 10),
                    -2 to ResolvedChannelIdentity(LOCAL_A, channelKey = "ext-local-2", groupId = 101),
                    -9 to ResolvedChannelIdentity(LOCAL_B, channelKey = "ext-local-2", groupId = 101),
                ),
            )
        val gate = HiddenChannelGate(hiddenChannels = hiddenChannels, lookup = lookup)

        hiddenChannels.hideChannel(GATEWAY, "42")
        hiddenChannels.hideChannel(LOCAL_A, "ext-local-2")

        assertFalse("hidden gateway channel is refused", gate.allows(LiveChannel(42, "Gateway 42")))
        assertFalse("hidden local channel is refused", gate.allows(LiveChannel(-2, "Local 2")))
        assertTrue(
            "same externalId in a different local source stays allowed",
            gate.allows(LiveChannel(-9, "Other Source 2")),
        )
    }

    @Test
    fun `channel in a hidden group is refused`() = runTest {
        val dao = FakeHiddenDao()
        val hiddenChannels = HiddenChannels(dao = dao, scope = backgroundScope)
        val lookup =
            FakeHiddenChannelLookup(
                mapOf(
                    50 to ResolvedChannelIdentity(GATEWAY, channelKey = "50", groupId = 7),
                    -5 to ResolvedChannelIdentity(LOCAL_A, channelKey = "ext-local-5", groupId = 202),
                ),
            )
        val gate = HiddenChannelGate(hiddenChannels = hiddenChannels, lookup = lookup)

        hiddenChannels.hideGroup(GATEWAY, "7")
        hiddenChannels.hideGroup(LOCAL_A, "202")

        assertFalse("gateway channel in hidden group is refused", gate.allows(LiveChannel(50)))
        assertFalse("local channel in hidden group is refused", gate.allows(LiveChannel(-5)))
    }

    @Test
    fun `visible channel is allowed`() = runTest {
        val dao = FakeHiddenDao()
        val hiddenChannels = HiddenChannels(dao = dao, scope = backgroundScope)
        val lookup =
            FakeHiddenChannelLookup(
                mapOf(
                    42 to ResolvedChannelIdentity(GATEWAY, channelKey = "42", groupId = 10),
                    43 to ResolvedChannelIdentity(GATEWAY, channelKey = "43", groupId = 11),
                    -3 to ResolvedChannelIdentity(LOCAL_A, channelKey = "ext-local-3", groupId = 101),
                ),
            )
        val gate = HiddenChannelGate(hiddenChannels = hiddenChannels, lookup = lookup)

        hiddenChannels.hideChannel(GATEWAY, "42")
        hiddenChannels.hideGroup(GATEWAY, "99")
        hiddenChannels.hideChannel(LOCAL_A, "ext-other")

        assertTrue(gate.allows(LiveChannel(43, "Visible Gateway")))
        assertTrue(gate.allows(LiveChannel(-3, "Visible Local")))
    }

    @Test
    fun `unknown channel not in any cache yet is allowed`() = runTest {
        val dao = FakeHiddenDao()
        val hiddenChannels = HiddenChannels(dao = dao, scope = backgroundScope)
        val lookup = FakeHiddenChannelLookup(emptyMap())
        val gate = HiddenChannelGate(hiddenChannels = hiddenChannels, lookup = lookup)

        hiddenChannels.hideGroup(GATEWAY, "7")
        hiddenChannels.hideGroup(LOCAL_A, "101")
        hiddenChannels.hideChannel(GATEWAY, "42")

        assertTrue("unknown gateway channel is allowed", gate.allows(LiveChannel(999)))
        assertTrue("unmapped local negative id is allowed", gate.allows(LiveChannel(-77)))
    }

    @Test
    fun `unhiding a channel or group makes it allowed again`() = runTest {
        val dao = FakeHiddenDao()
        val hiddenChannels = HiddenChannels(dao = dao, scope = backgroundScope)
        val lookup =
            FakeHiddenChannelLookup(
                mapOf(
                    42 to ResolvedChannelIdentity(GATEWAY, channelKey = "42", groupId = 10),
                    -4 to ResolvedChannelIdentity(LOCAL_A, channelKey = "ext-local-4", groupId = 202),
                ),
            )
        val gate = HiddenChannelGate(hiddenChannels = hiddenChannels, lookup = lookup)

        hiddenChannels.hideChannel(GATEWAY, "42")
        hiddenChannels.hideGroup(LOCAL_A, "202")
        assertFalse(gate.allows(LiveChannel(42)))
        assertFalse(gate.allows(LiveChannel(-4)))

        hiddenChannels.unhideChannel(GATEWAY, "42")
        hiddenChannels.unhideGroup(LOCAL_A, "202")
        assertTrue("unhidden channel is allowed again", gate.allows(LiveChannel(42)))
        assertTrue("channel in unhidden group is allowed again", gate.allows(LiveChannel(-4)))
    }

    @Test
    fun `filterChannelsState and filterGroupChannels remove hidden channels and hidden groups`() {
        val ch1 = localChannel(id = "-2", externalId = "ext-1", name = "News One", groupId = 101)
        val ch2 = localChannel(id = "-3", externalId = "ext-2", name = "News Two", groupId = 101)
        val ch3 = localChannel(id = "-4", externalId = "ext-3", name = "Sports One", groupId = 102)
        val ch4 = localChannel(id = "-5", externalId = "ext-4", name = "Sports Two", groupId = 102)
        val state =
            ChannelsState(
                groups =
                    listOf(
                        ChannelGroupView(
                            id = ChannelGroupIds.FAVORITES,
                            name = "Favorites",
                            order = 0,
                            channels = listOf(ch1, ch2, ch3),
                            isVirtual = true,
                        ),
                        ChannelGroupView(
                            id = ChannelGroupIds.ALL,
                            name = "All",
                            order = 1,
                            channels = listOf(ch1, ch2, ch3, ch4),
                            isVirtual = true,
                        ),
                        ChannelGroupView(
                            id = "101",
                            name = "News",
                            order = 2,
                            channels = listOf(ch1, ch2),
                            gatewayGroupId = 101,
                        ),
                        ChannelGroupView(
                            id = "102",
                            name = "Sports",
                            order = 3,
                            channels = listOf(ch3, ch4),
                            gatewayGroupId = 102,
                        ),
                    ),
                channels = listOf(ch1, ch2, ch3, ch4),
                favoriteIds = setOf("-2", "-3", "-4"),
            )
        val hidden =
            HiddenSet(
                channelsBySource = mapOf(LOCAL_A to setOf("ext-2")),
                groupsBySource = mapOf(LOCAL_A to setOf("102")),
            )

        val filtered = filterChannelsState(state = state, sourceId = LOCAL_A, hidden = hidden)

        assertEquals(listOf("-2"), filtered.channels.map { it.channelId })
        assertEquals(listOf(ChannelGroupIds.FAVORITES, ChannelGroupIds.ALL, "101"), filtered.groups.map { it.id })
        assertNull("hidden group is dropped", filtered.group("102"))
        assertEquals(listOf("-2"), filtered.channelsForGroup(ChannelGroupIds.FAVORITES).map { it.channelId })
        assertEquals(listOf("-2"), filtered.channelsForGroup(ChannelGroupIds.ALL).map { it.channelId })
        assertEquals(listOf("-2"), filtered.channelsForGroup("101").map { it.channelId })
        assertEquals(setOf("-2"), filtered.favoriteIds)

        assertEquals(
            "channelsForGroup drops hidden channels in a visible group",
            listOf("-2"),
            filterGroupChannels(LOCAL_A, "101", listOf(ch1, ch2), hidden).map { it.channelId },
        )
        assertTrue(
            "channelsForGroup returns empty for a hidden group",
            filterGroupChannels(LOCAL_A, "102", listOf(ch3, ch4), hidden).isEmpty(),
        )
    }

    @Test
    fun `hiding wins over sports-only`() {
        fun channel(id: String, groupId: Int) =
            LiveChannelEntity(
                scope = "srv",
                channelId = id,
                sortIndex = 0,
                number = id.toDouble(),
                name = "Channel $id",
                groupId = groupId,
            )
        val games = listOf(channel("901", 90), channel("902", 90))
        val hiddenGroup = listOf(channel("950", 91))
        val state =
            ChannelsState(
                groups = listOf(ChannelGroupView(ChannelGroupIds.ALL, "All", order = 0, isVirtual = true)),
                channels = games + hiddenGroup,
                sportsOnlyGroups =
                    listOf(
                        ChannelGroupView("91", "Hidden", order = 0, channels = hiddenGroup, gatewayGroupId = 91),
                        ChannelGroupView("90", "Games", order = 1, channels = games, gatewayGroupId = 90),
                    ),
            )
        val hidden =
            HiddenSet(
                channelsBySource = mapOf(GATEWAY to setOf("902")),
                groupsBySource = mapOf(GATEWAY to setOf("91")),
            )

        val filtered = filterChannelsState(state = state, sourceId = GATEWAY, hidden = hidden)

        assertEquals(listOf("90"), filtered.sportsOnlyGroups.map { it.id })
        assertEquals(listOf("901"), filtered.sportsOnlyGroups.single().channels.map { it.channelId })
        assertEquals(listOf("901"), filtered.channels.map { it.channelId })
    }

    @Test
    fun `filterGatewaySearchResponse drops hidden channels and programme hits on hidden channels`() {
        val visible = ChannelDto(id = 10, name = "Visible", groupId = 1)
        val hiddenByKey = ChannelDto(id = 20, name = "Hidden Direct", groupId = 1)
        val hiddenByGroup = ChannelDto(id = 30, name = "Hidden Group", groupId = 9)
        val programme = GuideProgrammeDto(id = "p1", start = "2026-01-01T10:00:00Z", end = "2026-01-01T11:00:00Z", title = "Show")
        val response =
            SearchResponse(
                channels = listOf(visible, hiddenByKey, hiddenByGroup),
                programmes =
                    listOf(
                        SearchProgrammeHitDto(channelId = 10, programme = programme),
                        SearchProgrammeHitDto(channelId = 20, programme = programme),
                        SearchProgrammeHitDto(channelId = 30, programme = programme),
                        SearchProgrammeHitDto(channelId = 40, programme = programme),
                    ),
            )
        val hidden =
            HiddenSet(
                channelsBySource = mapOf(GATEWAY to setOf("20")),
                groupsBySource = mapOf(GATEWAY to setOf("9")),
            )

        val filtered =
            filterGatewaySearchResponse(
                response = response,
                hidden = hidden,
                extraGroupIds = mapOf(40 to 9),
            )

        assertEquals(listOf(10), filtered.channels.map { it.id })
        assertEquals(listOf(10), filtered.programmes.map { it.channelId })
    }

    @Test
    fun `LivePlayerController refuses hidden channel and MultiViewPlayerPool blanks hidden tile`() = runTest {
        val job = Job()
        val scope = CoroutineScope(job + UnconfinedTestDispatcher(testScheduler))
        try {
            val dao = FakeHiddenDao()
            val hiddenChannels = HiddenChannels(dao = dao, scope = scope)
            hiddenChannels.hideChannel(GATEWAY, "42")
            val gate =
                HiddenChannelGate(
                    hiddenChannels = hiddenChannels,
                    lookup =
                        FakeHiddenChannelLookup(
                            mapOf(
                                42 to ResolvedChannelIdentity(GATEWAY, "42", groupId = 1),
                                43 to ResolvedChannelIdentity(GATEWAY, "43", groupId = 1),
                            ),
                        ),
                )
            val streamSource = RecordingStreamSource()
            val engine = RecordingPlayerEngine()
            val controller =
                LivePlayerController(
                    streamSource = streamSource,
                    engine = engine,
                    scope = scope,
                    profileGate = FakeLiveTvProfileGate(),
                    hiddenGate = gate,
                )

            controller.tune(LiveChannel(42, "Blocked"))

            assertEquals(LiveState.Error(LiveChannel(42, "Blocked"), LiveErrorKind.ChannelHidden), controller.state.value)
            assertTrue("stream was never issued for hidden channel", streamSource.requested.isEmpty())
            assertTrue("engine was never prepared for hidden channel", engine.prepared.isEmpty())

            // Recording playback is never gated by hidden channels.
            controller.playRecording(title = "DVR Show", url = "https://gateway.test/rec.m3u8", hls = true)
            assertEquals(listOf("https://gateway.test/rec.m3u8"), engine.prepared)

            val tileEngines = mutableListOf<RecordingPlayerEngine>()
            val tileStreams = RecordingStreamSource()
            val pool =
                MultiViewPlayerPool(
                    maxTiles = 2,
                    engineFactory = { RecordingPlayerEngine().also { tileEngines += it } },
                    controllerFactory = { tileEngine ->
                        LivePlayerController(
                            streamSource = tileStreams,
                            engine = tileEngine,
                            scope = scope,
                            profileGate = FakeLiveTvProfileGate(),
                            hiddenGate = gate,
                        )
                    },
                    scope = scope,
                    hiddenGate = gate,
                )

            pool.tune(0, LiveChannel(42, "Blocked"))
            pool.tune(1, LiveChannel(43, "Visible"))

            assertEquals("hidden tile stays blank/idle", MultiViewTileState.Idle, pool.state(0).value)
            assertEquals(MultiViewTileState.Tuning(LiveChannel(43, "Visible")), pool.state(1).value)
            assertEquals(listOf(43), tileStreams.requested)
            assertTrue("hidden tile engine was never prepared", tileEngines[0].prepared.isEmpty())
            assertEquals(1, tileEngines[1].prepared.size)
        } finally {
            job.cancel()
        }
    }

    private fun localChannel(
        id: String,
        externalId: String,
        name: String,
        groupId: Int,
    ): LiveChannelEntity =
        LiveChannelEntity(
            scope = "src:$LOCAL_A",
            channelId = id,
            sortIndex = 0,
            number = null,
            name = name,
            groupId = groupId,
            externalId = externalId,
            streamRef = "http://stream.example.invalid/$externalId",
        )

    private companion object {
        val GATEWAY: String = SourceId.GATEWAY.value
        const val LOCAL_A: String = "src-a"
        const val LOCAL_B: String = "src-b"
    }
}

internal class FakeHiddenDao : HiddenDao {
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

    override suspend fun replaceAll(rows: List<LiveHiddenEntity>) {
        this.rows.value = rows.toList()
    }
}

private class FakeHiddenChannelLookup(
    private val entries: Map<Int, ResolvedChannelIdentity>,
) : HiddenChannelLookup {
    override suspend fun resolve(channel: LiveChannel): ResolvedChannelIdentity? = entries[channel.id]
}

private class RecordingStreamSource : LiveStreamSource {
    val requested = mutableListOf<Int>()

    override suspend fun issue(channelId: Int): LiveStreamIssue {
        requested += channelId
        return LiveStreamIssue.Issued("https://gateway.test/stream/$channelId.ts")
    }
}

private class RecordingPlayerEngine : LivePlayerEngine {
    override val player: Player? = null
    val prepared = mutableListOf<String>()

    override fun prepare(url: String) {
        prepared += url
    }

    override fun play() = Unit

    override fun stop() = Unit

    override fun clearMediaItems() = Unit

    override fun release() = Unit

    override fun addListener(listener: LivePlayerEngine.Listener) = Unit

    override fun removeListener(listener: LivePlayerEngine.Listener) = Unit
}
