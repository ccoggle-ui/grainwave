package org.siloserver.silo.tv.cast

import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.repository.ChannelsError
import app.grainwave.livetv.repository.ChannelsRefreshResult
import app.grainwave.livetv.tv.LiveTvCastPlayerHandle
import app.grainwave.livetv.tv.LiveTvCastPlayerRegistrar
import app.grainwave.livetv.tv.LiveTvCastStateSnapshot
import java.io.Closeable
import java.util.UUID
import org.siloserver.silo.cast.SiloCastError
import org.siloserver.silo.cast.SiloCastPlaybackState

/**
 * Pure validation, state mapping, and adapter wiring for casting Live TV
 * channels onto the Android TV app.
 */
internal object TvLiveCastPolicy {
    const val LIVE_CONTENT_ID_PREFIX = "livetv:"
    const val ERROR_LIVETV_NOT_ENABLED = "livetv_not_enabled"
    const val ERROR_LIVETV_UNAVAILABLE = "livetv_unavailable"
    const val ERROR_CHANNEL_NOT_FOUND = "channel_not_found"
    const val ERROR_CHANNEL_HIDDEN = "channel_hidden"

    data class ResolvedLiveChannel(
        val channelId: Int,
        val name: String,
    )

    fun liveContentId(channelId: Int): String = "$LIVE_CONTENT_ID_PREFIX$channelId"

    fun isLiveContentId(contentId: String?): Boolean =
        contentId != null && contentId.startsWith(LIVE_CONTENT_ID_PREFIX)

    /**
     * Re-check gateway availability when a borrowed phone identity just became
     * active (so the TV's prior profile's `Enabled` state can never leak) or
     * when discovery has not settled yet.
     */
    fun shouldRefreshAvailability(
        availability: LiveTvAvailability,
        usedBorrowedIdentity: Boolean,
    ): Boolean = usedBorrowedIdentity || availability is LiveTvAvailability.Unknown

    /** The wire error for a profile that is restricted, or whose limits could not be read. */
    fun profileNotAllowedError(): SiloCastError = SiloCastError(
        code = ERROR_LIVETV_NOT_ENABLED,
        message = "Live TV is not enabled for this profile.",
    )

    /** [profileNotAllowedError] unless the profile in effect, lent by a phone or the TV's own, may use Live TV. */
    suspend fun profileError(gate: LiveTvProfileGate): SiloCastError? =
        if (gate.allows()) null else profileNotAllowedError()

    /** Returns a stable wire error when Live TV cannot be opened for the active profile, or null when enabled. */
    fun availabilityError(availability: LiveTvAvailability): SiloCastError? = when (availability) {
        is LiveTvAvailability.Enabled -> null
        LiveTvAvailability.NotEnabled -> SiloCastError(
            code = ERROR_LIVETV_NOT_ENABLED,
            message = "Live TV is not enabled for this profile.",
        )
        LiveTvAvailability.NoGateway,
        LiveTvAvailability.Unknown,
        -> SiloCastError(
            code = ERROR_LIVETV_UNAVAILABLE,
            message = "Live TV is not available on this TV.",
        )
    }

    /** Maps a channel catalog refresh failure to a wire error when the channel could not be resolved. */
    fun channelRefreshError(result: ChannelsRefreshResult?): SiloCastError = when (result) {
        is ChannelsRefreshResult.Failed -> when (result.error) {
            ChannelsError.NotEnabled -> SiloCastError(
                code = ERROR_LIVETV_NOT_ENABLED,
                message = "Live TV is not enabled for this profile.",
            )
            ChannelsError.NoGateway -> SiloCastError(
                code = ERROR_LIVETV_UNAVAILABLE,
                message = "Live TV is not available on this TV.",
            )
            ChannelsError.AuthenticationRequired,
            is ChannelsError.Unavailable,
            -> SiloCastError(
                code = ERROR_LIVETV_UNAVAILABLE,
                message = "Could not reach Live TV. Try again.",
            )
        }
        ChannelsRefreshResult.Updated,
        ChannelsRefreshResult.NotModified,
        -> channelNotFoundError()
        null -> SiloCastError(
            code = ERROR_LIVETV_UNAVAILABLE,
            message = "Timed out loading Live TV channels. Try again.",
        )
    }

    fun channelNotFoundError(): SiloCastError = SiloCastError(
        code = ERROR_CHANNEL_NOT_FOUND,
        message = "That channel is not available on this TV.",
    )

    fun channelHiddenError(): SiloCastError = SiloCastError(
        code = ERROR_CHANNEL_HIDDEN,
        message = "This channel is hidden.",
    )

    /** The hidden-channel error when the user has hidden [channel], else null. */
    suspend fun hiddenChannelError(
        gate: app.grainwave.livetv.hidden.HiddenChannelGate,
        channel: ResolvedLiveChannel,
    ): SiloCastError? =
        if (gate.allows(app.grainwave.livetv.player.LiveChannel(id = channel.channelId, name = channel.name))) {
            null
        } else {
            channelHiddenError()
        }

