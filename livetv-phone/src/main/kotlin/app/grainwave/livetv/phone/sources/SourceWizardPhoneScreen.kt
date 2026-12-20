// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sources

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.findActivity
import app.grainwave.livetv.phone.rememberLiveTvAvailability
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvFieldGroup
import app.grainwave.livetv.phone.ui.LiveTvFieldSeparator
import app.grainwave.livetv.phone.ui.LiveTvFilterChip
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvSection
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.LiveTvSectionHeader
import app.grainwave.livetv.phone.ui.LiveTvSwitchRow
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.security.RedactingUrlFormatter
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.M3uParser
import app.grainwave.livetv.source.PreflightResult
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceFetcher
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceImporter
import app.grainwave.livetv.source.SourceWriter
import app.grainwave.livetv.source.UnreachableKind
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Phone setup wizard for adding a direct Live TV source (Choice -> Details -> Preflight ->
 * Groups -> Adult PIN -> Done), gated by [SiloSessionProvider].
 */
@Composable
fun SourceWizardPhoneScreen(
    onDismiss: () -> Unit,
    onDone: (SourceId) -> Unit = {},
    onOpenGatewaySettings: () -> Unit = {},
    viewModel: SourceWizardPhoneViewModel? = null,
) {
    val context = LocalContext.current
    val resolvedViewModel = viewModel ?: rememberPhoneWizardViewModel(context)
    val uiState by resolvedViewModel.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(resolvedViewModel) {
        resolvedViewModel.checkSession()
    }

    val playlistPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                takePersistableReadPermission(context, uri)
                resolvedViewModel.setPlaylistDocument(
                    uri = uri.toString(),
                    displayName = resolveDisplayName(context, uri),
                )
            }
        }

    val epgPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                takePersistableReadPermission(context, uri)
                resolvedViewModel.setEpgDocument(
                    uri = uri.toString(),
                    displayName = resolveDisplayName(context, uri),
                )
            }
        }

    val isImporting = uiState.step is WizardStep.Importing
    Dialog(
        onDismissRequest = { if (!isImporting) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = !isImporting,
            dismissOnClickOutside = false,
        ),
    ) {
        ConfigureFullScreenDialogWindow()
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvPhoneColors.SettingsBackground),
            topBar = {
                LiveTvTopBar(
                    title = stringResource(R.string.livetv_source_wizard_title),
                    onBackClick = if (uiState.step !is WizardStep.Importing) {
                        {
                            if (!resolvedViewModel.back()) {
                                onDismiss()
                            }
                        }
                    } else {
                        null
                    },
                    backDescription = stringResource(R.string.livetv_source_wizard_back),
                    containerColor = LiveTvPhoneColors.SettingsBackground,
                    centerTitle = true,
                )
            },
            containerColor = LiveTvPhoneColors.SettingsBackground,
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
            ),
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(
                        horizontal = LiveTvPhoneDimens.PageGutter,
                        vertical = LiveTvPhoneDimens.PageTopPadding,
                    ),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = LiveTvPhoneDimens.FormMaxWidth)
                        .fillMaxWidth(),
                ) {
                    when (val step = uiState.step) {
                    WizardStep.SignInRequired -> SignInRequiredContent(onDismiss = onDismiss)

                    WizardStep.Choice -> ChoiceContent(
                        onOpenGatewaySettings = onOpenGatewaySettings,
                        onSelectM3u = { scope.launch { resolvedViewModel.selectPlaylistSource() } },
                    )

                    is WizardStep.Details -> DetailsContent(
                        draft = uiState.draft,
                        error = step.error,
                        onLabelChange = resolvedViewModel::setLabel,
                        onModeChange = resolvedViewModel::setUseLocalFile,
                        onPlaylistUrlChange = resolvedViewModel::setPlaylistUrl,
                        onPickPlaylistFile = {
                            try {
                                playlistPicker.launch(
                                    arrayOf(
                                        "audio/x-mpegurl",
                                        "application/vnd.apple.mpegurl",
                                        "application/x-mpegurl",
                                        "*/*",
                                    ),
                                )
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(
                                    context,
                                    R.string.livetv_source_no_file_picker,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        onEpgUrlChange = resolvedViewModel::setEpgUrl,
                        onPickEpgFile = {
                            try {
                                epgPicker.launch(
                                    arrayOf(
                                        "application/xml",
                                        "text/xml",
                                        "application/gzip",
                                        "*/*",
                                    ),
                                )
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(
                                    context,
                                    R.string.livetv_source_no_file_picker,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                        onClearEpgFile = { resolvedViewModel.setEpgDocument(null, null) },
                        onCheckPlaylist = { scope.launch { resolvedViewModel.runPreflight() } },
                    )

                    is WizardStep.Preflight -> PreflightContent(
                        step = step,
                        onTrustCertificate = { fingerprint ->
                            scope.launch { resolvedViewModel.acceptTofuCertificate(fingerprint) }
                        },
                        onRetry = { scope.launch { resolvedViewModel.runPreflight() } },
                        onBack = { resolvedViewModel.back() },
                    )

                    is WizardStep.Groups -> GroupsContent(
                        step = step,
                        draft = uiState.draft,
                        onToggleGroup = resolvedViewModel::toggleGroup,
                        onSelectAll = resolvedViewModel::selectAllGroups,
                        onClearAll = resolvedViewModel::clearGroupSelection,
                        onManualGroupsChange = resolvedViewModel::setManualGroupsInput,
                        onContinue = { scope.launch { resolvedViewModel.confirmGroups() } },
                    )

                    is WizardStep.AdultPin -> {
                        if (step.requiresPinSetup) {
                            SecureScreenEffect()
                        }
                        AdultPinContent(
                            draft = uiState.draft,
                            requiresPinSetup = step.requiresPinSetup,
                            error = step.error,
                            onToggleHideAdult = resolvedViewModel::setHideAdultGroups,
                            onPinChange = resolvedViewModel::setAdultPin,
                            onPinConfirmChange = resolvedViewModel::setAdultPinConfirm,
                            onImport = { scope.launch { resolvedViewModel.confirmAdultAndImport() } },
                        )
                    }

                    is WizardStep.Importing -> ImportingContent(importedCount = step.importedCount)

                    is WizardStep.ImportFailed -> ImportFailedContent(
                        reason = step.reason,
                        onRetry = { scope.launch { resolvedViewModel.runImport() } },
                        onBack = { resolvedViewModel.back() },
                    )

                    is WizardStep.Done -> DoneContent(
                        step = step,
                        onFinish = {
                            onDone(step.sourceId)
                            onDismiss()
                        },
                    )
                }
                }
            }
        }
    }
}

@Composable
private fun rememberPhoneWizardViewModel(context: Context): SourceWizardPhoneViewModel {
    val sessionProvider: SiloSessionProvider = koinInject()
    val preferences: LiveTvPreferences = koinInject()
    val database: LiveTvDatabase = koinInject()
    val sourceWriter: SourceWriter = koinInject()
    val liveTvPin: LiveTvPin = koinInject()
    val fetcherFactory: (SourceConfig) -> SourceFetcher = koinInject()
    val appContext = context.applicationContext

    return remember(
        sessionProvider,
        preferences,
        database,
        sourceWriter,
        liveTvPin,
        fetcherFactory,
        appContext,
    ) {
        SourceWizardPhoneViewModel(
            sessionProvider = sessionProvider,
            fetcherFactory = fetcherFactory,
            importerFactory = { config -> SourceImporter(fetcher = fetcherFactory(config)) },
            sourceWriter = sourceWriter,
            sourceRegistry = RoomSourceRegistry(database),
            liveTvPin = liveTvPin,
            setActiveSourceId = preferences::setActiveSourceId,
            documentStreamOpener = DocumentStreamOpener { uriString ->
                appContext.contentResolver.openInputStream(Uri.parse(uriString))
            },
        )
    }
}

/**
 * Sets `FLAG_SECURE` on the host window while credential/PIN fields are composed and restores
 * the previous flag state on dispose.
 */
@Composable
private fun SecureScreenEffect() {
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(view, context) {
        val window = (view as? DialogWindowProvider)?.window
            ?: (view.parent as? DialogWindowProvider)?.window
            ?: context.findActivity()?.window
        val hadFlag = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (!hadFlag) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}

@Composable
private fun SignInRequiredContent(onDismiss: () -> Unit) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.livetv_source_signin_required_title),
                color = LiveTvPhoneColors.OnSurface,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.livetv_source_signin_required_body),
                style = LiveTvPhoneText.Body,
                color = LiveTvPhoneColors.SecondaryText,
            )
            LiveTvActionButton(
                text = stringResource(R.string.livetv_source_wizard_done),
                onClick = onDismiss,
                kind = LiveTvButtonKind.Primary,
            )
        }
    }
}

