// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.GameEnrichmentResponse
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarResponse
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsLiveResponse
import app.grainwave.livetv.api.SportsScheduleResponse
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sports hub's row order, channel fallback order and visible-screen polling.
 *
 * Every test runs on the test scheduler: the 60 s live poll and the 10 min schedule poll are
 * virtual time here, never real waits. The fake [SportsSource] runs on the test dispatcher, so a
 * test can suspend on the exact state it needs (`first { ... }`) instead of draining the scheduler;
 * `advanceTimeBy` is only used to cross a poll interval, and the assertions after it read counters
 * the fake already recorded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SportsHubViewModelTest {
    @Test
    fun `rows lead with the priority leagues in order`() =
        runTest {
            val source =
                FakeSportsSource(
                    payload =
                        schedule(
                            game("g-nhl", "nhl", "2026-11-29T23:00:00Z", leagueName = "NHL"),
                            game(
                                "g-mcb",
                                "mens-college-basketball",
                                "2026-11-29T20:00:00Z",
                                leagueName = "Men's College Basketball",
                            ),
                            game("g-nba", "nba", "2026-11-29T19:30:00Z", leagueName = "NBA"),
                            game("g-nfl", "nfl", "2026-11-29T17:00:00Z", leagueName = "NFL"),
                            game("g-cfb", "college-football", "2026-11-29T16:00:00Z", leagueName = "College Football"),
                        ),
                )
            val viewModel = hub(source)

            val state = viewModel.state.first { it.rows.isNotEmpty() }

            assertEquals(
                "one row per league: NFL, NBA, College Football, Men's College Basketball, then the rest",
                listOf("nfl", "nba", "college-football", "mens-college-basketball", "nhl"),
                state.rows.map { it.league },
            )
            assertEquals(
                "the league chips follow the same priority order",
                listOf("nfl", "nba", "college-football", "mens-college-basketball", "nhl"),
                state.leagues.map { it.id },
            )
            assertEquals(
                "the league rows are labelled from the payload's league names",
                listOf("NFL", "NBA", "College Football", "Men's College Basketball", "NHL"),
                state.rows.map { it.label },
            )
        }

    @Test
    fun `followed teams lead with their own row and sort first inside their league`() =
        runTest {
            val source =
                FakeSportsSource(
                    payload =
                        schedule(
                            game("g-later", "nfl", "2026-11-29T21:00:00Z", followed = true),
                            game("g-earlier", "nfl", "2026-11-29T17:00:00Z"),
                        ),
                    follows = listOf(FollowedTeam(league = "nfl", teamKey = "12")),
                )
            val viewModel = hub(source)

            val state = viewModel.state.first { it.rows.isNotEmpty() }

            assertEquals(
                "the followed-team row comes before the league rows",
                SportsHubRowKind.YOUR_TEAMS,
                state.rows.first().kind,
            )
            assertEquals(
                "only the followed team's game is in it",
                listOf("g-later"),
                state.rows.first().games.map { it.id },
            )
            val nfl = state.rows.first { it.kind == SportsHubRowKind.LEAGUE }
            assertEquals(
                "a followed game sorts ahead of an earlier kickoff inside its league row",
                listOf("g-later", "g-earlier"),
                nfl.games.map { it.id },
            )
            assertEquals("the followed team is reported to the screen", listOf("12"), state.followedTeams.map { it.teamKey })
        }

    @Test
    fun `live games lead with their own row and head their league row`() =
        runTest {
            val source =
                FakeSportsSource(
                    payload =
                        schedule(
                            game("g-live", "nfl", "2026-11-29T21:00:00Z", state = SportsContract.STATE_IN),
                            game("g-soon", "nfl", "2026-11-29T17:00:00Z"),
                        ),
                )
            val viewModel = hub(source)

            val state = viewModel.state.first { it.rows.isNotEmpty() }

            assertEquals(
                "``Live now`` is the first row",
                SportsHubRowKind.LIVE,
                state.rows.first().kind,
            )
            assertEquals(
                "it holds the game in progress, whatever its start time",
                listOf("g-live"),
                state.rows.first().games.map { it.id },
            )
            val nfl = state.rows.first { it.kind == SportsHubRowKind.LEAGUE }
            assertEquals(
                "the live game also heads its league's row",
                listOf("g-live", "g-soon"),
                nfl.games.map { it.id },
            )
        }

    @Test
    fun `a tune prefers the Teamarr channel and a 503 or a 429 offers the next channel`() =
        runTest {
            val source = FakeSportsSource(payload = schedule(game("espn:1", "nfl", "2026-11-29T17:00:00Z")), detail = gameDetail())
            val viewModel = hub(source)
            val log = recordEvents(viewModel)

            viewModel.tuneGame("espn:1")

            val tuned = log.await { it is SportsHubEvent.Tune } as SportsHubEvent.Tune
            assertEquals(
                "the Teamarr event channel is tuned first, whatever its channel number",
                "boxd:99",
                tuned.channelId,
            )
            assertEquals("the stream id is decoded from the detail channel id", 99, tuned.streamId)

            viewModel.onTuneFailed("boxd:99", SportsTuneFailure(status = SportsTuneFailure.HTTP_UNAVAILABLE))

            val next = log.await { it is SportsHubEvent.OfferNextChannel } as SportsHubEvent.OfferNextChannel
            assertEquals("a 503 on the Teamarr channel offers the next one", "boxd:12", next.channelId)
            assertEquals("the offered channel carries its decoded stream id", 12, next.streamId)

            viewModel.onTuneFailed("boxd:12", SportsTuneFailure(status = SportsTuneFailure.HTTP_STREAM_LIMIT))

            log.await { it is SportsHubEvent.ChannelsExhausted }
        }

    @Test
    fun `a timeout offers the next channel but a 404 does not`() =
        runTest {
            val source = FakeSportsSource(payload = schedule(game("espn:1", "nfl", "2026-11-29T17:00:00Z")), detail = gameDetail())
            val viewModel = hub(source)
            val log = recordEvents(viewModel)

            viewModel.tuneGame("espn:1")
            log.await { it is SportsHubEvent.Tune }

            viewModel.onTuneFailed("boxd:99", SportsTuneFailure(status = 404))
            viewModel.onTuneFailed("boxd:99", SportsTuneFailure.TIMEOUT)

            val offered = log.await { it is SportsHubEvent.OfferNextChannel }
            assertEquals(
                "the timeout offered the next channel",
                "boxd:12",
                (offered as SportsHubEvent.OfferNextChannel).channelId,
            )
            assertEquals(
                "the 404 offered nothing: only one fallback was raised",
                1,
                log.events.value.count { it is SportsHubEvent.OfferNextChannel },
            )
        }

    @Test
    fun `live scores refresh every 60 s while visible and stop when hidden`() =
        runTest {
            val source = FakeSportsSource(payload = schedule(game("g1", "nfl", "2026-11-29T17:00:00Z")))
            val viewModel = hub(source)

            viewModel.setScreenVisible(true)
            source.screenOpens.first { it == 1 }
            source.scheduleRefreshes.first { it == 1 }
            assertEquals("becoming visible does not read live scores before the first interval", 0, source.liveRefreshes.value)

            advanceTimeBy(SPORTS_LIVE_POLL_INTERVAL_MS + 1)
            source.liveRefreshes.first { it == 1 }

            viewModel.setScreenVisible(false)
            advanceTimeBy((3 * SPORTS_LIVE_POLL_INTERVAL_MS) + 1)
            assertEquals("hiding the screen cancels the poll", 1, source.liveRefreshes.value)
            assertEquals("hiding the screen opens no further screen pass", 1, source.screenOpens.value)
        }

    @Test
    fun `the schedule reloads every 10 minutes while visible`() =
        runTest {
            val source = FakeSportsSource(payload = schedule(game("g1", "nfl", "2026-11-29T17:00:00Z")))
            val viewModel = hub(source)

            viewModel.setScreenVisible(true)
            source.scheduleRefreshes.first { it == 1 }

            advanceTimeBy(SPORTS_SCHEDULE_POLL_INTERVAL_MS + 1)
            source.scheduleRefreshes.first { it == 2 }
        }

    @Test
    fun `hide scores follows the persisted preference`() =
        runTest {
            val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
            val source = FakeSportsSource(payload = schedule(game("g1", "nfl", "2026-11-29T17:00:00Z")))
            val viewModel = hub(source, preferences)

            assertTrue("scores are hidden by default", viewModel.state.first { it.hideScores }.hideScores)

            preferences.setHideSportsScores(false)
            assertFalse("clearing the preference shows scores", viewModel.state.first { !it.hideScores }.hideScores)

            viewModel.toggleHideScores()
            assertTrue("the hub's toggle persists it back", viewModel.state.first { it.hideScores }.hideScores)
            assertTrue("the preference itself was updated", preferences.hideSportsScores.first())
        }

    @Test
    fun `the hub's sections follow the league filter`() =
        runTest {
            val source =
                FakeSportsSource(
                    payload =
                        schedule(
                            game("g-nfl", "nfl", "2026-11-29T17:00:00Z", state = SportsContract.STATE_IN),
                            game("g-nba", "nba", "2026-11-29T17:00:00Z", state = SportsContract.STATE_IN),
                        ),
                )
            val viewModel = hub(source)

            val all = viewModel.state.first { it.rows.isNotEmpty() }
            assertEquals("g-nfl", all.sections.featured?.game?.id)
            assertEquals(listOf("g-nba"), all.sections.alsoLive.map { it.id })
            assertFalse("a gateway without the feature has no team browser", all.teamsSupported)

            viewModel.selectLeague("nba")
            val nba = viewModel.state.first { it.selectedLeague == "nba" }
            assertEquals("g-nba", nba.sections.featured?.game?.id)
            assertTrue(nba.sections.alsoLive.isEmpty())
        }

    @Test
    fun `late teamsSupported loads the team catalogue once while visible and stops when hidden`() =
        runTest {
            val bills = SportsTeamDto(id = "2", league = "nfl", name = "Buffalo Bills")
            val source =
                FakeSportsSource(
                    payload = schedule(),
                    follows = listOf(FollowedTeam(league = "nfl", teamKey = "2")),
                    teamsSupported = false,
                ).apply {
                    teamsAnswer = SportsTeamsState.Ready(listOf(SportsTeamLeague("nfl", "NFL", listOf(bills))))
                }
            val viewModel = hub(source)

            viewModel.setScreenVisible(true)
            runCurrent()
            assertEquals(0, source.teamRefreshes.value)

            source.teamsSupported.value = true
            runCurrent()
            assertEquals(1, source.teamRefreshes.value)
            assertEquals("Buffalo Bills", viewModel.state.value.sections.yourTeams.single().team?.name)

            source.followedTeams.value =
                listOf(FollowedTeam(league = "nfl", teamKey = "2"), FollowedTeam(league = "nba", teamKey = "18"))
            runCurrent()
            assertEquals("additional follows do not reload the catalogue", 1, source.teamRefreshes.value)

            viewModel.setScreenVisible(false)
            runCurrent()
            source.followedTeams.value = emptyList()
            runCurrent()
            source.followedTeams.value = listOf(FollowedTeam(league = "nfl", teamKey = "2"))
            runCurrent()
            assertEquals("hidden hub stops loading the catalogue", 1, source.teamRefreshes.value)
        }

    @Test
    fun `following a first team while visible loads the team catalogue once`() =
        runTest {
            val bills = SportsTeamDto(id = "2", league = "nfl", name = "Buffalo Bills")
            val source =
                FakeSportsSource(
                    payload = schedule(),
                    follows = emptyList(),
                    teamsSupported = true,
                ).apply {
                    teamsAnswer = SportsTeamsState.Ready(listOf(SportsTeamLeague("nfl", "NFL", listOf(bills))))
                }
            val viewModel = hub(source)

            viewModel.setScreenVisible(true)
            runCurrent()
            assertEquals(0, source.teamRefreshes.value)

            source.followedTeams.value = listOf(FollowedTeam(league = "nfl", teamKey = "2"))
            runCurrent()
            assertEquals(1, source.teamRefreshes.value)
            assertEquals("Buffalo Bills", viewModel.state.value.sections.yourTeams.single().team?.name)
        }

    private fun TestScope.hub(
        source: SportsSource,
        preferences: LiveTvPreferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
    ): SportsHubViewModel =
        SportsHubViewModel(
            repository = source,
            preferences = preferences,
            playback = SportsPlaybackHelper(),
            scope = backgroundScope,
        )

    /**
     * Collects the hub's events into a list.
     *
     * Launched with [CoroutineStart.UNDISPATCHED] so the collector subscribes before returning: the
     * hub's `SharedFlow` replays nothing, so an event emitted before the collector is attached
     * would be lost and the test would hang instead of failing.
     */
    private fun TestScope.recordEvents(viewModel: SportsHubViewModel): EventLog {
        val log = EventLog()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            viewModel.events.collect { event -> log.events.update { it + event } }
        }
        return log
    }

    private fun game(
        id: String,
        league: String,
        startUtc: String,
        state: String = SportsContract.STATE_PRE,
        followed: Boolean = false,
        onNow: Boolean = false,
        leagueName: String = league.uppercase(),
    ): ScheduleGameDto =
        ScheduleGameDto(
            id = id,
            sport = SportsContract.SPORT_FOOTBALL,
            league = league,
            leagueName = leagueName,
            title = "$id matchup",
            startUtc = startUtc,
            state = state,
            followed = followed,
            onNow = onNow,
        )

    private fun schedule(vararg games: ScheduleGameDto): SportsScheduleResponse =
        SportsScheduleResponse(
            token = "tok-1",
            now = "2026-11-29T18:00:00Z",
            tz = "America/New_York",
            enrichment = SportsContract.ENRICHMENT_ON,
            games = games.toList(),
        )

    /** One linear channel with a lower number than the Teamarr event channel. */
    private fun gameDetail(): GameDetailResponse =
        GameDetailResponse(
            game = game("espn:1", "nfl", "2026-11-29T17:00:00Z"),
            channels =
                listOf(
                    DetailChannelDto(
                        idx = 1,
                        id = "boxd:12",
                        num = "12",
                        name = "FS1",
                        source = SportsContract.CHANNEL_SOURCE_LINEAR,
                        title = "NFL Football",
                    ),
                    DetailChannelDto(
                        idx = 9,
                        id = "boxd:99",
                        num = "99",
                        name = "Chiefs @ Bills",
                        source = SportsContract.CHANNEL_SOURCE_TEAMARR,
                        title = "NFL Football",
                    ),
                ),
        )
}

