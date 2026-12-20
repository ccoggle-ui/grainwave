// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.cast

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.StreamIssuanceDto
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.common.cast.SiloCastTarget
import org.siloserver.silo.common.cast.SiloCastTransport

class LiveCastPolicyTest {

    @Test
    fun liveCastUrlKindDistinguishesHlsPlaylistFromProgressiveTs() {
        assertEquals(
            LiveCastUrlKind.Hls,
            liveCastUrlKind("https://gw.example.invalid/livetv/hls/abc123/index.m3u8"),
        )
        assertEquals(
            LiveCastUrlKind.Hls,
            liveCastUrlKind("https://gw.example.invalid/livetv/hls/abc123/index.m3u8?token=xyz#live"),
        )
        assertEquals(
            LiveCastUrlKind.Hls,
            liveCastUrlKind("https://gw.example.invalid/livetv/hls/abc123/INDEX.M3U8"),
        )
        assertEquals(
            LiveCastUrlKind.Progressive,
            liveCastUrlKind("https://gw.example.invalid/livetv/stream/tok123.ts"),
        )
        assertEquals(
            LiveCastUrlKind.Progressive,
            liveCastUrlKind("https://gw.example.invalid/livetv/stream/tok123.ts?sig=1"),
        )
        assertEquals(
            LiveCastUrlKind.Progressive,
            liveCastUrlKind("https://gw.example.invalid/livetv/stream/no-extension"),
        )
        assertEquals(
            LiveCastUrlKind.Progressive,
            liveCastUrlKind(""),
        )
    }

    @Test
    fun classifyLiveStreamResultHandlesHlsProgressiveAndErrors() {
        val hlsUrl = "https://gw.example.invalid/livetv/hls/abc/index.m3u8"
        assertEquals(
            LiveCastStreamOutcome.Ready(hlsUrl),
            classifyLiveStreamResult(
                GatewayResult.Success(StreamIssuanceDto(url = hlsUrl, expiresAt = "2026-12-13T12:00:00Z")),
            ),
        )
        assertEquals(
            LiveCastStreamOutcome.GatewayUnsupported,
            classifyLiveStreamResult(
                GatewayResult.Success(
                    StreamIssuanceDto(
                        url = "https://gw.example.invalid/livetv/stream/tok.ts",
                        expiresAt = "2026-12-13T12:00:00Z",
                    ),
                ),
            ),
        )
        assertEquals(
            LiveCastStreamOutcome.Failed,
            classifyLiveStreamResult(
                GatewayResult.Success(StreamIssuanceDto(url = "   ", expiresAt = "2026-12-13T12:00:00Z")),
            ),
        )
        assertEquals(
            LiveCastStreamOutcome.StreamLimit(LiveCastStreamLimitKind.Group, "group_limit_reached"),
            classifyLiveStreamResult(GatewayResult.Problem(status = 429, code = "group_limit_reached")),
        )
        assertEquals(
            LiveCastStreamOutcome.StreamLimit(LiveCastStreamLimitKind.User, "user_limit_reached"),
            classifyLiveStreamResult(GatewayResult.Problem(status = 429, code = "user_limit_reached")),
        )
        assertEquals(
            LiveCastStreamOutcome.StreamLimit(LiveCastStreamLimitKind.Global, "global_limit_reached"),
            classifyLiveStreamResult(GatewayResult.Problem(status = 429, code = "global_limit_reached")),
        )
        assertEquals(
            LiveCastStreamOutcome.StreamLimit(LiveCastStreamLimitKind.Other, "custom_limit"),
            classifyLiveStreamResult(GatewayResult.Problem(status = 429, code = "custom_limit")),
        )
        assertEquals(
            LiveCastStreamOutcome.StreamLimit(LiveCastStreamLimitKind.Other, ""),
            classifyLiveStreamResult(GatewayResult.Problem(status = 429, code = "  ")),
        )
        assertEquals(
            LiveCastStreamOutcome.StreamLimit(LiveCastStreamLimitKind.Group, "group_limit_reached"),
            classifyLiveStreamResult(GatewayResult.Problem(status = 0, code = "group_limit_reached")),
        )
        assertEquals(
            LiveCastStreamOutcome.Failed,
            classifyLiveStreamResult(GatewayResult.Problem(status = 503, code = "upstream_unavailable")),
        )
        assertEquals(
            LiveCastStreamOutcome.Failed,
            classifyLiveStreamResult(GatewayResult.NetworkError(RuntimeException("timeout"))),
        )
        assertEquals(
            LiveCastStreamOutcome.Failed,
            classifyLiveStreamResult(GatewayResult.NotModified),
        )
        assertEquals(
            "Your account has reached its stream limit.",
            streamLimitMessageFor(LiveCastStreamLimitKind.User),
        )
        assertEquals(
            "The server has reached its stream limit. Try again later.",
            streamLimitMessageFor(LiveCastStreamLimitKind.Global),
        )
        assertEquals(
            "Your household is using all of its Live TV streams.",
            streamLimitMessageFor(LiveCastStreamLimitKind.Group),
        )
        assertNull(streamLimitMessageFor(LiveCastStreamLimitKind.Other))
    }

