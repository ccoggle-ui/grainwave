// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.repository.EnabledLocalSourceProbe
import org.koin.compose.koinInject

/** Host Settings row summary state combining Silo Gateway availability with direct local sources. */
enum class LiveTvSettingsRowStatus {
    GatewayEnabled,
    DirectSourcesActive,
    DirectSourcesReady,
    Checking,
}

/**
 * Decides the short Live TV status shown on the host Settings row.
 *
 * Local Playlist (M3U) sources work without a Silo Gateway, so `NotEnabled` / `NoGateway` never
 * renders as "Not enabled" on the host Settings row: active local sources show "Direct sources
 * active", and otherwise "Direct sources ready" signals that direct sources can be added.
 */
fun liveTvSettingsRowStatus(
    availability: LiveTvAvailability,
    hasEnabledLocalSource: Boolean,
): LiveTvSettingsRowStatus = when {
    availability is LiveTvAvailability.Enabled -> LiveTvSettingsRowStatus.GatewayEnabled
    hasEnabledLocalSource -> LiveTvSettingsRowStatus.DirectSourcesActive
    availability == LiveTvAvailability.Unknown -> LiveTvSettingsRowStatus.Checking
    else -> LiveTvSettingsRowStatus.DirectSourcesReady
}

/** The live availability state, observed from the Koin-held discovery holder. */
@Composable
internal fun rememberLiveTvAvailability(): LiveTvAvailability {
    val holder: LiveTvAvailabilityHolder = koinInject()
    val availability: LiveTvAvailability by holder.availability.collectAsState()
    return availability
}

/** The active Live TV gateway's advertised feature names, observed from the discovery holder. */
@Composable
internal fun rememberLiveTvGatewayFeatures(): Set<String> {
    val holder: LiveTvAvailabilityHolder = koinInject()
    val features: Set<String> by holder.features.collectAsState()
    return features
}

/**
 * The short state label the phone host Settings row shows as its value.
 */
@Composable
fun rememberLiveTvStatusLabel(): String {
    val availability = rememberLiveTvAvailability()
    val probe: EnabledLocalSourceProbe = koinInject()
    val hasEnabledLocalSource by probe.hasEnabledLocalSource.collectAsState(initial = false)
    return when (liveTvSettingsRowStatus(availability, hasEnabledLocalSource)) {
        LiveTvSettingsRowStatus.GatewayEnabled -> stringResource(R.string.livetv_status_enabled)
        LiveTvSettingsRowStatus.DirectSourcesActive -> stringResource(R.string.livetv_status_direct_active)
        LiveTvSettingsRowStatus.DirectSourcesReady -> stringResource(R.string.livetv_status_direct_ready)
        LiveTvSettingsRowStatus.Checking -> stringResource(R.string.livetv_status_unknown)
    }
}

/** Short label for Silo Gateway [availability]: `Enabled`, `Gateway not enabled`, `No gateway`, `Checking…`. */
@Composable
internal fun statusLabel(availability: LiveTvAvailability): String = when (availability) {
    is LiveTvAvailability.Enabled -> stringResource(R.string.livetv_status_enabled)
    LiveTvAvailability.NotEnabled -> stringResource(R.string.livetv_status_not_enabled)
    LiveTvAvailability.NoGateway -> stringResource(R.string.livetv_status_no_gateway)
    LiveTvAvailability.Unknown -> stringResource(R.string.livetv_status_unknown)
}

/**
 * The sentence the Live TV root shows for [availability]. Not enabled names the only action a
 * viewer has: asking their server admin.
 */
@Composable
internal fun availabilityMessage(availability: LiveTvAvailability): String = when (availability) {
    is LiveTvAvailability.Enabled -> stringResource(R.string.livetv_enabled_message, availability.gatewayBaseUrl)
    LiveTvAvailability.NotEnabled -> stringResource(R.string.livetv_not_enabled_message)
    LiveTvAvailability.NoGateway -> stringResource(R.string.livetv_no_gateway_message)
    LiveTvAvailability.Unknown -> stringResource(R.string.livetv_loading)
}
