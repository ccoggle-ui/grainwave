// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.sports.FeaturedGame
import app.grainwave.livetv.sports.FeaturedReason
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.sports.FollowedTeamTile
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsHubSections
import app.grainwave.livetv.sports.SportsHubUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the hub splits into columns for a window, and where its buttons and tiles lead. */
class SportsHubLayoutTest {
    @Test
    fun `a narrow window gets one column in reading order`() {
        val layout = layout(widthDp = 412f)

        assertEquals(emptyList<SportsHubItem>(), layout.rail)
        assertEquals(
            listOf(
                "header", "featured", "title:YOUR_TEAMS", "teams", "title:UP_NEXT", "next:n1", "title:ALSO_LIVE", "live:l1",
                "title:TODAY", "today:t1", "today:t3",
            ),
            layout.main.map { it.key },
        )
        assertFalse(layout.broad)
    }

    @Test
    fun `a wide window moves the teams and the next games into the rail`() {
        val layout = layout(widthDp = 1280f)

        assertEquals(
            listOf("title:YOUR_TEAMS", "team:nba:26", "title:UP_NEXT", "next:n1"),
            layout.rail.map { it.key },
        )
        assertEquals(
            listOf("header", "featured", "title:ALSO_LIVE", "live:l1", "title:TODAY", "today:t1"),
            layout.main.map { it.key },
        )
        assertTrue(layout.broad)
        assertTrue(layout.roomy)
    }

    @Test
    fun `width decides, and a larger font counts as less width`() {
        assertTrue(layout(widthDp = SPORTS_HUB_WIDE_MIN_DP).rail.isNotEmpty())
        assertTrue(layout(widthDp = SPORTS_HUB_WIDE_MIN_DP - 1f).rail.isEmpty())
        assertTrue(layout(widthDp = 1280f, fontScale = 2f).rail.isEmpty())
        assertEquals(1, layout(widthDp = 412f, fontScale = 2f).todayColumns)
    }

    @Test
    fun `an upright tablet shares lines only where names stay short`() {
        val layout = layout(widthDp = 800f)

        assertTrue(layout.broad)
        assertFalse(layout.roomy)
    }

    @Test
    fun `live rows give the channel column to the names when the text is too large for both`() {
        assertFalse(layout(widthDp = 360f).tight)
        assertTrue(layout(widthDp = 360f, fontScale = 1.3f).tight)
        assertTrue(layout(widthDp = 360f, fontScale = 2f).tight)
        assertFalse(layout(widthDp = 800f, fontScale = 2f).tight)
    }

    @Test
    fun `a rail with nothing to list is left out`() {
        val state = state(SportsHubSections(featured = sections.featured, today = sections.today))

        assertTrue(layout(widthDp = 1280f, state = state).rail.isEmpty())
    }

    @Test
    fun `a viewer without follows is offered teams only where there are team pages`() {
        val state = state(SportsHubSections(today = listOf(game("t"))), followed = emptyList())

        assertTrue(SportsHubItem.FollowTeams in layout(state = state).main)
        assertFalse(SportsHubItem.FollowTeams in layout(state = state.copy(teamsSupported = false)).main)
        assertFalse("the follows have not loaded yet", SportsHubItem.FollowTeams in layout(state = state, followsKnown = false).main)
        // The league filter hides every tile, but the viewer does follow a team.
        assertFalse(SportsHubItem.FollowTeams in layout(state = state.copy(followedTeams = listOf(JAZZ))).main)
    }

    @Test
    fun `loading, failure and an empty schedule each say so`() {
        val empty = state(SportsHubSections(), followed = emptyList())
        val failed = empty.copy(error = SportsError.NotEnabled)

        assertEquals(listOf("header", "loading"), layout(state = empty.copy(loading = true)).main.map { it.key })
        assertEquals(listOf("header", "error"), layout(state = failed).main.map { it.key })
        assertEquals(
            listOf("header", "empty", "title:YOUR_TEAMS", "follow-teams"),
            layout(state = empty).main.map { it.key },
        )
        // A failed refresh keeps the games it already has.
        assertFalse(SportsHubItem.LoadError in layout(state = state(sections).copy(error = SportsError.NotEnabled)).main)
    }

    @Test
    fun `a long up next list folds in the single column only`() {
        val state = state(sections.copy(upNext = List(5) { game("n$it") }))

        val folded = layout(state = state).main
        assertEquals(SPORTS_HUB_UP_NEXT_FOLDED, folded.count { it is SportsHubItem.UpNext })
        assertTrue(SportsHubItem.MoreUpNext(2) in folded)
        assertEquals(5, layout(state = state, unfolded = true).main.count { it is SportsHubItem.UpNext })
        assertEquals(5, layout(widthDp = 1280f, state = state).rail.count { it is SportsHubItem.UpNext })
    }

