// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.access.LiveTvProfileAccess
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
            entry(hasSession = false, availability = enabled, hasEnabledLocalSource = true),
        )
    }

    @Test
    fun sessionWithEnabledGatewayOpensGatewayGuide() {
        assertEquals(
            LiveTvEntry.GatewayGuide,
            entry(hasSession = true, availability = enabled, hasEnabledLocalSource = false),
        )
    }

    @Test
    fun sessionWithNoGatewayAndLocalSourceOpensLocalGuide() {
        assertEquals(
            LiveTvEntry.LocalGuide,
            entry(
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
            entry(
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
            entry(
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
            entry(
                hasSession = true,
                availability = LiveTvAvailability.NoGateway,
                hasEnabledLocalSource = false,
            ),
        )
    }

    /** The tab and the reminder banner are both composed only for an entry other than Unavailable. */
    @Test
    fun profileThatIsNotAllowedBeatsEnabledGatewayAndLocalSource() {
        for (access in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
            for (availability in listOf(enabled, LiveTvAvailability.NoGateway)) {
                assertEquals(
                    "$access $availability",
                    LiveTvEntry.Unavailable,
                    entry(
                        hasSession = true,
                        availability = availability,
                        hasEnabledLocalSource = true,
                        profileAccess = access,
                    ),
                )
            }
        }
    }

    private fun entry(
        hasSession: Boolean,
        availability: LiveTvAvailability,
        hasEnabledLocalSource: Boolean,
        profileAccess: LiveTvProfileAccess = LiveTvProfileAccess.Allowed,
    ): LiveTvEntry = liveTvEntryDecision(
        profileAccess = profileAccess,
        hasSession = hasSession,
        availability = availability,
        hasEnabledLocalSource = hasEnabledLocalSource,
    )
}
