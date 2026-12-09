// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.session.SiloSessionProvider
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Discovers the active Live TV gateway URL (manual override, `{siloBase}/livetv`, or a reachable
 * `/info.lanBaseUrl`), persists it in `livetv_prefs`, and publishes [LiveTvAvailability].
 */
class GatewayLocator(
    private val api: LiveTvApi,
    private val sessionProvider: SiloSessionProvider,
    private val preferences: LiveTvPreferences,
    private val networkMonitor: NetworkChangeMonitor,
    private val availabilityHolder: LiveTvAvailabilityHolder,
    private val scope: CoroutineScope,
    private val lanHealthTimeoutMs: Long = LiveTvApi.DEFAULT_HEALTH_TIMEOUT_MS,
    autoObserve: Boolean = true,
) {
    private val refreshMutex = Mutex()

    /** Current Live TV availability state. */
    val availability: StateFlow<LiveTvAvailability> = availabilityHolder.availability

    init {
        if (autoObserve) {
            scope.launch {
                sessionProvider.sessionSignals.collect {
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
                networkMonitor.networkChanges.collect {
                    refresh()
                }
            }
        }
    }

    /** Re-evaluates gateway reachability and caller enablement immediately. */
    suspend fun refresh(): LiveTvAvailability = refreshMutex.withLock {
        val prefs = preferences.state.first()
        val manualUrl = prefs.manualOverrideUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        val siloBase = sessionProvider.currentServerUrl()

        val primaryBase = when {
            manualUrl != null -> normalizeGatewayBase(manualUrl)
            siloBase != null -> "$siloBase/livetv"
            else -> {
                availabilityHolder.update(LiveTvAvailability.Unknown)
                return@withLock LiveTvAvailability.Unknown
            }
        }

        val resolved = resolveReachableGateway(
            primaryBase = primaryBase,
            isManualOverride = manualUrl != null,
            preferLan = prefs.preferLan,
            persistedUrl = prefs.discoveredGatewayUrl,
        )
        if (resolved == null) {
            availabilityHolder.update(LiveTvAvailability.NoGateway)
            return@withLock LiveTvAvailability.NoGateway
        }

        val (activeBase, info) = resolved
        preferences.setDiscoveredGatewayUrl(activeBase)

        if (sessionProvider.currentAccessToken().isNullOrBlank()) {
            availabilityHolder.update(LiveTvAvailability.Unknown, discoveredUrl = activeBase)
            return@withLock LiveTvAvailability.Unknown
        }

        val next = when (val meResult = api.me(gatewayBaseUrl = activeBase)) {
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

                    else -> LiveTvAvailability.Unknown
                }
            }

            is GatewayResult.NetworkError -> LiveTvAvailability.NoGateway
            GatewayResult.NotModified -> LiveTvAvailability.Unknown
        }

        availabilityHolder.update(next, discoveredUrl = activeBase)
        next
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
                val lanCandidate = primaryInfo.lanBaseUrl
                    ?.trim()
                    ?.trimEnd('/')
                    ?.takeIf { it.isNotEmpty() }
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
        private val NOT_ENABLED_PROBLEM_CODES = setOf(
            GatewayProblemCodes.LIVETV_NOT_ENABLED,
            GatewayProblemCodes.IMPERSONATION_NOT_ALLOWED,
            GatewayProblemCodes.PERMISSION_DENIED,
        )

        internal fun normalizeGatewayBase(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            val path = runCatching { Url(trimmed).encodedPath }.getOrNull().orEmpty()
            return if (path.isEmpty() || path == "/") "$trimmed/livetv" else trimmed
        }
    }
}
