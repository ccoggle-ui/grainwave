// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.LiveTvJson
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
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayLocatorTest {

    @Test
    fun `switching servers clears discovery state and never sends server B token to server A gateway`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val holder = LiveTvAvailabilityHolder()
        val session = MutableTestSessionProvider(
            initialServerUrl = "https://server-a.example",
            initialSessionSignal = "srv-a|https://server-a.example|acc-a|false",
            initialToken = "token-a",
        )
        val requestsToLanA = mutableListOf<HttpRequestData>()

        val client = mockHttpClient { request ->
            val host = request.url.host
            val path = request.url.encodedPath
            if (host == "192.0.2.10") {
                requestsToLanA += request
            }
            when {
                host == "server-a.example" && path == "/livetv/api/v1/info" -> jsonOk(
                    """{"version":"1.0.0","features":["channels"],"lanBaseUrl":"http://192.0.2.10:8996"}""",
                )

                host == "192.0.2.10" && path == "/livetv/healthz" -> jsonOk(
                    """{"status":"ok","guideParseErrors":0}""",
                )

                host == "192.0.2.10" && path == "/livetv/api/v1/info" -> jsonOk(
                    """{"version":"1.0.0","features":["channels"],"lanBaseUrl":"http://192.0.2.10:8996"}""",
                )

                host == "192.0.2.10" && path == "/livetv/api/v1/me" -> jsonOk(
                    """{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels"]}""",
                )

                host == "server-b.example" && path == "/livetv/api/v1/info" ->
                    respond("", HttpStatusCode.NotFound)

                else -> respond("", HttpStatusCode.NotFound)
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
            networkMonitor = TestNetworkChangeMonitor(),
            availabilityHolder = holder,
            scope = backgroundScope,
            autoObserve = false,
        )

        try {
            val serverAState = locator.refresh()
            assertTrue(serverAState is LiveTvAvailability.Enabled)
            assertEquals("http://192.0.2.10:8996/livetv", (serverAState as LiveTvAvailability.Enabled).gatewayBaseUrl)
            assertEquals("http://192.0.2.10:8996/livetv", preferences.state.first().discoveredGatewayUrl)

            // Switch to server B (which has no Live TV gateway), while server A's LAN gateway stays up.
            session.switchTo(
                serverUrl = "https://server-b.example",
                sessionSignal = "srv-b|https://server-b.example|acc-b|false",
                token = "token-b",
            )
            val serverBState = locator.refresh()

            assertEquals(LiveTvAvailability.NoGateway, serverBState)
            assertNull(holder.currentGatewayBaseUrl())
            assertNull(preferences.state.first().discoveredGatewayUrl)
            assertFalse(
                "server B bearer token must never be sent to server A's gateway",
                requestsToLanA.any { it.headers[HttpHeaders.Authorization] == "Bearer token-b" },
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun `switching account on same server clears prior Enabled state and re-evaluates user`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val holder = LiveTvAvailabilityHolder()
        val session = MutableTestSessionProvider(
            initialServerUrl = "https://server-a.example",
            initialSessionSignal = "srv-a|https://server-a.example|user-1|false",
            initialToken = "token-user-1",
        )

        val client = mockHttpClient { request ->
            when (request.url.encodedPath) {
                "/livetv/api/v1/info" -> jsonOk("""{"version":"1.0.0","features":["channels"]}""")
                "/livetv/api/v1/me" -> {
                    if (request.headers[HttpHeaders.Authorization] == "Bearer token-user-1") {
                        jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels"]}""")
                    } else {
                        respond(
                            """{"type":"urn:grainwave:problem:livetv_not_enabled","title":"Not enabled","status":403,"code":"livetv_not_enabled"}""",
                            HttpStatusCode.Forbidden,
                            headersOf(HttpHeaders.ContentType, "application/problem+json"),
                        )
                    }
                }

                else -> respond("", HttpStatusCode.NotFound)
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
            networkMonitor = TestNetworkChangeMonitor(),
            availabilityHolder = holder,
            scope = backgroundScope,
            autoObserve = false,
        )

        try {
            assertTrue(locator.refresh() is LiveTvAvailability.Enabled)

            session.switchTo(
                serverUrl = "https://server-a.example",
                sessionSignal = "srv-a|https://server-a.example|user-2|false",
                token = "token-user-2",
            )
            assertEquals(LiveTvAvailability.NotEnabled, locator.refresh())
        } finally {
            client.close()
        }
    }

    @Test
    fun `mid-flight server switch discards stale discovery result and does not leak new token`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val holder = LiveTvAvailabilityHolder()
        val session = MutableTestSessionProvider(
            initialServerUrl = "https://server-a.example",
            initialSessionSignal = "srv-a|https://server-a.example|acc-a|false",
            initialToken = "token-a",
        )
        val serverAInfoStarted = CompletableDeferred<Unit>()
        val releaseServerAInfo = CompletableDeferred<Unit>()
        val meRequestsToServerA = mutableListOf<HttpRequestData>()

        val client = mockHttpClient { request ->
            val host = request.url.host
            val path = request.url.encodedPath
            when {
                host == "server-a.example" && path == "/livetv/api/v1/info" -> {
                    serverAInfoStarted.complete(Unit)
                    releaseServerAInfo.await()
                    jsonOk("""{"version":"1.0.0","features":["channels"]}""")
                }

                host == "server-a.example" && path == "/livetv/api/v1/me" -> {
                    meRequestsToServerA += request
                    jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels"]}""")
                }

                else -> respond("", HttpStatusCode.NotFound)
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
            networkMonitor = TestNetworkChangeMonitor(),
            availabilityHolder = holder,
            scope = backgroundScope,
            autoObserve = false,
        )

        try {
            val inFlight = async { locator.refresh() }
            serverAInfoStarted.await()

            session.switchTo(
                serverUrl = "https://server-b.example",
                sessionSignal = "srv-b|https://server-b.example|acc-b|false",
                token = "token-b",
            )
            releaseServerAInfo.complete(Unit)

            assertEquals(LiveTvAvailability.Unknown, inFlight.await())
            assertTrue("server A /me must not run after switching to server B", meRequestsToServerA.isEmpty())
            assertNull(holder.currentGatewayBaseUrl())
            assertNull(preferences.state.first().discoveredGatewayUrl)
        } finally {
            client.close()
        }
    }

    @Test
    fun `network change bursts are debounced into a single refresh`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val holder = LiveTvAvailabilityHolder()
        val networkMonitor = TestNetworkChangeMonitor()
        val session = MutableTestSessionProvider(
            initialServerUrl = "https://server-a.example",
            initialSessionSignal = "srv-a|https://server-a.example|acc-a|false",
            initialToken = "token-a",
        )
        var meCalls = 0

        val client = mockHttpClient { request ->
            when (request.url.encodedPath) {
                "/livetv/api/v1/info" -> jsonOk("""{"version":"1.0.0","features":["channels"]}""")
                "/livetv/api/v1/me" -> {
                    meCalls += 1
                    jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels"]}""")
                }

                else -> respond("", HttpStatusCode.NotFound)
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
            autoObserve = true,
            networkChangeDebounceMs = 500L,
        )

        try {
            runCurrent()
            assertTrue(locator.availability.value is LiveTvAvailability.Enabled)
            val baselineCalls = meCalls

            repeat(5) {
                networkMonitor.emitChange()
                advanceTimeBy(50L)
                runCurrent()
            }
            // Still inside the 500ms debounce window after the last burst event.
            advanceTimeBy(400L)
            runCurrent()
            assertEquals(baselineCalls, meCalls)

            // Past the debounce window -> exactly one coalesced refresh runs.
            advanceTimeBy(150L)
            runCurrent()
            assertEquals(baselineCalls + 1, meCalls)
        } finally {
            client.close()
        }
    }

    @Test
    fun `stale-while-revalidate keeps Enabled across transient failures while preserving cold-start Checking and definitive drops`() =
        runTest {
            val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
            val holder = LiveTvAvailabilityHolder()
            val session = MutableTestSessionProvider(
                initialServerUrl = "https://server-a.example",
                initialSessionSignal = "srv-a|https://server-a.example|acc-a|false",
                initialToken = null,
            )

            var infoBehavior: () -> HttpResponseData? = { null }
            var meBehavior: (MockRequestHandleScope) -> HttpResponseData = { scope ->
                scope.jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels"]}""")
            }

            val client = mockHttpClient { request ->
                when (request.url.encodedPath) {
                    "/livetv/api/v1/info" -> infoBehavior()
                        ?: jsonOk("""{"version":"1.0.0","features":["channels"]}""")

                    "/livetv/api/v1/me" -> meBehavior(this)
                    else -> respond("", HttpStatusCode.NotFound)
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
                networkMonitor = TestNetworkChangeMonitor(),
                availabilityHolder = holder,
                scope = backgroundScope,
                autoObserve = false,
            )

            try {
                // 1) Cold start without a token yet stays Unknown ("Checking…").
                assertEquals(LiveTvAvailability.Unknown, locator.refresh())
                assertEquals(LiveTvAvailability.Unknown, locator.availability.value)

                // 2) Cold start with an unreachable gateway reports NoGateway.
                session.accessToken = "token-a"
                infoBehavior = { throw IOException("cold-start offline") }
                assertEquals(LiveTvAvailability.NoGateway, locator.refresh())

                // 3) Gateway becomes reachable -> Enabled.
                infoBehavior = { null }
                val enabled = locator.refresh()
                assertTrue(enabled is LiveTvAvailability.Enabled)

                // 4a) Transient /info network blip -> stays Enabled.
                infoBehavior = { throw IOException("transient timeout") }
                assertEquals(enabled, locator.refresh())
                assertEquals(enabled, locator.availability.value)

                // 4b) Transient /me network error -> stays Enabled.
                infoBehavior = { null }
                meBehavior = { throw IOException("socket reset") }
                assertEquals(enabled, locator.refresh())
                assertEquals(enabled, locator.availability.value)

                // 4c) Transient /me 304 NotModified -> stays Enabled.
                meBehavior = { scope -> scope.respond("", HttpStatusCode.NotModified) }
                assertEquals(enabled, locator.refresh())
                assertEquals(enabled, locator.availability.value)

                // 4d) Transient /me 503 server error -> stays Enabled.
                meBehavior = { scope -> scope.respond("", HttpStatusCode.ServiceUnavailable) }
                assertEquals(enabled, locator.refresh())
                assertEquals(enabled, locator.availability.value)

                // 4e) Momentarily missing token while still signed into the same session -> stays Enabled.
                meBehavior = { scope ->
                    scope.jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels"]}""")
                }
                session.accessToken = null
                assertEquals(enabled, locator.refresh())
                assertEquals(enabled, locator.availability.value)
                session.accessToken = "token-a"

                // 5) Definitive 403 livetv_not_enabled -> drops to NotEnabled.
                meBehavior = { scope ->
                    scope.respond(
                        """{"type":"urn:grainwave:problem:livetv_not_enabled","title":"Not enabled","status":403,"code":"livetv_not_enabled"}""",
                        HttpStatusCode.Forbidden,
                        headersOf(HttpHeaders.ContentType, "application/problem+json"),
                    )
                }
                assertEquals(LiveTvAvailability.NotEnabled, locator.refresh())
                assertEquals(LiveTvAvailability.NotEnabled, locator.availability.value)

                // 6) Re-enable, then definitively sign out -> drops to Unknown and clears active gateway URL.
                meBehavior = { scope ->
                    scope.jsonOk("""{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["channels"]}""")
                }
                assertTrue(locator.refresh() is LiveTvAvailability.Enabled)

                session.signOut()
                assertEquals(LiveTvAvailability.Unknown, locator.refresh())
                assertEquals(LiveTvAvailability.Unknown, locator.availability.value)
                assertNull(holder.currentGatewayBaseUrl())
                assertNull(preferences.state.first().discoveredGatewayUrl)
            } finally {
                client.close()
            }
        }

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

    private fun MockRequestHandleScope.jsonOk(body: String): HttpResponseData =
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json; charset=utf-8"))
}

