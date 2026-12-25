// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.MeDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Current Live TV availability state observed by navigation and settings UI. */
sealed interface LiveTvAvailability {
    /** Discovery has not completed or no Silo session is available yet. */
    data object Unknown : LiveTvAvailability

    /** No reachable Live TV gateway was found for the active server or override. */
    data object NoGateway : LiveTvAvailability

    /** A gateway answered, but the active Silo user is not enabled for Live TV. */
    data object NotEnabled : LiveTvAvailability

    /** Live TV is enabled and ready on [gatewayBaseUrl]. */
    data class Enabled(
        val gatewayBaseUrl: String,
        val info: GatewayInfoDto,
        val me: MeDto,
    ) : LiveTvAvailability
}

/** True when Live TV is enabled and ready for playback and guide queries. */
val LiveTvAvailability.isEnabled: Boolean
    get() = this is LiveTvAvailability.Enabled

/**
 * Thread-safe holder for [LiveTvAvailability] and the active gateway base URL.
 */
class LiveTvAvailabilityHolder {
    private val lock = Any()
    private val _availability = MutableStateFlow<LiveTvAvailability>(LiveTvAvailability.Unknown)

    /** Live stream of gateway discovery and enablement states. */
    val availability: StateFlow<LiveTvAvailability> = _availability.asStateFlow()

    private val _features = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Feature names advertised by the active Live TV gateway (`/info` and `/me`).
     * Empty when availability is unknown, unavailable, or cleared (including local-only M3U use).
     */
    val features: StateFlow<Set<String>> = _features.asStateFlow()

    private val _livePauseSeconds = MutableStateFlow<Int?>(null)

    /**
     * Maximum live-pause buffer in seconds advertised by the active gateway (`/me` or `/info`),
     * or null when live pause is off or no gateway is active.
     */
    val livePauseSeconds: StateFlow<Int?> = _livePauseSeconds.asStateFlow()

    @Volatile
    private var activeBaseUrl: String? = null

    @Volatile
    private var activeSessionKey: String? = null

    /** True when the active Live TV gateway advertises [feature]. */
    fun hasFeature(feature: String): Boolean = feature in _features.value

    /** Returns the currently active gateway base URL, or null if none is known. */
    fun currentGatewayBaseUrl(): String? = synchronized(lock) {
        (_availability.value as? LiveTvAvailability.Enabled)?.gatewayBaseUrl ?: activeBaseUrl
    }

    /** Returns the Silo session key that owns the current discovery state, or null if cleared. */
    fun currentSessionKey(): String? = synchronized(lock) { activeSessionKey }

    /** Publishes a new availability state and updates the active gateway URL when enabled. */
    fun update(state: LiveTvAvailability, discoveredUrl: String? = null) {
        synchronized(lock) {
            updateLocked(state, discoveredUrl, activeSessionKey)
        }
    }

    /** Publishes a new availability state owned by [sessionKey]. */
    fun update(state: LiveTvAvailability, discoveredUrl: String? = null, sessionKey: String?) {
        synchronized(lock) {
            updateLocked(state, discoveredUrl, sessionKey)
        }
    }

    private fun updateLocked(
        state: LiveTvAvailability,
        discoveredUrl: String?,
        sessionKey: String?,
    ) {
        activeSessionKey = sessionKey
        activeBaseUrl = when (state) {
            is LiveTvAvailability.Enabled -> state.gatewayBaseUrl
            LiveTvAvailability.NoGateway -> null
            LiveTvAvailability.NotEnabled, LiveTvAvailability.Unknown -> discoveredUrl ?: activeBaseUrl
        }
        _availability.value = state
        _features.value = featuresFor(state)
        _livePauseSeconds.value = livePauseSecondsFor(state)
    }

    /**
     * Clears discovery state back to [LiveTvAvailability.Unknown] and drops the active gateway
     * URL and feature set when switching Silo servers/accounts or signing out.
     */
    fun clear(newSessionKey: String? = null) {
        synchronized(lock) {
            activeSessionKey = newSessionKey
            activeBaseUrl = null
            _availability.value = LiveTvAvailability.Unknown
            _features.value = emptySet()
            _livePauseSeconds.value = null
        }
    }

    /** Transitions availability immediately to [LiveTvAvailability.NotEnabled]. */
    fun markNotEnabled() {
        synchronized(lock) {
            _availability.value = LiveTvAvailability.NotEnabled
            _features.value = emptySet()
            _livePauseSeconds.value = null
        }
    }

    private fun featuresFor(state: LiveTvAvailability): Set<String> = when (state) {
        is LiveTvAvailability.Enabled -> (state.info.features + state.me.features).toSet()
        LiveTvAvailability.Unknown,
        LiveTvAvailability.NoGateway,
        LiveTvAvailability.NotEnabled,
        -> emptySet()
    }

    private fun livePauseSecondsFor(state: LiveTvAvailability): Int? = when (state) {
        is LiveTvAvailability.Enabled ->
            (state.me.livePauseSeconds ?: state.info.livePauseSeconds)?.takeIf { it > 0 }
        LiveTvAvailability.Unknown,
        LiveTvAvailability.NoGateway,
        LiveTvAvailability.NotEnabled,
        -> null
    }
}
