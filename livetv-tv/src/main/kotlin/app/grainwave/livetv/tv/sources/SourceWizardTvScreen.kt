// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)

package app.grainwave.livetv.tv.sources

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialog
import app.grainwave.livetv.tv.ui.LiveTvDialogAction
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSelectToShowImeHost
import app.grainwave.livetv.tv.ui.LiveTvSettingsToggleRow
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.LiveTvTextField
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.LocalLiveTvSelectToShowImeGate
import app.grainwave.livetv.tv.ui.effectiveTvDialogImeBottomDp
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvImeAwareFieldContext
import app.grainwave.livetv.tv.ui.liveTvInvertedRowBorder
import app.grainwave.livetv.tv.ui.liveTvInvertedRowColors
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.pairing.PairingPayload
import app.grainwave.livetv.security.CredentialVault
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
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.pairing.ListenerState
import app.grainwave.livetv.tv.rememberLiveTvAvailability
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private const val QR_BITMAP_SIZE_PX: Int = 320

/**
 * 10-foot TV setup wizard for adding a direct Live TV source
 * (Choice -> Phone Push / Web Fallback / Manual -> Preflight -> Groups -> Adult Lock -> Done),
 * gated by [SiloSessionProvider].
 */
@Composable
fun SourceWizardTvScreen(
    onDismiss: () -> Unit,
    onDone: (SourceId) -> Unit = {},
    onOpenGatewaySettings: () -> Unit = {},
    viewModel: SourceWizardTvViewModel? = null,
) {
    val resolvedViewModel = viewModel ?: rememberTvWizardViewModel()
    val uiState by resolvedViewModel.state.collectAsState()
    val availability = rememberLiveTvAvailability()
    val scope = rememberCoroutineScope()

    DisposableEffect(resolvedViewModel) {
        onDispose { resolvedViewModel.dispose() }
    }

    LaunchedEffect(resolvedViewModel) {
        resolvedViewModel.checkSession(scope)
    }

    var lastStepClass by remember { mutableStateOf<Class<out WizardStep>?>(null) }
    val currentStepClass = uiState.step::class.java
    val previousStepClass = remember(currentStepClass) { lastStepClass }
    LaunchedEffect(currentStepClass) {
        lastStepClass = currentStepClass
    }

    val received = uiState.pairing as? ListenerState.Received
    val showConfirmDraftDialog = uiState.step is WizardStep.Choice && received != null
    var wasConfirmDraftDialogOpen by remember { mutableStateOf(false) }
    var choiceRestoreFocusToken by remember { mutableStateOf(0) }
    LaunchedEffect(showConfirmDraftDialog) {
        if (wasConfirmDraftDialogOpen && !showConfirmDraftDialog && uiState.step is WizardStep.Choice) {
            choiceRestoreFocusToken++
        }
        wasConfirmDraftDialogOpen = showConfirmDraftDialog
    }

    var headerBackHasFocus by remember { mutableStateOf(false) }

    Dialog(
        // System Back steps back through the wizard (keeping the draft) like the
        // header Back pill; only Back from the first step closes the wizard.
        onDismissRequest = {
            if (!resolvedViewModel.back()) {
                onDismiss()
            }
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        LiveTvSelectToShowImeHost {
            val density = LocalDensity.current
            val imeVisible = WindowInsets.isImeVisible
            val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp().value }
            val imeGate = LocalLiveTvSelectToShowImeGate.current
            val keyboardController = LocalSoftwareKeyboardController.current
            val imeRequested = imeGate?.isOpen == true

            // Dismiss any open soft keyboard when the wizard step changes (e.g.
            // ManualDetails -> Preflight) so it never stays stuck over the new step.
            LaunchedEffect(uiState.step) {
                imeGate?.closeAll()
                keyboardController?.hide()
            }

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
                            vertical = if (imeActive) 8.dp else 12.dp,
                        ),
                    contentAlignment = if (imeActive) Alignment.TopCenter else Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 880.dp)
                            .liveTvDialogSurface()
                            // 12dp vertical (was 20dp): gives the Choice step comfortable
                            // 1080p headroom so its bottom card buttons never clip.
                            .padding(horizontal = 28.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TvWizardHeader(
                            step = uiState.step,
                            onBack = {
                                if (!resolvedViewModel.back()) {
                                    onDismiss()
                                }
                            },
                            onBackFocusChanged = { headerBackHasFocus = it },
                        )

                        val scrollState = rememberScrollState()
                        LaunchedEffect(uiState.step) {
                            scrollState.scrollTo(0)
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(scrollState),
                        ) {
                            when (val step = uiState.step) {
                                WizardStep.SignInRequired -> TvWizardSignInRequiredStep(onClose = onDismiss)

                                WizardStep.Choice -> TvWizardChoiceStep(
                                    uiState = uiState,
                                    availability = availability,
                                    onSelectManual = { scope.launch { resolvedViewModel.selectManualEntry() } },
                                    onOpenGatewaySettings = onOpenGatewaySettings,
                                    onRegenerateCode = { resolvedViewModel.startPairing(scope) },
                                    onScrollToTop = { scope.launch { scrollState.animateScrollTo(0) } },
                                    initialFocusTarget = if (previousStepClass == WizardStep.ManualDetails::class.java) {
                                        ChoiceFocusTarget.MANUAL
                                    } else {
                                        ChoiceFocusTarget.PHONE_PUSH
                                    },
                                    restoreFocusToken = choiceRestoreFocusToken,
                                    externalFocusActive = headerBackHasFocus && uiState.step !is WizardStep.Importing,
                                )

                                is WizardStep.ManualDetails -> TvWizardManualDetailsStep(
                                    draft = uiState.draft,
                                    error = step.error,
                                    onLabelChange = resolvedViewModel::setLabel,
                                    onPlaylistUrlChange = resolvedViewModel::setPlaylistUrl,
                                    onEpgUrlChange = resolvedViewModel::setEpgUrl,
                                    onCheckPlaylist = { scope.launch { resolvedViewModel.runPreflight() } },
                                    focusCheckOnEnter = previousStepClass == WizardStep.Preflight::class.java ||
                                        previousStepClass == WizardStep.Groups::class.java,
                                )

                                is WizardStep.Preflight -> TvWizardPreflightStep(
                                    step = step,
                                    onTrustCertificate = { fp ->
                                        scope.launch { resolvedViewModel.acceptTofuCertificate(fp) }
                                    },
                                    onRetry = { scope.launch { resolvedViewModel.runPreflight() } },
                                    onBack = { resolvedViewModel.back() },
                                )

                                is WizardStep.Groups -> TvWizardGroupsStep(
                                    step = step,
                                    draft = uiState.draft,
                                    onToggleGroup = resolvedViewModel::toggleGroup,
                                    onSelectAll = resolvedViewModel::selectAllGroups,
                                    onClearAll = resolvedViewModel::clearGroupSelection,
                                    onManualGroupsChange = resolvedViewModel::setManualGroupsInput,
                                    onContinue = resolvedViewModel::confirmGroups,
                                    focusContinueOnEnter = previousStepClass == WizardStep.AdultPin::class.java,
                                )

                                is WizardStep.AdultPin -> TvWizardAdultPinStep(
                                    draft = uiState.draft,
                                    error = step.error,
                                    onToggleHideAdult = resolvedViewModel::setHideAdultGroups,
                                    onPinChange = resolvedViewModel::setAdultPin,
                                    onPinConfirmChange = resolvedViewModel::setAdultPinConfirm,
                                    onImport = { scope.launch { resolvedViewModel.confirmAdultAndImport() } },
                                    focusImportOnEnter = previousStepClass == WizardStep.ImportFailed::class.java,
                                )

                                is WizardStep.Importing -> TvWizardImportingStep(step = step)

                                is WizardStep.ImportFailed -> TvWizardImportFailedStep(
                                    step = step,
                                    onRetry = { scope.launch { resolvedViewModel.runImport() } },
                                    onBack = { resolvedViewModel.back() },
                                )

                                is WizardStep.Done -> TvWizardDoneStep(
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
    }

    if (showConfirmDraftDialog && received != null) {
        TvWizardConfirmDraftDialog(
            draft = received.draft,
            onAccept = { scope.launch { resolvedViewModel.confirmReceivedDraft() } },
            onReject = resolvedViewModel::rejectReceivedDraft,
        )
    }
}

@Composable
private fun rememberTvWizardViewModel(): SourceWizardTvViewModel {
    val sessionProvider: SiloSessionProvider = koinInject()
    val preferences: LiveTvPreferences = koinInject()
    val database: LiveTvDatabase = koinInject()
    val sourceWriter: SourceWriter = koinInject()
    val credentialVault: CredentialVault = koinInject()
    val fetcherFactory: (SourceConfig) -> SourceFetcher = koinInject()

    return remember(
        sessionProvider,
        preferences,
        database,
        sourceWriter,
        credentialVault,
        fetcherFactory,
    ) {
        SourceWizardTvViewModel(
            sessionProvider = sessionProvider,
            pairingFactory = { ListenerTvPairingHandle(bindAddress = resolveLanAddress()) },
            fetcherFactory = fetcherFactory,
            importerFactory = { config -> SourceImporter(fetcher = fetcherFactory(config)) },
            sourceWriter = sourceWriter,
            sourceRegistry = RoomSourceRegistry(database),
            credentialVault = credentialVault,
            setActiveSourceId = preferences::setActiveSourceId,
        )
    }
}

@Composable
private fun TvWizardHeader(
    step: WizardStep,
    onBack: () -> Unit,
    onBackFocusChanged: (Boolean) -> Unit = {},
) {
    val backCd = stringResource(R.string.livetv_tv_source_wizard_back)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (step !is WizardStep.Importing) {
            LiveTvHeroActionPill(
                label = backCd,
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                onClick = onBack,
                variant = LiveTvPillVariant.Hollow,
                heightOverride = 34.dp,
                horizontalPaddingOverride = 14.dp,
                iconSizeOverride = 16.dp,
                iconLabelSpacingOverride = 6.dp,
                labelStyle = LiveTvType.tabLabel(),
                modifier = Modifier
                    .onFocusChanged { onBackFocusChanged(it.isFocused) }
                    .semantics { contentDescription = backCd },
            )
        }
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(LiveTvShapes.HeaderTileShape)
                .background(LiveTvColors.PaneHeaderTile),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.PlaylistAdd,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = stringResource(R.string.livetv_tv_source_wizard_title),
            style = LiveTvType.confirmTitle(),
            modifier = Modifier.semantics { heading() },
        )
    }
}

@Composable
internal fun TvWizardSignInRequiredStep(onClose: () -> Unit) {
    val focusRequester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        requestInitialFocus(focusRequester) { hasFocus }
    }
    val closeText = stringResource(R.string.livetv_tv_source_wizard_close)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_tv_source_signin_title),
            style = LiveTvType.dialogTitle(),
        )
        Text(
            text = stringResource(R.string.livetv_tv_source_signin_body),
            style = LiveTvType.dialogBody(),
        )
        LiveTvDialogButton(
            label = closeText,
            onClick = onClose,
            style = LiveTvDialogActionStyle.Primary,
            modifier = Modifier
                .padding(top = 4.dp)
                .focusRequester(focusRequester)
                .semantics { contentDescription = closeText },
        )
    }
}