@Composable
private fun ChoiceContent(
    onOpenGatewaySettings: () -> Unit,
    onSelectM3u: () -> Unit,
) {
    val availability = rememberLiveTvAvailability()
    val gatewayStatus = gatewayChoiceStatusLabel(availability)
    val gatewayConnected = availability is LiveTvAvailability.Enabled

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LiveTvPhoneDimens.PageBottomSpacer),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_source_choice_subtitle),
            style = LiveTvPhoneText.Body,
            color = LiveTvPhoneColors.SecondaryText,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        LiveTvSectionCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_source_choice_gateway_title),
                    style = LiveTvPhoneText.Headline,
                    color = LiveTvPhoneColors.OnSurface,
                )
                Text(
                    text = stringResource(R.string.livetv_source_choice_gateway_desc),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
                Text(
                    text = stringResource(R.string.livetv_source_choice_gateway_status, gatewayStatus),
                    style = LiveTvPhoneText.RowDescription,
                    color = if (gatewayConnected) LiveTvPhoneColors.Success else LiveTvPhoneColors.SecondaryText,
                )
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_source_choice_gateway_action),
                    onClick = onOpenGatewaySettings,
                    kind = LiveTvButtonKind.Glass,
                    compact = true,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        LiveTvSectionCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_source_choice_m3u_title),
                    style = LiveTvPhoneText.Headline,
                    color = LiveTvPhoneColors.OnSurface,
                )
                Text(
                    text = stringResource(R.string.livetv_source_choice_m3u_desc),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_source_wizard_next),
                    onClick = onSelectM3u,
                    kind = LiveTvButtonKind.Primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun gatewayChoiceStatusLabel(availability: LiveTvAvailability): String = when (availability) {
    is LiveTvAvailability.Enabled -> stringResource(R.string.livetv_source_choice_gateway_connected)
    LiveTvAvailability.NotEnabled -> stringResource(R.string.livetv_source_choice_gateway_not_enabled)
    LiveTvAvailability.NoGateway -> stringResource(R.string.livetv_source_choice_gateway_not_found)
    LiveTvAvailability.Unknown -> stringResource(R.string.livetv_source_choice_gateway_unknown)
}

