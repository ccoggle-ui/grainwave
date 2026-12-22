// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import org.junit.Assert.assertEquals
import org.junit.Test

/** Tune order on a gateway that ranks the channels itself and on one that does not. */
class SportsPlaybackHelperTest {
    private val holder = LiveTvAvailabilityHolder()
    private val playback = SportsPlaybackHelper(availabilityHolder = holder)

    private val channels = listOf(
        channel(idx = 2, id = "boxd:30", source = SportsContract.CHANNEL_SOURCE_TEAMARR),
        channel(idx = 1, id = "boxd:20", source = SportsContract.CHANNEL_SOURCE_LINEAR),
        channel(idx = 0, id = "boxd:10", source = SportsContract.CHANNEL_SOURCE_TEAM),
    )

    @Test
    fun `the gateway's rank is the tune order when it ranks team channels`() {
        advertise(GatewayFeatureNames.SPORTS, GatewayFeatureNames.SPORTS_TEAM_CHANNELS)

        assertEquals(listOf(10, 20, 30), playback.tuneOrder(channels).map { it.streamId })
    }

    @Test
    fun `an older gateway keeps Teamarr first, then idx`() {
        advertise(GatewayFeatureNames.SPORTS)

        assertEquals(listOf(30, 10, 20), playback.tuneOrder(channels).map { it.streamId })
    }

    private fun advertise(vararg features: String) {
        holder.update(
            LiveTvAvailability.Enabled(
                gatewayBaseUrl = "http://192.0.2.10:8996",
                info = GatewayInfoDto(version = "1.0.0", features = features.toList()),
                me = MeDto(enabled = true, backendId = "boxd", streamLimit = 4),
            ),
        )
    }

    private fun channel(
        idx: Int,
        id: String,
        source: String,
    ): DetailChannelDto =
        DetailChannelDto(idx = idx, id = id, num = "$idx", name = id, source = source, title = "Game")
}
