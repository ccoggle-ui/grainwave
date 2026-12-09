// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTestApi::class)

package app.grainwave.livetv.phone

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.phone.sports.SportsHubPhoneContent
import app.grainwave.livetv.phone.sports.sportsPhoneCardTag
import app.grainwave.livetv.phone.sports.sportsPhoneTuneTag
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.buildSportsRows
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private const val LIVE_GAME_ID = "1"
private const val FINAL_GAME_ID = "4"
private const val LATER_TODAY = "Later today"
private val NOW_MS: Long = Instant.parse("2026-12-05T15:00:00Z").toEpochMilli()

class SportsHubPhoneScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hiddenScoresNeverRenderDigits() {
        setHub(hideScores = true)

        composeRule.onNodeWithText("Final").assertIsDisplayed()
        composeRule.onNodeWithText("27").assertDoesNotExist()
        composeRule.onNodeWithText("24").assertDoesNotExist()
    }

    @Test
    fun finalScoresShowWhenScoresAreNotHidden() {
        setHub(hideScores = false)

        composeRule.onNodeWithText("27").assertIsDisplayed()
        composeRule.onNodeWithText("24").assertIsDisplayed()
    }

    @Test
    fun tappingACardOpensTheGameDetail() {
        val opened = mutableListOf<String>()
        setHub(hideScores = true, onOpen = { opened.add(it) })

        composeRule.onNodeWithTag(sportsPhoneCardTag(FINAL_GAME_ID)).performClick()

        assertEquals(listOf(FINAL_GAME_ID), opened)
    }

    @Test
    fun channelActionTunesTheGameAndReadsNetworkAndChannelCount() {
        val tuned = mutableListOf<String>()
        setHub(hideScores = true, onTune = { tuned.add(it) })

        composeRule.onAllNodesWithText("ESPN - 2 channels")[0].assertIsDisplayed()
        composeRule.onAllNodesWithTag(sportsPhoneTuneTag(LIVE_GAME_ID))[0].performClick()

        assertEquals(listOf(LIVE_GAME_ID), tuned)
    }

    private fun setHub(
        hideScores: Boolean,
        onTune: (String) -> Unit = {},
        onOpen: (String) -> Unit = {},
    ) {
        composeRule.setContent {
            SportsHubPhoneContent(
                state = SportsHubUiState(
                    loading = false,
                    hideScores = hideScores,
                    rows = buildSportsRows(scheduleGames()),
                ),
                nowMs = NOW_MS,
                laterTodayTitle = LATER_TODAY,
                notice = null,
                onTuneGame = { game -> onTune(game.id) },
                onOpenGame = onOpen,
                onOpenCalendar = {},
            )
        }
    }

    private fun scheduleGames(): List<ScheduleGameDto> =
        listOf(
            ScheduleGameDto(
                id = LIVE_GAME_ID,
                league = "nfl",
                leagueName = "NFL",
                title = "Bills at Jets",
                startUtc = "2026-12-05T13:00:00Z",
                state = SportsContract.STATE_IN,
                detail = "Q2 04:10",
                network = "ESPN",
                channelCount = 2,
                onNow = true,
            ),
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
            ),
        )
}
