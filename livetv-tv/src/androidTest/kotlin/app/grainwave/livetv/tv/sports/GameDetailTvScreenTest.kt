// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GameDetailTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hiddenScoresNeverRenderScoreOrRecordText() {
        composeRule.setContent { GameHost(hideScores = true) }

        composeRule.onNodeWithText("Final").assertExists()
        composeRule.onNodeWithText("27").assertDoesNotExist()
        composeRule.onNodeWithText("24").assertDoesNotExist()
        composeRule.onNodeWithText("11-1").assertDoesNotExist()
        composeRule.onNodeWithTag(GAME_DETAIL_REVEAL_TAG).assertExists()
    }

    @Test
    fun revealShowsHiddenScoresForThisGame() {
        composeRule.setContent { GameHost(hideScores = true) }

        composeRule.onNodeWithTag(GAME_DETAIL_REVEAL_TAG).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.onNodeWithText("27").assertExists()
        composeRule.onNodeWithText("24").assertExists()
        composeRule.onNodeWithText("11-1").assertExists()
        composeRule.onNodeWithTag(GAME_DETAIL_REVEAL_TAG).assertDoesNotExist()
    }

    @Test
    fun channelRowReportsItsChannelIdWhenTapped() {
        val tuned = mutableListOf<String>()
        composeRule.setContent { GameHost(hideScores = false, onTune = { tuned.add(it.id) }) }

        composeRule.onNodeWithTag(gameDetailChannelTag(0)).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.runOnIdle { assertEquals(listOf(CHANNEL_ID), tuned) }
    }

    @Composable
    private fun GameHost(
        hideScores: Boolean,
        onTune: (DetailChannelDto) -> Unit = {},
    ) {
        var revealing by remember { mutableStateOf(false) }
        GameDetailTvContent(
            state = finalGame(hideScores).copy(revealing = revealing),
            reminded = false,
            onTuneChannel = onTune,
            onToggleFollow = {},
            onRemind = {},
            onReveal = { revealing = true },
            onBack = {},
            onRetry = {},
        )
    }

    private fun finalGame(hideScores: Boolean): GameDetailUiState {
        val game =
            ScheduleGameDto(
                id = "401",
                league = "nfl",
                leagueName = "NFL",
                title = "Chiefs at Bills",
                away =
                    ScheduleTeamDto(
                        espnId = "12",
                        name = "Kansas City Chiefs",
                        abbr = "KC",
                        record = "11-1",
                        score = "27",
                        winner = true,
                    ),
                home =
                    ScheduleTeamDto(
                        espnId = "2",
                        name = "Buffalo Bills",
                        abbr = "BUF",
                        record = "9-3",
                        score = "24",
                        winner = false,
                    ),
                startUtc = "2026-12-06T18:00:00Z",
                state = SportsContract.STATE_POST,
                detail = "Final",
            )
        val channel =
            DetailChannelDto(
                idx = 0,
                id = CHANNEL_ID,
                num = "42",
                name = "Game Channel",
                source = SportsContract.CHANNEL_SOURCE_TEAMARR,
                title = "Chiefs at Bills",
                onNow = true,
            )
        return GameDetailUiState(
            detail = GameDetailLoadState.Ready(GameDetailResponse(game = game, channels = listOf(channel))),
            hideScores = hideScores,
        )
    }

    private companion object {
        const val CHANNEL_ID = "boxd:42"
    }
}