internal enum class ChoiceFocusTarget {
    PHONE_PUSH,
    MANUAL,
    GATEWAY,
}

@Composable
internal fun TvWizardChoiceStep(
    uiState: WizardUiState,
    availability: LiveTvAvailability,
    onSelectManual: () -> Unit,
    onOpenGatewaySettings: () -> Unit,
    onRegenerateCode: () -> Unit,
    onScrollToTop: () -> Unit = {},
    initialFocusTarget: ChoiceFocusTarget = ChoiceFocusTarget.PHONE_PUSH,
    restoreFocusToken: Int = 0,
    externalFocusActive: Boolean = false,
) {
    val firstCardFocus = remember { FocusRequester() }
    val manualFocus = remember { FocusRequester() }
    val gatewayFocus = remember { FocusRequester() }
    var containerHasFocus by remember { mutableStateOf(false) }
    var lastFocusedInChoice by remember { mutableStateOf<ChoiceFocusTarget?>(initialFocusTarget) }
    var regenerateRequestedToken by remember { mutableStateOf(0) }

    val initialTarget = when (initialFocusTarget) {
        ChoiceFocusTarget.MANUAL -> manualFocus
        ChoiceFocusTarget.GATEWAY -> gatewayFocus
        ChoiceFocusTarget.PHONE_PUSH -> firstCardFocus
    }
    LaunchedEffect(Unit) {
        requestInitialFocus(initialTarget) { containerHasFocus || externalFocusActive }
    }

    val regenerateSlot = when (uiState.pairing) {
        is ListenerState.Waiting -> 0
        is ListenerState.Failed -> 1
        else -> 2
    }
    var previousRegenerateSlot by remember { mutableStateOf(regenerateSlot) }
    LaunchedEffect(regenerateSlot) {
        if (previousRegenerateSlot != regenerateSlot) {
            previousRegenerateSlot = regenerateSlot
            if (uiState.pairing !is ListenerState.Received &&
                !externalFocusActive &&
                (lastFocusedInChoice == null || lastFocusedInChoice == ChoiceFocusTarget.PHONE_PUSH)
            ) {
                requestFocusWhenAttached(
                    stopWhen = {
                        externalFocusActive ||
                            (lastFocusedInChoice != null && lastFocusedInChoice != ChoiceFocusTarget.PHONE_PUSH)
                    },
                ) { firstCardFocus }
            }
        }
    }

    LaunchedEffect(regenerateRequestedToken) {
        if (regenerateRequestedToken > 0) {
            requestFocusWhenAttached(
                stopWhen = {
                    externalFocusActive ||
                        (lastFocusedInChoice != null && lastFocusedInChoice != ChoiceFocusTarget.PHONE_PUSH)
                },
            ) { firstCardFocus }
        }
    }

    var handledRestoreToken by remember { mutableStateOf(restoreFocusToken) }
    LaunchedEffect(restoreFocusToken) {
        if (restoreFocusToken > handledRestoreToken) {
            handledRestoreToken = restoreFocusToken
            lastFocusedInChoice = ChoiceFocusTarget.PHONE_PUSH
            requestFocusWhenAttached { firstCardFocus }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { containerHasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PhonePushCard(
            pairing = uiState.pairing,
            host = uiState.pairingHost,
            port = uiState.pairingPort,
            webPort = uiState.webPort,
            focusRequester = firstCardFocus,
            onRegenerateCode = {
                lastFocusedInChoice = ChoiceFocusTarget.PHONE_PUSH
                regenerateRequestedToken++
                onRegenerateCode()
            },
            onRegenerateFocused = { lastFocusedInChoice = ChoiceFocusTarget.PHONE_PUSH },
            onScrollToTop = onScrollToTop,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val manualButtonText = stringResource(R.string.livetv_tv_source_choice_manual_button)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(LiveTvShapes.CardShape)
                    .background(LiveTvColors.CardRest)
                    .border(1.dp, LiveTvColors.CardBorder, LiveTvShapes.CardShape)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_tv_source_choice_manual_title),
                    style = LiveTvType.optionRow(),
                    fontWeight = FontWeight.SemiBold,
                    color = LiveTvColors.Paper,
                )
                Text(
                    text = stringResource(R.string.livetv_tv_source_choice_manual_body),
                    style = LiveTvType.rowDetail().copy(fontSize = 13.sp, lineHeight = 16.sp),
                    color = LiveTvColors.SecondaryText,
                )
                LiveTvHeroActionPill(
                    label = manualButtonText,
                    onClick = onSelectManual,
                    variant = LiveTvPillVariant.Filled,
                    focusRequester = manualFocus,
                    heightOverride = 36.dp,
                    horizontalPaddingOverride = 16.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier
                        .onFocusChanged {
                            if (it.isFocused) lastFocusedInChoice = ChoiceFocusTarget.MANUAL
                        }
                        .semantics { contentDescription = manualButtonText },
                )
            }

            val gatewayButtonText = stringResource(R.string.livetv_tv_source_choice_gateway_button)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(LiveTvShapes.CardShape)
                    .background(LiveTvColors.CardRest)
                    .border(1.dp, LiveTvColors.CardBorder, LiveTvShapes.CardShape)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_tv_source_choice_gateway_title),
                    style = LiveTvType.optionRow(),
                    fontWeight = FontWeight.SemiBold,
                    color = LiveTvColors.Paper,
                )
                Text(
                    text = stringResource(R.string.livetv_tv_source_choice_gateway_body),
                    style = LiveTvType.rowDetail().copy(fontSize = 13.sp, lineHeight = 16.sp),
                    color = LiveTvColors.SecondaryText,
                )
                Text(
                    text = stringResource(
                        R.string.livetv_tv_source_choice_gateway_status,
                        gatewayStatusLabel(availability),
                    ),
                    style = LiveTvType.rowDetail().copy(fontSize = 13.sp, lineHeight = 16.sp),
                    color = if (availability is LiveTvAvailability.Enabled) {
                        LiveTvColors.SuccessGreen
                    } else {
                        LiveTvColors.SecondaryText
                    },
                )
                LiveTvHeroActionPill(
                    label = gatewayButtonText,
                    onClick = onOpenGatewaySettings,
                    variant = LiveTvPillVariant.Hollow,
                    focusRequester = gatewayFocus,
                    heightOverride = 36.dp,
                    horizontalPaddingOverride = 16.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier
                        .onFocusChanged {
                            if (it.isFocused) lastFocusedInChoice = ChoiceFocusTarget.GATEWAY
                        }
                        .semantics { contentDescription = gatewayButtonText },
                )
            }
        }
    }
}