/** The hub's events in emission order, with a way to suspend until one arrives. */
private class EventLog {
    val events = MutableStateFlow<List<SportsHubEvent>>(emptyList())

    /** Suspends until an event satisfies [predicate] and returns the last matching one. */
    suspend fun await(predicate: (SportsHubEvent) -> Boolean): SportsHubEvent =
        events.first { recorded -> recorded.any(predicate) }.last(predicate)
}

/**
 * In-memory [SportsSource]: the hub's rows, fallback order and polling are what is under test, not
 * the HTTP calls, so the schedule, the follows and the game detail are handed in already shaped.
 */
internal class FakeSportsSource(
    private val payload: SportsScheduleResponse = SportsScheduleResponse(),
    follows: List<FollowedTeam> = emptyList(),
    private val detail: GameDetailResponse? = null,
    teamsSupported: Boolean = false,
) : SportsSource {
    override val scheduleState: MutableStateFlow<SportsScheduleState> =
        MutableStateFlow(SportsScheduleState.Ready(schedule = payload, fetchedAtMs = 1_000L))

    override val followedTeams: MutableStateFlow<List<FollowedTeam>> = MutableStateFlow(follows)
    override val followsLoaded: MutableStateFlow<Boolean> = MutableStateFlow(true)
    override val teamsSupported: MutableStateFlow<Boolean> = MutableStateFlow(teamsSupported)
    override val teamsState: MutableStateFlow<SportsTeamsState> = MutableStateFlow(SportsTeamsState.Loading)

    /** What [refreshTeams] publishes, and what [teamPage] and [refreshLive] answer. */
    var teamsAnswer: SportsTeamsState = SportsTeamsState.Ready(emptyList())
    var pageAnswer: TeamPageLoadState = TeamPageLoadState.Error(SportsError.Unavailable())
    var liveAnswer: SportsLiveResponse = SportsLiveResponse(now = "2026-11-29T18:00:00Z")

    /** When set, [toggleFollow] waits for it and then succeeds or fails with its value. */
    var followGate: CompletableDeferred<Boolean>? = null

    val screenOpens = MutableStateFlow(0)
    val scheduleRefreshes = MutableStateFlow(0)
    val liveRefreshes = MutableStateFlow(0)
    val teamRefreshes = MutableStateFlow(0)
    val followWrites = MutableStateFlow<List<Pair<String, String>>>(emptyList())

    override fun deviceTimeZone(): String = "America/New_York"

    override suspend fun onScreenOpened() {
        screenOpens.update { it + 1 }
    }

    override suspend fun refreshFollowsIfDue() = Unit

    override suspend fun refreshSchedule(force: Boolean): GatewayResult<SportsScheduleResponse> {
        scheduleRefreshes.update { it + 1 }
        return GatewayResult.Success(payload)
    }

    override suspend fun refreshLive(force: Boolean): GatewayResult<SportsLiveResponse> {
        liveRefreshes.update { it + 1 }
        return GatewayResult.Success(liveAnswer)
    }

    override suspend fun gameDetail(gameId: String): GatewayResult<GameDetailResponse> =
        detail?.let { GatewayResult.Success(it) }
            ?: GatewayResult.Problem(status = 404, code = "game_not_found")

    override suspend fun gameEnrichment(gameId: String): GatewayResult<GameEnrichmentResponse> =
        GatewayResult.Problem(status = 404, code = "not_found")

    override suspend fun refreshCalendar(
        from: String,
        to: String,
    ): GatewayResult<SportsCalendarResponse> = GatewayResult.Success(SportsCalendarResponse(from = from, to = to))

    override suspend fun refreshTeams(force: Boolean) {
        teamRefreshes.update { it + 1 }
        teamsState.value = teamsAnswer
    }

    override suspend fun teamPage(
        league: String,
        teamId: String,
    ): TeamPageLoadState = pageAnswer

    override suspend fun toggleFollow(
        league: String,
        teamKey: String,
    ): FollowToggleOutcome {
        followWrites.update { it + (league to teamKey) }
        followGate?.let { gate ->
            if (!gate.await()) return FollowToggleOutcome.Failed
            val follow = FollowedTeam(league = league, teamKey = teamKey)
            val following = follow !in followedTeams.value
            followedTeams.update { if (following) it + follow else it - follow }
            return FollowToggleOutcome.Updated(teamKey = teamKey, following = following, teams = followedTeams.value)
        }
        return FollowToggleOutcome.Updated(
            teamKey = teamKey,
            following = true,
            teams = followedTeams.value + FollowedTeam(league = league, teamKey = teamKey),
        )
    }
}
