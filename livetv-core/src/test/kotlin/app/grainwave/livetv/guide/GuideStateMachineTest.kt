// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.ChannelsRefreshResult
import app.grainwave.livetv.repository.ChannelsState
import java.util.Collections
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW_UTC = "2026-12-03T18:17:00Z"
private const val FUTURE_START = "2026-12-03T19:00:00Z"
private const val FUTURE_END = "2026-12-03T20:00:00Z"
private const val AIRING_START = "2026-12-03T18:00:00Z"
private const val AIRING_END = "2026-12-03T19:00:00Z"
private const val PREFETCHED_START = "2026-12-03T12:00:00Z"
private const val EARLIER_WINDOW_START = "2026-12-03T09:00:00Z"
private const val EARLIER_MERGED_START = "2026-12-03T06:00:00Z"

/**
 * Virtual-time budget for a state or request the test asserts must arrive. Bounded so a window the
 * machine never loads fails on its own assertion instead of runTest's 60 s watchdog reporting a
 * coroutine that "never completed".
 */
private const val AWAIT_MS = 5_000L

class GuideStateMachineTest {

    @Test
    fun `initial load aligns the window to 30 minutes and exposes the selected group rows`() = runTest {
        val fixture = Fixture(this)

        val state = fixture.machine.state.first {
            !it.isLoading && it.programmesByChannel.containsKey(2)
        }

        assertEquals(parseGuideInstantMs("2026-12-03T18:00:00Z"), state.windowStartUtcMs)
        assertEquals(ChannelGroupIds.ALL, state.selectedGroupId)
        assertEquals(listOf("1", "2", "3"), state.channels.map { it.channelId })
    }

    @Test
    fun `selecting a group resets focus and keeps only that group's programmes`() = runTest {
        val fixture = Fixture(this)
        fixture.machine.state.first { it.programmesByChannel.containsKey(2) }

        fixture.machine.selectGroup("10")

        val state = fixture.machine.state.first {
            it.selectedGroupId == "10" && it.programmesByChannel.containsKey(1)
        }
        assertEquals(listOf("1", "3"), state.channels.map { it.channelId })
        assertEquals(GuideFocus(row = 0, column = 0), state.focusedPosition)
        assertFalse("group 10 must not expose channel 2 programmes", state.programmesByChannel.containsKey(2))
    }

    @Test
    fun `favorite toggles write the whole list, appending new ids and dropping removed ones`() = runTest {
        val fixture = Fixture(this)
        fixture.machine.state.first { it.groups.isNotEmpty() }

        fixture.machine.toggleFavorite("2")
        fixture.source.writes.first { it.isNotEmpty() }
        assertEquals(listOf("3", "1", "2"), fixture.source.writes.value[0])

        fixture.machine.toggleFavorite("1")
        fixture.source.writes.first { it.size == 2 }
        assertEquals("removing drops the id and keeps the rest in order", listOf("3"), fixture.source.writes.value[1])
    }

    @Test
    fun `activating a future programme requests a reminder and an airing one tunes`() = runTest {
        val fixture = Fixture(this)
        val channel = fixture.channel(2)

        fixture.machine.activateProgramme(channel, programme(id = "later", start = FUTURE_START, end = FUTURE_END))
        fixture.machine.activateProgramme(channel, programme(id = "now", start = AIRING_START, end = AIRING_END))

        val events = fixture.sink.events.first { it.size == 2 }
        assertEquals(listOf("reminder:2:later", "tune:2"), events)
    }

    @Test
    fun `full custom order replaces only the edited group's segment`() = runTest {
        val fixture = Fixture(this)
        fixture.machine.state.first { it.groups.isNotEmpty() }

        val order = fixture.machine.fullCustomOrder(editedGroupId = "10", editedIds = listOf("3", "1"))

        assertEquals(listOf("3", "1", "2"), order)
    }

    @Test
    fun `full custom order keeps a sports-only group's saved order`() = runTest {
        val fixture = Fixture(this)
        fixture.publishSportsOnly("10") { group -> group.copy(channels = group.channels.reversed()) }
        fixture.machine.state.first { it.sportsOnlyGroups.isNotEmpty() }

        assertEquals(listOf("2", "3", "1"), fixture.machine.fullCustomOrder(editedGroupId = "20", editedIds = listOf("2")))
        assertEquals(
            "a sports-only group reordered from a favorite takes the edited ids",
            listOf("2", "1", "3"),
            fixture.machine.fullCustomOrder(editedGroupId = "10", editedIds = listOf("1", "3")),
        )
    }

