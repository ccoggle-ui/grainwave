// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsRowIds
import app.grainwave.livetv.sports.buildSportsRows
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SportsHubTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rowsAreLiveThenTeamsThenLeaguesThenLaterToday() {
        val state = SportsHubUiState(loading = false, rows = buildSportsRows(scheduleGames()))

        val rows = sportsHubDisplayRows(state, NOW_MS, LATER_TODAY, ZoneOffset.UTC)

        assertEquals(
            listOf(SportsRowIds.LIVE, SportsRowIds.YOUR_TEAMS, SportsRowIds.league("nfl"), SportsRowIds.league("nba"), SPORTS_HUB_LATER_TODAY_ROW_ID),
            rows.map { it.id },
        )
        assertEquals(listOf("Live now", "Your teams", "NFL", "NBA", LATER_TODAY), rows.map { it.title })
    }

    @Test
    fun okOnACardReportsItsGame() {
        val activated = mutableListOf<String>()
        composeRule.setContent {
            SportsHubTvContent(
                state = SportsHubUiState(loading = false, rows = buildSportsRows(scheduleGames())),
                nowMs = NOW_MS,
                laterTodayTitle = LATER_TODAY,
                notice = null,
                onActivate = { activated.add(it.id) },
                onLongPress = {},
                onOpenCalendar = {},
                onFirstCardPlaced = {},
            )
        }

        // A live game is listed in "Live now" and in its league row, so its tag matches two cards.
        // "Live now" is the first row, so the first match is the card the screen focuses and tunes first.
        composeRule.onAllNodesWithTag(sportsHubCardTag(LIVE_GAME_ID))[0].performSemanticsAction(SemanticsActions.OnClick)

        composeRule.runOnIdle { assertEquals(listOf(LIVE_GAME_ID), activated) }
    }

    @Test
    fun hiddenScoresNeverRenderDigits() {
        composeRule.setContent {
            SportsHubTvContent(
                state = SportsHubUiState(loading = false, hideScores = true, rows = buildSportsRows(listOf(finalGame()))),
                nowMs = NOW_MS,
                laterTodayTitle = LATER_TODAY,
                notice = null,
                onActivate = {},
                onLongPress = {},
                onOpenCalendar = {},
                onFirstCardPlaced = {},
            )
        }

        composeRule.onNodeWithText("Final").assertExists()
        composeRule.onNodeWithText("27").assertDoesNotExist()
        composeRule.onNodeWithText("24").assertDoesNotExist()
    }

    private fun scheduleGames(): List<ScheduleGameDto> =
        listOf(
            game(id = LIVE_GAME_ID, league = "nfl", state = SportsContract.STATE_IN, startUtc = "2026-12-05T13:00:00Z", onNow = true),
            game(id = "2", league = "nba", state = SportsContract.STATE_PRE, startUtc = "2026-12-05T20:00:00Z", followed = true),
            game(id = "3", league = "nfl", state = SportsContract.STATE_PRE, startUtc = "2026-12-05T18:00:00Z"),
        )

    private fun finalGame(): ScheduleGameDto =
        ScheduleGameDto(
            id = FINAL_GAME_ID,
            league = "nfl",
            leagueName = "NFL",
            title = "Chiefs at Bills",
            away = ScheduleTeamDto(espnId = "12", name = "Kansas City Chiefs", abbr = "KC", record = "11-1", score = "27", winner = true),
            home = ScheduleTeamDto(espnId = "2", name = "Buffalo Bills", abbr = "BUF", record = "9-3", score = "24", winner = false),
            startUtc = "2026-12-04T23:00:00Z",
            state = SportsContract.STATE_POST,
            detail = "Final",
        )

    private fun game(
        id: String,
        league: String,
        state: String,
        startUtc: String,
        onNow: Boolean = false,
        followed: Boolean = false,
    ): ScheduleGameDto =
        ScheduleGameDto(
            id = id,
            league = league,
            leagueName = league.uppercase(),
            title = "Game $id",
            startUtc = startUtc,
            state = state,
            onNow = onNow,
            followed = followed,
        )

    private companion object {
        val NOW_MS: Long = Instant.parse("2026-12-05T15:00:00Z").toEpochMilli()
        const val LATER_TODAY = "Later today"
        const val LIVE_GAME_ID = "1"
        const val FINAL_GAME_ID = "4"
    }
}
