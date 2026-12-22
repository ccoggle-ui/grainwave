// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.api.SportsContract
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SportsCalendarTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dayChipShowsOnlyThatDaysGames() {
        composeRule.setContent { CalendarHost(onOpenGame = {}) }

        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NFL)).assertExists()
        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_TWO_NFL)).assertDoesNotExist()

        composeRule.onNodeWithTag(sportsCalendarDayTag(DAY_TWO)).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_TWO_NFL)).assertExists()
        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NFL)).assertDoesNotExist()
    }

    @Test
    fun dayWithoutGamesShowsEmptyMessage() {
        composeRule.setContent { CalendarHost(onOpenGame = {}) }

        composeRule.onNodeWithTag(sportsCalendarDayTag(DAY_THREE)).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNodeWithTag(SPORTS_CALENDAR_EMPTY_TAG).assertExists()
        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NFL)).assertDoesNotExist()
    }

    @Test
    fun leagueChipKeepsOnlyThatLeagueOnTheDay() {
        composeRule.setContent { CalendarHost(onOpenGame = {}) }

        composeRule.onNodeWithTag(sportsCalendarLeagueTag(LEAGUE_NBA)).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NBA)).assertExists()
        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NFL)).assertDoesNotExist()

        composeRule.onNodeWithTag(sportsCalendarLeagueTag(null)).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NFL)).assertExists()
        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NBA)).assertExists()
    }

    @Test
    fun okOnAGameReportsItsId() {
        val opened = mutableListOf<String>()
        composeRule.setContent { CalendarHost(onOpenGame = { opened.add(it) }) }

        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NFL)).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.runOnIdle { assertEquals(listOf(GAME_DAY_ONE_NFL), opened) }
    }

    @Test
    fun manyLeaguesStillShowTheGamesList() {
        composeRule.setContent { CalendarHost(onOpenGame = {}, state = manyLeaguesState()) }

        composeRule.onNodeWithTag(sportsCalendarGameTag("many-0")).assertExists()
        composeRule.onNodeWithTag(SPORTS_CALENDAR_LEAGUE_ROW_TAG).performScrollToIndex(MANY_LEAGUES)
        composeRule.onNodeWithTag(sportsCalendarLeagueTag(manyLeague(MANY_LEAGUES - 1))).assertExists()
    }

    @Test
    fun hiddenScoresAreNeitherShownNorReadOut() {
        composeRule.setContent { CalendarHost(onOpenGame = {}, state = liveState()) }

        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_ONE_NFL)).assertExists()
        listOf("88", "91", "4:12").forEach { hidden ->
            composeRule.onAllNodesWithText(hidden, substring = true, useUnmergedTree = true).assertCountEquals(0)
            composeRule.onAllNodesWithContentDescription(hidden, substring = true, useUnmergedTree = true).assertCountEquals(0)
        }
    }

    @Test
    fun focusStartsOnTheSelectedDayAndComesBackToTheGameLeft() {
        val memory = SportsCalendarMemory()
        var shown by mutableStateOf(true)
        composeRule.setContent { if (shown) CalendarHost(onOpenGame = {}, memory = memory) }
        composeRule.onNodeWithTag(sportsCalendarDayTag(DAY_ONE)).assertIsFocused()

        composeRule.onNodeWithTag(sportsCalendarDayTag(DAY_TWO)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_TWO_NFL)).performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.runOnIdle { shown = false }
        composeRule.runOnIdle { shown = true }

        composeRule.onNodeWithTag(sportsCalendarGameTag(GAME_DAY_TWO_NFL)).assertIsFocused()
    }

    @Composable
    private fun CalendarHost(
        onOpenGame: (String) -> Unit,
        state: SportsCalendarTvState = calendarState(),
        memory: SportsCalendarMemory = remember { SportsCalendarMemory() },
    ) {
        SportsCalendarTvScreen(
            viewModel = state,
            onOpenGame = onOpenGame,
            onBack = {},
            memory = memory,
        )
    }

    private fun manyLeaguesState(): SportsCalendarTvState =
        SportsCalendarTvState(
            days = listOf(SportsCalendarDayDto(date = DAY_ONE, games = MANY_LEAGUES)),
            games =
                (0 until MANY_LEAGUES).map { i ->
                    game(id = "many-$i", league = manyLeague(i), day = DAY_ONE, startUtc = "2026-12-05T18:00:00Z")
                },
        )

    private fun manyLeague(i: Int): String = "lg$i"

    private fun calendarState(): SportsCalendarTvState =
        SportsCalendarTvState(
            days =
                listOf(
                    SportsCalendarDayDto(date = DAY_ONE, games = 2),
                    SportsCalendarDayDto(date = DAY_TWO, games = 1),
                    SportsCalendarDayDto(date = DAY_THREE, games = 0),
                ),
            games =
                listOf(
                    game(GAME_DAY_ONE_NFL, league = "nfl", day = DAY_ONE, startUtc = "2026-12-05T18:00:00Z"),
                    game(GAME_DAY_ONE_NBA, league = "nba", day = DAY_ONE, startUtc = "2026-12-05T23:00:00Z"),
                    game(GAME_DAY_TWO_NFL, league = "nfl", day = DAY_TWO, startUtc = "2026-12-06T18:00:00Z"),
                ),
        )

    private fun liveState(): SportsCalendarTvState =
        SportsCalendarTvState(
            days = listOf(SportsCalendarDayDto(date = DAY_ONE, games = 1, liveGames = 1)),
            games =
                listOf(
                    game(GAME_DAY_ONE_NFL, league = "nfl", day = DAY_ONE, startUtc = "2026-12-05T18:00:00Z").copy(
                        away = ScheduleTeamDto(name = "Away Team", abbr = "AWY", score = "88"),
                        home = ScheduleTeamDto(name = "Home Team", abbr = "HOM", score = "91"),
                        state = SportsContract.STATE_IN,
                        detail = "4:12 - 4th",
                    ),
                ),
        )

    private fun game(
        id: String,
        league: String,
        day: String,
        startUtc: String,
    ): ScheduleGameDto =
        ScheduleGameDto(
            id = id,
            league = league,
            leagueName = league.uppercase(),
            title = "Away at Home",
            away = ScheduleTeamDto(name = "Away Team", abbr = "AWY"),
            home = ScheduleTeamDto(name = "Home Team", abbr = "HOM"),
            day = day,
            startUtc = startUtc,
            state = SportsContract.STATE_PRE,
            channelCount = 2,
        )

    private companion object {
        const val DAY_ONE = "2026-12-05"
        const val DAY_TWO = "2026-12-06"
        const val DAY_THREE = "2026-12-07"
        const val LEAGUE_NBA = "nba"
        const val GAME_DAY_ONE_NFL = "401-nfl"
        const val GAME_DAY_ONE_NBA = "402-nba"
        const val GAME_DAY_TWO_NFL = "403-nfl"
        const val MANY_LEAGUES = 30
    }
}
