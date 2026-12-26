// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(
    ExperimentalTvMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalFoundationApi::class,
)

package app.grainwave.livetv.tv

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.VisibilityOff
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialog
import app.grainwave.livetv.tv.ui.LiveTvDialogAction
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvPaneHeader
import app.grainwave.livetv.tv.ui.LiveTvPickerOption
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSettingsActionRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
import app.grainwave.livetv.tv.ui.LiveTvSettingsGroup
import app.grainwave.livetv.tv.ui.LiveTvSettingsInfoRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsNestedGroup
import app.grainwave.livetv.tv.ui.LiveTvSettingsPickerSheet
import app.grainwave.livetv.tv.ui.LiveTvSettingsProLockedRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsToggleRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsValueRow
import app.grainwave.livetv.tv.ui.LiveTvSelectToShowImeHost
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvTextField
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.LocalLiveTvSelectToShowImeGate
import app.grainwave.livetv.tv.ui.effectiveTvDialogImeBottomDp
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvImeAwareFieldContext
import app.grainwave.livetv.backup.BackupRelay
import app.grainwave.livetv.backup.BackupRepository
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.discovery.GatewayLocator
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvGatewayPrefs
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.custom.GuideCustomizationResolver
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.reminders.nextReminderLeadMinutes
import app.grainwave.livetv.remote.RemoteAction
import app.grainwave.livetv.remote.RemoteButton
import app.grainwave.livetv.remote.RemoteShortcutResolver
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.source.EPG_OFFSET_OPTIONS
import app.grainwave.livetv.source.SourceCascadeDeleter
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.source.SourceRefreshRunner
import app.grainwave.livetv.source.formatEpgOffsetMinutes
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.transfer.ConfigTransferRepository
import app.grainwave.livetv.tv.backup.TvCreateBackupDialog
import app.grainwave.livetv.tv.backup.TvRestoreBackupFromCodeDialog
import app.grainwave.livetv.tv.favorites.FavoriteListsTvScreen
import app.grainwave.livetv.tv.guide.GuideLookSettingsSection
import app.grainwave.livetv.tv.hidden.HiddenChannelsTvScreen
import app.grainwave.livetv.tv.pin.LiveTvPinDialog
import app.grainwave.livetv.tv.pin.LiveTvPinDialogMode
import app.grainwave.livetv.tv.recordings.RecordingPaddingPicker
import app.grainwave.livetv.tv.recordings.recordingMinutesLabel
import app.grainwave.livetv.tv.sources.EditSourceTvError
import app.grainwave.livetv.tv.sources.EditSourceTvState
import app.grainwave.livetv.tv.sources.FirstRunNoticeTv
import app.grainwave.livetv.tv.sources.RoomTvSourceConfigUpdater
import app.grainwave.livetv.tv.sources.RoomTvSourceListReader
import app.grainwave.livetv.tv.sources.SourceManagementTvViewModel
import app.grainwave.livetv.tv.sources.SourceWizardTvScreen
import app.grainwave.livetv.tv.transfer.TvExportSetupCodeDialog
import app.grainwave.livetv.tv.transfer.TvImportSetupCodeDialog
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val database: LiveTvDatabase = koinInject()
    val credentialVault: CredentialVault = koinInject()
    val refreshRunner: SourceRefreshRunner = koinInject()
    val guideWindowCache: GuideWindowCache = koinInject()
    val transferRepository: ConfigTransferRepository = koinInject()
    val backupRepository: BackupRepository = koinInject()
    val backupRelay: BackupRelay = koinInject()
    val entitlements: Entitlements = koinInject()
    val remoteShortcutResolver: RemoteShortcutResolver = koinInject()
    val guideCustomizationResolver: GuideCustomizationResolver = koinInject()
    val sportsSource: SportsSource = koinInject()
    val liveTvPin: LiveTvPin = koinInject()
    val hiddenChannels: HiddenChannels = koinInject()
    val favoriteListsRepository: FavoriteListsRepository = koinInject()
    val isPro by entitlements.isPro.collectAsState()
    val hasFrameRateMatching = remember(entitlements, isPro) {
        entitlements.has(ProFeature.FRAME_RATE_MATCHING)
    }
    val hasMultipleFavorites = remember(entitlements, isPro) {
        entitlements.has(ProFeature.MULTIPLE_FAVORITES)
    }
    val hasRemoteShortcuts = remember(entitlements, isPro) {
        entitlements.has(ProFeature.REMOTE_SHORTCUTS)
    }
    val hasGuideCustomization = remember(entitlements, isPro) {
        entitlements.has(ProFeature.GUIDE_CUSTOMIZATION)
    }
    val hasBackupRestore = remember(entitlements, isPro) {
        entitlements.has(ProFeature.BACKUP_RESTORE)
    }
    val pinIsSet by liveTvPin.isSet.collectAsState()
    val hiddenSet by hiddenChannels.snapshot.collectAsState()
    val favoriteLists by favoriteListsRepository.channelLists.collectAsState(initial = emptyList())
    val appContext = LocalContext.current.applicationContext
    val appVersion = remember(appContext) {
        runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        }.getOrNull().orEmpty().ifBlank { "unknown" }
    }
    val sourceManagementViewModel = remember(database, credentialVault, guideWindowCache, appVersion, liveTvPin) {
        SourceManagementTvViewModel(
            sourceListReader = RoomTvSourceListReader(database),
            configUpdater = RoomTvSourceConfigUpdater(database),
            credentialVault = credentialVault,
            appVersion = appVersion,
            onOffsetChanged = guideWindowCache::invalidateForSourceChange,
            pin = liveTvPin,
        )
    }
    val sourceMgmtState by sourceManagementViewModel.state.collectAsState()
    val prefs: LiveTvGatewayPrefs by remember { preferences.state }
        .collectAsState(initial = LiveTvGatewayPrefs())
    val scope = rememberCoroutineScope()
    val gatewayFieldFocus = remember { FocusRequester() }
    var gatewayFieldHasFocus by remember { mutableStateOf(false) }
    val favoriteListsRowFocus = remember { FocusRequester() }
    var favoriteListsRowHasFocus by remember { mutableStateOf(false) }
    val hiddenChannelsRowFocus = remember { FocusRequester() }
    var hiddenChannelsRowHasFocus by remember { mutableStateOf(false) }
    val pinPrimaryRowFocus = remember { FocusRequester() }
    var pinPrimaryRowHasFocus by remember { mutableStateOf(false) }
    val createBackupRowFocus = remember { FocusRequester() }
    var createBackupRowHasFocus by remember { mutableStateOf(false) }
    val restoreBackupRowFocus = remember { FocusRequester() }
    var restoreBackupRowHasFocus by remember { mutableStateOf(false) }
    var restoreFavoriteListsRowFocusTick by remember { mutableIntStateOf(0) }
    var restoreHiddenRowFocusTick by remember { mutableIntStateOf(0) }
    var restorePinRowFocusTick by remember { mutableIntStateOf(0) }
    var restoreCreateBackupRowFocusTick by remember { mutableIntStateOf(0) }
    var restoreRestoreBackupRowFocusTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(liveTvPin) {
        runCatching { liveTvPin.refresh() }
    }

    // Land initial focus on the first focusable content row (the manual gateway address
    // field) instead of the header Close pill; Close stays reachable with Up from there.
    LaunchedEffect(Unit) {
        requestDialogInitialFocus(gatewayFieldFocus) { gatewayFieldHasFocus }
    }

    LaunchedEffect(restoreFavoriteListsRowFocusTick) {
        if (restoreFavoriteListsRowFocusTick > 0) {
            requestDialogInitialFocus(favoriteListsRowFocus) { favoriteListsRowHasFocus }
        }
    }

    LaunchedEffect(restoreHiddenRowFocusTick) {
        if (restoreHiddenRowFocusTick > 0) {
            requestDialogInitialFocus(hiddenChannelsRowFocus) { hiddenChannelsRowHasFocus }
        }
    }

    LaunchedEffect(restorePinRowFocusTick) {
        if (restorePinRowFocusTick > 0) {
            requestDialogInitialFocus(pinPrimaryRowFocus) { pinPrimaryRowHasFocus }
        }
    }

    LaunchedEffect(restoreCreateBackupRowFocusTick) {
        if (restoreCreateBackupRowFocusTick > 0) {
            requestDialogInitialFocus(createBackupRowFocus) { createBackupRowHasFocus }
        }
    }

    LaunchedEffect(restoreRestoreBackupRowFocusTick) {
        if (restoreRestoreBackupRowFocusTick > 0) {
            requestDialogInitialFocus(restoreBackupRowFocus) { restoreBackupRowHasFocus }
        }
    }

    // Null until the viewer types, so the field follows whatever the store holds (including a
    // debug broadcast write) until it is edited here.
    var draftOverride by remember { mutableStateOf<String?>(null) }
    val overrideValue = draftOverride ?: prefs.manualOverrideUrl.orEmpty()
    var validationErrorRes by remember { mutableStateOf<Int?>(null) }
    var isGatewayRequestInFlight by remember { mutableStateOf(false) }
    val isManualMode = !prefs.manualOverrideUrl.isNullOrBlank()

    val gatewayDefaultLabel = stringResource(R.string.livetv_settings_source_gateway_default)
    var reloadSourcesTick by remember { mutableIntStateOf(0) }
    var sources by remember {
        mutableStateOf(ensureTvGatewayPinned(emptyList(), gatewayDefaultLabel))
    }
    var refreshingSourceId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteSource by remember { mutableStateOf<LiveSourceEntity?>(null) }
    var showFirstRunNotice by rememberSaveable { mutableStateOf(false) }
    var showWizard by rememberSaveable { mutableStateOf(false) }
    var showExportTransferDialog by rememberSaveable { mutableStateOf(false) }
    var showImportTransferDialog by rememberSaveable { mutableStateOf(false) }
    var showCreateBackupDialog by rememberSaveable { mutableStateOf(false) }
    var showRestoreBackupDialog by rememberSaveable { mutableStateOf(false) }
    var showPro by rememberSaveable { mutableStateOf(false) }
    var restoreFavListsFocusAfterPro by rememberSaveable { mutableStateOf(false) }
    var restoreCreateBackupFocusAfterPro by rememberSaveable { mutableStateOf(false) }
    var showFavoriteLists by rememberSaveable { mutableStateOf(false) }
    var showHiddenChannels by rememberSaveable { mutableStateOf(false) }
    var activePinPrompt by remember { mutableStateOf<ActivePinPrompt?>(null) }
    var editingShortcutButton by remember { mutableStateOf<RemoteButton?>(null) }
    val recordings: RecordingsViewModel = koinInject()
    val canPadRecordingsAtFirst = remember(recordings) { recordings.state.value.canPadRecordings }
    val canPadRecordings by recordings.canPadRecordings.collectAsState(initial = canPadRecordingsAtFirst)
    var editingRecordingPadding by remember { mutableStateOf<RecordingPaddingEdge?>(null) }

    LaunchedEffect(hasRemoteShortcuts) {
        if (!hasRemoteShortcuts) editingShortcutButton = null
    }

    fun executePendingPinAction(action: PendingPinAction) {
        when (action) {
            PendingPinAction.OpenHiddenChannels -> showHiddenChannels = true
            is PendingPinAction.EditSource -> sourceManagementViewModel.startEdit(action.sourceId)
            is PendingPinAction.DeleteSource -> pendingDeleteSource = action.source
            PendingPinAction.RestorePinRowFocus -> restorePinRowFocusTick++
        }
    }

    fun runWithPinGate(
        requirePinIfUnset: Boolean,
        action: PendingPinAction,
    ) {
        scope.launch {
            val hasPin = try {
                liveTvPin.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                pinIsSet
            }
            when {
                !hasPin && requirePinIfUnset -> {
                    activePinPrompt = ActivePinPrompt(
                        mode = LiveTvPinDialogMode.SET,
                        pendingAction = action,
                        subtitleOverrideRes = R.string.livetv_pin_set_for_hidden_channels,
                    )
                }

                hasPin && !liveTvPin.isUnlocked() -> {
                    activePinPrompt = ActivePinPrompt(
                        mode = LiveTvPinDialogMode.VERIFY,
                        pendingAction = action,
                    )
                }

                else -> executePendingPinAction(action)
            }
        }
    }

    LaunchedEffect(database, reloadSourcesTick, gatewayDefaultLabel) {
        val loaded = runCatching { readTvSources(database) }.getOrDefault(emptyList())
        sources = ensureTvGatewayPinned(loaded, gatewayDefaultLabel)
        runCatching { sourceManagementViewModel.load() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        LiveTvSelectToShowImeHost {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LiveTvColors.Background)
                    .safeDrawingPadding()
                    .padding(horizontal = LiveTvDimens.SafeAreaX, vertical = LiveTvDimens.SafeAreaVertical),
                contentAlignment = Alignment.TopCenter,
            ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = 620.dp)
                    .fillMaxWidth(),
            ) {
                LiveTvPaneHeader(
                    icon = Icons.Outlined.LiveTv,
                    title = stringResource(R.string.livetv_settings_title),
                    blurb = stringResource(R.string.livetv_settings_connection_overview),
                    trailing = {
                        LiveTvHeroActionPill(
                            label = stringResource(R.string.livetv_settings_close),
                            onClick = onDismiss,
                            variant = LiveTvPillVariant.Hollow,
                            heightOverride = 34.dp,
                            horizontalPaddingOverride = 16.dp,
                            labelStyle = LiveTvType.tabLabel(),
                        )
                    },
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val onText = stringResource(R.string.livetv_settings_value_on)
                    val offText = stringResource(R.string.livetv_settings_value_off)

                    LiveTvSettingsGroup(title = stringResource(R.string.livetv_settings_section_connection)) {
                        LiveTvSettingsInfoRow(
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
                            hasEnabledLocalSource = sources.any { source ->
                                source.enabled &&
                                    source.sourceId != SourceId.GATEWAY.value &&
                                    !source.kind.equals(SourceKind.GATEWAY.name, ignoreCase = true)
                            },
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .liveTvImeAwareFieldContext(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.livetv_settings_manual_url_label),
                                style = LiveTvType.settingsRow(),
                                color = LiveTvColors.Paper,
                                modifier = Modifier.padding(start = 12.dp, top = 8.dp),
                            )
                            LiveTvSettingsFooterText(
                                text = stringResource(
                                    R.string.livetv_settings_manual_url_example_caption,
                                    stringResource(R.string.livetv_settings_manual_url_example),
                                ),
                            )
                            LiveTvTextField(
                                value = overrideValue,
                                onValueChange = {
                                    draftOverride = it
                                    validationErrorRes = null
                                },
                                hint = stringResource(R.string.livetv_settings_manual_url_hint),
                                fieldDescription = stringResource(R.string.livetv_settings_manual_url_label),
                                leadingIcon = Icons.Outlined.Tv,
                                isError = validationErrorRes != null,
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done,
                                focusRequester = gatewayFieldFocus,
                                modifier = Modifier
                                    .widthIn(max = LiveTvDimens.RowMaxWidth)
                                    .onFocusChanged { gatewayFieldHasFocus = it.hasFocus },
                            )
                        }
                        validationErrorRes?.let { errorRes ->
                            val errorText = stringResource(errorRes)
                            Text(
                                text = errorText,
                                style = LiveTvType.rowDetail(),
                                color = LiveTvColors.StopText,
                                modifier = Modifier
                                    .padding(horizontal = 12.dp)
                                    .semantics {
                                        liveRegion = LiveRegionMode.Polite
                                        error(errorText)
                                    },
                            )
                        }
                        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_manual_url_help))
                        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_manual_url_recovery))

                        Row(
                            modifier = Modifier
                                .widthIn(max = LiveTvDimens.RowMaxWidth)
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LiveTvHeroActionPill(
                                label = stringResource(R.string.livetv_settings_manual_url_save),
                                enabled = !isGatewayRequestInFlight,
                                variant = LiveTvPillVariant.Filled,
                                heightOverride = 38.dp,
                                horizontalPaddingOverride = 18.dp,
                                labelStyle = LiveTvType.tabLabel(),
                                onClick = {
                                    val errorRes = validateGatewayAddress(overrideValue)
                                    if (errorRes != null) {
                                        validationErrorRes = errorRes
                                        return@LiveTvHeroActionPill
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
                            )
                            LiveTvHeroActionPill(
                                label = stringResource(R.string.livetv_settings_use_automatic),
                                enabled = !isGatewayRequestInFlight,
                                variant = LiveTvPillVariant.Hollow,
                                heightOverride = 38.dp,
                                horizontalPaddingOverride = 18.dp,
                                labelStyle = LiveTvType.tabLabel(),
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
                            )
                        }

                        LiveTvSettingsToggleRow(
                            label = stringResource(R.string.livetv_settings_prefer_lan),
                            checked = prefs.preferLan,
                            onCheckedChange = { scope.launch { preferences.setPreferLan(it) } },
                            onText = onText,
                            offText = offText,
                        )
                        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_prefer_lan_help))
                    }

                    LiveTvSettingsGroup(title = stringResource(R.string.livetv_settings_section_playback)) {
                        LiveTvSettingsValueRow(
                            label = stringResource(R.string.livetv_settings_start_buffer),
                            value = stringResource(prefs.startBufferPreset.labelRes),
                            onClick = {
                                scope.launch {
                                    preferences.setStartBufferPreset(LiveStartBufferPreset.next(prefs.startBufferPreset))
                                }
                            },
                        )
                        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_start_buffer_options))
                        if (hasFrameRateMatching) {
                            LiveTvSettingsToggleRow(
                                label = stringResource(R.string.livetv_settings_match_frame_rate),
                                checked = prefs.matchFrameRate,
                                onCheckedChange = { scope.launch { preferences.setMatchFrameRate(it) } },
                                onText = onText,
                                offText = offText,
                            )
                        } else {
                            LiveTvSettingsProLockedRow(
                                label = stringResource(R.string.livetv_settings_match_frame_rate),
                                badgeText = stringResource(R.string.livetv_settings_pro_badge),
                                onClick = { showPro = true },
                            )
                        }
                        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_match_frame_rate_help))
                    }

                    if (canPadRecordings) {
                        LiveTvSettingsGroup(title = stringResource(R.string.livetv_settings_section_recordings)) {
                            LiveTvSettingsValueRow(
                                label = stringResource(R.string.livetv_recording_start_early),
                                value = recordingMinutesLabel(prefs.recordingPadStartMinutes),
                                onClick = { editingRecordingPadding = RecordingPaddingEdge.Start },
                            )
                            LiveTvSettingsValueRow(
                                label = stringResource(R.string.livetv_recording_end_late),
                                value = recordingMinutesLabel(prefs.recordingPadEndMinutes),
                                onClick = { editingRecordingPadding = RecordingPaddingEdge.End },
                            )
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_settings_recording_padding_help),
                            )
                        }
                    }

                    GuideLookSettingsSection(
                        hasGuideCustomization = hasGuideCustomization,
                        savedCustomization = prefs.guideCustomization,
                        resolver = guideCustomizationResolver,
                        sportsSource = sportsSource,
                        onOpenPro = { showPro = true },
                        onText = onText,
                        offText = offText,
                    )

                    LiveTvSettingsGroup(title = stringResource(R.string.livetv_settings_section_remote_shortcuts)) {
                        if (hasRemoteShortcuts) {
                            RemoteButton.entries.forEach { button ->
                                val assigned = prefs.remoteShortcuts[button] ?: RemoteAction.DEFAULT
                                LiveTvSettingsValueRow(
                                    label = stringResource(button.labelRes),
                                    value = stringResource(assigned.labelRes),
                                    onClick = { editingShortcutButton = button },
                                )
                            }
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_settings_remote_shortcuts_help),
                            )
                        } else {
                            val savedShortcuts = remember(prefs.remoteShortcuts) {
                                RemoteButton.entries.mapNotNull { button ->
                                    val action = prefs.remoteShortcuts[button]
                                    if (action != null && action != RemoteAction.DEFAULT) button to action else null
                                }
                            }
                            LiveTvSettingsProLockedRow(
                                label = stringResource(R.string.livetv_settings_section_remote_shortcuts),
                                badgeText = stringResource(R.string.livetv_settings_pro_badge),
                                onClick = { showPro = true },
                            )
                            if (savedShortcuts.isNotEmpty()) {
                                LiveTvSettingsFooterText(
                                    text = stringResource(R.string.livetv_settings_remote_shortcuts_pro_ended),
                                )
                                LiveTvSettingsNestedGroup(enabled = false) {
                                    savedShortcuts.forEach { (button, action) ->
                                        LiveTvSettingsInfoRow(
                                            label = stringResource(button.labelRes),
                                            value = stringResource(action.labelRes),
                                        )
                                    }
                                }
                            } else {
                                LiveTvSettingsFooterText(
                                    text = stringResource(R.string.livetv_settings_remote_shortcuts_help),
                                )
                            }
                        }
                    }

                    LiveTvSettingsGroup(title = stringResource(R.string.livetv_settings_section_sports_reminders)) {
                        LiveTvSettingsToggleRow(
                            label = stringResource(R.string.livetv_settings_hide_scores),
                            checked = prefs.hideSportsScores,
                            onCheckedChange = { scope.launch { preferences.setHideSportsScores(it) } },
                            onText = onText,
                            offText = offText,
                        )
                        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_hide_scores_help))
                        LiveTvSettingsValueRow(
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
                        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_reminders_lead_options))
                    }

                        TvSourcesSection(
                            sources = sources,
                            activeSourceId = prefs.activeSourceId,
                            refreshingSourceId = refreshingSourceId,
                            onCycleActiveSource = {
                                val nextId = nextEnabledSourceId(
                                    currentActiveSourceId = prefs.activeSourceId,
                                    sources = sources,
                                )
                                if (nextId != null) {
                                    scope.launch { preferences.setActiveSourceId(nextId) }
                                }
                            },
                            onAddSource = {
                                if (!prefs.hasSeenSourceNotice) {
                                    showFirstRunNotice = true
                                } else {
                                    showWizard = true
                                }
                            },
                            onToggleEnabled = { source ->
                                scope.launch {
                                    val nextEnabled = !source.enabled
                                    updateTvSourceEnabled(database, source.sourceId, nextEnabled)
                                    if (!nextEnabled && prefs.activeSourceId == source.sourceId) {
                                        preferences.setActiveSourceId(SourceId.GATEWAY.value)
                                    }
                                    reloadSourcesTick++
                                }
                            },
                            onRefreshSource = { source ->
                                if (refreshingSourceId == null) {
                                    refreshingSourceId = source.sourceId
                                    scope.launch {
                                        try {
                                            refreshRunner.refreshSource(SourceId(source.sourceId))
                                        } finally {
                                            refreshingSourceId = null
                                            reloadSourcesTick++
                                        }
                                    }
                                }
                            },
                            onRequestDelete = { source ->
                                runWithPinGate(
                                    requirePinIfUnset = false,
                                    action = PendingPinAction.DeleteSource(source),
                                )
                            },
                            onEditSource = { source ->
                                runWithPinGate(
                                    requirePinIfUnset = false,
                                    action = PendingPinAction.EditSource(SourceId(source.sourceId)),
                                )
                            },
                            onExportDiagnostics = {
                                scope.launch { sourceManagementViewModel.openDiagnostics() }
                            },
                        )

                        LiveTvSettingsGroup(title = stringResource(R.string.livetv_fav_lists_title)) {
                            val listsCount = favoriteLists.size
                            val listsBadge = when {
                                listsCount > 0 && !hasMultipleFavorites -> stringResource(
                                    R.string.livetv_fav_lists_detail_format,
                                    pluralStringResource(
                                        R.plurals.livetv_fav_lists_count_badge,
                                        listsCount,
                                        listsCount,
                                    ),
                                    stringResource(R.string.livetv_fav_lists_readonly_badge),
                                )

                                listsCount > 0 -> pluralStringResource(
                                    R.plurals.livetv_fav_lists_count_badge,
                                    listsCount,
                                    listsCount,
                                )

                                else -> null
                            }
                            val favListsCd = stringResource(R.string.livetv_fav_lists_settings_row_cd)
                            if (hasMultipleFavorites || listsCount > 0) {
                                LiveTvSettingsActionRow(
                                    label = stringResource(R.string.livetv_fav_lists_settings_row),
                                    leadingIcon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                    trailingText = listsBadge,
                                    focusRequester = favoriteListsRowFocus,
                                    onClick = { showFavoriteLists = true },
                                    modifier = Modifier
                                        .onFocusChanged { favoriteListsRowHasFocus = it.hasFocus }
                                        .semantics { contentDescription = favListsCd },
                                )
                            } else {
                                LiveTvSettingsProLockedRow(
                                    label = stringResource(R.string.livetv_fav_lists_settings_row),
                                    badgeText = stringResource(R.string.livetv_settings_pro_badge),
                                    focusRequester = favoriteListsRowFocus,
                                    onClick = {
                                        restoreFavListsFocusAfterPro = true
                                        showPro = true
                                    },
                                    modifier = Modifier
                                        .onFocusChanged { favoriteListsRowHasFocus = it.hasFocus }
                                        .semantics { contentDescription = favListsCd },
                                )
                            }
                        }

                        LiveTvSettingsGroup(title = stringResource(R.string.livetv_settings_section_hidden_pin)) {
                            val totalHiddenCount = remember(hiddenSet) {
                                hiddenSet.groupsBySource.values.sumOf { it.size } +
                                    hiddenSet.channelsBySource.values.sumOf { it.size }
                            }
                            val hiddenBadge = if (totalHiddenCount > 0) {
                                pluralStringResource(
                                    R.plurals.livetv_hidden_count_badge,
                                    totalHiddenCount,
                                    totalHiddenCount,
                                )
                            } else {
                                null
                            }
                            val hiddenChannelsCd = stringResource(R.string.livetv_hidden_channels_row_cd)
                            LiveTvSettingsActionRow(
                                label = stringResource(R.string.livetv_hidden_channels_row),
                                leadingIcon = Icons.Outlined.VisibilityOff,
                                trailingText = hiddenBadge,
                                focusRequester = hiddenChannelsRowFocus,
                                onClick = {
                                    runWithPinGate(
                                        requirePinIfUnset = true,
                                        action = PendingPinAction.OpenHiddenChannels,
                                    )
                                },
                                modifier = Modifier
                                    .onFocusChanged { hiddenChannelsRowHasFocus = it.hasFocus }
                                    .semantics { contentDescription = hiddenChannelsCd },
                            )
                            if (pinIsSet) {
                                LiveTvSettingsActionRow(
                                    label = stringResource(R.string.livetv_pin_change_row),
                                    leadingIcon = Icons.Outlined.Lock,
                                    focusRequester = pinPrimaryRowFocus,
                                    onClick = {
                                        activePinPrompt = ActivePinPrompt(
                                            mode = LiveTvPinDialogMode.CHANGE,
                                            pendingAction = PendingPinAction.RestorePinRowFocus,
                                        )
                                    },
                                    modifier = Modifier.onFocusChanged { pinPrimaryRowHasFocus = it.hasFocus },
                                )
                                LiveTvSettingsActionRow(
                                    label = stringResource(R.string.livetv_pin_remove_row),
                                    destructive = true,
                                    leadingIcon = Icons.Outlined.LockOpen,
                                    onClick = {
                                        activePinPrompt = ActivePinPrompt(
                                            mode = LiveTvPinDialogMode.REMOVE,
                                            pendingAction = PendingPinAction.RestorePinRowFocus,
                                        )
                                    },
                                )
                            } else {
                                LiveTvSettingsActionRow(
                                    label = stringResource(R.string.livetv_pin_set_row),
                                    leadingIcon = Icons.Outlined.Lock,
                                    focusRequester = pinPrimaryRowFocus,
                                    onClick = {
                                        activePinPrompt = ActivePinPrompt(
                                            mode = LiveTvPinDialogMode.SET,
                                            pendingAction = PendingPinAction.RestorePinRowFocus,
                                        )
                                    },
                                    modifier = Modifier.onFocusChanged { pinPrimaryRowHasFocus = it.hasFocus },
                                )
                            }
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_pin_supporting_text),
                            )
                        }

                        LiveTvSettingsGroup(title = stringResource(R.string.livetv_tv_transfer_section_title)) {
                            LiveTvSettingsActionRow(
                                label = stringResource(R.string.livetv_tv_transfer_export_action),
                                leadingIcon = Icons.Outlined.Upload,
                                onClick = { showExportTransferDialog = true },
                            )
                            LiveTvSettingsActionRow(
                                label = stringResource(R.string.livetv_tv_transfer_import_action),
                                leadingIcon = Icons.Outlined.Download,
                                onClick = { showImportTransferDialog = true },
                            )
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_tv_transfer_section_help),
                            )
                        }

                        LiveTvSettingsGroup(title = stringResource(R.string.livetv_tv_backup_section_title)) {
                            if (hasBackupRestore) {
                                LiveTvSettingsActionRow(
                                    label = stringResource(R.string.livetv_tv_backup_create_row),
                                    leadingIcon = Icons.Outlined.Upload,
                                    focusRequester = createBackupRowFocus,
                                    onClick = { showCreateBackupDialog = true },
                                    modifier = Modifier.onFocusChanged { createBackupRowHasFocus = it.hasFocus },
                                )
                            } else {
                                LiveTvSettingsProLockedRow(
                                    label = stringResource(R.string.livetv_tv_backup_create_row),
                                    badgeText = stringResource(R.string.livetv_settings_pro_badge),
                                    focusRequester = createBackupRowFocus,
                                    onClick = {
                                        restoreCreateBackupFocusAfterPro = true
                                        showPro = true
                                    },
                                    modifier = Modifier.onFocusChanged { createBackupRowHasFocus = it.hasFocus },
                                )
                            }
                            LiveTvSettingsActionRow(
                                label = stringResource(R.string.livetv_tv_backup_restore_code_row),
                                leadingIcon = Icons.Outlined.Download,
                                focusRequester = restoreBackupRowFocus,
                                onClick = { showRestoreBackupDialog = true },
                                modifier = Modifier.onFocusChanged { restoreBackupRowHasFocus = it.hasFocus },
                            )
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_tv_backup_section_help),
                            )
                        }

                        LiveTvSettingsGroup(title = stringResource(R.string.livetv_pro_title)) {
                            LiveTvSettingsValueRow(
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
        }
    }

    if (showFirstRunNotice) {
        FirstRunNoticeTv(
            onDismiss = {
                scope.launch {
                    preferences.setHasSeenSourceNotice(true)
                    showFirstRunNotice = false
                    showWizard = true
                }
            },
        )
    }

    if (showWizard) {
        SourceWizardTvScreen(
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

    pendingDeleteSource?.let { pending ->
        TvDeleteSourceConfirmDialog(
            label = pending.label,
            onConfirm = {
                val target = pending
                pendingDeleteSource = null
                scope.launch {
                    deleteTvSourceCascade(
                        database = database,
                        credentialVault = credentialVault,
                        source = target,
                    )
                    if (prefs.activeSourceId == target.sourceId) {
                        preferences.setActiveSourceId(SourceId.GATEWAY.value)
                    }
                    reloadSourcesTick++
                }
            },
            onDismiss = { pendingDeleteSource = null },
        )
    }

    sourceMgmtState.editingSource?.let { editing ->
        TvEditSourceDialog(
            editing = editing,
            onLabelChange = sourceManagementViewModel::updateEditLabel,
            onPlaylistUrlChange = sourceManagementViewModel::updateEditPlaylistUrl,
            onEpgUrlChange = sourceManagementViewModel::updateEditEpgUrl,
            onHeadersTextChange = sourceManagementViewModel::updateEditHeadersText,
            onEpgOffsetChange = sourceManagementViewModel::updateEditEpgOffsetMinutes,
            onSave = {
                // Strip stray tabs already in the loaded text at save time; the dialog
                // also filters them out of typed input.
                sourceManagementViewModel.updateEditHeadersText(
                    editing.headersText.replace("\t", ""),
                )
                scope.launch {
                    if (sourceManagementViewModel.saveEdit()) {
                        reloadSourcesTick++
                    }
                }
            },
            onDismiss = sourceManagementViewModel::dismissEdit,
        )
    }

    sourceMgmtState.diagnosticsText?.let { report ->
        TvDiagnosticsDialog(
            report = report,
            onDismiss = sourceManagementViewModel::dismissDiagnostics,
        )
    }

    if (showExportTransferDialog) {
        TvExportSetupCodeDialog(
            repository = transferRepository,
            onDismiss = { showExportTransferDialog = false },
        )
    }

    if (showImportTransferDialog) {
        TvImportSetupCodeDialog(
            repository = transferRepository,
            onApplied = { summary ->
                showImportTransferDialog = false
                reloadSourcesTick++
                scope.launch {
                    if (summary.appliedPrefs) {
                        draftOverride = null
                        gatewayLocator.refresh()
                    }
                    for (source in summary.insertedSources) {
                        refreshingSourceId = source.id.value
                        try {
                            refreshRunner.refreshSource(source.id)
                        } finally {
                            refreshingSourceId = null
                            reloadSourcesTick++
                        }
                    }
                }
            },
            onDismiss = { showImportTransferDialog = false },
        )
    }

    if (showCreateBackupDialog) {
        TvCreateBackupDialog(
            repository = backupRepository,
            relay = backupRelay,
            onNeedsPro = {
                showCreateBackupDialog = false
                restoreCreateBackupFocusAfterPro = true
                showPro = true
            },
            onDismiss = {
                showCreateBackupDialog = false
                restoreCreateBackupRowFocusTick++
            },
        )
    }

    if (showRestoreBackupDialog) {
        TvRestoreBackupFromCodeDialog(
            repository = backupRepository,
            relay = backupRelay,
            onRestored = { summary ->
                reloadSourcesTick++
                scope.launch {
                    if (summary.appliedPrefs) {
                        draftOverride = null
                        try {
                            gatewayLocator.refresh()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        }
                    }
                    for (source in summary.insertedSources) {
                        refreshingSourceId = source.id.value
                        try {
                            refreshRunner.refreshSource(source.id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        } finally {
                            refreshingSourceId = null
                            reloadSourcesTick++
                        }
                    }
                }
            },
            onDismiss = {
                showRestoreBackupDialog = false
                restoreRestoreBackupRowFocusTick++
            },
        )
    }

    if (showPro) {
        ProScreen(
            onDismiss = {
                showPro = false
                if (restoreFavListsFocusAfterPro) {
                    restoreFavListsFocusAfterPro = false
                    restoreFavoriteListsRowFocusTick++
                }
                if (restoreCreateBackupFocusAfterPro) {
                    restoreCreateBackupFocusAfterPro = false
                    restoreCreateBackupRowFocusTick++
                }
            },
        )
    }

    if (showFavoriteLists) {
        FavoriteListsTvScreen(
            onDismiss = {
                showFavoriteLists = false
                restoreFavoriteListsRowFocusTick++
            },
        )
    }

    if (showHiddenChannels) {
        HiddenChannelsTvScreen(
            onDismiss = {
                showHiddenChannels = false
                restoreHiddenRowFocusTick++
            },
        )
    }

    activePinPrompt?.let { prompt ->
        LiveTvPinDialog(
            mode = prompt.mode,
            liveTvPin = liveTvPin,
            subtitleOverride = prompt.subtitleOverrideRes?.let { stringResource(it) },
            onSuccess = {
                activePinPrompt = null
                executePendingPinAction(prompt.pendingAction)
            },
            onDismiss = {
                activePinPrompt = null
                when (prompt.pendingAction) {
                    PendingPinAction.OpenHiddenChannels -> restoreHiddenRowFocusTick++
                    PendingPinAction.RestorePinRowFocus -> restorePinRowFocusTick++
                    is PendingPinAction.EditSource, is PendingPinAction.DeleteSource -> Unit
                }
            },
        )
    }

    editingShortcutButton?.let { button ->
        val currentAction = prefs.remoteShortcuts[button] ?: RemoteAction.DEFAULT
        val options = RemoteAction.entries.map { action ->
            LiveTvPickerOption(
                id = action.wireValue,
                label = stringResource(action.labelRes),
            )
        }
        LiveTvSettingsPickerSheet(
            title = stringResource(button.labelRes),
            chooseOptionText = stringResource(R.string.livetv_settings_picker_choose_option),
            backToCloseText = stringResource(R.string.livetv_settings_picker_back_to_close),
            options = options,
            selectedId = currentAction.wireValue,
            onSelect = { selectedId ->
                val chosen = RemoteAction.fromWire(selectedId)
                editingShortcutButton = null
                scope.launch {
                    remoteShortcutResolver.assign(button, chosen)
                }
            },
            onDismiss = { editingShortcutButton = null },
        )
    }

    editingRecordingPadding?.let { edge ->
        RecordingPaddingPicker(
            title = stringResource(
                when (edge) {
                    RecordingPaddingEdge.Start -> R.string.livetv_recording_start_early
                    RecordingPaddingEdge.End -> R.string.livetv_recording_end_late
                },
            ),
            selectedMinutes = when (edge) {
                RecordingPaddingEdge.Start -> prefs.recordingPadStartMinutes
                RecordingPaddingEdge.End -> prefs.recordingPadEndMinutes
            },
            onSelect = { minutes ->
                editingRecordingPadding = null
                scope.launch {
                    when (edge) {
                        RecordingPaddingEdge.Start -> preferences.setRecordingPadStartMinutes(minutes)
                        RecordingPaddingEdge.End -> preferences.setRecordingPadEndMinutes(minutes)
                    }
                }
            },
            onDismiss = { editingRecordingPadding = null },
        )
    }
}

private enum class RecordingPaddingEdge { Start, End }

private sealed interface PendingPinAction {
    data object OpenHiddenChannels : PendingPinAction

    data class EditSource(val sourceId: SourceId) : PendingPinAction

    data class DeleteSource(val source: LiveSourceEntity) : PendingPinAction

    data object RestorePinRowFocus : PendingPinAction
}

private data class ActivePinPrompt(
    val mode: LiveTvPinDialogMode,
    val pendingAction: PendingPinAction,
    @StringRes val subtitleOverrideRes: Int? = null,
)

@Composable
private fun TvSourcesSection(
    sources: List<LiveSourceEntity>,
    activeSourceId: String,
    refreshingSourceId: String?,
    onCycleActiveSource: () -> Unit,
    onAddSource: () -> Unit,
    onToggleEnabled: (LiveSourceEntity) -> Unit,
    onRefreshSource: (LiveSourceEntity) -> Unit,
    onRequestDelete: (LiveSourceEntity) -> Unit,
    onEditSource: (LiveSourceEntity) -> Unit,
    onExportDiagnostics: () -> Unit,
) {
    val activeLabel = sources.firstOrNull { it.sourceId == activeSourceId }?.label
        ?: stringResource(R.string.livetv_settings_source_gateway_default)
    val addSourceCd = stringResource(R.string.livetv_settings_source_add_cd)
    val exportDiagnosticsCd = stringResource(R.string.livetv_settings_source_export_diagnostics_cd)

    LiveTvSettingsGroup(title = stringResource(R.string.livetv_settings_section_sources)) {
        LiveTvSettingsValueRow(
            label = stringResource(R.string.livetv_settings_active_source),
            value = activeLabel,
            onClick = onCycleActiveSource,
        )
        LiveTvSettingsFooterText(text = stringResource(R.string.livetv_settings_active_source_help))

        sources.forEach { source ->
            val isGateway = source.sourceId == SourceId.GATEWAY.value ||
                source.kind.equals(SourceKind.GATEWAY.name, ignoreCase = true)
            if (isGateway) {
                LiveTvSettingsInfoRow(
                    label = source.label,
                    value = stringResource(R.string.livetv_settings_source_gateway_summary),
                    singleLine = false,
                )
            } else {
                TvCompactSourceRow(
                    source = source,
                    isRefreshing = refreshingSourceId == source.sourceId,
                    onToggleEnabled = { onToggleEnabled(source) },
                    onRefresh = { onRefreshSource(source) },
                    onEdit = { onEditSource(source) },
                    onDelete = { onRequestDelete(source) },
                )
            }
        }

        LiveTvSettingsActionRow(
            label = stringResource(R.string.livetv_settings_source_add),
            leadingIcon = Icons.Outlined.Add,
            onClick = onAddSource,
            modifier = Modifier.semantics { contentDescription = addSourceCd },
        )
        LiveTvSettingsActionRow(
            label = stringResource(R.string.livetv_settings_source_export_diagnostics),
            leadingIcon = Icons.Outlined.Info,
            onClick = onExportDiagnostics,
            modifier = Modifier.semantics { contentDescription = exportDiagnosticsCd },
        )
    }
}

@Composable
private fun TvCompactSourceRow(
    source: LiveSourceEntity,
    isRefreshing: Boolean,
    onToggleEnabled: () -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val toggleText = if (source.enabled) {
        stringResource(R.string.livetv_settings_source_disable)
    } else {
        stringResource(R.string.livetv_settings_source_enable)
    }
    val toggleCd = if (source.enabled) {
        stringResource(R.string.livetv_settings_source_disable_cd, source.label)
    } else {
        stringResource(R.string.livetv_settings_source_enable_cd, source.label)
    }
    val refreshText = if (isRefreshing) {
        stringResource(R.string.livetv_settings_source_refreshing)
    } else {
        stringResource(R.string.livetv_settings_source_refresh)
    }
    val refreshCd = stringResource(R.string.livetv_settings_source_refresh_cd, source.label)
    val editText = stringResource(R.string.livetv_settings_source_edit)
    val editCd = stringResource(R.string.livetv_settings_source_edit_cd, source.label)
    val deleteText = stringResource(R.string.livetv_settings_source_delete)
    val deleteCd = stringResource(R.string.livetv_settings_source_delete_cd, source.label)

    LiveTvSettingsNestedGroup {
        LiveTvSettingsInfoRow(
            label = source.label,
            value = stringResource(R.string.livetv_settings_source_row_summary, source.channelCount),
        )
        LiveTvSettingsActionRow(
            label = toggleText,
            onClick = onToggleEnabled,
            showChevron = false,
            modifier = Modifier.semantics { contentDescription = toggleCd },
        )
        LiveTvSettingsActionRow(
            label = refreshText,
            enabled = !isRefreshing,
            leadingIcon = Icons.Outlined.Refresh,
            showChevron = false,
            onClick = onRefresh,
            modifier = Modifier.semantics { contentDescription = refreshCd },
        )
        LiveTvSettingsActionRow(
            label = editText,
            leadingIcon = Icons.Outlined.Edit,
            onClick = onEdit,
            modifier = Modifier.semantics { contentDescription = editCd },
        )
        LiveTvSettingsActionRow(
            label = deleteText,
            destructive = true,
            leadingIcon = Icons.Outlined.Delete,
            onClick = onDelete,
            modifier = Modifier.semantics { contentDescription = deleteCd },
        )
    }
}

@Composable
private fun TvDeleteSourceConfirmDialog(
    label: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    LiveTvDialog(
        title = stringResource(R.string.livetv_settings_source_delete_title, label),
        message = stringResource(R.string.livetv_settings_source_delete_body),
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_settings_source_delete_cancel),
                onClick = onDismiss,
                style = LiveTvDialogActionStyle.Default,
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_settings_source_delete_confirm),
                onClick = onConfirm,
                style = LiveTvDialogActionStyle.Destructive,
            ),
        ),
    )
}

