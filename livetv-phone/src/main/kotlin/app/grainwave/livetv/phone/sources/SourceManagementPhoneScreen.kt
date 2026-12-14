// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Http
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvButtonRow
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvDialogAction
import app.grainwave.livetv.phone.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvNavigationRow
import app.grainwave.livetv.phone.ui.LiveTvPageScaffold
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneConfirmDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvRow
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.LiveTvSectionFooter
import app.grainwave.livetv.phone.ui.LiveTvSwitchRow
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.security.RedactingUrlFormatter
import app.grainwave.livetv.source.EPG_OFFSET_MAX_MINUTES
import app.grainwave.livetv.source.EPG_OFFSET_MIN_MINUTES
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.SourceRefreshRunner
import app.grainwave.livetv.source.formatEpgOffsetMinutes
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private const val DIAGNOSTICS_FILE_NAME = "grainwave-livetv-diagnostics.txt"

/**
 * Phone Live TV source management screen: lists the pinned gateway row followed by
 * configured local sources, with enable/disable, edit, refresh, Send-to-TV,
 * delete confirmation, adult-group PIN unlock, and redacted SAF diagnostics export.
 */
@Composable
fun SourceManagementPhoneScreen(
    onDismiss: () -> Unit,
    onAddSource: () -> Unit = {},
    onSendToTv: (SourceDraft) -> Unit = {},
    onOpenGatewaySettings: () -> Unit = {},
    viewModel: SourceManagementPhoneViewModel? = null,
) {
    val context = LocalContext.current
    val resolvedViewModel = viewModel ?: rememberPhoneSourceManagementViewModel(context, onSendToTv)
    val uiState by resolvedViewModel.state.collectAsState()
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(resolvedViewModel) {
        resolvedViewModel.load()
    }

    DisposableEffect(lifecycleOwner, resolvedViewModel) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    resolvedViewModel.syncPinSession()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) {
                scope.launch { resolvedViewModel.exportDiagnostics(uri.toString()) }
            }
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        LiveTvPageScaffold(
            title = stringResource(R.string.livetv_manage_title),
            onBackClick = onDismiss,
            backDescription = stringResource(R.string.livetv_manage_back),
        ) {
            item(key = "actions") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LiveTvActionButton(
                            text = stringResource(R.string.livetv_manage_add_source),
                            onClick = onAddSource,
                            kind = LiveTvButtonKind.Primary,
                            fullWidth = false,
                            compact = true,
                            icon = Icons.Outlined.Add,
                            modifier = Modifier.weight(1f),
                        )
                        LiveTvActionButton(
                            text = stringResource(R.string.livetv_manage_export_diagnostics),
                            onClick = { exportLauncher.launch(DIAGNOSTICS_FILE_NAME) },
                            kind = LiveTvButtonKind.Glass,
                            fullWidth = false,
                            compact = true,
                            icon = Icons.Outlined.FileDownload,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    when (uiState.exportStatus) {
                        ExportStatus.SUCCESS -> LiveTvSectionFooter(
                            text = stringResource(R.string.livetv_manage_export_success),
                            color = LiveTvPhoneColors.Success,
                        )
                        ExportStatus.FAILED -> LiveTvSectionFooter(
                            text = stringResource(R.string.livetv_manage_export_failed),
                            color = LiveTvPhoneColors.Destructive,
                        )
                        ExportStatus.IDLE -> Unit
                    }
                }
            }

            items(uiState.sources, key = { it.sourceId }) { source ->
                if (source.isGatewayRow()) {
                    GatewaySourceCard(
                        source = source,
                        onOpenGatewaySettings = onOpenGatewaySettings,
                    )
                } else {
                    val sourceId = SourceId(source.sourceId)
                    LocalSourceCard(
                        source = source,
                        isRefreshing = uiState.refreshingSourceId == sourceId,
                        canSendToTv = resolvedViewModel.canSendToTv(source),
                        visibleGroups = resolvedViewModel.visibleGroupsFor(source),
                        hasHiddenAdultGroups = resolvedViewModel.hasHiddenAdultGroups(source),
                        onToggleEnabled = { enabled ->
                            scope.launch { resolvedViewModel.setEnabled(sourceId, enabled) }
                        },
                        onEdit = { resolvedViewModel.startEdit(sourceId) },
                        onRefresh = {
                            scope.launch { resolvedViewModel.refreshSource(sourceId) }
                        },
                        onSendToTv = { resolvedViewModel.sendToTv(sourceId) },
                        onDelete = { resolvedViewModel.requestDelete(sourceId) },
                        onUnlockAdultGroups = {
                            resolvedViewModel.requestUnlockAdultGroups(sourceId)
                        },
                    )
                }
            }
        }
    }

    uiState.pendingDelete?.let { pending ->
        DeleteConfirmDialog(
            label = pending.label,
            onConfirm = { scope.launch { resolvedViewModel.confirmDelete() } },
            onDismiss = resolvedViewModel::dismissDelete,
        )
    }

    uiState.editingSource?.let { editing ->
        EditSourceDialog(
            state = editing,
            onLabelChange = resolvedViewModel::updateEditLabel,
            onPlaylistUrlChange = resolvedViewModel::updateEditPlaylistUrl,
            onEpgUrlChange = resolvedViewModel::updateEditEpgUrl,
            onHeadersChange = resolvedViewModel::updateEditHeadersText,
            onOffsetStep = resolvedViewModel::stepEditEpgOffsetMinutes,
            onSave = { scope.launch { resolvedViewModel.saveEdit() } },
            onDismiss = resolvedViewModel::dismissEdit,
        )
    }

    if (uiState.pinPromptSourceId != null) {
        AdultPinUnlockDialog(
            isError = uiState.pinError,
            remainingAttempts = uiState.pinRemainingAttempts,
            pauseUntilMs = uiState.pinPauseUntilMs,
            onSubmit = { pin -> scope.launch { resolvedViewModel.submitAdultPin(pin) } },
            onDismiss = resolvedViewModel::dismissAdultPinPrompt,
        )
    }
}

