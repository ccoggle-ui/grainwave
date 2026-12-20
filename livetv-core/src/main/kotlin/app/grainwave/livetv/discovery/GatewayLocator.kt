// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.session.SiloSessionProvider
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Discovers the active Live TV gateway URL (manual override, `{siloBase}/livetv`, or a reachable
 * `/info.lanBaseUrl`), persists it in `livetv_prefs`, and publishes [LiveTvAvailability].
 *
 * Discovery state is keyed to the active Silo server/account and cleared on switch or sign-out so
 * credentials for one server are never sent to a gateway discovered for another. Once
 * [LiveTvAvailability.Enabled] is established for the active session and gateway configuration,
 * transient revalidation failures (timeouts, network blips, `NotModified`, momentary missing
 * token, or transient server errors) keep the current `Enabled` state instead of unmounting live
 * playback; only a definitive answer (`NotEnabled`, sign-out, server/account switch, or manual
 * override change) drops it.
 */
@OptIn(FlowPreview::class)
class GatewayLocator(
    private val api: LiveTvApi,
    private val sessionProvider: SiloSessionProvider,
    private val preferences: LiveTvPreferences,
    private val networkMonitor: NetworkChangeMonitor,
    private val availabilityHolder: LiveTvAvailabilityHolder,
    private val scope: CoroutineScope,
    private val lanHealthTimeoutMs: Long = LiveTvApi.DEFAULT_HEALTH_TIMEOUT_MS,
    autoObserve: Boolean = true,
    private val networkChangeDebounceMs: Long = DEFAULT_NETWORK_CHANGE_DEBOUNCE_MS,
) {
    private val refreshMutex = Mutex()
    private val stateLock = Any()

    private var observedSessionKey: Any? = UNINITIALIZED_SESSION
    private var sessionGeneration: Long = 0L

    private var lastRefreshedSessionKey: Any? = UNINITIALIZED_SESSION
    private var lastManualOverrideUrl: String? = null
    private val discoveredGatewayBySession = mutableMapOf<String, String>()

    /** Current Live TV availability state. */
    val availability: StateFlow<LiveTvAvailability> = availabilityHolder.availability

    init {
        if (autoObserve) {
            scope.launch {
                sessionProvider.sessionSignals.collect { signal ->
                    handleSessionSignal(signal)
                    refresh()
                }
            }
            scope.launch {
                preferences.state
                    .map { it.manualOverrideUrl to it.preferLan }
                    .distinctUntilChanged()
                    .collect {
                        refresh()
                    }
            }
            scope.launch {
                networkMonitor.networkChanges
                    .debounce(networkChangeDebounceMs)
                    .conflate()
                    .collect {
                        refresh()
                    }
            }
        }
    }

    /** Re-evaluates gateway reachability and caller enablement immediately. */
    suspend fun refresh(): LiveTvAvailability = refreshMutex.withLock {
        val generationAtStart = currentSessionGeneration()
        val sessionKey = currentSessionKey()
        val sessionChanged = lastRefreshedSessionKey !== UNINITIALIZED_SESSION &&
            lastRefreshedSessionKey != sessionKey
        if (sessionChanged) {
            clearDiscoveryStateLocked(sessionKey)
        }
        lastRefreshedSessionKey = sessionKey

        val prefs = preferences.state.first()
        val manualUrl = normalizeOptionalUrl(prefs.manualOverrideUrl)
        val siloBase = sessionProvider.currentServerUrl()

        if (sessionKey == null || sessionProvider.isSignedOut()) {
            clearDiscoveryStateLocked(sessionKey)
            lastManualOverrideUrl = manualUrl
            return@withLock LiveTvAvailability.Unknown
        }

        val manualOverrideChanged = manualUrl != lastManualOverrideUrl
        lastManualOverrideUrl = manualUrl

        val priorEnabled = (availabilityHolder.availability.value as? LiveTvAvailability.Enabled)
            ?.takeIf {
                !sessionChanged &&
                    !manualOverrideChanged &&
                    availabilityHolder.currentSessionKey() == sessionKey
            }

        val primaryBase = when {
            manualUrl != null -> normalizeGatewayBase(manualUrl)
            siloBase != null -> "$siloBase/livetv"
            else -> {
                clearDiscoveryStateLocked(sessionKey)
                return@withLock LiveTvAvailability.Unknown
            }
        }

        val resolved = resolveReachableGateway(
            primaryBase = primaryBase,
            isManualOverride = manualUrl != null,
            preferLan = prefs.preferLan,
            persistedUrl = discoveredGatewayBySession[sessionKey],
        )
        if (!isSessionStillActive(sessionKey, generationAtStart)) {
            return@withLock availabilityHolder.availability.value
        }

        if (resolved == null) {
            if (priorEnabled != null) {
                return@withLock priorEnabled
            }
            availabilityHolder.update(LiveTvAvailability.NoGateway, sessionKey = sessionKey)
            return@withLock LiveTvAvailability.NoGateway
        }

        val (activeBase, info) = resolved
        if (manualUrl == null) {
            discoveredGatewayBySession[sessionKey] = activeBase
        }
        preferences.setDiscoveredGatewayUrl(activeBase)

        if (sessionProvider.currentAccessToken().isNullOrBlank()) {
            if (!isSessionStillActive(sessionKey, generationAtStart)) {
                return@withLock availabilityHolder.availability.value
            }
            if (priorEnabled != null) {
                return@withLock priorEnabled
            }
            availabilityHolder.update(
                LiveTvAvailability.Unknown,
                discoveredUrl = activeBase,
                sessionKey = sessionKey,
            )
            return@withLock LiveTvAvailability.Unknown
        }

        val meResult = api.me(gatewayBaseUrl = activeBase)
        if (!isSessionStillActive(sessionKey, generationAtStart)) {
            return@withLock availabilityHolder.availability.value
        }

        val next = when (meResult) {
            is GatewayResult.Success -> {
                if (meResult.data.enabled) {
                    LiveTvAvailability.Enabled(
                        gatewayBaseUrl = activeBase,
                        info = info,
                        me = meResult.data,
                    )
                } else {
                    LiveTvAvailability.NotEnabled
                }
            }

            is GatewayResult.Problem -> {
                when {
                    meResult.status == 403 && meResult.code in NOT_ENABLED_PROBLEM_CODES ->
                        LiveTvAvailability.NotEnabled

                    else -> priorEnabled ?: LiveTvAvailability.Unknown
                }
            }

            is GatewayResult.NetworkError -> priorEnabled ?: LiveTvAvailability.NoGateway
            GatewayResult.NotModified -> priorEnabled ?: LiveTvAvailability.Unknown
        }

        availabilityHolder.update(next, discoveredUrl = activeBase, sessionKey = sessionKey)
        next
    }

    private fun handleSessionSignal(signal: String?) {
        val switched = synchronized(stateLock) {
            val previous = observedSessionKey
            observedSessionKey = signal
            if (previous !== UNINITIALIZED_SESSION && previous != signal) {
                sessionGeneration += 1L
                true
            } else {
                false
            }
        }
        if (switched) {
            // Drop stale gateway state immediately without waiting on an in-flight probe so no
            // request for the new server/account can reuse the previous server's gateway URL.
            availabilityHolder.clear(newSessionKey = signal)
        }
    }

    private fun currentSessionGeneration(): Long = synchronized(stateLock) { sessionGeneration }

    private suspend fun currentSessionKey(): String? =
        sessionProvider.sessionSignals.first()?.takeIf { it.isNotBlank() }
            ?: sessionProvider.currentServerUrl()

    private suspend fun isSessionStillActive(sessionKey: String?, generationAtStart: Long): Boolean =
        currentSessionGeneration() == generationAtStart && currentSessionKey() == sessionKey

    private suspend fun clearDiscoveryStateLocked(newSessionKey: String?) {
        discoveredGatewayBySession.clear()
        availabilityHolder.clear(newSessionKey = newSessionKey)
        preferences.setDiscoveredGatewayUrl(null)
    }

    private suspend fun resolveReachableGateway(
        primaryBase: String,
        isManualOverride: Boolean,
        preferLan: Boolean,
        persistedUrl: String?,
    ): Pair<String, GatewayInfoDto>? {
        val primaryInfo = (api.info(primaryBase) as? GatewayResult.Success)?.data
        if (primaryInfo != null) {
            if (!isManualOverride && preferLan) {
                val lanCandidate = normalizeOptionalUrl(primaryInfo.lanBaseUrl)
                    ?.let(::normalizeGatewayBase)
                if (lanCandidate != null && lanCandidate != primaryBase && isHealthyOnLan(lanCandidate)) {
                    return lanCandidate to primaryInfo
                }
            }
            return primaryBase to primaryInfo
        }

        if (!isManualOverride && preferLan && !persistedUrl.isNullOrBlank()) {
            val persistedBase = normalizeGatewayBase(persistedUrl)
            if (persistedBase != primaryBase && isHealthyOnLan(persistedBase)) {
                val persistedInfo = (api.info(persistedBase) as? GatewayResult.Success)?.data
                if (persistedInfo != null) {
                    return persistedBase to persistedInfo
                }
            }
        }

        return null
    }

    private suspend fun isHealthyOnLan(lanGatewayBase: String): Boolean {
        val result = api.healthz(lanGatewayBase, timeoutMs = lanHealthTimeoutMs)
        return result is GatewayResult.Success && result.data.status.equals("ok", ignoreCase = true)
    }

    companion object {
        const val DEFAULT_NETWORK_CHANGE_DEBOUNCE_MS: Long = 500L

        private val UNINITIALIZED_SESSION = Any()

        private val NOT_ENABLED_PROBLEM_CODES = setOf(
            GatewayProblemCodes.LIVETV_NOT_ENABLED,
            GatewayProblemCodes.IMPERSONATION_NOT_ALLOWED,
            GatewayProblemCodes.PERMISSION_DENIED,
        )

        private fun normalizeOptionalUrl(raw: String?): String? =
            raw?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }

        internal fun normalizeGatewayBase(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            val path = runCatching { Url(trimmed).encodedPath }.getOrNull().orEmpty()
            return if (path.isEmpty() || path == "/") "$trimmed/livetv" else trimmed
        }
    }
}
