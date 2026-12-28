// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import java.util.concurrent.atomic.AtomicReference
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideWindowLoad
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.recordings.manualRecordingRequest
import app.grainwave.livetv.remote.RemoteAction
import app.grainwave.livetv.remote.RemoteShortcutResolver
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.sleep.LiveSleepTimer
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.player.LiveAspectMode
import app.grainwave.livetv.player.LiveAudioTrack
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.player.LiveStreamInfo
import app.grainwave.livetv.player.LiveTextTrack
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftEvent
import app.grainwave.livetv.player.RecordingPlayTarget
import app.grainwave.livetv.player.RecordingPlayback
import app.grainwave.livetv.tv.favorites.AddToListTvDialog
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.osd.MiniGuideOverlay
import app.grainwave.livetv.tv.player.FRAME_RATE_MATCH_DEBOUNCE_MS
import app.grainwave.livetv.tv.player.FrameRateTimestampSampler
import app.grainwave.livetv.tv.player.LIVE_FRAME_RATE_LOG_TAG
import app.grainwave.livetv.tv.player.LIVE_PAUSE_BAR_TIMEOUT_MS
import app.grainwave.livetv.tv.player.LIVE_PAUSE_MESSAGE_TIMEOUT_MS
import app.grainwave.livetv.tv.player.LIVE_PLAYER_KEYCODE_BACK
import app.grainwave.livetv.tv.player.LIVE_PLAYER_KEYCODE_DPAD_RIGHT
import app.grainwave.livetv.tv.player.LIVE_PLAYER_KEYCODE_MEDIA_RECORD
import app.grainwave.livetv.tv.player.LIVE_SEEK_STEP_MS
import app.grainwave.livetv.tv.player.LiveAudioPanelDialog
import app.grainwave.livetv.tv.player.LiveBannerContent
import app.grainwave.livetv.tv.player.LiveBehindBadge
import app.grainwave.livetv.tv.player.LiveFrameRateController
import app.grainwave.livetv.tv.player.LivePauseBar
import app.grainwave.livetv.tv.player.LivePauseBarButton
import app.grainwave.livetv.tv.player.LivePauseLostCard
import app.grainwave.livetv.tv.player.LivePauseMessage
import app.grainwave.livetv.tv.player.LivePlayerKeyOutcome
import app.grainwave.livetv.tv.player.LivePlayerScreen
import app.grainwave.livetv.tv.player.LivePlayerSession
import app.grainwave.livetv.tv.player.LiveProgrammeSpan
import app.grainwave.livetv.tv.player.LiveRecordDialog
import app.grainwave.livetv.tv.player.LiveRecordDialogs
import app.grainwave.livetv.tv.player.LiveRecordMiniGuideRow
import app.grainwave.livetv.tv.player.LiveRecordPauseBarButton
import app.grainwave.livetv.tv.player.LiveRecordRefresh
import app.grainwave.livetv.tv.player.LiveSleepTimerPickerDialog
import app.grainwave.livetv.tv.player.LiveSleepTimerWarningBanner
import app.grainwave.livetv.tv.player.LiveTimeshiftMode
import app.grainwave.livetv.tv.player.LiveZapPreview
import app.grainwave.livetv.tv.player.NumberEntryDisplay
import app.grainwave.livetv.tv.player.RecordingPlaybackOverlay
import app.grainwave.livetv.tv.player.RecordingPlayerAction
import app.grainwave.livetv.tv.player.SleepTimerWarningKeyGuard
import app.grainwave.livetv.tv.player.SleepTimerWarningKeyOutcome
import app.grainwave.livetv.tv.player.StreamLimitReason
import app.grainwave.livetv.tv.player.estimateFrameRateFromSample
import app.grainwave.livetv.tv.player.hasRunningBehindTime
import app.grainwave.livetv.tv.player.isAwayFromLive
import app.grainwave.livetv.tv.player.isOneShot
import app.grainwave.livetv.tv.player.isSleepTimerWarningInteractive
import app.grainwave.livetv.tv.player.isSleepTimerWarningVisible
import app.grainwave.livetv.tv.player.isTryAgainOwnedKey
import app.grainwave.livetv.tv.player.liveBannerContent
import app.grainwave.livetv.tv.player.liveBannerContentFromSpans
import app.grainwave.livetv.tv.player.livePlayerKeyOutcome
import app.grainwave.livetv.tv.player.livePlayerOverlay
import app.grainwave.livetv.tv.player.recordingPlayerAction
import app.grainwave.livetv.tv.player.rememberSleepTimerReadout
import app.grainwave.livetv.tv.player.rememberTimeshiftMode
import app.grainwave.livetv.tv.player.rememberWatchedProgrammeSpans
import app.grainwave.livetv.tv.player.retriable
import app.grainwave.livetv.tv.player.selectedVideoFrameRate
import app.grainwave.livetv.tv.player.shouldOfferSleepTimer
import app.grainwave.livetv.tv.player.streamLimitReason
import app.grainwave.livetv.tv.player.toMode
import app.grainwave.livetv.tv.player.watchedUtcMsAt
import app.grainwave.livetv.tv.recordings.PlayerProgrammeLookup
import app.grainwave.livetv.tv.recordings.RecordPress
import app.grainwave.livetv.tv.recordings.RecordingConfirmKind
import app.grainwave.livetv.tv.recordings.RecordingMessage
import app.grainwave.livetv.tv.recordings.RecordingMessageCard
import app.grainwave.livetv.tv.recordings.isRecordButtonVisible
import app.grainwave.livetv.tv.recordings.recordPressFor
import app.grainwave.livetv.tv.recordings.recordingsAvailabilitySignal
import app.grainwave.livetv.tv.search.isLiveSearchKey
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.zap.ChannelNavigator
import app.grainwave.livetv.zap.ChannelZapDebouncer
import app.grainwave.livetv.zap.LastChannelTracker
import app.grainwave.livetv.zap.LiveKeyMap
import app.grainwave.livetv.zap.NumberEntryBuffer
import app.grainwave.livetv.zap.ZapChannelSource
import app.grainwave.livetv.zap.ZapDirection
import app.grainwave.livetv.zap.ZapTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.koinInject

/** Wall-clock source for the mini-guide's now-and-next. A stable reference, so its idle timer is not restarted. */
private val epochClockMs: () -> Long = System::currentTimeMillis

/** Longest wait for the video surface after the activity starts again. */
private const val VIDEO_SURFACE_WAIT_MS: Long = 3_000L

/**
 * Owns the Live TV root's single [LivePlayerController]. The guide preview and the fullscreen
 * player both play through it, so one account stream slot serves both and a second stream is
 * never opened for the channel already on screen.
 *
 * - [session] is what [LivePlayerScreen] binds to. Its release stops the stream and keeps the
 *   controller, because the guide preview reuses it; the controller is released once, in [close].
 * - Tuning from the guide, search, the mini-guide, number entry and the zap keys all go through
 *   [enter] or [zap], so the banner and the last-channel pair stay in step with what plays.
 */
