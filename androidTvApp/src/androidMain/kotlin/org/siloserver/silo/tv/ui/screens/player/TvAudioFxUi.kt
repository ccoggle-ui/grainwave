// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.tv.ui.screens.player

import android.widget.Toast
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import java.io.IOException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.i18n.displayUppercase
import org.siloserver.silo.common.player.AudioOutput
import org.siloserver.silo.common.player.AudioOutputPath
import org.siloserver.silo.common.player.audio.AudioFxAvailability
import org.siloserver.silo.common.player.audio.FilmAudioFxController

private val AudioFxRowPadding = 10.dp

internal fun audioFxStartsNextTitle(
    inWatchParty: Boolean,
    available: Boolean,
    anyEnabled: Boolean,
    audioOutput: AudioOutput?,
): Boolean =
    inWatchParty &&
        available &&
        anyEnabled &&
        audioOutput != null &&
        audioOutput.path != AudioOutputPath.Pcm &&
        !audioOutput.tunneled

/**
 * Sound-effect switches for the TV player's Audio menu. Returns whether this
 * section claimed [entryFocusRequester] so the Timing row below does not also
 * attach it.
 */
@Composable
internal fun TvHudAudioFxSection(
    enabled: Boolean,
    takesEntryFocus: Boolean,
    entryFocusRequester: FocusRequester,
    entryModifier: Modifier,
    inWatchParty: Boolean,
    audioOutput: AudioOutput?,
    audioDelayEnabled: Boolean,
): Boolean {
    val controller: FilmAudioFxController = koinInject()
    val state by controller.state.collectAsState()
    val availability by controller.availability.collectAsState()
    val available = availability is AudioFxAvailability.Available
    val rowEnabled = enabled && available
    val clearVoicesClaimsEntry = takesEntryFocus && available
    val unavailableFallbackClaimsEntry = takesEntryFocus && !available && !audioDelayEnabled
    val pendingNextTitle = audioFxStartsNextTitle(
        inWatchParty = inWatchParty,
        available = available,
        anyEnabled = state.anyEnabled,
        audioOutput = audioOutput,
    )
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveFailedMessage = stringResource(CommonR.string.grainwave_audioFx_saveFailed)
    val onLabel = stringResource(CommonR.string.options_on)
    val offLabel = stringResource(CommonR.string.options_off)

    LaunchedEffect(unavailableFallbackClaimsEntry) {
        if (unavailableFallbackClaimsEntry) {
            withFrameNanos { }
            runCatching { entryFocusRequester.requestFocus() }
        }
    }

    fun update(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (_: IOException) {
                Toast.makeText(context, saveFailedMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(CommonR.string.grainwave_audioFx_section).displayUppercase(),
            style = TvPlayerType.Eyebrow,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = AudioFxRowPadding, end = AudioFxRowPadding, bottom = 8.dp),
        )
        HudFocusedSettingRow(
            label = stringResource(CommonR.string.grainwave_audioFx_clearVoices),
            value = if (state.clearVoices) onLabel else offLabel,
            enabled = rowEnabled,
            showsChevron = false,
            entryFocusRequester = entryFocusRequester.takeIf { clearVoicesClaimsEntry },
            modifier = (if (clearVoicesClaimsEntry) entryModifier else Modifier).semantics {
                role = Role.Switch
                toggleableState = ToggleableState(state.clearVoices)
            },
            onActivate = { update { controller.setClearVoices(!state.clearVoices) } },
        )
        HudFocusedSettingRow(
            label = stringResource(CommonR.string.grainwave_audioFx_nightSound),
            value = if (state.nightSound) onLabel else offLabel,
            enabled = rowEnabled,
            showsChevron = false,
            modifier = Modifier.semantics {
                role = Role.Switch
                toggleableState = ToggleableState(state.nightSound)
            },
            onActivate = { update { controller.setNightSound(!state.nightSound) } },
        )
        if (!available) {
            Text(
                text = stringResource(CommonR.string.grainwave_audioFx_unavailable),
                style = TvPlayerType.RowDetail,
                modifier = Modifier
                    .then(
                        if (unavailableFallbackClaimsEntry) {
                            Modifier
                                .focusRequester(entryFocusRequester)
                                .then(entryModifier)
                                .focusable()
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = AudioFxRowPadding, vertical = 6.dp),
            )
        } else {
            if (pendingNextTitle) {
                Text(
                    text = stringResource(CommonR.string.grainwave_audioFx_watchPartyNextTitle),
                    style = TvPlayerType.RowDetail,
                    modifier = Modifier.padding(horizontal = AudioFxRowPadding, vertical = 6.dp),
                )
            }
            Text(
                text = stringResource(CommonR.string.grainwave_audioFx_receiverNote),
                style = TvPlayerType.RowDetail,
                modifier = Modifier.padding(horizontal = AudioFxRowPadding, vertical = 6.dp),
            )
        }
    }
    return clearVoicesClaimsEntry || unavailableFallbackClaimsEntry
}
