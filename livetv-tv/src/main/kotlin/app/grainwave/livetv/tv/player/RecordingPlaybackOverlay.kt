// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.tv.material3.Text
import app.grainwave.livetv.player.RecordingPlayback
import app.grainwave.livetv.player.effectiveRecordingDurationMs
import app.grainwave.livetv.player.formatPlaybackTime
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.delay

/** How often the overlay reads the player's position while visible and playing. */
private const val PLAYBACK_POLL_MS: Long = 500L

/** How long the overlay stays visible after playback starts or the user presses a key. */
private const val RECORDING_OVERLAY_TIMEOUT_MS: Long = LIVE_BANNER_TIMEOUT_MS

/**
 * The recording's title, a progress bar, the position against the length, and a status line (paused,
 * finished or a play failure). Drawn over the player; it takes no focus and no keys.
 *
 * Auto-hides while playing normally and re-shows whenever [activityTick] changes or playback
 * pauses, ends, or fails. Only polls the player position while visible and actively playing.
 */
@Composable
internal fun RecordingPlaybackOverlay(
    recording: RecordingPlayback,
    player: Player?,
    modifier: Modifier = Modifier,
    activityTick: Int = 0,
) {
    var positionMs by remember(player) { mutableLongStateOf(player?.currentPosition ?: 0L) }
    // The player has no length for a recording that is still being written; its captured length stands in.
    val capturedDurationMs by rememberUpdatedState(recording.capturedDurationMs)
    fun durationOf(source: Player?): Long =
        effectiveRecordingDurationMs(source?.duration ?: C.TIME_UNSET, capturedDurationMs) ?: 0L
    var durationMs by remember(player, recording.capturedDurationMs) { mutableLongStateOf(durationOf(player)) }
    var playing by remember(player) { mutableStateOf(player?.isPlaying == true) }
    var autoHidden by remember { mutableStateOf(false) }

    DisposableEffect(player) {
        val currentPlayer = player ?: return@DisposableEffect onDispose {
            playing = false
        }
        fun sync() {
            positionMs = currentPlayer.currentPosition
            durationMs = durationOf(currentPlayer)
            playing = currentPlayer.isPlaying
        }
        sync()
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                sync()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                sync()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                sync()
            }
        }
        currentPlayer.addListener(listener)
        onDispose { currentPlayer.removeListener(listener) }
    }

    val sticky = recording.failed || recording.ended || !playing
    val visible = sticky || !autoHidden

    LaunchedEffect(activityTick, sticky) {
        autoHidden = false
        if (!sticky) {
            delay(RECORDING_OVERLAY_TIMEOUT_MS)
            autoHidden = true
        }
    }

    LaunchedEffect(player, visible, playing, recording.ended, recording.failed) {
        if (player == null || !visible || !playing || recording.ended || recording.failed) return@LaunchedEffect
        while (true) {
            positionMs = player.currentPosition
            durationMs = durationOf(player)
            delay(PLAYBACK_POLL_MS)
        }
    }

    if (!visible) return

    val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val status = when {
        recording.failed -> stringResource(R.string.livetv_recording_play_failed)
        recording.ended -> stringResource(R.string.livetv_recording_finished)
        !playing -> stringResource(R.string.livetv_recording_paused)
        else -> ""
    }
    val shape = RoundedCornerShape(16.dp)
    val barShape = RoundedCornerShape(2.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth(RECORDING_OVERLAY_WIDTH_FRACTION)
            .clip(shape)
            .background(LiveTvColors.Smoke)
            .border(1.dp, LiveTvColors.PanelStroke, shape)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Text(
            text = recording.title,
            style = LiveTvType.optionRow(),
            color = LiveTvColors.Paper,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(barShape)
                .background(Color.White.copy(alpha = 0.18f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .clip(barShape)
                    .background(LiveTvColors.Paper),
            )
        }
        Text(
            text = "${formatPlaybackTime(positionMs)} / ${formatPlaybackTime(durationMs)}" +
                if (status.isEmpty()) "" else "  $status",
            style = LiveTvType.time(),
            color = LiveTvColors.SecondaryText,
            maxLines = 1,
        )
    }
}

private const val RECORDING_OVERLAY_WIDTH_FRACTION: Float = 0.6f