internal class LiveTvPlayback(
    private val scope: CoroutineScope,
    initialController: LivePlayerController,
    private val source: ZapChannelSource,
    private val lastChannels: LastChannelTracker,
) {
    /**
     * The controller behind the fullscreen player and the guide preview. A multi-view pool hands its
     * surviving tile over through [adopt], which is why this is not fixed at construction.
     */
    var controller: LivePlayerController by mutableStateOf(initialController)
        private set

    /** True once the Live TV root has left composition; the controller is released and must not be used. */
    var closed: Boolean = false
        private set

    /** The channel the viewer last pointed at: the zap target while a debounced tune waits. */
    private var focusId: String? = null

    /** Tracks the last two guide-previewed/active channels for guide -> multi-view handoff. */
    private val guideHistory = GuideChannelHistory()

    private var sequence: Long = 0L

    /** Banner trigger. A new value each time the banner should show, so a repeated channel still re-shows it. */
    var zapPreview: LiveZapPreview? by mutableStateOf<LiveZapPreview?>(null)
        private set

    /**
     * True from a channel up/down press until its debounced tune starts or is dropped. The old
     * channel is still on the controller then, so the pause bar makes way for the target's banner.
     */
    var zapPending: Boolean by mutableStateOf(false)
        private set

    private val debouncer = ChannelZapDebouncer(scope = scope) { target ->
        zapPending = false
        target.toLiveChannel()?.let { channel -> play(channel) }
    }

    private val navigator = ChannelNavigator(source = source, debouncer = debouncer)

    private val numbers = NumberEntryBuffer(scope = scope, onCommit = { number -> jumpTo(number) })

    /** Digits typed so far, for the number-entry overlay. */
    val digits: StateFlow<String> = numbers.digits

    /** The fullscreen screen's view of the current controller; releasing it leaves the controller for the guide. */
    val session: LivePlayerSession = object : LivePlayerSession {
        override val state: StateFlow<LiveState>
            get() = controller.state

        override val player: Player?
            get() = controller.player

        override val audioTracks: StateFlow<List<LiveAudioTrack>>
            get() = controller.audioTracks

        override val isAutoAudio: StateFlow<Boolean>
            get() = controller.isAutoAudio

        override fun selectAudioTrack(id: String) {
            controller.selectAudioTrack(id)
        }

        override fun selectAutoAudio() {
            controller.selectAutoAudio()
        }

        override val soundEffectsUnavailable: StateFlow<Boolean>
            get() = controller.soundEffectsUnavailable

        override val streamInfo: StateFlow<LiveStreamInfo?>
            get() = controller.streamInfo

        override val lighterVersion: StateFlow<Boolean>
            get() = controller.lighterVersion

        override fun playFullQuality() {
            controller.playFullQuality()
        }

        override val textTracks: StateFlow<List<LiveTextTrack>>
            get() = controller.textTracks

        override fun selectTextTrack(id: String) {
            controller.selectTextTrack(id)
        }

        override fun subtitlesOff() {
            controller.subtitlesOff()
        }

        override val timeshift: StateFlow<LiveTimeshift>
            get() = controller.timeshift

        override val timeshiftEvents: SharedFlow<LiveTimeshiftEvent>
            get() = controller.timeshiftEvents

        override fun pauseLive() {
            controller.pauseLive()
        }

        override fun resumeLive() {
            controller.resumeLive()
        }

        override fun toggleLive() {
            controller.toggleLive()
        }

        override fun seekLive(deltaMs: Long) {
            controller.seekLive(deltaMs)
        }

        override fun goLive() {
            controller.goLive()
        }

        override fun tune(channel: LiveChannel) {
            cancelZap()
            numbers.clear()
            focusId = channel.id.toString()
            recordActiveChannel(channel)
            controller.tune(channel)
        }

        override fun release() {
            if (!closed) controller.stop()
        }
    }

    /**
     * Tunes [channel] for the fullscreen player, without opening a second stream if it already plays.
     * Choosing the channel that is paused or behind live takes it back to live.
     */
    fun enter(channel: LiveChannel) {
        cancelZap()
        numbers.clear()
        focusId = channel.id.toString()
        if (!isLive(channel.id)) {
            play(channel)
        } else if (!closed && controller.timeshift.value.isAwayFromLive()) {
            controller.goLive()
        }
        showPreview(channel)
    }

    /** Channel up/down: the debounced tune follows, and the banner shows the target at once. */
    fun zap(direction: ZapDirection) {
        numbers.clear()
        val target = navigator.zap(direction, focusId ?: playingChannelId()) ?: return
        focusId = target.channelId
        zapPending = true
        target.toLiveChannel()?.let { channel -> showPreview(channel) }
    }

    /** A digit from the remote. Commits itself after a pause, or at once on OK. */
    fun digit(digit: Int) {
        numbers.onDigit(digit)
    }

    fun commitNumber() {
        scope.launch { numbers.commit() }
    }

    fun cancelNumber() {
        numbers.clear()
    }

    /** Number entry commit: tunes the first channel numbered at or above [number], at once. */
    fun jumpTo(number: Int) {
        val target = navigator.jumpTo(number.toDouble()) ?: return
        cancelZap()
        focusId = target.channelId
        target.toLiveChannel()?.let { channel -> enter(channel) }
    }

    /** The channel named by the digits typed so far, for the entry overlay. */
    fun targetName(digits: String): String? = digits.toDoubleOrNull()?.let { navigator.jumpTo(it)?.name }

    /** The channel that was playing before this one, or null when none is available. */
    suspend fun previousChannel(): LiveChannel? {
        val previousId = lastChannels.previousAllowed() ?: return null
        val name = source.findChannel(previousId)?.name.orEmpty()
        return previousId.toIntOrNull()?.let { LiveChannel(id = it, name = name) }
    }

    /** Flips to the channel that was playing before this one. */
    fun flipToLastChannel() {
        cancelZap()
        numbers.clear()
        scope.launch {
            val channel = previousChannel() ?: return@launch
            enter(channel)
        }
    }

    /** OK in the player: shows the banner for whatever is on screen. */
    fun showBanner() {
        liveStateChannel(controller.state.value)?.let { channel -> showPreview(channel) }
    }

    /**
     * Guide preview: tunes [channel] unless it already plays. The guide shows no banner, and the
     * controller is shared, so the preview holds the same single slot fullscreen would use.
     */
    fun previewTune(channel: LiveChannel) {
        if (!closed && !isLive(channel.id)) {
            recordActiveChannel(channel)
            controller.tune(channel)
        }
    }

    /** Guide preview released: frees the stream. Never called while the fullscreen player owns it. */
    fun stopPreview() {
        if (!closed) controller.stop()
    }

    /** Waits, for a few seconds at most, until the player has a surface to draw on again. */
    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun awaitVideoSurface(): Boolean {
        if (closed) return false
        val player = controller.player ?: return false
        if (player.surfaceSize.width > 0 && player.surfaceSize.height > 0) return true
        val attached = CompletableDeferred<Unit>()
        val listener = object : Player.Listener {
            override fun onSurfaceSizeChanged(width: Int, height: Int) {
                if (width > 0 && height > 0) attached.complete(Unit)
            }
        }
        player.addListener(listener)
        return try {
            if (player.surfaceSize.width > 0 && player.surfaceSize.height > 0) {
                true
            } else {
                withTimeoutOrNull(VIDEO_SURFACE_WAIT_MS) { attached.await() } != null && !closed
            }
        } finally {
            player.removeListener(listener)
        }
    }

    /** Draws the paused picture again on a new surface when the pause is still safely within the buffer. */
    fun redrawHeldPicture() {
        if (!closed) controller.redrawPausedFrame()
    }

    /** Plays the recording at [url] on the shared player. The live channel stops first, as a tune does. */
    fun playRecording(
        title: String,
        url: String,
        hls: Boolean,
        expiresAtMs: Long? = null,
        refresh: (suspend () -> RecordingPlayTarget?)? = null,
        capturedDurationMs: Long? = null,
    ) {
        if (closed) return
        cancelPending()
        clearGuideHistory()
        controller.playRecording(title, url, hls, expiresAtMs, refresh, capturedDurationMs)
    }

    /** Leaves a recording: the stream closes, so no preview or live tune keeps its slot. */
    fun closeRecording() {
        if (!closed) controller.stop()
    }

    /** Seeks the recording by [deltaMs]. Ignored while live. */
    fun seekRecording(deltaMs: Long) {
        if (!closed) controller.seekBy(deltaMs)
    }

    /** Play or pause on the recording. Ignored while live. */
    fun toggleRecording() {
        if (!closed) controller.togglePlayback()
    }

    /** The channel on screen now, or null when nothing is tuned. A new multi-view opens with it. */
    fun currentChannel(): LiveChannel? = liveStateChannel(controller.state.value)

    /**
     * The channel that was playing or previewing in the guide before [targetId] was focused, or
     * null when no other channel was active. Survives [stopPreview] on focus move and a subsequent
     * dwell preview of [targetId].
     */
    fun guideChannelBefore(targetId: Int): LiveChannel? =
        guideHistory.channelBefore(targetId = targetId, current = currentChannel())

    /** Clears remembered guide-preview history once multi-view, a recording, or a non-player destination takes over. */
    fun clearGuideHistory() {
        guideHistory.clear()
    }

    /**
     * Takes over [next], the controller a multi-view pool hands back, and releases the one it
     * replaces. The fullscreen player plays [next] from then on.
     */
    fun adopt(next: LivePlayerController) {
        if (closed) {
            next.release()
            return
        }
        val previous = controller
        controller = next
        liveStateChannel(next.state.value)?.let(::recordActiveChannel)
        previous.release()
    }

    /** Drops a pending debounced tune and typed digits, e.g. when the viewer leaves the player. */
    fun cancelPending() {
        cancelZap()
        numbers.clear()
        focusId = playingChannelId()
    }

    /** The channel the guide should put focus on: the one playing, else the one last pointed at. */
    fun lastShownChannelId(): String? = playingChannelId() ?: focusId

    /**
     * Every channel the viewer is on becomes the last channel's "previous" the next time the viewer moves
     * on. A channel that never starts (Tuning, Retrying, Error) still counts, so Last Channel returns to
     * the channel the viewer left even when the zapped-to stream fails.
     */
    suspend fun recordOnScreen(state: LiveState) {
        if (state is LiveState.Error && state.kind == LiveErrorKind.ChannelHidden) return
        liveStateChannel(state)?.let { channel -> lastChannels.record(channel.id.toString()) }
    }

    /** Releases the controller when the Live TV root leaves composition. Safe to call twice. */
    fun close() {
        if (closed) return
        closed = true
        cancelZap()
        numbers.clear()
        clearGuideHistory()
        controller.release()
    }

    private fun cancelZap() {
        navigator.cancel()
        zapPending = false
    }

    private fun play(channel: LiveChannel) {
        if (closed) return
        recordActiveChannel(channel)
        controller.tune(channel)
    }

    private fun recordActiveChannel(channel: LiveChannel) {
        guideHistory.record(channel)
    }

    private fun showPreview(channel: LiveChannel) {
        sequence += 1
        zapPreview = LiveZapPreview(channel = channel, sequence = sequence)
    }

    private fun isLive(channelId: Int): Boolean =
        when (val state = controller.state.value) {
            is LiveState.Tuning -> state.channel.id == channelId
            is LiveState.Playing -> state.channel.id == channelId
            is LiveState.Retrying -> state.channel.id == channelId
            LiveState.Idle, is LiveState.Error -> false
        }

    private fun playingChannelId(): String? = liveStateChannel(controller.state.value)?.id?.toString()
}

/**
 * Remembers the last two live channels tuned or previewed in the guide so a guide-focus ->
 * multi-view handoff can pair the focused channel with the previously playing/previewed one.
 */
internal class GuideChannelHistory {
    private var lastActiveChannel: LiveChannel? = null
    private var previousActiveChannel: LiveChannel? = null

    fun record(channel: LiveChannel) {
        val current = lastActiveChannel
        if (current != null && current.id != channel.id) {
            previousActiveChannel = current
        }
        lastActiveChannel = channel
    }

    fun channelBefore(targetId: Int, current: LiveChannel?): LiveChannel? =
        current?.takeIf { it.id != targetId }
            ?: lastActiveChannel?.takeIf { it.id != targetId }
            ?: previousActiveChannel?.takeIf { it.id != targetId }

    fun clear() {
        lastActiveChannel = null
        previousActiveChannel = null
    }
}

/**
 * Tracks the channel group active before the mini-guide opened so browsing groups in the mini-guide
 * can be undone when the mini-guide closes without choosing a channel.
 */
internal class MiniGuideGroupRestore {
    private var groupBeforeOpen: String? = null
    private var groupChanged: Boolean = false

    /** Records [groupId] as the group to restore if the mini-guide closes without choosing a channel. */
    fun onOpen(groupId: String, changedOnOpen: Boolean = false) {
        if (groupBeforeOpen == null) {
            groupBeforeOpen = groupId
            groupChanged = changedOnOpen
        }
    }

    /** Tracks whether the viewer has moved away from the saved group while the mini-guide is open. */
    fun onGroupSelected(groupId: String) {
        if (groupBeforeOpen != null) {
            groupChanged = groupId != groupBeforeOpen
        }
    }

    /** Clears the saved group because a channel was chosen, keeping the browsed group. */
    fun onChannelChosen() {
        groupBeforeOpen = null
        groupChanged = false
    }

    /**
     * Ends the mini-guide session without a channel choice and returns the group id to pass to
     * `onSelectGroup`, or null when the group does not need to be restored.
     */
    fun onClosedWithoutChoice(currentGroupId: String): String? {
        val target = groupBeforeOpen
        val changed = groupChanged
        groupBeforeOpen = null
        groupChanged = false
        return target?.takeIf { changed || it != currentGroupId }
    }
}

/** The channel a controller state is about, when it has one. */
private fun liveStateChannel(state: LiveState): LiveChannel? =
    when (state) {
        LiveState.Idle -> null
        is LiveState.Tuning -> state.channel
        is LiveState.Playing -> state.channel
        is LiveState.Retrying -> state.channel
        is LiveState.Error -> state.channel
    }

private fun ZapTarget.toLiveChannel(): LiveChannel? =
    channelId.toIntOrNull()?.let { id -> LiveChannel(id = id, name = name) }

/** The banner content for [channel] from the guide's cached catalog and programmes at [nowMs]. */
internal fun bannerContentFor(channel: LiveChannel, guide: GuideUiState, nowMs: Long): LiveBannerContent {
    val entity = guide.findChannel(channel.id.toString())
        ?: return LiveBannerContent(
            number = "",
            name = channel.name,
            logoUrl = null,
            nowTitle = null,
            nowProgress = null,
            nextTitle = null,
        )
    return liveBannerContent(entity, guide.programmesByChannel[channel.id].orEmpty(), nowMs)
}

private fun bannerContentForSpans(
    channel: LiveChannel,
    guide: GuideUiState,
    spans: List<LiveProgrammeSpan>,
    nowMs: Long,
): LiveBannerContent {
    val entity = guide.findChannel(channel.id.toString())
        ?: return LiveBannerContent(
            number = "",
            name = channel.name,
            logoUrl = null,
            nowTitle = null,
            nowProgress = null,
            nextTitle = null,
        )
    return liveBannerContentFromSpans(entity, spans, nowMs)
}

