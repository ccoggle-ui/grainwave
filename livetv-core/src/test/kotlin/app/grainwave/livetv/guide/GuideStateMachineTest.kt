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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
private const val HELD_PREFETCH_START = "2026-12-03T15:00:00Z"
private const val NEXT_DAY_START = "2026-12-04T18:00:00Z"

/** Virtual time that outlasts the focus debounce and any merge delay. */
private const val SETTLE_MS = 2_000L

/**
 * Virtual-time budget for a state or request the test asserts must arrive. Bounded so a window the
 * machine never loads fails on its own assertion instead of runTest's 60 s watchdog reporting a
 * coroutine that "never completed".
 */
private const val AWAIT_MS = 5_000L

@OptIn(ExperimentalCoroutinesApi::class)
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
    fun `selecting a group focuses the first row at the window start and keeps only that group's programmes`() = runTest {
        val fixture = Fixture(this)
        fixture.machine.state.first { it.programmesByChannel.containsKey(2) }

        fixture.machine.selectGroup("10")

        val state = fixture.machine.state.first {
            it.selectedGroupId == "10" && it.programmesByChannel.containsKey(1)
        }
        assertEquals(listOf("1", "3"), state.channels.map { it.channelId })
        assertEquals(0, state.focusedPosition.row)
        assertEquals(AIRING_START, state.focusedProgramme?.start)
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

    @Test
    fun `settling where every window is cached merges nothing and emits nothing`() = runTest {
        val fixture = Fixture(this)
        awaitLoadedAiringRow(fixture)
        advanceTimeBy(SETTLE_MS)
        val readsBefore = fixture.fetcher.programmeReads.get()
        assertEquals(
            "each loaded programme is read once, however many merges it takes part in",
            fixture.fetcher.starts.value.size * fixture.machine.state.value.channels.size,
            readsBefore,
        )

        fixture.machine.moveFocus(row = 1, column = 0)
        val moved = fixture.machine.state.value
        advanceTimeBy(SETTLE_MS)

        assertEquals("a settled focus on cached windows must not go through the programmes", readsBefore, fixture.fetcher.programmeReads.get())
        assertSame(moved, fixture.machine.state.value)
    }

    @Test
    fun `a full prefetch round shows its windows in two merges`() = runTest {
        val fixture = Fixture(this)
        val merges = mutableListOf<Map<Int, List<GuideProgrammeDto>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.machine.state.collect { state ->
                val programmes = state.programmesByChannel
                if (programmes.isNotEmpty() && merges.lastOrNull() !== programmes) merges.add(programmes)
            }
        }

        advanceTimeBy(SETTLE_MS)

        assertEquals("the focused window shows first, on its own", listOf(AIRING_START), merges.first().getValue(1).map { it.start })
        assertEquals("the four windows around it follow together", listOf(1, 5), merges.map { it.getValue(1).size })
    }

    @Test
    fun `a slow window does not hold back the others`() = runTest {
        val fetcher = FakeGuideFetcher().apply { hold(HELD_PREFETCH_START) }
        val fixture = Fixture(this, fetcher = fetcher)

        advanceTimeBy(GUIDE_MERGE_COALESCE_MS + 1)

        val starts = fixture.shownStarts(channelId = 1)
        assertTrue("$PREFETCHED_START has landed and must show: $starts", PREFETCHED_START in starts)
        assertFalse(HELD_PREFETCH_START in starts)
    }

    @Test
    fun `windows loaded by a prefetch that is then cancelled still show`() = runTest {
        val fetcher = FakeGuideFetcher().apply {
            hold(HELD_PREFETCH_START)
            hold(NEXT_DAY_START)
        }
        val fixture = Fixture(this, fetcher = fetcher)
        runCurrent()
        assertEquals("only the focused window is merged so far", listOf(AIRING_START), fixture.shownStarts(channelId = 1))

        fixture.machine.setWindowStart(parseGuideInstantMs(NEXT_DAY_START)!!)
        advanceTimeBy(SETTLE_MS)

        val starts = fixture.shownStarts(channelId = 1)
        assertTrue("$PREFETCHED_START was loaded before the cancel: $starts", PREFETCHED_START in starts)
    }

    @Test
    fun `focus moved while a merge runs stays on the programme it moved to`() = runTest {
        val (fixture, io) = fixtureWithHeldMerge()

        val before = fixture.machine.state.value.programmesByChannel.getValue(2).indexOfFirst { it.start == AIRING_START }
        fixture.machine.moveFocus(row = 1, column = before)
        io.release()
        advanceTimeBy(SETTLE_MS)

        val state = fixture.machine.state.value
        val after = state.programmesByChannel.getValue(2).indexOfFirst { it.start == AIRING_START }
        assertTrue("the merge must shift the focused programme's index", after != before)
        assertEquals(GuideFocus(row = 1, column = after), state.focusedPosition)
        assertEquals("2", state.focusedChannel?.channelId)
        assertEquals(AIRING_START, state.focusedProgramme?.start)
    }

    @Test
    fun `a group switched while a merge runs never shows the old group's programmes`() = runTest {
        val (fixture, io) = fixtureWithHeldMerge()

        fixture.machine.selectGroup("20")

        val switched = fixture.machine.state.value
        assertEquals(setOf(2), switched.programmesByChannel.keys)
        assertTrue("cached programmes show with the switch", EARLIER_WINDOW_START in fixture.shownStarts(channelId = 2))

        io.release()
        advanceTimeBy(SETTLE_MS)
        assertEquals(setOf(2), fixture.machine.state.value.programmesByChannel.keys)
    }

    @Test
    fun `windows dropped from the cache while a merge runs are not shown`() = runTest {
        val (fixture, io) = fixtureWithHeldMerge()

        fixture.cache.invalidateAll()
        var droppedWindowShown = false
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.machine.state.collect {
                if (EARLIER_WINDOW_START in fixture.shownStarts(channelId = 1)) droppedWindowShown = true
            }
        }
        io.release()
        advanceTimeBy(SETTLE_MS)

        val cached = fixture.cache.snapshot().map { (_, entry) -> formatGuideInstantUtc(entry.startUtcMs) }
        assertFalse("the invalidated window is gone from the cache", EARLIER_WINDOW_START in cached)
        assertFalse("not even until the next merge", droppedWindowShown)
        assertEquals(cached.sorted(), fixture.shownStarts(channelId = 1))
    }

    @Test
    fun `a channel whose programmes did not change keeps its list when other rows load`() = runTest {
        val channels = (1..90).map { entity(it, groupId = 10) }
        val fixture = Fixture(this, catalog = allGroup(channels))
        advanceTimeBy(SETTLE_MS)
        val before = fixture.machine.state.value.programmesByChannel

        fixture.machine.moveFocus(row = 80, column = 0)
        advanceTimeBy(SETTLE_MS)

        val after = fixture.machine.state.value.programmesByChannel
        assertTrue("the move must load more rows", after.size > before.size)
        assertSame(before.getValue(1), after.getValue(1))
    }

    @Test
    fun `an equal catalog made of new lists keeps the lists already shown`() = runTest {
        val fixture = Fixture(this, catalog = allGroup((1..3).map { entity(it, groupId = 10) }))
        advanceTimeBy(SETTLE_MS)
        val before = fixture.machine.state.value

        fixture.source.catalog.value = allGroup((1..3).map { entity(it, groupId = 10) }).copy(stale = true)
        advanceTimeBy(SETTLE_MS)

        val after = fixture.machine.state.value
        assertSame(before.channels, after.channels)
        assertSame(before.groups, after.groups)
        assertSame(before.programmesByChannel, after.programmesByChannel)
    }

    @Test
    fun `returnToChannel chooses preferredGroupId and airing programme in one update and blocks initial now`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        val emissions = mutableListOf<GuideUiState>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.machine.state.collect { emissions.add(it) }
        }
        emissions.clear()

        fixture.machine.returnToChannel(channelId = "3", preferredGroupId = "10")

        assertEquals("group switch and focus must land in one state emission", 1, emissions.size)
        val state = emissions.single()
        assertEquals("10", state.selectedGroupId)
        assertEquals("3", state.focusedChannel?.channelId)
        assertEquals(1, state.focusedPosition.row)
        assertEquals(AIRING_START, state.focusedProgramme?.start)
        assertTrue(state.focusPlaced)
        assertEquals(null, fixture.machine.focusAiringProgramme(row = 0, nowMs = parseGuideInstantMs(NOW_UTC)!!))
        assertEquals("3", fixture.machine.state.value.focusedChannel?.channelId)
        collectJob.cancel()
    }

    @Test
    fun `returnToChannel falls back to current group when preferredGroupId lacks the channel`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        fixture.machine.selectGroup("10")
        advanceTimeBy(SETTLE_MS)

        fixture.machine.returnToChannel(channelId = "3", preferredGroupId = "20")

        val state = fixture.machine.state.value
        assertEquals("10", state.selectedGroupId)
        assertEquals("3", state.focusedChannel?.channelId)
        assertEquals(1, state.focusedPosition.row)
        assertEquals(AIRING_START, state.focusedProgramme?.start)
        assertTrue(state.focusPlaced)
    }

    @Test
    fun `returnToChannel falls back to All when preferred and current groups lack the channel`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        fixture.machine.selectGroup("10")
        advanceTimeBy(SETTLE_MS)

        fixture.machine.returnToChannel(channelId = "2", preferredGroupId = ChannelGroupIds.FAVORITES)

        val state = fixture.machine.state.value
        assertEquals(ChannelGroupIds.ALL, state.selectedGroupId)
        assertEquals("2", state.focusedChannel?.channelId)
        assertEquals(1, state.focusedPosition.row)
        assertEquals(AIRING_START, state.focusedProgramme?.start)
        assertTrue(state.focusPlaced)
    }

    @Test
    fun `returnToChannel falls back to preferredGroupId with selectGroup rules when channel is gone`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        fixture.machine.setWindowStart(parseGuideInstantMs("2026-12-03T21:00:00Z")!!)
        advanceTimeBy(SETTLE_MS)

        fixture.machine.returnToChannel(channelId = "999", preferredGroupId = "10")

        val state = fixture.machine.state.value
        assertEquals("10", state.selectedGroupId)
        assertEquals("1", state.focusedChannel?.channelId)
        assertEquals(0, state.focusedPosition.row)
        assertEquals("2026-12-03T21:00:00Z", state.focusedProgramme?.start)
        assertTrue(state.focusPlaced)
    }

    @Test
    fun `returnToChannel leaves state unchanged when neither channel nor preferredGroupId exists`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        fixture.machine.moveFocus(row = 2, column = 2)
        val before = fixture.machine.state.value

        fixture.machine.returnToChannel(channelId = "999", preferredGroupId = "missing")

        assertSame(before, fixture.machine.state.value)
    }

    @Test
    fun `returnToChannel aligns a shifted window back to the airing programme in one update`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        fixture.machine.setWindowStart(parseGuideInstantMs("2026-12-03T21:00:00Z")!!)
        advanceTimeBy(SETTLE_MS)
        val emissions = mutableListOf<GuideUiState>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fixture.machine.state.collect { emissions.add(it) }
        }
        emissions.clear()

        fixture.machine.returnToChannel(channelId = "3", preferredGroupId = "10")

        assertEquals(1, emissions.size)
        val state = emissions.single()
        assertEquals("10", state.selectedGroupId)
        assertEquals("3", state.focusedChannel?.channelId)
        assertEquals(parseGuideInstantMs(AIRING_START), state.windowStartUtcMs)
        assertEquals(AIRING_START, state.focusedProgramme?.start)
        collectJob.cancel()
    }

    @Test
    fun `selectGroup while scrolled forward picks a column visible in the current window`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        val shifted = parseGuideInstantMs("2026-12-03T21:00:00Z")!!
        fixture.machine.setWindowStart(shifted)
        advanceTimeBy(SETTLE_MS)

        fixture.machine.selectGroup("10")

        val state = fixture.machine.state.value
        val programmes = state.programmesByChannel.getValue(1)
        val expectedColumn = programmes.indexOfFirst { it.start == "2026-12-03T21:00:00Z" }
        assertTrue("21:00 programme must not be at column 0 once earlier windows are cached", expectedColumn > 0)
        assertEquals(GuideFocus(row = 0, column = expectedColumn), state.focusedPosition)
        assertEquals("2026-12-03T21:00:00Z", state.focusedProgramme?.start)
    }

    @Test
    fun `removing the focused channel picks the replacement channel column by time anchor`() = runTest {
        val fixture = Fixture(this)
        advanceTimeBy(SETTLE_MS)
        fixture.machine.selectGroup(ChannelGroupIds.FAVORITES)
        advanceTimeBy(SETTLE_MS)
        // Favorites has [3, 1]. Focus channel 3 at its 18:00 airing cell (column 2).
        val airingCol = fixture.machine.state.value.programmesByChannel.getValue(3)
            .indexOfFirst { it.start == AIRING_START }
        fixture.machine.moveFocus(row = 0, column = airingCol)

        // Remove channel 3 from Favorites and replace with channel 4 (which has no cached programmes yet).
        val four = entity(4, 20)
        fixture.source.catalog.update { catalog ->
            catalog.copy(
                channels = catalog.channels + four,
                favoriteIds = setOf("4"),
                groups = catalog.groups.map { group ->
                    if (group.id == ChannelGroupIds.FAVORITES) group.copy(channels = listOf(four)) else group
                },
            )
        }
        val state = fixture.machine.state.first { it.focusedChannel?.channelId == "4" }

        assertEquals(GuideFocus(row = 0, column = 0), state.focusedPosition)
    }

    /**
     * A guide that has loaded the [EARLIER_WINDOW_START] window, with the merge that would show it held on the
     * io dispatcher until [HoldingDispatcher.release].
     */
    private suspend fun TestScope.fixtureWithHeldMerge(): Pair<Fixture, HoldingDispatcher> {
        val io = HoldingDispatcher(StandardTestDispatcher(testScheduler))
        val fetcher = FakeGuideFetcher()
        val earlier = fetcher.hold(EARLIER_WINDOW_START)
        val fixture = Fixture(this, fetcher = fetcher, ioDispatcher = io)
        awaitLoadedAiringRow(fixture)
        fixture.machine.setWindowStart(parseGuideInstantMs(EARLIER_WINDOW_START)!!)
        runCurrent()

        // One more dispatch lets the fetch return; the merge it asks for is the next.
        io.holdAfter(1)
        earlier.complete(Unit)
        runCurrent()

        val cached = fixture.cache.snapshot().map { (_, entry) -> formatGuideInstantUtc(entry.startUtcMs) }
        assertTrue("the window must be loaded", EARLIER_WINDOW_START in cached)
        assertFalse("its merge must be held", EARLIER_WINDOW_START in fixture.shownStarts(channelId = 1))
        return fixture to io
    }

    /** A catalog whose only group is All, made of [channels]. */
    private fun allGroup(channels: List<LiveChannelEntity>) = ChannelsState(
        groups = listOf(
            ChannelGroupView(id = ChannelGroupIds.ALL, name = "All", order = 0, channels = channels, isVirtual = true),
        ),
        channels = channels,
        favoriteIds = emptySet(),
    )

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
    private class Fixture(
        testScope: TestScope,
        catalog: ChannelsState = catalog(),
        val fetcher: FakeGuideFetcher = FakeGuideFetcher(),
        ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler),
    ) {
        val source = FakeChannelSource(catalog)
        val sink = RecordingSink()
        private val clockMs = parseGuideInstantMs(NOW_UTC)!!
        val cache = GuideWindowCache(clock = { clockMs })
        private val loader = GuideWindowLoader(cache = cache, fetcher = fetcher, clock = { clockMs })

        val machine = GuideStateMachine(
            scope = testScope.backgroundScope,
            channelRepository = source,
            guideWindowCache = cache,
            guideWindowLoader = loader,
            clockMs = { clockMs },
            ioDispatcher = ioDispatcher,
            effects = sink,
        )

        /** Start times of the programmes shown for [channelId], in row order. */
        fun shownStarts(channelId: Int): List<String> =
            machine.state.value.programmesByChannel[channelId].orEmpty().map { it.start }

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

        /** How often a programme was read from a fetched list, by the loader or by a merge. */
        val programmeReads = AtomicInteger()

        private val held = HashMap<String, CompletableDeferred<Unit>>()

        /** Makes fetches of the window at [start] wait until the returned deferred completes. */
        fun hold(start: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { held[start] = it }

        override suspend fun fetch(
            start: String,
            end: String,
            channelIds: List<Int>,
            ifNoneMatch: String?,
        ): GatewayResult<GuideResponse> {
            fetchThreads.add(Thread.currentThread())
            starts.update { it + start }
            held[start]?.await()
            val startMs = parseGuideInstantMs(start) ?: 0L
            val endUtc = formatGuideInstantUtc(startMs + 3_600_000L)
            val programmes = channelIds.associate { id ->
                val programme = GuideProgrammeDto(id = "prog-$start-$id", start = start, end = endUtc, title = "Show $id @ $start")
                id.toString() to object : AbstractList<GuideProgrammeDto>() {
                    override val size = 1

                    override fun get(index: Int): GuideProgrammeDto = programme.also { programmeReads.incrementAndGet() }
                }
            }
            return GatewayResult.Success(GuideResponse(programmes = programmes, stale = false), etag = "guide-v1")
        }
    }

    /** Runs blocks on [target], or keeps them back once [holdAfter] has let its share through. */
    private class HoldingDispatcher(private val target: CoroutineDispatcher) : CoroutineDispatcher() {
        private val held = ArrayList<Pair<CoroutineContext, Runnable>>()
        private var passes = Int.MAX_VALUE

        fun holdAfter(dispatches: Int) {
            passes = dispatches
        }

        fun release() {
            passes = Int.MAX_VALUE
            held.forEach { (context, block) -> target.dispatch(context, block) }
            held.clear()
        }

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (passes > 0) {
                passes--
                target.dispatch(context, block)
            } else {
                held.add(context to block)
            }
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

private fun entity(id: Int, groupId: Int) = LiveChannelEntity(
    scope = "scope",
    channelId = id.toString(),
    sortIndex = id,
    number = id.toDouble(),
    name = "Channel $id",
    groupId = groupId,
)
