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