internal enum class PhonePushRegeneratePlacement {
    HEADER_ROW,
    BELOW_CONTENT,
}

internal data class PhonePushLayoutSpec(
    val regeneratePlacement: PhonePushRegeneratePlacement,
    val qrSizeDp: Int,
    val cardPaddingDp: Int,
    val contentSpacingDp: Int,
    val scrollToTopOnInitialFocus: Boolean,
)

internal fun phonePushLayoutSpec(pairing: ListenerState?): PhonePushLayoutSpec = when (pairing) {
    is ListenerState.Waiting -> PhonePushLayoutSpec(
        regeneratePlacement = PhonePushRegeneratePlacement.HEADER_ROW,
        qrSizeDp = 108,
        cardPaddingDp = 12,
        contentSpacingDp = 6,
        scrollToTopOnInitialFocus = true,
    )

    else -> PhonePushLayoutSpec(
        regeneratePlacement = PhonePushRegeneratePlacement.BELOW_CONTENT,
        qrSizeDp = 108,
        cardPaddingDp = 12,
        contentSpacingDp = 6,
        scrollToTopOnInitialFocus = true,
    )
}

internal fun shouldScrollToTopOnFocus(
    isFocused: Boolean,
    layoutSpec: PhonePushLayoutSpec,
): Boolean = isFocused && layoutSpec.scrollToTopOnInitialFocus