    @Test
    fun `a selected group that becomes sports-only falls back to All and stays reachable by id`() = runTest {
        val fixture = Fixture(this)
        fixture.machine.state.first { it.groups.isNotEmpty() }
        fixture.machine.selectGroup("10")

        fixture.publishSportsOnly("10")

        val state = fixture.machine.state.first { it.sportsOnlyGroups.isNotEmpty() }
        assertEquals(ChannelGroupIds.ALL, state.selectedGroupId)
        assertEquals(listOf("2"), state.channels.map { it.channelId })
        assertFalse(state.groups.any { it.id == "10" })
        assertEquals("the banner still names a playing channel", "Channel 1", state.findChannel("1")?.name)
        assertEquals("Channel 2", state.findChannel("2")?.name)

        fixture.machine.selectGroup("10")
        assertEquals("a sports-only group cannot be selected", ChannelGroupIds.ALL, fixture.machine.state.value.selectedGroupId)
    }

    @Test
    fun `setting the window start aligns it and fetches the new window`() = runTest {
        val fixture = Fixture(this)
        fixture.machine.state.first { it.programmesByChannel.containsKey(2) }
        // 03:00 the next day, asked for 17 min late so the alignment has something to do. The 18:00
        // load already prefetched 12:00..00:00, and the guide fetches whole 3-hour windows, so only
        // a start outside that radius makes the new window an actual request.
        val target = parseGuideInstantMs("2026-12-04T03:00:00Z")!!
        val windowStart = formatGuideInstantUtc(guideWindowStartUtcMs(target))

        fixture.machine.setWindowStart(target + 17 * 60_000L)

        val state = withTimeout(AWAIT_MS) { fixture.machine.state.first { it.windowStartUtcMs == target } }
        assertEquals(target, state.windowStartUtcMs)
        val starts = withTimeout(AWAIT_MS) { fixture.fetcher.starts.first { windowStart in it } }
        assertTrue("expected a request for the $windowStart window", starts.contains(windowStart))
    }

    /**
     * A merge that inserts earlier programmes shifts the airing programme's index. The initial now focus must
     * take the column from the machine's list at the moment it moves, so it lands on the airing programme.
     * The device symptom was a column read from a stale snapshot, which after the merge named the neighbour.
     */
    @Test
    fun `initial now focus lands on the airing programme after a merge inserts an earlier one`() = runTest {
        val fixture = Fixture(this)
        val loaded = awaitLoadedAiringRow(fixture)
        val airingBefore = loaded.indexOfFirst { it.start == AIRING_START }

        fixture.machine.setWindowStart(parseGuideInstantMs(EARLIER_WINDOW_START)!!)
        val merged = withTimeout(AWAIT_MS) {
            fixture.machine.state.first { state ->
                state.programmesByChannel[1].orEmpty().any { it.start == EARLIER_MERGED_START }
            }
        }.programmesByChannel.getValue(1)
        val airingAfter = merged.indexOfFirst { it.start == AIRING_START }
        assertTrue("the merge must shift the airing programme's index", airingBefore != airingAfter)

        val column = fixture.machine.focusAiringProgramme(row = 0, nowMs = parseGuideInstantMs(NOW_UTC)!!)

        assertEquals(airingAfter, column)
        val focused = fixture.machine.state.value
        assertEquals(GuideFocus(row = 0, column = airingAfter), focused.focusedPosition)
        assertEquals(AIRING_START, focused.focusedProgramme?.start)
    }

    /** Once the user has moved focus, the initial now move must not pull it back to the airing programme. */
    @Test
    fun `initial now focus does nothing once the user has placed focus`() = runTest {
        val fixture = Fixture(this)
        awaitLoadedAiringRow(fixture)

        fixture.machine.moveFocus(row = 0, column = 0)
        val column = fixture.machine.focusAiringProgramme(row = 0, nowMs = parseGuideInstantMs(NOW_UTC)!!)

        assertEquals(null, column)
        assertEquals(GuideFocus(row = 0, column = 0), fixture.machine.state.value.focusedPosition)
    }

    /**
     * The local full catalog lands as an append-only extension of the bounded first page.
     * Merging it must not cancel and restart the programme window already loading for the
     * first page, which would delay the guide becoming usable.
     */
    @Test
    fun `a catalog emission that only appends rows does not restart the loaded window`() = runTest {
        val fixture = Fixture(this)
        fixture.machine.state.first { it.programmesByChannel.containsKey(2) }
        // Settle the delay-free prefetch launches so their starts are counted as "before".
        runCurrent()
        val startsBefore = fixture.fetcher.starts.value.size

        fixture.publishExtendedCatalog()
        fixture.machine.state.first { it.channels.size == 4 }
        runCurrent()

        assertEquals(
            "appending rows must not re-request windows already loading",
            startsBefore,
            fixture.fetcher.starts.value.size,
        )
    }