/**
 * The fullscreen player with its overlays: the number entry and banner (drawn by
 * [LivePlayerScreen]), the pause bar, and the mini-guide on Left.
 *
 * Keys are routed here, above the screen, and every key the player owns is consumed before the
 * screen sees it. That keeps the mini-guide's keys separate while it is open, and the keys
 * still reach the player after it closes: the screen requests focus only once, on entry.
 */
@Composable
@androidx.annotation.OptIn(UnstableApi::class)
@Suppress("DEPRECATION")
internal fun LiveTvPlayerHost(
    playback: LiveTvPlayback,
    guide: GuideUiState,
    nowUtcMs: Long,
    onOpenSearch: () -> Unit,
    onSelectGroup: (String) -> Unit,
    onBack: () -> Unit,
    onAddToMultiView: ((LiveChannel) -> Unit)? = null,
    onOpenRecordings: (() -> Unit)? = null,
    onOpenSports: (() -> Unit)? = null,
    onOpenPro: (() -> Unit)? = null,
    /** The recording on the player, or null for live. A recording takes every key, so the channel keys stay off it. */
    recording: RecordingPlayback? = null,
    castRegistrar: LiveTvCastPlayerRegistrar? = null,
    castLaunchId: String? = null,
    modifier: Modifier = Modifier,
    /** The caller's recordings, or null on a source that has none; then there is no record button. */
    recordings: RecordingsViewModel? = null,
    /** Whether the active source can record. */
    canRecord: Boolean = false,
    /** The outcome of a recording action, shown over the picture until the caller clears it. */
    recordingMessage: RecordingMessage? = null,
) {
    val session = playback.session
    val preferences: LiveTvPreferences = koinInject()
    val profileGate: LiveTvProfileGate = koinInject()
    val entitlements: Entitlements = koinInject()
    val remoteShortcutResolver: RemoteShortcutResolver = koinInject()
    val guideWindowLoader: GuideWindowLoader = koinInject()
    val availabilityHolder: LiveTvAvailabilityHolder = koinInject()
    val sessionProvider: SiloSessionProvider = koinInject()
    val sleepTimer: LiveSleepTimer = koinInject()
    val audioFxSettings: AudioFxSettings = koinInject()
    val sleepTimerState by sleepTimer.state.collectAsState()
    val optionScope = rememberCoroutineScope()
    val state by session.state.collectAsState()
    val aspectMode by preferences.liveAspectMode.collectAsState(initial = preferences.current.liveAspectMode)
    val matchFrameRatePref by preferences.matchFrameRate.collectAsState(initial = preferences.current.matchFrameRate)
    val savedShortcuts by preferences.remoteShortcuts.collectAsState(initial = preferences.current.remoteShortcuts)
    val isPro by entitlements.isPro.collectAsState()
    val hasFrameRateMatching = remember(entitlements, isPro) {
        entitlements.has(ProFeature.FRAME_RATE_MATCHING)
    }
    val effectiveMatchFrameRate = recording == null && matchFrameRatePref && hasFrameRateMatching
    val latestEffectiveMatchFrameRate by rememberUpdatedState(effectiveMatchFrameRate)
    val context = LocalContext.current
    val frameRateController = remember { LiveFrameRateController() }
    val mediaPlayer = session.player
    var videoFrameRate by remember(mediaPlayer) {
        mutableStateOf(mediaPlayer?.currentTracks?.let(::selectedVideoFrameRate))
    }
    // Measured-rate sampling for streams that declare no frame rate (most live MPEG-TS): the frame
    // metadata listener runs on the playback thread into this sampler, and the single completed
    // sample is handed to the main thread through the handler below.
    val frameRateSampler = remember { FrameRateTimestampSampler() }
    val frameRateMeasurementHandler = remember { Handler(Looper.getMainLooper()) }
    var frameRateMeasurementFailedForChannelId by remember { mutableStateOf<Int?>(null) }
    // Kept apart from the declared videoFrameRate, which track changes overwrite with null for
    // live MPEG-TS: a measured rate holds for its channel until the channel changes.
    var measuredFrameRate by remember(mediaPlayer) { mutableStateOf<Pair<Int, Float>?>(null) }
    val audioTracks by session.audioTracks.collectAsState()
    val isAutoAudio by session.isAutoAudio.collectAsState()
    val textTracks by session.textTracks.collectAsState()
    val lighterVersion by session.lighterVersion.collectAsState()
    val digits by playback.digits.collectAsState()
    var miniGuideOpen by remember { mutableStateOf(false) }
    var sleepTimerPickerOpen by remember { mutableStateOf(false) }
    var sleepTimerOpenedFromMiniGuide by remember { mutableStateOf(false) }
    var sleepTimerFocusTick by remember { mutableIntStateOf(0) }
    var audioPickerOpen by remember { mutableStateOf(false) }
    var audioOpenedFromMiniGuide by remember { mutableStateOf(false) }
    var audioFocusTick by remember { mutableIntStateOf(0) }
    var subtitlePickerOpen by remember { mutableStateOf(false) }
    var subtitlesOpenedFromMiniGuide by remember { mutableStateOf(false) }
    var subtitlesFocusTick by remember { mutableIntStateOf(0) }
    var picturePickerOpen by remember { mutableStateOf(false) }
    var pictureOpenedFromMiniGuide by remember { mutableStateOf(false) }
    var pictureFocusTick by remember { mutableIntStateOf(0) }
    var addToListChannel by remember { mutableStateOf<LiveChannelEntity?>(null) }
    var addToListOpenedFromMiniGuide by remember { mutableStateOf(false) }
    var addToListFocusTick by remember { mutableIntStateOf(0) }
    var showProFallback by remember { mutableStateOf(false) }
    var recordingOverlayTick by remember { mutableIntStateOf(0) }
    val warningKeyGuard = remember { SleepTimerWarningKeyGuard() }
    val hostFocus = remember { FocusRequester() }
    val tryAgainFocus = remember { FocusRequester() }
    val latestGuide by rememberUpdatedState(guide)
    val latestOnSelectGroup by rememberUpdatedState(onSelectGroup)
    val latestOnBack by rememberUpdatedState(onBack)
    val miniGuideGroupRestore = remember { MiniGuideGroupRestore() }
    fun openMiniGuide(
        groupBefore: String = latestGuide.selectedGroupId,
        changedOnOpen: Boolean = false,
    ) {
        if (!miniGuideOpen) {
            miniGuideGroupRestore.onOpen(groupBefore, changedOnOpen = changedOnOpen)
        }
        miniGuideOpen = true
    }
    fun closeMiniGuide(restoreGroup: Boolean) {
        miniGuideOpen = false
        if (restoreGroup) {
            miniGuideGroupRestore.onClosedWithoutChoice(latestGuide.selectedGroupId)?.let { previousGroup ->
                latestOnSelectGroup(previousGroup)
            }
        } else {
            miniGuideGroupRestore.onChannelChosen()
        }
    }
    val castErrorMessages = rememberLiveCastErrorMessages()
    val actionableError = recording == null && livePlayerOverlay(state).retriable()

    val timeshiftMode = rememberTimeshiftMode(session.timeshift)
    val behindLive = timeshiftMode is LiveTimeshiftMode.BehindLive
    val switchingFrozenAtMs = remember(timeshiftMode is LiveTimeshiftMode.Switching) { epochClockMs() }
    var pauseBarTimedOut by remember { mutableStateOf(false) }
    var pauseBarTick by remember { mutableIntStateOf(0) }
    var requestedPauseBarButton by remember { mutableStateOf<LivePauseBarButton?>(null) }
    var pauseNotice by remember { mutableStateOf<LiveTimeshiftEvent?>(null) }
    // The key whose last press acted once. Its auto-repeats and release are dropped until the next press.
    var spentKeyCode by remember { mutableStateOf<Int?>(null) }
    val seekBackFocus = remember { FocusRequester() }
    val playPauseFocus = remember { FocusRequester() }
    val seekForwardFocus = remember { FocusRequester() }
    val goLiveFocus = remember { FocusRequester() }
    val recordFocus = remember { FocusRequester() }
    val audioFocus = remember { FocusRequester() }
    val subtitlesFocus = remember { FocusRequester() }
    val fullQualityFocus = remember { FocusRequester() }
    val onScreenChannel = if (recording == null) liveStateChannel(state) else null
    val pauseBarVisible = onScreenChannel != null &&
        !playback.zapPending &&
        (timeshiftMode is LiveTimeshiftMode.Switching ||
            timeshiftMode is LiveTimeshiftMode.Paused ||
            (behindLive && !pauseBarTimedOut))
    val profileAccess by profileGate.access.collectAsState()
    val recordVisible = recordings != null && isRecordButtonVisible(
        channelId = onScreenChannel?.id,
        canRecord = canRecord,
        playingRecording = recording != null,
        profileAllowed = profileAccess == LiveTvProfileAccess.Allowed,
        channelHidden = (state as? LiveState.Error)?.kind == LiveErrorKind.ChannelHidden,
    )
    val subtitlesVisible = recording == null && textTracks.isNotEmpty()
    val fullQualityVisible = recording == null && lighterVersion
    val focusedPauseBarButton = requestedPauseBarButton?.takeIf { button ->
        pauseBarVisible && when (button) {
            LivePauseBarButton.Record -> recordVisible
            LivePauseBarButton.Subtitles -> subtitlesVisible
            LivePauseBarButton.FullQuality -> fullQualityVisible
            LivePauseBarButton.SeekBack,
            LivePauseBarButton.PlayPause,
            LivePauseBarButton.SeekForward,
            LivePauseBarButton.GoLive,
            LivePauseBarButton.Audio,
            -> true
        }
    }
    var recordDialog by remember { mutableStateOf<LiveRecordDialog?>(null) }
    // The OK key held down on a pause bar button that opens a dialog (Record, Audio or Subtitles).
    // It acts on release: a dialog opened on the press would take the same release as a click on its first row.
    var pauseBarKeyDown by remember { mutableStateOf<Pair<Int, LivePauseBarButton>?>(null) }
    var miniGuideOnRecord by remember { mutableStateOf(false) }
    var recordRowFocusTick by remember { mutableIntStateOf(0) }
    var recordRowPressed by remember { mutableStateOf(false) }
    var recordLookupFromMiniGuide by remember { mutableStateOf(false) }
    val lostPause = (timeshiftMode as? LiveTimeshiftMode.Lost)?.takeUnless { playback.zapPending }

    fun showPauseBar() {
        pauseBarTimedOut = false
        pauseBarTick++
    }

    fun focusPlayPauseIfBarWillShow() {
        requestedPauseBarButton = if (onScreenChannel != null &&
            !playback.zapPending &&
            session.timeshift.value.toMode().hasRunningBehindTime()
        ) {
            LivePauseBarButton.PlayPause
        } else {
            null
        }
    }

    // Built here, outside any condition, because the overlays that take it come and go.
    val seekBackFromPauseBar: () -> Unit = {
        session.seekLive(-LIVE_SEEK_STEP_MS)
        showPauseBar()
    }
    val playPauseFromPauseBar: () -> Unit = {
        when (session.timeshift.value) {
            LiveTimeshift.Live, is LiveTimeshift.BehindLive -> session.pauseLive()
            is LiveTimeshift.Switching, is LiveTimeshift.Paused -> session.resumeLive()
            is LiveTimeshift.Lost -> session.goLive()
            LiveTimeshift.Unavailable -> Unit
        }
        showPauseBar()
        focusPlayPauseIfBarWillShow()
    }
    val seekForwardFromPauseBar: () -> Unit = {
        session.seekLive(LIVE_SEEK_STEP_MS)
        showPauseBar()
    }
    val goLive: () -> Unit = {
        requestedPauseBarButton = null
        session.goLive()
    }
    val openAudioFromPauseBar: () -> Unit = {
        requestedPauseBarButton = LivePauseBarButton.Audio
        showPauseBar()
        audioPickerOpen = true
    }
    val openSubtitlesFromPauseBar: () -> Unit = {
        if (subtitlesVisible) {
            requestedPauseBarButton = LivePauseBarButton.Subtitles
            showPauseBar()
            subtitlePickerOpen = true
        }
    }
    val playFullQuality: () -> Unit = {
        requestedPauseBarButton = null
        session.playFullQuality()
    }

    val pauseBarDialogOpen = recordDialog != null || audioPickerOpen || subtitlePickerOpen
    LaunchedEffect(behindLive, pauseBarTick) {
        pauseBarTimedOut = false
    }
    LaunchedEffect(behindLive, pauseBarTick, pauseBarTimedOut, pauseBarDialogOpen) {
        // The bar waits under a dialog opened from it, so Back or a choice returns to its button.
        if (behindLive && !pauseBarTimedOut && !pauseBarDialogOpen) {
            delay(LIVE_PAUSE_BAR_TIMEOUT_MS)
            pauseBarTimedOut = true
        }
    }
    LaunchedEffect(
        pauseBarVisible,
        timeshiftMode,
        requestedPauseBarButton,
        pauseBarTimedOut,
        playback.zapPending,
        onScreenChannel != null,
    ) {
        if (!pauseBarVisible && requestedPauseBarButton != null) {
            // Keep a Play/Pause focus request only while timeshift has already moved off live and
            // timeshiftMode is catching up to compose the bar; drop it for timeouts, zaps or failures.
            val barPending = onScreenChannel != null &&
                !playback.zapPending &&
                when (session.timeshift.value.toMode()) {
                    is LiveTimeshiftMode.Switching,
                    LiveTimeshiftMode.Paused,
                    -> true
                    LiveTimeshiftMode.BehindLive -> !pauseBarTimedOut
                    LiveTimeshiftMode.Unavailable,
                    LiveTimeshiftMode.Live,
                    is LiveTimeshiftMode.Lost,
                    -> false
                }
            if (!barPending) {
                requestedPauseBarButton = null
            }
        }
    }
    LaunchedEffect(recordVisible) {
        if (!recordVisible) {
            if (requestedPauseBarButton == LivePauseBarButton.Record) {
                requestedPauseBarButton = null
            }
            recordDialog = null
        }
    }
    LaunchedEffect(subtitlesVisible) {
        if (!subtitlesVisible) {
            if (requestedPauseBarButton == LivePauseBarButton.Subtitles) {
                requestedPauseBarButton = null
            }
            subtitlePickerOpen = false
        }
    }
    LaunchedEffect(fullQualityVisible) {
        if (!fullQualityVisible && requestedPauseBarButton == LivePauseBarButton.FullQuality) {
            requestedPauseBarButton = null
        }
    }
    LaunchedEffect(recordDialog != null) {
        if (recordDialog == null && recordRowPressed) {
            recordRowPressed = false
            if (miniGuideOpen) recordRowFocusTick++
        }
    }
    val latestOnScreenChannelId by rememberUpdatedState(onScreenChannel?.id)
    val latestZapPending by rememberUpdatedState(playback.zapPending)
    val latestRecordVisible by rememberUpdatedState(recordVisible)
    val latestRecordings by rememberUpdatedState(recordings)
    val programmeLookup = remember(optionScope, guideWindowLoader) {
        PlayerProgrammeLookup(
            scope = optionScope,
            findProgrammes = { channelId, nowMs ->
                (guideWindowLoader.window(nowMs, listOf(channelId)) as? GuideWindowLoad.Loaded)
                    ?.programmesByChannelId
                    ?.get(channelId)
                    .orEmpty()
            },
            isChannelStillCurrent = { id ->
                !latestZapPending &&
                    latestRecordVisible &&
                    latestOnScreenChannelId == id &&
                    profileGate.isAllowedNow()
            },
            onSchedule = { request ->
                recordLookupFromMiniGuide = false
                latestRecordings?.schedule(request)
            },
            onNoProgramme = { channelId, channelName ->
                val fromMiniGuide = recordLookupFromMiniGuide
                recordLookupFromMiniGuide = false
                if (!fromMiniGuide || miniGuideOpen) {
                    recordDialog = LiveRecordDialog.ChooseDuration(
                        channelId = channelId,
                        channelName = channelName,
                    )
                }
            },
            clockMs = epochClockMs,
        )
    }
    LaunchedEffect(onScreenChannel?.id, playback.zapPending, recordVisible) {
        if (!recordVisible || playback.zapPending || programmeLookup.searchingChannelId.value != onScreenChannel?.id) {
            recordLookupFromMiniGuide = false
            programmeLookup.cancel()
        }
    }
    DisposableEffect(programmeLookup) {
        onDispose { programmeLookup.cancel() }
    }
    LaunchedEffect(miniGuideOpen) {
        if (!miniGuideOpen) {
            if (recordLookupFromMiniGuide) {
                recordLookupFromMiniGuide = false
                programmeLookup.cancel()
            }
            miniGuideOnRecord = false
            recordRowPressed = false
            recordRowFocusTick = 0
            audioOpenedFromMiniGuide = false
            audioFocusTick = 0
            subtitlesOpenedFromMiniGuide = false
            subtitlesFocusTick = 0
            pictureOpenedFromMiniGuide = false
            pictureFocusTick = 0
            sleepTimerOpenedFromMiniGuide = false
            sleepTimerFocusTick = 0
            addToListOpenedFromMiniGuide = false
            addToListFocusTick = 0
        }
    }
    LaunchedEffect(audioPickerOpen) {
        if (!audioPickerOpen && audioOpenedFromMiniGuide) {
            audioOpenedFromMiniGuide = false
            if (miniGuideOpen) audioFocusTick++
        }
    }
    LaunchedEffect(subtitlePickerOpen) {
        if (!subtitlePickerOpen && subtitlesOpenedFromMiniGuide) {
            subtitlesOpenedFromMiniGuide = false
            if (miniGuideOpen) subtitlesFocusTick++
        }
    }
    LaunchedEffect(picturePickerOpen) {
        if (!picturePickerOpen && pictureOpenedFromMiniGuide) {
            pictureOpenedFromMiniGuide = false
            if (miniGuideOpen) pictureFocusTick++
        }
    }
    LaunchedEffect(sleepTimerPickerOpen) {
        if (!sleepTimerPickerOpen && sleepTimerOpenedFromMiniGuide) {
            sleepTimerOpenedFromMiniGuide = false
            if (miniGuideOpen) sleepTimerFocusTick++
        }
    }
    LaunchedEffect(addToListChannel != null) {
        if (addToListChannel == null && addToListOpenedFromMiniGuide) {
            addToListOpenedFromMiniGuide = false
            if (miniGuideOpen) addToListFocusTick++
        }
    }
    LaunchedEffect(recording != null) {
        if (recording != null) {
            sleepTimerPickerOpen = false
        }
    }
    DisposableEffect(warningKeyGuard) {
        onDispose { warningKeyGuard.reset() }
    }
    if (recordings != null && recording == null && canRecord) {
        val availabilityKey by remember(availabilityHolder, sessionProvider, profileGate) {
            recordingsAvailabilitySignal(
                availability = availabilityHolder.availability,
                sessionSignals = sessionProvider.sessionSignals,
                profileAccess = profileGate.access,
            )
        }.collectAsState(initial = null)
        LiveRecordRefresh(
            channelId = onScreenChannel?.id,
            availabilityKey = availabilityKey,
            onRefresh = recordings::refresh,
        )
    }

    /** The record button or key. Everything is read now, so a press acts on what is on air at this moment. */
    fun pressRecord(fromMiniGuideRow: Boolean = false) {
        recordRowPressed = fromMiniGuideRow
        val viewModel = recordings ?: return
        val channel = onScreenChannel ?: return
        // During a channel change the banner already names the next channel, so a press would be ambiguous.
        if (!recordVisible || playback.zapPending || recordDialog != null || !profileGate.isAllowedNow()) return
        if (programmeLookup.isRunning) return
        val press = recordPressFor(
            state = viewModel.state.value,
            channelId = channel.id,
            programmes = latestGuide.programmesByChannel[channel.id].orEmpty(),
            padding = preferences.current.recordingPadding,
            nowMs = epochClockMs(),
        )
        when (press) {
            RecordPress.Ignored -> Unit
            is RecordPress.Create -> viewModel.schedule(press.request)
            RecordPress.FindProgramme -> {
                val channelName = channel.name.ifBlank {
                    latestGuide.findChannel(channel.id.toString())?.name.orEmpty()
                }
                if (programmeLookup.start(
                        channelId = channel.id,
                        channelName = channelName,
                        padding = preferences.current.recordingPadding,
                        paddingSupported = viewModel.state.value.canPadRecordings,
                    )
                ) {
                    recordLookupFromMiniGuide = fromMiniGuideRow
                }
            }
            is RecordPress.ManageRunning -> recordDialog = LiveRecordDialog.Running(
                recording = press.recording,
                canStop = viewModel.state.value.canStopRecordings,
            )
            is RecordPress.ManageScheduled ->
                recordDialog = LiveRecordDialog.Confirm(RecordingConfirmKind.CancelScheduled, press.recording)
        }
    }

    if (castRegistrar != null && recording == null) {
        val launchId = castLaunchId
        DisposableEffect(castRegistrar, playback, launchId, castErrorMessages) {
            val handle = object : LiveTvCastPlayerHandle {
                override val castLaunchId: String? = launchId

                override fun play() {
                    val errorState = playback.controller.state.value as? LiveState.Error
                    val failedChannel = errorState?.channel?.takeUnless { errorState.kind == LiveErrorKind.ChannelHidden }
                    if (failedChannel != null) {
                        playback.enter(failedChannel)
                    } else if (errorState == null) {
                        when (playback.session.timeshift.value) {
                            LiveTimeshift.Unavailable -> playback.controller.player?.play()
                            else -> if (!goLiveIfLost()) playback.session.resumeLive()
                        }
                    }
                }

                override fun pause() {
                    when (playback.session.timeshift.value) {
                        LiveTimeshift.Unavailable -> playback.controller.player?.pause()
                        else -> playback.session.pauseLive()
                    }
                }

                override fun playPause() {
                    if (playback.session.timeshift.value == LiveTimeshift.Unavailable) {
                        val player = playback.controller.player ?: return
                        if (player.playWhenReady) player.pause() else player.play()
                    } else if (!goLiveIfLost()) {
                        playback.session.toggleLive()
                    }
                }

                /** A lost pause has nothing to resume, so Play means live, as it does on the remote. */
                private fun goLiveIfLost(): Boolean {
                    if (playback.session.timeshift.value !is LiveTimeshift.Lost) return false
                    playback.session.goLive()
                    return true
                }

                override fun stop() {
                    sleepTimer.onPlaybackEnded()
                    latestOnBack()
                }

                override fun zapNext() {
                    playback.zap(ZapDirection.UP)
                }

                override fun currentVolume(): Double? =
                    playback.controller.player?.volume?.toDouble()

                override fun setVolume(volume: Double) {
                    playback.controller.player?.volume = volume.toFloat().coerceIn(0f, 1f)
                }

                override fun snapshot(): LiveTvCastStateSnapshot =
                    liveCastStateSnapshot(
                        state = playback.controller.state.value,
                        mediaPlayer = playback.controller.player,
                        guide = latestGuide,
                        errorMessages = castErrorMessages,
                    )

                override fun onStaleCastLaunch() {
                    latestOnBack()
                }
            }
            val registration = castRegistrar.register(handle)
            onDispose { registration.close() }
        }
    }
    // The mini-guide's "Add to multi-view" row exists only when the device can show two tiles (the caller decides).
    // The action is built by a local function so its lambda is not created inside a conditional expression: a
    // lambda built there sits behind that condition in the compiler's memoization slots, and the callback turns
    // on and off as the capability changes while the player stays composed.
    fun addToMultiViewAction(add: (LiveChannel) -> Unit): (String) -> Unit = { channelId ->
        val id = channelId.toIntOrNull()
        if (id != null) add(LiveChannel(id = id, name = guide.findChannel(channelId)?.name.orEmpty()))
    }
    val addToMultiView: ((String) -> Unit)? = onAddToMultiView?.let { add -> addToMultiViewAction(add) }
    val addToListAction: (String) -> Unit = { channelId ->
        val target = guide.findChannel(channelId)
        if (target != null) {
            if (!entitlements.has(ProFeature.MULTIPLE_FAVORITES)) {
                closeMiniGuide(restoreGroup = true)
                if (onOpenPro != null) onOpenPro() else showProFallback = true
            } else {
                addToListOpenedFromMiniGuide = true
                addToListChannel = target
            }
        }
    }
    val onAddToList: ((String) -> Unit)? = if (recording == null) addToListAction else null
    val openAudioAction: () -> Unit = {
        audioOpenedFromMiniGuide = true
        audioPickerOpen = true
    }
    val onOpenAudio: (() -> Unit)? = if (recording == null) openAudioAction else null
    val openSubtitlesAction: () -> Unit = {
        subtitlesOpenedFromMiniGuide = true
        subtitlePickerOpen = true
    }
    val onOpenSubtitles: (() -> Unit)? = if (subtitlesVisible) openSubtitlesAction else null
    val openPictureAction: () -> Unit = {
        pictureOpenedFromMiniGuide = true
        picturePickerOpen = true
    }
    val onOpenPicture: (() -> Unit)? = if (recording == null) openPictureAction else null
    val openSleepTimerAction: () -> Unit = {
        sleepTimerOpenedFromMiniGuide = true
        sleepTimerPickerOpen = true
    }
    val onOpenSleepTimer: (() -> Unit)? =
        if (shouldOfferSleepTimer(playingRecording = recording != null)) openSleepTimerAction else null
    val sleepTimerDetail = if (shouldOfferSleepTimer(playingRecording = recording != null)) {
        rememberSleepTimerReadout(
            state = sleepTimerState,
            nowElapsedMs = sleepTimer::nowElapsedMs,
            visible = miniGuideOpen,
        )
    } else {
        null
    }

    DisposableEffect(context) {
        frameRateController.attach(context)
        onDispose {
            frameRateMeasurementHandler.removeCallbacksAndMessages(null)
            frameRateController.restore()
        }
    }
    DisposableEffect(mediaPlayer) {
        val player = mediaPlayer ?: return@DisposableEffect onDispose {}
        videoFrameRate = selectedVideoFrameRate(player.currentTracks)
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                videoFrameRate = selectedVideoFrameRate(tracks)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                selectedVideoFrameRate(player.currentTracks)?.let { fps ->
                    videoFrameRate = fps
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    selectedVideoFrameRate(player.currentTracks)?.let { fps ->
                        videoFrameRate = fps
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    val currentChannelId = if (recording == null) liveStateChannel(state)?.id else null
    val watchedProgrammes = rememberWatchedProgrammeSpans(
        channelId = currentChannelId,
        programmes = currentChannelId?.let { guide.programmesByChannel[it] }.orEmpty(),
        nowUtcMs = nowUtcMs,
    )

    LaunchedEffect(session.timeshiftEvents, currentChannelId) {
        pauseNotice = null
        session.timeshiftEvents.collectLatest { event ->
            if (event == LiveTimeshiftEvent.PauseFailed) {
                requestedPauseBarButton = null
            }
            pauseNotice = event
            delay(LIVE_PAUSE_MESSAGE_TIMEOUT_MS)
            pauseNotice = null
        }
    }
    val playingChannelId = if (recording == null) (state as? LiveState.Playing)?.channel?.id else null
    val latestPlayingChannelId by rememberUpdatedState(playingChannelId)

    // A failed measurement is retried when the channel is tuned again.
    LaunchedEffect(playingChannelId) { frameRateMeasurementFailedForChannelId = null }
    val measuredForPlayingChannel = measuredFrameRate?.takeIf { it.first == playingChannelId }?.second
    val effectiveFrameRate = videoFrameRate ?: measuredForPlayingChannel

    // When match-frame-rate is effective but the selected track declares no frame rate (the norm
    // for live MPEG-TS), measure it once per channel from decoded frames. The listener runs on the
    // playback thread and only buffers each rendered frame's timestamp with the decoder's output
    // frame count; the completed sample is posted to the main thread, which computes the snapped
    // rate. A declared rate always wins.
    DisposableEffect(
        mediaPlayer,
        playingChannelId,
        effectiveMatchFrameRate,
        recording,
        videoFrameRate == null,
        measuredForPlayingChannel == null,
    ) {
        if (recording != null || playingChannelId == null || !effectiveMatchFrameRate ||
            videoFrameRate != null || measuredForPlayingChannel != null ||
            frameRateMeasurementFailedForChannelId == playingChannelId
        ) {
            return@DisposableEffect onDispose {}
        }
        val exoPlayer = mediaPlayer as? ExoPlayer ?: return@DisposableEffect onDispose {}
        val channelId = playingChannelId
        // ExoPlayer may only be called on the main thread, so the decoder counters object is
        // captured here and on each video renderer enable; its fields are updated on the playback
        // thread, where the frame listener below reads them.
        val decoderCounters = AtomicReference<DecoderCounters?>(exoPlayer.videoDecoderCounters)
        val analyticsListener = object : AnalyticsListener {
            override fun onVideoEnabled(eventTime: AnalyticsListener.EventTime, counters: DecoderCounters) {
                decoderCounters.set(counters)
            }
        }
        var metadataListener: VideoFrameMetadataListener? = null
        val listener = object : VideoFrameMetadataListener {
            override fun onVideoFrameAboutToBeRendered(
                presentationTimeUs: Long,
                releaseTimeNs: Long,
                format: Format,
                mediaFormat: MediaFormat?,
            ) {
                val counters = decoderCounters.get() ?: return
                counters.ensureUpdated()
                val outputFrames = counters.renderedOutputBufferCount.toLong() +
                    counters.skippedOutputBufferCount + counters.droppedBufferCount
                val sample = frameRateSampler.offer(presentationTimeUs, outputFrames) ?: return
                frameRateMeasurementHandler.post {
                    metadataListener?.let { exoPlayer.clearVideoFrameMetadataListener(it) }
                    if (latestPlayingChannelId != channelId) return@post
                    val measuredFps = estimateFrameRateFromSample(sample)
                    if (measuredFps != null) {
                        measuredFrameRate = channelId to measuredFps
                        Log.i(LIVE_FRAME_RATE_LOG_TAG, "Channel $channelId: measured $measuredFps fps from decoded frames")
                    } else {
                        frameRateMeasurementFailedForChannelId = channelId
                    }
                }
            }
        }
        metadataListener = listener
        frameRateSampler.reset()
        exoPlayer.addAnalyticsListener(analyticsListener)
        exoPlayer.setVideoFrameMetadataListener(listener)
        onDispose {
            frameRateMeasurementHandler.removeCallbacksAndMessages(null)
            exoPlayer.clearVideoFrameMetadataListener(listener)
            exoPlayer.removeAnalyticsListener(analyticsListener)
        }
    }

    // If Pro ends while playing, keep the current stream uninterrupted and restore the original
    // display mode on the next channel change (or when leaving live playback above).
    LaunchedEffect(currentChannelId, recording) {
        if (currentChannelId != null && !latestEffectiveMatchFrameRate) {
            frameRateController.restore()
        }
    }

    LaunchedEffect(
        playingChannelId,
        effectiveFrameRate,
        effectiveMatchFrameRate,
        recording,
        frameRateMeasurementFailedForChannelId,
    ) {
        if (recording != null || playingChannelId == null || !effectiveMatchFrameRate) return@LaunchedEffect
        val initialFps = effectiveFrameRate
        if (initialFps == null) {
            // No declared rate yet: stay silent while measurement is still sampling, and only
            // restore the original display mode once measurement has finished without a usable value.
            if (frameRateMeasurementFailedForChannelId == playingChannelId) {
                Log.i(LIVE_FRAME_RATE_LOG_TAG, "Channel $playingChannelId: stream frame rate unknown, restoring display mode")
                frameRateController.restore()
            }
            return@LaunchedEffect
        }
        delay(FRAME_RATE_MATCH_DEBOUNCE_MS)
        if (!latestEffectiveMatchFrameRate) return@LaunchedEffect
        val latestFps = mediaPlayer?.currentTracks?.let(::selectedVideoFrameRate) ?: initialFps
        frameRateController.applyForFrameRate(latestFps)
    }

    LaunchedEffect(state) { playback.recordOnScreen(state) }
    // Not tied to the track list: a sound switch can make the player publish it again.
    LaunchedEffect(currentChannelId, recording != null) {
        audioPickerOpen = false
        subtitlePickerOpen = false
        requestedPauseBarButton = null
        pauseBarKeyDown = null
    }
    LaunchedEffect(
        miniGuideOpen,
        sleepTimerPickerOpen,
        audioPickerOpen,
        subtitlePickerOpen,
        picturePickerOpen,
        addToListChannel,
        showProFallback,
        actionableError,
        focusedPauseBarButton,
        recordDialog != null,
        lostPause != null,
    ) {
        if (recordDialog != null) return@LaunchedEffect
        if (!miniGuideOpen &&
            !sleepTimerPickerOpen &&
            !audioPickerOpen &&
            !subtitlePickerOpen &&
            !picturePickerOpen &&
            addToListChannel == null &&
            !showProFallback
        ) {
            when {
                lostPause != null || focusedPauseBarButton == LivePauseBarButton.GoLive ->
                    requestFocusWhenAttached { goLiveFocus }
                actionableError ->
                    requestFocusWhenAttached { tryAgainFocus }
                focusedPauseBarButton == LivePauseBarButton.SeekBack ->
                    requestFocusWhenAttached { seekBackFocus }
                focusedPauseBarButton == LivePauseBarButton.PlayPause ->
                    requestFocusWhenAttached { playPauseFocus }
                focusedPauseBarButton == LivePauseBarButton.SeekForward ->
                    requestFocusWhenAttached { seekForwardFocus }
                focusedPauseBarButton == LivePauseBarButton.Record ->
                    requestFocusWhenAttached { recordFocus }
                focusedPauseBarButton == LivePauseBarButton.Audio ->
                    requestFocusWhenAttached { audioFocus }
                focusedPauseBarButton == LivePauseBarButton.Subtitles ->
                    requestFocusWhenAttached { subtitlesFocus }
                focusedPauseBarButton == LivePauseBarButton.FullQuality ->
                    requestFocusWhenAttached { fullQualityFocus }
                else -> requestFocusWhenAttached { hostFocus }
            }
        }
    }

    val shortcutHandler = rememberRemoteShortcutKeyHandler(
        resolver = remoteShortcutResolver,
        savedAssignments = savedShortcuts,
        onAction = { action ->
            when (action) {
                RemoteAction.FAVORITES -> {
                    // The mini-guide stays out of reach until the channel is back at live.
                    if (!session.timeshift.value.isAwayFromLive()) {
                        val groupBefore = latestGuide.selectedGroupId
                        onSelectGroup(ChannelGroupIds.FAVORITES)
                        openMiniGuide(
                            groupBefore = groupBefore,
                            changedOnOpen = groupBefore != ChannelGroupIds.FAVORITES,
                        )
                    }
                }
                RemoteAction.RECORDINGS -> onOpenRecordings?.invoke()
                RemoteAction.SPORTS -> onOpenSports?.invoke()
                RemoteAction.MULTI_VIEW -> {
                    if (!entitlements.has(ProFeature.MULTI_VIEW)) {
                        if (onOpenPro != null) onOpenPro() else showProFallback = true
                    } else {
                        playback.currentChannel()?.let { channel -> onAddToMultiView?.invoke(channel) }
                    }
                }
                RemoteAction.LAST_CHANNEL -> playback.flipToLastChannel()
                RemoteAction.AUDIO_TRACK -> {
                    if (recording == null) {
                        closeMiniGuide(restoreGroup = true)
                        audioPickerOpen = true
                    }
                }
                RemoteAction.DEFAULT, RemoteAction.NONE -> Unit
            }
        },
        onShortDefaultFallback = { keyCode ->
            if (keyCode == LiveKeyMap.KEYCODE_0 || keyCode == LiveKeyMap.KEYCODE_NUMPAD_0) {
                playback.digit(0)
            }
        },
    )

    LaunchedEffect(
        miniGuideOpen,
        sleepTimerPickerOpen,
        audioPickerOpen,
        subtitlePickerOpen,
        picturePickerOpen,
        addToListChannel,
        showProFallback,
        recordDialog != null,
        recording,
    ) {
        if (miniGuideOpen ||
            sleepTimerPickerOpen ||
            recordDialog != null ||
            audioPickerOpen ||
            subtitlePickerOpen ||
            picturePickerOpen ||
            addToListChannel != null ||
            showProFallback ||
            recording != null
        ) {
            shortcutHandler.cancel()
        }
    }

    var exitRequested by remember { mutableStateOf(false) }
    // The viewer chose to leave with the TV's own remote: hand control back to the TV first so
    // the screen they return to is not covered by the standby overlay. Remote Stop/stale launches
    // keep calling latestOnBack() directly.
    val leavePlayerOnTv = {
        if (!exitRequested) {
            exitRequested = true
            if (recording == null) castRegistrar?.returnControlToTv()
        }
        latestOnBack()
    }

    // The one Back path for the player. It runs from the dispatcher (targetSdk 36 routes Back there
    // before key events), so the key handler below only consumes the Back key.
    LiveTvBackHandler(
        enabled = true,
        reattachKey = null,
    ) {
        when {
            recordDialog != null -> { recordDialog = null }
            showProFallback -> { showProFallback = false }
            addToListChannel != null -> { addToListChannel = null }
            sleepTimerPickerOpen -> { sleepTimerPickerOpen = false }
            picturePickerOpen -> { picturePickerOpen = false }
            subtitlePickerOpen -> { subtitlePickerOpen = false }
            audioPickerOpen -> { audioPickerOpen = false }
            miniGuideOpen -> { closeMiniGuide(restoreGroup = true) }
            else -> {
                val outcome = livePlayerKeyOutcome(
                    keyCode = LIVE_PLAYER_KEYCODE_BACK,
                    digitsPending = digits.isNotEmpty(),
                    timeshift = session.timeshift.value,
                    pauseBarVisible = pauseBarVisible,
                    focusedPauseBarButton = focusedPauseBarButton,
                    recordVisible = recordVisible,
                    subtitlesVisible = subtitlesVisible,
                    fullQualityVisible = fullQualityVisible,
                )
                when (outcome) {
                    LivePlayerKeyOutcome.CancelNumber -> playback.cancelNumber()
                    is LivePlayerKeyOutcome.FocusPauseBar -> {
                        requestedPauseBarButton = outcome.button
                        showPauseBar()
                    }
                    LivePlayerKeyOutcome.LeavePauseBar -> {
                        requestedPauseBarButton = null
                        showPauseBar()
                    }
                    LivePlayerKeyOutcome.HidePauseBar -> {
                        requestedPauseBarButton = null
                        pauseBarTimedOut = true
                    }
                    else -> leavePlayerOnTv()
                }
            }
        }
    }

    val miniGuideDialogOpen = recordDialog != null ||
        sleepTimerPickerOpen ||
        audioPickerOpen ||
        subtitlePickerOpen ||
        picturePickerOpen ||
        addToListChannel != null
    val otherPanelOpen = miniGuideOpen ||
        miniGuideDialogOpen ||
        showProFallback
    val sleepWarningVisible = isSleepTimerWarningVisible(sleepTimerState, playingRecording = recording != null)
    val sleepWarningInteractive = isSleepTimerWarningInteractive(
        state = sleepTimerState,
        playingRecording = recording != null,
        otherPanelOpen = otherPanelOpen,
    )

    fun onKey(event: KeyEvent): Boolean {
        val keyCode = event.nativeKeyEvent.keyCode
        // Back is LiveTvBackHandler's: consuming the key here stops the mini-guide's and the
        // screen's own Back handling from running a second time for the same press.
        if (event.type == KeyEventType.KeyDown && keyCode == LIVE_PLAYER_KEYCODE_BACK) return true
        if (recording != null) {
            if (event.type != KeyEventType.KeyDown) return false
            if (isSystemVolumeKey(keyCode)) return false
            recordingOverlayTick++
            when (val action = recordingPlayerAction(keyCode)) {
                is RecordingPlayerAction.Seek -> playback.seekRecording(action.deltaMs)
                RecordingPlayerAction.TogglePlayback -> playback.toggleRecording()
                null -> Unit
            }
            return true
        }
        val isRepeat = event.nativeKeyEvent.repeatCount > 0
        val warningAction = warningKeyGuard.onKeyEvent(
            keyCode = keyCode,
            isKeyDown = event.type == KeyEventType.KeyDown,
            isKeyUp = event.type == KeyEventType.KeyUp,
            isRepeat = isRepeat,
            warningInteractive = sleepWarningInteractive,
        )
        when (warningAction) {
            SleepTimerWarningKeyOutcome.KeepWatching -> {
                spentKeyCode = null
                pauseBarKeyDown = null
                sleepTimer.keepWatching()
                return true
            }
            SleepTimerWarningKeyOutcome.Consume -> return true
            SleepTimerWarningKeyOutcome.PassThrough -> Unit
        }
        if (event.type == KeyEventType.KeyDown) {
            if (isRepeat && keyCode == spentKeyCode) return true
            if (!isRepeat) {
                spentKeyCode = null
                pauseBarKeyDown = null
            }
        } else if (event.type == KeyEventType.KeyUp) {
            if (pauseBarKeyDown?.first == keyCode) {
                val button = pauseBarKeyDown?.second
                pauseBarKeyDown = null
                spentKeyCode = null
                if (!otherPanelOpen) {
                    when (button) {
                        LivePauseBarButton.Record -> if (focusedPauseBarButton == LivePauseBarButton.Record) {
                            showPauseBar()
                            pressRecord()
                        }
                        LivePauseBarButton.Audio -> if (focusedPauseBarButton == LivePauseBarButton.Audio) {
                            openAudioFromPauseBar()
                        }
                        LivePauseBarButton.Subtitles -> if (focusedPauseBarButton == LivePauseBarButton.Subtitles) {
                            openSubtitlesFromPauseBar()
                        }
                        LivePauseBarButton.SeekBack,
                        LivePauseBarButton.PlayPause,
                        LivePauseBarButton.SeekForward,
                        LivePauseBarButton.GoLive,
                        LivePauseBarButton.FullQuality,
                        null,
                        -> Unit
                    }
                }
                return true
            }
            // Swallow the release of a one-shot key (such as the OK press that opened and focused
            // the pause bar) so it cannot reach a freshly focused button or overlay.
            if (keyCode == spentKeyCode) {
                spentKeyCode = null
                return true
            }
        }
        if (miniGuideOpen && !miniGuideDialogOpen && recordVisible && keyCode == LIVE_PLAYER_KEYCODE_MEDIA_RECORD) {
            if (event.type == KeyEventType.KeyDown && !isRepeat) pressRecord()
            return true
        }
        if (otherPanelOpen) {
            return false
        }
        if (actionableError && digits.isEmpty() && isTryAgainOwnedKey(keyCode)) {
            return false
        }
        if (shortcutHandler.onKeyEvent(event, allowLong0 = digits.isEmpty())) {
            return true
        }
        if (event.type != KeyEventType.KeyDown) return false
        if (isLiveSearchKey(keyCode)) {
            onOpenSearch()
            return true
        }
        val outcome = livePlayerKeyOutcome(
            keyCode = keyCode,
            digitsPending = digits.isNotEmpty(),
            timeshift = session.timeshift.value,
            pauseBarVisible = pauseBarVisible,
            focusedPauseBarButton = focusedPauseBarButton,
            // Right stays with "Try again" too, so the mini-guide does not open over an error.
            recordVisible = recordVisible && !(actionableError && keyCode == LIVE_PLAYER_KEYCODE_DPAD_RIGHT),
            subtitlesVisible = subtitlesVisible,
            fullQualityVisible = fullQualityVisible,
        )
        if (outcome.isOneShot()) {
            if (isRepeat) return true
            spentKeyCode = keyCode
        }
        return when (outcome) {
            LivePlayerKeyOutcome.Unhandled -> false
            is LivePlayerKeyOutcome.Zap -> {
                playback.zap(outcome.direction)
                true
            }
            is LivePlayerKeyOutcome.Digit -> {
                playback.digit(outcome.digit)
                true
            }
            LivePlayerKeyOutcome.CommitNumber -> {
                playback.commitNumber()
                true
            }
            LivePlayerKeyOutcome.CancelNumber -> {
                playback.cancelNumber()
                true
            }
            LivePlayerKeyOutcome.LastChannel -> {
                playback.flipToLastChannel()
                true
            }
            LivePlayerKeyOutcome.OpenMiniGuide -> {
                openMiniGuide()
                true
            }
            LivePlayerKeyOutcome.PauseLive -> {
                session.pauseLive()
                showPauseBar()
                focusPlayPauseIfBarWillShow()
                true
            }
            LivePlayerKeyOutcome.ResumeLive -> {
                session.resumeLive()
                showPauseBar()
                focusPlayPauseIfBarWillShow()
                true
            }
            LivePlayerKeyOutcome.ToggleLive -> {
                session.toggleLive()
                showPauseBar()
                focusPlayPauseIfBarWillShow()
                true
            }
            is LivePlayerKeyOutcome.SeekLive -> {
                session.seekLive(outcome.deltaMs)
                showPauseBar()
                true
            }
            LivePlayerKeyOutcome.GoLive -> {
                goLive()
                true
            }
            is LivePlayerKeyOutcome.FocusPauseBar -> {
                requestedPauseBarButton = outcome.button
                showPauseBar()
                true
            }
            LivePlayerKeyOutcome.LeavePauseBar -> {
                requestedPauseBarButton = null
                showPauseBar()
                true
            }
            LivePlayerKeyOutcome.PressRecord -> {
                if (keyCode == LIVE_PLAYER_KEYCODE_MEDIA_RECORD) {
                    pressRecord()
                } else {
                    pauseBarKeyDown = keyCode to LivePauseBarButton.Record
                    showPauseBar()
                }
                true
            }
            LivePlayerKeyOutcome.OpenAudio -> {
                pauseBarKeyDown = keyCode to LivePauseBarButton.Audio
                showPauseBar()
                true
            }
            LivePlayerKeyOutcome.OpenSubtitles -> {
                pauseBarKeyDown = keyCode to LivePauseBarButton.Subtitles
                showPauseBar()
                true
            }
            LivePlayerKeyOutcome.PlayFullQuality -> {
                playFullQuality()
                true
            }
            LivePlayerKeyOutcome.OpenRecordRow -> {
                miniGuideOnRecord = true
                openMiniGuide()
                true
            }
            LivePlayerKeyOutcome.HidePauseBar -> {
                requestedPauseBarButton = null
                pauseBarTimedOut = true
                true
            }
            LivePlayerKeyOutcome.Ignored -> true
            LivePlayerKeyOutcome.ShowBanner -> {
                // Over playing video the banner takes the bar's place; a held picture keeps its bar.
                if (behindLive) {
                    requestedPauseBarButton = null
                    pauseBarTimedOut = true
                }
                playback.showBanner()
                true
            }
            LivePlayerKeyOutcome.ReturnToGuide -> {
                leavePlayerOnTv()
                true
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(hostFocus)
            .focusable()
            .onPreviewKeyEvent(::onKey),
    ) {
        LivePlayerScreen(
            session = session,
            zapPreview = playback.zapPreview,
            // Only the channel on screen is behind live; a zap target is shown as it airs now.
            bannerContentFor = { channel ->
                if (channel.id == currentChannelId) {
                    bannerContentForSpans(
                        channel = channel,
                        guide = guide,
                        spans = watchedProgrammes,
                        nowMs = watchedUtcMsAt(
                            timeshift = session.timeshift.value,
                            wallNowMs = epochClockMs(),
                            switchingFrozenAtMs = switchingFrozenAtMs,
                            liveNowUtcMs = nowUtcMs,
                        ),
                    )
                } else {
                    bannerContentFor(channel, guide, nowUtcMs)
                }
            },
            numberEntry = NumberEntryDisplay(digits = digits, targetName = playback.targetName(digits)),
            onZap = playback::zap,
            onDigit = playback::digit,
            onCommitNumber = playback::commitNumber,
            onCancelNumber = playback::cancelNumber,
            onLastChannel = playback::flipToLastChannel,
            onOpenMiniGuide = { openMiniGuide() },
            onBack = onBack,
            aspectMode = if (recording == null) aspectMode else LiveAspectMode.FIT,
            modifier = Modifier.fillMaxSize(),
            bannerSuppressed = pauseBarVisible,
            ownsFocus = false,
            tryAgainFocus = tryAgainFocus,
        )
        // Built by local functions for the same reason as addToMultiViewAction above.
        fun recordMiniGuideRow(viewModel: RecordingsViewModel, channel: LiveChannel): @Composable (Modifier) -> Unit =
            { rowModifier ->
                LiveRecordMiniGuideRow(
                    recordings = viewModel.state,
                    channelId = channel.id,
                    channelName = channel.name,
                    programmes = guide.programmesByChannel[channel.id].orEmpty(),
                    tickMs = nowUtcMs,
                    onClick = { pressRecord(fromMiniGuideRow = true) },
                    modifier = rowModifier,
                    searchingChannelId = programmeLookup.searchingChannelId,
                )
            }
        fun recordPauseBarButton(viewModel: RecordingsViewModel, channel: LiveChannel): @Composable (Modifier) -> Unit =
            { buttonModifier ->
                LiveRecordPauseBarButton(
                    recordings = viewModel.state,
                    channelId = channel.id,
                    programmes = guide.programmesByChannel[channel.id].orEmpty(),
                    tickMs = nowUtcMs,
                    onClick = {
                        requestedPauseBarButton = LivePauseBarButton.Record
                        showPauseBar()
                        pressRecord()
                    },
                    modifier = buttonModifier.focusRequester(recordFocus),
                    searchingChannelId = programmeLookup.searchingChannelId,
                )
            }
        val pausedChannel = onScreenChannel
        if (pausedChannel != null && timeshiftMode.hasRunningBehindTime()) {
            if (pauseBarVisible) {
                val pausedChannelEntity = guide.findChannel(pausedChannel.id.toString())
                LivePauseBar(
                    channelNumber = pausedChannelEntity?.displayNumber.orEmpty(),
                    channelName = pausedChannelEntity?.name?.trim() ?: pausedChannel.name,
                    programmes = watchedProgrammes,
                    timeshiftMode = timeshiftMode,
                    timeshift = session.timeshift,
                    streamInfo = session.streamInfo,
                    switchingFrozenAtMs = switchingFrozenAtMs,
                    nowUtcMs = nowUtcMs,
                    seekBackFocus = seekBackFocus,
                    onSeekBack = seekBackFromPauseBar,
                    playPauseFocus = playPauseFocus,
                    onPlayPause = playPauseFromPauseBar,
                    seekForwardFocus = seekForwardFocus,
                    onSeekForward = seekForwardFromPauseBar,
                    goLiveFocus = goLiveFocus,
                    onGoLive = goLive,
                    audioFocus = audioFocus,
                    onAudio = openAudioFromPauseBar,
                    clockMs = epochClockMs,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(48.dp),
                    recordButton = if (recordings != null && recordVisible) {
                        recordPauseBarButton(recordings, pausedChannel)
                    } else {
                        null
                    },
                    subtitlesFocus = subtitlesFocus,
                    onSubtitles = if (subtitlesVisible) openSubtitlesFromPauseBar else null,
                    fullQualityFocus = fullQualityFocus,
                    onFullQuality = if (fullQualityVisible) playFullQuality else null,
                )
            } else if (!playback.zapPending) {
                LiveBehindBadge(
                    timeshift = session.timeshift,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(48.dp),
                )
            }
        }
        if (lostPause != null) {
            LivePauseLostCard(
                reason = lostPause.reason,
                goLiveFocus = goLiveFocus,
                onGoLive = goLive,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        pauseNotice?.let { event ->
            LivePauseMessage(
                event = event,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 48.dp),
            )
        }
        if (sleepWarningVisible) {
            (sleepTimerState as? LiveSleepTimerState.Running)?.let { runningSleepTimer ->
                LiveSleepTimerWarningBanner(
                    state = runningSleepTimer,
                    nowElapsedMs = sleepTimer::nowElapsedMs,
                    showKeepWatchingHint = !otherPanelOpen,
                    modifier = Modifier
                        .align(if (miniGuideOpen) Alignment.TopEnd else Alignment.TopCenter)
                        .padding(
                            top = if (pauseNotice != null && !miniGuideOpen) 112.dp else 48.dp,
                            end = if (miniGuideOpen) 48.dp else 0.dp,
                        ),
                )
            }
        }
        if (recording != null) {
            RecordingPlaybackOverlay(
                recording = recording,
                player = session.player,
                activityTick = recordingOverlayTick,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(48.dp),
            )
        }
        if (miniGuideOpen) {
            MiniGuideOverlay(
                groups = guide.groups,
                selectedGroupId = guide.selectedGroupId,
                channels = guide.channels,
                programmesByChannel = guide.programmesByChannel,
                currentChannelId = liveStateChannel(state)?.id?.toString(),
                onTune = { channel ->
                    channel.channelId.toIntOrNull()?.let { id -> playback.enter(LiveChannel(id = id, name = channel.name)) }
                    closeMiniGuide(restoreGroup = false)
                },
                onSelectGroup = { groupId ->
                    miniGuideGroupRestore.onGroupSelected(groupId)
                    onSelectGroup(groupId)
                },
                onClose = { closeMiniGuide(restoreGroup = true) },
                onAddToList = onAddToList,
                onAddToMultiView = addToMultiView,
                onOpenAudio = onOpenAudio,
                onOpenSubtitles = onOpenSubtitles,
                onOpenPicture = onOpenPicture,
                onOpenSleepTimer = onOpenSleepTimer,
                sleepTimerDetail = sleepTimerDetail,
                sleepTimerFocusTick = sleepTimerFocusTick,
                clockMs = epochClockMs,
                nowUtcMs = nowUtcMs,
                recordRow = if (recordings != null && onScreenChannel != null && recordVisible) {
                    recordMiniGuideRow(recordings, onScreenChannel)
                } else {
                    null
                },
                openOnRecord = miniGuideOnRecord,
                recordFocusTick = recordRowFocusTick,
                keepOpen = miniGuideDialogOpen,
                audioFocusTick = audioFocusTick,
                subtitlesFocusTick = subtitlesFocusTick,
                pictureFocusTick = pictureFocusTick,
                addToListFocusTick = addToListFocusTick,
            )
        }
        recordingMessage?.let { message ->
            // Beside the mini-guide while it is open, else where the pause messages go, one line lower
            // when one of those is up.
            RecordingMessageCard(
                message = message,
                modifier = Modifier
                    .align(if (miniGuideOpen) Alignment.TopEnd else Alignment.TopCenter)
                    .padding(
                        top = when {
                            miniGuideOpen && sleepWarningVisible -> 124.dp
                            pauseNotice != null && sleepWarningVisible -> 188.dp
                            pauseNotice != null || sleepWarningVisible -> 124.dp
                            else -> 48.dp
                        },
                        end = if (miniGuideOpen) 48.dp else 0.dp,
                    ),
            )
        }
        recordDialog?.let { dialog ->
            LiveRecordDialogs(
                dialog = dialog,
                onChange = { next -> recordDialog = next },
                onRecordFor = { choice, minutes ->
                    manualRecordingRequest(
                        channelId = choice.channelId,
                        channelName = choice.channelName,
                        durationMinutes = minutes,
                        nowMs = epochClockMs(),
                    )?.let { request -> recordings?.schedule(request) }
                },
                onStop = { id -> recordings?.stop(id) },
                onDelete = { id -> recordings?.delete(id) },
            )
        }
        if (audioPickerOpen && recording == null) {
            val soundEffectsUnavailable by session.soundEffectsUnavailable.collectAsState()
            LiveAudioPanelDialog(
                tracks = audioTracks,
                isAutoAudio = isAutoAudio,
                soundEffectsUnavailable = soundEffectsUnavailable,
                onSelectAuto = {
                    session.selectAutoAudio()
                    audioPickerOpen = false
                },
                onSelectTrack = { id ->
                    session.selectAudioTrack(id)
                    audioPickerOpen = false
                },
                onDismiss = { audioPickerOpen = false },
                settings = audioFxSettings,
            )
        }
        if (subtitlePickerOpen && textTracks.isNotEmpty()) {
            val offLabel = stringResource(R.string.livetv_player_subtitles_off)
            val options = buildList {
                add(
                    LiveTvDialogOption(
                        key = "off",
                        title = offLabel,
                        selected = textTracks.none { it.isSelected },
                        onClick = {
                            session.subtitlesOff()
                            subtitlePickerOpen = false
                        },
                    ),
                )
                textTracks.forEach { track ->
                    add(
                        LiveTvDialogOption(
                            key = track.id,
                            title = track.label,
                            selected = track.isSelected,
                            onClick = {
                                session.selectTextTrack(track.id)
                                subtitlePickerOpen = false
                            },
                        ),
                    )
                }
            }
            LiveTvOptionDialog(
                title = stringResource(R.string.livetv_player_subtitles_title),
                options = options,
                onDismiss = { subtitlePickerOpen = false },
            )
        }
        val sleepTimerProgrammes = currentChannelId?.let { guide.programmesByChannel[it] }.orEmpty()
        val fallbackSleepProgrammes by produceState(
            initialValue = emptyList<GuideProgrammeDto>(),
            key1 = sleepTimerPickerOpen,
            key2 = currentChannelId,
            key3 = sleepTimerProgrammes.isEmpty(),
        ) {
            val channelId = currentChannelId
            value = if (sleepTimerPickerOpen && recording == null && channelId != null && sleepTimerProgrammes.isEmpty()) {
                (guideWindowLoader.window(epochClockMs(), listOf(channelId)) as? GuideWindowLoad.Loaded)
                    ?.programmesByChannelId
                    ?.get(channelId)
                    .orEmpty()
            } else {
                emptyList()
            }
        }
        if (sleepTimerPickerOpen && recording == null) {
            val timeshift by session.timeshift.collectAsState()
            val effectiveProgrammes =
                if (sleepTimerProgrammes.isNotEmpty()) sleepTimerProgrammes else fallbackSleepProgrammes
            val watchedProgramme = currentChannelId?.let {
                sleepTimer.watchedProgrammeFor(effectiveProgrammes, timeshift)
            }
            LiveSleepTimerPickerDialog(
                state = sleepTimerState,
                watchedProgramme = watchedProgramme,
                onTurnOff = { sleepTimer.turnOff() },
                onChooseMinutes = { minutes -> sleepTimer.chooseMinutes(minutes) },
                onChooseEndOfProgramme = { programme ->
                    currentChannelId?.let { channelId ->
                        sleepTimer.chooseEndOfProgramme(
                            channelId = channelId,
                            programme = programme,
                            timeshift = session.timeshift.value,
                            tileSlot = null,
                        )
                    }
                },
                onDismiss = { sleepTimerPickerOpen = false },
            )
        }
        if (picturePickerOpen) {
            val fullQualityTitle = stringResource(R.string.livetv_player_full_quality)
            val fullQualityNote = stringResource(R.string.livetv_player_full_quality_note)
            val options = buildList {
                if (fullQualityVisible) {
                    add(
                        LiveTvDialogOption(
                            key = "full_quality",
                            title = fullQualityTitle,
                            subtitle = fullQualityNote,
                            selected = false,
                            onClick = {
                                picturePickerOpen = false
                                session.playFullQuality()
                            },
                        ),
                    )
                }
                LiveAspectMode.entries.forEach { mode ->
                    add(
                        LiveTvDialogOption(
                            key = mode.wireValue,
                            title = stringResource(mode.labelRes),
                            selected = aspectMode == mode,
                            onClick = {
                                optionScope.launch { preferences.setLiveAspectMode(mode) }
                                picturePickerOpen = false
                            },
                        ),
                    )
                }
            }
            LiveTvOptionDialog(
                title = stringResource(R.string.livetv_player_picture_title),
                options = options,
                onDismiss = { picturePickerOpen = false },
            )
        }
        addToListChannel?.let { target ->
            AddToListTvDialog(
                channel = target,
                onOpenPro = {
                    addToListChannel = null
                    closeMiniGuide(restoreGroup = true)
                    if (onOpenPro != null) onOpenPro() else showProFallback = true
                },
                onDismiss = { addToListChannel = null },
            )
        }
        if (showProFallback) {
            ProScreen(onDismiss = { showProFallback = false })
        }
    }
}

private val LiveAspectMode.labelRes: Int
    get() = when (this) {
        LiveAspectMode.FIT -> R.string.livetv_player_picture_fit
        LiveAspectMode.FILL -> R.string.livetv_player_picture_fill
        LiveAspectMode.STRETCH -> R.string.livetv_player_picture_stretch
        LiveAspectMode.RATIO_16_9 -> R.string.livetv_player_picture_16_9
        LiveAspectMode.RATIO_4_3 -> R.string.livetv_player_picture_4_3
    }

private fun isSystemVolumeKey(keyCode: Int): Boolean =
    keyCode == AndroidKeyEvent.KEYCODE_VOLUME_UP ||
        keyCode == AndroidKeyEvent.KEYCODE_VOLUME_DOWN ||
        keyCode == AndroidKeyEvent.KEYCODE_VOLUME_MUTE

internal data class LiveCastErrorMessages(
    val streamLimitUser: String = "Your account has reached its stream limit.",
    val streamLimitGlobal: String = "The server has reached its stream limit. Try again later.",
    val streamLimitGroup: String = "Your household is using all of its Live TV streams.",
    val streamLimitOther: String = "All Live TV streams are currently in use. Try again later.",
    val streamUnauthorized: String = "Live TV stream authorization failed.",
    val upstreamUnavailable: String = "This channel is unavailable right now",
    val notEnabled: String = "Live TV is not enabled for your account.",
    val channelHidden: String = "This channel is hidden.",
    val unexpected: String = "This channel could not be played",
)

@Composable
private fun rememberLiveCastErrorMessages(): LiveCastErrorMessages {
    val streamLimitUser = stringResource(R.string.livetv_player_stream_limit_user)
    val streamLimitGlobal = stringResource(R.string.livetv_player_stream_limit_global)
    val streamLimitGroup = stringResource(R.string.livetv_player_stream_limit_group)
    val streamLimitOther = stringResource(R.string.livetv_player_stream_limit_other)
    val streamUnauthorized = stringResource(R.string.livetv_player_stream_unauthorized)
    val upstreamUnavailable = stringResource(R.string.livetv_player_upstream_title)
    val notEnabled = stringResource(R.string.livetv_player_not_enabled)
    val channelHidden = stringResource(R.string.livetv_player_channel_hidden)
    val unexpected = stringResource(R.string.livetv_player_failed_title)
    return remember(
        streamLimitUser,
        streamLimitGlobal,
        streamLimitGroup,
        streamLimitOther,
        streamUnauthorized,
        upstreamUnavailable,
        notEnabled,
        channelHidden,
        unexpected,
    ) {
        LiveCastErrorMessages(
            streamLimitUser = streamLimitUser,
            streamLimitGlobal = streamLimitGlobal,
            streamLimitGroup = streamLimitGroup,
            streamLimitOther = streamLimitOther,
            streamUnauthorized = streamUnauthorized,
            upstreamUnavailable = upstreamUnavailable,
            notEnabled = notEnabled,
            channelHidden = channelHidden,
            unexpected = unexpected,
        )
    }
}

internal fun liveCastStateSnapshot(
    state: LiveState,
    mediaPlayer: Player?,
    guide: GuideUiState,
    errorMessages: LiveCastErrorMessages = LiveCastErrorMessages(),
): LiveTvCastStateSnapshot {
    val channel = liveStateChannel(state)
    val channelName = channel?.let { ch ->
        ch.name.ifBlank { guide.findChannel(ch.id.toString())?.name.orEmpty() }
    }.orEmpty()
    return when (state) {
        LiveState.Idle -> LiveTvCastStateSnapshot(
            channelId = null,
            channelName = "",
            isPlaying = false,
            isLoading = false,
            isBuffering = false,
            error = null,
        )
        is LiveState.Tuning -> LiveTvCastStateSnapshot(
            channelId = state.channel.id,
            channelName = channelName,
            isPlaying = false,
            isLoading = true,
            isBuffering = false,
            error = null,
        )
        is LiveState.Playing -> LiveTvCastStateSnapshot(
            channelId = state.channel.id,
            channelName = channelName,
            isPlaying = mediaPlayer?.isPlaying ?: true,
            isLoading = false,
            isBuffering = mediaPlayer?.playbackState == Player.STATE_BUFFERING,
            error = null,
        )
        is LiveState.Retrying -> LiveTvCastStateSnapshot(
            channelId = state.channel.id,
            channelName = channelName,
            isPlaying = false,
            isLoading = false,
            isBuffering = true,
            error = null,
        )
        is LiveState.Error -> LiveTvCastStateSnapshot(
            channelId = state.channel?.id,
            channelName = channelName,
            isPlaying = false,
            isLoading = false,
            isBuffering = false,
            error = liveCastErrorMessage(state.kind, errorMessages),
        )
    }
}

private fun liveCastErrorMessage(
    kind: LiveErrorKind,
    messages: LiveCastErrorMessages,
): String = when (kind) {
    is LiveErrorKind.StreamLimit -> when (streamLimitReason(kind.reason)) {
        StreamLimitReason.USER_LIMIT -> messages.streamLimitUser
        StreamLimitReason.GLOBAL_LIMIT -> messages.streamLimitGlobal
        StreamLimitReason.GROUP_LIMIT -> messages.streamLimitGroup
        StreamLimitReason.OTHER -> messages.streamLimitOther
    }
    LiveErrorKind.StreamUnauthorized -> messages.streamUnauthorized
    LiveErrorKind.UpstreamUnavailable -> messages.upstreamUnavailable
    LiveErrorKind.NotEnabled -> messages.notEnabled
    LiveErrorKind.ChannelHidden -> messages.channelHidden
    is LiveErrorKind.Unexpected -> messages.unexpected
}