@Composable
private fun TvEditSourceDialog(
    editing: EditSourceTvState,
    onLabelChange: (String) -> Unit,
    onPlaylistUrlChange: (String) -> Unit,
    onEpgUrlChange: (String) -> Unit,
    onHeadersTextChange: (String) -> Unit,
    onEpgOffsetChange: (Int) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val labelFocus = remember { FocusRequester() }
    val playlistFocus = remember { FocusRequester() }
    val epgFocus = remember { FocusRequester() }
    val headersFocus = remember { FocusRequester() }
    val offsetFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    var firstFieldHasFocus by remember { mutableStateOf(false) }
    var showOffsetPicker by remember { mutableStateOf(false) }
    LaunchedEffect(editing.sourceId) {
        requestDialogInitialFocus(labelFocus) { firstFieldHasFocus }
    }

    val labelTitle = stringResource(R.string.livetv_settings_source_edit_label)
    val playlistTitle = stringResource(R.string.livetv_settings_source_edit_playlist_url)
    val epgTitle = stringResource(R.string.livetv_settings_source_edit_epg_url)
    val headersTitle = stringResource(R.string.livetv_settings_source_edit_headers)
    val offsetTitle = stringResource(R.string.livetv_settings_source_edit_epg_offset)
    val saveText = stringResource(R.string.livetv_settings_source_edit_save)
    val saveCd = stringResource(R.string.livetv_settings_source_edit_save_cd)
    val cancelText = stringResource(R.string.livetv_settings_source_edit_cancel)
    val cancelCd = stringResource(R.string.livetv_settings_source_edit_cancel_cd)

    val labelDownFocus = if (editing.useLocalFile) epgFocus else playlistFocus
    val epgUpFocus = if (editing.useLocalFile) labelFocus else playlistFocus
    val afterHeadersDownFocus = if (editing.isM3uSource) offsetFocus else saveFocus
    val afterHeadersNextFocus = if (editing.isM3uSource) offsetFocus else cancelFocus
    val actionsUpFocus = if (editing.isM3uSource) offsetFocus else headersFocus

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        LiveTvSelectToShowImeHost {
            val density = LocalDensity.current
            val imeVisible = WindowInsets.isImeVisible
            val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp().value }
            val imeRequested = LocalLiveTvSelectToShowImeGate.current?.isOpen == true

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LiveTvColors.DialogScrim),
            ) {
                val effectiveImeBottom = effectiveTvDialogImeBottomDp(
                    imeBottomDp = imeBottomDp,
                    imeVisible = imeVisible,
                    imeRequested = imeRequested,
                    viewportHeightDp = maxHeight.value,
                ).dp
                val imeActive = effectiveImeBottom > 0.dp

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = effectiveImeBottom)
                        .windowInsetsPadding(WindowInsets.safeDrawing.exclude(WindowInsets.ime))
                        .padding(
                            horizontal = LiveTvDimens.SafeAreaX,
                            vertical = if (imeActive) 12.dp else LiveTvDimens.SafeAreaVertical,
                        ),
                    contentAlignment = if (imeActive) Alignment.TopCenter else Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 560.dp)
                            .liveTvDialogSurface()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_settings_source_edit_title, editing.label),
                            style = LiveTvType.confirmTitle(),
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .liveTvImeAwareFieldContext(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = labelTitle.liveTvDisplayUppercase(),
                                style = LiveTvType.groupHeader(),
                                color = LiveTvColors.SecondaryText,
                            )
                            LiveTvTextField(
                                value = editing.label,
                                onValueChange = onLabelChange,
                                hint = stringResource(R.string.livetv_settings_source_edit_label_hint),
                                fieldDescription = labelTitle,
                                isError = editing.error == EditSourceTvError.EMPTY_LABEL,
                                imeAction = ImeAction.Next,
                                focusRequester = labelFocus,
                                downFocus = labelDownFocus,
                                nextFocus = labelDownFocus,
                                modifier = Modifier.onFocusChanged { firstFieldHasFocus = it.hasFocus },
                            )
                        }

                        if (editing.useLocalFile) {
                            Text(
                                text = playlistTitle.liveTvDisplayUppercase(),
                                style = LiveTvType.groupHeader(),
                                color = LiveTvColors.SecondaryText,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_settings_source_edit_local_playlist_note),
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                                    .liveTvImeAwareFieldContext(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = playlistTitle.liveTvDisplayUppercase(),
                                    style = LiveTvType.groupHeader(),
                                    color = LiveTvColors.SecondaryText,
                                )
                                LiveTvTextField(
                                    value = editing.playlistUrl,
                                    onValueChange = onPlaylistUrlChange,
                                    hint = stringResource(R.string.livetv_settings_source_edit_playlist_hint),
                                    fieldDescription = playlistTitle,
                                    isError = editing.error == EditSourceTvError.EMPTY_PLAYLIST,
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Next,
                                    focusRequester = playlistFocus,
                                    upFocus = labelFocus,
                                    downFocus = epgFocus,
                                    previousFocus = labelFocus,
                                    nextFocus = epgFocus,
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .liveTvImeAwareFieldContext(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = epgTitle.liveTvDisplayUppercase(),
                                style = LiveTvType.groupHeader(),
                                color = LiveTvColors.SecondaryText,
                            )
                            LiveTvTextField(
                                value = editing.epgUrl,
                                onValueChange = onEpgUrlChange,
                                hint = stringResource(R.string.livetv_settings_source_edit_epg_hint),
                                fieldDescription = epgTitle,
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Next,
                                focusRequester = epgFocus,
                                upFocus = epgUpFocus,
                                downFocus = headersFocus,
                                previousFocus = epgUpFocus,
                                nextFocus = headersFocus,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .liveTvImeAwareFieldContext(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = headersTitle.liveTvDisplayUppercase(),
                                style = LiveTvType.groupHeader(),
                                color = LiveTvColors.SecondaryText,
                            )
                            LiveTvTextField(
                                value = editing.headersText,
                                // Tab is a focus key on TV, not text: strip it instead of
                                // inserting a tab character into the headers.
                                onValueChange = { onHeadersTextChange(it.replace("\t", "")) },
                                hint = stringResource(R.string.livetv_settings_source_edit_headers_hint),
                                fieldDescription = headersTitle,
                                singleLine = false,
                                maxLines = 3,
                                imeAction = ImeAction.Done,
                                onImeAction = { runCatching { afterHeadersDownFocus.requestFocus() } },
                                focusRequester = headersFocus,
                                upFocus = epgFocus,
                                downFocus = afterHeadersDownFocus,
                                previousFocus = epgFocus,
                                nextFocus = afterHeadersNextFocus,
                            )
                        }

                        if (editing.isM3uSource) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = offsetTitle.liveTvDisplayUppercase(),
                                    style = LiveTvType.groupHeader(),
                                    color = LiveTvColors.SecondaryText,
                                )
                                LiveTvSettingsValueRow(
                                    label = offsetTitle,
                                    value = formatEpgOffsetMinutes(editing.epgOffsetMinutes),
                                    onClick = { showOffsetPicker = true },
                                    focusRequester = offsetFocus,
                                    modifier = Modifier.focusProperties {
                                        up = headersFocus
                                        down = saveFocus
                                        previous = headersFocus
                                        next = cancelFocus
                                    },
                                )
                            }
                        }

                        if (editing.error != null) {
                            val errorText = when (editing.error) {
                                EditSourceTvError.EMPTY_LABEL ->
                                    stringResource(R.string.livetv_settings_source_edit_error_label)
                                EditSourceTvError.EMPTY_PLAYLIST ->
                                    stringResource(R.string.livetv_settings_source_edit_error_playlist)
                            }
                            Text(
                                text = errorText,
                                style = LiveTvType.rowDetail(),
                                color = LiveTvColors.StopText,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    error(errorText)
                                },
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .liveTvImeAwareFieldContext(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LiveTvDialogButton(
                                label = cancelText,
                                onClick = onDismiss,
                                style = LiveTvDialogActionStyle.Default,
                                modifier = Modifier
                                    .focusRequester(cancelFocus)
                                    .focusProperties {
                                        up = actionsUpFocus
                                        right = saveFocus
                                        previous = actionsUpFocus
                                        next = saveFocus
                                    }
                                    .semantics { contentDescription = cancelCd },
                            )
                            LiveTvDialogButton(
                                label = saveText,
                                onClick = onSave,
                                style = LiveTvDialogActionStyle.Primary,
                                modifier = Modifier
                                    .focusRequester(saveFocus)
                                    .focusProperties {
                                        up = actionsUpFocus
                                        left = cancelFocus
                                        previous = cancelFocus
                                    }
                                    .semantics { contentDescription = saveCd },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showOffsetPicker && editing.isM3uSource) {
        val offsetOptions = remember {
            EPG_OFFSET_OPTIONS.map { minutes ->
                LiveTvPickerOption(
                    id = minutes.toString(),
                    label = formatEpgOffsetMinutes(minutes),
                )
            }
        }
        LiveTvSettingsPickerSheet(
            title = offsetTitle,
            chooseOptionText = stringResource(R.string.livetv_settings_picker_choose_option),
            backToCloseText = stringResource(R.string.livetv_settings_picker_back_to_close),
            options = offsetOptions,
            selectedId = editing.epgOffsetMinutes.toString(),
            onSelect = { selectedId ->
                selectedId.toIntOrNull()?.let(onEpgOffsetChange)
                showOffsetPicker = false
            },
            onDismiss = { showOffsetPicker = false },
        )
    }
}

@Composable
private fun TvDiagnosticsDialog(
    report: String,
    onDismiss: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val closeFocus = remember { FocusRequester() }
    var closeHasFocus by remember { mutableStateOf(false) }
    var reportFocused by remember { mutableStateOf(false) }
    LaunchedEffect(report) {
        requestDialogInitialFocus(closeFocus) { closeHasFocus }
    }

    val textCd = stringResource(R.string.livetv_settings_diagnostics_text_cd)
    val closeText = stringResource(R.string.livetv_settings_diagnostics_close)
    val closeCd = stringResource(R.string.livetv_settings_diagnostics_close_cd)
    val reportShape = LiveTvShapes.CellShape

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .safeDrawingPadding()
                .padding(horizontal = LiveTvDimens.SafeAreaX, vertical = LiveTvDimens.SafeAreaVertical),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp)
                    .liveTvDialogSurface()
                    .padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_settings_diagnostics_title),
                    style = LiveTvType.confirmTitle(),
                )
                Text(
                    text = stringResource(R.string.livetv_settings_diagnostics_subtitle),
                    style = LiveTvType.dialogBody(),
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .clip(reportShape)
                        .background(Color.White.copy(alpha = 0.05f), reportShape)
                        .border(
                            width = if (reportFocused) 1.5.dp else 1.dp,
                            color = if (reportFocused) LiveTvColors.Paper else LiveTvColors.PanelStroke,
                            shape = reportShape,
                        )
                        .onFocusChanged { reportFocused = it.hasFocus }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionUp -> {
                                    if (scrollState.value > 0) {
                                        scope.launch { scrollState.scrollBy(-96f) }
                                        true
                                    } else {
                                        false
                                    }
                                }

                                Key.DirectionDown -> {
                                    if (scrollState.value < scrollState.maxValue) {
                                        scope.launch { scrollState.scrollBy(96f) }
                                        true
                                    } else {
                                        focusManager.moveFocus(FocusDirection.Down)
                                        true
                                    }
                                }

                                else -> false
                            }
                        }
                        .semantics { contentDescription = textCd }
                        .focusable()
                        .verticalScroll(scrollState)
                        .padding(16.dp),
                ) {
                    Text(
                        text = report,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                        ),
                        color = LiveTvColors.Paper,
                    )
                }

                LiveTvDialogButton(
                    label = closeText,
                    onClick = onDismiss,
                    style = LiveTvDialogActionStyle.Primary,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .focusRequester(closeFocus)
                        .onFocusChanged { closeHasFocus = it.hasFocus }
                        .semantics { contentDescription = closeCd },
                )
            }
        }
    }
}

