// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.session

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.siloserver.silo.model.auth.RefreshRequest
import org.siloserver.silo.model.auth.RefreshResponse
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.api.AuthApi

/**
 * Bridge to the active Silo server URL, bearer token, and single-flight token refresh.
 */
interface SiloSessionProvider {
    /** Emits the normalized active Silo server base URL, or null when no server is selected. */
    val activeServerUrl: Flow<String?>

    /** Emits whenever the active server or account session changes so discovery can re-probe. */
    val sessionSignals: Flow<String?>

    /** Returns the normalized active Silo server base URL, or null when none is selected. */
    fun currentServerUrl(): String?

    /**
     * True when the active session is definitively signed out (no server selected, or the active
     * account is marked as needing sign-in).
     */
    fun isSignedOut(): Boolean = currentServerUrl() == null

    /** Returns the active Silo access token without persisting or logging it. */
    suspend fun currentAccessToken(): String?

    /**
     * Refreshes the Silo access token once when [failedToken] is rejected with 401.
     *
     * Returns the new access token if refresh succeeded or a concurrent caller already rotated it;
     * returns null when refresh failed or no session is available.
     */
    suspend fun refreshAccessToken(failedToken: String?): String?
}

/**
 * Default [SiloSessionProvider] backed by Silo's [ServerRegistry], [TokenManager], and [AuthApi].
 *
 * When a scoped session is active and [sharedRefresh] is provided (the default [AuthApi]
 * constructor), token refresh routes through [AuthApi.refreshAccountSession] so Live TV shares
 * upstream [org.siloserver.silo.network.SiloAuthPlugin]'s refresh mutex. Concurrent 401s on Silo
 * API calls and Live TV gateway calls therefore collapse into a single refresh instead of racing
 * and spending a rotated refresh token.
 */
class SiloAuthSessionProvider(
    private val serverRegistry: ServerRegistry,
    private val tokenManager: TokenManager,
    private val refreshCall: suspend (RefreshRequest) -> ApiResult<RefreshResponse>,
    private val sharedRefresh: (suspend (AuthScopeSnapshot) -> Unit)? = null,
) : SiloSessionProvider {

    constructor(
        serverRegistry: ServerRegistry,
        tokenManager: TokenManager,
        authApi: AuthApi,
    ) : this(
        serverRegistry = serverRegistry,
        tokenManager = tokenManager,
        refreshCall = { request -> authApi.refresh(request) },
        sharedRefresh = { scope -> authApi.refreshAccountSession(scope) },
    )

    private val refreshMutex = Mutex()

    override val activeServerUrl: Flow<String?> = serverRegistry.activeEntry
        .map { normalizeServerUrl(it?.url) }
        .distinctUntilChanged()

    override val sessionSignals: Flow<String?> = combine(
        serverRegistry.activeEntry,
        serverRegistry.activeAccount,
    ) { entry, account ->
        val url = normalizeServerUrl(entry?.url) ?: return@combine null
        "${entry?.id.orEmpty()}|$url|${account?.localAccountId.orEmpty()}|${account?.needsSignIn == true}"
    }.distinctUntilChanged()

    override fun currentServerUrl(): String? = normalizeServerUrl(serverRegistry.activeEntry.value?.url)

    override fun isSignedOut(): Boolean =
        currentServerUrl() == null || serverRegistry.activeAccount.value?.needsSignIn == true

    override suspend fun currentAccessToken(): String? = tokenManager.getAccessToken()

    override suspend fun refreshAccessToken(failedToken: String?): String? = refreshMutex.withLock {
        val currentToken = tokenManager.getAccessToken()
        if (!currentToken.isNullOrBlank() && currentToken != failedToken) {
            return@withLock currentToken
        }

        val scope = tokenManager.snapshotCurrentScope()
        if (scope != null && sharedRefresh != null) {
            val scopedToken = tokenManager.getAccessTokenForScope(scope)
            if (!scopedToken.isNullOrBlank() && scopedToken != failedToken) {
                return@withLock scopedToken
            }
            if (tokenManager.getRefreshTokenForScope(scope).isNullOrBlank()) {
                return@withLock null
            }

            // Coordinate with SiloAuthPlugin's single-flight refresh mutex via AuthApi so
            // concurrent Silo and Live TV 401s perform only one /api/v2/auth/refresh exchange.
            sharedRefresh(scope)

            if (!scope.isSameIdentityAs(tokenManager.snapshotCurrentScope()) ||
                tokenManager.getRefreshTokenForScope(scope).isNullOrBlank()
            ) {
                return@withLock null
            }
            return@withLock tokenManager.getAccessTokenForScope(scope)
                ?.takeIf { it.isNotBlank() && it != failedToken }
        }

        val serverIdBefore = tokenManager.getCurrentServerId()
        val refreshToken = if (scope != null) {
            tokenManager.getRefreshTokenForScope(scope)
        } else {
            tokenManager.getRefreshToken()
        }
        if (refreshToken.isNullOrBlank()) {
            return@withLock null
        }

        when (val result = refreshCall(RefreshRequest(refreshToken))) {
            is ApiResult.Success -> {
                if (scope != null) {
                    if (!scope.isSameIdentityAs(tokenManager.snapshotCurrentScope()) ||
                        tokenManager.getRefreshTokenForScope(scope).isNullOrBlank()
                    ) {
                        return@withLock null
                    }
                    tokenManager.saveTokensForScope(
                        scope = scope,
                        accessToken = result.data.accessToken,
                        refreshToken = result.data.refreshToken,
                        expiresIn = result.data.expiresIn,
                    )
                    tokenManager.getAccessTokenForScope(scope)
                } else {
                    if (tokenManager.getCurrentServerId() != serverIdBefore ||
                        tokenManager.getRefreshToken().isNullOrBlank()
                    ) {
                        return@withLock null
                    }
                    tokenManager.saveTokens(
                        accessToken = result.data.accessToken,
                        refreshToken = result.data.refreshToken,
                        expiresIn = result.data.expiresIn,
                    )
                    tokenManager.getAccessToken()
                }
            }

            is ApiResult.Error -> {
                if (result.code in AUTH_REJECTION_CODES) {
                    if (scope != null) {
                        if (scope.credentialGenerationId == null &&
                            scope.isSameIdentityAs(tokenManager.snapshotCurrentScope())
                        ) {
                            tokenManager.invalidateSessionForScope(scope)
                        }
                    } else if (tokenManager.getCurrentServerId() == serverIdBefore) {
                        tokenManager.invalidateSession()
                    }
                }
                null
            }

            is ApiResult.NetworkError -> null
        }
    }

    private companion object {
        val AUTH_REJECTION_CODES = setOf(400, 401, 403)

        fun normalizeServerUrl(raw: String?): String? =
            raw?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    }
}
