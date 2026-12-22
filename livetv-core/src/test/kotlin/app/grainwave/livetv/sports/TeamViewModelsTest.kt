// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.LiveGameStateDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsLiveResponse
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The team browser and team page states, and the optimistic follow toggle they share. */
@OptIn(ExperimentalCoroutinesApi::class)
class TeamViewModelsTest {
    @Test
    fun `the browser tells unsupported, error, empty and ready apart`() =
        runTest {
            val source = FakeSportsSource()
            val viewModel = browser(source)
            viewModel.setScreenVisible(true)
            assertEquals(TeamBrowserUiState.Unsupported, settled(viewModel))

            source.teamsAnswer = SportsTeamsState.Error(SportsError.NoGateway)
            source.teamsSupported.value = true
            assertEquals(
                "support that arrives late loads the catalogue",
                TeamBrowserUiState.Error(SportsError.NoGateway),
                settled(viewModel),
            )

            source.teamsAnswer = SportsTeamsState.Ready(emptyList())
            viewModel.retry()
            assertEquals(TeamBrowserUiState.Empty, settled(viewModel))

            source.teamsAnswer = CATALOGUE
            viewModel.retry()
            val ready = settled(viewModel) as TeamBrowserUiState.Ready
            assertEquals(listOf("nfl", "nba"), ready.leagues.map { it.id })
            assertEquals("nfl", ready.selectedLeague)

            viewModel.selectLeague("nba")
            assertEquals(listOf("18"), (settled(viewModel) as TeamBrowserUiState.Ready).teams.map { it.id })
        }

    @Test
    fun `a follow shows at once and rolls back when the write fails`() =
        runTest {
            val source = FakeSportsSource(teamsSupported = true).apply { teamsAnswer = CATALOGUE }
            val gate = CompletableDeferred<Boolean>().also { source.followGate = it }
            val viewModel = browser(source)
            viewModel.setScreenVisible(true)
            val event = backgroundScope.async { viewModel.events.first() }
            assertFalse(bills(viewModel).followed)

            viewModel.toggleFollow(bills(viewModel))
            assertTrue("shown before the gateway answers", bills(viewModel).followed)
            assertTrue("the shared follows wait for the gateway", source.followedTeams.value.isEmpty())
            viewModel.toggleFollow(bills(viewModel))
            runCurrent()
            assertEquals("a second press while writing is ignored", 1, source.followWrites.value.size)

            gate.complete(false)
            assertFalse("rolled back", bills(viewModel).followed)
            assertEquals(TeamFollowEvent.Failed(league = "nfl", teamId = "2"), event.await())
        }

    @Test
    fun `an accepted follow stays and unfollowing uses the stored key`() =
        runTest {
            val source =
                FakeSportsSource(teamsSupported = true, follows = listOf(FollowedTeam("nfl", "buffalo-bills")))
                    .apply { teamsAnswer = CATALOGUE }
            source.followGate = CompletableDeferred(true)
            val viewModel = browser(source)
            viewModel.setScreenVisible(true)
            assertTrue("a follow stored by name marks the team", bills(viewModel).followed)

            viewModel.toggleFollow(bills(viewModel))
            assertFalse(bills(viewModel).followed)
            viewModel.toggleFollow(bills(viewModel))
            assertTrue(bills(viewModel).followed)

            assertEquals(listOf("nfl" to "buffalo-bills", "nfl" to "2"), source.followWrites.value)
        }

    @Test
    fun `the team page lists live and upcoming games and rolls a failed follow back`() =
        runTest {
            val source = FakeSportsSource(teamsSupported = true)
            source.pageAnswer =
                TeamPageLoadState.Ready(
                    SportsTeamPage(
                        team = BILLS,
                        channels = listOf(TeamChannelDto(id = "boxd:7", num = "7", name = "Bills TV")),
                        games =
                            listOf(
                                game("final", "2026-11-29T14:00:00Z", SportsContract.STATE_POST),
                                game("later", "2026-12-03T18:00:00Z"),
                                game("next", "2026-11-30T18:00:00Z"),
                            ),
                    ),
                )
            source.liveAnswer =
                SportsLiveResponse(games = listOf(LiveGameStateDto(id = "later", state = SportsContract.STATE_IN)))
            val gate = CompletableDeferred<Boolean>().also { source.followGate = it }
            val viewModel = page(source)
            viewModel.setScreenVisible(true)
            runCurrent()

            assertEquals(listOf("next", "later"), viewModel.state.value.nextGames.map { it.id })
            assertEquals(listOf("Bills TV"), viewModel.state.value.channels.map { it.name })

            viewModel.toggleFollow()
            runCurrent()
            assertTrue("shown before the gateway answers", viewModel.state.value.followed)
            gate.complete(false)
            runCurrent()
            assertFalse("rolled back", viewModel.state.value.followed)

            advanceTimeBy(SPORTS_LIVE_POLL_INTERVAL_MS + 1)
            runCurrent()
            assertEquals(
                "a game that goes live moves first",
                listOf("later", "next"),
                viewModel.state.value.nextGames.map { it.id },
            )
        }

    @Test
    fun `the team page tells unsupported, error and an empty team apart`() =
        runTest {
            val source = FakeSportsSource()
            val viewModel = page(source)
            viewModel.setScreenVisible(true)
            runCurrent()
            assertEquals(TeamPageLoadState.Unsupported, viewModel.state.value.load)

            source.teamsSupported.value = true
            runCurrent()
            assertEquals(TeamPageLoadState.Error(SportsError.Unavailable()), viewModel.state.value.load)

            source.pageAnswer = TeamPageLoadState.Ready(SportsTeamPage(team = BILLS))
            viewModel.retry()
            runCurrent()
            assertEquals(BILLS, viewModel.state.value.team)
            assertTrue(viewModel.state.value.channels.isEmpty())
            assertTrue(viewModel.state.value.nextGames.isEmpty())
        }

    private fun TestScope.browser(source: SportsSource): TeamBrowserViewModel =
        TeamBrowserViewModel(repository = source, scope = backgroundScope)

    private fun TestScope.page(source: SportsSource): TeamPageViewModel =
        TeamPageViewModel(
            league = "nfl",
            teamId = "2",
            repository = source,
            preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
            scope = backgroundScope,
            clockMs = { NOW },
        )

    /** The browser's state once everything already due has run. */
    private fun TestScope.settled(viewModel: TeamBrowserViewModel): TeamBrowserUiState {
        runCurrent()
        return viewModel.state.value
    }

    private fun TestScope.bills(viewModel: TeamBrowserViewModel): SportsTeamDto =
        (settled(viewModel) as TeamBrowserUiState.Ready).teams.first { it.id == "2" }

    private fun game(
        id: String,
        start: String,
        state: String = SportsContract.STATE_PRE,
    ): ScheduleGameDto = ScheduleGameDto(id = id, league = "nfl", title = id, startUtc = start, state = state)

    private companion object {
        val NOW: Long = requireNotNull(parseGuideInstantMs("2026-11-29T18:00:00Z"))
        val BILLS = SportsTeamDto(id = "2", league = "nfl", name = "Buffalo Bills", abbr = "BUF")
        val KNICKS = SportsTeamDto(id = "18", league = "nba", name = "New York Knicks", abbr = "NY")
        val CATALOGUE =
            SportsTeamsState.Ready(
                listOf(
                    SportsTeamLeague("nfl", "NFL", listOf(BILLS)),
                    SportsTeamLeague("nba", "NBA", listOf(KNICKS)),
                ),
            )
    }
}
