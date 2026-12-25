// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.requests

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.SiloAuthPlugin
import org.siloserver.silo.network.SiloJson
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.TokenManagerImpl

/** The wire contract with the plugin, over Silo's real auth plugin. */
class SentCancelApiTest {
    private val requests = mutableListOf<HttpRequestData>()
    private var answer: (HttpRequestData) -> Pair<HttpStatusCode, String> = { HttpStatusCode.OK to "{}" }

    private val api =
        HttpSentCancelApi(
            HttpClient(
                MockEngine { request ->
                    requests += request
                    val (status, body) = answer(request)
                    respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
                },
            ) {
                install(ContentNegotiation) { json(SiloJson) }
                install(SiloAuthPlugin) { tokenManager = PinnedTokens() }
            },
        )

    @Test
    fun `a cancel goes to the pinned server as the pinned profile, with no origin`() =
        runTest {
            answer = { HttpStatusCode.Accepted to "{}" }

            assertEquals(CancelCall.Ok(CancellationState.Cancelling), api.cancel(SCOPE, "9", "req-1"))

            val sent = requests.single()
            assertEquals(HttpMethod.Post, sent.method)
            assertEquals("https://silo.test/api/v2/plugin-content/plugins/9/api/cancellations", sent.url.toString())
            assertEquals("Bearer access", sent.headers[HttpHeaders.Authorization])
            assertEquals("prof-1", sent.headers["X-Profile-Id"])
            assertEquals("pin-token", sent.headers["X-Profile-Token"])
            assertNull(sent.headers[HttpHeaders.Origin])
            assertEquals("""{"request_id":"req-1"}""", (sent.body as TextContent).text)
        }

    @Test
    fun `200 means cancelled at once`() =
        runTest {
            assertEquals(CancelCall.Ok(CancellationState.Cancelled), api.cancel(SCOPE, "9", "req-1"))
        }

    @Test
    fun `refusals carry their reason and wait`() =
        runTest {
            val codes =
                mapOf(
                    "jellyseerr_request" to CancelRefusal.JellyseerrRequest,
                    "already_delivered" to CancelRefusal.AlreadyDelivered,
                    "other_seasons" to CancelRefusal.OtherSeasons,
                    "already_closed" to CancelRefusal.Closed,
                    "not_found" to CancelRefusal.Closed,
                    "not_supported" to CancelRefusal.NotSupported,
                    "something_new" to CancelRefusal.Unavailable,
                )
            for ((code, reason) in codes) {
                answer = { HttpStatusCode.Conflict to """{"error":{"code":"$code"}}""" }
                assertEquals(code, CancelCall.Refused(reason), api.cancel(SCOPE, "9", "req-1"))
            }

            answer = {
                HttpStatusCode.TooManyRequests to """{"error":{"code":"rate_limited","retry_after_seconds":90}}"""
            }
            assertEquals(CancelCall.Refused(CancelRefusal.RateLimited, 90), api.cancel(SCOPE, "9", "req-1"))
        }

    @Test
    fun `an unclear cancel is unavailable and is not sent again`() =
        runTest {
            answer = { throw IOException("reset") }
            assertEquals(UNAVAILABLE, api.cancel(SCOPE, "9", "req-1"))
            assertEquals(1, requests.size)

            answer = { HttpStatusCode.ServiceUnavailable to "<html>" }
            assertEquals(UNAVAILABLE, api.cancel(SCOPE, "9", "req-1"))
            assertEquals(2, requests.size)
        }

    @Test
    fun `the plugin is found in the unpaged list Silo sends`() =
        runTest {
            answer = {
                HttpStatusCode.OK to
                    """{"items":[{"assets":[],"id":"9","plugin_id":"ccoggle.myrequests","routes":[],"version":"0.2.0"}]}"""
            }
            assertEquals(CancelCall.Ok("9"), api.findPlugin(SCOPE))

            answer = { HttpStatusCode.OK to """{"items":[]}""" }
            assertEquals(CancelCall.Ok<String?>(null), api.findPlugin(SCOPE))
        }

    @Test
    fun `the plugin is found on a later page`() =
        runTest {
            answer = { request ->
                HttpStatusCode.OK to
                    if (request.url.parameters["cursor"] == null) {
                        """{"items":[{"id":"1","plugin_id":"other"}],"page":{"has_more":true,"next_cursor":"c2"}}"""
                    } else {
                        """{"items":[{"id":"9","plugin_id":"ccoggle.myrequests"}],"page":{"has_more":false,"next_cursor":null}}"""
                    }
            }

            assertEquals(CancelCall.Ok("9"), api.findPlugin(SCOPE))
            assertEquals("c2", requests.last().url.parameters["cursor"])
        }

    @Test
    fun `a server without the plugin says so, and a failure says nothing`() =
        runTest {
            answer = { HttpStatusCode.OK to """{"items":[],"page":{"has_more":false}}""" }
            assertEquals(CancelCall.Ok<String?>(null), api.findPlugin(SCOPE))

            answer = { HttpStatusCode.NotFound to "not found" }
            assertEquals(UNAVAILABLE, api.findPlugin(SCOPE))

            answer = { HttpStatusCode.OK to """{"items":[{"id":"../x","plugin_id":"ccoggle.myrequests"}],"page":{"has_more":false}}""" }
            assertEquals(UNAVAILABLE, api.findPlugin(SCOPE))
        }

    @Test
    fun `only a real boolean answers the capability question`() =
        runTest {
            answer = { HttpStatusCode.OK to """{"cancel":false}""" }
            assertEquals(CancelCall.Ok(false), api.canCancel(SCOPE, "9"))

            for (body in listOf("{}", """{"cancel":"true"}""", """{"cancel":null}""", "[]", "nope")) {
                answer = { HttpStatusCode.OK to body }
                assertEquals(body, UNAVAILABLE, api.canCancel(SCOPE, "9"))
            }
        }

    @Test
    fun `the list is read, and a bad shape is unavailable`() =
        runTest {
            answer = {
                HttpStatusCode.OK to
                    """{"cancellations":[{"request_id":"req-1","media_type":"movie","tmdb_id":5,"title":"T",""" +
                    """"state":"gave_up","started_at":"2026-01-01T00:00:00Z","finished_at":null}]}"""
            }
            val read = api.cancellations(SCOPE, "9") as CancelCall.Ok
            assertEquals(CancellationState.GaveUp, read.value.single().state)

            for (body in listOf("{}", """{"cancellations":null}""", """{"cancellations":[{"request_id":"r"}]}""")) {
                answer = { HttpStatusCode.OK to body }
                assertEquals(body, UNAVAILABLE, api.cancellations(SCOPE, "9"))
            }
        }

    private class PinnedTokens(
        delegate: TokenManager = TokenManagerImpl(),
    ) : TokenManager by delegate {
        override suspend fun getAccessTokenForScope(scope: AuthScopeSnapshot): String = "access"
    }

    private companion object {
        val UNAVAILABLE = CancelCall.Refused(CancelRefusal.Unavailable)
        val SCOPE =
            AuthScopeSnapshot(
                serverId = "srv-1",
                profileId = "prof-1",
                serverUrl = "https://silo.test",
                profileToken = "pin-token",
            )
    }
}
