// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvPlayerDisc
import app.grainwave.livetv.player.RecordingPlayback
import app.grainwave.livetv.player.effectiveRecordingDurationMs
import app.grainwave.livetv.player.formatPlaybackTime
import kotlinx.coroutines.delay

/** How often the player's position is read for the line under the picture. */
private const val PHONE_RECORDING_POLL_MS: Long = 500L

/** Seek step of the two short buttons, in milliseconds. */
private const val PHONE_SHORT_SEEK_MS: Long = 10_000L

/** Seek step of the two long buttons, in milliseconds. */
private const val PHONE_LONG_SEEK_MS: Long = 30_000L

/**
 * The recording player on the phone: the picture, a position line, the seek discs (-30 s, -10 s,
 * +10 s, +30 s), play/pause, and close, styled with host `PlayerChrome` discs and scrim.
 */
@Composable
internal fun PhoneRecordingPlayer(
    player: Player?,
    recording: RecordingPlayback,
    onSeek: (Long) -> Unit,
    onTogglePlayback: () -> Unit,
    onClose: () -> Unit,
    inPipMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isPlaying by remember { mutableStateOf(false) }

    DisposableEffect(player) {
        if (player == null) {
            positionMs = 0L
            durationMs = 0L
            isPlaying = false
            return@DisposableEffect onDispose {}
        }
        fun syncFromPlayer() {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            isPlaying = player.isPlaying
        }
        syncFromPlayer()
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                positionMs = player.currentPosition.coerceAtLeast(0L)
                durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                syncFromPlayer()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    val controlsVisible = isStarted && !inPipMode
    LaunchedEffect(player, controlsVisible, isPlaying) {
        if (player == null || !controlsVisible) return@LaunchedEffect
        positionMs = player.currentPosition.coerceAtLeast(0L)
        durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            delay(PHONE_RECORDING_POLL_MS)
            positionMs = player.currentPosition.coerceAtLeast(0L)
            durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        }
    }

    val shownDurationMs = effectiveRecordingDurationMs(durationMs, recording.capturedDurationMs) ?: 0L
    val progressFraction = if (shownDurationMs > 0L) {
        (positionMs.toFloat() / shownDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val status = when {
        recording.failed -> stringResource(R.string.livetv_phone_recording_play_failed)
        recording.ended -> stringResource(R.string.livetv_phone_recording_ended)
        else -> "${formatPlaybackTime(positionMs)} / ${formatPlaybackTime(shownDurationMs)}"
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { context -> PlayerView(context).apply { useController = false } },
            update = { playerView -> playerView.player = player },
            modifier = Modifier.fillMaxSize(),
        )

        if (!inPipMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(16.dp),
            ) {
                LiveTvPlayerDisc(
                    contentDescription = stringResource(R.string.livetv_phone_recording_close),
                    onClick = onClose,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = null,
                        tint = LiveTvPhoneColors.Paper,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                        ),
                    )
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    )
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = recording.title,
                        color = LiveTvPhoneColors.Paper,
                        style = LiveTvPhoneText.Headline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = status,
                        color = if (recording.failed) LiveTvPhoneColors.Destructive else LiveTvPhoneColors.PlayerGraphite,
                        style = LiveTvPhoneText.TimeTabular,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(Color.White.copy(alpha = 0.20f)),
                ) {
                    if (progressFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progressFraction)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(1.5.dp))
                                .background(LiveTvPhoneColors.Paper),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SeekDisc(
                        icon = Icons.Filled.Replay30,
                        label = R.string.livetv_phone_recording_back_30,
                        onClick = { onSeek(-PHONE_LONG_SEEK_MS) },
                    )
                    SeekDisc(
                        icon = Icons.Filled.Replay10,
                        label = R.string.livetv_phone_recording_back_10,
                        onClick = { onSeek(-PHONE_SHORT_SEEK_MS) },
                    )
                    LiveTvPlayerDisc(
                        contentDescription = stringResource(R.string.livetv_phone_recording_play_pause),
                        onClick = onTogglePlayback,
                        size = 48.dp,
                        fill = LiveTvPhoneColors.Paper,
                        stroke = Color.Transparent,
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = LiveTvPhoneColors.Ink,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    SeekDisc(
                        icon = Icons.Filled.Forward10,
                        label = R.string.livetv_phone_recording_forward_10,
                        onClick = { onSeek(PHONE_SHORT_SEEK_MS) },
                    )
                    SeekDisc(
                        icon = Icons.Filled.Forward30,
                        label = R.string.livetv_phone_recording_forward_30,
                        onClick = { onSeek(PHONE_LONG_SEEK_MS) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SeekDisc(
    icon: ImageVector,
    label: Int,
    onClick: () -> Unit,
) {
    LiveTvPlayerDisc(
        contentDescription = stringResource(label),
        onClick = onClick,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LiveTvPhoneColors.Paper,
            modifier = Modifier.size(22.dp),
        )
    }
}
