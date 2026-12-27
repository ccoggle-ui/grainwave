// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.phone

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveTimeshift

private const val LIVE_PAUSE_SEEK_INCREMENT_MS: Long = 10_000L

/**
 * MediaSession-facing [ForwardingPlayer] over [LivePlayerController.player].
 *
 * Routes external play/pause/seek/stop commands strictly through [LivePlayerController] so nothing
 * external can call `play()`, `pause()`, `seekTo()`, `prepare()`, `release()`, or playlist mutators
 * on the underlying player. Advertises only play/pause, seek back/forward (10 s), stop, and the
 * read-only metadata/timeline commands required by Media3, with unset duration and non-seekable
 * timeline so system media controls render no seek bar.
 *
 * Every getter reads the controller's current state, so a command is visible as soon as it returns.
 */
@UnstableApi
internal class LivePauseForwardingPlayer(
    player: Player,
    private val controller: LivePlayerController,
    initialMetadata: LivePauseMetadata,
    private val fallbackTitle: String,
    private val onStopped: () -> Unit = {},
) : ForwardingPlayer(player) {
    private var currentMetadata: LivePauseMetadata = initialMetadata
    private val currentTimeshift: LiveTimeshift get() = controller.timeshift.value

    // What the listeners were last told, as the getters above already return the new values.
    private var reportedPlayWhenReady: Boolean = playWhenReady
    private var reportedPlaybackState: Int = playbackState
    private var reportedIsPlaying: Boolean = isPlaying
    private val listeners = LinkedHashMap<Player.Listener, Player.Listener>()

    private val allowedCommands: Player.Commands = Player.Commands.Builder()
        .addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_STOP,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_TIMELINE,
        )
        .build()

    fun updateMetadata(metadata: LivePauseMetadata) {
        if (metadata == currentMetadata) return
        currentMetadata = metadata
        val mediaMeta = mediaMetadata
        val timeline = currentTimeline
        val events = Player.Events(
            FlagSet.Builder()
                .addAll(Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_TIMELINE_CHANGED)
                .build(),
        )
        for (listener in listeners.keys.toList()) {
            listener.onMediaMetadataChanged(mediaMeta)
            listener.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
            listener.onEvents(this, events)
        }
    }

    /** Tells the listeners what a change of [LivePlayerController.timeshift] means for the session. */
    fun onTimeshiftChanged() {
        val prevPlayWhenReady = reportedPlayWhenReady
        val prevPlaybackState = reportedPlaybackState
        val prevIsPlaying = reportedIsPlaying
        val nextPlayWhenReady = playWhenReady
        val nextPlaybackState = playbackState
        val nextIsPlaying = isPlaying
        reportedPlayWhenReady = nextPlayWhenReady
        reportedPlaybackState = nextPlaybackState
        reportedIsPlaying = nextIsPlaying

        val flagBuilder = FlagSet.Builder()
        var changed = false
        if (nextPlayWhenReady != prevPlayWhenReady) {
            flagBuilder.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
            changed = true
        }
        if (nextPlaybackState != prevPlaybackState) {
            flagBuilder.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
            changed = true
        }
        if (nextIsPlaying != prevIsPlaying) {
            flagBuilder.add(Player.EVENT_IS_PLAYING_CHANGED)
            changed = true
        }
        if (!changed) return

        val events = Player.Events(flagBuilder.build())
        for (listener in listeners.keys.toList()) {
            if (nextPlayWhenReady != prevPlayWhenReady) {
                listener.onPlayWhenReadyChanged(
                    nextPlayWhenReady,
                    Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
                )
            }
            if (nextPlaybackState != prevPlaybackState) {
                listener.onPlaybackStateChanged(nextPlaybackState)
            }
            if (nextIsPlaying != prevIsPlaying) {
                listener.onIsPlayingChanged(nextIsPlaying)
            }
            listener.onEvents(this, events)
        }
    }

    fun clearListeners() {
        val snapshot = listeners.values.toList()
        listeners.clear()
        for (wrapped in snapshot) {
            wrappedPlayer.removeListener(wrapped)
        }
    }

    override fun getAvailableCommands(): Player.Commands = allowedCommands

    override fun isCommandAvailable(command: Int): Boolean = allowedCommands.contains(command)

    override fun play() {
        controller.resumeLive()
    }

    override fun pause() {
        controller.pauseLive()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) {
            controller.resumeLive()
        } else {
            controller.pauseLive()
        }
    }

    override fun getPlayWhenReady(): Boolean = when (val ts = currentTimeshift) {
        is LiveTimeshift.Switching -> ts.resumeRequested
        is LiveTimeshift.Paused -> false
        is LiveTimeshift.BehindLive -> super.getPlayWhenReady()
        LiveTimeshift.Unavailable,
        LiveTimeshift.Live,
        is LiveTimeshift.Lost,
        -> false
    }

    override fun isPlaying(): Boolean = when (currentTimeshift) {
        is LiveTimeshift.BehindLive -> super.isPlaying()
        LiveTimeshift.Unavailable,
        LiveTimeshift.Live,
        is LiveTimeshift.Switching,
        is LiveTimeshift.Paused,
        is LiveTimeshift.Lost,
        -> false
    }

    override fun getPlaybackState(): Int = when (val ts = currentTimeshift) {
        is LiveTimeshift.Switching ->
            if (ts.resumeRequested) Player.STATE_BUFFERING else Player.STATE_READY
        is LiveTimeshift.Paused,
        is LiveTimeshift.BehindLive,
        -> {
            val raw = super.getPlaybackState()
            if (raw == Player.STATE_IDLE || raw == Player.STATE_ENDED) Player.STATE_BUFFERING else raw
        }
        LiveTimeshift.Unavailable,
        LiveTimeshift.Live,
        is LiveTimeshift.Lost,
        -> Player.STATE_IDLE
    }

    override fun getSeekBackIncrement(): Long = LIVE_PAUSE_SEEK_INCREMENT_MS

    override fun getSeekForwardIncrement(): Long = LIVE_PAUSE_SEEK_INCREMENT_MS

    override fun seekBack() {
        controller.seekLive(-LIVE_PAUSE_SEEK_INCREMENT_MS)
    }

    override fun seekForward() {
        controller.seekLive(LIVE_PAUSE_SEEK_INCREMENT_MS)
    }

    override fun stop() {
        onStopped()
        controller.stop()
    }

    override fun prepare() = Unit

    override fun release() = Unit

    override fun seekTo(positionMs: Long) = Unit

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = Unit

    override fun seekToDefaultPosition() = Unit

    override fun seekToDefaultPosition(mediaItemIndex: Int) = Unit

    override fun seekToPrevious() = Unit

    override fun seekToPreviousMediaItem() = Unit

    override fun seekToNext() = Unit

    override fun seekToNextMediaItem() = Unit

    override fun setMediaItem(mediaItem: MediaItem) = Unit

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) = Unit

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) = Unit

    override fun setMediaItems(mediaItems: List<MediaItem>) = Unit

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) = Unit

    override fun setMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ) = Unit

    override fun addMediaItem(mediaItem: MediaItem) = Unit

    override fun addMediaItem(index: Int, mediaItem: MediaItem) = Unit

    override fun addMediaItems(mediaItems: List<MediaItem>) = Unit

    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) = Unit

    override fun moveMediaItem(currentIndex: Int, newIndex: Int) = Unit

    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) = Unit

    override fun replaceMediaItem(index: Int, mediaItem: MediaItem) = Unit

    override fun replaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ) = Unit

    override fun removeMediaItem(index: Int) = Unit

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) = Unit

    override fun clearMediaItems() = Unit

    override fun setRepeatMode(repeatMode: Int) = Unit

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) = Unit

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit

    override fun setPlaybackSpeed(speed: Float) = Unit

    override fun setTrackSelectionParameters(parameters: TrackSelectionParameters) = Unit

    override fun setPlaylistMetadata(mediaMetadata: MediaMetadata) = Unit

    override fun setAudioAttributes(audioAttributes: AudioAttributes, handleAudioFocus: Boolean) = Unit

    override fun setVolume(volume: Float) = Unit

    override fun getMediaMetadata(): MediaMetadata = buildMediaMetadata()

    override fun getPlaylistMetadata(): MediaMetadata = MediaMetadata.EMPTY

    override fun getMediaItemCount(): Int {
        val rawCount = super.getMediaItemCount()
        return if (rawCount == 0 && currentTimeshift.shouldPublishMediaSession()) 1 else rawCount
    }

    override fun getCurrentMediaItemIndex(): Int =
        if (super.getMediaItemCount() == 0 && currentTimeshift.shouldPublishMediaSession()) 0 else super.getCurrentMediaItemIndex()

    override fun getCurrentMediaItem(): MediaItem? {
        val raw = super.getCurrentMediaItem()
        return if (raw != null) {
            buildMediaItem(raw)
        } else if (currentTimeshift.shouldPublishMediaSession()) {
            buildMediaItem(null)
        } else {
            null
        }
    }

    override fun getMediaItemAt(index: Int): MediaItem =
        if (super.getMediaItemCount() == 0 && currentTimeshift.shouldPublishMediaSession()) {
            buildMediaItem(null)
        } else {
            buildMediaItem(super.getMediaItemAt(index))
        }

    override fun getCurrentTimeline(): Timeline {
        val raw = super.getCurrentTimeline()
        return when {
            !raw.isEmpty -> LivePauseTimeline(raw, ::buildMediaItem)
            currentTimeshift.shouldPublishMediaSession() -> LivePausePlaceholderTimeline(buildMediaItem(null))
            else -> raw
        }
    }

    override fun getDuration(): Long = C.TIME_UNSET

    override fun getContentDuration(): Long = C.TIME_UNSET

    override fun getCurrentPosition(): Long = 0L

    override fun getContentPosition(): Long = 0L

    override fun getBufferedPosition(): Long = 0L

    override fun getContentBufferedPosition(): Long = 0L

    override fun isCurrentMediaItemSeekable(): Boolean = false

    override fun isCurrentMediaItemDynamic(): Boolean = true

    override fun isCurrentMediaItemLive(): Boolean = true

    override fun addListener(listener: Player.Listener) {
        if (listeners.containsKey(listener)) return
        val wrapped = FilteringListener(listener)
        listeners[listener] = wrapped
        wrappedPlayer.addListener(wrapped)
    }

    override fun removeListener(listener: Player.Listener) {
        val wrapped = listeners.remove(listener) ?: return
        wrappedPlayer.removeListener(wrapped)
    }

    private fun buildMediaMetadata(): MediaMetadata {
        val title = currentMetadata.channelName.ifBlank { fallbackTitle }
        val programme = currentMetadata.programmeTitle?.takeIf { it.isNotBlank() }
        // Android's media controls print "null" when there is no artist.
        val secondLine = programme ?: fallbackTitle
        return MediaMetadata.Builder()
            .setTitle(title)
            .setSubtitle(secondLine)
            .setArtist(secondLine)
            .setIsPlayable(true)
            .build()
    }

    private fun buildMediaItem(base: MediaItem?): MediaItem {
        val metadata = buildMediaMetadata()
        return (base?.buildUpon() ?: MediaItem.Builder())
            .setMediaMetadata(metadata)
            .build()
    }

    private inner class FilteringListener(
        private val delegate: Player.Listener,
    ) : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            delegate.onEvents(this@LivePauseForwardingPlayer, events)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            delegate.onTimelineChanged(this@LivePauseForwardingPlayer.currentTimeline, reason)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            delegate.onMediaItemTransition(this@LivePauseForwardingPlayer.currentMediaItem, reason)
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            delegate.onMediaMetadataChanged(this@LivePauseForwardingPlayer.mediaMetadata)
        }

        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) {
            delegate.onPlaylistMetadataChanged(MediaMetadata.EMPTY)
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            delegate.onAvailableCommandsChanged(allowedCommands)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            reportedPlaybackState = this@LivePauseForwardingPlayer.playbackState
            delegate.onPlaybackStateChanged(reportedPlaybackState)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            reportedPlayWhenReady = this@LivePauseForwardingPlayer.playWhenReady
            delegate.onPlayWhenReadyChanged(reportedPlayWhenReady, reason)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            reportedIsPlaying = this@LivePauseForwardingPlayer.isPlaying
            delegate.onIsPlayingChanged(reportedIsPlaying)
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            delegate.onIsLoadingChanged(isLoading)
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            delegate.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
        }

        override fun onPlayerError(error: PlaybackException) {
            delegate.onPlayerError(error)
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            delegate.onPlayerErrorChanged(error)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            delegate.onPlaybackParametersChanged(playbackParameters)
        }

        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) {
            delegate.onSeekBackIncrementChanged(LIVE_PAUSE_SEEK_INCREMENT_MS)
        }

        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) {
            delegate.onSeekForwardIncrementChanged(LIVE_PAUSE_SEEK_INCREMENT_MS)
        }

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) {
            delegate.onAudioAttributesChanged(audioAttributes)
        }

        override fun onVolumeChanged(volume: Float) {
            delegate.onVolumeChanged(volume)
        }

        override fun onTracksChanged(tracks: Tracks) {
            delegate.onTracksChanged(tracks)
        }
    }

    private class LivePauseTimeline(
        private val delegate: Timeline,
        private val decorateMediaItem: (MediaItem) -> MediaItem,
    ) : Timeline() {
        override fun getWindowCount(): Int = delegate.windowCount

        override fun getWindow(
            windowIndex: Int,
            window: Window,
            defaultPositionProjectionUs: Long,
        ): Window {
            delegate.getWindow(windowIndex, window, defaultPositionProjectionUs)
            window.mediaItem = decorateMediaItem(window.mediaItem)
            window.isSeekable = false
            window.isDynamic = true
            window.durationUs = C.TIME_UNSET
            return window
        }

        override fun getPeriodCount(): Int = delegate.periodCount

        override fun getPeriod(
            periodIndex: Int,
            period: Period,
            setIds: Boolean,
        ): Period {
            delegate.getPeriod(periodIndex, period, setIds)
            period.durationUs = C.TIME_UNSET
            return period
        }

        override fun getIndexOfPeriod(uid: Any): Int = delegate.getIndexOfPeriod(uid)

        override fun getUidOfPeriod(periodIndex: Int): Any = delegate.getUidOfPeriod(periodIndex)
    }

    private class LivePausePlaceholderTimeline(
        private val mediaItem: MediaItem,
    ) : Timeline() {
        override fun getWindowCount(): Int = 1

        override fun getWindow(
            windowIndex: Int,
            window: Window,
            defaultPositionProjectionUs: Long,
        ): Window = window.set(
            /* uid = */ PLACEHOLDER_UID,
            /* mediaItem = */ mediaItem,
            /* manifest = */ null,
            /* presentationStartTimeMs = */ C.TIME_UNSET,
            /* windowStartTimeMs = */ C.TIME_UNSET,
            /* elapsedRealtimeEpochOffsetMs = */ C.TIME_UNSET,
            /* isSeekable = */ false,
            /* isDynamic = */ true,
            /* liveConfiguration = */ null,
            /* defaultPositionUs = */ 0L,
            /* durationUs = */ C.TIME_UNSET,
            /* firstPeriodIndex = */ 0,
            /* lastPeriodIndex = */ 0,
            /* positionInFirstPeriodUs = */ 0L,
        )

        override fun getPeriodCount(): Int = 1

        override fun getPeriod(
            periodIndex: Int,
            period: Period,
            setIds: Boolean,
        ): Period = period.set(
            /* id = */ if (setIds) PLACEHOLDER_UID else null,
            /* uid = */ if (setIds) PLACEHOLDER_UID else null,
            /* windowIndex = */ 0,
            /* durationUs = */ C.TIME_UNSET,
            /* positionInWindowUs = */ 0L,
        )

        override fun getIndexOfPeriod(uid: Any): Int = if (uid == PLACEHOLDER_UID) 0 else C.INDEX_UNSET

        override fun getUidOfPeriod(periodIndex: Int): Any = PLACEHOLDER_UID

        private companion object {
            const val PLACEHOLDER_UID: String = "grainwave-live-pause-window"
        }
    }
}
