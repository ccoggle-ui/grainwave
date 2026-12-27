// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.ui.screens.player

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.player.AudioOutput
import org.siloserver.silo.common.player.AudioOutputPath
import org.siloserver.silo.common.player.audio.AudioFxAvailability
import org.siloserver.silo.common.player.audio.FilmAudioFxController

@Composable
internal fun MobilePlayerAudioFxSection(
    inWatchParty: Boolean,
    audioOutput: AudioOutput?,
) {
    val controller: FilmAudioFxController = koinInject()
    val state by controller.state.collectAsState()
    val availability by controller.availability.collectAsState()
    val available = availability is AudioFxAvailability.Available
    val pendingNextTitle = inWatchParty &&
        available &&
        state.anyEnabled &&
        audioOutput != null &&
        audioOutput.path != AudioOutputPath.Pcm &&
        !audioOutput.tunneled
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveFailedMessage = stringResource(CommonR.string.grainwave_audioFx_saveFailed)

    fun update(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (_: IOException) {
                Toast.makeText(context, saveFailedMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(modifier = Modifier.padding(horizontal = 4.dp)) {
        PlayerSectionHeader(stringResource(CommonR.string.grainwave_audioFx_section))
        PlayerGroup {
            PlayerSwitchRow(
                label = stringResource(CommonR.string.grainwave_audioFx_clearVoices),
                checked = state.clearVoices,
                enabled = available,
                onCheckedChange = { enabled -> update { controller.setClearVoices(enabled) } },
            )
            PlayerSwitchRow(
                label = stringResource(CommonR.string.grainwave_audioFx_nightSound),
                checked = state.nightSound,
                enabled = available,
                separator = true,
                onCheckedChange = { enabled -> update { controller.setNightSound(enabled) } },
            )
        }
        if (!available) {
            PlayerFootnote(stringResource(CommonR.string.grainwave_audioFx_unavailable))
        } else {
            if (pendingNextTitle) {
                PlayerFootnote(stringResource(CommonR.string.grainwave_audioFx_watchPartyNextTitle))
            }
            PlayerFootnote(stringResource(CommonR.string.grainwave_audioFx_receiverNote))
        }
    }
}
