// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.discovery.GatewayLocator
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvGatewayPrefs
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.reminders.nextReminderLeadMinutes
import java.net.URI
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Live TV settings, opened from the TV Settings General pane.
 *
 * Gateway status, the manual gateway URL override (a ten-foot text field that raises the stock
 * keyboard and saves through [LiveTvPreferences.setManualOverrideUrl] then re-runs
 * [GatewayLocator.refresh]), the prefer-LAN switch, and the three Live TV preferences every other
 * Live TV surface reads from `livetv_prefs`: the start-buffer preset the player is built with,
 * whether sports scores stay hidden, and the reminders lead time. Each of the three is one [Button]:
 * SELECT moves it to its next option and the row shows the value now in force.
 *
 * Every control is a tv-material [Button] or the text field, so the D-pad walks the screen in one
 * vertical order. Renders as a full-screen [Dialog] so the upstream settings seam stays one row plus
 * one call.
 */
@Composable
fun LiveTvSettingsScreen(onDismiss: () -> Unit) {
    val availability = rememberLiveTvAvailability()
    val preferences: LiveTvPreferences = koinInject()
    val gatewayLocator: GatewayLocator = koinInject()
    val prefs: LiveTvGatewayPrefs by remember { preferences.state }
        .collectAsState(initial = LiveTvGatewayPrefs())
    val scope = rememberCoroutineScope()

    // Null until the viewer types, so the field follows whatever the store holds (including a
    // debug broadcast write) until it is edited here.
    var draftOverride by remember { mutableStateOf<String?>(null) }
    val overrideValue = draftOverride ?: prefs.manualOverrideUrl.orEmpty()
    var validationErrorRes by remember { mutableStateOf<Int?>(null) }
    var isGatewayRequestInFlight by remember { mutableStateOf(false) }
    val isManualMode = !prefs.manualOverrideUrl.isNullOrBlank()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 48.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp, vertical = 20.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_settings_dialog_title),
                            style = MaterialTheme.typography.headlineSmall,
                        )

                        SectionHeader(text = stringResource(R.string.livetv_settings_section_connection))
                        SettingsLine(
                            label = stringResource(R.string.livetv_settings_connection_mode_label),
                            value = stringResource(
                                if (isManualMode) {
                                    R.string.livetv_settings_connection_mode_manual
                                } else {
                                    R.string.livetv_settings_connection_mode_automatic
                                },
                            ),
                        )
                        ConnectionStatusBlock(
                            availability = availability,
                            isChecking = isGatewayRequestInFlight,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.border),
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        HelpText(text = stringResource(R.string.livetv_settings_connection_overview))

                        Text(
                            text = stringResource(R.string.livetv_settings_manual_url_label),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        HelpText(
                            text = stringResource(
                                R.string.livetv_settings_manual_url_example_caption,
                                stringResource(R.string.livetv_settings_manual_url_example),
                            ),
                        )
                        GatewayUrlField(
                            value = overrideValue,
                            onValueChange = {
                                draftOverride = it
                                validationErrorRes = null
                            },
                            isError = validationErrorRes != null,
                        )
                        validationErrorRes?.let { errorRes ->
                            val errorText = stringResource(errorRes)
                            Text(
                                text = errorText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    error(errorText)
                                },
                            )
                        }
                        HelpText(text = stringResource(R.string.livetv_settings_manual_url_help))
                        HelpText(text = stringResource(R.string.livetv_settings_manual_url_recovery))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                enabled = !isGatewayRequestInFlight,
                                onClick = {
                                    val errorRes = validateGatewayAddress(overrideValue)
                                    if (errorRes != null) {
                                        validationErrorRes = errorRes
                                        return@Button
                                    }
                                    validationErrorRes = null
                                    val trimmed = overrideValue.trim()
                                    isGatewayRequestInFlight = true
                                    scope.launch {
                                        try {
                                            preferences.setManualOverrideUrl(trimmed.ifEmpty { null })
                                            gatewayLocator.refresh()
                                        } finally {
                                            isGatewayRequestInFlight = false
                                        }
                                    }
                                },
                            ) {
                                Text(text = stringResource(R.string.livetv_settings_manual_url_save))
                            }
                            Button(
                                enabled = !isGatewayRequestInFlight,
                                onClick = {
                                    draftOverride = ""
                                    validationErrorRes = null
                                    isGatewayRequestInFlight = true
                                    scope.launch {
                                        try {
                                            preferences.setManualOverrideUrl(null)
                                            gatewayLocator.refresh()
                                        } finally {
                                            isGatewayRequestInFlight = false
                                        }
                                    }
                                },
                            ) {
                                Text(text = stringResource(R.string.livetv_settings_use_automatic))
                            }
                        }

                        SettingsChoice(
                            label = stringResource(R.string.livetv_settings_prefer_lan),
                            value = stringResource(
                                if (prefs.preferLan) R.string.livetv_settings_value_on else R.string.livetv_settings_value_off,
                            ),
                            onClick = { scope.launch { preferences.setPreferLan(!prefs.preferLan) } },
                        )
                        HelpText(text = stringResource(R.string.livetv_settings_prefer_lan_help))

                        SectionHeader(text = stringResource(R.string.livetv_settings_section_playback))
                        SettingsChoice(
                            label = stringResource(R.string.livetv_settings_start_buffer),
                            value = stringResource(prefs.startBufferPreset.labelRes),
                            onClick = {
                                scope.launch {
                                    preferences.setStartBufferPreset(LiveStartBufferPreset.next(prefs.startBufferPreset))
                                }
                            },
                        )
                        HelpText(text = stringResource(R.string.livetv_settings_start_buffer_options))

                        SectionHeader(text = stringResource(R.string.livetv_settings_section_sports_reminders))
                        SettingsChoice(
                            label = stringResource(R.string.livetv_settings_hide_scores),
                            value = stringResource(
                                if (prefs.hideSportsScores) {
                                    R.string.livetv_settings_value_on
                                } else {
                                    R.string.livetv_settings_value_off
                                }
                            ),
                            onClick = { scope.launch { preferences.setHideSportsScores(!prefs.hideSportsScores) } },
                        )
                        HelpText(text = stringResource(R.string.livetv_settings_hide_scores_help))
                        SettingsChoice(
                            label = stringResource(R.string.livetv_settings_reminders_lead),
                            value = stringResource(
                                R.string.livetv_settings_reminders_lead_value,
                                prefs.reminderLeadMinutes,
                            ),
                            onClick = {
                                scope.launch {
                                    preferences.setReminderLeadMinutes(nextReminderLeadMinutes(prefs.reminderLeadMinutes))
                                }
                            },
                        )
                        HelpText(text = stringResource(R.string.livetv_settings_reminders_lead_options))

                        Button(onClick = onDismiss) {
                            Text(text = stringResource(R.string.livetv_settings_close))
                        }
                    }
                }
            }
        }
    }
}

