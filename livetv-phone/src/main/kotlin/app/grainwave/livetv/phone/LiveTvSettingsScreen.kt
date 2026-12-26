// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.backup.BackupRelay
import app.grainwave.livetv.backup.BackupRepository
import app.grainwave.livetv.backup.RestoreSummary
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.discovery.GatewayLocator
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvGatewayPrefs
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.guide.custom.GuideCustomizationResolver
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.phone.backup.PhoneCreateBackupDialog
import app.grainwave.livetv.phone.backup.PhoneRestoreFromCodeDialog
import app.grainwave.livetv.phone.backup.PhoneRestoreFromFileDialog
import app.grainwave.livetv.phone.favorites.FavoriteListsPhoneScreen
import app.grainwave.livetv.phone.guide.GuideLookPhoneScreen
import app.grainwave.livetv.phone.guide.phoneGuideDensityLabelRes
import app.grainwave.livetv.phone.guide.phoneGuideGenreStyleLabelRes
import app.grainwave.livetv.phone.guide.phoneGuideThemeLabelRes
import app.grainwave.livetv.phone.hidden.HiddenChannelsPhoneScreen
import app.grainwave.livetv.phone.pairing.PhonePairingPushScreen
import app.grainwave.livetv.phone.pin.LiveTvChangePinDialog
import app.grainwave.livetv.phone.pin.LiveTvPinPromptDialog
import app.grainwave.livetv.phone.pin.LiveTvSetPinDialog
import app.grainwave.livetv.phone.pin.PinVerifyUiState
import app.grainwave.livetv.phone.pin.withPinResult
import app.grainwave.livetv.phone.sources.FirstRunNoticePhone
import app.grainwave.livetv.phone.sources.RoomSourceListReader
import app.grainwave.livetv.phone.sources.SourceDraft
import app.grainwave.livetv.phone.sources.SourceManagementPhoneScreen
import app.grainwave.livetv.phone.sources.SourceSettingsEntryState
import app.grainwave.livetv.phone.sources.SourceWizardPhoneScreen
import app.grainwave.livetv.phone.sources.isGatewayRow
import app.grainwave.livetv.phone.sources.markSourceNoticeSeen
import app.grainwave.livetv.phone.transfer.PhoneExportSetupCodeDialog
import app.grainwave.livetv.phone.transfer.PhoneImportSetupCodeDialog
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvButtonRow
import app.grainwave.livetv.phone.ui.LiveTvChoiceRow
import app.grainwave.livetv.phone.ui.LiveTvIndexedDropdownRow
import app.grainwave.livetv.phone.ui.LiveTvNavigationRow
import app.grainwave.livetv.phone.ui.LiveTvPageScaffold
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneConfirmDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvRow
import app.grainwave.livetv.phone.ui.LiveTvSection
import app.grainwave.livetv.phone.ui.LiveTvSwitchRow
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.pin.PinResult
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.reminders.REMINDER_LEAD_MINUTE_OPTIONS
import app.grainwave.livetv.reminders.normalizeReminderLeadMinutes
import app.grainwave.livetv.source.SourceRefreshRunner
import app.grainwave.livetv.transfer.ConfigTransferRepository
import kotlinx.coroutines.CancellationException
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
    val canPadRecordings = GatewayFeatureNames.DVR_PADDING in rememberLiveTvGatewayFeatures()
    val preferences: LiveTvPreferences = koinInject()
    val database: LiveTvDatabase = koinInject()
    val transferRepository: ConfigTransferRepository = koinInject()
    val backupRepository: BackupRepository = koinInject()
    val backupRelay: BackupRelay = koinInject()
    val gatewayLocator: GatewayLocator = koinInject()
    val refreshRunner: SourceRefreshRunner = koinInject()
    val entitlements: Entitlements = koinInject()
    val liveTvPin: LiveTvPin = koinInject()
    val hiddenChannels: HiddenChannels = koinInject()
    val favoriteLists: FavoriteListsRepository = koinInject()
    val guideCustomizationResolver: GuideCustomizationResolver = koinInject()
    val isPro by entitlements.isPro.collectAsState()
    val hasBackupPro = remember(isPro, entitlements) { entitlements.has(ProFeature.BACKUP_RESTORE) }
    val hasGuideLookPro = remember(isPro, entitlements) { entitlements.has(ProFeature.GUIDE_CUSTOMIZATION) }
    val initialEffectiveGuideLook = remember(guideCustomizationResolver) {
        guideCustomizationResolver.currentEffective()
    }
    val effectiveGuideLook by guideCustomizationResolver.effective.collectAsState(
        initial = initialEffectiveGuideLook,
    )
    val savedGuideLook by guideCustomizationResolver.saved.collectAsState(
        initial = preferences.current.guideCustomization,
    )
    val isPinSet by liveTvPin.isSet.collectAsState()
    val hiddenSet by hiddenChannels.snapshot.collectAsState()
    val channelLists by favoriteLists.channelLists.collectAsState(initial = emptyList())
    val sourceReader = remember(database) { RoomSourceListReader(database) }
    val prefs: LiveTvGatewayPrefs by remember { preferences.state }.collectAsState(initial = LiveTvGatewayPrefs())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val backgroundScope = remember(context, scope) {
        (context.findActivity() as? ComponentActivity)?.lifecycleScope ?: scope
    }
    var overrideUrl by rememberSaveable(prefs.manualOverrideUrl) {
        mutableStateOf(prefs.manualOverrideUrl.orEmpty())
    }
    var reloadSourcesTick by remember { mutableIntStateOf(0) }
    val gatewayDefaultLabel = stringResource(R.string.livetv_phone_sources_gateway_default)
    var sources by remember {
        mutableStateOf(SourceSettingsEntryState.ensureGatewayPinned(emptyList(), gatewayDefaultLabel))
    }
    var showManagement by rememberSaveable { mutableStateOf(false) }
    var showWizard by rememberSaveable { mutableStateOf(false) }
    var showFirstRunNotice by rememberSaveable { mutableStateOf(false) }
    var showFavoriteLists by rememberSaveable { mutableStateOf(false) }
    var showGuideLook by rememberSaveable { mutableStateOf(false) }
    var showHiddenChannels by rememberSaveable { mutableStateOf(false) }
    var showExportSetupCode by rememberSaveable { mutableStateOf(false) }
    var showImportSetupCode by rememberSaveable { mutableStateOf(false) }
    var showCreateBackup by rememberSaveable { mutableStateOf(false) }
    var showRestoreFromFile by rememberSaveable { mutableStateOf(false) }
    var showRestoreFromCode by rememberSaveable { mutableStateOf(false) }
    var showPro by rememberSaveable { mutableStateOf(false) }
    var pendingSendToTvDraft by remember { mutableStateOf<SourceDraft?>(null) }
    var pinDialog by remember { mutableStateOf<LiveTvPinSettingsDialog?>(null) }
    var pinVerifyState by remember { mutableStateOf(PinVerifyUiState()) }
    var isPinBusy by remember { mutableStateOf(false) }
    var pinSystemError by remember { mutableStateOf(false) }

    LaunchedEffect(liveTvPin) {
        liveTvPin.refresh()
    }

    LaunchedEffect(sourceReader, reloadSourcesTick, gatewayDefaultLabel) {
        val loaded = runCatching { sourceReader.readAll() }.getOrDefault(emptyList())
        sources = SourceSettingsEntryState.ensureGatewayPinned(loaded, gatewayDefaultLabel)
    }

    val hasEnabledLocalSource = sources.any { it.enabled && !it.isGatewayRow() }
    val statusKind = gatewayStatusKind(availability, hasEnabledLocalSource)

    val openWizardWithNoticeCheck = {
        if (SourceSettingsEntryState.shouldShowNotice(prefs.hasSeenSourceNotice)) {
            showFirstRunNotice = true
        } else {
            showWizard = true
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        val bufferPresets = LiveStartBufferPreset.entries
        val bufferOptions = bufferPresets.map { stringResource(it.labelRes) }
        val leadOptions = REMINDER_LEAD_MINUTE_OPTIONS
        val leadLabels = leadOptions.map {
            stringResource(R.string.livetv_phone_settings_reminders_lead_value, it)
        }
        val currentLead = normalizeReminderLeadMinutes(prefs.reminderLeadMinutes)

        LiveTvPageScaffold(
            title = stringResource(R.string.livetv_settings_title),
            onBackClick = onDismiss,
            backDescription = stringResource(R.string.livetv_settings_back),
        ) {
            item(key = "gateway") {
                val gatewayFooterRes = when {
                    statusKind == GatewayStatusKind.NotUsed -> R.string.livetv_settings_gateway_not_used_help
                    availability == LiveTvAvailability.NotEnabled -> R.string.livetv_settings_gateway_not_enabled_help
                    availability == LiveTvAvailability.NoGateway -> R.string.livetv_settings_gateway_no_gateway_help
                    else -> R.string.livetv_settings_prefer_lan_description
                }
                LiveTvSection(
                    title = stringResource(R.string.livetv_settings_gateway),
                    footer = stringResource(gatewayFooterRes),
                ) {
                    LiveTvRow(
                        label = stringResource(R.string.livetv_settings_gateway),
                        value = if (statusKind == GatewayStatusKind.NotUsed) {
                            stringResource(R.string.livetv_settings_gateway_not_used)
                        } else {
                            statusLabel(availability)
                        },
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liveTvRowDivider(show = true)
                            .padding(
                                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                                vertical = LiveTvPhoneDimens.RowVerticalPadding,
                            ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LiveTvTextField(
                            value = overrideUrl,
                            onValueChange = { overrideUrl = it },
                            placeholder = stringResource(R.string.livetv_settings_manual_url),
                            icon = Icons.Outlined.Dns,
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done,
                            showsClearButton = true,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LiveTvActionButton(
                                text = stringResource(R.string.livetv_settings_save),
                                onClick = {
                                    scope.launch { preferences.setManualOverrideUrl(overrideUrl) }
                                },
                                kind = LiveTvButtonKind.Primary,
                                fullWidth = false,
                                compact = true,
                                modifier = Modifier.widthIn(min = 88.dp),
                            )
                            LiveTvActionButton(
                                text = stringResource(R.string.livetv_settings_clear),
                                onClick = {
                                    overrideUrl = ""
                                    scope.launch { preferences.setManualOverrideUrl(null) }
                                },
                                kind = LiveTvButtonKind.Glass,
                                fullWidth = false,
                                compact = true,
                                modifier = Modifier.widthIn(min = 88.dp),
                            )
                        }
                    }
                    LiveTvSwitchRow(
                        label = stringResource(R.string.livetv_settings_prefer_lan),
                        checked = prefs.preferLan,
                        onCheckedChange = { preferLan ->
                            scope.launch { preferences.setPreferLan(preferLan) }
                        },
                    )
                }
            }

            item(key = "playback") {
                LiveTvSection(
                    title = null,
                    footer = stringResource(R.string.livetv_phone_settings_start_buffer_help),
                ) {
                    LiveTvIndexedDropdownRow(
                        label = stringResource(R.string.livetv_phone_settings_start_buffer),
                        value = stringResource(prefs.startBufferPreset.labelRes),
                        options = bufferOptions,
                        selectedIndex = bufferPresets.indexOf(prefs.startBufferPreset),
                        onIndexSelected = { idx ->
                            scope.launch { preferences.setStartBufferPreset(bufferPresets[idx]) }
                        },
                    )
                }
            }

            item(key = "sports_and_reminders") {
                LiveTvSection(
                    title = null,
                    footer = stringResource(R.string.livetv_phone_settings_reminders_lead_help),
                ) {
                    LiveTvSwitchRow(
                        label = stringResource(R.string.livetv_phone_settings_hide_scores),
                        checked = prefs.hideSportsScores,
                        onCheckedChange = { hide ->
                            scope.launch { preferences.setHideSportsScores(hide) }
                        },
                    )
                    LiveTvIndexedDropdownRow(
                        label = stringResource(R.string.livetv_phone_settings_reminders_lead),
                        value = stringResource(
                            R.string.livetv_phone_settings_reminders_lead_value,
                            prefs.reminderLeadMinutes,
                        ),
                        options = leadLabels,
                        selectedIndex = leadOptions.indexOf(currentLead),
                        onIndexSelected = { idx ->
                            scope.launch { preferences.setReminderLeadMinutes(leadOptions[idx]) }
                        },
                    )
                }
            }

            if (canPadRecordings) {
                item(key = "recordings") {
                    LiveTvSection(
                        title = stringResource(R.string.livetv_phone_recordings_title),
                        footer = stringResource(R.string.livetv_phone_settings_recordings_help),
                    ) {
                        val padding = prefs.recordingPadding
                        RecordingPaddingRows(
                            padding = padding,
                            onChange = { next ->
                                scope.launch {
                                    if (next.startMinutes != padding.startMinutes) {
                                        preferences.setRecordingPadStartMinutes(next.startMinutes)
                                    }
                                    if (next.endMinutes != padding.endMinutes) {
                                        preferences.setRecordingPadEndMinutes(next.endMinutes)
                                    }
                                }
                            },
                        )
                    }
                }
            }

            phoneSourcesSections(
                sources = sources,
                activeSourceId = prefs.activeSourceId,
                onSelectActiveSource = { candidateId ->
                    val nextId = SourceSettingsEntryState.activeSourceWriteDecision(
                        currentActiveSourceId = prefs.activeSourceId,
                        candidateSourceId = candidateId,
                        sources = sources,
                    )
                    if (nextId != null) {
                        scope.launch { preferences.setActiveSourceId(nextId) }
                    }
                },
                onOpenManagement = { showManagement = true },
                onAddSource = openWizardWithNoticeCheck,
            )

            item(key = "guide_look") {
                val hasSavedCustomLook = !savedGuideLook.isDefault
                val guideLookFooter = if (!hasGuideLookPro && hasSavedCustomLook) {
                    stringResource(R.string.livetv_phone_guide_look_pro_ended)
                } else {
                    stringResource(R.string.livetv_phone_guide_look_help)
                }
                val guideLookSummary = if (hasGuideLookPro) {
                    listOf(
                        stringResource(phoneGuideGenreStyleLabelRes(effectiveGuideLook.style)),
                        stringResource(phoneGuideDensityLabelRes(effectiveGuideLook.density)),
                        stringResource(phoneGuideThemeLabelRes(effectiveGuideLook.theme)),
                    ).joinToString(" · ")
                } else {
                    null
                }
                LiveTvSection(
                    title = stringResource(R.string.livetv_phone_guide_look_title),
                    footer = guideLookFooter,
                ) {
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_phone_guide_look_title),
                        description = if (hasGuideLookPro) {
                            guideLookSummary
                        } else {
                            stringResource(R.string.livetv_phone_guide_look_locked_desc)
                        },
                        value = if (!hasGuideLookPro) {
                            stringResource(R.string.livetv_phone_guide_look_pro_badge)
                        } else {
                            null
                        },
                        onClick = {
                            if (entitlements.has(ProFeature.GUIDE_CUSTOMIZATION)) {
                                showGuideLook = true
                            } else {
                                showPro = true
                            }
                        },
                    )
                }
            }

            item(key = "favorite_lists") {
                LiveTvSection(title = null) {
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_fav_lists_settings_row),
                        description = stringResource(R.string.livetv_fav_lists_settings_row_desc),
                        value = if (channelLists.isNotEmpty()) {
                            pluralStringResource(
                                R.plurals.livetv_fav_lists_settings_count,
                                channelLists.size,
                                channelLists.size,
                            )
                        } else {
                            null
                        },
                        onClick = { showFavoriteLists = true },
                    )
                }
            }

            item(key = "hidden_channels") {
                val hiddenCount =
                    hiddenSet.groupsBySource.values.sumOf { it.size } +
                        hiddenSet.channelsBySource.values.sumOf { it.size }
                LiveTvSection(title = null) {
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_hidden_settings_row),
                        description = stringResource(R.string.livetv_hidden_settings_row_desc),
                        value = if (hiddenCount > 0) {
                            stringResource(R.string.livetv_hidden_settings_count, hiddenCount)
                        } else {
                            null
                        },
                        onClick = {
                            scope.launch {
                                try {
                                    val pinSet = liveTvPin.refresh()
                                    pinVerifyState = PinVerifyUiState()
                                    when {
                                        !pinSet -> pinDialog = LiveTvPinSettingsDialog.SetPinForHiddenChannels
                                        liveTvPin.isUnlocked() -> showHiddenChannels = true
                                        else -> pinDialog = LiveTvPinSettingsDialog.UnlockHiddenChannels
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    pinSystemError = true
                                }
                            }
                        },
                    )
                }
            }

            item(key = "live_tv_pin") {
                LiveTvSection(
                    title = stringResource(R.string.livetv_pin_section_title),
                    footer = stringResource(R.string.livetv_pin_section_footer),
                ) {
                    if (!isPinSet) {
                        LiveTvButtonRow(
                            label = stringResource(R.string.livetv_pin_set_action),
                            labelColor = LiveTvPhoneColors.OnSurface,
                            onClick = {
                                pinVerifyState = PinVerifyUiState()
                                pinDialog = LiveTvPinSettingsDialog.SetPin
                            },
                        )
                    } else {
                        LiveTvButtonRow(
                            label = stringResource(R.string.livetv_pin_change_action),
                            labelColor = LiveTvPhoneColors.OnSurface,
                            onClick = {
                                pinVerifyState = PinVerifyUiState()
                                pinDialog = LiveTvPinSettingsDialog.ChangePin
                            },
                        )
                        LiveTvButtonRow(
                            label = stringResource(R.string.livetv_pin_remove_action),
                            labelColor = LiveTvPhoneColors.Destructive,
                            onClick = {
                                pinVerifyState = PinVerifyUiState()
                                pinDialog = LiveTvPinSettingsDialog.RemovePin
                            },
                        )
                    }
                }
            }

            item(key = "device_setup_transfer") {
                LiveTvSection(
                    title = stringResource(R.string.livetv_transfer_section_title),
                    footer = stringResource(R.string.livetv_transfer_section_footer),
                ) {
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_transfer_export_row),
                        description = stringResource(R.string.livetv_transfer_export_row_desc),
                        onClick = { showExportSetupCode = true },
                    )
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_transfer_import_row),
                        description = stringResource(R.string.livetv_transfer_import_row_desc),
                        onClick = { showImportSetupCode = true },
                    )
                }
            }

            item(key = "backup_and_restore") {
                LiveTvSection(
                    title = stringResource(R.string.livetv_backup_section_title),
                    footer = stringResource(R.string.livetv_backup_section_footer),
                ) {
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_backup_create_row),
                        description = stringResource(R.string.livetv_backup_create_row_desc),
                        value = if (!hasBackupPro) stringResource(R.string.livetv_backup_pro_badge) else null,
                        onClick = {
                            if (entitlements.has(ProFeature.BACKUP_RESTORE)) {
                                showCreateBackup = true
                            } else {
                                showPro = true
                            }
                        },
                    )
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_backup_restore_file_row),
                        description = stringResource(R.string.livetv_backup_restore_file_row_desc),
                        onClick = { showRestoreFromFile = true },
                    )
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_backup_restore_code_row),
                        description = stringResource(R.string.livetv_backup_restore_code_row_desc),
                        onClick = { showRestoreFromCode = true },
                    )
                }
            }

            item(key = "pro") {
                LiveTvSection(title = stringResource(R.string.livetv_pro_title)) {
                    LiveTvNavigationRow(
                        label = stringResource(R.string.livetv_pro_title),
                        value = stringResource(
                            if (isPro) R.string.livetv_pro_status_active else R.string.livetv_pro_status_free,
                        ),
                        onClick = { showPro = true },
                    )
                }
            }
        }
    }

    if (showFirstRunNotice) {
        FirstRunNoticePhone(
            onDismiss = {
                scope.launch {
                    markSourceNoticeSeen(preferences)
                    showFirstRunNotice = false
                    showWizard = true
                }
            },
        )
    }

    if (showWizard) {
        SourceWizardPhoneScreen(
            onDismiss = {
                showWizard = false
                reloadSourcesTick++
            },
            onDone = {
                showWizard = false
                reloadSourcesTick++
            },
            onOpenGatewaySettings = {
                showWizard = false
            },
        )
    }

    if (showManagement) {
        SourceManagementPhoneScreen(
            onDismiss = {
                showManagement = false
                reloadSourcesTick++
            },
            onAddSource = {
                showManagement = false
                openWizardWithNoticeCheck()
            },
            onSendToTv = { draft ->
                showManagement = false
                pendingSendToTvDraft = draft
            },
            onOpenGatewaySettings = {
                showManagement = false
            },
        )
    }

    pendingSendToTvDraft?.let { draft ->
        PhonePairingPushScreen(
            draft = draft,
            onDismiss = { pendingSendToTvDraft = null },
            onDone = { pendingSendToTvDraft = null },
        )
    }

    if (showExportSetupCode) {
        PhoneExportSetupCodeDialog(
            repository = transferRepository,
            onDismiss = { showExportSetupCode = false },
        )
    }

    if (showImportSetupCode) {
        PhoneImportSetupCodeDialog(
            repository = transferRepository,
            onApplied = { summary ->
                reloadSourcesTick++
                if (summary.appliedPrefs) {
                    backgroundScope.launch {
                        try {
                            gatewayLocator.refresh()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        }
                    }
                }
                if (summary.insertedSources.isNotEmpty()) {
                    backgroundScope.launch {
                        summary.insertedSources.forEach { source ->
                            try {
                                refreshRunner.refreshSource(source.id)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                            }
                        }
                        reloadSourcesTick++
                    }
                }
            },
            onDismiss = { showImportSetupCode = false },
        )
    }

    val onBackupRestored: (RestoreSummary) -> Unit = { summary ->
        reloadSourcesTick++
        if (summary.appliedPrefs) {
            backgroundScope.launch {
                try {
                    gatewayLocator.refresh()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
        }
        if (summary.insertedSources.isNotEmpty()) {
            backgroundScope.launch {
                summary.insertedSources.forEach { source ->
                    try {
                        refreshRunner.refreshSource(source.id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                }
                reloadSourcesTick++
            }
        }
    }

    if (showCreateBackup) {
        PhoneCreateBackupDialog(
            repository = backupRepository,
            relay = backupRelay,
            onNeedsPro = {
                showCreateBackup = false
                showPro = true
            },
            onDismiss = { showCreateBackup = false },
        )
    }

    if (showRestoreFromFile) {
        PhoneRestoreFromFileDialog(
            repository = backupRepository,
            onRestored = onBackupRestored,
            onDismiss = { showRestoreFromFile = false },
        )
    }

    if (showRestoreFromCode) {
        PhoneRestoreFromCodeDialog(
            repository = backupRepository,
            relay = backupRelay,
            onRestored = onBackupRestored,
            onDismiss = { showRestoreFromCode = false },
        )
    }

    if (showPro) {
        ProScreen(onDismiss = { showPro = false })
    }

    if (showHiddenChannels) {
        HiddenChannelsPhoneScreen(
            onDismiss = { showHiddenChannels = false },
        )
    }

    if (showFavoriteLists) {
        FavoriteListsPhoneScreen(
            onDismiss = { showFavoriteLists = false },
        )
    }

    if (showGuideLook) {
        GuideLookPhoneScreen(
            onDismiss = { showGuideLook = false },
        )
    }

    when (pinDialog) {
        LiveTvPinSettingsDialog.SetPin -> {
            LiveTvSetPinDialog(
                isSubmitting = isPinBusy,
                onConfirm = { newPin ->
                    if (isPinBusy) return@LiveTvSetPinDialog
                    scope.launch {
                        isPinBusy = true
                        try {
                            liveTvPin.set(newPin)
                            liveTvPin.verify(newPin)
                            pinDialog = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            pinSystemError = true
                        } finally {
                            isPinBusy = false
                        }
                    }
                },
                onDismiss = {
                    if (!isPinBusy) pinDialog = null
                },
            )
        }

        LiveTvPinSettingsDialog.SetPinForHiddenChannels -> {
            LiveTvSetPinDialog(
                body = stringResource(R.string.livetv_pin_set_for_hidden_body),
                isSubmitting = isPinBusy,
                onConfirm = { newPin ->
                    if (isPinBusy) return@LiveTvSetPinDialog
                    scope.launch {
                        isPinBusy = true
                        try {
                            liveTvPin.set(newPin)
                            liveTvPin.verify(newPin)
                            pinDialog = null
                            showHiddenChannels = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            pinSystemError = true
                        } finally {
                            isPinBusy = false
                        }
                    }
                },
                onDismiss = {
                    if (!isPinBusy) pinDialog = null
                },
            )
        }

        LiveTvPinSettingsDialog.UnlockHiddenChannels -> {
            LiveTvPinPromptDialog(
                isError = pinVerifyState.isError,
                remainingAttempts = pinVerifyState.remainingAttempts,
                pauseUntilMs = pinVerifyState.pauseUntilMs,
                isSubmitting = isPinBusy,
                onSubmit = { pin ->
                    if (isPinBusy) return@LiveTvPinPromptDialog
                    scope.launch {
                        isPinBusy = true
                        try {
                            val result = liveTvPin.verify(pin.trim())
                            if (result is PinResult.Ok) {
                                pinVerifyState = PinVerifyUiState()
                                pinDialog = null
                                showHiddenChannels = true
                            } else {
                                pinVerifyState = pinVerifyState.withPinResult(result)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            pinSystemError = true
                        } finally {
                            isPinBusy = false
                        }
                    }
                },
                onDismiss = {
                    if (!isPinBusy) {
                        pinDialog = null
                        pinVerifyState = PinVerifyUiState()
                    }
                },
            )
        }

        LiveTvPinSettingsDialog.ChangePin -> {
            LiveTvChangePinDialog(
                verifyState = pinVerifyState,
                isSubmitting = isPinBusy,
                onSubmit = { currentPin, newPin ->
                    if (isPinBusy) return@LiveTvChangePinDialog
                    scope.launch {
                        isPinBusy = true
                        try {
                            val result = liveTvPin.change(currentPin.trim(), newPin)
                            if (result is PinResult.Ok) {
                                pinVerifyState = PinVerifyUiState()
                                pinDialog = null
                            } else {
                                pinVerifyState = pinVerifyState.withPinResult(result)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            pinSystemError = true
                        } finally {
                            isPinBusy = false
                        }
                    }
                },
                onDismiss = {
                    if (!isPinBusy) {
                        pinDialog = null
                        pinVerifyState = PinVerifyUiState()
                    }
                },
            )
        }

        LiveTvPinSettingsDialog.RemovePin -> {
            LiveTvPinPromptDialog(
                title = stringResource(R.string.livetv_pin_remove_title),
                body = stringResource(R.string.livetv_pin_remove_body),
                confirmLabel = stringResource(R.string.livetv_pin_remove_confirm),
                isError = pinVerifyState.isError,
                remainingAttempts = pinVerifyState.remainingAttempts,
                pauseUntilMs = pinVerifyState.pauseUntilMs,
                isSubmitting = isPinBusy,
                onSubmit = { pin ->
                    if (isPinBusy) return@LiveTvPinPromptDialog
                    scope.launch {
                        isPinBusy = true
                        try {
                            val result = liveTvPin.clear(pin.trim())
                            if (result is PinResult.Ok) {
                                pinVerifyState = PinVerifyUiState()
                                pinDialog = null
                            } else {
                                pinVerifyState = pinVerifyState.withPinResult(result)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            pinSystemError = true
                        } finally {
                            isPinBusy = false
                        }
                    }
                },
                onDismiss = {
                    if (!isPinBusy) {
                        pinDialog = null
                        pinVerifyState = PinVerifyUiState()
                    }
                },
            )
        }

        null -> Unit
    }

    if (pinSystemError) {
        LiveTvPhoneConfirmDialog(
            title = stringResource(R.string.livetv_pin_section_title),
            body = stringResource(R.string.livetv_pin_error_storage),
            confirmLabel = stringResource(R.string.livetv_source_notice_ok),
            dismissLabel = stringResource(R.string.livetv_pin_cancel),
            destructive = false,
            onConfirm = { pinSystemError = false },
            onDismiss = { pinSystemError = false },
        )
    }
}

private enum class LiveTvPinSettingsDialog {
    SetPin,
    SetPinForHiddenChannels,
    UnlockHiddenChannels,
    ChangePin,
    RemovePin,
}

private fun LazyListScope.phoneSourcesSections(
    sources: List<LiveSourceEntity>,
    activeSourceId: String,
    onSelectActiveSource: (String) -> Unit,
    onOpenManagement: () -> Unit,
    onAddSource: () -> Unit,
) {
    item(key = "active_source") {
        val enabledSources = remember(sources) {
            sources.filter { it.isGatewayRow() || it.enabled }
        }
        LiveTvSection(
            title = stringResource(R.string.livetv_phone_sources_active_label),
            footer = stringResource(R.string.livetv_phone_sources_active_help),
        ) {
            enabledSources.forEach { source ->
                LiveTvChoiceRow(
                    label = source.label,
                    selected = source.sourceId == activeSourceId,
                    onSelect = { onSelectActiveSource(source.sourceId) },
                )
            }
        }
    }

    item(key = "configured_sources") {
        LiveTvSection(title = stringResource(R.string.livetv_phone_sources_section)) {
            sources.forEach { source ->
                val rowCd = stringResource(R.string.livetv_phone_sources_row_cd, source.label)
                val summary = if (source.isGatewayRow()) {
                    stringResource(R.string.livetv_phone_sources_gateway_summary)
                } else if (source.enabled) {
                    stringResource(R.string.livetv_phone_sources_row_summary_enabled, source.channelCount)
                } else {
                    stringResource(R.string.livetv_phone_sources_row_summary_disabled, source.channelCount)
                }
                LiveTvNavigationRow(
                    label = source.label,
                    description = summary,
                    value = if (source.sourceId == activeSourceId) {
                        stringResource(R.string.livetv_phone_sources_active_badge)
                    } else {
                        null
                    },
                    onClick = onOpenManagement,
                    modifier = Modifier.semantics { contentDescription = rowCd },
                )
            }
            LiveTvButtonRow(
                label = stringResource(R.string.livetv_phone_sources_add),
                labelColor = LiveTvPhoneColors.OnSurface,
                onClick = onAddSource,
            )
            LiveTvButtonRow(
                label = stringResource(R.string.livetv_phone_sources_manage),
                labelColor = LiveTvPhoneColors.OnSurface,
                onClick = onOpenManagement,
            )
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

/** How the settings screen describes the gateway: in use, not used because local sources play, or unavailable. */
enum class GatewayStatusKind {
    Available,
    NotUsed,
    Unavailable,
}

/**
 * Decides the gateway status wording from [availability] and whether an enabled local source
 * exists. An enabled gateway keeps its existing wording; with no gateway but an enabled local
 * source the gateway is "Not used" instead of "Not enabled". `Unknown` (still checking) never
 * claims "Not used", so the existing checking label stays until discovery settles.
 */
fun gatewayStatusKind(
    availability: LiveTvAvailability,
    hasEnabledLocalSource: Boolean,
): GatewayStatusKind = when {
    availability is LiveTvAvailability.Enabled -> GatewayStatusKind.Available
    hasEnabledLocalSource && availability != LiveTvAvailability.Unknown -> GatewayStatusKind.NotUsed
    else -> GatewayStatusKind.Unavailable
}
