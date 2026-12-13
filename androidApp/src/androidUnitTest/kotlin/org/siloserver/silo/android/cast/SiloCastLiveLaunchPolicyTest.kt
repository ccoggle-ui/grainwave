package org.siloserver.silo.android.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.cast.SiloCastFeature
import org.siloserver.silo.cast.SiloCastProtocol
import org.siloserver.silo.common.cast.SiloCastTarget
import org.siloserver.silo.common.cast.SiloCastTransport

class SiloCastLiveLaunchPolicyTest {
    private fun target(transport: SiloCastTransport) = SiloCastTarget(
        deviceId = "tv-1",
        name = "Living Room",
        host = "10.0.0.2",
        port = 4711,
        version = SiloCastProtocol.version,
        transport = transport,
    )

    @Test
    fun acceptsOnlyTlsPskTargets() {
        assertTrue(SiloCastLiveLaunchPolicy.acceptsTarget(target(SiloCastTransport.TlsPsk)))
        assertFalse(SiloCastLiveLaunchPolicy.acceptsTarget(target(SiloCastTransport.Plain)))
        assertFalse(SiloCastLiveLaunchPolicy.acceptsTarget(target(SiloCastTransport.Sealed)))
    }

    @Test
    fun requiresV2AndAdvertisedLiveChannelFeature() {
        assertTrue(
            SiloCastLiveLaunchPolicy.canSendLiveLaunch(
                negotiatedVersion = SiloCastProtocol.version,
                peerFeatures = setOf(SiloCastFeature.MultiController, SiloCastFeature.LiveChannel),
            ),
        )
        assertFalse(
            SiloCastLiveLaunchPolicy.canSendLiveLaunch(
                negotiatedVersion = SiloCastProtocol.version,
                peerFeatures = setOf(SiloCastFeature.MultiController, SiloCastFeature.Presence),
            ),
        )
        assertFalse(
            SiloCastLiveLaunchPolicy.canSendLiveLaunch(
                negotiatedVersion = SiloCastProtocol.version,
                peerFeatures = emptySet(),
            ),
        )
        assertFalse(
            SiloCastLiveLaunchPolicy.canSendLiveLaunch(
                negotiatedVersion = 1,
                peerFeatures = setOf(SiloCastFeature.LiveChannel),
            ),
        )
    }

    @Test
    fun syntheticContentIdUsesStablePrefix() {
        assertEquals("livetv:42", SiloCastLiveLaunchPolicy.contentId(42))
    }
}