private suspend fun requestDialogInitialFocus(
    focusRequester: FocusRequester,
    isFocused: () -> Boolean,
) {
    for (attempt in 0 until 12) {
        withFrameNanos { }
        if (isFocused()) return
        runCatching { focusRequester.requestFocus() }
        if (isFocused()) return
    }
}

private fun ensureTvGatewayPinned(
    sources: List<LiveSourceEntity>,
    gatewayLabel: String,
): List<LiveSourceEntity> {
    val isGateway: (LiveSourceEntity) -> Boolean = {
        it.sourceId == SourceId.GATEWAY.value || it.kind.equals(SourceKind.GATEWAY.name, ignoreCase = true)
    }
    val gateway = sources.filter(isGateway)
    val local = sources.filterNot(isGateway)
    if (gateway.isNotEmpty()) return gateway + local
    val pinned = LiveSourceEntity(
        sourceId = SourceId.GATEWAY.value,
        kind = SourceKind.GATEWAY.name,
        label = gatewayLabel,
        enabled = true,
        headersJson = "{}",
        hideAdultGroups = false,
        adultKeywordsJson = "[]",
        epgMatchedCount = 0,
        channelCount = 0,
        createdAtMs = 0L,
    )
    return listOf(pinned) + local
}

private fun nextEnabledSourceId(
    currentActiveSourceId: String,
    sources: List<LiveSourceEntity>,
): String? {
    val enabledIds = sources
        .filter {
            it.sourceId == SourceId.GATEWAY.value ||
                it.kind.equals(SourceKind.GATEWAY.name, ignoreCase = true) ||
                it.enabled
        }
        .map { it.sourceId }
    if (enabledIds.size <= 1) return null
    val idx = enabledIds.indexOf(currentActiveSourceId)
    val nextIdx = if (idx < 0) 0 else (idx + 1) % enabledIds.size
    return enabledIds[nextIdx].takeIf { it != currentActiveSourceId }
}