/** The label for a start-buffer preset; the presets themselves live in `:livetv-core`. */
private val LiveStartBufferPreset.labelRes: Int
    get() = when (this) {
        LiveStartBufferPreset.FAST -> R.string.livetv_settings_start_buffer_fast
        LiveStartBufferPreset.BALANCED -> R.string.livetv_settings_start_buffer_balanced
        LiveStartBufferPreset.STABLE -> R.string.livetv_settings_start_buffer_stable
    }

/**
 * One selectable settings row: the label plus the value in force, and a click that moves the
 * preference to its next option.
 *
 * A tv-material [Button] rather than a bare Row, because that is what gives the row a D-pad stop and
 * a focus ring; the captions under each row say what the options mean.
 */
@Composable
private fun SettingsChoice(
    label: String,
    value: String,
    onClick: () -> Unit,
) {
    Button(onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = label, style = MaterialTheme.typography.titleMedium)
            Text(text = value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/**
 * The gateway URL override field.
 *
 * A stock-keyboard text entry for a remote: SELECT raises the keyboard instead of walking focus
 * away, and up/down is handed to the focus manager so a single-line field can never trap the D-pad
 * in itself (the field would otherwise spend the vertical keys on cursor moves it cannot make).
 * Nothing here logs the value.
 */
@Composable
private fun GatewayUrlField(
    value: String,
    onValueChange: (String) -> Unit,
    isError: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.small
    val borderColor = when {
        focused -> MaterialTheme.colorScheme.primary
        isError -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.border
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.hasFocus }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> {
                        focusManager.moveFocus(FocusDirection.Down)
                        true
                    }

                    Key.DirectionUp -> {
                        focusManager.moveFocus(FocusDirection.Up)
                        true
                    }

                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        keyboardController?.show()
                        true
                    }

                    else -> false
                }
            }
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
            .border(
                width = 1.dp,
                color = borderColor,
                shape = shape,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { innerTextField ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            text = stringResource(R.string.livetv_settings_manual_url_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
        )
    }
}