@Composable
private fun PhonePushCard(
    pairing: ListenerState?,
    host: String,
    port: Int,
    webPort: Int,
    focusRequester: FocusRequester,
    onRegenerateCode: () -> Unit,
    onRegenerateFocused: () -> Unit = {},
    onScrollToTop: () -> Unit = {},
) {
    val regenerateText = stringResource(R.string.livetv_tv_source_choice_phone_regenerate)
    val layoutSpec = phonePushLayoutSpec(pairing)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(LiveTvShapes.CardShape)
            .background(LiveTvColors.CardRest)
            .border(1.dp, LiveTvColors.CardBorder, LiveTvShapes.CardShape)
            .padding(layoutSpec.cardPaddingDp.dp),
        verticalArrangement = Arrangement.spacedBy(layoutSpec.contentSpacingDp.dp),
    ) {
        if (layoutSpec.regeneratePlacement == PhonePushRegeneratePlacement.HEADER_ROW) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.livetv_tv_source_choice_phone_title),
                    style = LiveTvType.sectionHeader(),
                    modifier = Modifier.weight(1f),
                )
                LiveTvHeroActionPill(
                    label = regenerateText,
                    icon = Icons.Outlined.Refresh,
                    onClick = onRegenerateCode,
                    variant = LiveTvPillVariant.Hollow,
                    heightOverride = 34.dp,
                    horizontalPaddingOverride = 14.dp,
                    iconSizeOverride = 15.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            if (it.isFocused) onRegenerateFocused()
                            if (shouldScrollToTopOnFocus(it.isFocused, layoutSpec)) {
                                onScrollToTop()
                            }
                        }
                        .semantics { contentDescription = regenerateText },
                )
            }
        } else {
            Text(
                text = stringResource(R.string.livetv_tv_source_choice_phone_title),
                style = LiveTvType.sectionHeader(),
            )
        }
        Text(
            text = stringResource(R.string.livetv_tv_source_choice_phone_body),
            style = LiveTvType.rowDetail(),
            color = LiveTvColors.SecondaryText,
        )

        when (pairing) {
            is ListenerState.Waiting -> {
                var nowMs by remember(pairing.expiresAtMs) {
                    mutableLongStateOf(System.currentTimeMillis())
                }
                LaunchedEffect(pairing.expiresAtMs) {
                    while (nowMs < pairing.expiresAtMs) {
                        delay(1_000L)
                        nowMs = System.currentTimeMillis()
                    }
                }
                val remainingSeconds = ((pairing.expiresAtMs - nowMs) / 1_000L).coerceAtLeast(0L)
                val countdownText = formatCountdown(remainingSeconds)

                val qrImage = remember(pairing.qrPayloadJson) {
                    runCatching { qrBitmap(pairing.qrPayloadJson, QR_BITMAP_SIZE_PX).asImageBitmap() }
                        .getOrNull()
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (qrImage != null) {
                        Box(
                            modifier = Modifier
                                .clip(LiveTvShapes.CellShape)
                                .background(Color.White)
                                .padding(6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = qrImage,
                                contentDescription = stringResource(R.string.livetv_tv_source_choice_phone_qr_cd),
                                modifier = Modifier.size(layoutSpec.qrSizeDp.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_tv_source_choice_phone_code_label).liveTvDisplayUppercase(),
                            style = LiveTvType.eyebrow(),
                        )
                        Text(
                            text = pairing.code,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 22.sp,
                                lineHeight = 26.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = LiveTvColors.Paper,
                        )
                        Text(
                            text = stringResource(
                                R.string.livetv_tv_source_choice_phone_address_value,
                                host,
                                port,
                            ),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 15.sp,
                                lineHeight = 19.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = LiveTvColors.Paper,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text(
                                text = stringResource(
                                    R.string.livetv_tv_source_choice_phone_expires_in,
                                    countdownText,
                                ),
                                style = LiveTvType.time(),
                                color = LiveTvColors.SecondaryText,
                            )
                            Text(
                                text = stringResource(
                                    R.string.livetv_tv_source_choice_phone_attempts_remaining,
                                    pairing.attemptsRemaining,
                                ),
                                style = LiveTvType.time(),
                                color = LiveTvColors.SecondaryText,
                            )
                        }
                        if (webPort > 0 && host.isNotBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(LiveTvShapes.CellShape)
                                    .background(Color.White.copy(alpha = 0.05f))
                                    .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.CellShape)
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.livetv_tv_source_choice_web_title),
                                    style = LiveTvType.rowDetail(),
                                    fontWeight = FontWeight.SemiBold,
                                    color = LiveTvColors.Paper,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.livetv_tv_source_choice_web_url,
                                        host,
                                        webPort,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 14.sp,
                                        lineHeight = 18.sp,
                                    ),
                                    color = LiveTvColors.Paper,
                                )
                                Text(
                                    text = stringResource(R.string.livetv_tv_source_choice_web_note),
                                    style = LiveTvType.rowDetail().copy(fontSize = 12.sp, lineHeight = 15.sp),
                                    color = LiveTvColors.SecondaryText,
                                )
                            }
                        }
                    }
                }
            }

            is ListenerState.Failed -> {
                Text(
                    text = stringResource(R.string.livetv_tv_source_choice_phone_failed, pairing.code),
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.StopText,
                )
                LiveTvHeroActionPill(
                    label = regenerateText,
                    icon = Icons.Outlined.Refresh,
                    onClick = onRegenerateCode,
                    variant = LiveTvPillVariant.Filled,
                    heightOverride = 36.dp,
                    horizontalPaddingOverride = 16.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            if (it.isFocused) onRegenerateFocused()
                            if (shouldScrollToTopOnFocus(it.isFocused, layoutSpec)) {
                                onScrollToTop()
                            }
                        }
                        .semantics { contentDescription = regenerateText },
                )
            }

            else -> {
                LiveTvHeroActionPill(
                    label = regenerateText,
                    icon = Icons.Outlined.Refresh,
                    onClick = onRegenerateCode,
                    variant = LiveTvPillVariant.Hollow,
                    heightOverride = 36.dp,
                    horizontalPaddingOverride = 16.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            if (it.isFocused) onRegenerateFocused()
                            if (shouldScrollToTopOnFocus(it.isFocused, layoutSpec)) {
                                onScrollToTop()
                            }
                        }
                        .semantics { contentDescription = regenerateText },
                )
            }
        }
    }
}

