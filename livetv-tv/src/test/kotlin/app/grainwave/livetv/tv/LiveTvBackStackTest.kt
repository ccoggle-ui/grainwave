// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.discovery.MultiViewFourTileLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvBackStackTest {

    @Test
    fun `pushing from guide keeps guide at bottom and returns to it on pop`() {
        val guideEntry = LiveTvBackEntry.Guide(
            returnTarget = GuideReturnTarget.SearchButton,
            groupId = "news",
        )
        val stack = LiveTvBackStack().push(guideEntry)

        assertEquals(listOf(guideEntry), stack.entries)
        assertEquals("news", stack.guideGroupId)

        val popped = stack.pop()
        assertEquals(guideEntry, popped.target)
        assertTrue(popped.stack.isEmpty)
    }

    @Test
    fun `pushing non-guide onto empty stack guarantees guide at bottom`() {
        val stack = LiveTvBackStack().push(LiveTvBackEntry.Sports)

        assertEquals(
            listOf(LiveTvBackEntry.Guide(), LiveTvBackEntry.Sports),
            stack.entries,
        )
    }

    @Test
    fun `pushing guide replaces any existing entries so guide stays at the bottom`() {
        val stack = LiveTvBackStack()
            .push(LiveTvBackEntry.Guide(GuideReturnTarget.Channel, "all"))
            .push(LiveTvBackEntry.Player(10, "ESPN"))
            .push(LiveTvBackEntry.Guide(GuideReturnTarget.SettingsButton, "sports"))

        assertEquals(
            listOf(LiveTvBackEntry.Guide(GuideReturnTarget.SettingsButton, "sports")),
            stack.entries,
        )
    }

    @Test
    fun `equal neighbours are collapsed`() {
        val player = LiveTvBackEntry.Player(10, "ESPN")
        val stack = LiveTvBackStack()
            .push(LiveTvBackEntry.Guide(GuideReturnTarget.Channel, "all"))
            .push(player)
            .push(player)
            .push(LiveTvBackEntry.Sports)
            .push(LiveTvBackEntry.Sports)

        assertEquals(
            listOf(
                LiveTvBackEntry.Guide(GuideReturnTarget.Channel, "all"),
                player,
                LiveTvBackEntry.Sports,
            ),
            stack.entries,
        )
    }

    @Test
    fun `stack is capped at 6 and drops oldest entry above the guide`() {
        val guide = LiveTvBackEntry.Guide(GuideReturnTarget.Channel, "favs")
        var stack = LiveTvBackStack().push(guide)
        val entries = listOf(
            LiveTvBackEntry.Player(1, "Ch 1"),
            LiveTvBackEntry.Search("c:2"),
            LiveTvBackEntry.Player(2, "Ch 2"),
            LiveTvBackEntry.Sports,
            LiveTvBackEntry.SportsGame("g1"),
            LiveTvBackEntry.Player(3, "Ch 3"),
            LiveTvBackEntry.Recordings("r1"),
        )
        entries.forEach { stack = stack.push(it) }

        assertEquals(LIVE_TV_BACK_STACK_LIMIT, stack.size)
        assertEquals(
            listOf(
                guide,
                LiveTvBackEntry.Player(2, "Ch 2"),
                LiveTvBackEntry.Sports,
                LiveTvBackEntry.SportsGame("g1"),
                LiveTvBackEntry.Player(3, "Ch 3"),
                LiveTvBackEntry.Recordings("r1"),
            ),
            stack.entries,
        )
    }

    @Test
    fun `selecting a sibling tab resets to guide with that section tab and preserves guide group`() {
        val fromGuide = LiveTvBackStack().selectTab(LiveTvSection.Sports, currentGuideGroupId = "news")
        assertEquals(
            listOf(LiveTvBackEntry.Guide(GuideReturnTarget.Tab(LiveTvSection.Sports), "news")),
            fromGuide.entries,
        )

        val deep = fromGuide
            .push(LiveTvBackEntry.Sports)
            .push(LiveTvBackEntry.SportsGame("g1"))
        val switched = deep.selectTab(LiveTvSection.Recordings, currentGuideGroupId = "other")
        assertEquals(
            listOf(LiveTvBackEntry.Guide(GuideReturnTarget.Tab(LiveTvSection.Recordings), "news")),
            switched.entries,
        )

        val toGuide = switched.selectTab(LiveTvSection.Guide, currentGuideGroupId = "other")
        assertTrue(toGuide.isEmpty)
    }

    @Test
    fun `opening reminders from sports or recordings by non-tab returns there`() {
        val fromSports = LiveTvBackStack()
            .selectTab(LiveTvSection.Sports, currentGuideGroupId = "all")
            .push(LiveTvBackEntry.Sports)
        val poppedSports = fromSports.pop()
        assertEquals(LiveTvBackEntry.Sports, poppedSports.target)
        assertEquals(
            LiveTvBackEntry.Guide(GuideReturnTarget.Tab(LiveTvSection.Sports), "all"),
            poppedSports.stack.pop().target,
        )

        val fromRecordings = LiveTvBackStack()
            .selectTab(LiveTvSection.Recordings, currentGuideGroupId = "all")
            .push(LiveTvBackEntry.Recordings(focusRecordingId = null))
        val poppedRecordings = fromRecordings.pop()
        assertEquals(LiveTvBackEntry.Recordings(focusRecordingId = null), poppedRecordings.target)
    }

    @Test
    fun `player to search to channel unwinds back through search and player to guide`() {
        val guide = LiveTvBackEntry.Guide(GuideReturnTarget.Channel, "sports")
        val player = LiveTvBackEntry.Player(12, "ESPN 2")
        val search = LiveTvBackEntry.Search(focusedResultKey = "c:42")
        val stack = LiveTvBackStack()
            .push(guide)
            .push(player)
            .push(search)

        val first = stack.pop()
        assertEquals(search, first.target)

        val second = first.stack.pop()
        assertEquals(player, second.target)

        val third = second.stack.pop()
        assertEquals(guide, third.target)
        assertTrue(third.stack.isEmpty)
    }

    @Test
    fun `pop skips targets whose channel is gone`() {
        val guide = LiveTvBackEntry.Guide(GuideReturnTarget.Channel, "all")
        val gonePlayer = LiveTvBackEntry.Player(99, "Gone")
        val stack = LiveTvBackStack()
            .push(guide)
            .push(gonePlayer)

        val popped = stack.pop(
            LiveTvBackAvailability(isChannelAvailable = { it != 99 }),
        )
        assertEquals(guide, popped.target)
        assertTrue(popped.stack.isEmpty)
    }

    @Test
    fun `pop skips gateway-only targets when gateway is off or local source is active`() {
        val guide = LiveTvBackEntry.Guide(GuideReturnTarget.Tab(LiveTvSection.Sports), "all")
        val stack = LiveTvBackStack()
            .push(guide)
            .push(LiveTvBackEntry.Sports)
            .push(LiveTvBackEntry.TeamPage("nba", "lal"))
            .push(LiveTvBackEntry.SportsGame("g1"))

        val popped = stack.pop(
            LiveTvBackAvailability(gatewayAvailable = false),
        )
        assertEquals(guide, popped.target)
        assertTrue(popped.stack.isEmpty)
    }

    @Test
    fun `pop skips playback surfaces when allowPlaybackSurfaces is false`() {
        val guide = LiveTvBackEntry.Guide(GuideReturnTarget.Tab(LiveTvSection.Sports), "all")
        val mv = LiveTvBackEntry.MultiView(
            tiles = listOf(MultiViewTileSnapshot(0, 1, "Ch 1")),
            focusedSlot = 0,
            fourTileLayout = MultiViewFourTileLayout.GRID_2X2,
        )
        val stack = LiveTvBackStack()
            .push(guide)
            .push(LiveTvBackEntry.Sports)
            .push(mv)

        val popped = stack.pop(
            LiveTvBackAvailability(allowPlaybackSurfaces = false),
        )
        assertEquals(LiveTvBackEntry.Sports, popped.target)
        assertEquals(listOf(guide), popped.stack.entries)
    }

    @Test
    fun `pop skips multiview when multiview is unavailable or all its channels are gone`() {
        val guide = LiveTvBackEntry.Guide(GuideReturnTarget.Channel, "all")
        val player = LiveTvBackEntry.Player(1, "Ch 1")
        val mv = LiveTvBackEntry.MultiView(
            tiles = listOf(MultiViewTileSnapshot(0, 10, "Ch 10"), MultiViewTileSnapshot(1, 20, "Ch 20")),
            focusedSlot = 1,
            fourTileLayout = MultiViewFourTileLayout.ONE_LARGE_THREE_SMALL,
        )
        val stack = LiveTvBackStack()
            .push(guide)
            .push(player)
            .push(mv)

        assertEquals(
            player,
            stack.pop(LiveTvBackAvailability(multiViewAvailable = false)).target,
        )
        assertEquals(
            player,
            stack.pop(LiveTvBackAvailability(isChannelAvailable = { it == 1 })).target,
        )
        assertEquals(
            mv,
            stack.pop(LiveTvBackAvailability(isChannelAvailable = { it == 1 || it == 20 })).target,
        )
    }

    @Test
    fun `latestSportsGameId and latestTeamPage track deepest entries still on stack`() {
        val stack = LiveTvBackStack()
            .push(LiveTvBackEntry.Guide(GuideReturnTarget.Tab(LiveTvSection.Sports), "all"))
            .push(LiveTvBackEntry.Sports)
            .push(LiveTvBackEntry.TeamPage("nba", "lal"))
            .push(LiveTvBackEntry.SportsGame("game-1"))
            .push(LiveTvBackEntry.Player(5, "TNT"))

        assertEquals("game-1", stack.latestSportsGameId())
        assertEquals(LiveTvBackEntry.TeamPage("nba", "lal"), stack.latestTeamPage())

        val afterGame = stack.pop().stack.pop().stack
        assertNull(afterGame.latestSportsGameId())
        assertEquals(LiveTvBackEntry.TeamPage("nba", "lal"), afterGame.latestTeamPage())

        val afterTeam = afterGame.pop().stack
        assertNull(afterTeam.latestTeamPage())
    }

    @Test
    fun `resolveRestoredMultiView preserves slots, layout and focused tile`() {
        val entry = LiveTvBackEntry.MultiView(
            tiles = listOf(
                MultiViewTileSnapshot(0, 10, "A"),
                MultiViewTileSnapshot(2, 20, "B"),
                MultiViewTileSnapshot(3, 30, "C"),
            ),
            focusedSlot = 2,
            fourTileLayout = MultiViewFourTileLayout.ONE_LARGE_THREE_SMALL,
        )

        val sameBudget = resolveRestoredMultiView(entry, maxTiles = 4) { true }
        assertEquals(
            RestoredMultiView(
                tiles = entry.tiles,
                focusedSlot = 2,
                fourTileLayout = MultiViewFourTileLayout.ONE_LARGE_THREE_SMALL,
            ),
            sameBudget,
        )

        val focusedChannelGone = resolveRestoredMultiView(entry, maxTiles = 4) { it != 20 }
        assertEquals(
            RestoredMultiView(
                tiles = listOf(
                    MultiViewTileSnapshot(0, 10, "A"),
                    MultiViewTileSnapshot(3, 30, "C"),
                ),
                focusedSlot = 0,
                fourTileLayout = MultiViewFourTileLayout.ONE_LARGE_THREE_SMALL,
            ),
            focusedChannelGone,
        )

        val smallerBudget = resolveRestoredMultiView(entry, maxTiles = 2) { true }
        assertEquals(
            RestoredMultiView(
                tiles = listOf(
                    MultiViewTileSnapshot(0, 10, "A"),
                    MultiViewTileSnapshot(1, 20, "B"),
                ),
                focusedSlot = 1,
                fourTileLayout = MultiViewFourTileLayout.ONE_LARGE_THREE_SMALL,
            ),
            smallerBudget,
        )

        assertNull(resolveRestoredMultiView(entry, maxTiles = 4) { false })
    }
}
