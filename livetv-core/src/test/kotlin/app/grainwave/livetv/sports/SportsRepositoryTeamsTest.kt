// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.LiveTvJson
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.hidden.FakeHiddenDao
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.SourceId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SportsRepository]'s team calls against a mock gateway. */
@OptIn(ExperimentalCoroutinesApi::class)
class SportsRepositoryTeamsTest {
    private val requests = mutableListOf<HttpRequestData>()
    private var followsStatus = HttpStatusCode.OK
    private var followsBody = """{"etag":"f1","follows":[{"teamKey":"2","league":"nfl"}]}"""

    @Test
    fun `a gateway without the feature is never asked for teams`() =
        runTest {
            val repository = repository(features = listOf(GatewayFeatureNames.SPORTS))

            repository.refreshTeams()

            assertFalse(repository.teamsSupported.first())
            assertEquals(TeamPageLoadState.Unsupported, repository.teamPage("nfl", "2"))
            assertTrue(requests.isEmpty())
        }

    @Test
    fun `the catalogue loads in priority order and revalidates with its ETag`() =
        runTest {
            val repository = repository()
            assertTrue(repository.teamsSupported.first())

            repository.refreshTeams()
            val loaded = repository.teamsState.value as SportsTeamsState.Ready
            assertEquals("a league without teams is dropped", listOf("nfl", "nhl"), loaded.leagues.map { it.id })
            val nfl = loaded.leagues.first().teams
            assertEquals(listOf("Buffalo Bills", "Kansas City Chiefs"), nfl.map { it.name })
            assertEquals("the league is filled in from the wrapper", "nfl", nfl.first().league)

            repository.refreshTeams()
            assertEquals("\"teams-1\"", requests.last().headers[HttpHeaders.IfNoneMatch])
            assertEquals("a 304 keeps the catalogue", loaded, repository.teamsState.value)
        }

    @Test
    fun `a team page leaves out hidden channels, also when it is answered by a 304`() =
        runTest {
            val hidden = HiddenChannels(dao = FakeHiddenDao(), scope = backgroundScope)
            val repository = repository(hidden = hidden)

            val all = repository.teamPage("nfl", "2") as TeamPageLoadState.Ready
            assertEquals(listOf("boxd:7", "boxd:8"), all.page.channels.map { it.id })
            assertEquals(listOf("espn:1"), all.page.games.map { it.id })
            assertEquals("America/New_York", requests.last().url.parameters["tz"])

            hidden.hideChannel(SourceId.GATEWAY.value, "8")
            val filtered = repository.teamPage("nfl", "2") as TeamPageLoadState.Ready
            assertEquals("\"page-1\"", requests.last().headers[HttpHeaders.IfNoneMatch])
            assertEquals(listOf("boxd:7"), filtered.page.channels.map { it.id })

            assertTrue("an unknown team is an error", repository.teamPage("nfl", "404") is TeamPageLoadState.Error)
        }

    @Test
    fun `a toggle reads unread follows first and fails without them`() =
        runTest {
            val repository = repository()
            followsStatus = HttpStatusCode.ServiceUnavailable
            assertEquals(FollowToggleOutcome.Failed, repository.toggleFollow("nfl", "2"))
            assertTrue("nothing is written on a guess", requests.all { it.method == HttpMethod.Get })

            followsStatus = HttpStatusCode.OK
            val outcome = repository.toggleFollow("nfl", "2") as FollowToggleOutcome.Updated
            assertFalse("the team was already followed, so it is dropped", outcome.following)
            assertEquals(HttpMethod.Delete, requests.last().method)
            assertTrue(repository.followedTeams.value.isEmpty())
        }

    @Test
    fun `unfollowing a legacy key before follows load sends one DELETE for the stored key and no POST`() =
        runTest {
            followsBody = """{"etag":"f1","follows":[{"teamKey":"buffalo-bills","league":"nfl"}]}"""
            val repository = repository()
            val follows = OptimisticFollows(repository = repository, scope = backgroundScope)
            val bills =
                SportsTeamDto(id = "2", league = "nfl", name = "Buffalo Bills", abbr = "BUF", followed = true)
            val event = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { follows.events.first() }

            follows.toggle(bills)
            runCurrent()

            assertEquals(listOf(HttpMethod.Get, HttpMethod.Delete), requests.map { it.method })
            assertEquals("buffalo-bills", requests.last().url.parameters["teamKey"])
            assertEquals("nfl", requests.last().url.parameters["league"])
            assertFalse(follows.isFollowed(bills))
            assertTrue(repository.followedTeams.value.isEmpty())
            assertEquals(TeamFollowEvent.Updated(league = "nfl", teamId = "2", following = false), event.await())
        }

