// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.audiofx.AudioFxState
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.liveTvSwitchColors
import app.grainwave.livetv.player.LiveAudioTrack
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long a shrunken track list must last before the sheet believes it. */
private const val AUDIO_TRACKS_SETTLE_MS: Long = 5_000L

/**
 * What the live player needs for its sound switches. [unavailable] is true while they cannot act on
 * what is playing. The setters throw [IOException] when the choice cannot be saved.
 */
internal class PlayerSoundEffectsControls(
    val state: AudioFxState,
    val unavailable: Boolean,
    val setClearVoices: suspend (Boolean) -> Unit,
    val setNightSound: suspend (Boolean) -> Unit,
)

/**
 * The live player's Audio sheet: the tracks when there is a choice, then the sound switches shared
 * with films. Choosing a track closes it; a switch leaves it open.
 */
@Composable
internal fun PhoneAudioSheetOverlay(
    tracks: List<LiveAudioTrack>,
    isAutoSelected: Boolean,
    soundEffects: PlayerSoundEffectsControls?,
    onSelectAuto: () -> Unit,
    onSelectTrack: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val shownTracks = rememberSteadyAudioTracks(tracks)
    val showTracks = shownTracks.size >= 2
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveFailedMessage = stringResource(R.string.livetv_phone_player_sound_save_failed)
    fun save(write: suspend () -> Unit) {
        scope.launch {
            try {
                write()
            } catch (_: IOException) {
                Toast.makeText(context, saveFailedMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

    PlayerOptionSideSheet(
        title = stringResource(R.string.livetv_phone_player_audio_title),
        onDismiss = onDismiss,
    ) {
        if (showTracks) {
            item(key = "audio_auto") {
                TrackSheetRow(
                    label = stringResource(R.string.livetv_phone_player_audio_auto),
                    isSelected = isAutoSelected,
                    showDivider = false,
                    onClick = onSelectAuto,
                )
            }
            items(shownTracks, key = { it.id }) { track ->
                TrackSheetRow(
                    label = track.label,
                    isSelected = !isAutoSelected && track.isSelected,
                    showDivider = true,
                    onClick = { onSelectTrack(track.id) },
                )
            }
        }
        if (soundEffects != null) {
            if (showTracks) {
                item(key = "sound_gap") { Spacer(modifier = Modifier.height(12.dp)) }
            }
            item(key = "sound_clear_voices") {
                SoundEffectSheetRow(
                    label = stringResource(R.string.livetv_phone_player_sound_clear_voices),
                    checked = soundEffects.state.clearVoices,
                    enabled = !soundEffects.unavailable,
                    showDivider = showTracks,
                    onCheckedChange = { checked -> save { soundEffects.setClearVoices(checked) } },
                )
            }
            item(key = "sound_night_sound") {
                SoundEffectSheetRow(
                    label = stringResource(R.string.livetv_phone_player_sound_night_sound),
                    checked = soundEffects.state.nightSound,
                    enabled = !soundEffects.unavailable,
                    showDivider = true,
                    onCheckedChange = { checked -> save { soundEffects.setNightSound(checked) } },
                )
            }
            item(key = "sound_note") {
                Text(
                    text = stringResource(
                        if (soundEffects.unavailable) {
                            R.string.livetv_phone_player_sound_unavailable
                        } else {
                            R.string.livetv_phone_player_sound_receiver_note
                        },
                    ),
                    color = LiveTvPhoneColors.PlayerGraphite,
                    style = LiveTvPhoneText.RowDescription,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
        }
    }
}

/**
 * [tracks], but a list with nothing left to choose from replaces the last one only once it has
 * lasted: a sound switch can make the player publish its tracks again.
 */
@Composable
private fun rememberSteadyAudioTracks(tracks: List<LiveAudioTrack>): List<LiveAudioTrack> {
    var held by remember { mutableStateOf(tracks) }
    LaunchedEffect(tracks) {
        if (tracks.size < 2) delay(AUDIO_TRACKS_SETTLE_MS)
        held = tracks
    }
    return if (tracks.size >= 2) tracks else held
}

@Composable
private fun SoundEffectSheetRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    showDivider: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .drawBehind {
                if (showDivider) {
                    drawLine(
                        color = LiveTvPhoneColors.PlayerGroupSeparator,
                        start = Offset(0f, 0f),
                        end = Offset(size.width, 0f),
                        strokeWidth = 0.5.dp.toPx(),
                    )
                }
            }
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            // Starts where the track names start, past their selection bar.
            .padding(start = 29.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            color = LiveTvPhoneColors.Paper.copy(alpha = if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha),
            style = LiveTvPhoneText.Body.copy(fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            thumbContent = {},
            colors = liveTvSwitchColors(),
        )
    }
}