@Composable
internal fun TvWizardConfirmDraftDialog(
    draft: PairingPayload,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    val hostLabel = remember(draft) {
        draft.host?.takeIf { it.isNotBlank() } ?: safeHostFromUrl(draft.playlistUrl)
    }
    val acceptText = stringResource(R.string.livetv_tv_source_confirm_accept)
    val rejectText = stringResource(R.string.livetv_tv_source_confirm_reject)

    LiveTvDialog(
        title = stringResource(R.string.livetv_tv_source_confirm_title),
        onDismissRequest = onReject,
        initialFocusIndex = 0,
        width = 500.dp,
        actions = listOf(
            LiveTvDialogAction(
                label = acceptText,
                onClick = onAccept,
                style = LiveTvDialogActionStyle.Primary,
                contentDescription = acceptText,
            ),
            LiveTvDialogAction(
                label = rejectText,
                onClick = onReject,
                style = LiveTvDialogActionStyle.Default,
                contentDescription = rejectText,
            ),
        ),
    ) {
        Text(
            text = stringResource(R.string.livetv_tv_source_confirm_label, draft.label),
            style = LiveTvType.optionRow(),
            fontWeight = FontWeight.SemiBold,
            color = LiveTvColors.Paper,
        )
        Text(
            text = stringResource(
                R.string.livetv_tv_source_confirm_host,
                hostLabel ?: stringResource(R.string.livetv_tv_source_confirm_host_unknown),
            ),
            style = LiveTvType.dialogBody(),
        )
    }
}

@Composable
internal fun TvWizardManualDetailsStep(
    draft: SourceDraft,
    error: DetailsError?,
    onLabelChange: (String) -> Unit,
    onPlaylistUrlChange: (String) -> Unit,
    onEpgUrlChange: (String) -> Unit,
    onCheckPlaylist: () -> Unit,
    focusCheckOnEnter: Boolean = false,
) {
    val labelFocus = remember { FocusRequester() }
    val playlistFocus = remember { FocusRequester() }
    val epgFocus = remember { FocusRequester() }
    val checkFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val initialFocus = if (focusCheckOnEnter && error == null) checkFocus else labelFocus
    LaunchedEffect(Unit) {
        requestInitialFocus(initialFocus) { hasFocus }
    }

    val labelTitle = stringResource(R.string.livetv_tv_source_details_label)
    val playlistTitle = stringResource(R.string.livetv_tv_source_details_playlist_url)
    val epgTitle = stringResource(R.string.livetv_tv_source_details_epg_url)
    val checkText = stringResource(R.string.livetv_tv_source_details_check)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_tv_source_details_title),
            style = LiveTvType.dialogTitle(),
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
                value = draft.label,
                onValueChange = onLabelChange,
                hint = stringResource(R.string.livetv_tv_source_details_label_hint),
                fieldDescription = labelTitle,
                isError = error == DetailsError.EMPTY_LABEL,
                imeAction = ImeAction.Next,
                focusRequester = labelFocus,
                downFocus = playlistFocus,
                nextFocus = playlistFocus,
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
                text = playlistTitle.liveTvDisplayUppercase(),
                style = LiveTvType.groupHeader(),
                color = LiveTvColors.SecondaryText,
            )
            LiveTvTextField(
                value = draft.playlistUrl,
                onValueChange = onPlaylistUrlChange,
                hint = stringResource(R.string.livetv_tv_source_details_playlist_hint),
                fieldDescription = playlistTitle,
                isError = error == DetailsError.EMPTY_PLAYLIST,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
                focusRequester = playlistFocus,
                upFocus = labelFocus,
                downFocus = epgFocus,
                previousFocus = labelFocus,
                nextFocus = epgFocus,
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
                text = epgTitle.liveTvDisplayUppercase(),
                style = LiveTvType.groupHeader(),
                color = LiveTvColors.SecondaryText,
            )
            LiveTvTextField(
                value = draft.epgUrl,
                onValueChange = onEpgUrlChange,
                hint = stringResource(R.string.livetv_tv_source_details_epg_hint),
                fieldDescription = epgTitle,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
                onImeAction = { runCatching { checkFocus.requestFocus() } },
                focusRequester = epgFocus,
                upFocus = playlistFocus,
                downFocus = checkFocus,
                previousFocus = playlistFocus,
                nextFocus = checkFocus,
            )
        }

        if (draft.hasCleartextInput) {
            Text(
                text = stringResource(R.string.livetv_tv_source_details_cleartext_warning),
                style = LiveTvType.rowDetail(),
                color = LiveTvColors.WarningAmber,
            )
        }

        if (error != null) {
            val errorText = when (error) {
                DetailsError.EMPTY_LABEL -> stringResource(R.string.livetv_tv_source_details_error_label)
                DetailsError.EMPTY_PLAYLIST -> stringResource(R.string.livetv_tv_source_details_error_playlist)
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

        LiveTvHeroActionPill(
            label = checkText,
            onClick = onCheckPlaylist,
            variant = LiveTvPillVariant.Filled,
            heightOverride = 40.dp,
            horizontalPaddingOverride = 22.dp,
            labelStyle = LiveTvType.dialogButton(),
            focusRequester = checkFocus,
            modifier = Modifier
                .padding(top = 4.dp)
                .focusProperties {
                    up = epgFocus
                    previous = epgFocus
                }
                .semantics { contentDescription = checkText },
        )
    }
}