private suspend fun readTvSources(database: LiveTvDatabase): List<LiveSourceEntity> =
    withContext(Dispatchers.IO) {
        val sql =
            "SELECT sourceId, kind, label, playlistUrl, epgUrl, credentialRef, enabled, " +
                "headersJson, hideAdultGroups, adultKeywordsJson, tlsPinSha256, " +
                "selectedGroupsJson, lastRefreshMs, lastRefreshError, epgMatchedCount, " +
                "channelCount, createdAtMs, epgOffsetMinutes FROM livetv_sources " +
                "ORDER BY createdAtMs ASC, sourceId ASC"
        val rows = mutableListOf<LiveSourceEntity>()
        database.openHelper.readableDatabase
            .query(sql, arrayOf<Any?>())
            .use { cursor ->
                while (cursor.moveToNext()) {
                    rows.add(
                        LiveSourceEntity(
                            sourceId = cursor.getString(0),
                            kind = cursor.getString(1),
                            label = cursor.getString(2),
                            playlistUrl = if (cursor.isNull(3)) null else cursor.getString(3),
                            epgUrl = if (cursor.isNull(4)) null else cursor.getString(4),
                            credentialRef = if (cursor.isNull(5)) null else cursor.getString(5),
                            enabled = cursor.getInt(6) != 0,
                            headersJson = cursor.getString(7),
                            hideAdultGroups = cursor.getInt(8) != 0,
                            adultKeywordsJson = cursor.getString(9),
                            tlsPinSha256 = if (cursor.isNull(10)) null else cursor.getString(10),
                            selectedGroupsJson = if (cursor.isNull(11)) null else cursor.getString(11),
                            lastRefreshMs = if (cursor.isNull(12)) null else cursor.getLong(12),
                            lastRefreshError = if (cursor.isNull(13)) null else cursor.getString(13),
                            epgMatchedCount = cursor.getInt(14),
                            channelCount = cursor.getInt(15),
                            createdAtMs = cursor.getLong(16),
                            epgOffsetMinutes = cursor.getInt(17),
                        ),
                    )
                }
            }
        rows
    }