@Composable
private fun DetailsContent(
    draft: SourceDraft,
    error: DetailsError?,
    onLabelChange: (String) -> Unit,
    onModeChange: (Boolean) -> Unit,
    onPlaylistUrlChange: (String) -> Unit,
    onPickPlaylistFile: () -> Unit,
    onEpgUrlChange: (String) -> Unit,
    onPickEpgFile: () -> Unit,
    onClearEpgFile: () -> Unit,
    onCheckPlaylist: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LiveTvPhoneDimens.PageBottomSpacer),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LiveTvSectionHeader(
            title = stringResource(R.string.livetv_source_details_title),
            modifier = Modifier.padding(horizontal = 0.dp),
        )
        LiveTvTextField(
            value = draft.label,
            onValueChange = onLabelChange,
            placeholder = stringResource(R.string.livetv_source_label_hint),
            icon = Icons.Outlined.Label,
            imeAction = ImeAction.Next,
            isError = error == DetailsError.EMPTY_LABEL,
            showsClearButton = true,
        )
        if (error == DetailsError.EMPTY_LABEL) {
            LiveTvErrorText(text = stringResource(R.string.livetv_source_details_error_label))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveTvFilterChip(
                label = stringResource(R.string.livetv_source_mode_url),
                selected = !draft.useLocalFile,
                onClick = { onModeChange(false) },
            )
            LiveTvFilterChip(
                label = stringResource(R.string.livetv_source_mode_file),
                selected = draft.useLocalFile,
                onClick = { onModeChange(true) },
            )
        }

        if (!draft.useLocalFile) {
            LiveTvTextField(
                value = draft.playlistUrl,
                onValueChange = onPlaylistUrlChange,
                placeholder = stringResource(R.string.livetv_source_playlist_url_hint),
                icon = Icons.Outlined.Link,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
                isError = error == DetailsError.EMPTY_PLAYLIST,
                showsClearButton = true,
            )
        } else {
            LiveTvActionButton(
                text = stringResource(R.string.livetv_source_pick_playlist_file),
                onClick = onPickPlaylistFile,
                kind = LiveTvButtonKind.Glass,
                compact = true,
                icon = Icons.Outlined.FolderOpen,
            )
            if (!draft.playlistDocumentName.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.livetv_source_selected_file, draft.playlistDocumentName),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (draft.showsLocalFileNotice) {
                Text(
                    text = stringResource(R.string.livetv_source_local_file_stays_on_phone),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }

        if (error == DetailsError.EMPTY_PLAYLIST) {
            LiveTvErrorText(text = stringResource(R.string.livetv_source_details_error_playlist))
        }

        LiveTvSectionHeader(
            title = stringResource(R.string.livetv_source_epg_optional_header),
            modifier = Modifier.padding(top = 4.dp),
        )
        if (!draft.useLocalFile) {
            LiveTvTextField(
                value = draft.epgUrl,
                onValueChange = onEpgUrlChange,
                placeholder = stringResource(R.string.livetv_source_epg_url_hint),
                icon = Icons.Outlined.Link,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
                showsClearButton = true,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_source_pick_epg_file),
                    onClick = onPickEpgFile,
                    kind = LiveTvButtonKind.Glass,
                    fullWidth = false,
                    compact = true,
                    icon = Icons.Outlined.FolderOpen,
                    modifier = Modifier.weight(1f),
                )
                if (!draft.epgDocumentUri.isNullOrBlank()) {
                    LiveTvActionButton(
                        text = stringResource(R.string.livetv_source_clear_epg_file),
                        onClick = onClearEpgFile,
                        kind = LiveTvButtonKind.Plain,
                        fullWidth = false,
                        compact = true,
                    )
                }
            }
            if (!draft.epgDocumentName.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.livetv_source_selected_file, draft.epgDocumentName),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }

        if (draft.hasCleartextInput) {
            CleartextNoticeBanner()
        }

        LiveTvActionButton(
            text = stringResource(R.string.livetv_source_check_action),
            onClick = onCheckPlaylist,
            kind = LiveTvButtonKind.Primary,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun CleartextNoticeBanner() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Outlined.Warning,
            contentDescription = null,
            tint = LiveTvPhoneColors.Warning,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(R.string.livetv_source_cleartext_warning),
            style = LiveTvPhoneText.RowDescription,
            color = LiveTvPhoneColors.Warning,
        )
    }
}

