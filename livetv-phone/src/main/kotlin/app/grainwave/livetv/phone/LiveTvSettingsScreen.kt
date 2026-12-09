// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.discovery.LiveTvGatewayPrefs
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.reminders.nextReminderLeadMinutes
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Live TV settings, opened from the phone Settings overview row and from the Live TV overflow menu.
 *
 * Gateway status, the manual gateway URL override, the prefer-LAN switch, and the three Live TV
 * preferences the TV settings also expose: the start-buffer preset the player is built with, whether
 * sports scores stay hidden, and the reminder lead time. Each value is written through
 * [LiveTvPreferences], the same store the TV reads.
 *
 * A full-screen [Dialog], so the upstream settings seam stays one row plus one call.
 */
@Composable
fun LiveTvSettingsScreen(onDismiss: () -> Unit) {
    val availability = rememberLiveTvAvailability()
    val preferences: LiveTvPreferences = koinInject()
    val prefs: LiveTvGatewayPrefs by remember { preferences.state }.collectAsState(initial = LiveTvGatewayPrefs())
    val scope = rememberCoroutineScope()
    var overrideUrl by rememberSaveable(prefs.manualOverrideUrl) {
        mutableStateOf(prefs.manualOverrideUrl.orEmpty())
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_settings_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = stringResource(R.string.livetv_settings_gateway),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = statusLabel(availability),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = overrideUrl,
                    onValueChange = { overrideUrl = it },
                    label = { Text(stringResource(R.string.livetv_settings_manual_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            scope.launch { preferences.setManualOverrideUrl(overrideUrl) }
                        },
                    ) {
                        Text(stringResource(R.string.livetv_settings_save))
                    }
                    TextButton(
                        onClick = {
                            overrideUrl = ""
                            scope.launch { preferences.setManualOverrideUrl(null) }
                        },
                    ) {
                        Text(stringResource(R.string.livetv_settings_clear))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.livetv_settings_prefer_lan),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Switch(
                        checked = prefs.preferLan,
                        onCheckedChange = { preferLan ->
                            scope.launch { preferences.setPreferLan(preferLan) }
                        },
                    )
                }
                Text(
                    text = stringResource(R.string.livetv_settings_prefer_lan_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.livetv_phone_settings_start_buffer),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    TextButton(
                        onClick = {
                            scope.launch {
                                preferences.setStartBufferPreset(LiveStartBufferPreset.next(prefs.startBufferPreset))
                            }
                        },
                    ) {
                        Text(stringResource(prefs.startBufferPreset.labelRes))
                    }
                }
                Text(
                    text = stringResource(R.string.livetv_phone_settings_start_buffer_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.livetv_phone_settings_hide_scores),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Switch(
                        checked = prefs.hideSportsScores,
                        onCheckedChange = { hide ->
                            scope.launch { preferences.setHideSportsScores(hide) }
                        },
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.livetv_phone_settings_reminders_lead),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    TextButton(
                        onClick = {
                            scope.launch {
                                preferences.setReminderLeadMinutes(nextReminderLeadMinutes(prefs.reminderLeadMinutes))
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                R.string.livetv_phone_settings_reminders_lead_value,
                                prefs.reminderLeadMinutes,
                            ),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.livetv_phone_settings_reminders_lead_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.livetv_settings_back))
                }
            }
        }
    }
}

/** The label for a start-buffer preset; the presets themselves live in `:livetv-core`. */
private val LiveStartBufferPreset.labelRes: Int
    get() = when (this) {
        LiveStartBufferPreset.FAST -> R.string.livetv_phone_settings_start_buffer_fast
        LiveStartBufferPreset.BALANCED -> R.string.livetv_phone_settings_start_buffer_balanced
        LiveStartBufferPreset.STABLE -> R.string.livetv_phone_settings_start_buffer_stable
    }
