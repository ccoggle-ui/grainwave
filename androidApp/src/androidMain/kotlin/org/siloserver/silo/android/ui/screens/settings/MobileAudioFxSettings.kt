// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.grainwave.audiofx.AudioFxSettings
import java.io.IOException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun MobilePlaybackAudioFxRows() {
    val settings: AudioFxSettings = koinInject()
    val state by settings.state.collectAsState()
    val scope = rememberCoroutineScope()
    var saveFailed by remember { mutableStateOf(false) }

    fun update(action: suspend () -> Unit) {
        scope.launch {
            saveFailed = false
            try {
                action()
            } catch (_: IOException) {
                saveFailed = true
            }
        }
    }

    SettingsSwitchRow(
        label = stringResource(CommonR.string.grainwave_audioFx_clearVoices),
        description = stringResource(CommonR.string.grainwave_audioFx_clearVoicesDescription),
        checked = state.clearVoices,
        onCheckedChange = { enabled -> update { settings.setClearVoices(enabled) } },
    )
    SettingsSwitchRow(
        label = stringResource(CommonR.string.grainwave_audioFx_nightSound),
        description = stringResource(CommonR.string.grainwave_audioFx_nightSoundDescription),
        checked = state.nightSound,
        onCheckedChange = { enabled -> update { settings.setNightSound(enabled) } },
    )
    if (saveFailed) {
        SettingsProse(body = stringResource(CommonR.string.grainwave_audioFx_saveFailed))
    }
}