private class TestNetworkChangeMonitor : NetworkChangeMonitor {
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    override val networkChanges: Flow<Unit> = changes

    fun emitChange() {
        changes.tryEmit(Unit)
    }
}

private class MutableTestSessionProvider(
    initialServerUrl: String?,
    initialSessionSignal: String?,
    initialToken: String?,
) : SiloSessionProvider {
    private val serverUrlFlow = MutableStateFlow(initialServerUrl)
    private val sessionSignalsFlow = MutableStateFlow(initialSessionSignal)
    var accessToken: String? = initialToken
    private var signedOut: Boolean = initialServerUrl == null

    override val activeServerUrl: Flow<String?> = serverUrlFlow
    override val sessionSignals: Flow<String?> = sessionSignalsFlow

    override fun currentServerUrl(): String? = serverUrlFlow.value

    override fun isSignedOut(): Boolean = signedOut

    override suspend fun currentAccessToken(): String? = accessToken

    override suspend fun refreshAccessToken(failedToken: String?): String? = accessToken

    fun switchTo(serverUrl: String?, sessionSignal: String?, token: String?) {
        signedOut = serverUrl == null
        accessToken = token
        serverUrlFlow.value = serverUrl
        sessionSignalsFlow.value = sessionSignal
    }

    fun signOut() {
        signedOut = true
        accessToken = null
        serverUrlFlow.value = null
        sessionSignalsFlow.value = null
    }
}
