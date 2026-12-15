// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.tv.player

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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.grainwave.livetv.player.LiveAspectMode
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveState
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
) {
    val state by session.state.collectAsState()
    val overlay = livePlayerOverlay(state)
    val playingChannel = state.liveChannel()

    val focusRequester = remember { FocusRequester() }
    var bannerChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var bannerTick by remember { mutableIntStateOf(0) }
    var banner by remember { mutableStateOf(LiveBannerVisibility()) }

    DisposableEffect(session) {
        onDispose { session.release() }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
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
            when (val outcome = livePlayerKeyOutcome(event.nativeKeyEvent.keyCode, numberEntry.digits.isNotEmpty())) {
                LivePlayerKeyOutcome.Unhandled -> return@onPreviewKeyEvent false
                is LivePlayerKeyOutcome.Zap -> onZap(outcome.direction)
                is LivePlayerKeyOutcome.Digit -> onDigit(outcome.digit)
                LivePlayerKeyOutcome.CommitNumber -> onCommitNumber()
                LivePlayerKeyOutcome.CancelNumber -> onCancelNumber()
                LivePlayerKeyOutcome.LastChannel -> onLastChannel()
                LivePlayerKeyOutcome.OpenMiniGuide -> onOpenMiniGuide()
                LivePlayerKeyOutcome.ReturnToGuide -> onBack()
                LivePlayerKeyOutcome.ShowBanner ->
                    playingChannel?.let { channel ->
                        bannerChannel = channel
                        bannerTick++
                    }
            }
            true
        }

    val retryChannel =
        when (overlay) {
            is LivePlayerOverlay.UpstreamUnavailable -> overlay.channel
            is LivePlayerOverlay.Failed -> overlay.channel
            else -> null
        }
    // The retry action is built by an unconditional lambda factory: a lambda created inside a conditional
    // (`retryChannel?.let { channel -> { ... } }`) puts the compiler's memoization slot for it behind that
    // condition, and retryChannel changes as the error overlay comes and goes, which would leave the rest of
    // this group reading shifted slots.
    val retryTune: (LiveChannel) -> (() -> Unit) = { channel -> { session.tune(channel) } }
    val onTryAgain: (() -> Unit)? = retryChannel?.let(retryTune)

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(Color.Black)
                .focusRequester(focusRequester)
                .focusable()
                .then(keyModifier),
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
                        playerView.player = session.player
                        val targetResizeMode = aspectMode.toMedia3ResizeMode()
                        if (playerView.resizeMode != targetResizeMode) {
                            playerView.resizeMode = targetResizeMode
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        bannerChannel?.let { channel ->
            LiveChannelBanner(
                content = bannerContentFor(channel),
                visible = banner.visible,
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
