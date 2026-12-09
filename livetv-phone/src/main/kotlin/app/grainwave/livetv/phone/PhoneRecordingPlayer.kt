// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(UnstableApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.grainwave.livetv.player.RecordingPlayback
import app.grainwave.livetv.player.formatPlaybackTime
import kotlinx.coroutines.delay

/** How often the player's position is read for the line under the picture. */
private const val PHONE_RECORDING_POLL_MS: Long = 500L

/** Seek step of the two short buttons, in milliseconds. */
private const val PHONE_SHORT_SEEK_MS: Long = 10_000L

/** Seek step of the two long buttons, in milliseconds. */
private const val PHONE_LONG_SEEK_MS: Long = 30_000L

/**
 * The recording player on the phone: the picture, a position line, the seek buttons (-30 s, -10 s,
 * +10 s, +30 s), play and pause, and close.
 *
 * Stateless about playback. [onSeek] and [onTogglePlayback] go to the controller; the position is read
 * from [player] on a short poll for display only.
 */
@Composable
internal fun PhoneRecordingPlayer(
    player: Player?,
    recording: RecordingPlayback,
    onSeek: (Long) -> Unit,
    onTogglePlayback: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            positionMs = player?.currentPosition ?: 0L
            durationMs = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
            delay(PHONE_RECORDING_POLL_MS)
        }
    }

    val status = when {
        recording.failed -> stringResource(R.string.livetv_phone_recording_play_failed)
        recording.ended -> stringResource(R.string.livetv_phone_recording_ended)
        else -> "${formatPlaybackTime(positionMs)} / ${formatPlaybackTime(durationMs)}"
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
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xCC000000))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(text = recording.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(text = status, color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SeekButton(label = R.string.livetv_phone_recording_back_30, onClick = { onSeek(-PHONE_LONG_SEEK_MS) })
                SeekButton(label = R.string.livetv_phone_recording_back_10, onClick = { onSeek(-PHONE_SHORT_SEEK_MS) })
                SeekButton(label = R.string.livetv_phone_recording_play_pause, onClick = onTogglePlayback)
                SeekButton(label = R.string.livetv_phone_recording_forward_10, onClick = { onSeek(PHONE_SHORT_SEEK_MS) })
                SeekButton(label = R.string.livetv_phone_recording_forward_30, onClick = { onSeek(PHONE_LONG_SEEK_MS) })
            }
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
                Text(text = stringResource(R.string.livetv_phone_recording_close), color = Color.White)
            }
        }
    }
}

@Composable
private fun SeekButton(
    label: Int,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick) {
        Text(text = stringResource(label), color = Color.White)
    }
}