@Composable
private fun PreflightContent(
    step: WizardStep.Preflight,
    onTrustCertificate: (String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LiveTvPhoneDimens.PageBottomSpacer),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (step.checking) {
            LiveTvSectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CircularProgressIndicator(
                        color = LiveTvPhoneColors.Paper,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = stringResource(R.string.livetv_source_preflight_checking),
                        style = LiveTvPhoneText.RowLabel,
                        color = LiveTvPhoneColors.OnSurface,
                    )
                }
            }
            return@Column
        }

        when (val failure = step.failure) {
            is PreflightResult.TlsWarning -> {
                LiveTvSectionCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(LiveTvPhoneColors.Warning.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = LiveTvPhoneColors.Warning,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.livetv_source_preflight_tls_title),
                            style = LiveTvPhoneText.Headline,
                            color = LiveTvPhoneColors.OnSurface,
                        )
                        Text(
                            text = stringResource(R.string.livetv_source_preflight_tls_body),
                            style = LiveTvPhoneText.Body,
                            color = LiveTvPhoneColors.SecondaryText,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(10.dp))
                                .padding(12.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.livetv_source_preflight_tls_fingerprint,
                                    failure.fingerprintSha256,
                                ),
                                style = LiveTvPhoneText.RowDescription.copy(fontFamily = FontFamily.Monospace),
                                color = LiveTvPhoneColors.OnSurface,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            LiveTvActionButton(
                                text = stringResource(R.string.livetv_source_preflight_tls_trust),
                                onClick = { onTrustCertificate(failure.fingerprintSha256) },
                                kind = LiveTvButtonKind.Primary,
                            )
                            LiveTvActionButton(
                                text = stringResource(R.string.livetv_source_wizard_back),
                                onClick = onBack,
                                kind = LiveTvButtonKind.Glass,
                            )
                        }
                    }
                }
            }

            is PreflightResult.Unreachable -> {
                val msgRes = when (failure.reason) {
                    UnreachableKind.DNS -> R.string.livetv_source_preflight_unreachable_dns
                    UnreachableKind.CONNECT -> R.string.livetv_source_preflight_unreachable_connect
                    UnreachableKind.TIMEOUT -> R.string.livetv_source_preflight_unreachable_timeout
                }
                PreflightErrorBlock(message = stringResource(msgRes), onRetry = onRetry, onBack = onBack)
            }

            is PreflightResult.AuthRejected -> {
                PreflightErrorBlock(
                    message = stringResource(R.string.livetv_source_preflight_auth, failure.status),
                    onRetry = onRetry,
                    onBack = onBack,
                )
            }

            is PreflightResult.DowngradeBlocked -> {
                PreflightErrorBlock(
                    message = stringResource(
                        R.string.livetv_source_preflight_downgrade,
                        RedactingUrlFormatter.formatUrl(failure.fromUrl),
                        RedactingUrlFormatter.formatUrl(failure.toUrl),
                    ),
                    onRetry = onRetry,
                    onBack = onBack,
                )
            }

            is PreflightResult.UnsupportedScheme -> {
                PreflightErrorBlock(
                    message = stringResource(
                        R.string.livetv_source_preflight_scheme,
                        RedactingUrlFormatter.formatUrl(failure.url),
                    ),
                    onRetry = onRetry,
                    onBack = onBack,
                )
            }

            PreflightResult.MalformedOrEmpty,
            is PreflightResult.Ok,
            is PreflightResult.TooLarge,
            null,
            -> {
                PreflightErrorBlock(
                    message = stringResource(R.string.livetv_source_preflight_malformed),
                    onRetry = onRetry,
                    onBack = onBack,
                )
            }
        }
    }
}

