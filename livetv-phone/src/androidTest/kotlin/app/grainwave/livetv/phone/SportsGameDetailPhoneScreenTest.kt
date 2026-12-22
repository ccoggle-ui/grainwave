// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.InjuryTeamDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_BOARD_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_CHANNELS_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_INJURIES_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_LIST_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_ODDS_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_REVEAL_TAG
import app.grainwave.livetv.phone.sports.GameDetailActions
import app.grainwave.livetv.phone.sports.GameDetailPhoneContent
import app.grainwave.livetv.phone.sports.PhoneCalendarLoad
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_CALENDAR_EMPTY_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_TEAM_RETRY_TAG
import app.grainwave.livetv.phone.sports.SportsCalendarPhoneContent
import app.grainwave.livetv.phone.sports.SportsChannelSection
import app.grainwave.livetv.phone.sports.gameDetailPhoneAllChannelsTag
import app.grainwave.livetv.phone.sports.gameDetailPhoneChannelTag
import app.grainwave.livetv.phone.sports.gameDetailPhoneFoldTag
import app.grainwave.livetv.phone.sports.sportsPhoneCalendarDayTag
import app.grainwave.livetv.phone.sports.sportsPhoneCalendarGameTag
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.sports.SportsError
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private const val LAST_NETWORK = 279
private const val FIRST_TEAM_CHANNEL = 280