    /**
     * Resolves a cast channel id against the active profile's gateway catalog.
     * Gateway channel ids are strictly positive; non-positive or missing ids return null.
     */
    fun resolveChannel(
        channelId: Int,
        requestedName: String?,
        knownChannels: List<LiveChannelEntity>,
    ): ResolvedLiveChannel? {
        if (channelId <= 0) return null
        val match = knownChannels.firstOrNull { it.channelId == channelId.toString() } ?: return null
        val displayName = match.name.ifBlank { requestedName?.trim().orEmpty() }
        return ResolvedLiveChannel(channelId = channelId, name = displayName)
    }

    /** Distinct non-null sessionId per live registration so re-casting the same channel reconciles. */
    internal fun sessionIdForLaunch(castLaunchId: String?): String =
        castLaunchId?.takeIf { it.isNotBlank() } ?: "livetv:${UUID.randomUUID()}"

    /** Maps a Live TV player snapshot into the SiloCast state frame (channel name as title, no duration). */
    fun toPlaybackState(
        snapshot: LiveTvCastStateSnapshot,
        volumeState: SiloCastVolumeState,
        sessionId: String? = null,
    ): SiloCastPlaybackState = SiloCastPlaybackState(
        contentId = snapshot.channelId?.let(::liveContentId),
        sessionId = sessionId,
        title = snapshot.channelName.ifBlank { snapshot.channelId?.let { "Channel $it" } ?: "Live TV" },
        subtitle = null,
        isPlaying = snapshot.isPlaying,
        isLoading = snapshot.isLoading,
        isBuffering = snapshot.isBuffering,
        currentTime = 0.0,
        duration = 0.0,
        audioTracks = emptyList(),
        subtitleTracks = emptyList(),
        selectedAudioTrackId = null,
        selectedSubtitleTrackId = null,
        qualityOptions = emptyList(),
        activeQualityId = "auto",
        isQualitySwitching = false,
        playbackSpeed = 1.0,
        videoGravity = "fit",
        hdrEnabled = false,
        supportsVideoGravity = false,
        supportsHDRToggle = false,
        subtitleSyncMs = null,
        subtitlePosition = null,
        supportsSubtitleDelay = false,
        supportsSubtitlePosition = false,
        volume = volumeState.volume,
        isMuted = volumeState.isMuted,
        hasNextEpisode = false,
        nextEpisodeTitle = null,
        error = snapshot.error,
    )

    /**
     * Builds the [TvSiloCastPlayerAdapter] for the fullscreen Live TV player:
     * play/pause/stop/volume/mute and play_next (channel up) map to [handle];
     * VOD-only commands (seek, tracks, speed, quality, gravity, subtitles) are no-ops, and
     * seek and track picks answer false so the phone hears that nothing changed.
     */
    fun createPlayerAdapter(
        handle: LiveTvCastPlayerHandle,
        recordVolume: (Double) -> Unit,
        recordMuted: (Boolean, Double?) -> Unit,
        retainedVolume: () -> Double,
    ): TvSiloCastPlayerAdapter = TvSiloCastPlayerAdapter(
        play = {
            handle.play()
            true
        },
        pause = {
            handle.pause()
            true
        },
        playPause = {
            handle.playPause()
            true
        },
        seek = { false },
        stop = handle::stop,
        selectAudio = { false },
        selectSubtitle = { false },
        setPlaybackSpeed = {},
        setQuality = {},
        setVideoGravity = {},
        setSubtitleSyncMs = {},
        setSubtitlePosition = {},
        setVolume = { volume ->
            val clamped = volume.coerceIn(0.0, 1.0)
            recordVolume(clamped)
            handle.setVolume(clamped)
        },
        setMuted = { muted ->
            recordMuted(muted, handle.currentVolume())
            handle.setVolume(if (muted) 0.0 else retainedVolume())
        },
        playNext = {
            handle.zapNext()
            true
        },
    )

    fun createPlayerRegistrar(receiver: TvSiloCastReceiver): LiveTvCastPlayerRegistrar =
        object : LiveTvCastPlayerRegistrar {
            override fun register(handle: LiveTvCastPlayerHandle): Closeable {
                val adapter = createPlayerAdapter(
                    handle = handle,
                    recordVolume = receiver::recordPlayerVolume,
                    recordMuted = receiver::recordPlayerMuted,
                    retainedVolume = receiver::retainedPlayerVolume,
                )
                val sessionId = sessionIdForLaunch(handle.castLaunchId)
                return receiver.registerPlayer(
                    adapter = adapter,
                    launchId = handle.castLaunchId,
                    onStaleLaunch = handle::onStaleCastLaunch,
                ) {
                    val volumeState = receiver.resolvePlayerVolume(handle.currentVolume())
                    toPlaybackState(handle.snapshot(), volumeState, sessionId = sessionId)
                }
            }

            override fun returnControlToTv() {
                receiver.returnControlToTv()
            }
        }
}