@Composable
private fun PreflightErrorBlock(
    message: String,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LiveTvErrorText(text = message)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_source_wizard_retry),
                    onClick = onRetry,
                    kind = LiveTvButtonKind.Primary,
                )
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_source_wizard_back),
                    onClick = onBack,
                    kind = LiveTvButtonKind.Glass,
                )
            }
        }
    }
}

@Composable
private fun GroupsContent(
    step: WizardStep.Groups,
    draft: SourceDraft,
    onToggleGroup: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onManualGroupsChange: (String) -> Unit,
    onContinue: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LiveTvSectionHeader(
            title = stringResource(R.string.livetv_source_groups_title),
            modifier = Modifier.padding(horizontal = 0.dp),
        )

        if (draft.isCleartext) {
            CleartextNoticeBanner()
        }

        if (step.forcedByLimit) {
            Text(
                text = stringResource(R.string.livetv_source_groups_forced_notice, M3uParser.MAX_CHANNELS),
                style = LiveTvPhoneText.Body,
                color = LiveTvPhoneColors.Warning,
            )
        } else {
            Text(
                text = stringResource(
                    R.string.livetv_source_groups_summary,
                    pluralStringResource(
                        R.plurals.livetv_source_groups_count,
                        draft.totalChannelsHint,
                        draft.totalChannelsHint,
                    ),
                    pluralStringResource(
                        R.plurals.livetv_source_group_count,
                        draft.availableGroups.size,
                        draft.availableGroups.size,
                    ),
                ),
                style = LiveTvPhoneText.Body,
                color = LiveTvPhoneColors.SecondaryText,
            )
        }

        if (draft.availableGroups.isEmpty() && step.forcedByLimit) {
            Text(
                text = stringResource(R.string.livetv_source_groups_empty_forced),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
            LiveTvTextField(
                value = draft.manualGroupsInput,
                onValueChange = onManualGroupsChange,
                placeholder = stringResource(R.string.livetv_source_groups_manual_hint),
                imeAction = ImeAction.Done,
                showsClearButton = true,
            )
            Spacer(modifier = Modifier.weight(1f))
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiveTvControlPill(
                    label = stringResource(R.string.livetv_source_groups_select_all),
                    icon = Icons.Outlined.CheckBox,
                    onClick = onSelectAll,
                )
                LiveTvControlPill(
                    label = stringResource(R.string.livetv_source_groups_clear_all),
                    icon = Icons.Outlined.ClearAll,
                    onClick = onClearAll,
                )
            }
            LazyColumn(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(LiveTvPhoneDimens.GroupRadius))
                    .background(LiveTvPhoneColors.GroupedCell),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(draft.availableGroups, key = { it.title }) { group ->
                    val checked = group.title in draft.selectedGroups
                    val showDivider = draft.availableGroups.firstOrNull()?.title != group.title
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LiveTvPhoneDimens.RowMinHeight)
                            .liveTvRowDivider(show = showDivider)
                            .clickable { onToggleGroup(group.title) }
                            .padding(
                                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                                vertical = 10.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = if (checked) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                            contentDescription = null,
                            tint = if (checked) LiveTvPhoneColors.OnSurface else LiveTvPhoneColors.SecondaryText,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = group.title,
                                style = LiveTvPhoneText.RowLabel,
                                color = LiveTvPhoneColors.OnSurface,
                            )
                            if (group.channelCount > 0) {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.livetv_source_groups_count,
                                        group.channelCount,
                                        group.channelCount,
                                    ),
                                    style = LiveTvPhoneText.RowDescription,
                                    color = LiveTvPhoneColors.SecondaryText,
                                )
                            }
                        }
                    }
                }
            }
        }

        when (step.error) {
            GroupsError.NONE_SELECTED ->
                LiveTvErrorText(text = stringResource(R.string.livetv_source_groups_error_none))

            GroupsError.OVER_CAP ->
                LiveTvErrorText(
                    text = stringResource(
                        R.string.livetv_source_groups_over_cap_warning,
                        draft.totalChannelsHint,
                        M3uParser.MAX_CHANNELS,
                    ),
                )

            null -> Unit
        }

        LiveTvActionButton(
            text = stringResource(R.string.livetv_source_wizard_next),
            onClick = onContinue,
            kind = LiveTvButtonKind.Primary,
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}

