// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.sports.SportsTeamPage
import app.grainwave.livetv.sports.TeamPageLoadState
import app.grainwave.livetv.sports.TeamPageUiState
import java.time.LocalDate
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TeamPageTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun focusStartsOnTheFirstChannelOnceThePageLoads() {
        var state by mutableStateOf(TeamPageUiState())
        composeRule.setContent { Page(state) }
        composeRule.onNodeWithTag(TEAM_PAGE_STATUS_TAG).assertIsDisplayed()

        composeRule.runOnIdle { state = page() }

        composeRule.onNodeWithTag(teamPageChannelTag("boxd:7")).assertIsFocused()
    }

    @Test
    fun withoutAChannelFocusStartsOnFollow() {
        composeRule.setContent { Page(page(channels = emptyList())) }

        composeRule.onNodeWithText("No team channel on this server").assertIsDisplayed()
        composeRule.onNodeWithTag(TEAM_PAGE_FOLLOW_TAG).assertIsFocused()
    }

    @Test
    fun aFollowToggleKeepsFocus() {
        composeRule.setContent {
            var followed by remember { mutableStateOf(false) }
            Page(page().copy(followed = followed), TeamPageActions(onToggleFollow = { followed = !followed }))
        }
        val follow = composeRule.onNodeWithTag(TEAM_PAGE_FOLLOW_TAG)
        follow.performSemanticsAction(SemanticsActions.RequestFocus)
        follow.assertIsOff()

        follow.performSemanticsAction(SemanticsActions.OnClick)

        follow.assertIsOn()
        follow.assertIsFocused()
    }

    @Test
    fun hiddenScoresAreNotComposedUntilRevealed() {
        val memory = TeamPageMemory()
        composeRule.setContent {
            Page(page(), TeamPageActions(onReveal = { memory.revealedGames += it }), memory)
        }
        listOf("88", "91", "4:12").forEach { hidden ->
            composeRule.onAllNodesWithText(hidden, substring = true).assertCountEquals(0)
        }

        val reveal = composeRule.onNodeWithTag(TEAM_PAGE_REVEAL_TAG)
        reveal.performSemanticsAction(SemanticsActions.RequestFocus)
        reveal.performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNodeWithTag(TEAM_PAGE_REVEAL_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("88", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("4:12", substring = true, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(teamPageGameTag("live")).assertIsFocused()
    }

    @Test
    fun duplicateChannelAndGameIdsRenderWithoutCrashing() {
        var state by mutableStateOf(TeamPageUiState())
        composeRule.setContent { Page(state) }
        composeRule.onNodeWithTag(TEAM_PAGE_STATUS_TAG).assertIsDisplayed()

        composeRule.runOnIdle {
            state =
                page(
                    channels = listOf(CHANNELS.first(), CHANNELS.first()),
                    games = listOf(GAMES.first(), GAMES.first()),
                )
        }

        val channels = composeRule.onAllNodesWithTag(teamPageChannelTag("boxd:7"))
        channels.assertCountEquals(2)
        // The focused tile is drawn on top, which also moves it to the end of the node list.
        val lefts = channels.fetchSemanticsNodes().associate { node ->
            node.config[SemanticsProperties.Focused] to node.positionInRoot.x
        }
        assertTrue(lefts.getValue(true) < lefts.getValue(false))
        composeRule.onAllNodesWithTag(teamPageGameTag("live")).assertCountEquals(2)
    }

    @Composable
    private fun Page(
        state: TeamPageUiState,
        actions: TeamPageActions = TeamPageActions(),
        memory: TeamPageMemory = remember { TeamPageMemory() },
    ) {
        TeamPageTvContent(state = state, today = LocalDate.parse("2026-12-05"), actions = actions, memory = memory)
    }

    private fun page(
        channels: List<TeamChannelDto> = CHANNELS,
        games: List<ScheduleGameDto> = GAMES,
    ): TeamPageUiState =
        TeamPageUiState(
            load = TeamPageLoadState.Ready(SportsTeamPage(team = JAZZ, channels = channels, games = games)),
            nextGames = games,
            hideScores = true,
        )

    private companion object {
        val JAZZ =
            SportsTeamDto(
                id = "26",
                league = "nba",
                name = "Utah Jazz",
                shortName = "Jazz",
                abbr = "UTAH",
                location = "Utah",
                color = "#4E008E",
                altColor = "#79A3DC",
            )
        val CHANNELS =
            listOf(
                TeamChannelDto(id = "boxd:7", num = "620", name = "Jazz TV", label = "Team"),
                TeamChannelDto(id = "boxd:8", num = "621", name = "Jazz TV 2"),
            )
        val GAMES =
            listOf(
                ScheduleGameDto(
                    id = "live",
                    league = "nba",
                    leagueName = "NBA",
                    title = "Jazz at Nuggets",
                    away = ScheduleTeamDto(espnId = "26", name = "Utah Jazz", abbr = "UTAH", score = "88"),
                    home = ScheduleTeamDto(espnId = "7", name = "Denver Nuggets", abbr = "DEN", score = "91"),
                    startUtc = "2026-12-05T13:00:00Z",
                    state = SportsContract.STATE_IN,
                    detail = "4:12 - 4th",
                    onNow = true,
                ),
                ScheduleGameDto(
                    id = "next",
                    league = "nba",
                    leagueName = "NBA",
                    title = "Lakers at Jazz",
                    away = ScheduleTeamDto(espnId = "13", name = "Los Angeles Lakers", abbr = "LAL"),
                    home = ScheduleTeamDto(espnId = "26", name = "Utah Jazz", abbr = "UTAH"),
                    startUtc = "2026-12-07T02:00:00Z",
                    state = SportsContract.STATE_PRE,
                ),
            )
    }
}
