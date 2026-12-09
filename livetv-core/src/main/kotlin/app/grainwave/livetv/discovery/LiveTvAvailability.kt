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
    private val _availability = MutableStateFlow<LiveTvAvailability>(LiveTvAvailability.Unknown)

    /** Live stream of gateway discovery and enablement states. */
    val availability: StateFlow<LiveTvAvailability> = _availability.asStateFlow()

    @Volatile
    private var activeBaseUrl: String? = null

    /** Returns the currently active gateway base URL, or null if none is known. */
    fun currentGatewayBaseUrl(): String? =
        (availability.value as? LiveTvAvailability.Enabled)?.gatewayBaseUrl ?: activeBaseUrl

    /** Publishes a new availability state and updates the active gateway URL when enabled. */
    fun update(state: LiveTvAvailability, discoveredUrl: String? = null) {
        activeBaseUrl = when (state) {
            is LiveTvAvailability.Enabled -> state.gatewayBaseUrl
            LiveTvAvailability.NoGateway -> null
            LiveTvAvailability.NotEnabled, LiveTvAvailability.Unknown -> discoveredUrl ?: activeBaseUrl
        }
        _availability.value = state
    }

    /** Transitions availability immediately to [LiveTvAvailability.NotEnabled]. */
    fun markNotEnabled() {
        _availability.value = LiveTvAvailability.NotEnabled
    }
}
