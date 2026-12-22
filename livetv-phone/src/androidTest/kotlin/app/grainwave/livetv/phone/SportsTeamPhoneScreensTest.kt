// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_TEAM_GAMES_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_TEAM_PAGE_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_TEAM_RETRY_TAG
import app.grainwave.livetv.phone.sports.TeamBrowserActions
import app.grainwave.livetv.phone.sports.TeamBrowserPhoneContent
import app.grainwave.livetv.phone.sports.TeamPageActions
import app.grainwave.livetv.phone.sports.TeamPagePhoneContent
import app.grainwave.livetv.phone.sports.sportsPhoneCardTag
import app.grainwave.livetv.phone.sports.sportsPhoneLeagueTag
import app.grainwave.livetv.phone.sports.sportsPhoneTeamChannelTag
import app.grainwave.livetv.phone.sports.sportsPhoneTeamRevealTag
import app.grainwave.livetv.phone.sports.sportsPhoneTeamTileFollowTag
import app.grainwave.livetv.phone.sports.sportsPhoneTeamTileTag
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsLeagueOption
import app.grainwave.livetv.sports.SportsTeamPage
import app.grainwave.livetv.sports.TeamBrowserUiState
import app.grainwave.livetv.sports.TeamPageLoadState
import app.grainwave.livetv.sports.TeamPageUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private const val JAZZ_ID = "26"
private const val HAWKS_ID = "1"
private const val LIVE_GAME_ID = "live"

class SportsTeamPhoneScreensTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theFollowToggleAndTheTileActOnTheirOwn() {
        val opened = mutableListOf<String>()
        val toggled = mutableListOf<String>()
        setBrowser(
            TeamBrowserActions(
                onOpenTeam = { league, id -> opened.add("$league:$id") },
                onToggleFollow = { toggled.add(it.id) },
            ),
        )

        composeRule.onNodeWithTag(sportsPhoneTeamTileFollowTag(JAZZ_ID)).assertIsOn()
        composeRule.onNodeWithTag(sportsPhoneTeamTileFollowTag(HAWKS_ID)).assertIsOff().performClick()
        assertEquals(listOf(HAWKS_ID), toggled)
        assertEquals(emptyList<String>(), opened)

