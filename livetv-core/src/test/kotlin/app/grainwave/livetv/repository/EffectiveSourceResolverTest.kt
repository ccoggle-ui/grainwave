// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The pure fallback rule: a stored `"gateway"` id routes to the first enabled local source only
 * while the gateway is unavailable (`NoGateway`/`NotEnabled`) and such a source exists; every
 * other combination keeps the stored id. The stored id is an input only — nothing here persists.
 */
class EffectiveSourceResolverTest {

    private val enabled =
        LiveTvAvailability.Enabled(
            gatewayBaseUrl = "https://gateway.example.invalid",
            info = GatewayInfoDto(version = "test"),
            me = MeDto(enabled = true, backendId = "test", streamLimit = 1),
        )

    @Test
    fun `gateway with NoGateway and an enabled local source falls back to that source`() {
        assertEquals(
            "src-a",
            EffectiveSourceResolver.effectiveId(
                stored = "gateway",
                availability = LiveTvAvailability.NoGateway,
                hasLocal = true,
                firstLocalId = "src-a",
            ),
        )
    }

    @Test
    fun `gateway with NotEnabled and an enabled local source falls back to that source`() {
        assertEquals(
            "src-a",
            EffectiveSourceResolver.effectiveId(
                stored = "gateway",
                availability = LiveTvAvailability.NotEnabled,
                hasLocal = true,
                firstLocalId = "src-a",
            ),
        )
    }

    @Test
    fun `gateway with Enabled stays on the gateway`() {
        assertEquals(
            "gateway",
            EffectiveSourceResolver.effectiveId(
                stored = "gateway",
                availability = enabled,
                hasLocal = true,
                firstLocalId = "src-a",
            ),
        )
    }

    @Test
    fun `gateway with Unknown stays on the gateway`() {
        assertEquals(
            "gateway",
            EffectiveSourceResolver.effectiveId(
                stored = "gateway",
                availability = LiveTvAvailability.Unknown,
                hasLocal = true,
                firstLocalId = "src-a",
            ),
        )
    }

    @Test
    fun `gateway with NoGateway and no enabled local source stays on the gateway`() {
        assertEquals(
            "gateway",
            EffectiveSourceResolver.effectiveId(
                stored = "gateway",
                availability = LiveTvAvailability.NoGateway,
                hasLocal = false,
                firstLocalId = null,
            ),
        )
        assertEquals(
            "a local source is claimed but none can be named, so there is nowhere to fall back to",
            "gateway",
            EffectiveSourceResolver.effectiveId(
                stored = "gateway",
                availability = LiveTvAvailability.NoGateway,
                hasLocal = true,
                firstLocalId = null,
            ),
        )
    }

    @Test
    fun `a non-gateway stored id is unchanged even when the gateway is unavailable`() {
        assertEquals(
            "src-b",
            EffectiveSourceResolver.effectiveId(
                stored = "src-b",
                availability = LiveTvAvailability.NoGateway,
                hasLocal = true,
                firstLocalId = "src-a",
            ),
        )
        assertEquals(
            "src-b",
            EffectiveSourceResolver.effectiveId(
                stored = "src-b",
                availability = LiveTvAvailability.NotEnabled,
                hasLocal = true,
                firstLocalId = "src-a",
            ),
        )
    }
}
