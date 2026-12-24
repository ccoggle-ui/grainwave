package org.siloserver.silo.tv.cast

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.repository.ChannelsError
import app.grainwave.livetv.repository.ChannelsRefreshResult
import app.grainwave.livetv.tv.LiveTvCastPlayerHandle
import app.grainwave.livetv.tv.LiveTvCastStateSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.cast.SiloCastControlCommand

class TvLiveCastPolicyTest {
    private val enabledAvailability = LiveTvAvailability.Enabled(
        gatewayBaseUrl = "https://silo.example/livetv",
        info = GatewayInfoDto(version = "1.0.0"),
        me = MeDto(enabled = true, backendId = "b1", streamLimit = 2),
    )

    private fun channel(id: String, name: String) = LiveChannelEntity(
        scope = "scope-1",
        channelId = id,
        sortIndex = 0,
        number = 2.0,
        name = name,
        groupId = 1,
    )

    @Test
    fun refreshesAvailabilityWhenUnknownOrOnBorrowedIdentity() {
        assertFalse(TvLiveCastPolicy.shouldRefreshAvailability(enabledAvailability, usedBorrowedIdentity = false))
        assertTrue(TvLiveCastPolicy.shouldRefreshAvailability(enabledAvailability, usedBorrowedIdentity = true))
        assertTrue(TvLiveCastPolicy.shouldRefreshAvailability(LiveTvAvailability.Unknown, usedBorrowedIdentity = false))
        assertFalse(TvLiveCastPolicy.shouldRefreshAvailability(LiveTvAvailability.NotEnabled, usedBorrowedIdentity = false))
    }