        composeRule.onNodeWithTag(sportsPhoneTeamTileTag(JAZZ_ID)).performClick()
        assertEquals(listOf("nba:$JAZZ_ID"), opened)
        assertEquals(1, toggled.size)
    }

    @Test
    fun aTileSaysTheTeamItsFollowStateAndItsChannels() {
        setBrowser()

        composeRule.onNodeWithTag(sportsPhoneTeamTileTag(JAZZ_ID))
            .assertContentDescriptionEquals("Utah Jazz, Following, 1 channel")
        composeRule.onNodeWithTag(sportsPhoneTeamTileTag(HAWKS_ID))
            .assertContentDescriptionEquals("Atlanta Hawks, Not following, No channel")
    }

    @Test
    fun aLeagueTabAsksForItsLeague() {
        val selected = mutableListOf<String>()
        setBrowser(TeamBrowserActions(onSelectLeague = { selected.add(it) }))

        composeRule.onNodeWithTag(sportsPhoneLeagueTag("nfl")).performClick()

        assertEquals(listOf("nfl"), selected)
    }

    @Test
    fun aFailedLoadOffersARetry() {
        var retries = 0
        composeRule.setContent {
            TeamBrowserPhoneContent(
                state = TeamBrowserUiState.Error(SportsError.Unavailable()),
                actions = TeamBrowserActions(onRetry = { retries++ }),
            )
        }

        composeRule.onNodeWithTag(SPORTS_PHONE_TEAM_RETRY_TAG).performClick()

        assertEquals(1, retries)
    }

    @Test
    fun aTeamWithoutAChannelSaysSo() {
        setPage(channels = emptyList())

        composeRule.onNodeWithText("No team channel on this server").assertIsDisplayed()
    }

    @Test
    fun tappingAChannelTunesIt() {
        val tuned = mutableListOf<String>()
        setPage(actions = TeamPageActions(onTuneChannel = { tuned.add(it.id) }))

        composeRule.onNodeWithTag(sportsPhoneTeamChannelTag(1))
            .assertContentDescriptionEquals("FOX (KDFW), Local FOX, 1775")
            .performClick()

        assertEquals(listOf("boxd:2"), tuned)
    }

    @Test
    fun hiddenScoresAreNeitherDrawnNorSpokenUntilRevealed() {
        val revealed = mutableListOf<String>()
        setPage(actions = TeamPageActions(onReveal = { revealed.add(it) }))

        scrollPageTo(sportsPhoneTeamRevealTag(LIVE_GAME_ID))
        composeRule.onNodeWithTag(sportsPhoneCardTag(LIVE_GAME_ID))
            .assertContentDescriptionEquals("NBA, Utah Jazz at New York Knicks, Live")
        composeRule.onNodeWithText("88").assertDoesNotExist()
        composeRule.onNodeWithText("4:32", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag(sportsPhoneTeamRevealTag(LIVE_GAME_ID)).performClick()
        assertEquals(listOf(LIVE_GAME_ID), revealed)
    }

    @Test
    fun aRevealedGameShowsItsScoreAndOpensItsDetail() {
        val opened = mutableListOf<String>()
        setPage(actions = TeamPageActions(onOpenGame = { opened.add(it) }), revealed = listOf(LIVE_GAME_ID))

        scrollPageTo(sportsPhoneCardTag(LIVE_GAME_ID))
        composeRule.onNodeWithTag(sportsPhoneTeamRevealTag(LIVE_GAME_ID)).assertDoesNotExist()
        composeRule.onNodeWithTag(sportsPhoneCardTag(LIVE_GAME_ID))
            .assertTextContains("88")
            .assertTextContains("4:32 - 3RD")
            .performClick()

        assertEquals(listOf(LIVE_GAME_ID), opened)
    }

    @Test
    fun onlyAWideWindowPutsTheGamesInTheirOwnColumn() {
        setPage(widthDp = 1800)
        composeRule.onNodeWithTag(SPORTS_PHONE_TEAM_GAMES_TAG).assertExists()
    }

    @Test
    fun aNarrowWindowHasOneColumn() {
        setPage(widthDp = 400)
        composeRule.onNodeWithTag(SPORTS_PHONE_TEAM_GAMES_TAG).assertDoesNotExist()
    }

    private fun scrollPageTo(tag: String) {
        composeRule.onNodeWithTag(SPORTS_PHONE_TEAM_PAGE_TAG).performScrollToNode(hasTestTag(tag))
    }

    private fun setBrowser(actions: TeamBrowserActions = TeamBrowserActions()) {
        composeRule.setContent {
            TeamBrowserPhoneContent(
                state = TeamBrowserUiState.Ready(
                    leagues = listOf(SportsLeagueOption("nfl", "NFL"), SportsLeagueOption("nba", "NBA")),
                    selectedLeague = "nba",
                    teams = listOf(
                        SportsTeamDto(id = HAWKS_ID, league = "nba", name = "Atlanta Hawks", abbr = "ATL"),
                        jazz.copy(followed = true),
                    ),
                ),
                actions = actions,
            )
        }
    }

    private fun setPage(
        actions: TeamPageActions = TeamPageActions(),
        channels: List<TeamChannelDto> = listOf(
            TeamChannelDto(id = "boxd:1", num = "1774", name = "[NBA] UTAH JAZZ"),
            TeamChannelDto(id = "boxd:2", num = "1775", name = "Local FOX", label = "FOX (KDFW)"),
        ),
        revealed: List<String> = emptyList(),
        widthDp: Int = 400,
    ) {
        composeRule.setContent {
            TeamPagePhoneContent(
                state = TeamPageUiState(
                    load = TeamPageLoadState.Ready(SportsTeamPage(team = jazz, channels = channels)),
                    nextGames = listOf(liveGame),
                    hideScores = true,
                ),
                leagueName = "NBA",
                revealedGameIds = revealed,
                actions = actions,
                modifier = Modifier.requiredWidth(widthDp.dp),
            )
        }
    }

    private val jazz =
        SportsTeamDto(
            id = JAZZ_ID,
            league = "nba",
            name = "Utah Jazz",
            abbr = "UTAH",
            color = "#4e008e",
            altColor = "#79a3dc",
            channelCount = 1,
        )

    private val liveGame =
        ScheduleGameDto(
            id = LIVE_GAME_ID,
            league = "nba",
            leagueName = "NBA",
            title = "UTAH @ NY",
            away = ScheduleTeamDto(espnId = JAZZ_ID, name = "Utah Jazz", abbr = "UTAH", score = "88"),
            home = ScheduleTeamDto(espnId = "18", name = "New York Knicks", abbr = "NY", score = "91"),
            startUtc = "2026-12-24T00:30:00Z",
            state = SportsContract.STATE_IN,
            detail = "4:32 - 3rd",
        )
}