/** One label/value pair in the ten-foot settings list. */
@Composable
private fun SettingsLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.titleMedium)
        Text(text = value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun HelpText(
    text: String,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = overflow,
    )
}

@Composable
private fun ConnectionStatusBlock(
    availability: LiveTvAvailability,
    isChecking: Boolean,
) {
    if (isChecking) {
        SettingsLine(
            label = stringResource(R.string.livetv_settings_connection_status_label),
            value = stringResource(R.string.livetv_settings_connection_status_checking),
        )
        return
    }
    when (availability) {
        is LiveTvAvailability.Enabled -> {
            SettingsLine(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_settings_connection_status_connected),
            )
            val safeAddress = remember(availability.gatewayBaseUrl) {
                safeDisplayGatewayAddress(availability.gatewayBaseUrl)
            }
            if (safeAddress != null) {
                HelpText(
                    text = safeAddress,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        LiveTvAvailability.NotEnabled -> {
            SettingsLine(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_status_not_enabled),
            )
            HelpText(
                text = stringResource(R.string.livetv_settings_connection_status_not_enabled),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        LiveTvAvailability.NoGateway -> {
            SettingsLine(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_settings_connection_status_no_gateway),
            )
            HelpText(
                text = stringResource(R.string.livetv_settings_connection_status_no_gateway_help),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        LiveTvAvailability.Unknown -> {
            SettingsLine(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_settings_connection_status_unknown),
            )
            HelpText(
                text = stringResource(R.string.livetv_settings_connection_status_unknown_help),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Validates a manual gateway URL draft on TV save without echoing user input.
 * Returns null when blank (automatic discovery) or syntactically valid.
 */
@StringRes
private fun validateGatewayAddress(raw: String): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isWhitespace() }) return R.string.livetv_settings_manual_url_error_whitespace
    if (trimmed.contains('?') || trimmed.contains('#')) {
        return R.string.livetv_settings_manual_url_error_query_fragment
    }
    val uri = runCatching { URI(trimmed) }.getOrNull()
        ?: return R.string.livetv_settings_manual_url_error_invalid
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") {
        return R.string.livetv_settings_manual_url_error_scheme
    }
    if (uri.rawUserInfo != null) {
        return R.string.livetv_settings_manual_url_error_userinfo
    }
    val authority = uri.rawAuthority
    if (authority.isNullOrBlank()) {
        return R.string.livetv_settings_manual_url_error_invalid
    }
    if (authority.contains('@')) {
        return R.string.livetv_settings_manual_url_error_userinfo
    }
    if (authority.endsWith(':')) {
        return R.string.livetv_settings_manual_url_error_port
    }
    if (uri.host.isNullOrBlank()) {
        return R.string.livetv_settings_manual_url_error_invalid
    }
    if (uri.port != -1 && uri.port !in 1..65535) {
        return R.string.livetv_settings_manual_url_error_port
    }
    return null
}

/**
 * Formats an enabled gateway URL for display without user-info, query, or fragment.
 * Returns null if the URL is malformed or unsafe to show.
 */
private fun safeDisplayGatewayAddress(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
    val port = uri.port
    if (port != -1 && port !in 1..65535) return null
    val portSuffix = if (port != -1) ":$port" else ""
    val path = uri.rawPath.orEmpty()
    return "$scheme://$host$portSuffix$path"
}
