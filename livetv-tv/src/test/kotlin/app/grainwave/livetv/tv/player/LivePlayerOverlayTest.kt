// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LiveState
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePlayerOverlayTest {
    private val channel = LiveChannel(7001, "News One")

    @Test
    fun tuningPlayingAndIdleShowNoOverlay() {
        assertEquals(LivePlayerOverlay.None, livePlayerOverlay(LiveState.Idle))
        assertEquals(LivePlayerOverlay.None, livePlayerOverlay(LiveState.Tuning(channel)))
        assertEquals(LivePlayerOverlay.None, livePlayerOverlay(LiveState.Playing(channel)))
    }

    @Test
    fun retryingCarriesTheAttemptCount() {
        val overlay = livePlayerOverlay(LiveState.Retrying(channel, attempt = 2, maxAttempts = 5, delayMs = 1_000L))
        assertEquals(LivePlayerOverlay.Retrying(attempt = 2, maxAttempts = 5), overlay)
    }

    @Test
    fun streamLimitMapsEachRelayReason() {
        assertEquals(
            LivePlayerOverlay.StreamLimit(StreamLimitReason.USER_LIMIT, "user_limit_reached"),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.StreamLimit("user_limit_reached"))),
        )
        assertEquals(
            LivePlayerOverlay.StreamLimit(StreamLimitReason.GLOBAL_LIMIT, "global_limit_reached"),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.StreamLimit("global_limit_reached"))),
        )
        assertEquals(
            LivePlayerOverlay.StreamLimit(StreamLimitReason.GROUP_LIMIT, "group_limit_reached"),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.StreamLimit("group_limit_reached"))),
        )
        assertEquals(
            LivePlayerOverlay.StreamLimit(StreamLimitReason.OTHER, "http_429"),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.StreamLimit("http_429"))),
        )
    }

    @Test
    fun upstreamUnavailableKeepsTheChannelForTryAgain() {
        assertEquals(
            LivePlayerOverlay.UpstreamUnavailable(channel),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.UpstreamUnavailable)),
        )
    }

    @Test
    fun upstreamUnavailableWithoutAChannelFallsBackToAFailure() {
        assertEquals(
            LivePlayerOverlay.Failed(channel = null, retryable = true),
            livePlayerOverlay(LiveState.Error(null, LiveErrorKind.UpstreamUnavailable)),
        )
    }

    @Test
    fun notEnabledIsAFailureNoRetryCanFix() {
        assertEquals(
            LivePlayerOverlay.Failed(channel, retryable = false),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.NotEnabled)),
        )
    }

    @Test
    fun unauthorizedAndUnexpectedAreRetryableFailures() {
        assertEquals(
            LivePlayerOverlay.Failed(channel, retryable = true),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.StreamUnauthorized)),
        )
        assertEquals(
            LivePlayerOverlay.Failed(channel, retryable = true),
            livePlayerOverlay(LiveState.Error(channel, LiveErrorKind.Unexpected("http_418"))),
        )
    }
}
