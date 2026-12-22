// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTestApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_ALL_CHANNELS_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_FOLLOW_TEAMS_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_HUB_REVEAL_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_LIST_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_RAIL_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_TEAMS_TAG
import app.grainwave.livetv.phone.sports.SportsChannelLoad
import app.grainwave.livetv.phone.sports.SportsHubActions
import app.grainwave.livetv.phone.sports.SportsHubExtras
import app.grainwave.livetv.phone.sports.SportsHubPhoneContent
import app.grainwave.livetv.phone.sports.sportsPhoneCardTag
import app.grainwave.livetv.phone.sports.sportsPhoneChannelsTag
import app.grainwave.livetv.phone.sports.sportsPhoneWatchTag
import app.grainwave.livetv.sports.FeaturedGame
import app.grainwave.livetv.sports.FeaturedReason
import app.grainwave.livetv.sports.SportsHubSections
import app.grainwave.livetv.sports.SportsHubUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private const val FEATURED_GAME_ID = "1"
private const val LIVE_GAME_ID = "2"
private const val FINAL_GAME_ID = "4"

class SportsHubPhoneScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hiddenScoresAreNeitherDrawnNorSpoken() {
        setHub(hideScores = true)

        composeRule.onNodeWithTag(SPORTS_PHONE_HUB_REVEAL_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(sportsPhoneCardTag(FEATURED_GAME_ID))
            .assertContentDescriptionEquals("NFL, Las Vegas Raiders at Denver Broncos, Live")
        composeRule.onNodeWithText("17").assertDoesNotExist()
        composeRule.onNodeWithText("04:10").assertDoesNotExist()

        scrollTo(sportsPhoneCardTag(FINAL_GAME_ID)).assertTextContains("FINAL")
            .assertContentDescriptionEquals("NFL, Kansas City Chiefs at Buffalo Bills, Final")
        composeRule.onNodeWithText("27").assertDoesNotExist()
    }

