// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.api

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.grainwave.livetv.discovery.GatewayLocator
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.discovery.NetworkChangeMonitor
import app.grainwave.livetv.session.SiloAuthSessionProvider
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.SiloJson
import org.siloserver.silo.network.TokenManagerImpl
import org.siloserver.silo.network.api.AuthApi
import org.siloserver.silo.network.apiv2.ApiV2Gate

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvApiTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parses fixtures for every gateway endpoint`() = runTest {
        val capturedRequests = mutableListOf<HttpRequestData>()
        var channelsCallCount = 0

        val client = mockHttpClient { request ->
            capturedRequests += request
            val path = request.url.encodedPath
            val method = request.method
            when {
                path == "/livetv/healthz" -> jsonOk("""{"status":"ok","guideParseErrors":2}""")

                path == "/livetv/api/v1/info" -> jsonOk(
                    """{"version":"1.0.0","features":["channels","guide","search","sync","streams","sports","dvr"],"sourceUrl":"https://github.com/ccoggle-ui/grainwave-gateway","lanBaseUrl":"http://192.0.2.10:8996","streamBaseUrl":"https://silo.example.invalid/livetv"}""",
                )

                path == "/livetv/api/v1/me" -> jsonOk(
                    """{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels","guide","sports"]}""",
                )

                path == "/livetv/api/v1/channels" -> {
                    channelsCallCount += 1
                    if (channelsCallCount == 1) {
                        jsonOk(
                            """{"etag":"sha1-cat","groups":[{"id":10,"name":"Sports","order":1}],"channels":[{"id":101,"number":701.0,"name":"ESPN","tvgId":"espn.us","groupId":10,"logoUrl":"/livetv/api/v1/logos/boxd/55"}]}""",
                            etag = "\"sha1-cat\"",
                        )
                    } else {
                        assertEquals("\"sha1-cat\"", request.headers[HttpHeaders.IfNoneMatch])
                        respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.ETag, "\"sha1-cat\""))
                    }
                }

                path == "/livetv/api/v1/guide" -> jsonOk(
                    """{"programmes":{"101":[{"id":"p1","start":"2026-12-03T18:00:00Z","end":"2026-12-03T19:00:00Z","title":"SportsCenter","subTitle":"Live","desc":"Highlights","category":["Sports"],"isLive":true}]},"stale":false}""",
                    etag = "\"guide-etag-1\"",
                )

                path == "/livetv/api/v1/now" -> jsonOk(
                    """{"asOf":"2026-12-03T18:10:00Z","channels":{"101":{"current":{"id":"p1","start":"2026-12-03T18:00:00Z","end":"2026-12-03T19:00:00Z","title":"SportsCenter","category":["Sports"],"isLive":true},"next":{"id":"p2","start":"2026-12-03T19:00:00Z","end":"2026-12-03T20:00:00Z","title":"NFL Live","category":["Sports"]}}}}""",
                )

                path == "/livetv/api/v1/search" -> jsonOk(
                    """{"channels":[{"id":101,"number":701.0,"name":"ESPN","tvgId":"espn.us","groupId":10,"logoUrl":"/livetv/api/v1/logos/boxd/55"}],"programmes":[{"channelId":101,"programme":{"id":"p1","start":"2026-12-03T18:00:00Z","end":"2026-12-03T19:00:00Z","title":"SportsCenter","category":["Sports"],"isLive":true}}]}""",
                )

                path == "/livetv/api/v1/streams/101" && method == HttpMethod.Post -> jsonOk(
                    """{"url":"https://silo.example.invalid/livetv/stream/tok123.ts","expiresAt":"2026-12-03T18:15:00Z"}""",
                )

                path == "/livetv/api/v1/me/favorites" && method == HttpMethod.Get -> jsonOk(
                    """{"etag":"fav-1","channelIds":["101","102"]}""",
                    etag = "\"fav-1\"",
                )

                path == "/livetv/api/v1/me/favorites" && method == HttpMethod.Put -> {
                    assertEquals("\"fav-1\"", request.headers[HttpHeaders.IfMatch])
                    jsonOk("""{"etag":"fav-2","channelIds":["102","101"]}""", etag = "\"fav-2\"")
                }

                path == "/livetv/api/v1/me/channel-order" && method == HttpMethod.Get -> jsonOk(
                    """{"etag":"ord-1","channelIds":["102","101"]}""",
                )

                path == "/livetv/api/v1/me/channel-order" && method == HttpMethod.Put -> jsonOk(
                    """{"etag":"ord-2","channelIds":["101","102"]}""",
                )

                path == "/livetv/api/v1/me/follows" && method == HttpMethod.Get -> jsonOk(
                    """{"etag":"fol-1","follows":[{"teamKey":"12","league":"nfl"}]}""",
                )

                path == "/livetv/api/v1/me/follows" && method == HttpMethod.Post -> jsonOk(
                    """{"etag":"fol-2","follows":[{"teamKey":"12","league":"nfl"},{"teamKey":"2","league":"nba"}]}""",
                )

                path == "/livetv/api/v1/me/follows" && method == HttpMethod.Delete -> {
                    assertEquals("12", request.url.parameters["teamKey"])
                    assertEquals("nfl", request.url.parameters["league"])
                    jsonOk("""{"etag":"fol-3","follows":[{"teamKey":"2","league":"nba"}]}""")
                }

                path == "/livetv/api/v1/me/reminders" && method == HttpMethod.Get -> jsonOk(
                    """{"etag":"rem-1","reminders":[{"kind":"game","refId":"espn:401772891","channelId":"101","startUtc":"2026-12-03T17:00:00Z","title":"Chiefs @ Bills"}]}""",
                )

                path == "/livetv/api/v1/me/reminders" && method == HttpMethod.Post -> jsonOk(
                    """{"etag":"rem-2","reminders":[{"kind":"game","refId":"espn:401772891","channelId":"101","startUtc":"2026-12-03T17:00:00Z","title":"Chiefs @ Bills"}]}""",
                )

                path == "/livetv/api/v1/me/reminders" && method == HttpMethod.Delete -> {
                    assertEquals("game", request.url.parameters["kind"])
                    assertEquals("espn:401772891", request.url.parameters["refId"])
                    jsonOk("""{"etag":"rem-3","reminders":[]}""")
                }

                path == "/livetv/api/v1/sports/schedule" -> jsonOk(
                    """{"v":2,"token":"613a9f4c","now":"2026-11-29T18:00:00Z","tz":"America/New_York","enrichment":"on","espnAsOfUtc":"2026-11-29T17:58:00Z","sports":[{"id":"football","name":"Football","leagues":[{"id":"nfl","name":"NFL"}]}],"games":[{"id":"espn:401772891","aliases":["t:112233445566"],"sport":"football","league":"nfl","leagueName":"NFL","kind":"matchup","title":"Kansas City Chiefs @ Buffalo Bills","away":{"espnId":"12","name":"Kansas City Chiefs","abbr":"KC","logo":"https://a.espncdn.com/i/teamlogos/nfl/500/kc.png","record":"10-1","score":"21"},"home":{"espnId":"2","name":"Buffalo Bills","abbr":"BUF","logo":"https://a.espncdn.com/i/teamlogos/nfl/500/buf.png","record":"9-2","score":"17"},"day":"2026-11-29","startUtc":"2026-11-29T17:00:00Z","endUtc":"2026-11-29T20:30:00Z","state":"in","detail":"Q3 08:42","network":"CBS","odds":{"provider":"ESPN BET","details":"KC -2.5","overUnder":47.5,"spread":-2.5,"awayMoneyline":-135,"homeMoneyline":115,"asOfUtc":"2026-11-29T17:58:00Z"},"followed":true,"channelCount":2,"onNow":true,"availability":"available"},{"id":"future:1","sport":"other","league":"other","leagueName":"Other","kind":"future_kind","title":"Mystery Event","startUtc":"2026-12-01T00:00:00Z","state":"future_state","channelCount":0,"availability":"future_avail"}]}""",
                    etag = "W/\"613a9f4c\"",
                )

                path == "/livetv/api/v1/sports/live" -> jsonOk(
                    """{"token":"live-1","now":"2026-11-29T18:05:00Z","games":[{"id":"espn:401772891","state":"in","detail":"Q3 04:11","awayScore":"24","homeScore":"17","awayWinner":null,"homeWinner":null}]}""",
                )

                path == "/livetv/api/v1/sports/games/espn%3A401772891" ||
                    path == "/livetv/api/v1/sports/games/espn:401772891" -> jsonOk(
                    """{"game":{"id":"espn:401772891","sport":"football","league":"nfl","leagueName":"NFL","kind":"matchup","title":"Kansas City Chiefs @ Buffalo Bills","startUtc":"2026-11-29T17:00:00Z","state":"in","channelCount":2,"onNow":true,"availability":"available"},"channels":[{"idx":0,"id":"boxd:7001","num":"7001","name":"NFL Event 1","source":"teamarr","title":"Chiefs @ Bills","airStartUtc":"2026-11-29T17:00:00Z","airEndUtc":"2026-11-29T20:30:00Z","onNow":true},{"idx":1,"id":"boxd:2","num":"2","name":"CBS","source":"linear","title":"NFL Football","onNow":true}],"broadcasts":[{"market":"national","names":["CBS"]}],"venue":{"name":"Highmark Stadium","city":"Orchard Park"}}""",
                )

                path == "/livetv/api/v1/sports/games/espn%3A401772891/enrichment" ||
                    path == "/livetv/api/v1/sports/games/espn:401772891/enrichment" -> jsonOk(
                    """{"injuries":{"state":"ok","asOfUtc":"2026-11-29T17:50:00Z","teams":[{"espnId":"12","name":"Kansas City Chiefs","entries":[{"name":"Player A","position":"WR","status":"Questionable","type":"Ankle","detail":"Limited"}]}]},"odds":{"state":"ok","line":{"provider":"ESPN BET","details":"KC -2.5","overUnder":47.5,"spread":-2.5,"awayMoneyline":-135,"homeMoneyline":115,"asOfUtc":"2026-11-29T17:58:00Z"}}}""",
                )

                path == "/livetv/api/v1/sports/calendar" -> jsonOk(
                    """{"from":"2026-11-29","to":"2026-11-30","tz":"America/New_York","days":[{"date":"2026-11-29","games":5,"liveGames":2},{"date":"2026-11-30","games":3,"liveGames":0}]}""",
                )

                path == "/livetv/api/v1/recordings" && method == HttpMethod.Get -> jsonOk(
                    """{"recordings":[{"id":"rec-1","channelId":101,"channelName":"ESPN","start":"2026-12-03T18:00:00Z","end":"2026-12-03T19:00:00Z","status":"completed","title":"SportsCenter","playable":true}]}""",
                )

                path == "/livetv/api/v1/recordings" && method == HttpMethod.Post -> respond(
                    """{"id":"rec-2","channelId":101,"channelName":"ESPN","start":"2026-12-03T20:00:00Z","end":"2026-12-03T21:00:00Z","status":"scheduled","title":"NBA","playable":false}""",
                    HttpStatusCode.Created,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )

                path == "/livetv/api/v1/recordings/rec-2" && method == HttpMethod.Delete ->
                    respond("", HttpStatusCode.NoContent)

                path == "/livetv/api/v1/recordings/rec-1/stop" && method == HttpMethod.Post -> jsonOk(
                    """{"id":"rec-1","channelId":101,"channelName":"ESPN","start":"2026-12-03T18:00:00Z","end":"2026-12-03T19:00:00Z","recordStart":"2026-12-03T17:59:00Z","recordEnd":"2026-12-03T18:22:00Z","status":"stopped","title":"SportsCenter","playable":true}""",
                )

                path == "/livetv/api/v1/recordings/rec-1/play" && method == HttpMethod.Post -> jsonOk(
                    """{"url":"https://silo.example.invalid/livetv/rec/rectok","token":"rectok","kind":"file","expiresAt":"2026-12-03T19:00:00Z"}""",
                )

                else -> error("Unexpected request: $method $path")
            }
        }

        val session = FakeSiloSessionProvider(
            initialServerUrl = "https://silo.example.invalid",
            accessToken = "silo-token-1",
        )
        val base = "https://silo.example.invalid/livetv"
        val api = LiveTvApi(
            httpClient = client,
            sessionProvider = session,
            baseUrlProvider = { base },
        )

        val health = (api.healthz(base) as GatewayResult.Success).data
        assertEquals("ok", health.status)
        assertEquals(2, health.guideParseErrors)

        val info = (api.info(base) as GatewayResult.Success).data
        assertEquals("1.0.0", info.version)
        assertEquals("http://192.0.2.10:8996", info.lanBaseUrl)

        val me = (api.me() as GatewayResult.Success).data
        assertTrue(me.enabled)
        assertEquals("boxd", me.backendId)
        assertEquals(4, me.streamLimit)

        val channelsFirst = api.channels() as GatewayResult.Success
        assertEquals("sha1-cat", channelsFirst.etag)
        assertEquals(1, channelsFirst.data.channels.size)
        assertEquals("ESPN", channelsFirst.data.channels[0].name)
        assertEquals(GatewayResult.NotModified, api.channels(ifNoneMatch = "sha1-cat"))

        val guide = api.guide(
            start = "2026-12-03T18:00:00Z",
            end = "2026-12-03T21:00:00Z",
            channelIds = listOf(101),
        ) as GatewayResult.Success
        assertEquals("guide-etag-1", guide.etag)
        assertEquals("SportsCenter", guide.data.programmes["101"]?.first()?.title)

        val now = (api.now(listOf(101)) as GatewayResult.Success).data
        assertEquals("NFL Live", now.channels["101"]?.next?.title)

        val search = (api.search("espn", limit = 10) as GatewayResult.Success).data
        assertEquals(1, search.channels.size)
        assertEquals(1, search.programmes.size)

        val stream = (api.stream(101) as GatewayResult.Success).data
        assertEquals("https://silo.example.invalid/livetv/stream/tok123.ts", stream.url)

        val favs = (api.getFavorites() as GatewayResult.Success).data
        assertEquals(listOf("101", "102"), favs.channelIds)
        val putFavs = (api.putFavorites(listOf("102", "101"), ifMatch = "fav-1") as GatewayResult.Success).data
        assertEquals("fav-2", putFavs.etag)

        assertEquals(listOf("102", "101"), (api.getChannelOrder() as GatewayResult.Success).data.channelIds)
        assertEquals("ord-2", (api.putChannelOrder(listOf("101", "102")) as GatewayResult.Success).data.etag)

        assertEquals(1, (api.getFollows() as GatewayResult.Success).data.follows.size)
        assertEquals(2, (api.addFollow("2", "nba") as GatewayResult.Success).data.follows.size)
        assertEquals(1, (api.deleteFollow("12", "nfl") as GatewayResult.Success).data.follows.size)

        assertEquals(1, (api.getReminders() as GatewayResult.Success).data.reminders.size)
        assertEquals(
            "rem-2",
            (api.addReminder(ReminderRequest("game", "espn:401772891", "101", "2026-12-03T17:00:00Z", "Chiefs @ Bills")) as GatewayResult.Success).data.etag,
        )
        assertEquals(0, (api.deleteReminder("game", "espn:401772891") as GatewayResult.Success).data.reminders.size)

        val schedule = api.sportsSchedule(date = "2026-11-29", tz = "America/New_York") as GatewayResult.Success
        assertEquals("613a9f4c", schedule.etag)
        assertEquals(2, schedule.data.games.size)
        assertEquals(2, schedule.data.games[0].channelCount)
        assertEquals(SportsContract.UNKNOWN, schedule.data.games[1].kind)
        assertEquals(SportsContract.STATE_UNKNOWN, schedule.data.games[1].state)
        assertEquals(SportsContract.UNKNOWN, schedule.data.games[1].availability)

        val live = (api.sportsLive() as GatewayResult.Success).data
        assertEquals("24", live.games[0].awayScore)

        val detail = (api.sportsGame("espn:401772891") as GatewayResult.Success).data
        assertEquals(2, detail.channels.size)
        assertEquals(SportsContract.CHANNEL_SOURCE_TEAMARR, detail.channels[0].source)
        assertEquals("Highmark Stadium", detail.venue?.name)

        val enrichment = (api.sportsGameEnrichment("espn:401772891") as GatewayResult.Success).data
        assertEquals(SportsContract.ENRICHMENT_STATE_OK, enrichment.injuries.state)
        assertEquals(47.5, enrichment.odds.line?.overUnder)

        val calendar = (api.sportsCalendar("2026-11-29", "2026-11-30") as GatewayResult.Success).data
        assertEquals(5, calendar.days[0].games)

        assertEquals(1, (api.recordings() as GatewayResult.Success).data.recordings.size)
        assertEquals(
            "rec-2",
            (api.createRecording(CreateRecordingRequest(channelId = 101, start = "2026-12-03T20:00:00Z", end = "2026-12-03T21:00:00Z")) as GatewayResult.Success).data.id,
        )
        assertTrue(api.deleteRecording("rec-2") is GatewayResult.Success)
        val stopped = (api.stopRecording("rec-1") as GatewayResult.Success).data
        assertEquals("stopped", stopped.status)
        assertEquals("2026-12-03T18:22:00Z", stopped.recordEnd)
        assertEquals("file", (api.playRecording("rec-1") as GatewayResult.Success).data.kind)

        assertTrue(capturedRequests.any { it.headers[HttpHeaders.Authorization] == "Bearer silo-token-1" })
        client.close()
    }

    @Test
    fun `401 refreshes Silo token once and retries request once`() = runTest {
        val registry = FakeServerRegistry("https://silo.example.invalid")
        val tokenManager = TokenManagerImpl().apply {
            setServerUrl("https://silo.example.invalid")
            saveTokens(accessToken = "expired-token", refreshToken = "refresh-1", expiresIn = 3600)
        }
        var refreshRequests = 0
        // On the test scheduler like the gateway client, so nothing in this test waits on a real
        // thread while `runTest` owns the clock.
        val authHttp = HttpClient(
            MockEngine(
                MockEngineConfig().apply {
                    dispatcher = StandardTestDispatcher(testScheduler)
                    addHandler { request ->
                        assertEquals("/api/v2/auth/refresh", request.url.encodedPath)
                        refreshRequests += 1
                        respond(
                            """{"access_token":"fresh-token","refresh_token":"refresh-2","expires_in":3600}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                },
            ),
        ) {
            install(ContentNegotiation) { json(SiloJson) }
        }
        val session = SiloAuthSessionProvider(
            serverRegistry = registry,
            tokenManager = tokenManager,
            authApi = AuthApi(authHttp, ApiV2Gate.Unrestricted),
        )

        val authHeadersSeen = mutableListOf<String?>()
        val gatewayHttp = mockHttpClient { request ->
            val auth = request.headers[HttpHeaders.Authorization]
            authHeadersSeen += auth
            if (auth == "Bearer expired-token") {
                respond(
                    """{"type":"urn:grainwave:problem:invalid_credential","title":"Invalid credential","status":401,"detail":"Rejected","code":"invalid_credential"}""",
                    HttpStatusCode.Unauthorized,
                    headersOf(HttpHeaders.ContentType, "application/problem+json"),
                )
            } else {
                jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":6,"features":["channels"]}""")
            }
        }

        val api = LiveTvApi(
            httpClient = gatewayHttp,
            sessionProvider = session,
            baseUrlProvider = { "https://silo.example.invalid/livetv" },
        )

        val result = api.me() as GatewayResult.Success
        assertTrue(result.data.enabled)
        assertEquals(1, refreshRequests)
        assertEquals(listOf("Bearer expired-token", "Bearer fresh-token"), authHeadersSeen)
        assertEquals("fresh-token", tokenManager.getAccessToken())

        // If 401 persists even after refresh, the client must retry only once and not loop.
        var secondRefreshCalls = 0
        val alwaysUnauthorizedHttp = mockHttpClient {
            respond(
                """{"type":"urn:grainwave:problem:invalid_credential","title":"Invalid credential","status":401,"detail":"Still rejected","code":"invalid_credential"}""",
                HttpStatusCode.Unauthorized,
                headersOf(HttpHeaders.ContentType, "application/problem+json"),
            )
        }
        val countedSession = object : SiloSessionProvider by session {
            override suspend fun refreshAccessToken(failedToken: String?): String {
                secondRefreshCalls += 1
                return "still-bad-token"
            }
        }
        val failingApi = LiveTvApi(
            httpClient = alwaysUnauthorizedHttp,
            sessionProvider = countedSession,
            baseUrlProvider = { "https://silo.example.invalid/livetv" },
        )
        val problem = failingApi.me() as GatewayResult.Problem
        assertEquals(401, problem.status)
        assertEquals(1, secondRefreshCalls)

        gatewayHttp.close()
        alwaysUnauthorizedHttp.close()
        authHttp.close()
    }

    @Test
    fun `403 livetv_not_enabled sets LiveTvAvailability to NotEnabled`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "not_enabled.preferences_pb") },
        )
        val preferences = LiveTvPreferences(dataStore)
        val holder = LiveTvAvailabilityHolder()
        val session = FakeSiloSessionProvider("https://silo.example.invalid", "token-1")

        val client = mockHttpClient { request ->
            when (request.url.encodedPath) {
                "/livetv/api/v1/info" -> jsonOk(
                    """{"version":"1.0.0","features":["channels"],"sourceUrl":"https://github.com/ccoggle-ui/grainwave-gateway","lanBaseUrl":null,"streamBaseUrl":"https://silo.example.invalid/livetv"}""",
                )

                "/livetv/api/v1/me" -> respond(
                    """{"type":"urn:grainwave:problem:livetv_not_enabled","title":"Live TV not enabled","status":403,"detail":"Live TV is not enabled for this account.","code":"livetv_not_enabled"}""",
                    HttpStatusCode.Forbidden,
                    headersOf(HttpHeaders.ContentType, "application/problem+json"),
                )

                else -> error("Unexpected ${request.url}")
            }
        }

        val api = LiveTvApi(
            httpClient = client,
            sessionProvider = session,
            baseUrlProvider = { holder.currentGatewayBaseUrl() },
            onNotEnabled = { holder.markNotEnabled() },
        )
        val locator = GatewayLocator(
            api = api,
            sessionProvider = session,
            preferences = preferences,
            networkMonitor = FakeNetworkChangeMonitor(),
            availabilityHolder = holder,
            scope = backgroundScope,
            autoObserve = false,
        )

        val state = locator.refresh()
        assertEquals(LiveTvAvailability.NotEnabled, state)
        assertEquals(LiveTvAvailability.NotEnabled, locator.availability.value)

        // Also verify an in-flight API call returning 403 livetv_not_enabled updates holder.
        holder.update(
            LiveTvAvailability.Enabled(
                gatewayBaseUrl = "https://silo.example.invalid/livetv",
                info = GatewayInfoDto(version = "1.0.0"),
                me = MeDto(enabled = true, backendId = "boxd", streamLimit = 2),
            ),
        )
        val meResult = api.me() as GatewayResult.Problem
        assertEquals(403, meResult.status)
        assertEquals(GatewayProblemCodes.LIVETV_NOT_ENABLED, meResult.code)
        assertEquals(LiveTvAvailability.NotEnabled, holder.availability.value)

        client.close()
    }

    @Test
    fun `discovery prefers lanBaseUrl when healthz succeeds and falls back when unreachable or slow`() = runTest {
        // In memory: discovery is what this test pins, and the file-backed store cannot take more
        // than one write here (see InMemoryPreferencesDataStore).
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val holder = LiveTvAvailabilityHolder()
        val networkMonitor = FakeNetworkChangeMonitor()
        val session = FakeSiloSessionProvider("https://silo.example.invalid", "token-1")

        val lanGateway = "http://192.0.2.10:8996/livetv"
        val siloGateway = "https://silo.example.invalid/livetv"
        val manualGateway = "https://manual.local/livetv"

        var lanHealthy = true
        var lanSlow = false
        var gatewayReachable = true
        val meHosts = mutableListOf<String>()
        // Every discovery pass authenticates once, so this counts passes. Step 3 expects the pass to
        // keep the current gateway, which changes no observable state: only the request log can show
        // that the pass ran at all.
        val meCalls = MutableStateFlow(0)

        val client = mockHttpClient { request ->
            val host = request.url.host
            val path = request.url.encodedPath
            if (!gatewayReachable) {
                respond("", HttpStatusCode.NotFound)
            } else {
                when {
                    host == "silo.example.invalid" && path == "/livetv/api/v1/info" -> jsonOk(
                        """{"version":"1.0.0","features":["channels"],"sourceUrl":"https://github.com/ccoggle-ui/grainwave-gateway","lanBaseUrl":"http://192.0.2.10:8996","streamBaseUrl":"https://silo.example.invalid/livetv"}""",
                    )

                    host == "192.0.2.10" && path == "/livetv/healthz" -> {
                        if (lanSlow) {
                            delay(2_000L)
                        }
                        if (lanHealthy) {
                            jsonOk("""{"status":"ok","guideParseErrors":0}""")
                        } else {
                            respond("", HttpStatusCode.ServiceUnavailable)
                        }
                    }

                    host == "manual.local" && path == "/livetv/api/v1/info" -> jsonOk(
                        """{"version":"1.0.0","features":["channels"],"sourceUrl":"https://github.com/ccoggle-ui/grainwave-gateway","lanBaseUrl":"http://192.0.2.10:8996","streamBaseUrl":"https://manual.local/livetv"}""",
                    )

                    path == "/livetv/api/v1/me" -> {
                        meHosts += host
                        meCalls.value = meCalls.value + 1
                        jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":6,"features":["channels"]}""")
                    }

                    else -> respond("", HttpStatusCode.NotFound)
                }
            }
        }

        val api = LiveTvApi(
            httpClient = client,
            sessionProvider = session,
            baseUrlProvider = { holder.currentGatewayBaseUrl() },
            onNotEnabled = { holder.markNotEnabled() },
        )
        val locator = GatewayLocator(
            api = api,
            sessionProvider = session,
            preferences = preferences,
            networkMonitor = networkMonitor,
            availabilityHolder = holder,
            scope = backgroundScope,
            lanHealthTimeoutMs = 1_500L,
            autoObserve = true,
        )

        // 1) LAN healthy within 1500 ms -> prefers LAN URL and persists it in DataStore.
        val lanEnabled = settle("the first discovery to publish a gateway") {
            locator.availability.first { it !is LiveTvAvailability.Unknown }
        } as? LiveTvAvailability.Enabled
        assertNotNull("step 1 publishes an enabled gateway", lanEnabled)
        assertEquals("step 1 prefers the lan base url", lanGateway, lanEnabled?.gatewayBaseUrl)
        assertEquals(
            "step 1 persists the lan base url",
            lanGateway,
            preferences.state.first().discoveredGatewayUrl,
        )

        // 2) Network change where LAN healthz times out (>1500 ms) -> falls back to {siloBase}/livetv.
        lanSlow = true
        networkMonitor.emitChange()
        settle("the slow lan health probe to fall back to the silo base url") {
            locator.availability.first {
                (it as? LiveTvAvailability.Enabled)?.gatewayBaseUrl == siloGateway
            }
        }
        val wanFallback = locator.availability.value as? LiveTvAvailability.Enabled
        assertEquals("step 2 falls back to the silo base url", siloGateway, wanFallback?.gatewayBaseUrl)
        assertEquals(
            "step 2 persists the silo base url",
            siloGateway,
            preferences.state.first().discoveredGatewayUrl,
        )

        // 3) Network change where LAN healthz fails -> stays on {siloBase}/livetv.
        val passesBeforeStepThree = meCalls.value
        lanSlow = false
        lanHealthy = false
        networkMonitor.emitChange()
        settle("the third discovery pass to authenticate") { meCalls.first { it > passesBeforeStepThree } }
        assertEquals(
            "step 3 keeps authenticating against the silo base url",
            "silo.example.invalid",
            meHosts.lastOrNull(),
        )
        assertEquals(
            "step 3 stays on the silo base url",
            siloGateway,
            (locator.availability.value as? LiveTvAvailability.Enabled)?.gatewayBaseUrl,
        )

        // 4) Manual override URL wins over {siloBase}/livetv and skips LAN switch.
        lanHealthy = true
        preferences.setManualOverrideUrl("https://manual.local")
        settle("the manual override to win over the silo base url") {
            locator.availability.first {
                (it as? LiveTvAvailability.Enabled)?.gatewayBaseUrl == manualGateway
            }
        }
        assertEquals(
            "step 4 the manual override wins",
            manualGateway,
            (locator.availability.value as? LiveTvAvailability.Enabled)?.gatewayBaseUrl,
        )

        // 5) No reachable gateway -> NoGateway.
        preferences.setManualOverrideUrl(null)
        gatewayReachable = false
        locator.refresh()
        assertEquals(
            "step 5 an unreachable gateway is NoGateway",
            LiveTvAvailability.NoGateway,
            locator.availability.value,
        )
        assertNull("step 5 clears the active gateway url", holder.currentGatewayBaseUrl())
        assertFalse("step 5 discovered and authenticated against a gateway", meHosts.isEmpty())

        client.close()
    }

    /**
     * Waits, on the virtual clock, until [block] observes [what]; fails with [what] when it never
     * does.
     *
     * `advanceUntilIdle()` is not a completion barrier for `GatewayLocator`'s collectors: discovery
     * runs in three long-lived coroutines on [TestScope.backgroundScope] over a mock engine that
     * answers from the scheduler, so advancing time can return with a discovery pass still in
     * flight — the read right after it then sees the state the *previous* pass published, and a
     * step whose outcome equals the current state (step 3) cannot be told apart from a step that
     * never ran. Awaiting the state or the request the pass must produce drives it to completion,
     * because `runTest` advances virtual time while the test body is suspended, and it turns a pass
     * that never lands into a failure that names the step.
     */
    private suspend fun <T> settle(what: String, block: suspend () -> T): T =
        withTimeoutOrNull(SETTLE_TIMEOUT_MS) { block() }
            ?: throw AssertionError("timed out waiting for $what")

    @Test
    fun `old gateway recording json decodes cleanly and null pad fields are omitted when encoded`() {
        val oldJson =
            """{"id":"rec-old","channelId":7,"channelName":"News","start":"2026-12-03T20:00:00Z","end":"2026-12-03T21:00:00Z","status":"completed","title":"News at 8","playable":true}"""
        val decoded = LiveTvJson.decodeFromString<RecordingDto>(oldJson)
        assertEquals("rec-old", decoded.id)
        assertNull(decoded.recordStart)
        assertNull(decoded.recordEnd)
        assertNull(decoded.notice)

        val newJson =
            """{"id":"rec-new","channelId":7,"start":"2026-12-03T20:00:00Z","end":"2026-12-03T21:00:00Z","recordStart":"2026-12-03T20:03:00Z","recordEnd":"2026-12-03T21:05:00Z","notice":"starts_late","status":"scheduled","playable":false}"""
        val decodedNew = LiveTvJson.decodeFromString<RecordingDto>(newJson)
        assertEquals("2026-12-03T20:03:00Z", decodedNew.recordStart)
        assertEquals("2026-12-03T21:05:00Z", decodedNew.recordEnd)
        assertEquals("starts_late", decodedNew.notice)

        val unpadded = LiveTvJson.encodeToString(
            CreateRecordingRequest(channelId = 7, programmeId = "p-1", title = "News"),
        )
        assertFalse("padStartMinutes must be omitted when null", unpadded.contains("padStartMinutes"))
        assertFalse("padEndMinutes must be omitted when null", unpadded.contains("padEndMinutes"))

        val padded = LiveTvJson.encodeToString(
            CreateRecordingRequest(
                channelId = 7,
                programmeId = "p-1",
                title = "News",
                padStartMinutes = 0,
                padEndMinutes = 5,
            ),
        )
        assertTrue("explicit zero padStartMinutes must be sent", padded.contains("\"padStartMinutes\":0"))
        assertTrue("explicit padEndMinutes must be sent", padded.contains("\"padEndMinutes\":5"))
    }

    @Test
    fun `stopRecording maps 409 recording_not_active to a typed Problem`() = runTest {
        val client = mockHttpClient { request ->
            assertEquals("/livetv/api/v1/recordings/rec-done/stop", request.url.encodedPath)
            assertEquals(HttpMethod.Post, request.method)
            respond(
                """{"type":"about:blank","title":"Conflict","status":409,"code":"recording_not_active","detail":"Recording is not running"}""",
                HttpStatusCode.Conflict,
                headersOf(HttpHeaders.ContentType, "application/problem+json"),
            )
        }
        val api = LiveTvApi(
            httpClient = client,
            sessionProvider = FakeSiloSessionProvider("https://silo.example.invalid", "tok"),
            baseUrlProvider = { "https://silo.example.invalid/livetv" },
        )

        val result = api.stopRecording("rec-done")
        val problem = result as GatewayResult.Problem
        assertEquals(409, problem.status)
        assertEquals(GatewayProblemCodes.RECORDING_NOT_ACTIVE, problem.code)
        client.close()
    }

    /**
     * A gateway client whose engine runs on the test scheduler.
     *
     * `MockEngine` otherwise answers from its own thread pool, which puts the production
     * deadlines (the 1500 ms LAN health probe) on the wall clock while the test drives virtual
     * time: `withTimeoutOrNull` would fire at once and every probe would report a timeout.
     * Pinning the engine to `testScheduler` keeps requests, their `delay`s and those deadlines on
     * one virtual clock, so a slow handler and the health deadline are ordered by timestamp.
     */
    private fun TestScope.mockHttpClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): HttpClient = HttpClient(
        MockEngine(
            MockEngineConfig().apply {
                dispatcher = StandardTestDispatcher(testScheduler)
                addHandler(handler)
            },
        ),
    ) {
        install(ContentNegotiation) { json(LiveTvJson) }
        install(HttpTimeout)
    }

    private fun MockRequestHandleScope.jsonOk(
        body: String,
        etag: String? = null,
    ): HttpResponseData {
        val headers = buildList {
            add(HttpHeaders.ContentType to "application/json; charset=utf-8")
            if (etag != null) add(HttpHeaders.ETag to etag)
        }.toTypedArray()
        return respond(body, HttpStatusCode.OK, headersOf(*headers.map { it.first to listOf(it.second) }.toTypedArray()))
    }

    private companion object {
        /** How long a discovery pass may take, in virtual milliseconds, before the step fails. */
        const val SETTLE_TIMEOUT_MS: Long = 10_000L
    }
}

private class FakeNetworkChangeMonitor : NetworkChangeMonitor {
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val networkChanges: Flow<Unit> = changes

    fun emitChange() {
        changes.tryEmit(Unit)
    }
}

private class FakeSiloSessionProvider(
    initialServerUrl: String?,
    private var accessToken: String?,
) : SiloSessionProvider {
    private val serverUrlFlow = MutableStateFlow(initialServerUrl)
    override val activeServerUrl: Flow<String?> = serverUrlFlow
    override val sessionSignals: Flow<String?> = serverUrlFlow

    override fun currentServerUrl(): String? = serverUrlFlow.value

    override suspend fun currentAccessToken(): String? = accessToken

    override suspend fun refreshAccessToken(failedToken: String?): String? = accessToken
}

private class FakeServerRegistry(initialUrl: String) : ServerRegistry {
    private val server = ServerEntry(id = "srv-1", url = initialUrl)
    override val entries: StateFlow<List<ServerEntry>> = MutableStateFlow(listOf(server))
    override val activeServerId: StateFlow<String?> = MutableStateFlow(server.id)
    override val activeEntry: StateFlow<ServerEntry?> = MutableStateFlow(server)
    override val activeAccount: StateFlow<AccountEntry?> = MutableStateFlow(
        AccountEntry(localAccountId = "acc-1", serverId = server.id),
    )

    override suspend fun addOrUpdate(url: String, fetchedName: String?): String = server.id
    override suspend fun rename(serverId: String, userOverrideName: String?) = Unit
    override suspend fun setFetchedName(serverId: String, fetchedName: String?) = Unit
    override suspend fun setProfileId(serverId: String, profileId: String?) = Unit
    override suspend fun remove(serverId: String) = Unit
    override suspend fun signOut(serverId: String) = Unit
    override suspend fun switchTo(serverId: String) = Unit
    override suspend fun touchActive() = Unit
}