@Composable
private fun AdultPinContent(
    draft: SourceDraft,
    requiresPinSetup: Boolean,
    error: PinError?,
    onToggleHideAdult: (Boolean) -> Unit,
    onPinChange: (String) -> Unit,
    onPinConfirmChange: (String) -> Unit,
    onImport: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = LiveTvPhoneDimens.PageBottomSpacer),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LiveTvSection(
            title = stringResource(R.string.livetv_source_adult_title),
            footer = stringResource(
                if (requiresPinSetup) {
                    R.string.livetv_source_adult_desc
                } else {
                    R.string.livetv_source_adult_desc_pin_set
                },
            ),
        ) {
            LiveTvSwitchRow(
                label = stringResource(R.string.livetv_source_adult_toggle),
                checked = draft.hideAdultGroups,
                onCheckedChange = onToggleHideAdult,
            )
        }

        if (draft.hideAdultGroups && requiresPinSetup) {
            LiveTvFieldGroup(isError = error != null) {
                LiveTvTextField(
                    value = draft.adultPin,
                    onValueChange = onPinChange,
                    placeholder = stringResource(R.string.livetv_source_adult_pin_hint),
                    icon = Icons.Outlined.Lock,
                    isSecure = true,
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Next,
                    isError = error != null,
                )
                LiveTvFieldSeparator()
                LiveTvTextField(
                    value = draft.adultPinConfirm,
                    onValueChange = onPinConfirmChange,
                    placeholder = stringResource(R.string.livetv_source_adult_pin_confirm_hint),
                    icon = Icons.Outlined.Lock,
                    isSecure = true,
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                    isError = error == PinError.MISMATCH,
                )
            }
            when (error) {
                PinError.INVALID_FORMAT ->
                    LiveTvErrorText(text = stringResource(R.string.livetv_source_adult_pin_error_format))

                PinError.MISMATCH ->
                    LiveTvErrorText(text = stringResource(R.string.livetv_source_adult_pin_error_mismatch))

                null -> Unit
            }
        }

        LiveTvActionButton(
            text = stringResource(R.string.livetv_source_import_action),
            onClick = onImport,
            kind = LiveTvButtonKind.Primary,
        )
    }
}

