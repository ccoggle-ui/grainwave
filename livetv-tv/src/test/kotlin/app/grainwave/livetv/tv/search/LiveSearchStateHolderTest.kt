// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.search

import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.guide.parseGuideInstantMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSearchStateHolderTest {

    private val now = requireNotNull(parseGuideInstantMs(NOW_ISO))

    private fun newHolder(
        scope: CoroutineScope,
        queries: MutableList<String>,
        result: GatewayResult<SearchResponse> = GatewayResult.Success(SearchResponse()),
    ): LiveSearchStateHolder = LiveSearchStateHolder(
        search = { query ->
            queries += query
            result
        },
        scope = scope,
        clock = { now },
    )

    @Test
    fun `a burst of keystrokes calls the gateway once with the last query`() = runTest {
        val queries = mutableListOf<String>()
        val holder = newHolder(backgroundScope, queries)

        holder.onQueryChange("e")
        advanceTimeBy(100)
        holder.onQueryChange("es")
        advanceTimeBy(100)
        holder.onQueryChange("espn")

        val settled = holder.state.first { it.status is LiveSearchStatus.Empty }

        assertEquals(listOf("espn"), queries)
        assertEquals("espn", settled.query)
    }

    @Test
    fun `no gateway call before the debounce window closes`() = runTest {
        val queries = mutableListOf<String>()
        val holder = newHolder(backgroundScope, queries)

        holder.onQueryChange("espn")
        advanceTimeBy(LIVE_SEARCH_DEBOUNCE_MS - 1)

        assertTrue(queries.isEmpty())
        assertEquals(LiveSearchStatus.Searching, holder.state.value.status)

        holder.state.first { it.status is LiveSearchStatus.Empty }
        assertEquals(listOf("espn"), queries)
    }

    @Test
    fun `a blank query goes idle and never calls the gateway`() = runTest {
        val queries = mutableListOf<String>()
        val holder = newHolder(backgroundScope, queries)

        holder.onQueryChange("espn")
        advanceTimeBy(100)
        holder.onQueryChange("   ")
        advanceTimeBy(LIVE_SEARCH_DEBOUNCE_MS * 2)

        assertEquals(LiveSearchStatus.Idle, holder.state.value.status)
        assertTrue(queries.isEmpty())
    }

    @Test
    fun `a gateway problem becomes an error status carrying its code`() = runTest {
        val holder = newHolder(
            backgroundScope,
            mutableListOf(),
            GatewayResult.Problem(status = 503, code = "upstream_unavailable"),
        )

        holder.onQueryChange("espn")
        val settled = holder.state.first { it.status !is LiveSearchStatus.Searching }

        assertEquals(LiveSearchStatus.Error("upstream_unavailable"), settled.status)
    }

    @Test
    fun `a search with channels becomes results`() = runTest {
        val channel = ChannelDto(id = 7, name = "ESPN", groupId = 1)
        val holder = newHolder(
            backgroundScope,
            mutableListOf(),
            GatewayResult.Success(SearchResponse(channels = listOf(channel))),
        )

        holder.onQueryChange("espn")
        val settled = holder.state.first { it.status !is LiveSearchStatus.Searching }

        assertEquals(LiveSearchStatus.Results(listOf(channel), emptyList()), settled.status)
    }

    @Test
    fun `programme action follows the start and end around the clock`() = runTest {
        val clockNow = requireNotNull(parseGuideInstantMs("2026-12-04T18:30:00Z"))
        val holder = LiveSearchStateHolder(
            search = { GatewayResult.Success(SearchResponse()) },
            scope = backgroundScope,
            clock = { clockNow },
        )

        assertEquals(
            SearchProgrammeAction.Reminder,
            holder.programmeAction(hit(programme("2026-12-04T19:00:00Z", "2026-12-04T20:00:00Z"))),
        )
        assertEquals(
            SearchProgrammeAction.Watch,
            holder.programmeAction(hit(programme("2026-12-04T18:00:00Z", "2026-12-04T19:00:00Z"))),
        )
        assertEquals(
            SearchProgrammeAction.Unavailable,
            holder.programmeAction(hit(programme("2026-12-04T17:00:00Z", "2026-12-04T18:30:00Z"))),
        )
        assertEquals(
            SearchProgrammeAction.Unavailable,
            holder.programmeAction(hit(programme("not-a-time", "2026-12-04T19:00:00Z"))),
        )
    }

    @Test
    fun `firstSearchResultTarget prefers channels, then first usable programme, else ended`() {
        val clockNow = requireNotNull(parseGuideInstantMs("2026-12-04T18:30:00Z"))
        val actionOf: (SearchProgrammeHitDto) -> SearchProgrammeAction = { hit ->
            programmeActionFor(hit.programme, clockNow)
        }
        val ended1 = SearchProgrammeHitDto(
            channelId = 7,
            programme = GuideProgrammeDto(id = "ended-1", start = "2026-12-04T16:00:00Z", end = "2026-12-04T17:00:00Z", title = "Past 1"),
        )
        val ended2 = SearchProgrammeHitDto(
            channelId = 7,
            programme = GuideProgrammeDto(id = "ended-2", start = "2026-12-04T17:00:00Z", end = "2026-12-04T18:00:00Z", title = "Past 2"),
        )
        val live = SearchProgrammeHitDto(
            channelId = 8,
            programme = GuideProgrammeDto(id = "live-1", start = "2026-12-04T18:00:00Z", end = "2026-12-04T19:00:00Z", title = "Live"),
        )
        val upcoming = SearchProgrammeHitDto(
            channelId = 9,
            programme = GuideProgrammeDto(id = "next-1", start = "2026-12-04T19:00:00Z", end = "2026-12-04T20:00:00Z", title = "Next"),
        )
        val channel = ChannelDto(id = 42, name = "ESPN", groupId = 1)

        assertEquals(
            SearchResultTarget.Channel(index = 0, key = searchChannelResultKey(42)),
            firstSearchResultTarget(LiveSearchStatus.Results(listOf(channel), listOf(ended1, live)), actionOf),
        )
        assertEquals(
            SearchResultTarget.Programme(index = 2, key = searchProgrammeResultKey(8, "live-1")),
            firstSearchResultTarget(LiveSearchStatus.Results(emptyList(), listOf(ended1, ended2, live, upcoming)), actionOf),
        )
        assertEquals(
            SearchResultTarget.Programme(index = 1, key = searchProgrammeResultKey(9, "next-1")),
            firstSearchResultTarget(LiveSearchStatus.Results(emptyList(), listOf(ended1, upcoming)), actionOf),
        )
        assertEquals(
            SearchResultTarget.Programme(index = 0, key = searchProgrammeResultKey(7, "ended-1")),
            firstSearchResultTarget(LiveSearchStatus.Results(emptyList(), listOf(ended1, ended2)), actionOf),
        )
        assertNull(firstSearchResultTarget(LiveSearchStatus.Results(emptyList(), emptyList()), actionOf))
    }

    @Test
    fun `findSearchResultTarget locates saved channel or programme key`() {
        val c1 = ChannelDto(id = 10, name = "A", groupId = 1)
        val c2 = ChannelDto(id = 20, name = "B", groupId = 1)
        val p1 = SearchProgrammeHitDto(channelId = 10, programme = programme("2026-12-04T18:00:00Z", "2026-12-04T19:00:00Z"))
        val results = LiveSearchStatus.Results(listOf(c1, c2), listOf(p1))

        assertEquals(
            SearchResultTarget.Channel(index = 1, key = searchChannelResultKey(20)),
            findSearchResultTarget(results, searchChannelResultKey(20)),
        )
        assertEquals(
            SearchResultTarget.Programme(index = 0, key = searchProgrammeResultKey(10, "p1")),
            findSearchResultTarget(results, searchProgrammeResultKey(10, "p1")),
        )
        assertNull(findSearchResultTarget(results, searchChannelResultKey(99)))
    }

    private fun programme(start: String, end: String) = GuideProgrammeDto(
        id = "p1",
        start = start,
        end = end,
        title = "Match",
    )

    private fun hit(programme: GuideProgrammeDto) =
        SearchProgrammeHitDto(channelId = 7, programme = programme)

    private companion object {
        const val NOW_ISO = "2026-12-04T18:00:00Z"
    }
}
