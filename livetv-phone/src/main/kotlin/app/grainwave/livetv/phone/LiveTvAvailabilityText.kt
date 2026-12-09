// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import org.koin.compose.koinInject

/** The live availability state, observed from the Koin-held discovery holder. */
@Composable
internal fun rememberLiveTvAvailability(): LiveTvAvailability {
    val holder: LiveTvAvailabilityHolder = koinInject()
    val availability: LiveTvAvailability by holder.availability.collectAsState()
    return availability
}

/**
 * The short state label the phone settings row shows as its value, so a viewer reads the same
 * state there as on the Live TV screen.
 */
@Composable
fun rememberLiveTvStatusLabel(): String = statusLabel(rememberLiveTvAvailability())

/** Short label for [availability]: `Enabled`, `Not enabled`, `No gateway`, `Checking…`. */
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