    @Test
    fun mapsAvailabilityToStableWireErrorCodes() {
        assertNull(TvLiveCastPolicy.availabilityError(enabledAvailability))
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_NOT_ENABLED,
            TvLiveCastPolicy.availabilityError(LiveTvAvailability.NotEnabled)?.code,
        )
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_UNAVAILABLE,
            TvLiveCastPolicy.availabilityError(LiveTvAvailability.NoGateway)?.code,
        )
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_UNAVAILABLE,
            TvLiveCastPolicy.availabilityError(LiveTvAvailability.Unknown)?.code,
        )
    }

    @Test
    fun refusesALentProfileThatMayNotUseLiveTv() = runTest {
        val gate = FakeProfileGate(LiveTvProfileAccess.Allowed)
        assertNull(TvLiveCastPolicy.profileError(gate))

        // Checked again just before the player opens, so a change in between is refused too.
        for (access in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
            gate.access.value = access
            assertEquals(TvLiveCastPolicy.ERROR_LIVETV_NOT_ENABLED, TvLiveCastPolicy.profileError(gate)?.code)
        }
    }

    @Test
    fun mapsChannelRefreshFailuresToStableErrorCodes() {
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_NOT_ENABLED,
            TvLiveCastPolicy.channelRefreshError(ChannelsRefreshResult.Failed(ChannelsError.NotEnabled)).code,
        )
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_UNAVAILABLE,
            TvLiveCastPolicy.channelRefreshError(ChannelsRefreshResult.Failed(ChannelsError.NoGateway)).code,
        )
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_UNAVAILABLE,
            TvLiveCastPolicy.channelRefreshError(ChannelsRefreshResult.Failed(ChannelsError.AuthenticationRequired)).code,
        )
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_UNAVAILABLE,
            TvLiveCastPolicy.channelRefreshError(ChannelsRefreshResult.Failed(ChannelsError.Unavailable(null))).code,
        )
        assertEquals(
            TvLiveCastPolicy.ERROR_CHANNEL_NOT_FOUND,
            TvLiveCastPolicy.channelRefreshError(ChannelsRefreshResult.Updated).code,
        )
        assertEquals(
            TvLiveCastPolicy.ERROR_LIVETV_UNAVAILABLE,
            TvLiveCastPolicy.channelRefreshError(null).code,
        )
    }

    @Test
    fun resolvesPositiveGatewayChannelsAndRejectsUnknownOrLocalIds() {
        val catalog = listOf(
            channel("42", "CBS HD"),
            channel("99", ""),
            channel("-5", "Local Test"),
        )
        assertEquals(
            TvLiveCastPolicy.ResolvedLiveChannel(channelId = 42, name = "CBS HD"),
            TvLiveCastPolicy.resolveChannel(42, "CBS", catalog),
        )
        assertEquals(
            TvLiveCastPolicy.ResolvedLiveChannel(channelId = 99, name = "Fallback Name"),
            TvLiveCastPolicy.resolveChannel(99, " Fallback Name ", catalog),
        )
        assertNull(TvLiveCastPolicy.resolveChannel(404, "Missing", catalog))
        assertNull(TvLiveCastPolicy.resolveChannel(0, "Zero", catalog))
        assertNull(TvLiveCastPolicy.resolveChannel(-5, "Local Test", catalog))
    }

    @Test
    fun mapsLiveSnapshotToPlaybackStateWithChannelTitleAndNoDuration() {
        val playing = TvLiveCastPolicy.toPlaybackState(
            snapshot = LiveTvCastStateSnapshot(
                channelId = 42,
                channelName = "CBS HD",
                isPlaying = true,
                isLoading = false,
                isBuffering = false,
                error = null,
            ),
            volumeState = SiloCastVolumeState(volume = 0.75, isMuted = false),
        )
        assertEquals("livetv:42", playing.contentId)
        assertTrue(TvLiveCastPolicy.isLiveContentId(playing.contentId))
        assertEquals("CBS HD", playing.title)
        assertTrue(playing.isPlaying)
        assertFalse(playing.isLoading)
        assertFalse(playing.isBuffering)
        assertEquals(0.0, playing.currentTime, 0.0)
        assertEquals(0.0, playing.duration, 0.0)
        assertEquals(0.75, playing.volume, 0.0)
        assertFalse(playing.isMuted)
        assertFalse(playing.hasNextEpisode)
        assertFalse(playing.supportsVideoGravity)
        assertFalse(playing.supportsHDRToggle)
        assertEquals(false, playing.supportsSubtitleDelay)
        assertEquals(false, playing.supportsSubtitlePosition)

        val fallbackTitle = TvLiveCastPolicy.toPlaybackState(
            snapshot = LiveTvCastStateSnapshot(
                channelId = 7,
                channelName = "",
                isPlaying = false,
                isLoading = true,
                isBuffering = false,
                error = null,
            ),
            volumeState = SiloCastVolumeState(volume = 1.0, isMuted = false),
        )
        assertEquals("Channel 7", fallbackTitle.title)
        assertFalse(fallbackTitle.isPlaying)
        assertTrue(fallbackTitle.isLoading)

        val idle = TvLiveCastPolicy.toPlaybackState(
            snapshot = LiveTvCastStateSnapshot(
                channelId = null,
                channelName = "",
                isPlaying = false,
                isLoading = false,
                isBuffering = false,
                error = null,
            ),
            volumeState = SiloCastVolumeState(volume = 1.0, isMuted = false),
        )
        assertNull(idle.contentId)
        assertFalse(TvLiveCastPolicy.isLiveContentId(idle.contentId))
        assertEquals("Live TV", idle.title)
    }

    @Test
    fun playerAdapterMapsLiveControlsAndIgnoresVodOnlyCommands() {
        val events = mutableListOf<String>()
        var currentVol = 0.8
        val handle = object : LiveTvCastPlayerHandle {
            override val castLaunchId: String? = "launch-1"
            override fun play() { events += "play" }
            override fun pause() { events += "pause" }
            override fun playPause() { events += "play_pause" }
            override fun stop() { events += "stop" }
            override fun zapNext() { events += "zap_next" }
            override fun currentVolume(): Double = currentVol
            override fun setVolume(volume: Double) {
                currentVol = volume
                events += "vol:$volume"
            }
            override fun snapshot(): LiveTvCastStateSnapshot = LiveTvCastStateSnapshot(
                channelId = 42,
                channelName = "CBS",
                isPlaying = true,
                isLoading = false,
                isBuffering = false,
                error = null,
            )
            override fun onStaleCastLaunch() { events += "stale" }
        }
        val tracker = SiloCastVolumeTracker()
        val adapter = TvLiveCastPolicy.createPlayerAdapter(
            handle = handle,
            recordVolume = tracker::recordVolume,
            recordMuted = tracker::recordMuted,
            retainedVolume = tracker::retainedAudibleVolume,
        )

        adapter.handle(SiloCastControlCommand.play())
        adapter.handle(SiloCastControlCommand.pause())
        adapter.handle(SiloCastControlCommand.playPause())
        adapter.handle(SiloCastControlCommand.playNext())
        adapter.handle(SiloCastControlCommand.setVolume(0.5))
        adapter.handle(SiloCastControlCommand.setMuted(true))
        adapter.handle(SiloCastControlCommand.setMuted(false))
        adapter.handle(SiloCastControlCommand.stop())

        // VOD-only commands must be no-ops.
        adapter.handle(SiloCastControlCommand.seek(120.0))
        adapter.handle(SiloCastControlCommand.selectAudioTrack(1L))
        adapter.handle(SiloCastControlCommand.selectSubtitleTrack(2L))
        adapter.handle(SiloCastControlCommand.setPlaybackSpeed(1.5))
        adapter.handle(SiloCastControlCommand.setQuality("hd-1080"))
        adapter.handle(SiloCastControlCommand.setVideoGravity("fill"))
        adapter.handle(SiloCastControlCommand.setSubtitleSyncMs(250))
        adapter.handle(SiloCastControlCommand.setSubtitlePosition("top"))

        assertEquals(
            listOf("play", "pause", "play_pause", "zap_next", "vol:0.5", "vol:0.0", "vol:0.5", "stop"),
            events,
        )
    }

    @Test
    fun liveRecastReportsDistinctNonNullSessionIds() {
        val snapshot = LiveTvCastStateSnapshot(
            channelId = 42,
            channelName = "CBS HD",
            isPlaying = true,
            isLoading = false,
            isBuffering = false,
            error = null,
        )
        val volume = SiloCastVolumeState(volume = 1.0, isMuted = false)
        val firstSessionId = TvLiveCastPolicy.sessionIdForLaunch("launch-1")
        val secondSessionId = TvLiveCastPolicy.sessionIdForLaunch("launch-2")
        val localSessionA = TvLiveCastPolicy.sessionIdForLaunch(null)
        val localSessionB = TvLiveCastPolicy.sessionIdForLaunch(" ")

        assertEquals("launch-1", firstSessionId)
        assertEquals("launch-2", secondSessionId)
        assertNotEquals(firstSessionId, secondSessionId)
        assertTrue(localSessionA.isNotBlank())
        assertTrue(localSessionB.isNotBlank())
        assertNotEquals(localSessionA, localSessionB)

        val firstState = TvLiveCastPolicy.toPlaybackState(snapshot, volume, sessionId = firstSessionId)
        val secondState = TvLiveCastPolicy.toPlaybackState(snapshot, volume, sessionId = secondSessionId)
        assertEquals("livetv:42", firstState.contentId)
        assertEquals(firstState.contentId, secondState.contentId)
        assertEquals("launch-1", firstState.sessionId)
        assertEquals("launch-2", secondState.sessionId)
    }
}

/** A profile gate that answers whatever [access] holds. */
private class FakeProfileGate(initial: LiveTvProfileAccess) : LiveTvProfileGate {
    override val access = MutableStateFlow(initial)

    override suspend fun check(): LiveTvProfileAccess = access.value

    override suspend fun awaitDenied() {
        access.first { it != LiveTvProfileAccess.Allowed }
    }
}