@Composable
private fun rememberPhoneSourceManagementViewModel(
    context: Context,
    onSendToTv: (SourceDraft) -> Unit,
): SourceManagementPhoneViewModel {
    val database: LiveTvDatabase = koinInject()
    val preferences: LiveTvPreferences = koinInject()
    val credentialVault: CredentialVault = koinInject()
    val liveTvPin: LiveTvPin = koinInject()
    val refreshRunner: SourceRefreshRunner = koinInject()
    val guideWindowCache: GuideWindowCache = koinInject()
    val appContext = context.applicationContext
    val appVersion =
        remember(appContext) {
            runCatching {
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
            }.getOrNull().orEmpty().ifBlank { "unknown" }
        }

    return remember(database, preferences, credentialVault, liveTvPin, refreshRunner, guideWindowCache, appContext, onSendToTv) {
        SourceManagementPhoneViewModel(
            sourceListReader = RoomSourceListReader(database),
            configUpdater = RoomSourceConfigUpdater(database),
            refreshTrigger = SourceRefreshTrigger { sourceId -> refreshRunner.refreshSource(sourceId) },
            sourceDeleter = RoomSourceDeleter(database),
            credentialVault = credentialVault,
            liveTvPin = liveTvPin,
            diagnosticsWriter = DiagnosticsWriter { uriString, content ->
                withContext(Dispatchers.IO) {
                    appContext.contentResolver.openOutputStream(Uri.parse(uriString))?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                        out.flush()
                        true
                    } ?: false
                }
            },
            onSendToTv = onSendToTv,
            activeSourceIdProvider = { preferences.activeSourceId.first() },
            setActiveSourceId = preferences::setActiveSourceId,
            appVersion = appVersion,
            onOffsetChanged = guideWindowCache::invalidateForSourceChange,
        )
    }
}