@Composable
internal fun TvWizardPreflightStep(
    step: WizardStep.Preflight,
    onTrustCertificate: (String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val primaryFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(step.checking, step.failure) {
        if (!step.checking && step.failure != null) {
            requestInitialFocus(primaryFocus) { hasFocus }
        }
    }

    val retryText = stringResource(R.string.livetv_tv_source_wizard_retry)
    val backText = stringResource(R.string.livetv_tv_source_wizard_back)
    val trustText = stringResource(R.string.livetv_tv_source_preflight_tls_trust)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (step.checking) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                LiveTvSpinner(size = 28.dp)
                Text(
                    text = stringResource(R.string.livetv_tv_source_preflight_checking),
                    style = LiveTvType.dialogTitle(),
                )
            }
            return@Column
        }

        val failure = step.failure ?: return@Column
        if (failure is PreflightResult.TlsWarning) {
            Text(
                text = stringResource(R.string.livetv_tv_source_preflight_tls_title),
                style = LiveTvType.dialogTitle(),
            )
            Text(
                text = stringResource(R.string.livetv_tv_source_preflight_tls_body),
                style = LiveTvType.dialogBody(),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LiveTvShapes.CellShape)
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.CellShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = failure.fingerprintSha256,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                    ),
                    color = LiveTvColors.Paper,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LiveTvDialogButton(
                    label = trustText,
                    onClick = { onTrustCertificate(failure.fingerprintSha256) },
                    style = LiveTvDialogActionStyle.Primary,
                    modifier = Modifier
                        .focusRequester(primaryFocus)
                        .semantics { contentDescription = trustText },
                )
                LiveTvDialogButton(
                    label = backText,
                    onClick = onBack,
                    style = LiveTvDialogActionStyle.Default,
                    modifier = Modifier.semantics { contentDescription = backText },
                )
            }
            return@Column
        }

        Text(
            text = stringResource(R.string.livetv_tv_source_preflight_failed_title),
            style = LiveTvType.dialogTitle(),
            color = LiveTvColors.StopText,
        )
        Text(
            text = preflightFailureMessage(failure),
            style = LiveTvType.dialogBody(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LiveTvDialogButton(
                label = retryText,
                onClick = onRetry,
                style = LiveTvDialogActionStyle.Primary,
                modifier = Modifier
                    .focusRequester(primaryFocus)
                    .semantics { contentDescription = retryText },
            )
            LiveTvDialogButton(
                label = backText,
                onClick = onBack,
                style = LiveTvDialogActionStyle.Default,
                modifier = Modifier.semantics { contentDescription = backText },
            )
        }
    }
}

@Composable
internal fun TvWizardGroupsStep(
    step: WizardStep.Groups,
    draft: SourceDraft,
    onToggleGroup: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onManualGroupsChange: (String) -> Unit,
    onContinue: () -> Unit,
    focusContinueOnEnter: Boolean = false,
) {
    val primaryFocus = remember { FocusRequester() }
    val continueFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val isManualGroupsInput = step.forcedByLimit && draft.availableGroups.isEmpty()
    val initialFocus = if (focusContinueOnEnter) continueFocus else primaryFocus
    LaunchedEffect(Unit) {
        requestInitialFocus(initialFocus) { hasFocus }
    }

    val selectAllText = stringResource(R.string.livetv_tv_source_groups_select_all)
    val clearText = stringResource(R.string.livetv_tv_source_groups_clear)
    val continueText = stringResource(R.string.livetv_tv_source_wizard_continue)
    val manualLabel = stringResource(R.string.livetv_tv_source_groups_manual_label)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_tv_source_groups_title),
            style = LiveTvType.dialogTitle(),
        )

        if (step.forcedByLimit && draft.availableGroups.isEmpty()) {
            Text(
                text = stringResource(
                    R.string.livetv_tv_source_groups_forced_limit,
                    M3uParser.MAX_CHANNELS,
                ),
                style = LiveTvType.dialogBody(),
            )
            step.totalBytesHint?.let { bytes ->
                val mb = (bytes / (1024L * 1024L)).coerceAtLeast(1L)
                Text(
                    text = stringResource(R.string.livetv_tv_source_groups_forced_bytes, mb),
                    style = LiveTvType.rowDetail(),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liveTvImeAwareFieldContext(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = manualLabel.liveTvDisplayUppercase(),
                    style = LiveTvType.groupHeader(),
                    color = LiveTvColors.SecondaryText,
                )
                LiveTvTextField(
                    value = draft.manualGroupsInput,
                    onValueChange = onManualGroupsChange,
                    hint = stringResource(R.string.livetv_tv_source_groups_manual_hint),
                    fieldDescription = manualLabel,
                    imeAction = ImeAction.Done,
                    onImeAction = { runCatching { continueFocus.requestFocus() } },
                    focusRequester = primaryFocus,
                    downFocus = continueFocus,
                    nextFocus = continueFocus,
                )
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiveTvHeroActionPill(
                    label = selectAllText,
                    onClick = onSelectAll,
                    variant = LiveTvPillVariant.Hollow,
                    heightOverride = 34.dp,
                    horizontalPaddingOverride = 16.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier
                        .focusRequester(primaryFocus)
                        .semantics { contentDescription = selectAllText },
                )
                LiveTvHeroActionPill(
                    label = clearText,
                    onClick = onClearAll,
                    variant = LiveTvPillVariant.Hollow,
                    heightOverride = 34.dp,
                    horizontalPaddingOverride = 16.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.semantics { contentDescription = clearText },
                )
            }

            Text(
                text = pluralStringResource(
                    R.plurals.livetv_tv_source_groups_selected_count,
                    draft.availableGroups.size,
                    draft.selectedGroups.size,
                    draft.availableGroups.size,
                ),
                style = LiveTvType.time(),
                color = LiveTvColors.SecondaryText,
            )

            Column(verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing)) {
                draft.availableGroups.forEach { group ->
                    val selected = group.title in draft.selectedGroups
                    val adultBadgeText = stringResource(R.string.livetv_tv_source_groups_adult_badge)
                    val prefix = if (selected) "[x] " else "[ ] "
                    val adultSuffix = if (group.isAdult) " ($adultBadgeText)" else ""
                    val itemLabel = "$prefix${group.title}$adultSuffix"
                    WizardGroupRow(
                        title = group.title,
                        selected = selected,
                        isAdult = group.isAdult,
                        adultBadgeText = adultBadgeText,
                        itemDescription = itemLabel,
                        onClick = { onToggleGroup(group.title) },
                    )
                }
            }
        }

        if (step.error != null) {
            val errorText = when (step.error) {
                GroupsError.NONE_SELECTED -> stringResource(R.string.livetv_tv_source_groups_error_none)
                GroupsError.OVER_CAP -> stringResource(R.string.livetv_tv_source_groups_error_over_cap)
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

        LiveTvHeroActionPill(
            label = continueText,
            onClick = onContinue,
            variant = LiveTvPillVariant.Filled,
            heightOverride = 40.dp,
            horizontalPaddingOverride = 22.dp,
            labelStyle = LiveTvType.dialogButton(),
            focusRequester = continueFocus,
            modifier = Modifier
                .padding(top = 4.dp)
                .then(
                    if (isManualGroupsInput) {
                        Modifier.focusProperties {
                            up = primaryFocus
                            previous = primaryFocus
                        }
                    } else {
                        Modifier
                    },
                )
                .semantics { contentDescription = continueText },
        )
    }
}

