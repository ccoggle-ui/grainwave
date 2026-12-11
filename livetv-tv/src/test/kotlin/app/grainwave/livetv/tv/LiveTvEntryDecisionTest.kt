// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTvEntryDecisionTest {

    private val enabled = LiveTvAvailability.Enabled(
        gatewayBaseUrl = "https://gateway.example.invalid",
        info = GatewayInfoDto(version = "test"),
        me = MeDto(enabled = true, backendId = "test", streamLimit = 1),
    )

    @Test
    fun noSessionStaysUnavailableEvenWithEnabledGatewayAndLocalSource() {
        assertEquals(
            LiveTvEntry.Unavailable,
            liveTvEntryDecision(hasSession = false, availability = enabled, hasEnabledLocalSource = true),
        )
    }

    @Test
    fun sessionWithEnabledGatewayOpensGatewayGuide() {
        assertEquals(
            LiveTvEntry.GatewayGuide,
            liveTvEntryDecision(hasSession = true, availability = enabled, hasEnabledLocalSource = false),
        )
    }

    @Test
    fun sessionWithNoGatewayAndLocalSourceOpensLocalGuide() {
        assertEquals(
            LiveTvEntry.LocalGuide,
            liveTvEntryDecision(
                hasSession = true,
                availability = LiveTvAvailability.NoGateway,
                hasEnabledLocalSource = true,
            ),
        )
    }

    @Test
    fun sessionWithNotEnabledAndLocalSourceOpensLocalGuide() {
        assertEquals(
            LiveTvEntry.LocalGuide,
            liveTvEntryDecision(
                hasSession = true,
                availability = LiveTvAvailability.NotEnabled,
                hasEnabledLocalSource = true,
            ),
        )
    }

    @Test
    fun sessionWithUnknownAvailabilityAndLocalSourceOpensLocalGuide() {
        assertEquals(
            LiveTvEntry.LocalGuide,
            liveTvEntryDecision(
                hasSession = true,
                availability = LiveTvAvailability.Unknown,
                hasEnabledLocalSource = true,
            ),
        )
    }

    @Test
    fun sessionWithNoGatewayAndNoLocalSourceStaysUnavailable() {
        assertEquals(
            LiveTvEntry.Unavailable,
            liveTvEntryDecision(
                hasSession = true,
                availability = LiveTvAvailability.NoGateway,
                hasEnabledLocalSource = false,
            ),
        )
    }
}
