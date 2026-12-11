// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire contract of [KtorConfigTransferApi] against MockEngine: challenge fetch, config create
 * (201/409/429 mapping), redeem as POST (never GET), and bearer-token delete — with the request
 * body verified field by field so a silent rename cannot slip through.
 */
class ConfigTransferApiClientTest {

    // Pinned to the test scheduler (the LiveTvApiTest precedent) so MockEngine answers stay on
    // the runTest virtual clock instead of a real thread pool.
    private fun TestScope.apiClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData,
    ): KtorConfigTransferApi = KtorConfigTransferApi(
        httpClient = HttpClient(
            MockEngine(
                MockEngineConfig().apply {
                    dispatcher = StandardTestDispatcher(testScheduler)
                    addHandler(handler)
                },
            ),
        ) {
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000L
                requestTimeoutMillis = 20_000L
                socketTimeoutMillis = 20_000L
            }
            expectSuccess = false
        },
    )

    private fun MockRequestHandleScope.jsonResponse(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(content = body, status = status, headers = headersOf(HttpHeaders.ContentType, "application/json"))

    @Test
    fun `fetchChallenge parses the challenge document`() = runTest {
        var seenMethod: HttpMethod? = null
        var seenPath: String? = null
        val api = apiClient { request ->
            seenMethod = request.method
            seenPath = request.url.encodedPath
            jsonResponse("""{"challenge":"abc123","difficulty":16,"expiresAt":1800000000}""")
        }

        val result = api.fetchChallenge()

        assertEquals(HttpMethod.Get, seenMethod)
        assertEquals("/v1/challenge", seenPath)
        assertEquals(
            ConfigTransferResult.Success(ChallengeResponse("abc123", 16, 1_800_000_000L)),
            result,
        )
    }

    @Test
    fun `createConfig posts the full request document and parses 201`() = runTest {
        var method: HttpMethod? = null
        var bodyText: String? = null
        val api = apiClient { request ->
            method = request.method
            val body = request.body as TextContent
            bodyText = body.text
            jsonResponse(
                """{"lookupId":"ABC123","expiresAt":1800000000,"maxRedemptions":2,"deleteToken":"tok-1"}""",
                HttpStatusCode.Created,
            )
        }
        val request = CreateConfigRequest(
            lookupId = "ABC123",
            salt = "c2FsdA==",
            ciphertext = "Y2lwaGVy",
            kdfIterations = 250_000,
            schemaVersion = 1,
            ttlSeconds = 3600,
            maxRedemptions = 2,
            challenge = "chal",
            nonce = "42",
        )

        val result = api.createConfig(request)

        assertEquals(HttpMethod.Post, method)
        val sent = Json.parseToJsonElement(bodyText!!).jsonObject
        assertEquals("ABC123", sent.getValue("lookupId").jsonPrimitive.content)
        assertEquals("c2FsdA==", sent.getValue("salt").jsonPrimitive.content)
        assertEquals("Y2lwaGVy", sent.getValue("ciphertext").jsonPrimitive.content)
        assertEquals("250000", sent.getValue("kdfIterations").jsonPrimitive.content)
        assertEquals("1", sent.getValue("schemaVersion").jsonPrimitive.content)
        assertEquals("3600", sent.getValue("ttlSeconds").jsonPrimitive.content)
        assertEquals("2", sent.getValue("maxRedemptions").jsonPrimitive.content)
        assertEquals("chal", sent.getValue("challenge").jsonPrimitive.content)
        assertEquals("42", sent.getValue("nonce").jsonPrimitive.content)
        assertEquals(
            ConfigTransferResult.Success(CreateConfigResponse("ABC123", 1_800_000_000L, 2, "tok-1")),
            result,
        )
    }

    @Test
    fun `createConfig maps 409 to Collision and 429 to RateLimited with Retry-After`() = runTest {
        val request = CreateConfigRequest("ABC123", "s", "c", 250_000, 1, 3600, 1, "chal", "1")

        val collisionApi = apiClient { respondError(HttpStatusCode.Conflict) }
        assertEquals(ConfigTransferResult.Collision, collisionApi.createConfig(request))

        val limitedApi = apiClient {
            respond(
                "",
                HttpStatusCode.TooManyRequests,
                headersOf(HttpHeaders.RetryAfter, "30"),
            )
        }
        assertEquals(
            ConfigTransferResult.RateLimited(retryAfterSeconds = 30L),
            limitedApi.createConfig(request),
        )
    }

    @Test
    fun `redeem is a POST and parses the redeemed blob`() = runTest {
        var method: HttpMethod? = null
        var path: String? = null
        val api = apiClient { request ->
            method = request.method
            path = request.url.encodedPath
            jsonResponse(
                """{"lookupId":"ABC123","salt":"c2FsdA==","ciphertext":"Y2lwaGVy","kdfIterations":250000,""" +
                    """"schemaVersion":1,"remainingRedemptions":1,"expiresAt":1800000000}""",
            )
        }

        val result = api.redeemConfig("ABC123")

        assertEquals(HttpMethod.Post, method) // redeeming via GET would leak into logs/caches
        assertEquals("/v1/configs/ABC123/redeem", path)
        val success = result as ConfigTransferResult.Success
        assertEquals("c2FsdA==", success.data.salt)
        assertEquals(250_000, success.data.kdfIterations)
        assertEquals(1, success.data.remainingRedemptions)
    }

    @Test
    fun `redeem maps 404 to NotFound`() = runTest {
        val api = apiClient { respondError(HttpStatusCode.NotFound) }

        assertEquals(ConfigTransferResult.NotFound, api.redeemConfig("ABC123"))
    }

    @Test
    fun `delete sends the bearer token and accepts 204`() = runTest {
        var method: HttpMethod? = null
        var authorization: String? = null
        val api = apiClient { request ->
            method = request.method
            authorization = request.headers[HttpHeaders.Authorization]
            respond("", HttpStatusCode.NoContent)
        }

        val result = api.deleteConfig("ABC123", "tok-1")

        assertEquals(HttpMethod.Delete, method)
        assertEquals("Bearer tok-1", authorization)
        assertEquals(ConfigTransferResult.Success(Unit), result)
    }

    @Test
    fun `server failures map to ServerUnavailable`() = runTest {
        val api = apiClient { respondError(HttpStatusCode.ServiceUnavailable) }

        assertEquals(ConfigTransferResult.ServerUnavailable, api.fetchChallenge())
        assertTrue(api.fetchChallenge() is ConfigTransferResult.ServerUnavailable)
    }
}