@Composable
private fun GatewaySourceCard(
    source: LiveSourceEntity,
    onOpenGatewaySettings: () -> Unit,
) {
    val title = source.label.ifBlank { stringResource(R.string.livetv_manage_gateway_default_label) }
    LiveTvSectionCard {
        LiveTvRow(
            label = title,
            description = stringResource(R.string.livetv_manage_gateway_summary),
            value = stringResource(R.string.livetv_manage_gateway_pinned),
        )
        LiveTvNavigationRow(
            label = stringResource(R.string.livetv_manage_open_gateway_settings),
            onClick = onOpenGatewaySettings,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalSourceCard(
    source: LiveSourceEntity,
    isRefreshing: Boolean,
    canSendToTv: Boolean,
    visibleGroups: List<String>,
    hasHiddenAdultGroups: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onRefresh: () -> Unit,
    onSendToTv: () -> Unit,
    onDelete: () -> Unit,
    onUnlockAdultGroups: () -> Unit,
) {
    val enabledCd = stringResource(R.string.livetv_manage_enabled_cd, source.label)
    val kindLabel =
        when (source.kind.uppercase(Locale.ROOT)) {
            SourceKind.GATEWAY.name -> stringResource(R.string.livetv_manage_kind_gateway)
            else -> stringResource(R.string.livetv_manage_kind_m3u)
        }
    val refreshLabel =
        source.lastRefreshMs?.let { ms ->
            stringResource(
                R.string.livetv_manage_last_refresh,
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms)),
            )
        } ?: stringResource(R.string.livetv_manage_last_refresh_never)

    LiveTvSectionCard {
        LiveTvSwitchRow(
            label = source.label,
            description = kindLabel,
            checked = source.enabled,
            onCheckedChange = onToggleEnabled,
            modifier = Modifier.semantics { contentDescription = enabledCd },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liveTvRowDivider(show = true)
                .padding(
                    horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                    vertical = LiveTvPhoneDimens.RowVerticalPadding,
                ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.livetv_manage_counts,
                    source.channelCount,
                    source.epgMatchedCount,
                ),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.OnSurface,
            )
            Text(
                text = refreshLabel,
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
            val lastError = source.lastRefreshError?.takeIf { it.isNotBlank() }
            if (lastError != null) {
                Text(
                    text = stringResource(
                        R.string.livetv_manage_last_error,
                        RedactingUrlFormatter.redactText(lastError),
                    ),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.Destructive,
                )
            }
            if (visibleGroups.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.livetv_manage_adult_groups_visible,
                        visibleGroups.joinToString(", "),
                    ),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
            if (hasHiddenAdultGroups) {
                Text(
                    text = stringResource(R.string.livetv_manage_adult_hidden_notice),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.Warning,
                )
            }
            if (!canSendToTv) {
                Text(
                    text = stringResource(R.string.livetv_manage_local_file_stays_on_phone),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }

        if (hasHiddenAdultGroups) {
            LiveTvButtonRow(
                label = stringResource(R.string.livetv_manage_adult_unlock),
                labelColor = LiveTvPhoneColors.OnSurface,
                onClick = onUnlockAdultGroups,
            )
        }

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .liveTvRowDivider(show = true)
                .padding(horizontal = LiveTvPhoneDimens.RowHorizontalPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveTvControlPill(
                label = stringResource(R.string.livetv_manage_action_edit),
                icon = Icons.Outlined.Edit,
                onClick = onEdit,
            )
            LiveTvControlPill(
                label = stringResource(
                    if (isRefreshing) {
                        R.string.livetv_manage_action_refreshing
                    } else {
                        R.string.livetv_manage_action_refresh
                    },
                ),
                icon = Icons.Outlined.Refresh,
                enabled = !isRefreshing,
                onClick = onRefresh,
            )
            LiveTvControlPill(
                label = stringResource(R.string.livetv_manage_action_send_to_tv),
                icon = Icons.Outlined.Tv,
                enabled = canSendToTv,
                onClick = onSendToTv,
            )
            LiveTvControlPill(
                label = stringResource(R.string.livetv_manage_action_delete),
                icon = Icons.Outlined.DeleteOutline,
                destructive = true,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun DeleteConfirmDialog(
    label: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    LiveTvPhoneConfirmDialog(
        title = stringResource(R.string.livetv_manage_delete_title, label),
        body = stringResource(R.string.livetv_manage_delete_body),
        confirmLabel = stringResource(R.string.livetv_manage_delete_confirm),
        dismissLabel = stringResource(R.string.livetv_manage_delete_cancel),
        destructive = true,
        icon = Icons.Outlined.DeleteOutline,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
private fun EditSourceDialog(
    state: EditSourceState,
    onLabelChange: (String) -> Unit,
    onPlaylistUrlChange: (String) -> Unit,
    onEpgUrlChange: (String) -> Unit,
    onHeadersChange: (String) -> Unit,
    onOffsetStep: (Int) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    LiveTvPhoneDialog(
        title = stringResource(R.string.livetv_manage_edit_title),
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_manage_edit_save),
                onClick = onSave,
                style = LiveTvDialogActionStyle.Primary,
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_manage_edit_cancel),
                onClick = onDismiss,
            ),
        ),
    ) {
        LiveTvTextField(
            value = state.label,
            onValueChange = onLabelChange,
            placeholder = stringResource(R.string.livetv_manage_edit_label_hint),
            icon = Icons.Outlined.Label,
            isError = state.error == EditSourceError.EMPTY_LABEL,
            showsClearButton = true,
        )
        if (state.useLocalFile) {
            Text(
                text = stringResource(R.string.livetv_manage_edit_local_file_note),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
        } else {
            LiveTvTextField(
                value = state.playlistUrl,
                onValueChange = onPlaylistUrlChange,
                placeholder = stringResource(R.string.livetv_manage_edit_playlist_hint),
                icon = Icons.Outlined.Link,
                keyboardType = KeyboardType.Uri,
                isError = state.error == EditSourceError.EMPTY_PLAYLIST,
                showsClearButton = true,
            )
        }
        LiveTvTextField(
            value = state.epgUrl,
            onValueChange = onEpgUrlChange,
            placeholder = stringResource(R.string.livetv_manage_edit_epg_hint),
            icon = Icons.Outlined.Link,
            keyboardType = KeyboardType.Uri,
            showsClearButton = true,
        )
        LiveTvTextField(
            value = state.headersText,
            onValueChange = onHeadersChange,
            placeholder = stringResource(R.string.livetv_manage_edit_headers_hint),
            icon = Icons.Outlined.Http,
            singleLine = false,
            minLines = 2,
            maxLines = 4,
            imeAction = ImeAction.Default,
        )
        if (state.isM3uSource) {
            EpgOffsetStepperRow(
                offsetMinutes = state.epgOffsetMinutes,
                onStep = onOffsetStep,
            )
        }
        state.error?.let { err ->
            val msg =
                when (err) {
                    EditSourceError.EMPTY_LABEL ->
                        stringResource(R.string.livetv_manage_edit_error_label)
                    EditSourceError.EMPTY_PLAYLIST ->
                        stringResource(R.string.livetv_manage_edit_error_playlist)
                }
            LiveTvErrorText(text = msg)
        }
    }
}

@Composable
private fun EpgOffsetStepperRow(
    offsetMinutes: Int,
    onStep: (Int) -> Unit,
) {
    val shape = RoundedCornerShape(LiveTvPhoneDimens.FieldCorner)
    val decreaseCd = stringResource(R.string.livetv_manage_edit_epg_offset_decrease_cd)
    val increaseCd = stringResource(R.string.livetv_manage_edit_epg_offset_increase_cd)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvPhoneColors.FieldFill)
            .border(1.dp, LiveTvPhoneColors.FieldBorder, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.livetv_manage_edit_epg_offset_label),
            style = LiveTvPhoneText.RowLabel,
            color = LiveTvPhoneColors.OnSurface,
            modifier = Modifier.weight(1f),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EpgOffsetStepButton(
                icon = Icons.Outlined.Remove,
                description = decreaseCd,
                enabled = offsetMinutes > EPG_OFFSET_MIN_MINUTES,
                onClick = { onStep(-1) },
            )
            Text(
                text = formatEpgOffsetMinutes(offsetMinutes),
                style = LiveTvPhoneText.RowLabel.copy(fontFeatureSettings = "tnum"),
                color = LiveTvPhoneColors.OnSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 84.dp),
            )
            EpgOffsetStepButton(
                icon = Icons.Outlined.Add,
                description = increaseCd,
                enabled = offsetMinutes < EPG_OFFSET_MAX_MINUTES,
                onClick = { onStep(1) },
            )
        }
    }
}

@Composable
private fun EpgOffsetStepButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(34.dp)
            .clip(CircleShape)
            .background(LiveTvPhoneColors.ControlPillBg)
            .border(1.dp, LiveTvPhoneColors.Outline, CircleShape)
            .alpha(if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LiveTvPhoneColors.OnSurface,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun AdultPinUnlockDialog(
    isError: Boolean,
    remainingAttempts: Int?,
    pauseUntilMs: Long?,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var pinInput by remember { mutableStateOf("") }
    var nowMs by remember(pauseUntilMs) { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(pauseUntilMs) {
        val target = pauseUntilMs ?: return@LaunchedEffect
        while (nowMs < target) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val remainingPauseMs = pauseUntilMs?.let { (it - nowMs).coerceAtLeast(0L) } ?: 0L
    val isPaused = remainingPauseMs > 0L

    LiveTvPhoneDialog(
        title = stringResource(R.string.livetv_manage_adult_pin_title),
        icon = Icons.Outlined.LockOpen,
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_manage_adult_pin_confirm),
                onClick = { onSubmit(pinInput) },
                style = LiveTvDialogActionStyle.Primary,
                enabled = !isPaused && pinInput.length >= LiveTvPin.MIN_PIN_LENGTH,
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_manage_edit_cancel),
                onClick = onDismiss,
            ),
        ),
    ) {
        LiveTvTextField(
            value = pinInput,
            onValueChange = { raw -> pinInput = raw.filter { it in '0'..'9' }.take(LiveTvPin.MAX_PIN_LENGTH) },
            placeholder = stringResource(R.string.livetv_manage_adult_pin_hint),
            icon = Icons.Outlined.Lock,
            isSecure = true,
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done,
            isError = isError || isPaused,
        )
        if (isPaused) {
            val remainingSeconds = ((remainingPauseMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            val duration =
                if (remainingSeconds < 60) {
                    pluralStringResource(R.plurals.livetv_manage_adult_pin_pause_seconds, remainingSeconds, remainingSeconds)
                } else {
                    val minutes = ((remainingSeconds + 59) / 60).coerceAtLeast(1)
                    pluralStringResource(R.plurals.livetv_manage_adult_pin_pause_minutes, minutes, minutes)
                }
            LiveTvErrorText(text = stringResource(R.string.livetv_manage_adult_pin_paused, duration))
        } else if (isError) {
            val errorText =
                if (remainingAttempts != null && remainingAttempts > 0) {
                    pluralStringResource(
                        R.plurals.livetv_manage_adult_pin_error_attempts,
                        remainingAttempts,
                        remainingAttempts,
                    )
                } else {
                    stringResource(R.string.livetv_manage_adult_pin_error)
                }
            LiveTvErrorText(text = errorText)
        }
    }
}