private suspend fun updateTvSourceEnabled(
    database: LiveTvDatabase,
    sourceId: String,
    enabled: Boolean,
) {
    withContext(Dispatchers.IO) {
        database.openHelper.writableDatabase.execSQL(
            "UPDATE livetv_sources SET enabled = ? WHERE sourceId = ?",
            arrayOf<Any?>(if (enabled) 1 else 0, sourceId),
        )
    }
}

private suspend fun deleteTvSourceCascade(
    database: LiveTvDatabase,
    credentialVault: CredentialVault,
    source: LiveSourceEntity,
) {
    // Chunked cascade in livetv-core: commits per chunk and removes the source row last, so
    // an interrupted delete is simply re-runnable. Vault cleanup runs only after it succeeds.
    SourceCascadeDeleter(database).deleteSource(source.sourceId)
    source.credentialRef?.let { ref ->
        runCatching { credentialVault.delete(ref) }
    }
    runCatching { credentialVault.delete("adult-pin-${source.sourceId}") }
}

/** The label for a start-buffer preset; the presets themselves live in `:livetv-core`. */
private val LiveStartBufferPreset.labelRes: Int
    get() = when (this) {
        LiveStartBufferPreset.FAST -> R.string.livetv_settings_start_buffer_fast
        LiveStartBufferPreset.BALANCED -> R.string.livetv_settings_start_buffer_balanced
        LiveStartBufferPreset.STABLE -> R.string.livetv_settings_start_buffer_stable
    }