    @Test
    fun `an optimistic toggle respects wanted direction and fails cleanly if follows cannot load`() =
        runTest {
            val bills =
                SportsTeamDto(id = "2", league = "nfl", name = "Buffalo Bills", abbr = "BUF", followed = true)

            followsStatus = HttpStatusCode.ServiceUnavailable
            val failingRepo = repository()
            val failingFollows = OptimisticFollows(repository = failingRepo, scope = backgroundScope)
            val failedEvent = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { failingFollows.events.first() }
            failingFollows.toggle(bills)
            runCurrent()
            assertEquals(listOf(HttpMethod.Get), requests.map { it.method })
            assertTrue("rolled back when follows fail to load", failingFollows.isFollowed(bills))
            assertEquals(TeamFollowEvent.Failed(league = "nfl", teamId = "2"), failedEvent.await())

            requests.clear()
            followsStatus = HttpStatusCode.OK
            followsBody = """{"etag":"f1","follows":[]}"""
            val alreadyUnfollowedRepo = repository()
            val alreadyUnfollowed = OptimisticFollows(repository = alreadyUnfollowedRepo, scope = backgroundScope)
            val unfollowEvent = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { alreadyUnfollowed.events.first() }
            alreadyUnfollowed.toggle(bills)
            runCurrent()
            assertEquals("no POST when loaded list already matches unfollow", listOf(HttpMethod.Get), requests.map { it.method })
            assertFalse(alreadyUnfollowed.isFollowed(bills))
            assertEquals(TeamFollowEvent.Updated(league = "nfl", teamId = "2", following = false), unfollowEvent.await())

            requests.clear()
            followsBody = """{"etag":"f1","follows":[{"teamKey":"buffalo-bills","league":"nfl"}]}"""
            val alreadyFollowedRepo = repository()
            val alreadyFollowed = OptimisticFollows(repository = alreadyFollowedRepo, scope = backgroundScope)
            val staleUnfollowedBills = bills.copy(followed = false)
            val followEvent = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { alreadyFollowed.events.first() }
            alreadyFollowed.toggle(staleUnfollowedBills)
            runCurrent()
            assertEquals("no DELETE or duplicate POST when loaded list already matches follow", listOf(HttpMethod.Get), requests.map { it.method })
            assertTrue(alreadyFollowed.isFollowed(staleUnfollowedBills))
            assertEquals(TeamFollowEvent.Updated(league = "nfl", teamId = "2", following = true), followEvent.await())
        }

    private fun TestScope.repository(
        features: List<String> = listOf(GatewayFeatureNames.SPORTS, GatewayFeatureNames.SPORTS_TEAMS),
        hidden: HiddenChannels? = null,
    ): SportsRepository {
        val holder = LiveTvAvailabilityHolder()
        holder.update(
            LiveTvAvailability.Enabled(
                gatewayBaseUrl = BASE,
                info = GatewayInfoDto(version = "1", features = features),
                me = MeDto(enabled = true, backendId = "boxd", streamLimit = 1),
            ),
        )
        return SportsRepository(
            api = LiveTvApi(httpClient = client(), sessionProvider = FakeSession, baseUrlProvider = { BASE }),
            sessionProvider = FakeSession,
            tzProvider = { "America/New_York" },
            hiddenChannels = hidden,
            availabilityHolder = holder,
        )
    }

    /** A gateway that answers `304` when the request carries the route's current ETag. */
    private fun TestScope.client(): HttpClient =
        HttpClient(
            MockEngine(
                MockEngineConfig().apply {
                    dispatcher = StandardTestDispatcher(testScheduler)
                    addHandler { request ->
                        requests += request
                        val (status, body, etag) = answer(request)
                        val notModified = etag != null && request.headers[HttpHeaders.IfNoneMatch] == etag
                        respond(
                            content = if (notModified) "" else body,
                            status = if (notModified) HttpStatusCode.NotModified else status,
                            headers =
                                headersOf(
                                    HttpHeaders.ContentType to listOf("application/json"),
                                    HttpHeaders.ETag to listOfNotNull(etag),
                                ),
                        )
                    }
                },
            ),
        ) {
            install(ContentNegotiation) { json(LiveTvJson) }
        }

    private fun answer(request: HttpRequestData): Triple<HttpStatusCode, String, String?> =
        when (request.url.encodedPath.removePrefix("/livetv/api/v1")) {
            "/sports/teams" -> Triple(HttpStatusCode.OK, TEAMS, "\"teams-1\"")
            "/sports/teams/nfl/2" -> Triple(HttpStatusCode.OK, PAGE, "\"page-1\"")
            "/me/follows" ->
                if (request.method == HttpMethod.Delete) {
                    Triple(HttpStatusCode.OK, """{"etag":"f2","follows":[]}""", null)
                } else {
                    Triple(followsStatus, followsBody, null)
                }

            else -> Triple(HttpStatusCode.NotFound, "", null)
        }

    private object FakeSession : SiloSessionProvider {
        override val activeServerUrl: Flow<String?> = MutableStateFlow("https://silo.example.invalid")
        override val sessionSignals: Flow<String?> = MutableStateFlow("session-1")

        override fun currentServerUrl(): String = "https://silo.example.invalid"

        override suspend fun currentAccessToken(): String = "token-1"

        override suspend fun refreshAccessToken(failedToken: String?): String? = null
    }

    private companion object {
        const val BASE = "https://silo.example.invalid/livetv"
        const val TEAMS =
            """{"leagues":[{"id":"nhl","name":"NHL","teams":[{"id":"5","league":"nhl","name":"Detroit Red Wings"}]},{"id":"mlb","name":"MLB","teams":[]},{"id":"nfl","name":"NFL","teams":[{"id":"12","league":"nfl","name":"Kansas City Chiefs"},{"id":"2","name":"Buffalo Bills","color":"#00338D","altColor":null,"followed":true,"channelCount":2}]}]}"""
        const val PAGE =
            """{"team":{"id":"2","league":"nfl","name":"Buffalo Bills"},"channels":[{"id":"boxd:7","num":"7","name":"Bills TV","label":"Team","logo":null},{"id":"boxd:8","num":"8","name":"Bills Alt"}],"games":[{"id":"espn:1","league":"nfl","title":"Chiefs @ Bills","startUtc":"2026-11-29T18:00:00Z","state":"pre"}]}"""
    }
}
