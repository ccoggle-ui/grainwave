// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.sports.FeaturedGame
import app.grainwave.livetv.sports.FeaturedReason
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.sports.FollowedTeamTile
import app.grainwave.livetv.sports.SportsHubSections
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsPlaybackHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SportsHubFocusTest {
    @Test
    fun `focus starts on the first channel button of a live game, not on Reveal`() {
        val layout = layoutOf(live, slots = listOf(channelSlot(1)), canReveal = true)

        assertEquals(SportsHubKeys.slot(0), layout.initial)
        assertTrue(SportsHubKeys.REVEAL in layout.focusable)
    }

    @Test
    fun `an upcoming game waits on its channels and falls back to Remind without any`() {
        assertEquals(
            SportsHubKeys.slot(0),
            layoutOf(upcoming, slots = listOf(FeaturedSlot.Loading), canRemind = true).initial,
        )
        assertEquals(
            SportsHubKeys.REMIND,
            layoutOf(upcoming, slots = listOf(FeaturedSlot.Details), canRemind = true).initial,
        )
    }

    @Test
    fun `without a featured game focus starts on the first game`() {
        val sections = SportsHubSections(today = listOf(game("7", SportsContract.STATE_POST)))

        assertEquals(SportsHubKeys.today("7"), layoutOf(sections).initial)
    }

    @Test
    fun `an element that is still there keeps focus when others come and go`() {
        val before = layoutOf(SportsHubSections(alsoLive = listOf(live2)))
        val now = layoutOf(SportsHubSections(alsoLive = listOf(live3, live2)))

        assertEquals(SportsHubKeys.live("2"), sportsHubFocusTarget(SportsHubKeys.live("2"), before, now))
    }

    @Test
    fun `focus goes to the neighbor when its element is gone`() {
        val before = layoutOf(SportsHubSections(alsoLive = listOf(live2, live3)))
        val now = layoutOf(SportsHubSections(alsoLive = listOf(live2)))

        assertEquals(SportsHubKeys.live("2"), sportsHubFocusTarget(SportsHubKeys.live("3"), before, now))
    }

    @Test
    fun `focus goes from Reveal to the first channel button`() {
        val before = layoutOf(live, slots = listOf(channelSlot(1)), canReveal = true)
        val now = layoutOf(live, slots = listOf(channelSlot(1)))

        assertEquals(SportsHubKeys.slot(0), sportsHubFocusTarget(SportsHubKeys.REVEAL, before, now))
    }

    @Test
    fun `coming back finds a game that has moved to another section`() {
        val now = layoutOf(SportsHubSections(today = listOf(game("2", SportsContract.STATE_POST))))

        assertEquals(SportsHubKeys.today("2"), sportsHubFocusTarget(SportsHubKeys.live("2"), null, now))
    }

    @Test
    fun `remembered featured slots wait while featured channels are loading`() {
        val loadingSlots = layoutOf(live, slots = listOf(FeaturedSlot.Loading))
        assertTrue(loadingSlots.featuredChannelsLoading)
        assertFalse(shouldSettleSportsHubPlace(SportsHubKeys.slot(1), loadingSlots))
        assertFalse(shouldSettleSportsHubPlace(SportsHubKeys.slot(2), loadingSlots))
        // Slot 0 is already composed as the loading placeholder, and unrelated games do not wait.
        assertTrue(shouldSettleSportsHubPlace(SportsHubKeys.slot(0), loadingSlots))
        assertTrue(shouldSettleSportsHubPlace(SportsHubKeys.live("2"), loadingSlots))

        val loadedWithOne = layoutOf(live, slots = listOf(channelSlot(1)))
        assertFalse(loadedWithOne.featuredChannelsLoading)
        assertTrue(shouldSettleSportsHubPlace(SportsHubKeys.slot(2), loadedWithOne))

        val loadedWithThree = layoutOf(live, slots = listOf(channelSlot(1), channelSlot(2), channelSlot(3)))
        assertTrue(shouldSettleSportsHubPlace(SportsHubKeys.slot(2), loadedWithThree))
        assertEquals(SportsHubKeys.slot(2), sportsHubFocusTarget(SportsHubKeys.slot(2), null, loadedWithThree))
    }

    @Test
    fun `the follow tile and Teams need a gateway with teams`() {
        val without = layoutOf(live, slots = listOf(channelSlot(1)), teamsSupported = false)
        val with = layoutOf(live, slots = listOf(channelSlot(1)), teamsSupported = true)

        assertEquals(emptyList<String>(), without.rail)
        assertFalse(SportsHubKeys.TEAMS in without.header)
        assertTrue(SportsHubKeys.FOLLOW_TEAMS in with.rail)
        assertTrue(SportsHubKeys.TEAMS in with.header)
    }

    @Test
    fun `up to three channels get a button each, in tune order`() {
        val channels = listOf(channel(3), channel(1), channel(2))

        val slots = featuredSlots(channels, playback.tuneOrder(channels))

        assertEquals(listOf("boxd:1", "boxd:2", "boxd:3"), slots.map { (it as FeaturedSlot.Channel).channel.id })
    }

    @Test
    fun `a fourth channel turns the last button into the full list`() {
        val channels = (1..4).map(::channel)

        val slots = featuredSlots(channels, playback.tuneOrder(channels))

        assertEquals(3, slots.size)
        assertEquals(FeaturedSlot.All(4), slots.last())
    }

    @Test
    fun `the first button is there before the channels and without any`() {
        assertEquals(listOf(FeaturedSlot.Loading), featuredSlots(null, emptyList()))
        assertEquals(listOf(FeaturedSlot.Details), featuredSlots(emptyList(), emptyList()))
    }

    @Test
    fun `a tile sees its game from the followed team's side`() {
        val byId = tile(FollowedTeam("nba", "26"), SportsTeamDto(id = "26", league = "nba", name = "Utah Jazz"))
        val byName = tile(FollowedTeam("nba", "denver-nuggets"), team = null)
        val other = tile(FollowedTeam("nba", "13"), SportsTeamDto(id = "13", league = "nba", name = "Los Angeles Lakers"))

        assertEquals("UTA", sportsHubTileSides(byId)?.own?.abbr)
        assertEquals(false, sportsHubTileSides(byId)?.atHome)
        assertEquals("DEN", sportsHubTileSides(byName)?.own?.abbr)
        assertEquals(true, sportsHubTileSides(byName)?.atHome)
        assertNull(sportsHubTileSides(other))
    }

    @Test
    fun `only the followed side of a game counts as followed`() {
        val tiles = listOf(tile(FollowedTeam("nba", "26"), SportsTeamDto(id = "26", league = "nba", name = "Utah Jazz")))
        val jazz = ScheduleTeamDto(espnId = "26", name = "Utah Jazz", abbr = "UTA")
        val nuggets = ScheduleTeamDto(espnId = "7", name = "Denver Nuggets", abbr = "DEN")

        assertTrue(isFollowedSide(jazz, "nba", tiles))
        assertFalse(isFollowedSide(nuggets, "nba", tiles))
        // ESPN ids repeat across leagues.
        assertFalse(isFollowedSide(jazz, "nfl", tiles))
    }

    private val playback = SportsPlaybackHelper()
    private val live = sectionsOf(game("1", SportsContract.STATE_IN))
    private val upcoming = sectionsOf(game("1", SportsContract.STATE_PRE))
    private val live2 = game("2", SportsContract.STATE_IN)
    private val live3 = game("3", SportsContract.STATE_IN)

    private fun sectionsOf(featured: ScheduleGameDto) =
        SportsHubSections(featured = FeaturedGame(featured, FeaturedReason.LIVE))

    private fun layoutOf(
        sections: SportsHubSections,
        slots: List<FeaturedSlot> = emptyList(),
        canRemind: Boolean = false,
        canReveal: Boolean = false,
        teamsSupported: Boolean = false,
    ) = sportsHubLayout(
        state = SportsHubUiState(loading = false, sections = sections, teamsSupported = teamsSupported),
        slots = slots,
        canRemind = canRemind,
        canReveal = canReveal,
        hasMultiView = false,
    )

    private fun game(
        id: String,
        state: String,
    ) = ScheduleGameDto(id = id, league = "nba", title = "Game $id", startUtc = "2026-12-21T20:00:00Z", state = state)

    private fun tile(
        follow: FollowedTeam,
        team: SportsTeamDto?,
    ) = FollowedTeamTile(
        follow = follow,
        team = team,
        game =
            game("9", SportsContract.STATE_IN).copy(
                away = ScheduleTeamDto(espnId = "26", name = "Utah Jazz", abbr = "UTA"),
                home = ScheduleTeamDto(espnId = "7", name = "Denver Nuggets", abbr = "DEN"),
            ),
    )

    private fun channel(number: Int) =
        DetailChannelDto(idx = number, id = "boxd:$number", num = "$number", name = "Channel $number", title = "Game")

    private fun channelSlot(number: Int): FeaturedSlot =
        channel(number).let { FeaturedSlot.Channel(it, requireNotNull(playback.target(it))) }
}
