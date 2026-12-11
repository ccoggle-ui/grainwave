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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import app.grainwave.livetv.player.formatPlaybackTime
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.delay

/** How often the overlay reads the player's position. The UI reads it; no controller state changes for it. */
private const val PLAYBACK_POLL_MS: Long = 500L

/**
 * The recording's title, a progress bar, the position against the length, and a status line (paused,
 * finished or a play failure). Drawn over the player; it takes no focus and no keys.
 */
@Composable
internal fun RecordingPlaybackOverlay(
    recording: RecordingPlayback,
    player: Player?,
    modifier: Modifier = Modifier,
) {
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            positionMs = player?.currentPosition ?: 0L
            durationMs = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            playing = player?.isPlaying == true
            delay(PLAYBACK_POLL_MS)
        }
    }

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