@Composable
private fun WizardGroupRow(
    title: String,
    selected: Boolean,
    isAdult: Boolean,
    adultBadgeText: String,
    itemDescription: String,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else LiveTvColors.Paper

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(
            containerColor = if (selected) LiveTvColors.SelectedRest else LiveTvColors.RowRest,
        ),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvDimens.RowHeight)
            .semantics { contentDescription = itemDescription },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (selected) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = title,
                style = LiveTvType.settingsRow(),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isAdult) {
                Box(
                    modifier = Modifier
                        .clip(LiveTvShapes.PillShape)
                        .background(if (isFocused) Color.Black.copy(alpha = 0.12f) else LiveTvColors.StopRest)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = adultBadgeText,
                        style = LiveTvType.time().copy(fontSize = 11.sp),
                        color = if (isFocused) LiveTvColors.DarkInk else LiveTvColors.StopText,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TvWizardAdultPinStep(
    draft: SourceDraft,
    error: PinError?,
    onToggleHideAdult: (Boolean) -> Unit,
    onPinChange: (String) -> Unit,
    onPinConfirmChange: (String) -> Unit,
    onImport: () -> Unit,
    focusImportOnEnter: Boolean = false,
) {
    val toggleFocus = remember { FocusRequester() }
    val pinFocus = remember { FocusRequester() }
    val confirmPinFocus = remember { FocusRequester() }
    val importFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val initialFocus = if (focusImportOnEnter && error == null) importFocus else toggleFocus
    LaunchedEffect(Unit) {
        requestInitialFocus(initialFocus) { hasFocus }
    }

    val toggleLabel = stringResource(R.string.livetv_tv_source_adult_toggle)
    val toggleOn = stringResource(R.string.livetv_tv_source_adult_toggle_value_on)
    val toggleOff = stringResource(R.string.livetv_tv_source_adult_toggle_value_off)
    val toggleState = if (draft.hideAdultGroups) toggleOn else toggleOff
    val toggleFullText = "$toggleLabel: $toggleState"
    val pinLabel = stringResource(R.string.livetv_tv_source_adult_pin_label)
    val confirmLabel = stringResource(R.string.livetv_tv_source_adult_pin_confirm_label)
    val importText = stringResource(R.string.livetv_tv_source_adult_import)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_tv_source_adult_title),
            style = LiveTvType.dialogTitle(),
        )

        LiveTvSettingsToggleRow(
            label = toggleLabel,
            checked = draft.hideAdultGroups,
            onCheckedChange = onToggleHideAdult,
            onText = toggleOn,
            offText = toggleOff,
            focusRequester = toggleFocus,
            maxWidth = 880.dp,
            modifier = Modifier.semantics { contentDescription = toggleFullText },
        )

        if (draft.hideAdultGroups) {
            TvSecureScreenEffect()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liveTvImeAwareFieldContext(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = pinLabel.liveTvDisplayUppercase(),
                    style = LiveTvType.groupHeader(),
                    color = LiveTvColors.SecondaryText,
                )
                LiveTvTextField(
                    value = draft.adultPin,
                    onValueChange = onPinChange,
                    hint = stringResource(R.string.livetv_tv_source_adult_pin_hint),
                    fieldDescription = pinLabel,
                    isError = error != null,
                    maskInput = true,
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Next,
                    focusRequester = pinFocus,
                    upFocus = toggleFocus,
                    downFocus = confirmPinFocus,
                    previousFocus = toggleFocus,
                    nextFocus = confirmPinFocus,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liveTvImeAwareFieldContext(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = confirmLabel.liveTvDisplayUppercase(),
                    style = LiveTvType.groupHeader(),
                    color = LiveTvColors.SecondaryText,
                )
                LiveTvTextField(
                    value = draft.adultPinConfirm,
                    onValueChange = onPinConfirmChange,
                    hint = stringResource(R.string.livetv_tv_source_adult_pin_hint),
                    fieldDescription = confirmLabel,
                    isError = error == PinError.MISMATCH,
                    maskInput = true,
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                    onImeAction = { runCatching { importFocus.requestFocus() } },
                    focusRequester = confirmPinFocus,
                    upFocus = pinFocus,
                    downFocus = importFocus,
                    previousFocus = pinFocus,
                    nextFocus = importFocus,
                )
            }
        }

        if (error != null) {
            val errorText = when (error) {
                PinError.INVALID_FORMAT -> stringResource(R.string.livetv_tv_source_adult_error_format)
                PinError.MISMATCH -> stringResource(R.string.livetv_tv_source_adult_error_mismatch)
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

        LiveTvHeroActionPill(
            label = importText,
            onClick = onImport,
            variant = LiveTvPillVariant.Filled,
            heightOverride = 40.dp,
            horizontalPaddingOverride = 22.dp,
            labelStyle = LiveTvType.dialogButton(),
            focusRequester = importFocus,
            modifier = Modifier
                .padding(top = 4.dp)
                .focusProperties {
                    up = if (draft.hideAdultGroups) confirmPinFocus else toggleFocus
                }
                .semantics { contentDescription = importText },
        )
    }
}

@Composable
internal fun TvWizardImportingStep(step: WizardStep.Importing) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LiveTvSpinner(size = 28.dp)
            Text(
                text = stringResource(R.string.livetv_tv_source_importing_title),
                style = LiveTvType.dialogTitle(),
            )
        }
        Text(
            text = stringResource(R.string.livetv_tv_source_importing_count, step.importedCount),
            style = LiveTvType.time().copy(fontSize = 15.sp),
            color = LiveTvColors.SecondaryText,
        )
    }
}