    /**
     * Window loads run on the injected [ioDispatcher], never on the thread collecting the catalog
     * (the main thread in production), so the loader's mapping work cannot delay first paint.
     * Thread identity, not names: coroutine debug mode suffixes thread names under -ea.
     */
    @Test
    fun `window fetches run on the injected io dispatcher and never on the collecting thread`() {
        val callerThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val ioThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val callerDispatcher =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "guide-test-caller").also { callerThreads.add(it) }
            }.asCoroutineDispatcher()
        val ioDispatcher =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "guide-test-io").also { ioThreads.add(it) }
            }.asCoroutineDispatcher()
        val machineScope = CoroutineScope(callerDispatcher + SupervisorJob())
        try {
            val clockMs = parseGuideInstantMs(NOW_UTC)!!
            val cache = GuideWindowCache(clock = { clockMs })
            val fetcher = FakeGuideFetcher()
            val machine =
                GuideStateMachine(
                    scope = machineScope,
                    channelRepository = FakeChannelSource(minimalCatalog()),
                    guideWindowCache = cache,
                    guideWindowLoader = GuideWindowLoader(cache = cache, fetcher = fetcher, clock = { clockMs }),
                    clockMs = { clockMs },
                    ioDispatcher = ioDispatcher,
                    effects = RecordingSink(),
                )
            try {
                runBlocking {
                    withTimeout(AWAIT_MS) {
                        machine.state.first { it.programmesByChannel.containsKey(2) }
                    }
                }
                val ioThread = ioThreads.single()
                val callerThread = callerThreads.single()
                // Fetches may still be landing on the io thread; iterate a snapshot taken under the list's lock.
                val fetchThreads = synchronized(fetcher.fetchThreads) { fetcher.fetchThreads.toList() }
                assertTrue("expected at least one window fetch", fetchThreads.isNotEmpty())
                assertTrue(
                    "window fetches must run only on the io thread, never the collecting thread",
                    fetchThreads.all { it === ioThread } &&
                        fetchThreads.none { it === callerThread },
                )
            } finally {
                machine.close()
            }
        } finally {
            machineScope.cancel()
            callerDispatcher.close()
            ioDispatcher.close()
        }
    }

    private fun minimalCatalog(): ChannelsState {
        fun channel(id: Int) = LiveChannelEntity(
            scope = "scope",
            channelId = id.toString(),
            sortIndex = id,
            number = id.toDouble(),
            name = "Channel $id",
            groupId = 10,
        )
        val channels = listOf(channel(1), channel(2), channel(3))
        return ChannelsState(
            groups = listOf(
                ChannelGroupView(
                    id = ChannelGroupIds.ALL,
                    name = "All",
                    order = 0,
                    channels = channels,
                    isVirtual = true,
                ),
            ),
            channels = channels,
            favoriteIds = emptySet(),
        )
    }

    /** Waits until row 0 (channel 1) has the earlier prefetched programme and the airing one, then returns its list. */
    private suspend fun awaitLoadedAiringRow(fixture: Fixture): List<GuideProgrammeDto> =
        withTimeout(AWAIT_MS) {
            fixture.machine.state.first { state ->
                val programmes = state.programmesByChannel[1].orEmpty()
                programmes.any { it.start == PREFETCHED_START } && programmes.any { it.start == AIRING_START }
            }
        }.programmesByChannel.getValue(1)

    private fun programme(id: String, start: String, end: String) = GuideProgrammeDto(
        id = id,
        start = start,
        end = end,
        title = "Show $id",
    )

    /** In-memory wiring of the state machine: a fixed clock, a fake catalog, a fake gateway. */
    private class Fixture(testScope: kotlinx.coroutines.test.TestScope) {
        val source = FakeChannelSource(catalog())
        val fetcher = FakeGuideFetcher()
        val sink = RecordingSink()
        private val clockMs = parseGuideInstantMs(NOW_UTC)!!
        private val cache = GuideWindowCache(clock = { clockMs })
        private val loader = GuideWindowLoader(cache = cache, fetcher = fetcher, clock = { clockMs })

        val machine = GuideStateMachine(
            scope = testScope.backgroundScope,
            channelRepository = source,
            guideWindowCache = cache,
            guideWindowLoader = loader,
            clockMs = { clockMs },
            ioDispatcher = StandardTestDispatcher(testScope.testScheduler),
            effects = sink,
        )

        fun channel(id: Int): LiveChannelEntity = source.catalog.value.channels.first { it.channelId == id.toString() }

        /** Appends channel 4 to the All list (the local first-page -> full-catalog shape). */
        fun publishExtendedCatalog() {
            val four = entity(4, 20)
            source.catalog.update { state ->
                state.copy(
                    channels = state.channels + four,
                    groups = state.groups.map { group ->
                        if (group.id == ChannelGroupIds.ALL) group.copy(channels = group.channels + four) else group
                    },
                )
            }
        }

        /** Moves [groupId] out of the guide, as a refresh does when the gateway marks it sports-only. */
        fun publishSportsOnly(groupId: String, edit: (ChannelGroupView) -> ChannelGroupView = { it }) {
            source.catalog.update { state ->
                val group = edit(state.group(groupId)!!)
                state.copy(
                    groups = state.groups.filterNot { it.id == groupId }.map { shown ->
                        if (shown.id == ChannelGroupIds.ALL) shown.copy(channels = shown.channels - group.channels.toSet()) else shown
                    },
                    sportsOnlyGroups = listOf(group),
                )
            }
        }

        private companion object {
            fun catalog(): ChannelsState {
                val one = entity(1, 10)
                val two = entity(2, 20)
                val three = entity(3, 10)
                return ChannelsState(
                    groups = listOf(
                        ChannelGroupView(
                            id = ChannelGroupIds.FAVORITES,
                            name = "Favorites",
                            order = 0,
                            channels = listOf(three, one),
                            isVirtual = true,
                        ),
                        ChannelGroupView(
                            id = ChannelGroupIds.ALL,
                            name = "All",
                            order = 1,
                            channels = listOf(one, two, three),
                            isVirtual = true,
                        ),
                        ChannelGroupView(id = "10", name = "Sports", order = 2, channels = listOf(one, three), gatewayGroupId = 10),
                        ChannelGroupView(id = "20", name = "News", order = 3, channels = listOf(two), gatewayGroupId = 20),
                    ),
                    channels = listOf(one, two, three),
                    favoriteIds = setOf("3", "1"),
                )
            }

            fun entity(id: Int, groupId: Int) = LiveChannelEntity(
                scope = "scope",
                channelId = id.toString(),
                sortIndex = id,
                number = id.toDouble(),
                name = "Channel $id",
                groupId = groupId,
            )
        }
    }

    /** Catalog fake: emits the seeded state and records every favorites write. */
    private class FakeChannelSource(initial: ChannelsState) : app.grainwave.livetv.guide.GuideChannelSource {
        val catalog = MutableStateFlow(initial)
        val writes = MutableStateFlow<List<List<String>>>(emptyList())
        override val state: Flow<ChannelsState> = catalog

        override suspend fun setFavorites(channelIds: List<String>): Boolean {
            writes.update { it + listOf(channelIds) }
            return true
        }

        override suspend fun refresh(): ChannelsRefreshResult = ChannelsRefreshResult.NotModified
    }

    /** Gateway fake: one programme per channel that starts at the requested window start. */
    private class FakeGuideFetcher : GuideWindowFetcher {
        val starts = MutableStateFlow<List<String>>(emptyList())

        /** Threads that ran [fetch] calls, for the off-the-collecting-thread assertion. */
        val fetchThreads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())

        override suspend fun fetch(
            start: String,
            end: String,
            channelIds: List<Int>,
            ifNoneMatch: String?,
        ): GatewayResult<GuideResponse> {
            fetchThreads.add(Thread.currentThread())
            starts.update { it + start }
            val startMs = parseGuideInstantMs(start) ?: 0L
            val endUtc = formatGuideInstantUtc(startMs + 3_600_000L)
            val programmes = channelIds.associate { id ->
                id.toString() to listOf(
                    GuideProgrammeDto(id = "prog-$start-$id", start = start, end = endUtc, title = "Show $id @ $start"),
                )
            }
            return GatewayResult.Success(GuideResponse(programmes = programmes, stale = false), etag = "guide-v1")
        }
    }

    /** Records each platform request as a short string, in the order the machine emits them. */
    private class RecordingSink : GuideEffectSink {
        val events = MutableStateFlow<List<String>>(emptyList())

        override fun tuneChannel(channelId: Int, channelName: String, displayNumber: String, logoUrl: String?) {
            events.update { it + "tune:$channelId" }
        }

        override fun requestReminder(channelId: String, channelName: String, programme: GuideProgrammeDto) {
            events.update { it + "reminder:$channelId:${programme.id}" }
        }

        override fun showChannelActions(channelId: String, programme: GuideProgrammeDto?) {
            events.update { it + "actions:$channelId" }
        }
    }
}
