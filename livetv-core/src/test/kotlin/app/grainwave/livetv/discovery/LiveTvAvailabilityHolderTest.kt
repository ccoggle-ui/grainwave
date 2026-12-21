// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import app.grainwave.livetv.api.GatewayFeatureNames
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTvAvailabilityHolderTest {

    @Test
    fun `features are empty for local source, filled from gateway response, and cleared on source change`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        val holder = LiveTvAvailabilityHolder()
        val session = FeaturesTestSessionProvider(
            initialServerUrl = "https://gateway.example",
            initialSessionSignal = "srv-a|https://gateway.example|acc-a|false",
            initialToken = "token-a",
        )
        val client = mockHttpClient { request ->
            val host = request.url.host
            val path = request.url.encodedPath
            when {
                host == "gateway.example" && path == "/livetv/api/v1/info" -> jsonOk(
                    """{"version":"1.0.0","features":["sports.teamChannels","sports.teams","channels.groupLayout"]}""",
                )

                host == "gateway.example" && path == "/livetv/api/v1/me" -> jsonOk(
                    """{"enabled":true,"backendId":"boxd","streamLimit":4,"features":["sports"]}""",
                )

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
            networkMonitor = NoOpNetworkChangeMonitor(),
            availabilityHolder = holder,
            scope = backgroundScope,
            autoObserve = false,
        )

        try {
            // Empty initially and when no gateway is present (e.g. local M3U source).
            assertEquals(emptySet<String>(), holder.features.value)
            assertFalse(holder.hasFeature(GatewayFeatureNames.SPORTS_TEAM_CHANNELS))
            holder.update(LiveTvAvailability.NoGateway)
            assertEquals(emptySet<String>(), holder.features.value)

            // Filled from gateway /info and /me responses.
            val enabled = locator.refresh()
            assertTrue(enabled is LiveTvAvailability.Enabled)
            assertEquals(
                setOf(
                    GatewayFeatureNames.SPORTS,
                    GatewayFeatureNames.SPORTS_TEAM_CHANNELS,
                    GatewayFeatureNames.SPORTS_TEAMS,
                    GatewayFeatureNames.CHANNELS_GROUP_LAYOUT,
                ),
                holder.features.value,
            )
            assertTrue(holder.hasFeature(GatewayFeatureNames.SPORTS))
            assertTrue(holder.hasFeature(GatewayFeatureNames.SPORTS_TEAM_CHANNELS))
            assertTrue(holder.hasFeature(GatewayFeatureNames.SPORTS_TEAMS))
            assertTrue(holder.hasFeature(GatewayFeatureNames.CHANNELS_GROUP_LAYOUT))

            // Cleared on source/session change to a server with no gateway.
            session.switchTo(
                serverUrl = "https://local-only.example",
                sessionSignal = "srv-b|https://local-only.example|acc-b|false",
                token = "token-b",
            )
            assertEquals(LiveTvAvailability.NoGateway, locator.refresh())
            assertEquals(emptySet<String>(), holder.features.value)
            assertFalse(holder.hasFeature(GatewayFeatureNames.SPORTS_TEAM_CHANNELS))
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

private class NoOpNetworkChangeMonitor : NetworkChangeMonitor {
    override val networkChanges: Flow<Unit> = MutableSharedFlow()
}

private class FeaturesTestSessionProvider(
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
}
