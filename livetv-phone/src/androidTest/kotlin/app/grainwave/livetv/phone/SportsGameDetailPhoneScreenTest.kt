// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.GameEnrichmentResponse
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.InjuryEntryDto
import app.grainwave.livetv.api.InjuryTeamDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.api.SportsCalendarResponse
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsLiveResponse
import app.grainwave.livetv.api.SportsScheduleResponse
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_BOARD_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_CHANNELS_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_INJURIES_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_LIST_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_ODDS_TAG
import app.grainwave.livetv.phone.sports.GAME_DETAIL_PHONE_REVEAL_TAG
import app.grainwave.livetv.phone.sports.GameDetailActions
import app.grainwave.livetv.phone.sports.GameDetailPhoneContent
import app.grainwave.livetv.phone.sports.PhoneCalendarLoad
import app.grainwave.livetv.phone.sports.PhoneCalendarMemory
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_CALENDAR_EMPTY_TAG
import app.grainwave.livetv.phone.sports.SPORTS_PHONE_TEAM_RETRY_TAG
import app.grainwave.livetv.phone.sports.SportsCalendarPhoneContent
import app.grainwave.livetv.phone.sports.SportsCalendarPhoneRoute
import app.grainwave.livetv.phone.sports.SportsChannelSection
import app.grainwave.livetv.phone.sports.SportsGameRoute
import app.grainwave.livetv.phone.sports.gameDetailPhoneAllChannelsTag
import app.grainwave.livetv.phone.sports.gameDetailPhoneChannelTag
import app.grainwave.livetv.phone.sports.gameDetailPhoneFoldTag
import app.grainwave.livetv.phone.sports.sportsPhoneCalendarDayTag
import app.grainwave.livetv.phone.sports.sportsPhoneCalendarGameTag
import app.grainwave.livetv.sports.FollowToggleOutcome
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsScheduleState
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.SportsTeamsState
import app.grainwave.livetv.sports.TeamPageLoadState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    @Test
    fun aRepeatedGameIdAtOneColumnDoesNotCrash() {
        composeRule.setContent {
            SportsCalendarPhoneContent(
                load = PhoneCalendarLoad.Loaded(
                    days = listOf(SportsCalendarDayDto(date = "2026-12-21", games = 2)),
                    games = listOf(game, game.copy(title = "Duplicate")),
                ),
                hideScores = true,
                onOpenGame = {},
                onRetry = {},
                onBack = {},
                modifier = Modifier.requiredWidth(300.dp),
            )
        }

        composeRule.onAllNodesWithTag(sportsPhoneCalendarGameTag("g")).assertCountEquals(1)
    }

    @Test
    fun returningToCalendarShowsItWithoutLoadingAndKeepsItOnFailedRefresh() {
        val dayOneGame = game.copy(id = "g1", day = "2026-12-21", startUtc = "2026-12-21T18:00:00Z")
        val dayTwoGame = game.copy(id = "g2", day = "2026-12-22", startUtc = "2026-12-22T18:00:00Z")
        val source = TestSportsSource(
            days = listOf(
                SportsCalendarDayDto(date = "2026-12-21", games = 1),
                SportsCalendarDayDto(date = "2026-12-22", games = 1),
            ),
            games = listOf(dayOneGame, dayTwoGame),
        )
        val memory = PhoneCalendarMemory()
        var onCalendar by mutableStateOf(true)
        composeRule.setContent {
            val holder = rememberSaveableStateHolder()
            if (onCalendar) {
                holder.SaveableStateProvider("calendar") {
                    SportsCalendarPhoneRoute(
                        source = source,
                        hideScores = true,
                        memory = memory,
                        onOpenGame = {},
                        onBack = {},
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag(sportsPhoneCalendarGameTag("g1")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(sportsPhoneCalendarDayTag("2026-12-22")).performClick()
        composeRule.onNodeWithTag(sportsPhoneCalendarGameTag("g2")).assertIsDisplayed()

        val refreshGate = CompletableDeferred<GatewayResult<SportsCalendarResponse>>()
        source.calendarGate = refreshGate
        composeRule.runOnIdle { onCalendar = false }
        composeRule.runOnIdle { onCalendar = true }

        composeRule.onNodeWithContentDescription("Loading sports...").assertDoesNotExist()
        composeRule.onNodeWithTag(sportsPhoneCalendarGameTag("g2")).assertIsDisplayed()

        refreshGate.complete(GatewayResult.NetworkError(RuntimeException("offline")))
        composeRule.waitUntil(timeoutMillis = 5_000) { source.calendarCompleted >= 2 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SPORTS_PHONE_TEAM_RETRY_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(sportsPhoneCalendarGameTag("g2")).assertIsDisplayed()
    }

    @Test
    fun revealSurvivesRecreationAndDoesNotLeakToAnotherGame() {
        val restorationTester = StateRestorationTester(composeRule)
        val secondGame = game.copy(
            id = "g2",
            away = game.away?.copy(score = "21"),
            home = game.home?.copy(score = "17"),
        )
        val source = TestSportsSource(
            details = mapOf(
                "g" to GameDetailResponse(game = game),
                "g2" to GameDetailResponse(game = secondGame),
            ),
        )
        val preferences = LiveTvPreferences(TestPreferencesDataStore())
        val playback = SportsPlaybackHelper()
        var activeGameId by mutableStateOf("g")

        restorationTester.setContent {
            SportsGameRoute(
                gameId = activeGameId,
                source = source,
                preferences = preferences,
                playback = playback,
                reminded = false,
                onTune = { _, _ -> },
                onSetReminder = { _, _ -> },
                onRemoveReminder = {},
                onBack = {},
                teamChannels = false,
            )
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag(GAME_DETAIL_PHONE_REVEAL_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("13").assertDoesNotExist()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag(GAME_DETAIL_PHONE_REVEAL_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("13").assertDoesNotExist()

        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_REVEAL_TAG).performClick()
        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_BOARD_TAG).assertTextContains("13").assertTextContains("14")

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag(GAME_DETAIL_PHONE_BOARD_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_REVEAL_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(GAME_DETAIL_PHONE_BOARD_TAG).assertTextContains("13").assertTextContains("14")

        composeRule.runOnIdle { activeGameId = "g2" }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag(GAME_DETAIL_PHONE_REVEAL_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("21").assertDoesNotExist()
        composeRule.onNodeWithText("17").assertDoesNotExist()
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

private class TestPreferencesDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state.asStateFlow()
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(state.value).also { state.value = it }
}

private class TestSportsSource(
    private val days: List<SportsCalendarDayDto> = emptyList(),
    games: List<ScheduleGameDto> = emptyList(),
    private val details: Map<String, GameDetailResponse> = emptyMap(),
) : SportsSource {
    private val payload = SportsScheduleResponse(games = games)

    @Volatile
    var calendarGate: CompletableDeferred<GatewayResult<SportsCalendarResponse>>? = null

    @Volatile
    var calendarCompleted: Int = 0

    override val scheduleState =
        MutableStateFlow<SportsScheduleState>(SportsScheduleState.Ready(schedule = payload, fetchedAtMs = 1_000L))
    override val followedTeams = MutableStateFlow<List<FollowedTeam>>(emptyList())
    override val followsLoaded = MutableStateFlow(true)
    override val teamsSupported = MutableStateFlow(false)
    override val teamsState = MutableStateFlow<SportsTeamsState>(SportsTeamsState.Loading)

    override fun deviceTimeZone(): String = "UTC"

    override suspend fun onScreenOpened() = Unit

    override suspend fun refreshFollowsIfDue() = Unit

    override suspend fun refreshSchedule(force: Boolean): GatewayResult<SportsScheduleResponse> =
        GatewayResult.Success(payload)

    override suspend fun refreshLive(force: Boolean): GatewayResult<SportsLiveResponse> =
        GatewayResult.Success(SportsLiveResponse())

    override suspend fun gameDetail(gameId: String): GatewayResult<GameDetailResponse> =
        details[gameId]?.let { GatewayResult.Success(it) }
            ?: GatewayResult.Problem(status = 404, code = "game_not_found")

    override suspend fun gameEnrichment(gameId: String): GatewayResult<GameEnrichmentResponse> =
        GatewayResult.Problem(status = 404, code = "not_found")

    override suspend fun refreshCalendar(
        from: String,
        to: String,
    ): GatewayResult<SportsCalendarResponse> {
        val result = calendarGate?.await()
            ?: GatewayResult.Success(SportsCalendarResponse(from = from, to = to, days = days))
        calendarCompleted++
        return result
    }

    override suspend fun refreshTeams(force: Boolean) = Unit

    override suspend fun teamPage(league: String, teamId: String): TeamPageLoadState =
        TeamPageLoadState.Unsupported

    override suspend fun toggleFollow(league: String, teamKey: String): FollowToggleOutcome =
        FollowToggleOutcome.Failed
}
