// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTestApi::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.sports.SportsLeagueOption
import app.grainwave.livetv.sports.TeamBrowserUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TeamBrowserTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun comingBackFocusesTheTileThatOpenedThePage() {
        val memory = TeamBrowserMemory()
        var onPage by mutableStateOf(false)
        composeRule.setContent {
            if (!onPage) {
                TeamBrowserTvContent(
                    state = browser("nfl"),
                    actions = TeamBrowserActions(onOpenTeam = { onPage = true }),
                    memory = memory,
                )
            }
        }
        composeRule.onNodeWithTag(teamBrowserLeagueTag("nfl")).assertIsFocused()

        focus(teamBrowserTeamTag("nfl", "6"))
        composeRule.onNodeWithTag(teamBrowserTeamTag("nfl", "6")).performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle {
            assertEquals(true, onPage)
            onPage = false
        }

        composeRule.onNodeWithTag(teamBrowserTeamTag("nfl", "6")).assertIsFocused()
    }

    @Test
    fun aHeldOkFollowsTheTeamAndKeepsFocus() {
        var followed by mutableStateOf(emptySet<String>())
        val opened = mutableListOf<String>()
        composeRule.setContent {
            TeamBrowserTvContent(
                state = browser("nfl", followed),
                actions =
                    TeamBrowserActions(
                        onOpenTeam = { opened.add(it.id) },
                        onToggleFollow = { followed = if (it.followed) followed - it.id else followed + it.id },
                    ),
            )
        }
        val tile = composeRule.onNodeWithTag(teamBrowserTeamTag("nfl", "2"))
        focus(teamBrowserTeamTag("nfl", "2"))
        tile.assertContentDescriptionContains("Not following", substring = true)

        tile.performKeyInput {
            keyDown(Key.DirectionCenter)
            advanceEventTime(1_500)
            keyUp(Key.DirectionCenter)
        }

        tile.assertIsFocused()
        tile.assertContentDescriptionContains("Team 2, Following, 4 channels")
        composeRule.runOnIdle {
            assertEquals(setOf("2"), followed)
            assertEquals(emptyList<String>(), opened)
        }
    }

    @Test
    fun upFromTheGridReturnsToTheLeagueItShows() {
        composeRule.setContent {
            var league by remember { mutableStateOf("nfl") }
            TeamBrowserTvContent(
                state = browser(league),
                actions = TeamBrowserActions(onSelectLeague = { league = it }),
            )
        }

        composeRule.onNodeWithTag(teamBrowserLeagueTag("nba")).performSemanticsAction(SemanticsActions.OnClick)
        focus(teamBrowserTeamTag("nba", "4"))
        composeRule.onNodeWithTag(teamBrowserTeamTag("nba", "4")).performKeyInput { pressKey(Key.DirectionUp) }

        composeRule.onNodeWithTag(teamBrowserLeagueTag("nba")).assertIsFocused()
    }

    private fun focus(tag: String) {
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithTag(tag).assertIsFocused()
    }

    private fun browser(
        league: String,
        followed: Set<String> = emptySet(),
    ): TeamBrowserUiState.Ready =
        TeamBrowserUiState.Ready(
            leagues = listOf(SportsLeagueOption("nfl", "NFL"), SportsLeagueOption("nba", "NBA")),
            selectedLeague = league,
            teams =
                (1..12).map { index ->
                    SportsTeamDto(
                        id = "$index",
                        league = league,
                        name = "Team $index",
                        shortName = "Team $index",
                        abbr = "T$index",
                        color = "#A40227",
                        followed = "$index" in followed,
                        channelCount = 4,
                    )
                },
        )
}