    @Test
    fun `three channels fit, a fourth turns the last button into all`() {
        val channels = List(4) { channel(it) }

        assertEquals(
            channels.take(3).map { SportsWatchSlot.Channel(it) },
            sportsWatchSlots(SportsChannelLoad.Ready(channels.take(3)), channelCount = 9),
        )
        assertEquals(
            channels.take(2).map { SportsWatchSlot.Channel(it) } + SportsWatchSlot.All(4),
            sportsWatchSlots(SportsChannelLoad.Ready(channels), channelCount = 9),
        )
    }

    @Test
    fun `the schedule's count stands in until the channels are read`() {
        assertEquals(2, sportsWatchSlots(SportsChannelLoad.Loading, channelCount = 2).size)
        assertEquals(List(3) { SportsWatchSlot.Pending }, sportsWatchSlots(SportsChannelLoad.Loading, channelCount = 7))
        assertEquals(listOf(SportsWatchSlot.All(7)), sportsWatchSlots(SportsChannelLoad.Failed, channelCount = 7))
        assertEquals(emptyList<SportsWatchSlot>(), sportsWatchSlots(SportsChannelLoad.Failed, channelCount = 0))
    }

    @Test
    fun `a team tile opens its page only when the catalogue has the team`() {
        val tile = FollowedTeamTile(follow = JAZZ, team = SportsTeamDto(id = "26", league = "nba"), game = game("g"))
        val catalogue = setOf(sportsCatalogueKey("NBA", "26"))

        assertEquals(SportsTeamTarget.Page("nba", "26"), sportsTeamTarget(tile, teamsSupported = true, catalogue = catalogue))
        assertEquals(SportsTeamTarget.Game("g"), sportsTeamTarget(tile, teamsSupported = false, catalogue = catalogue))
        assertEquals(SportsTeamTarget.Game("g"), sportsTeamTarget(tile, teamsSupported = true, catalogue = emptySet()))
        assertNull(sportsTeamTarget(tile.copy(game = null), teamsSupported = true, catalogue = emptySet()))
    }

    @Test
    fun `a followed team is found on its side by id before name`() {
        val jazz = ScheduleTeamDto(espnId = "26", name = "Utah Jazz", abbr = "UTA")
        val other = ScheduleTeamDto(espnId = "7", name = "Denver Nuggets", abbr = "DEN")
        val tile = FollowedTeamTile(follow = JAZZ, team = null, game = game("g").copy(away = jazz, home = other))

        assertEquals(SportsFollowedSide(own = jazz, opponent = other, isHome = false), sportsFollowedSide(tile))
        assertEquals(
            SportsFollowedSide(own = other, opponent = jazz, isHome = true),
            sportsFollowedSide(tile.copy(follow = FollowedTeam("nba", "denver-nuggets"))),
        )
        assertNull(sportsFollowedSide(tile.copy(follow = FollowedTeam("nba", "13"))))
        assertNull("an event has no sides", sportsFollowedSide(tile.copy(game = game("race"))))
    }

    private val sections =
        SportsHubSections(
            featured = FeaturedGame(game("f"), FeaturedReason.LIVE),
            yourTeams = listOf(FollowedTeamTile(follow = JAZZ, team = null, game = null)),
            upNext = listOf(game("n1")),
            alsoLive = listOf(game("l1")),
            today = listOf(game("t1"), game("t2"), game("t3")),
        )

    private fun state(
        sections: SportsHubSections,
        followed: List<FollowedTeam> = listOf(JAZZ),
    ) = SportsHubUiState(loading = false, sections = sections, followedTeams = followed, teamsSupported = true)

    private fun layout(
        widthDp: Float = 412f,
        fontScale: Float = 1f,
        state: SportsHubUiState = state(sections),
        followsKnown: Boolean = true,
        unfolded: Boolean = false,
    ): SportsHubLayout = sportsHubLayout(state, widthDp, fontScale, followsKnown, unfolded)

    private fun game(id: String) =
        ScheduleGameDto(
            id = id,
            league = "nba",
            title = "Game $id",
            startUtc = "2026-12-21T19:00:00Z",
            state = SportsContract.STATE_PRE,
        )

    private fun channel(idx: Int) = DetailChannelDto(idx = idx, id = "boxd:$idx", num = "$idx", name = "Channel $idx", title = "")

    private companion object {
        val JAZZ = FollowedTeam(league = "nba", teamKey = "26")
    }
}