@Composable
internal fun TvWizardImportFailedStep(
    step: WizardStep.ImportFailed,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val retryFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        requestInitialFocus(retryFocus) { hasFocus }
    }
    val retryText = stringResource(R.string.livetv_tv_source_wizard_retry)
    val backText = stringResource(R.string.livetv_tv_source_wizard_back)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_tv_source_import_failed_title),
            style = LiveTvType.dialogTitle(),
            color = LiveTvColors.StopText,
        )
        Text(
            text = RedactingUrlFormatter.redactText(step.reason),
            style = LiveTvType.dialogBody(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LiveTvDialogButton(
                label = retryText,
                onClick = onRetry,
                style = LiveTvDialogActionStyle.Primary,
                modifier = Modifier
                    .focusRequester(retryFocus)
                    .semantics { contentDescription = retryText },
            )
            LiveTvDialogButton(
                label = backText,
                onClick = onBack,
                style = LiveTvDialogActionStyle.Default,
                modifier = Modifier.semantics { contentDescription = backText },
            )
        }
    }
}

@Composable
internal fun TvWizardDoneStep(
    step: WizardStep.Done,
    onFinish: () -> Unit,
) {
    val doneFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        requestInitialFocus(doneFocus) { hasFocus }
    }
    val doneText = stringResource(R.string.livetv_tv_source_wizard_done)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { hasFocus = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = LiveTvColors.SuccessGreen,
                modifier = Modifier.size(26.dp),
            )
            Text(
                text = stringResource(R.string.livetv_tv_source_done_title),
                style = LiveTvType.dialogTitle(),
            )
        }
        Text(
            text = stringResource(
                R.string.livetv_tv_source_done_summary,
                step.label,
                step.channelCount,
                step.groupCount,
            ),
            style = LiveTvType.dialogBody(),
        )
        if (step.epgMatched > 0) {
            Text(
                text = stringResource(R.string.livetv_tv_source_done_epg_matched, step.epgMatched),
                style = LiveTvType.rowDetail(),
                color = LiveTvColors.SecondaryText,
            )
        }
        if (!step.epgWarning.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.livetv_tv_source_done_epg_warning, step.epgWarning),
                style = LiveTvType.rowDetail(),
                color = LiveTvColors.StopText,
            )
        }
        LiveTvDialogButton(
            label = doneText,
            onClick = onFinish,
            style = LiveTvDialogActionStyle.Primary,
            modifier = Modifier
                .padding(top = 4.dp)
                .focusRequester(doneFocus)
                .semantics { contentDescription = doneText },
        )
    }
}

@Composable
private fun gatewayStatusLabel(availability: LiveTvAvailability): String = when (availability) {
    is LiveTvAvailability.Enabled -> stringResource(R.string.livetv_tv_source_choice_gateway_connected)
    LiveTvAvailability.NotEnabled -> stringResource(R.string.livetv_tv_source_choice_gateway_not_enabled)
    LiveTvAvailability.NoGateway -> stringResource(R.string.livetv_tv_source_choice_gateway_not_found)
    LiveTvAvailability.Unknown -> stringResource(R.string.livetv_tv_source_choice_gateway_unknown)
}

@Composable
private fun preflightFailureMessage(failure: PreflightResult): String = when (failure) {
    is PreflightResult.Unreachable -> when (failure.reason) {
        UnreachableKind.DNS -> stringResource(R.string.livetv_tv_source_preflight_dns)
        UnreachableKind.CONNECT -> stringResource(R.string.livetv_tv_source_preflight_connect)
        UnreachableKind.TIMEOUT -> stringResource(R.string.livetv_tv_source_preflight_timeout)
    }

    is PreflightResult.AuthRejected ->
        stringResource(R.string.livetv_tv_source_preflight_auth, failure.status)

    PreflightResult.MalformedOrEmpty ->
        stringResource(R.string.livetv_tv_source_preflight_malformed)

    is PreflightResult.DowngradeBlocked ->
        stringResource(
            R.string.livetv_tv_source_preflight_downgrade,
            RedactingUrlFormatter.formatUrl(failure.fromUrl),
            RedactingUrlFormatter.formatUrl(failure.toUrl),
        )

    is PreflightResult.UnsupportedScheme ->
        stringResource(
            R.string.livetv_tv_source_preflight_scheme,
            RedactingUrlFormatter.formatUrl(failure.url),
        )

    is PreflightResult.Ok,
    is PreflightResult.TooLarge,
    is PreflightResult.TlsWarning,
    -> ""
}

private suspend fun requestInitialFocus(
    focusRequester: FocusRequester,
    isFocused: () -> Boolean,
) {
    requestFocusWhenAttached(stopWhen = isFocused) { focusRequester }
}

private fun formatCountdown(seconds: Long): String {
    val mins = seconds / 60L
    val secs = seconds % 60L
    return "%d:%02d".format(mins, secs)
}

private fun safeHostFromUrl(url: String?): String? {
    if (url.isNullOrBlank()) return null
    return runCatching { URI(url.trim()).host?.takeIf { it.isNotBlank() } }.getOrNull()
}

private fun resolveLanAddress(): InetAddress {
    val fallback = InetAddress.getLoopbackAddress()
    return runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return fallback
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val addr = addresses.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    return addr
                }
            }
        }
        fallback
    }.getOrDefault(fallback)
}