@Composable
private fun ConnectionStatusBlock(
    availability: LiveTvAvailability,
    isChecking: Boolean,
    hasEnabledLocalSource: Boolean,
) {
    if (isChecking) {
        LiveTvSettingsInfoRow(
            label = stringResource(R.string.livetv_settings_connection_status_label),
            value = stringResource(R.string.livetv_settings_connection_status_checking),
        )
        return
    }
    if (gatewayStatusKind(availability, hasEnabledLocalSource) == GatewayStatusKind.NotUsed) {
        LiveTvSettingsInfoRow(
            label = stringResource(R.string.livetv_settings_connection_status_label),
            value = stringResource(R.string.livetv_settings_gateway_not_used),
        )
        LiveTvSettingsFooterText(
            text = stringResource(R.string.livetv_settings_gateway_not_used_help),
        )
        return
    }
    when (availability) {
        is LiveTvAvailability.Enabled -> {
            LiveTvSettingsInfoRow(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_settings_connection_status_connected),
            )
            val safeAddress = remember(availability.gatewayBaseUrl) {
                safeDisplayGatewayAddress(availability.gatewayBaseUrl)
            }
            if (safeAddress != null) {
                LiveTvSettingsFooterText(
                    text = safeAddress,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        LiveTvAvailability.NotEnabled -> {
            LiveTvSettingsInfoRow(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_status_not_enabled),
            )
            LiveTvSettingsFooterText(
                text = stringResource(R.string.livetv_settings_connection_status_not_enabled),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        LiveTvAvailability.NoGateway -> {
            LiveTvSettingsInfoRow(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_settings_connection_status_no_gateway),
            )
            LiveTvSettingsFooterText(
                text = stringResource(R.string.livetv_settings_connection_status_no_gateway_help),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        LiveTvAvailability.Unknown -> {
            LiveTvSettingsInfoRow(
                label = stringResource(R.string.livetv_settings_connection_status_label),
                value = stringResource(R.string.livetv_settings_connection_status_unknown),
            )
            LiveTvSettingsFooterText(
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

@get:StringRes
private val RemoteButton.labelRes: Int
    get() = when (this) {
        RemoteButton.RED -> R.string.livetv_remote_button_red
        RemoteButton.GREEN -> R.string.livetv_remote_button_green
        RemoteButton.YELLOW -> R.string.livetv_remote_button_yellow
        RemoteButton.BLUE -> R.string.livetv_remote_button_blue
        RemoteButton.LONG_RED -> R.string.livetv_remote_button_long_red
        RemoteButton.LONG_GREEN -> R.string.livetv_remote_button_long_green
        RemoteButton.LONG_YELLOW -> R.string.livetv_remote_button_long_yellow
        RemoteButton.LONG_BLUE -> R.string.livetv_remote_button_long_blue
        RemoteButton.LONG_0 -> R.string.livetv_remote_button_long_0
    }

@get:StringRes
private val RemoteAction.labelRes: Int
    get() = when (this) {
        RemoteAction.DEFAULT -> R.string.livetv_remote_action_default
        RemoteAction.FAVORITES -> R.string.livetv_remote_action_favorites
        RemoteAction.RECORDINGS -> R.string.livetv_remote_action_recordings
        RemoteAction.SPORTS -> R.string.livetv_remote_action_sports
        RemoteAction.MULTI_VIEW -> R.string.livetv_remote_action_multi_view
        RemoteAction.LAST_CHANNEL -> R.string.livetv_remote_action_last_channel
        RemoteAction.AUDIO_TRACK -> R.string.livetv_remote_action_audio_track
        RemoteAction.NONE -> R.string.livetv_remote_action_none
    }
