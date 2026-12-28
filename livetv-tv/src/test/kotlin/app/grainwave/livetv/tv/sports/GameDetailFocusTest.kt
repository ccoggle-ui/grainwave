// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.InjuryTeamDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where focus starts and goes on the game detail screen, and what its injuries say. */
class GameDetailFocusTest {
    @Test
    fun `focus starts on the first-ranked channel, also in a lower section`() {
        val layout = layout(state(), firstChannelId = "boxd:2")

        assertEquals(TeamBoardKeys.channel("boxd:2"), layout.initial)
        assertEquals(2, layout.itemIndex(layout.initial))
    }

    @Test
    fun `revealing the scores hands focus to the channels`() {
        val before = layout(state())
        val after = layout(state().copy(revealing = true))

        assertFalse(TeamBoardKeys.REVEAL in after.focusable)
        assertEquals(TeamBoardKeys.channel("boxd:1"), teamBoardFocusTarget(TeamBoardKeys.REVEAL, before, after))
    }

    @Test
    fun `injuries that arrive do not change where focus starts`() {
        val injuries =
            InjuriesSectionState.Available(
                teams = listOf(InjuryTeamDto(name = "Chiefs", entries = listOf(InjuryEntryDto(name = "Player A")))),
                asOfUtc = null,
            )

        val layout = layout(state().copy(injuries = injuries))

        assertEquals(GameDetailKeys.injury(0, 0), layout.focusable.last())
        assertEquals(layout(state()).initial, layout.initial)
    }

    @Test
    fun `without channels focus starts on Reveal, and then on Follow`() {
        assertEquals(TeamBoardKeys.REVEAL, layout(state(channels = emptyList())).initial)
        assertEquals(
            GameDetailKeys.FOLLOW_AWAY,
            layout(state(channels = emptyList()).copy(hideScores = false)).initial,
        )
    }

    @Test
    fun `an injury says each thing once and shortens a date`() {
        val injury = InjuryEntryDto(name = "Player A", status = "Out", type = "Knee", detail = "knee", returnDate = " ")

        assertEquals(listOf("Out", "Knee"), injuryNotes(injury, back = null))
        assertEquals("Jan 4", injuryReturnLabel("2027-01-04T00:00Z", Locale.US))
        assertEquals("Week 18", injuryReturnLabel("Week 18", Locale.US))
        assertEquals(null, injuryReturnLabel(" ", Locale.US))
    }

    @Test
    fun `remembered odds and injury places wait only for their own loading section`() {
        val loadingBoth = layout(state(odds = OddsSectionState.Loading, injuries = InjuriesSectionState.Loading))
        assertFalse(shouldSettleTeamBoardPlace(GameDetailKeys.ODDS, loadingBoth))
        assertFalse(shouldSettleTeamBoardPlace(GameDetailKeys.injury(0, 1), loadingBoth))
        assertTrue(shouldSettleTeamBoardPlace(TeamBoardKeys.channel("boxd:1"), loadingBoth))

        val oddsDone = layout(state(odds = OddsSectionState.NotAvailable, injuries = InjuriesSectionState.Loading))
        assertTrue(shouldSettleTeamBoardPlace(GameDetailKeys.ODDS, oddsDone))
        assertFalse(shouldSettleTeamBoardPlace(GameDetailKeys.injury(0, 1), oddsDone))

        val injuriesDoneWithoutItem =
            layout(state(odds = OddsSectionState.Loading, injuries = InjuriesSectionState.NotAvailable))
        assertFalse(shouldSettleTeamBoardPlace(GameDetailKeys.ODDS, injuriesDoneWithoutItem))
        assertTrue(shouldSettleTeamBoardPlace(GameDetailKeys.injury(0, 1), injuriesDoneWithoutItem))
    }

    @Test
    fun `info rail item keys place odds and injuries for scrolling back`() {
        val odds = OddsSectionState.Available(OddsLineDto(provider = "ESPN"))
        val injuries =
            InjuriesSectionState.Available(
                teams =
                    listOf(
                        InjuryTeamDto(
                            name = "Chiefs",
                            entries = listOf(InjuryEntryDto(name = "A"), InjuryEntryDto(name = "B")),
                        ),
                    ),
                asOfUtc = null,
            )

        val infoLayout = layout(state(odds = odds, injuries = injuries))

        assertEquals(
            listOf(
                "item:label-odds",
                GameDetailKeys.ODDS,
                "item:label-injuries",
                "item:injuries-0",
                GameDetailKeys.injury(0, 0),
                GameDetailKeys.injury(0, 1),
            ),
            infoLayout.sideItems,
        )
        assertEquals(1, infoLayout.sideItemIndex(GameDetailKeys.ODDS))
        assertEquals(5, infoLayout.sideItemIndex(GameDetailKeys.injury(0, 1)))
        assertEquals(-1, infoLayout.sideItemIndex(TeamBoardKeys.channel("boxd:1")))
        assertTrue(shouldSettleTeamBoardPlace(GameDetailKeys.injury(0, 1), infoLayout))
    }

    private fun layout(
        state: GameDetailUiState,
        firstChannelId: String? = null,
    ): TeamBoardLayout =
        gameDetailLayout(state, sportsChannelRows(sportsChannelGroups(state.channels, teamChannels = true)), firstChannelId)

    private fun state(
        channels: List<DetailChannelDto> = CHANNELS,
        odds: OddsSectionState = OddsSectionState.Disabled,
        injuries: InjuriesSectionState = InjuriesSectionState.Disabled,
    ): GameDetailUiState =
        GameDetailUiState(
            detail = GameDetailLoadState.Ready(GameDetailResponse(game = GAME, channels = channels)),
            odds = odds,
            injuries = injuries,
        )

    private companion object {
        val GAME =
            ScheduleGameDto(
                id = "401",
                league = "nfl",
                title = "Chiefs at Bills",
                away = ScheduleTeamDto(espnId = "12", name = "Kansas City Chiefs", abbr = "KC", score = "27"),
                home = ScheduleTeamDto(espnId = "2", name = "Buffalo Bills", abbr = "BUF", score = "24"),
                startUtc = "2026-12-06T18:00:00Z",
                state = SportsContract.STATE_POST,
            )
        val CHANNELS =
            listOf(
                DetailChannelDto(1, "boxd:1", "1", "Game", source = SportsContract.CHANNEL_SOURCE_TEAMARR, title = "Game"),
                DetailChannelDto(2, "boxd:2", "2", "ESPN", source = SportsContract.CHANNEL_SOURCE_LINEAR, title = "Game"),
            )
    }
}