// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.buildSportsHubSections
import app.grainwave.livetv.sports.buildSportsRows
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SportsHubTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun focusStartsOnTheFirstChannelOfTheFeaturedGame() {
        setHub(listOf(liveGame("1"), upcomingGame()))

        composeRule.onNodeWithTag(SPORTS_HUB_FEATURED_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(sportsHubSlotTag(0)).assertIsFocused()
    }

    @Test
    fun okTunesALiveGameAndOpensAnUpcomingOne() {
        val tuned = mutableListOf<String>()
        val opened = mutableListOf<String>()
        setHub(
            games = listOf(liveGame("1"), liveGame("2"), upcomingGame()),
            actions = SportsHubActions(onTuneGame = { tuned.add(it.id) }, onOpenGame = { opened.add(it.id) }),
        )

        click(sportsHubSlotTag(0))
        click(sportsHubCardTag("2"))
        click(sportsHubCardTag(UPCOMING_GAME_ID))

        composeRule.runOnIdle {
            assertEquals(listOf("1", "2"), tuned)
            assertEquals(listOf(UPCOMING_GAME_ID), opened)
        }
    }

    @Test
    fun hiddenScoresAreNotComposedUntilRevealed() {
        val memory = SportsHubMemory()
        setHub(
            games = listOf(liveGame("1"), finalGame()),
            memory = memory,
            actions = SportsHubActions(onReveal = { memory.revealedGames += it.id }),
        )

        listOf("88", "91", "4:12", "27", "24").forEach { hidden ->
            composeRule.onAllNodesWithText(hidden, substring = true).assertCountEquals(0)
        }

        click(SPORTS_HUB_REVEAL_TAG)

        composeRule.onNodeWithText("88").assertExists()
        composeRule.onNodeWithText("4:12").assertExists()
        composeRule.onAllNodesWithText("27", substring = true).assertCountEquals(0)
    }

    @Test
    fun aRefreshDoesNotMoveFocus() {
        var games by mutableStateOf(listOf(liveGame("1"), liveGame("2")))
        composeRule.setContent { Hub(games = games) }
        composeRule.onNodeWithTag(sportsHubCardTag("2")).performSemanticsAction(SemanticsActions.RequestFocus)

        composeRule.runOnIdle { games = listOf(liveGame("1"), liveGame("0"), liveGame("2")) }

        composeRule.onNodeWithTag(sportsHubCardTag("2")).assertIsFocused()
    }

    @Test
    fun comingBackFocusesTheElementLeft() {
        val memory = SportsHubMemory()
        memory.place = SportsHubPlace(SportsHubKeys.today(UPCOMING_GAME_ID), mainIndex = 0, mainOffset = 0, railIndex = 0, railOffset = 0)

        setHub(listOf(liveGame("1"), upcomingGame()), memory = memory)

        composeRule.onNodeWithTag(sportsHubCardTag(UPCOMING_GAME_ID)).assertIsFocused()
    }

    @Test
    fun closingPickerAfterFocusedGameMovesFocusesReplacementTile() {
        var games by mutableStateOf(listOf(liveGame("1"), liveGame("2"), liveGame("3"), liveGame("4")))
        var pickerGame by mutableStateOf<ScheduleGameDto?>(null)
        var pickerDismissals by mutableIntStateOf(0)
        composeRule.setContent {
            Hub(
                games = games,
                pickerOpen = pickerGame != null,
                restoreFocusCount = pickerDismissals,
            )
            pickerGame?.let { current ->
                SportsChannelPickerDialog(
                    game = current,
                    channels = CHANNELS,
                    playback = SportsPlaybackHelper(),
                    teamChannels = false,
                    isFollowed = { false },
                    onTune = { pickerGame = null },
                    onFollowTeam = {},
                    onOpenDetails = { pickerGame = null },
                    onSetReminder = {
                        pickerGame = null
                        pickerDismissals++
                    },
                    onDismiss = {
                        pickerGame = null
                        pickerDismissals++
                    },
                )
            }
        }
        composeRule.onNodeWithTag(sportsHubCardTag("3")).performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithTag(sportsHubCardTag("3")).assertIsFocused()

        composeRule.runOnIdle { pickerGame = liveGame("3") }
        composeRule.onNodeWithTag(SPORTS_CHANNEL_PICKER_TAG).assertExists()

        composeRule.runOnIdle { games = listOf(liveGame("1"), liveGame("2"), liveGame("4")) }
        composeRule.runOnIdle { games = listOf(liveGame("1"), liveGame("2"), liveGame("4"), liveGame("5")) }

        composeRule.runOnIdle {
            pickerGame = null
            pickerDismissals++
        }

        composeRule.onNodeWithTag(sportsHubCardTag("4")).assertIsFocused()
    }

    @Test
    fun focusOutsideTheHubIsNotStolenOnRefreshOrNavigationClose() {
        var games by mutableStateOf(listOf(liveGame("1"), liveGame("2"), liveGame("3")))
        var pickerOpen by mutableStateOf(false)
        composeRule.setContent {
            Column {
                Box(Modifier.size(40.dp).focusable().testTag("outside"))
                Hub(games = games, modifier = Modifier.weight(1f), pickerOpen = pickerOpen)
            }
        }
        composeRule.onNodeWithTag(sportsHubCardTag("2")).performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithTag("outside").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.onNodeWithTag("outside").assertIsFocused()

        composeRule.runOnIdle { games = listOf(liveGame("1"), liveGame("3")) }
        composeRule.onNodeWithTag("outside").assertIsFocused()

        composeRule.runOnIdle { pickerOpen = true }
        composeRule.runOnIdle { pickerOpen = false }
        composeRule.onNodeWithTag("outside").assertIsFocused()
    }

    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun setHub(
        games: List<ScheduleGameDto>,
        memory: SportsHubMemory = SportsHubMemory(),
        actions: SportsHubActions = SportsHubActions(),
    ) {
        composeRule.setContent { Hub(games, memory, actions) }
    }

    @Composable
    private fun Hub(
        games: List<ScheduleGameDto>,
        memory: SportsHubMemory = remember { SportsHubMemory() },
        actions: SportsHubActions = SportsHubActions(),
        modifier: Modifier = Modifier,
        pickerOpen: Boolean = false,
        restoreFocusCount: Int = 0,
    ) {
        SportsHubTvContent(
            state =
                SportsHubUiState(
                    loading = false,
                    hideScores = true,
                    rows = buildSportsRows(games),
                    sections = buildSportsHubSections(games = games, followedTeams = emptyList(), nowMs = NOW_MS, today = TODAY),
                ),
            slots = featuredSlots(CHANNELS, SportsPlaybackHelper().tuneOrder(CHANNELS)),
            today = LocalDate.parse(TODAY),
            actions = actions,
            modifier = modifier,
            memory = memory,
            pickerOpen = pickerOpen,
            restoreFocusCount = restoreFocusCount,
        )
    }

    private fun liveGame(id: String): ScheduleGameDto =
        ScheduleGameDto(
            id = id,
            league = "nba",
            leagueName = "NBA",
            title = "Jazz at Nuggets",
            away = ScheduleTeamDto(espnId = "26", name = "Utah Jazz", abbr = "UTA", score = "88"),
            home = ScheduleTeamDto(espnId = "7", name = "Denver Nuggets", abbr = "DEN", score = "91"),
            day = TODAY,
            startUtc = "2026-12-05T13:00:00Z",
            state = SportsContract.STATE_IN,
            detail = "4:12 - 4th",
            channelCount = 1,
            onNow = true,
        )

    private fun upcomingGame(): ScheduleGameDto =
        ScheduleGameDto(
            id = UPCOMING_GAME_ID,
            league = "nfl",
            leagueName = "NFL",
            title = "49ers at Seahawks",
            day = TODAY,
            startUtc = "2026-12-05T20:00:00Z",
            state = SportsContract.STATE_PRE,
        )

    private fun finalGame(): ScheduleGameDto =
        ScheduleGameDto(
            id = "final",
            league = "nfl",
            leagueName = "NFL",
            title = "Chiefs at Bills",
            away = ScheduleTeamDto(espnId = "12", name = "Kansas City Chiefs", abbr = "KC", score = "27", winner = true),
            home = ScheduleTeamDto(espnId = "2", name = "Buffalo Bills", abbr = "BUF", score = "24", winner = false),
            day = TODAY,
            startUtc = "2026-12-05T01:00:00Z",
            state = SportsContract.STATE_POST,
            detail = "Final",
        )

    private companion object {
        val NOW_MS: Long = Instant.parse("2026-12-05T15:00:00Z").toEpochMilli()
        const val TODAY = "2026-12-05"
        const val UPCOMING_GAME_ID = "upcoming"
        val CHANNELS =
            listOf(DetailChannelDto(idx = 0, id = "boxd:7", num = "620", name = "ESPN", title = "Jazz at Nuggets", onNow = true))
    }
}
