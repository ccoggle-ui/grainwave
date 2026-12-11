// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTvSettingsGatewayStatusTest {

    private val enabled = LiveTvAvailability.Enabled(
        gatewayBaseUrl = "https://gateway.example.invalid",
        info = GatewayInfoDto(version = "test"),
        me = MeDto(enabled = true, backendId = "test", streamLimit = 1),
    )

    @Test
    fun enabledGatewayStaysAvailableWithOrWithoutLocalSource() {
        assertEquals(
            GatewayStatusKind.Available,
            gatewayStatusKind(availability = enabled, hasEnabledLocalSource = true),
        )
        assertEquals(
            GatewayStatusKind.Available,
            gatewayStatusKind(availability = enabled, hasEnabledLocalSource = false),
        )
    }

    @Test
    fun unavailableGatewayWithEnabledLocalSourceIsNotUsed() {
        assertEquals(
            GatewayStatusKind.NotUsed,
            gatewayStatusKind(availability = LiveTvAvailability.NotEnabled, hasEnabledLocalSource = true),
        )
        assertEquals(
            GatewayStatusKind.NotUsed,
            gatewayStatusKind(availability = LiveTvAvailability.NoGateway, hasEnabledLocalSource = true),
        )
    }

    @Test
    fun unavailableGatewayWithoutLocalSourceStaysUnavailable() {
        assertEquals(
            GatewayStatusKind.Unavailable,
            gatewayStatusKind(availability = LiveTvAvailability.NotEnabled, hasEnabledLocalSource = false),
        )
        assertEquals(
            GatewayStatusKind.Unavailable,
            gatewayStatusKind(availability = LiveTvAvailability.NoGateway, hasEnabledLocalSource = false),
        )
    }

    @Test
    fun unknownAvailabilityNeverClaimsNotUsed() {
        assertEquals(
            GatewayStatusKind.Unavailable,
            gatewayStatusKind(availability = LiveTvAvailability.Unknown, hasEnabledLocalSource = true),
        )
        assertEquals(
            GatewayStatusKind.Unavailable,
            gatewayStatusKind(availability = LiveTvAvailability.Unknown, hasEnabledLocalSource = false),
        )
    }

    @Test
    fun settingsRowStatusNeverReportsNotEnabledWhenDirectSourcesWork() {
        assertEquals(
            LiveTvSettingsRowStatus.GatewayEnabled,
            liveTvSettingsRowStatus(availability = enabled, hasEnabledLocalSource = false),
        )
        assertEquals(
            LiveTvSettingsRowStatus.GatewayEnabled,
            liveTvSettingsRowStatus(availability = enabled, hasEnabledLocalSource = true),
        )
        assertEquals(
            LiveTvSettingsRowStatus.DirectSourcesActive,
            liveTvSettingsRowStatus(availability = LiveTvAvailability.NotEnabled, hasEnabledLocalSource = true),
        )
        assertEquals(
            LiveTvSettingsRowStatus.DirectSourcesActive,
            liveTvSettingsRowStatus(availability = LiveTvAvailability.NoGateway, hasEnabledLocalSource = true),
        )
        assertEquals(
            LiveTvSettingsRowStatus.DirectSourcesActive,
            liveTvSettingsRowStatus(availability = LiveTvAvailability.Unknown, hasEnabledLocalSource = true),
        )
        assertEquals(
            LiveTvSettingsRowStatus.DirectSourcesReady,
            liveTvSettingsRowStatus(availability = LiveTvAvailability.NotEnabled, hasEnabledLocalSource = false),
        )
        assertEquals(
            LiveTvSettingsRowStatus.DirectSourcesReady,
            liveTvSettingsRowStatus(availability = LiveTvAvailability.NoGateway, hasEnabledLocalSource = false),
        )
        assertEquals(
            LiveTvSettingsRowStatus.Checking,
            liveTvSettingsRowStatus(availability = LiveTvAvailability.Unknown, hasEnabledLocalSource = false),
        )
    }
}
