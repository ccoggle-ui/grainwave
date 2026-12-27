// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.player

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.livetv.player.LiveAudioTrack
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvOptionDialogRow
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long a shrunken track list must last before the panel believes it. */
private const val AUDIO_TRACKS_SETTLE_MS: Long = 5_000L

private const val AUTO_TRACK_KEY: String = "auto"

private val RowPadding: Dp = 10.dp

/** Check column of [LiveTvOptionDialogRow]; the switch labels line up with the track names. */
private val TrackLabelInset: Dp = 28.dp

/** Test tags for the TV live player's Audio panel. */
internal object LiveAudioPanelTags {
    const val TRACK_LIST: String = "live_audio_panel_track_list"
    const val CLEAR_VOICES: String = "live_audio_panel_clear_voices"
    const val NIGHT_SOUND: String = "live_audio_panel_night_sound"
}

/**
 * The live player's Audio panel: the tracks when there is a choice, then the sound switches shared
 * with films. Choosing a track closes it; a switch leaves it open with focus in place.
 *
 * Only the tracks scroll, so the switches and their note stay on screen below a long list.
 */
@Composable
internal fun LiveAudioPanelDialog(
    tracks: List<LiveAudioTrack>,
    isAutoAudio: Boolean,
    soundEffectsUnavailable: Boolean,
    onSelectAuto: () -> Unit,
    onSelectTrack: (String) -> Unit,
    onDismiss: () -> Unit,
    settings: AudioFxSettings,
) {
    val effects by settings.state.collectAsState()
    val shownTracks = rememberSteadyAudioTracks(tracks)
    val showTracks = shownTracks.size >= 2
    val initialTrackKey = remember {
        when {
            !showTracks -> null
            isAutoAudio -> AUTO_TRACK_KEY
            else -> shownTracks.firstOrNull { it.isSelected }?.id ?: AUTO_TRACK_KEY
        }
    }
    val initialTrackFocus = remember { FocusRequester() }
    val switchFocus = remember { FocusRequester() }
    var focusedTrackKey by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveFailedMessage = stringResource(R.string.livetv_player_sound_save_failed)
    fun save(write: suspend () -> Unit) {
        scope.launch {
            try {
                write()
            } catch (_: IOException) {
                Toast.makeText(context, saveFailedMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        LaunchedEffect(Unit) {
            if (initialTrackKey == null || !requestFocusWhenAttached { initialTrackFocus }) {
                requestFocusWhenAttached { switchFocus }
            }
        }
        // A programme change can take away the track that has focus.
        LaunchedEffect(shownTracks) {
            val key = focusedTrackKey
            val gone = key != null && (!showTracks || (key != AUTO_TRACK_KEY && shownTracks.none { it.id == key }))
            if (gone) requestFocusWhenAttached { switchFocus }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .padding(horizontal = 36.dp, vertical = 42.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(LiveTvDimens.OptionDialogWidth)
                    .liveTvDialogSurface(LiveTvShapes.OptionDialogShape)
                    .focusGroup()
                    .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 10.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_player_audio_title),
                    style = LiveTvType.dialogTitle(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = RowPadding, end = RowPadding, bottom = 10.dp),
                )
                PanelHairline(modifier = Modifier.padding(bottom = 6.dp))
                if (showTracks) {
                    val initialIndex = remember { shownTracks.indexOfFirst { it.id == initialTrackKey } + 1 }
                    LazyColumn(
                        state = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .testTag(LiveAudioPanelTags.TRACK_LIST),
                    ) {
                        fun rowModifier(key: String): Modifier = Modifier
                            .then(if (key == initialTrackKey) Modifier.focusRequester(initialTrackFocus) else Modifier)
                            .onFocusChanged { if (it.isFocused) focusedTrackKey = key }

                        item(key = AUTO_TRACK_KEY) {
                            LiveTvOptionDialogRow(
                                title = stringResource(R.string.livetv_player_audio_auto),
                                selected = isAutoAudio,
                                onClick = onSelectAuto,
                                modifier = rowModifier(AUTO_TRACK_KEY),
                            )
                        }
                        items(shownTracks, key = { it.id }) { track ->
                            LiveTvOptionDialogRow(
                                title = track.label,
                                selected = !isAutoAudio && track.isSelected,
                                onClick = { onSelectTrack(track.id) },
                                modifier = rowModifier(track.id),
                            )
                        }
                    }
                    PanelHairline(modifier = Modifier.padding(vertical = 6.dp))
                }
                val labelInset = if (showTracks) TrackLabelInset else 0.dp
                SoundEffectRow(
                    label = stringResource(R.string.livetv_player_sound_clear_voices),
                    checked = effects.clearVoices,
                    available = !soundEffectsUnavailable,
                    labelInset = labelInset,
                    onToggle = { save { settings.setClearVoices(!effects.clearVoices) } },
                    modifier = Modifier
                        .focusRequester(switchFocus)
                        .onFocusChanged { if (it.isFocused) focusedTrackKey = null }
                        .testTag(LiveAudioPanelTags.CLEAR_VOICES),
                )
                SoundEffectRow(
                    label = stringResource(R.string.livetv_player_sound_night_sound),
                    checked = effects.nightSound,
                    available = !soundEffectsUnavailable,
                    labelInset = labelInset,
                    onToggle = { save { settings.setNightSound(!effects.nightSound) } },
                    modifier = Modifier
                        .onFocusChanged { if (it.isFocused) focusedTrackKey = null }
                        .testTag(LiveAudioPanelTags.NIGHT_SOUND),
                )
                Text(
                    text = stringResource(
                        if (soundEffectsUnavailable) {
                            R.string.livetv_player_sound_unavailable
                        } else {
                            R.string.livetv_player_sound_receiver_note
                        },
                    ),
                    style = LiveTvType.footer(),
                    modifier = Modifier.padding(start = RowPadding, end = RowPadding, top = 8.dp, bottom = 4.dp),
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
private fun PanelHairline(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = RowPadding)
            .height(1.dp)
            .background(LiveTvColors.Hairline),
    )
}

/**
 * An on/off row in the style of [LiveTvOptionDialogRow]. While not [available] it looks and reads as
 * disabled but keeps taking focus, so the remote is never left without a place in the panel.
 */
@Composable
private fun SoundEffectRow(
    label: String,
    checked: Boolean,
    available: Boolean,
    labelInset: Dp,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val labelColor = when {
        isFocused && available -> LiveTvColors.Ink
        isFocused -> LiveTvColors.InkMuted
        available -> LiveTvColors.Paper
        else -> LiveTvColors.Faint
    }
    val valueColor = when {
        !available || checked -> labelColor
        isFocused -> LiveTvColors.InkMuted
        else -> LiveTvColors.Graphite
    }

    Surface(
        onClick = { if (available) onToggle() },
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.OptionRowShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = labelColor,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = labelColor,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = labelColor,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
                if (!available) disabled()
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = RowPadding + labelInset, end = RowPadding, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = label,
                style = LiveTvType.optionRow(),
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    if (checked) R.string.livetv_settings_value_on else R.string.livetv_settings_value_off,
                ),
                style = LiveTvType.optionRow(),
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                color = valueColor,
                maxLines = 1,
            )
        }
    }
}
