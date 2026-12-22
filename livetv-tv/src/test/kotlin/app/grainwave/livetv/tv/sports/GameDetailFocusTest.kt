// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.InjuryTeamDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun layout(
        state: GameDetailUiState,
        firstChannelId: String? = null,
    ): TeamBoardLayout =
        gameDetailLayout(state, sportsChannelRows(sportsChannelGroups(state.channels, teamChannels = true)), firstChannelId)

    private fun state(channels: List<DetailChannelDto> = CHANNELS): GameDetailUiState =
        GameDetailUiState(detail = GameDetailLoadState.Ready(GameDetailResponse(game = GAME, channels = channels)))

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