@Composable
private fun ImportingContent(importedCount: Int) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.livetv_source_importing_title),
                style = LiveTvPhoneText.Headline,
                color = LiveTvPhoneColors.OnSurface,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CircularProgressIndicator(
                    color = LiveTvPhoneColors.Paper,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(32.dp),
                )
                Text(
                    text = stringResource(R.string.livetv_source_importing_count, importedCount),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }
    }
}

@Composable
private fun ImportFailedContent(
    reason: String,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(LiveTvPhoneColors.Destructive.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = LiveTvPhoneColors.Destructive,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = stringResource(R.string.livetv_source_import_failed_title),
                style = LiveTvPhoneText.Headline,
                color = LiveTvPhoneColors.OnSurface,
            )
            LiveTvErrorText(text = reason)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_source_wizard_retry),
                    onClick = onRetry,
                    kind = LiveTvButtonKind.Primary,
                )
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_source_wizard_back),
                    onClick = onBack,
                    kind = LiveTvButtonKind.Glass,
                )
            }
        }
    }
}

@Composable
private fun DoneContent(
    step: WizardStep.Done,
    onFinish: () -> Unit,
) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(LiveTvPhoneColors.Success.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = LiveTvPhoneColors.Success,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(
                text = stringResource(R.string.livetv_source_done_title),
                color = LiveTvPhoneColors.OnSurface,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(
                    R.string.livetv_source_done_summary,
                    step.label,
                    pluralStringResource(
                        R.plurals.livetv_source_groups_count,
                        step.channelCount,
                        step.channelCount,
                    ),
                    pluralStringResource(
                        R.plurals.livetv_source_group_count,
                        step.groupCount,
                        step.groupCount,
                    ),
                ),
                style = LiveTvPhoneText.Body,
                color = LiveTvPhoneColors.OnSurface,
            )
            if (step.epgMatched > 0) {
                Text(
                    text = stringResource(R.string.livetv_source_done_epg_matched, step.epgMatched),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
            if (!step.epgWarning.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.livetv_source_done_epg_warning, step.epgWarning),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.Warning,
                )
            }
            if (step.isLocalFile) {
                Text(
                    text = stringResource(R.string.livetv_source_local_file_stays_on_phone),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
            LiveTvActionButton(
                text = stringResource(R.string.livetv_source_wizard_done),
                onClick = onFinish,
                kind = LiveTvButtonKind.Primary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private fun takePersistableReadPermission(
    context: Context,
    uri: Uri,
) {
    runCatching {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }
}

private fun resolveDisplayName(
    context: Context,
    uri: Uri,
): String {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val name = cursor.getString(index)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
    }
    return uri.lastPathSegment ?: uri.toString()
}