    @Test
    fun scoresAndTheClockShowWhenTheyAreNotHidden() {
        setHub(hideScores = false)

        composeRule.onNodeWithTag(SPORTS_PHONE_HUB_REVEAL_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(sportsPhoneCardTag(FEATURED_GAME_ID))
            .assertTextContains("17")
            .assertTextContains("04:10")
        scrollTo(sportsPhoneCardTag(FINAL_GAME_ID)).assertTextContains("27").assertTextContains("24")
    }

    @Test
    fun revealAsksForTheFeaturedGameOnly() {
        val revealed = mutableListOf<String>()
        setHub(hideScores = true, actions = SportsHubActions(onReveal = { revealed.add(it) }))

        composeRule.onNodeWithTag(SPORTS_PHONE_HUB_REVEAL_TAG).performClick()

        assertEquals(listOf(FEATURED_GAME_ID), revealed)
    }

    @Test
    fun tappingAGameOfTodayOpensItsDetail() {
        val opened = mutableListOf<String>()
        setHub(hideScores = true, actions = SportsHubActions(onOpenGame = { opened.add(it) }))

        scrollTo(sportsPhoneCardTag(FINAL_GAME_ID)).performClick()

        assertEquals(listOf(FINAL_GAME_ID), opened)
    }

    @Test
    fun aLiveGameTunesOnTapAndLeadsToItsChannelsOtherwise() {
        val tuned = mutableListOf<String>()
        val opened = mutableListOf<String>()
        setHub(
            hideScores = true,
            actions = SportsHubActions(onTuneGame = { tuned.add(it.id) }, onOpenGame = { opened.add(it) }),
        )

        scrollTo(sportsPhoneCardTag(LIVE_GAME_ID)).performClick()
        assertEquals(listOf(LIVE_GAME_ID), tuned)

        composeRule.onNodeWithTag(sportsPhoneChannelsTag(LIVE_GAME_ID)).performClick()
        composeRule.onNodeWithTag(sportsPhoneCardTag(LIVE_GAME_ID)).performTouchInput { longClick() }
        assertEquals(listOf(LIVE_GAME_ID, LIVE_GAME_ID), opened)
        assertEquals(1, tuned.size)
    }

    @Test
    fun theFeaturedGameOffersTwoChannelsAndTheFullList() {
        val tuned = mutableListOf<String>()
        val opened = mutableListOf<String>()
        setHub(
            hideScores = true,
            actions = SportsHubActions(onTuneChannel = { tuned.add(it.name) }, onOpenGame = { opened.add(it) }),
        )

        scrollTo(sportsPhoneCardTag(FEATURED_GAME_ID))
        composeRule.onNodeWithTag(sportsPhoneWatchTag(1)).performClick()
        composeRule.onNodeWithTag(SPORTS_PHONE_ALL_CHANNELS_TAG).performClick()

        assertEquals(listOf("Channel 1"), tuned)
        assertEquals(listOf(FEATURED_GAME_ID), opened)
    }

    @Test
    fun aViewerWithoutFollowsIsLedToTheTeams() {
        var opened = 0
        setHub(hideScores = true, actions = SportsHubActions(onOpenTeams = { opened++ }), widthDp = 360)

        composeRule.onNodeWithTag(SPORTS_PHONE_TEAMS_TAG).performClick()
        scrollTo(SPORTS_PHONE_FOLLOW_TEAMS_TAG).performClick()

        assertEquals(2, opened)
    }

    @Test
    fun teamsAreAbsentWithoutTeamSupport() {
        setHub(hideScores = true, teamsSupported = false)

        composeRule.onNodeWithTag(SPORTS_PHONE_TEAMS_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(SPORTS_PHONE_FOLLOW_TEAMS_TAG).assertDoesNotExist()
    }

    @Test
    fun aNarrowWindowHasNoRail() {
        setHub(hideScores = true, widthDp = 400)

        composeRule.onNodeWithTag(SPORTS_PHONE_RAIL_TAG).assertDoesNotExist()
    }

    @Test
    fun aWideWindowPutsTheTeamsInARail() {
        setHub(hideScores = true, widthDp = 1800)

        composeRule.onNodeWithTag(SPORTS_PHONE_RAIL_TAG).assertExists()
        composeRule.onNodeWithTag(SPORTS_PHONE_FOLLOW_TEAMS_TAG).assertExists()
    }

    private fun scrollTo(tag: String): SemanticsNodeInteraction {
        composeRule.onNodeWithTag(SPORTS_PHONE_LIST_TAG).performScrollToNode(hasTestTag(tag))
        return composeRule.onNodeWithTag(tag)
    }

    private fun setHub(
        hideScores: Boolean,
        actions: SportsHubActions = SportsHubActions(),
        teamsSupported: Boolean = true,
        widthDp: Int? = null,
    ) {
        composeRule.setContent {
            SportsHubPhoneContent(
                state = SportsHubUiState(
                    loading = false,
                    hideScores = hideScores,
                    teamsSupported = teamsSupported,
                    sections = sections(),
                ),
                extras = SportsHubExtras(
                    featuredChannels = SportsChannelLoad.Ready(
                        List(4) { DetailChannelDto(idx = it, id = "boxd:$it", num = "$it", name = "Channel $it", title = "") },
                    ),
                ),
                actions = actions,
                modifier = if (widthDp == null) Modifier else Modifier.requiredWidth(widthDp.dp),
            )
        }
    }

    private fun sections(): SportsHubSections =
        SportsHubSections(
            featured = FeaturedGame(
                game(
                    id = FEATURED_GAME_ID,
                    state = SportsContract.STATE_IN,
                    detail = "Q2 04:10",
                    away = ScheduleTeamDto(espnId = "13", name = "Las Vegas Raiders", abbr = "LV", record = "5-7", score = "10"),
                    home = ScheduleTeamDto(espnId = "7", name = "Denver Broncos", abbr = "DEN", record = "8-4", score = "17"),
                ),
                FeaturedReason.LIVE,
            ),
            alsoLive = listOf(game(id = LIVE_GAME_ID, state = SportsContract.STATE_IN, detail = "Q3 01:55")),
            today = listOf(
                game(
                    id = FINAL_GAME_ID,
                    state = SportsContract.STATE_POST,
                    detail = "Final",
                    away = ScheduleTeamDto(espnId = "12", name = "Kansas City Chiefs", abbr = "KC", record = "11-1", score = "27", winner = true),
                    home = ScheduleTeamDto(espnId = "2", name = "Buffalo Bills", abbr = "BUF", record = "9-3", score = "24", winner = false),
                ),
            ),
        )

    private fun game(
        id: String,
        state: String,
        detail: String,
        away: ScheduleTeamDto? = null,
        home: ScheduleTeamDto? = null,
    ) = ScheduleGameDto(
        id = id,
        league = "nfl",
        leagueName = "NFL",
        title = "Bills at Jets",
        away = away,
        home = home,
        startUtc = "2026-12-05T13:00:00Z",
        state = state,
        detail = detail,
        network = "ESPN",
        channelCount = 2,
    )
}
