// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.session

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.SiloAuthPlugin
import org.siloserver.silo.network.SiloJson
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.TokenManagerImpl
import org.siloserver.silo.network.api.AuthApi
import org.siloserver.silo.network.apiv2.ApiV2Gate

@OptIn(ExperimentalCoroutinesApi::class)
class SiloSessionProviderTest {

    @Test
    fun `concurrent Silo 401 and Live TV refresh perform only one refresh when Silo wins mutex`() = runTest {
        val serverUrl = "https://silo.example.invalid"
        val registry = SessionTestServerRegistry(serverUrl)
        val tokenManager = ScopedTestTokenManager(serverId = "srv-1", scopedServerUrl = serverUrl).apply {
            setServerUrl(serverUrl)
            saveTokens(accessToken = "expired-token", refreshToken = "refresh-1", expiresIn = 3600)
        }

        val refreshStarted = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        val refreshCount = AtomicInteger(0)

        val sharedSiloHttp = HttpClient(
            MockEngine(
                MockEngineConfig().apply {
                    dispatcher = StandardTestDispatcher(testScheduler)
                    addHandler { request ->
                        when (request.url.encodedPath) {
                            "/api/v2/catalog/items" -> {
                                if (request.headers[HttpHeaders.Authorization] == "Bearer expired-token") {
                                    respond("", HttpStatusCode.Unauthorized)
                                } else {
                                    assertEquals("Bearer fresh-token", request.headers[HttpHeaders.Authorization])
                                    respond(
                                        """{"items":[]}""",
                                        HttpStatusCode.OK,
                                        headersOf(HttpHeaders.ContentType, "application/json"),
                                    )
                                }
                            }

                            "/api/v2/auth/refresh" -> {
                                val attempt = refreshCount.incrementAndGet()
                                if (attempt == 1) {
                                    refreshStarted.complete(Unit)
                                    releaseRefresh.await()
                                }
                                respond(
                                    """{"access_token":"fresh-token","refresh_token":"refresh-2","expires_in":3600}""",
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }

                            "/api/v2/account/me" -> {
                                assertEquals("Bearer fresh-token", request.headers[HttpHeaders.Authorization])
                                respond(
                                    """{"id":"1","username":"member","email":"m@example.test","role":"user"}""",
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }

                            else -> error("Unexpected request: ${request.url}")
                        }
                    }
                },
            ),
        ) {
            install(ContentNegotiation) { json(SiloJson) }
            install(SiloAuthPlugin) {
                this.tokenManager = tokenManager
            }
        }

        val authApi = AuthApi(sharedSiloHttp, ApiV2Gate.Unrestricted)
        val sessionProvider = SiloAuthSessionProvider(
            serverRegistry = registry,
            tokenManager = tokenManager,
            authApi = authApi,
        )

        try {
            val siloCall = async { sharedSiloHttp.get("/api/v2/catalog/items") }
            refreshStarted.await()

            val liveTvRefresh = async { sessionProvider.refreshAccessToken("expired-token") }
            runCurrent()

            releaseRefresh.complete(Unit)

            assertEquals(HttpStatusCode.OK, siloCall.await().status)
            assertEquals("fresh-token", liveTvRefresh.await())
            assertEquals(1, refreshCount.get())
            assertEquals("fresh-token", tokenManager.getAccessToken())
        } finally {
            sharedSiloHttp.close()
        }
    }

    @Test
    fun `concurrent Live TV refresh and Silo 401 perform only one refresh when Live TV wins mutex`() = runTest {
        val serverUrl = "https://silo.example.invalid"
        val registry = SessionTestServerRegistry(serverUrl)
        val tokenManager = ScopedTestTokenManager(serverId = "srv-1", scopedServerUrl = serverUrl).apply {
            setServerUrl(serverUrl)
            saveTokens(accessToken = "expired-token", refreshToken = "refresh-1", expiresIn = 3600)
        }

        val refreshStarted = CompletableDeferred<Unit>()
        val siloGot401 = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        val refreshCount = AtomicInteger(0)

        val sharedSiloHttp = HttpClient(
            MockEngine(
                MockEngineConfig().apply {
                    dispatcher = StandardTestDispatcher(testScheduler)
                    addHandler { request ->
                        when (request.url.encodedPath) {
                            "/api/v2/catalog/items" -> {
                                if (request.headers[HttpHeaders.Authorization] == "Bearer expired-token") {
                                    siloGot401.complete(Unit)
                                    respond("", HttpStatusCode.Unauthorized)
                                } else {
                                    assertEquals("Bearer fresh-token", request.headers[HttpHeaders.Authorization])
                                    respond(
                                        """{"items":[]}""",
                                        HttpStatusCode.OK,
                                        headersOf(HttpHeaders.ContentType, "application/json"),
                                    )
                                }
                            }

                            "/api/v2/auth/refresh" -> {
                                val attempt = refreshCount.incrementAndGet()
                                if (attempt == 1) {
                                    refreshStarted.complete(Unit)
                                    releaseRefresh.await()
                                }
                                respond(
                                    """{"access_token":"fresh-token","refresh_token":"refresh-2","expires_in":3600}""",
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }

                            "/api/v2/account/me" -> {
                                assertEquals("Bearer fresh-token", request.headers[HttpHeaders.Authorization])
                                respond(
                                    """{"id":"1","username":"member","email":"m@example.test","role":"user"}""",
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }

                            else -> error("Unexpected request: ${request.url}")
                        }
                    }
                },
            ),
        ) {
            install(ContentNegotiation) { json(SiloJson) }
            install(SiloAuthPlugin) {
                this.tokenManager = tokenManager
            }
        }

        val authApi = AuthApi(sharedSiloHttp, ApiV2Gate.Unrestricted)
        val sessionProvider = SiloAuthSessionProvider(
            serverRegistry = registry,
            tokenManager = tokenManager,
            authApi = authApi,
        )

        try {
            val liveTvRefresh = async { sessionProvider.refreshAccessToken("expired-token") }
            refreshStarted.await()

            val siloCall = async { sharedSiloHttp.get("/api/v2/catalog/items") }
            siloGot401.await()
            runCurrent()

            releaseRefresh.complete(Unit)

            assertEquals("fresh-token", liveTvRefresh.await())
            assertEquals(HttpStatusCode.OK, siloCall.await().status)
            assertEquals(1, refreshCount.get())
            assertEquals("fresh-token", tokenManager.getAccessToken())
        } finally {
            sharedSiloHttp.close()
        }
    }

    @Test
    fun `refresh returns null if active identity changes during shared refresh`() = runTest {
        val serverUrl = "https://silo.example.invalid"
        val registry = SessionTestServerRegistry(serverUrl)
        val tokenManager = ScopedTestTokenManager(serverId = "srv-1", scopedServerUrl = serverUrl).apply {
            setServerUrl(serverUrl)
            saveTokens(accessToken = "expired-token", refreshToken = "refresh-1", expiresIn = 3600)
        }

        val sessionProvider = SiloAuthSessionProvider(
            serverRegistry = registry,
            tokenManager = tokenManager,
            refreshCall = { error("Direct refreshCall should not run when sharedRefresh is present") },
            sharedRefresh = {
                tokenManager.advanceIdentity(newServerId = "srv-2", newServerUrl = "https://other.example.invalid")
                tokenManager.saveTokens(accessToken = "other-server-token", refreshToken = "refresh-other", expiresIn = 3600)
            },
        )

        assertNull(sessionProvider.refreshAccessToken("expired-token"))
    }
}

private class ScopedTestTokenManager(
    private var serverId: String,
    private var scopedServerUrl: String,
    private val delegate: TokenManagerImpl = TokenManagerImpl(),
) : TokenManager by delegate {
    private var generation: Long = 1L
    private var epoch: Long = 1L

    fun advanceIdentity(newServerId: String, newServerUrl: String) {
        serverId = newServerId
        scopedServerUrl = newServerUrl
        generation += 1L
        epoch += 1L
    }

    override suspend fun getCurrentServerId(): String = serverId

    override suspend fun snapshotCurrentScope(): AuthScopeSnapshot = AuthScopeSnapshot(
        serverId = serverId,
        profileId = "prof-1",
        serverUrl = scopedServerUrl,
        profileToken = null,
        identityGeneration = generation,
        isIdentityGenerationStamped = true,
        credentialEpoch = epoch,
        accountId = "acc-1",
    )

    override suspend fun getAccessTokenForScope(scope: AuthScopeSnapshot): String? =
        if (scope.isSameIdentityAs(snapshotCurrentScope())) delegate.getAccessToken() else null

    override suspend fun getRefreshTokenForScope(scope: AuthScopeSnapshot): String? =
        if (scope.isSameIdentityAs(snapshotCurrentScope())) delegate.getRefreshToken() else null

    override suspend fun saveTokensForScope(
        scope: AuthScopeSnapshot,
        accessToken: String,
        refreshToken: String,
        expiresIn: Long,
    ) {
        if (scope.isSameIdentityAs(snapshotCurrentScope())) {
            delegate.saveTokens(accessToken, refreshToken, expiresIn)
        }
    }
}

private class SessionTestServerRegistry(initialUrl: String) : ServerRegistry {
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