    @Test
    fun filterLiveCastTargetsKeepsTlsPskTvsAndExcludesRokus() {
        val sameServerTv = SiloCastTarget(
            deviceId = "tv-same-id",
            name = "Living Room",
            host = "10.0.0.2",
            port = 4711,
            version = 2,
            serverId = "srv-1",
            transport = SiloCastTransport.TlsPsk,
        )
        val otherServerTv = SiloCastTarget(
            deviceId = "tv-other-server",
            name = "Guest Room",
            host = "10.0.0.4",
            port = 4711,
            version = 2,
            serverId = "srv-2",
            serverIdentity = "deploy-2",
            transport = SiloCastTransport.TlsPsk,
        )
        val plainRoku = SiloCastTarget(
            deviceId = "roku-plain",
            name = "Kitchen Roku",
            host = "10.0.0.5",
            port = 4711,
            version = 2,
            serverId = "srv-1",
            serverIdentity = "deploy-1",
            transport = SiloCastTransport.Plain,
        )
        val sealedRoku = SiloCastTarget(
            deviceId = "roku-sealed",
            name = "Den Roku",
            host = "10.0.0.6",
            port = 4711,
            version = 2,
            serverId = "srv-1",
            serverIdentity = "deploy-1",
            transport = SiloCastTransport.Sealed,
        )
        val noServerTv = SiloCastTarget(
            deviceId = "tv-no-server",
            name = "Unassigned TV",
            host = "10.0.0.7",
            port = 4711,
            version = 2,
            serverId = null,
            serverIdentity = null,
            transport = SiloCastTransport.TlsPsk,
        )

        val filtered = filterLiveCastTargets(
            listOf(sameServerTv, otherServerTv, plainRoku, sealedRoku, noServerTv),
        )

        assertEquals(listOf(sameServerTv, otherServerTv, noServerTv), filtered)
        assertTrue(filterLiveCastTargets(listOf(plainRoku, sealedRoku)).isEmpty())
    }

    @Test
    fun buildLiveCastMediaParamsUsesLiveStreamTypeHlsMimeAndGenericMetadata() {
        val withLogo = buildLiveCastMediaParams(
            CastLiveSpec(
                channelId = 42,
                title = "News 24",
                streamUrl = "https://gw.example.invalid/livetv/hls/42/index.m3u8",
                logoUrl = " https://gw.example.invalid/logos/42.png ",
            ),
        )
        assertEquals("https://gw.example.invalid/livetv/hls/42/index.m3u8", withLogo.streamUrl)
        assertEquals(MediaInfo.STREAM_TYPE_LIVE, withLogo.streamType)
        assertEquals("application/x-mpegURL", withLogo.contentType)
        assertEquals(MediaMetadata.MEDIA_TYPE_GENERIC, withLogo.metadataType)
        assertEquals("News 24", withLogo.title)
        assertEquals("https://gw.example.invalid/logos/42.png", withLogo.logoUrl)
        assertTrue(withLogo.autoplay)

        val blankLogo = buildLiveCastMediaParams(
            CastLiveSpec(
                channelId = 7,
                title = "Sports",
                streamUrl = "https://gw.example.invalid/livetv/hls/7/index.m3u8",
                logoUrl = "   ",
            ),
        )
        assertNull(blankLogo.logoUrl)
    }
}
