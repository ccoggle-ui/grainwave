// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the game detail lists, above all how it folds the hundreds of channels a national game has. */
class GameDetailLayoutTest {
    private val networks = List(278) { channel(it + 2, SportsContract.CHANNEL_SOURCE_LINEAR) }
    private val channels =
        List(2) { channel(it, SportsContract.CHANNEL_SOURCE_TEAMARR) } +
            networks +
            List(4) { channel(it + 280, SportsContract.CHANNEL_SOURCE_TEAM) }

    @Test
    fun `a long section folds and leaves the short ones and the other blocks close`() {
        val main = layout().main

        assertEquals(
            listOf(
                "header", "title:GAME", "channel:0:boxd:0", "channel:1:boxd:1",
                "title:NETWORK", "channel:2:boxd:2", "channel:3:boxd:3", "channel:4:boxd:4", "channel:5:boxd:5", "all:NETWORK",
                "title:TEAM", "channel:280:boxd:280", "channel:281:boxd:281", "channel:282:boxd:282", "channel:283:boxd:283",
                "odds", "info", "injuries",
            ),
            main.map { it.key },
        )
        assertTrue(GameDetailItem.AllChannels(SportsChannelSection.NETWORK, count = 278) in main)
    }

    @Test
    fun `an unfolded section lists every channel once and can be folded again`() {
        val main = layout(unfolded = listOf("NETWORK")).main

        assertEquals(channels.indices.toList(), main.filterIsInstance<GameDetailItem.Channel>().map { it.index })
        assertTrue(GameDetailItem.ChannelsTitle(SportsChannelSection.NETWORK, unfolded = true) in main)
        assertTrue(main.none { it is GameDetailItem.AllChannels })
        assertEquals("keys are unique", main.size, main.distinctBy { it.key }.size)
    }

    @Test
    fun `a section is not folded to hide a single channel`() {
        val five = networks.take(GAME_CHANNELS_FOLDED + 1)

        assertEquals(5, layout(channels = five).main.count { it is GameDetailItem.Channel })
        assertEquals(4, layout(channels = networks.take(6)).main.count { it is GameDetailItem.Channel })
    }

    @Test
    fun `a wide window moves the channels out of the main list`() {
        val wide = layout(wide = true)

        assertEquals(listOf("header", "odds", "info", "injuries"), wide.main.map { it.key })
        assertEquals("title:GAME", wide.channels.first().key)
    }

    @Test
    fun `switched-off blocks are left out and a game without channels says so`() {
        val state =
            GameDetailUiState(
                detail = GameDetailLoadState.Ready(GameDetailResponse(game = game)),
                odds = OddsSectionState.Disabled,
                injuries = InjuriesSectionState.Disabled,
            )

        val layout = gameDetailLayout(state, channelGroups = emptyList(), wide = false, unfolded = emptyList())

        assertEquals(listOf("header", "title:ALL", "no-channels"), layout.main.map { it.key })
    }

    @Test
    fun `a programme is named without the match-up`() {
        fun programme(title: String) = sportsChannelProgramme(channel(0, "linear").copy(title = title), game)

        assertEquals("NFL Football", programme("NFL Football : New England Patriots at Kansas City Chiefs"))
        assertEquals(
            "Monday Night Football with Peyton and Eli",
            programme("Monday Night Football with Peyton and Eli: New England Patriots at Kansas City Chiefs"),
        )
        assertNull(programme("New England Patriots @ Kansas City Chiefs"))
        assertNull(programme("NE @ KC"))
        assertNull(programme(" "))
    }

    @Test
    fun `an injury note leaves out what says nothing`() {
        assertEquals("Hamstring, Strain", sportsInjuryNote(injury("Out", type = "Hamstring", detail = "Strain")))
        assertEquals("Foot", sportsInjuryNote(injury("Out", type = "Foot", detail = "Not Specified")))
        assertNull(sportsInjuryNote(injury("Suspension", type = "Suspension")))
    }

    private fun injury(
        status: String,
        type: String,
        detail: String? = null,
    ): InjuryEntryDto = InjuryEntryDto(name = "A", status = status, type = type, detail = detail)

    private fun layout(
        channels: List<DetailChannelDto> = this.channels,
        wide: Boolean = false,
        unfolded: List<String> = emptyList(),
    ): GameDetailLayout =
        gameDetailLayout(
            state =
                GameDetailUiState(
                    detail =
                        GameDetailLoadState.Ready(
                            GameDetailResponse(game = game, channels = channels, venue = VenueDto(name = "Arrowhead Stadium")),
                        ),
                ),
            channelGroups = sportsChannelGroups(channels, teamChannels = true),
            wide = wide,
            unfolded = unfolded,
        )

    private val game =
        ScheduleGameDto(
            id = "g",
            league = "nfl",
            title = "NE @ KC",
            away = ScheduleTeamDto(name = "New England Patriots", abbr = "NE"),
            home = ScheduleTeamDto(name = "Kansas City Chiefs", abbr = "KC"),
            startUtc = "2026-12-22T01:15:00Z",
        )

    private fun channel(
        idx: Int,
        source: String,
    ): DetailChannelDto =
        DetailChannelDto(idx = idx, id = "boxd:$idx", num = "$idx", name = "Channel $idx", source = source, title = "NE @ KC")
}