/** The game detail and the calendar, drawn from fixed state. */
class SportsGameDetailPhoneScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hiddenScoresAreNeitherDrawnNorSpokenUntilRevealed() {
        var state by mutableStateOf(detailState())
        composeRule.setContent {
            GameDetailPhoneContent(state = state, actions = GameDetailActions(onReveal = { state = state.copy(revealing = true) }))
        }

        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_BOARD_TAG).assertContentDescriptionEquals(
            "NFL, New England Patriots at Kansas City Chiefs, Live, ESPN, Arrowhead Stadium, Kansas City",
        )
        for (secret in listOf("13", "14", "4:12", "4TH", "7-6", "9-4")) {
            composeRule.onNodeWithText(secret, substring = secret.length > 2).assertDoesNotExist()
        }

        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_REVEAL_TAG).performClick()

        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_REVEAL_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_BOARD_TAG)
            .assertTextContains("13")
            .assertTextContains("14")
            .assertTextContains("4:12")
    }

    @Test
    fun tappingAChannelTunesIt() {
        val tuned = mutableListOf<String>()
        setDetail(actions = GameDetailActions(onTuneChannel = { tuned.add(it.id) }))

        scrollTo(gameDetailPhoneChannelTag(0))
            .assertContentDescriptionEquals("Game channel, Channel 0, 7000, On now, NE @ KC")
            .performClick()
        scrollTo(gameDetailPhoneChannelTag(FIRST_TEAM_CHANNEL))
            .assertContentDescriptionEquals("Team channel, Channel 280, 7280, Expected, CBS (KCTV), NE @ KC")
            .performClick()

        assertEquals(listOf("boxd:0", "boxd:280"), tuned)
    }

    @Test
    fun aLongSectionUnfoldsAndFoldsAgainFromItsEnd() {
        setDetail()

        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_LIST_TAG)
            .performScrollToNode(hasTestTag(gameDetailPhoneAllChannelsTag(SportsChannelSection.NETWORK)))
        composeRule.onNodeWithTag(gameDetailPhoneAllChannelsTag(SportsChannelSection.NETWORK))
            .assertContentDescriptionEquals("All 278 channels")
            .performClick()
        scrollTo(gameDetailPhoneChannelTag(LAST_NETWORK)).assertIsDisplayed()

        composeRule.onNodeWithTag(gameDetailPhoneFoldTag(SportsChannelSection.NETWORK)).assertIsDisplayed().performClick()

        composeRule.onNodeWithTag(gameDetailPhoneChannelTag(LAST_NETWORK)).assertDoesNotExist()
        composeRule.onNodeWithTag(gameDetailPhoneChannelTag(2)).assertIsDisplayed()
    }

    @Test
    fun oddsAndInjuriesFollowTheFoldedChannels() {
        setDetail()

        scrollTo(GAME_DETAIL_PHONE_ODDS_TAG)
        composeRule.onNode(hasContentDescription("Spread, KC -3.5")).assertExists()
        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_LIST_TAG)
            .performScrollToNode(hasContentDescription("Drake Maye, QB, Questionable, Shoulder"))
    }

    @Test
    fun missingInjuriesSayWhy() {
        setDetail(state = detailState().copy(injuries = InjuriesSectionState.NotAvailable))

        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_LIST_TAG).performScrollToNode(hasText("No injury report for this game."))
    }

    @Test
    fun switchedOffInjuriesAreAbsent() {
        setDetail(state = detailState().copy(injuries = InjuriesSectionState.Disabled), widthDp = 1280)

        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_INJURIES_TAG).assertDoesNotExist()
    }

    @Test
    fun eachTeamHasItsOwnFollowToggle() {
        val toggled = mutableListOf<String>()
        val game = detailState().game!!
        setDetail(
            state = detailState().copy(
                followedTeams = listOf(FollowedTeam(league = game.league, teamKey = "12")),
            ),
            actions = GameDetailActions(onToggleFollow = { toggled.add(it.abbr) }),
        )

        composeRule.onNodeWithTag("sports_phone_follow_home").assertIsOn()
        composeRule.onNodeWithTag("sports_phone_follow_away").assertIsOff().performClick()

        assertEquals(listOf("NE"), toggled)
    }

    @Test
    fun onlyAWideWindowHasAChannelColumn() {
        setDetail(widthDp = 1280)
        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_CHANNELS_TAG).assertExists()
    }

    @Test
    fun aFailedDetailOffersARetry() {
        var retries = 0
        setDetail(
            state = GameDetailUiState(detail = GameDetailLoadState.Error(SportsError.NotReady)),
            actions = GameDetailActions(onRetry = { retries++ }),
        )

        composeRule.onNodeWithTag(SPORTS_PHONE_TEAM_RETRY_TAG).performClick()

        assertEquals(1, retries)
    }

    @Test
    fun theCalendarMarksLiveDaysAndHidesScores() {
        val opened = mutableListOf<String>()
        setCalendar(onOpenGame = { opened.add(it) })

        composeRule.onNodeWithTag(sportsPhoneCalendarDayTag("2026-12-21"))
            .assertContentDescriptionEquals("Monday, December 21, 1 game, 1 live")
        composeRule.onNodeWithText("13").assertDoesNotExist()
        composeRule.onNodeWithTag(sportsPhoneCalendarGameTag("g"))
            .assertContentDescriptionEquals("NFL, New England Patriots at Kansas City Chiefs, Live, ESPN, 284 channels")
            .performClick()

        assertEquals(listOf("g"), opened)
    }

    @Test
    fun anotherDayShowsItsOwnGames() {
        setCalendar()

        composeRule.onNodeWithTag(sportsPhoneCalendarDayTag("2026-12-22"))
            .assertContentDescriptionEquals("Tuesday, December 22, 0 games")
            .performClick()

        composeRule.onNodeWithTag(SPORTS_PHONE_CALENDAR_EMPTY_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(sportsPhoneCalendarGameTag("g")).assertDoesNotExist()
    }

    private fun scrollTo(tag: String): SemanticsNodeInteraction {
        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_LIST_TAG).performScrollToNode(hasTestTag(tag))
        return composeRule.onNodeWithTag(tag)
    }

    private fun setDetail(
        state: GameDetailUiState = detailState(),
        actions: GameDetailActions = GameDetailActions(),
        widthDp: Int = 400,
    ) {
        composeRule.setContent {
            GameDetailPhoneContent(
                state = state,
                actions = actions,
                teamChannels = true,
                modifier = Modifier.requiredWidth(widthDp.dp),
            )
        }
    }

    private fun setCalendar(onOpenGame: (String) -> Unit = {}) {
        composeRule.setContent {
            SportsCalendarPhoneContent(
                load = PhoneCalendarLoad.Loaded(
                    days = listOf(
                        SportsCalendarDayDto(date = "2026-12-21", games = 1, liveGames = 1),
                        SportsCalendarDayDto(date = "2026-12-22"),
                    ),
                    games = listOf(game),
                ),
                hideScores = true,
                onOpenGame = onOpenGame,
                onRetry = {},
                onBack = {},
            )
        }
    }

    private fun detailState(): GameDetailUiState =
        GameDetailUiState(
            detail = GameDetailLoadState.Ready(
                GameDetailResponse(
                    game = game,
                    channels = List(284) { index ->
                        val team = index >= FIRST_TEAM_CHANNEL
                        DetailChannelDto(
                            idx = index,
                            id = "boxd:$index",
                            num = "${7000 + index}",
                            name = "Channel $index",
                            source = when {
                                index < 2 -> SportsContract.CHANNEL_SOURCE_TEAMARR
                                team -> SportsContract.CHANNEL_SOURCE_TEAM
                                else -> SportsContract.CHANNEL_SOURCE_LINEAR
                            },
                            title = "NE @ KC",
                            onNow = true,
                            confirmed = !team,
                            label = if (team) "CBS (KCTV)" else null,
                            teamId = if (team) "12" else null,
                        )
                    },
                    broadcasts = listOf(BroadcastDto(market = "national", names = listOf("ESPN", "ABC"))),
                    venue = VenueDto(name = "Arrowhead Stadium", city = "Kansas City"),
                ),
            ),
            odds = OddsSectionState.Available(OddsLineDto(provider = "Draft Kings", details = "KC -3.5", overUnder = 44.5)),
            injuries = InjuriesSectionState.Available(
                teams = listOf(
                    InjuryTeamDto(
                        espnId = "17",
                        name = "New England Patriots",
                        entries = listOf(
                            InjuryEntryDto(name = "Drake Maye", position = "QB", status = "Questionable", type = "Shoulder"),
                        ),
                    ),
                ),
                asOfUtc = null,
            ),
        )

    private val game =
        ScheduleGameDto(
            id = "g",
            league = "nfl",
            leagueName = "NFL",
            title = "NE @ KC",
            away = ScheduleTeamDto(
                espnId = "17", name = "New England Patriots", shortName = "Patriots", abbr = "NE", record = "7-6", score = "13",
            ),
            home = ScheduleTeamDto(
                espnId = "12", name = "Kansas City Chiefs", shortName = "Chiefs", abbr = "KC", record = "9-4", score = "14",
            ),
            day = "2026-12-21",
            startUtc = "2026-12-22T01:15:00Z",
            state = SportsContract.STATE_IN,
            detail = "4:12 - 4th",
            network = "ESPN",
            channelCount = 284,
        )
}
