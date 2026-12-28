// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.tv.player

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.grainwave.livetv.player.LiveAspectMode
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.zap.LiveKeyMap
import app.grainwave.livetv.zap.ZapDirection
import kotlinx.coroutines.delay

/**
 * A tune intent the banner should show: a zap, a number commit or a last-channel jump. [sequence]
 * changes on every press, so the same channel pressed twice still re-shows the banner.
 */
data class LiveZapPreview(
    val channel: LiveChannel,
    val sequence: Long,
)

/**
 * Fullscreen Live TV player: a `PlayerView` (controller hidden) over [session], with the channel
 * banner, number entry and error overlays drawn on top.
 *
 * The screen owns no tuning logic. Callers decide what a key means:
 * - [onZap] and [onLastChannel] come from `ChannelNavigator` and `LastChannelTracker`; zap
 *   debouncing lives in `ChannelZapDebouncer`, which is wired by the caller, not here.
 * - [zapPreview] is the target shown right away, before the debounce finishes the tune.
 *
 * The session is released when the screen leaves composition, so a stream slot is never leaked.
 * Keys are resolved by [livePlayerKeyOutcome]; the table is in the task-43 evidence file.
 */
@Composable
fun LivePlayerScreen(
    session: LivePlayerSession,
    zapPreview: LiveZapPreview?,
    bannerContentFor: (LiveChannel) -> LiveBannerContent,
    numberEntry: NumberEntryDisplay,
    onZap: (ZapDirection) -> Unit,
    onDigit: (Int) -> Unit,
    onCommitNumber: () -> Unit,
    onCancelNumber: () -> Unit,
    onLastChannel: () -> Unit,
    onOpenMiniGuide: () -> Unit,
    onBack: () -> Unit,
    aspectMode: LiveAspectMode = LiveAspectMode.DEFAULT,
    modifier: Modifier = Modifier,
    /** True while the pause bar holds the banner's place at the bottom of the picture. */
    bannerSuppressed: Boolean = false,
    /**
     * When false, the caller owns player focus (including the retryable error button) so this
     * screen never requests focus on its own or races with host overlays.
     */
    ownsFocus: Boolean = true,
    /** Focus requester attached to the error overlay's "Try again" button when [ownsFocus] is false. */
    tryAgainFocus: FocusRequester = remember { FocusRequester() },
) {
    val state by session.state.collectAsState()
    val timeshiftMode = rememberTimeshiftMode(session.timeshift)
    val overlay = livePlayerOverlay(state)
    val playingChannel = state.liveChannel()
    val retryChannel =
        when (overlay) {
            is LivePlayerOverlay.UpstreamUnavailable -> overlay.channel
            is LivePlayerOverlay.Failed -> overlay.channel.takeIf { overlay.retryable }
            else -> null
        }
    // The retry action is built by an unconditional lambda factory: a lambda created inside a conditional
    // (`retryChannel?.let { channel -> { ... } }`) puts the compiler's memoization slot for it behind that
    // condition, and retryChannel changes as the error overlay comes and goes, which would leave the rest of
    // this group reading shifted slots.
    val retryTune: (LiveChannel) -> (() -> Unit) = { channel -> { session.tune(channel) } }
    val onTryAgain: (() -> Unit)? = retryChannel?.let(retryTune)
    val actionableError = onTryAgain != null && overlay.retriable()

    val mediaPlayer = session.player
    var isPlayerPlaying by remember(mediaPlayer) {
        mutableStateOf(mediaPlayer?.isPlaying == true || mediaPlayer?.playWhenReady == true)
    }
    DisposableEffect(mediaPlayer) {
        val player = mediaPlayer ?: return@DisposableEffect onDispose { isPlayerPlaying = false }
        isPlayerPlaying = player.isPlaying || player.playWhenReady
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlayerPlaying = isPlaying
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isPlayerPlaying = player.isPlaying || (playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isPlayerPlaying = player.isPlaying || (player.playWhenReady && playbackState == Player.STATE_BUFFERING)
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // The live state stays Playing through a pause, so a held picture is ruled out here: like a paused
    // recording, it lets the TV fall asleep on its own timer.
    val pictureHeld = when (timeshiftMode) {
        LiveTimeshiftMode.Unavailable, LiveTimeshiftMode.Live, LiveTimeshiftMode.BehindLive -> false
        is LiveTimeshiftMode.Switching -> !timeshiftMode.resumeRequested
        LiveTimeshiftMode.Paused, is LiveTimeshiftMode.Lost -> true
    }
    val liveActive = state is LiveState.Playing || state is LiveState.Tuning || state is LiveState.Retrying
    val keepScreenOn = isPlayerPlaying || (liveActive && !pictureHeld)
    val keepLastFrame = timeshiftMode.isAwayFromLive()

    // When the activity resumes during playback (a tune link, say), Android can copy the PlayerView's
    // keepScreenOn into the window's own flags, where turning it off on the view no longer clears it.
    // The copy is made after ON_RESUME, hence the post. The view's own hold is not affected.
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val window = activity?.window
        val lifecycle = (activity as? LifecycleOwner)?.lifecycle
        if (window == null || lifecycle == null) return@DisposableEffect onDispose {}
        val clearCopy = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) window.decorView.post(clearCopy)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            window.decorView.removeCallbacks(clearCopy)
        }
    }

    val focusRequester = remember { FocusRequester() }
    var bannerChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var bannerTick by remember { mutableIntStateOf(0) }
    var banner by remember { mutableStateOf(LiveBannerVisibility()) }

    DisposableEffect(session) {
        onDispose { session.release() }
    }

    LaunchedEffect(ownsFocus, actionableError) {
        if (ownsFocus && !actionableError) {
            requestFocusWhenAttached { focusRequester }
        }
    }

    LaunchedEffect(zapPreview?.sequence) {
        val preview = zapPreview ?: return@LaunchedEffect
        bannerChannel = preview.channel
        bannerTick++
    }

    // A new tick restarts this effect, so the timer for an older show is cancelled before it can
    // hide the banner. The sequence check keeps the rule explicit even if that ever changes.
    LaunchedEffect(bannerTick) {
        if (bannerTick == 0) return@LaunchedEffect
        banner = banner.shown()
        val sequence = banner.sequence
        delay(LIVE_BANNER_TIMEOUT_MS)
        banner = banner.expired(sequence)
    }

    val keyModifier =
        Modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val keyCode = event.nativeKeyEvent.keyCode
            if (actionableError && numberEntry.digits.isEmpty() && isTryAgainOwnedKey(keyCode)) {
                return@onPreviewKeyEvent false
            }
            val outcome = livePlayerKeyOutcome(keyCode, numberEntry.digits.isNotEmpty(), session.timeshift.value)
            if (event.nativeKeyEvent.repeatCount > 0 && outcome.isOneShot()) return@onPreviewKeyEvent true
            when (outcome) {
                LivePlayerKeyOutcome.Unhandled -> return@onPreviewKeyEvent false
                is LivePlayerKeyOutcome.Zap -> onZap(outcome.direction)
                is LivePlayerKeyOutcome.Digit -> onDigit(outcome.digit)
                LivePlayerKeyOutcome.CommitNumber -> onCommitNumber()
                LivePlayerKeyOutcome.CancelNumber -> onCancelNumber()
                LivePlayerKeyOutcome.LastChannel -> onLastChannel()
                LivePlayerKeyOutcome.OpenMiniGuide -> onOpenMiniGuide()
                LivePlayerKeyOutcome.ReturnToGuide -> onBack()
                LivePlayerKeyOutcome.PauseLive -> session.pauseLive()
                LivePlayerKeyOutcome.ResumeLive -> session.resumeLive()
                LivePlayerKeyOutcome.ToggleLive -> session.toggleLive()
                LivePlayerKeyOutcome.GoLive -> session.goLive()
                is LivePlayerKeyOutcome.SeekLive -> session.seekLive(outcome.deltaMs)
                // The pause bar and its buttons are the host's; without them these keys have nothing to act on.
                is LivePlayerKeyOutcome.FocusPauseBar,
                LivePlayerKeyOutcome.LeavePauseBar,
                LivePlayerKeyOutcome.PressRecord,
                LivePlayerKeyOutcome.OpenAudio,
                LivePlayerKeyOutcome.OpenSubtitles,
                LivePlayerKeyOutcome.PlayFullQuality,
                LivePlayerKeyOutcome.OpenRecordRow,
                LivePlayerKeyOutcome.HidePauseBar,
                LivePlayerKeyOutcome.Ignored,
                -> Unit
                LivePlayerKeyOutcome.ShowBanner ->
                    playingChannel?.let { channel ->
                        bannerChannel = channel
                        bannerTick++
                    }
            }
            true
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(Color.Black)
                .then(
                    if (ownsFocus) {
                        Modifier
                            .focusRequester(focusRequester)
                            .focusable()
                            .then(keyModifier)
                    } else {
                        Modifier
                    },
                ),
    ) {
        val videoContainerModifier = when (aspectMode) {
            LiveAspectMode.RATIO_16_9 -> Modifier.aspectRatio(16f / 9f)
            LiveAspectMode.RATIO_4_3 -> Modifier.aspectRatio(4f / 3f)
            LiveAspectMode.FIT, LiveAspectMode.FILL, LiveAspectMode.STRETCH -> Modifier.fillMaxSize()
        }
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Box(modifier = videoContainerModifier) {
                AndroidView(
                    factory = { context ->
                        PlayerView(context).apply {
                            useController = false
                            resizeMode = aspectMode.toMedia3ResizeMode()
                            subtitleView?.apply {
                                setUserDefaultStyle()
                                setUserDefaultTextSize()
                            }
                        }
                    },
                    update = { playerView ->
                        // Pausing swaps the stream under the same player. Without this the view would
                        // go black while the swap has no tracks yet, instead of holding the picture.
                        playerView.setKeepContentOnPlayerReset(keepLastFrame)
                        playerView.player = session.player
                        playerView.keepScreenOn = keepScreenOn
                        val targetResizeMode = aspectMode.toMedia3ResizeMode()
                        if (playerView.resizeMode != targetResizeMode) {
                            playerView.resizeMode = targetResizeMode
                        }
                    },
                    onRelease = { playerView ->
                        playerView.keepScreenOn = false
                        playerView.player = null
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        bannerChannel?.let { channel ->
            LiveChannelBanner(
                content = bannerContentFor(channel),
                visible = banner.visible && !bannerSuppressed,
                modifier = Modifier.align(Alignment.BottomStart).padding(48.dp),
            )
        }
        NumberEntryOverlay(
            display = numberEntry,
            modifier = Modifier.align(Alignment.TopEnd).padding(48.dp),
        )
        LivePlayerErrorOverlay(
            overlay = overlay,
            onTryAgain = onTryAgain,
            modifier = Modifier.align(Alignment.Center),
            tryAgainFocus = tryAgainFocus,
            autoFocus = ownsFocus,
        )
    }
}

/** The channel a state is about, when it has one. */
private fun LiveState.liveChannel(): LiveChannel? =
    when (this) {
        LiveState.Idle -> null
        is LiveState.Tuning -> channel
        is LiveState.Playing -> channel
        is LiveState.Retrying -> channel
        is LiveState.Error -> channel
    }

private fun LiveAspectMode.toMedia3ResizeMode(): Int = when (this) {
    LiveAspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    LiveAspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    LiveAspectMode.STRETCH,
    LiveAspectMode.RATIO_16_9,
    LiveAspectMode.RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
}

/**
 * Keys left to the focused "Try again" button while an actionable error overlay is visible. Left is
 * among them so the mini-guide does not open over the error, as OK never did.
 */
internal fun isTryAgainOwnedKey(keyCode: Int): Boolean =
    keyCode == LiveKeyMap.KEYCODE_DPAD_CENTER ||
        keyCode == LiveKeyMap.KEYCODE_ENTER ||
        keyCode == LiveKeyMap.KEYCODE_DPAD_UP ||
        keyCode == LiveKeyMap.KEYCODE_DPAD_DOWN ||
        keyCode == LIVE_PLAYER_KEYCODE_DPAD_LEFT
