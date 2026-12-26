// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.transfer

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvPhoneTheme
import app.grainwave.livetv.phone.ui.LiveTvSection
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.LiveTvSectionHeader
import app.grainwave.livetv.phone.ui.LiveTvSwitchRow
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.transfer.ApplySummary
import app.grainwave.livetv.transfer.ConfigTransferRepository
import app.grainwave.livetv.transfer.ConfigTransferResult
import app.grainwave.livetv.transfer.ConfigTransferValidator
import app.grainwave.livetv.transfer.ExportOptions
import app.grainwave.livetv.transfer.ExportOutcome
import app.grainwave.livetv.transfer.ExportResult
import app.grainwave.livetv.transfer.ImportPreview
import app.grainwave.livetv.transfer.ImportPreviewOutcome
import app.grainwave.livetv.transfer.ImportSelection
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val TTL_OPTIONS_SECONDS = listOf(900, 3600, 86_400)
private val MAX_USES_OPTIONS = listOf(1, 2, 3, 5)
private const val MAX_CODE_INPUT_CHARS = 32
private const val APPLY_IMPORT_ERROR_MESSAGE = "Could not apply setup on this device. Try again."

/**
 * Full-screen dialog for exporting this device's server URL, Live TV preferences, and optional
 * Direct Playlist (M3U) sources as an encrypted split setup code + QR code.
 */
@Composable
fun PhoneExportSetupCodeDialog(
    repository: ConfigTransferRepository,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var includeSiloServer by rememberSaveable { mutableStateOf(true) }
    var includeLiveTvPrefs by rememberSaveable { mutableStateOf(true) }
    var includeM3uSources by rememberSaveable { mutableStateOf(false) }
    var ttlSeconds by rememberSaveable { mutableIntStateOf(3600) }
    var maxRedemptions by rememberSaveable { mutableIntStateOf(1) }

    var isGenerating by remember { mutableStateOf(false) }
    var exportError by remember { mutableStateOf<String?>(null) }
    var exportResult by remember { mutableStateOf<ExportResult?>(null) }
    var copied by remember { mutableStateOf(false) }

    var isRevoking by remember { mutableStateOf(false) }
    var isRevoked by remember { mutableStateOf(false) }
    var revokeError by remember { mutableStateOf<String?>(null) }

    val busy = isGenerating || isRevoking

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        LiveTvPhoneTheme {
            TransferDialogScaffold(
                title = stringResource(R.string.livetv_transfer_export_title),
                onBackClick = if (!busy) onDismiss else null,
            ) {
                val result = exportResult
                if (result == null) {
                    ExportConfigureContent(
                        includeSiloServer = includeSiloServer,
                        includeLiveTvPrefs = includeLiveTvPrefs,
                        includeM3uSources = includeM3uSources,
                        ttlSeconds = ttlSeconds,
                        maxRedemptions = maxRedemptions,
                        isGenerating = isGenerating,
                        errorMessage = exportError,
                        onToggleServer = {
                            includeSiloServer = it
                            exportError = null
                        },
                        onTogglePrefs = {
                            includeLiveTvPrefs = it
                            exportError = null
                        },
                        onToggleM3u = { checked ->
                            includeM3uSources = checked
                            if (checked && maxRedemptions > ExportOptions.MAX_REDEMPTIONS_WITH_M3U) {
                                maxRedemptions = ExportOptions.MAX_REDEMPTIONS_WITH_M3U
                            }
                            exportError = null
                        },
                        onSelectTtl = { ttlSeconds = it },
                        onSelectMaxUses = { uses ->
                            maxRedemptions = if (includeM3uSources) {
                                minOf(uses, ExportOptions.MAX_REDEMPTIONS_WITH_M3U)
                            } else {
                                uses
                            }
                        },
                        onGenerate = {
                            if (isGenerating) return@ExportConfigureContent
                            if (!includeSiloServer && !includeLiveTvPrefs && !includeM3uSources) {
                                exportError = resources.getString(R.string.livetv_transfer_error_nothing_selected)
                                return@ExportConfigureContent
                            }
                            scope.launch {
                                isGenerating = true
                                exportError = null
                                copied = false
                                isRevoked = false
                                revokeError = null
                                val options = ExportOptions(
                                    includeSiloServer = includeSiloServer,
                                    includeLiveTvPrefs = includeLiveTvPrefs,
                                    includeM3uSources = includeM3uSources,
                                    ttlSeconds = ttlSeconds,
                                    maxRedemptions = maxRedemptions,
                                )
                                when (val outcome = repository.exportConfig(options)) {
                                    is ExportOutcome.Success -> exportResult = outcome.result
                                    else -> exportError = exportErrorMessage(context, outcome)
                                }
                                isGenerating = false
                            }
                        },
                    )
                } else {
                    ExportResultContent(
                        result = result,
                        copied = copied,
                        isRevoking = isRevoking,
                        isRevoked = isRevoked,
                        revokeError = revokeError,
                        onCopyCode = {
                            val systemClipboard = context.getSystemService(ClipboardManager::class.java)
                            if (systemClipboard != null) {
                                val clip = ClipData.newPlainText(
                                    resources.getString(R.string.livetv_transfer_import_code_label),
                                    result.formattedCode,
                                )
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    clip.description.extras = (clip.description.extras ?: PersistableBundle()).apply {
                                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                    }
                                }
                                systemClipboard.setPrimaryClip(clip)
                            } else {
                                clipboard.setText(AnnotatedString(result.formattedCode))
                            }
                            copied = true
                        },
                        onRevoke = {
                            if (isRevoking || isRevoked) return@ExportResultContent
                            scope.launch {
                                isRevoking = true
                                revokeError = null
                                when (repository.deleteExport(result.lookupId, result.deleteToken)) {
                                    is ConfigTransferResult.Success,
                                    ConfigTransferResult.NotFound,
                                    -> isRevoked = true

                                    is ConfigTransferResult.RateLimited ->
                                        revokeError = resources.getString(R.string.livetv_transfer_error_rate_limited)

                                    is ConfigTransferResult.NetworkError ->
                                        revokeError = resources.getString(R.string.livetv_transfer_error_network)

                                    else ->
                                        revokeError = resources.getString(R.string.livetv_transfer_error_revoke_failed)
                                }
                                isRevoking = false
                            }
                        },
                        onDone = onDismiss,
                    )
                }
            }
        }
    }
}

private sealed interface ImportStep {
    data object EnterCode : ImportStep
    data class Preview(val preview: ImportPreview) : ImportStep
    data class Applied(val summary: ApplySummary) : ImportStep
}

/**
 * Full-screen dialog for redeeming a split setup code, inspecting its decrypted contents (showing
 * the raw server origin above displayName and any security warnings), and applying an additive
 * merge onto this device.
 */
@Composable
fun PhoneImportSetupCodeDialog(
    repository: ConfigTransferRepository,
    onApplied: (ApplySummary) -> Unit,
    onDismiss: () -> Unit,
    persistServerInRegistry: Boolean = true,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf<ImportStep>(ImportStep.EnterCode) }
    var codeInput by rememberSaveable { mutableStateOf("") }
    var isLookingUp by remember { mutableStateOf(false) }
    var lookupError by remember { mutableStateOf<String?>(null) }

    var applySiloServer by remember { mutableStateOf(true) }
    var applyLiveTvPrefs by remember { mutableStateOf(true) }
    var selectedSourceIndices by remember { mutableStateOf(emptySet<Int>()) }
    var lawfulSourceAcknowledged by remember { mutableStateOf(false) }
    var applyError by remember { mutableStateOf<String?>(null) }
    var isApplying by remember { mutableStateOf(false) }

    val busy = isLookingUp || isApplying

    val handleBack: (() -> Unit)? = when {
        busy -> null
        step is ImportStep.Preview -> {
            {
                step = ImportStep.EnterCode
                lookupError = null
                applyError = null
            }
        }
        else -> onDismiss
    }

    val title = when (step) {
        ImportStep.EnterCode -> stringResource(R.string.livetv_transfer_import_title)
        is ImportStep.Preview -> stringResource(R.string.livetv_transfer_preview_title)
        is ImportStep.Applied -> stringResource(R.string.livetv_transfer_applied_title)
    }

    Dialog(
        onDismissRequest = { handleBack?.invoke() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        LiveTvPhoneTheme {
            TransferDialogScaffold(
                title = title,
                onBackClick = handleBack,
            ) {
                when (val currentStep = step) {
                    ImportStep.EnterCode -> ImportEnterCodeContent(
                        codeInput = codeInput,
                        isLookingUp = isLookingUp,
                        errorMessage = lookupError,
                        onCodeChange = { raw ->
                            codeInput = raw
                                .replace("\n", "")
                                .replace("\r", "")
                                .uppercase(Locale.ROOT)
                                .take(MAX_CODE_INPUT_CHARS)
                            lookupError = null
                        },
                        onLookup = {
                            if (isLookingUp) return@ImportEnterCodeContent
                            scope.launch {
                                isLookingUp = true
                                lookupError = null
                                when (val outcome = repository.previewImport(codeInput)) {
                                    is ImportPreviewOutcome.Success -> {
                                        val preview = outcome.preview
                                        applySiloServer = preview.payload.siloServer != null
                                        applyLiveTvPrefs = preview.payload.liveTvPrefs != null
                                        selectedSourceIndices = preview.payload.m3uSources.indices
                                            .filterTo(mutableSetOf()) { index ->
                                                val normalized = ConfigTransferValidator.normalizeUrl(
                                                    preview.payload.m3uSources[index].playlistUrl,
                                                )
                                                normalized !in preview.duplicateSourceUrls
                                            }
                                        lawfulSourceAcknowledged = false
                                        applyError = null
                                        step = ImportStep.Preview(preview)
                                    }
                                    else -> lookupError = importErrorMessage(context, outcome)
                                }
                                isLookingUp = false
                            }
                        },
                    )

                    is ImportStep.Preview -> ImportPreviewContent(
                        preview = currentStep.preview,
                        applySiloServer = applySiloServer,
                        applyLiveTvPrefs = applyLiveTvPrefs,
                        selectedSourceIndices = selectedSourceIndices,
                        lawfulSourceAcknowledged = lawfulSourceAcknowledged,
                        isApplying = isApplying,
                        errorMessage = applyError,
                        onToggleServer = {
                            applySiloServer = it
                            applyError = null
                        },
                        onTogglePrefs = {
                            applyLiveTvPrefs = it
                            applyError = null
                        },
                        onToggleSource = { index ->
                            selectedSourceIndices = if (index in selectedSourceIndices) {
                                selectedSourceIndices - index
                            } else {
                                selectedSourceIndices + index
                            }
                            if (selectedSourceIndices.isEmpty()) {
                                lawfulSourceAcknowledged = false
                            }
                            applyError = null
                        },
                        onToggleLawfulAck = {
                            lawfulSourceAcknowledged = it
                            applyError = null
                        },
                        onApply = {
                            if (isApplying) return@ImportPreviewContent
                            scope.launch {
                                isApplying = true
                                applyError = null
                                try {
                                    val summary = repository.applyImport(
                                        preview = currentStep.preview,
                                        selection = ImportSelection(
                                            applySiloServer = applySiloServer,
                                            applyLiveTvPrefs = applyLiveTvPrefs,
                                            selectedSourceIndices = selectedSourceIndices,
                                            allowWeakeningAdultFilter = false,
                                            persistServerInRegistry = persistServerInRegistry,
                                        ),
                                    )
                                    isApplying = false
                                    if (summary.liveTvWithheld && summary.appliedServerUrl == null) {
                                        // Blocked since the preview, which must not stay on screen.
                                        lookupError = resources.getString(R.string.livetv_phone_profile_blocked)
                                        step = ImportStep.EnterCode
                                    } else {
                                        step = ImportStep.Applied(summary)
                                        onApplied(summary)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    applyError = APPLY_IMPORT_ERROR_MESSAGE
                                } finally {
                                    isApplying = false
                                }
                            }
                        },
                        onUseDifferentCode = {
                            step = ImportStep.EnterCode
                            lookupError = null
                            applyError = null
                        },
                    )

                    is ImportStep.Applied -> ImportAppliedContent(
                        summary = currentStep.summary,
                        onDone = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferDialogScaffold(
    title: String,
    onBackClick: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(LiveTvPhoneColors.SettingsBackground),
        topBar = {
            LiveTvTopBar(
                title = title,
                onBackClick = onBackClick,
                backDescription = stringResource(R.string.livetv_transfer_back),
                containerColor = LiveTvPhoneColors.SettingsBackground,
                centerTitle = true,
            )
        },
        containerColor = LiveTvPhoneColors.SettingsBackground,
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
        ),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(
                    PaddingValues(
                        start = LiveTvPhoneDimens.PageGutter,
                        end = LiveTvPhoneDimens.PageGutter,
                        top = LiveTvPhoneDimens.PageTopPadding,
                        bottom = LiveTvPhoneDimens.PageBottomSpacer,
                    ),
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = LiveTvPhoneDimens.FormMaxWidth)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.SectionGap),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun ExportConfigureContent(
    includeSiloServer: Boolean,
    includeLiveTvPrefs: Boolean,
    includeM3uSources: Boolean,
    ttlSeconds: Int,
    maxRedemptions: Int,
    isGenerating: Boolean,
    errorMessage: String?,
    onToggleServer: (Boolean) -> Unit,
    onTogglePrefs: (Boolean) -> Unit,
    onToggleM3u: (Boolean) -> Unit,
    onSelectTtl: (Int) -> Unit,
    onSelectMaxUses: (Int) -> Unit,
    onGenerate: () -> Unit,
) {
    Text(
        text = stringResource(R.string.livetv_transfer_export_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    LiveTvSection(title = stringResource(R.string.livetv_transfer_export_include_header)) {
        LiveTvSwitchRow(
            label = stringResource(R.string.livetv_transfer_export_include_server),
            description = stringResource(R.string.livetv_transfer_export_include_server_desc),
            checked = includeSiloServer,
            enabled = !isGenerating,
            onCheckedChange = onToggleServer,
        )
        LiveTvSwitchRow(
            label = stringResource(R.string.livetv_transfer_export_include_prefs),
            description = stringResource(R.string.livetv_transfer_export_include_prefs_desc),
            checked = includeLiveTvPrefs,
            enabled = !isGenerating,
            onCheckedChange = onTogglePrefs,
        )
        LiveTvSwitchRow(
            label = stringResource(R.string.livetv_transfer_export_include_m3u),
            description = stringResource(R.string.livetv_transfer_export_include_m3u_desc),
            checked = includeM3uSources,
            enabled = !isGenerating,
            onCheckedChange = onToggleM3u,
        )
    }

    if (includeM3uSources) {
        TransferNoticeBanner(
            text = stringResource(R.string.livetv_transfer_export_m3u_warning),
            isWarning = true,
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LiveTvSectionHeader(title = stringResource(R.string.livetv_transfer_export_ttl_header))
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TTL_OPTIONS_SECONDS.forEach { seconds ->
                TransferChoiceChip(
                    label = stringResource(ttlLabelRes(seconds)),
                    selected = ttlSeconds == seconds,
                    enabled = !isGenerating,
                    onClick = { onSelectTtl(seconds) },
                )
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LiveTvSectionHeader(title = stringResource(R.string.livetv_transfer_export_uses_header))
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MAX_USES_OPTIONS.forEach { count ->
                val allowed = !includeM3uSources || count <= ExportOptions.MAX_REDEMPTIONS_WITH_M3U
                TransferChoiceChip(
                    label = count.toString(),
                    selected = maxRedemptions == count,
                    enabled = !isGenerating && allowed,
                    onClick = { onSelectMaxUses(count) },
                )
            }
        }
        if (includeM3uSources) {
            Text(
                text = stringResource(R.string.livetv_transfer_export_uses_m3u_cap),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }

    if (!errorMessage.isNullOrBlank()) {
        LiveTvErrorText(text = errorMessage)
    }

    val hasAnySelection = includeSiloServer || includeLiveTvPrefs || includeM3uSources
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LiveTvActionButton(
            text = stringResource(R.string.livetv_transfer_export_generate),
            onClick = onGenerate,
            kind = LiveTvButtonKind.Primary,
            isLoading = isGenerating,
            enabled = hasAnySelection && !isGenerating,
        )
        if (isGenerating) {
            Text(
                text = stringResource(R.string.livetv_transfer_export_generating),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ExportResultContent(
    result: ExportResult,
    copied: Boolean,
    isRevoking: Boolean,
    isRevoked: Boolean,
    revokeError: String?,
    onCopyCode: () -> Unit,
    onRevoke: () -> Unit,
    onDone: () -> Unit,
) {
    val expiryFormatted = remember(result.expiresAtEpochSeconds) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(result.expiresAtEpochSeconds * 1000L))
    }

    Text(
        text = stringResource(R.string.livetv_transfer_export_code_hint),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SelectionContainer {
                Text(
                    text = result.formattedCode,
                    color = LiveTvPhoneColors.OnSurface,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 23.sp,
                    lineHeight = 30.sp,
                    letterSpacing = 1.2.sp,
                    textAlign = TextAlign.Center,
                )
            }

            LiveTvActionButton(
                text = stringResource(if (copied) R.string.livetv_transfer_copied else R.string.livetv_transfer_copy_code),
                onClick = onCopyCode,
                kind = LiveTvButtonKind.Glass,
                compact = true,
                fullWidth = false,
                icon = if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                enabled = !isRevoked,
            )

            TransferQrCode(
                content = result.formattedCode,
                contentDescription = stringResource(R.string.livetv_transfer_qr_cd, result.formattedCode),
                size = 200.dp,
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_transfer_export_uses_summary,
                        result.maxRedemptions,
                        result.maxRedemptions,
                        expiryFormatted,
                    ),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                    textAlign = TextAlign.Center,
                )
                if (result.includedSourceCount > 0) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.livetv_transfer_export_included_sources,
                            result.includedSourceCount,
                            result.includedSourceCount,
                        ),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    if (result.skippedLocalFileCount > 0) {
        TransferNoticeBanner(
            text = pluralStringResource(
                R.plurals.livetv_transfer_export_skipped_local,
                result.skippedLocalFileCount,
                result.skippedLocalFileCount,
            ),
            isWarning = true,
        )
    }

    if (isRevoked) {
        TransferNoticeBanner(
            text = stringResource(R.string.livetv_transfer_export_revoked),
            isWarning = false,
        )
    }

    if (!revokeError.isNullOrBlank()) {
        LiveTvErrorText(text = revokeError)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!isRevoked) {
            LiveTvActionButton(
                text = stringResource(
                    if (isRevoking) R.string.livetv_transfer_export_revoking else R.string.livetv_transfer_export_revoke,
                ),
                onClick = onRevoke,
                kind = LiveTvButtonKind.Destructive,
                isLoading = isRevoking,
                enabled = !isRevoking,
                icon = Icons.Outlined.DeleteOutline,
            )
        }
        LiveTvActionButton(
            text = stringResource(R.string.livetv_transfer_done),
            onClick = onDone,
            kind = LiveTvButtonKind.Primary,
            enabled = !isRevoking,
        )
    }
}

@Composable
private fun ImportEnterCodeContent(
    codeInput: String,
    isLookingUp: Boolean,
    errorMessage: String?,
    onCodeChange: (String) -> Unit,
    onLookup: () -> Unit,
) {
    Text(
        text = stringResource(R.string.livetv_transfer_import_step1_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LiveTvSectionHeader(title = stringResource(R.string.livetv_transfer_import_code_label))
        LiveTvTextField(
            value = codeInput,
            onValueChange = onCodeChange,
            placeholder = stringResource(R.string.livetv_transfer_import_code_hint),
            icon = Icons.Outlined.Key,
            keyboardType = KeyboardType.Ascii,
            capitalization = KeyboardCapitalization.Characters,
            imeAction = ImeAction.Done,
            showsClearButton = true,
            isError = !errorMessage.isNullOrBlank(),
            enabled = !isLookingUp,
        )
        Text(
            text = stringResource(R.string.livetv_transfer_import_code_help),
            style = LiveTvPhoneText.RowDescription,
            color = LiveTvPhoneColors.SecondaryText,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }

    if (!errorMessage.isNullOrBlank()) {
        LiveTvErrorText(text = errorMessage)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LiveTvActionButton(
            text = stringResource(R.string.livetv_transfer_import_lookup),
            onClick = onLookup,
            kind = LiveTvButtonKind.Primary,
            isLoading = isLookingUp,
            enabled = codeInput.isNotBlank() && !isLookingUp,
        )
        if (isLookingUp) {
            Text(
                text = stringResource(R.string.livetv_transfer_import_looking_up),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ImportPreviewContent(
    preview: ImportPreview,
    applySiloServer: Boolean,
    applyLiveTvPrefs: Boolean,
    selectedSourceIndices: Set<Int>,
    lawfulSourceAcknowledged: Boolean,
    isApplying: Boolean,
    errorMessage: String?,
    onToggleServer: (Boolean) -> Unit,
    onTogglePrefs: (Boolean) -> Unit,
    onToggleSource: (Int) -> Unit,
    onToggleLawfulAck: (Boolean) -> Unit,
    onApply: () -> Unit,
    onUseDifferentCode: () -> Unit,
) {
    val payload = preview.payload
    val hasContent = payload.siloServer != null ||
        payload.liveTvPrefs != null ||
        payload.m3uSources.isNotEmpty() ||
        preview.hiddenCount > 0

    Text(
        text = stringResource(R.string.livetv_transfer_preview_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    if (preview.warnings.isNotEmpty()) {
        TransferWarningsCard(warnings = preview.warnings)
    }

    if (!hasContent) {
        TransferNoticeBanner(
            text = stringResource(R.string.livetv_transfer_preview_nothing_in_code),
            isWarning = false,
        )
        LiveTvActionButton(
            text = stringResource(R.string.livetv_transfer_preview_use_another_code),
            onClick = onUseDifferentCode,
            kind = LiveTvButtonKind.Primary,
        )
        return
    }

    payload.siloServer?.let { server ->
        val rawOrigin = preview.rawServerOrigin ?: ConfigTransferValidator.extractDisplayOrigin(server.serverUrl)
        LiveTvSection(title = stringResource(R.string.livetv_transfer_preview_server_section)) {
            TransferCheckRow(
                checked = applySiloServer,
                enabled = !isApplying,
                showDivider = false,
                onCheckedChange = onToggleServer,
            ) {
                Text(
                    text = stringResource(R.string.livetv_transfer_preview_server_origin_label),
                    style = LiveTvPhoneText.Caption,
                    color = LiveTvPhoneColors.SecondaryText,
                )
                // Raw scheme://host[:port] is always displayed prominently above displayName.
                Text(
                    text = rawOrigin,
                    style = LiveTvPhoneText.Headline.copy(fontFamily = FontFamily.Monospace),
                    color = LiveTvPhoneColors.OnSurface,
                )
                server.displayName?.takeIf { it.isNotBlank() }?.let { displayName ->
                    Text(
                        text = stringResource(R.string.livetv_transfer_preview_server_name, displayName),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                }
                preview.existingActiveServerUrl?.takeIf { it.isNotBlank() }?.let { existingUrl ->
                    Text(
                        text = stringResource(
                            R.string.livetv_transfer_preview_server_existing,
                            ConfigTransferValidator.extractDisplayOrigin(existingUrl),
                        ),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                }
            }
        }
    }

    payload.liveTvPrefs?.let { prefs ->
        val modeLabel = stringResource(
            if (prefs.activeSourceMode == ConfigTransferRepository.ACTIVE_SOURCE_MODE_GATEWAY) {
                R.string.livetv_transfer_preview_prefs_mode_gateway
            } else {
                R.string.livetv_transfer_preview_prefs_mode_local
            },
        )
        val bufferLabel = stringResource(bufferPresetLabelRes(LiveStartBufferPreset.fromWire(prefs.startBufferPreset)))
        val onLabel = stringResource(R.string.livetv_transfer_bool_on)
        val offLabel = stringResource(R.string.livetv_transfer_bool_off)

        LiveTvSection(title = stringResource(R.string.livetv_transfer_preview_prefs_section)) {
            TransferCheckRow(
                checked = applyLiveTvPrefs,
                enabled = !isApplying,
                showDivider = false,
                onCheckedChange = onTogglePrefs,
            ) {
                Text(
                    text = modeLabel,
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
                prefs.manualOverrideUrl?.takeIf { it.isNotBlank() }?.let { manualUrl ->
                    Text(
                        text = stringResource(
                            R.string.livetv_transfer_preview_prefs_manual_gateway,
                            ConfigTransferValidator.extractDisplayOrigin(manualUrl),
                        ),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                }
                Text(
                    text = stringResource(
                        R.string.livetv_transfer_preview_prefs_summary,
                        if (prefs.preferLan) onLabel else offLabel,
                        bufferLabel,
                        if (prefs.hideSportsScores) onLabel else offLabel,
                        prefs.reminderLeadMinutes,
                    ),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }
    }

    if (payload.m3uSources.isNotEmpty()) {
        LiveTvSection(title = stringResource(R.string.livetv_transfer_preview_sources_section)) {
            payload.m3uSources.forEachIndexed { index, source ->
                val normalizedUrl = ConfigTransferValidator.normalizeUrl(source.playlistUrl)
                val isDuplicate = normalizedUrl in preview.duplicateSourceUrls
                val checked = !isDuplicate && index in selectedSourceIndices
                val origin = ConfigTransferValidator.extractDisplayOrigin(source.playlistUrl)

                TransferCheckRow(
                    checked = checked,
                    enabled = !isApplying && !isDuplicate,
                    showDivider = index > 0,
                    onCheckedChange = { onToggleSource(index) },
                ) {
                    Text(
                        text = source.label,
                        style = LiveTvPhoneText.RowLabel,
                        color = if (isDuplicate) LiveTvPhoneColors.SecondaryText else LiveTvPhoneColors.OnSurface,
                    )
                    Text(
                        text = origin,
                        style = LiveTvPhoneText.RowDescription.copy(fontFamily = FontFamily.Monospace),
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                    if (isDuplicate) {
                        Text(
                            text = stringResource(R.string.livetv_transfer_preview_source_duplicate),
                            style = LiveTvPhoneText.RowDescription,
                            color = LiveTvPhoneColors.Warning,
                        )
                    } else {
                        if (!source.epgUrl.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.livetv_transfer_preview_source_epg),
                                style = LiveTvPhoneText.RowDescription,
                                color = LiveTvPhoneColors.SecondaryText,
                            )
                        }
                        if (preview.existingHideAdultActive && !source.hideAdultGroups) {
                            Text(
                                text = stringResource(R.string.livetv_transfer_preview_source_adult_preserved),
                                style = LiveTvPhoneText.RowDescription,
                                color = LiveTvPhoneColors.SecondaryText,
                            )
                        }
                    }
                }
            }
        }
    }

    val hasCheckedM3u = selectedSourceIndices.any { index ->
        val source = payload.m3uSources.getOrNull(index) ?: return@any false
        ConfigTransferValidator.normalizeUrl(source.playlistUrl) !in preview.duplicateSourceUrls
    }

    if (hasCheckedM3u) {
        LiveTvSectionCard {
            TransferCheckRow(
                checked = lawfulSourceAcknowledged,
                enabled = !isApplying,
                showDivider = false,
                onCheckedChange = onToggleLawfulAck,
            ) {
                Text(
                    text = stringResource(R.string.livetv_transfer_preview_lawful_ack),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.OnSurface,
                )
            }
        }
    }

    if (preview.hiddenCount > 0) {
        TransferNoticeBanner(
            text = pluralStringResource(
                R.plurals.livetv_transfer_preview_hidden_count,
                preview.hiddenCount,
                preview.hiddenCount,
            ),
            isWarning = false,
        )
    }

    TransferNoticeBanner(
        text = stringResource(R.string.livetv_transfer_preview_merge_note),
        isWarning = false,
    )

    val hasAnythingToApply = (applySiloServer && payload.siloServer != null) ||
        (applyLiveTvPrefs && payload.liveTvPrefs != null) ||
        hasCheckedM3u ||
        (payload.siloServer == null && payload.liveTvPrefs == null && payload.m3uSources.isEmpty() && preview.hiddenCount > 0)
    val canApply = hasAnythingToApply && (!hasCheckedM3u || lawfulSourceAcknowledged) && !isApplying

    if (!errorMessage.isNullOrBlank()) {
        LiveTvErrorText(text = errorMessage)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LiveTvActionButton(
            text = stringResource(
                if (isApplying) R.string.livetv_transfer_preview_applying else R.string.livetv_transfer_preview_apply,
            ),
            onClick = onApply,
            kind = LiveTvButtonKind.Primary,
            isLoading = isApplying,
            enabled = canApply,
        )
        LiveTvActionButton(
            text = stringResource(R.string.livetv_transfer_preview_use_another_code),
            onClick = onUseDifferentCode,
            kind = LiveTvButtonKind.Glass,
            enabled = !isApplying,
        )
    }
}

@Composable
private fun ImportAppliedContent(
    summary: ApplySummary,
    onDone: () -> Unit,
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
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = stringResource(R.string.livetv_transfer_applied_title),
                color = LiveTvPhoneColors.OnSurface,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
            )

            summary.appliedServerUrl?.let { url ->
                Text(
                    text = stringResource(
                        R.string.livetv_transfer_applied_server,
                        ConfigTransferValidator.extractDisplayOrigin(url),
                    ),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
            if (summary.appliedPrefs) {
                Text(
                    text = stringResource(R.string.livetv_transfer_applied_prefs),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
            if (summary.insertedSources.isNotEmpty()) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_transfer_applied_sources,
                        summary.insertedSources.size,
                        summary.insertedSources.size,
                    ),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
            if (summary.skippedDuplicateCount > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_transfer_applied_duplicates,
                        summary.skippedDuplicateCount,
                        summary.skippedDuplicateCount,
                    ),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
            if (summary.preservedAdultFilterCount > 0) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_transfer_applied_adult_preserved,
                        summary.preservedAdultFilterCount,
                        summary.preservedAdultFilterCount,
                    ),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            LiveTvActionButton(
                text = stringResource(R.string.livetv_transfer_done),
                onClick = onDone,
                kind = LiveTvButtonKind.Primary,
            )
        }
    }
}

@Composable
private fun TransferChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) LiveTvPhoneColors.Paper else LiveTvPhoneColors.ChipUnselectedBg
    val fg = if (selected) LiveTvPhoneColors.Ink else LiveTvPhoneColors.SecondaryText
    val borderColor = if (selected) Color.Transparent else LiveTvPhoneColors.Outline
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .height(LiveTvPhoneDimens.FilterChipHeight)
            .alpha(if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha)
            .clip(CircleShape)
            .background(bg)
            .then(if (!selected) Modifier.border(1.dp, borderColor, CircleShape) else Modifier)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TransferCheckRow(
    checked: Boolean,
    enabled: Boolean,
    showDivider: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvPhoneDimens.RowMinHeight)
            .liveTvRowDivider(show = showDivider)
            .alpha(if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(
                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                vertical = LiveTvPhoneDimens.RowVerticalPadding,
            ),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = if (checked) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
            contentDescription = null,
            tint = if (checked) LiveTvPhoneColors.OnSurface else LiveTvPhoneColors.SecondaryText,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(22.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun TransferNoticeBanner(
    text: String,
    isWarning: Boolean,
) {
    val tint = if (isWarning) LiveTvPhoneColors.Warning else LiveTvPhoneColors.SecondaryText
    val bg = if (isWarning) LiveTvPhoneColors.Warning.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.05f)
    val border = if (isWarning) LiveTvPhoneColors.Warning.copy(alpha = 0.30f) else LiveTvPhoneColors.Outline
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = if (isWarning) Icons.Outlined.Warning else Icons.Outlined.Info,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(18.dp),
        )
        Text(
            text = text,
            style = LiveTvPhoneText.RowDescription,
            color = if (isWarning) LiveTvPhoneColors.Warning else LiveTvPhoneColors.SecondaryText,
        )
    }
}

@Composable
private fun TransferWarningsCard(warnings: List<String>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(LiveTvPhoneColors.Warning.copy(alpha = 0.10f))
            .border(1.dp, LiveTvPhoneColors.Warning.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Warning,
                contentDescription = null,
                tint = LiveTvPhoneColors.Warning,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.livetv_transfer_preview_warnings_title),
                style = LiveTvPhoneText.Subheadline,
                color = LiveTvPhoneColors.Warning,
            )
        }
        warnings.forEach { warning ->
            Text(
                text = "• $warning",
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.Warning,
            )
        }
    }
}

private fun ttlLabelRes(seconds: Int): Int = when (seconds) {
    900 -> R.string.livetv_transfer_ttl_15m
    86_400 -> R.string.livetv_transfer_ttl_24h
    else -> R.string.livetv_transfer_ttl_1h
}

private fun bufferPresetLabelRes(preset: LiveStartBufferPreset): Int = when (preset) {
    LiveStartBufferPreset.FAST -> R.string.livetv_phone_settings_start_buffer_fast
    LiveStartBufferPreset.BALANCED -> R.string.livetv_phone_settings_start_buffer_balanced
    LiveStartBufferPreset.STABLE -> R.string.livetv_phone_settings_start_buffer_stable
}

private fun exportErrorMessage(
    context: Context,
    outcome: ExportOutcome,
): String = when (outcome) {
    is ExportOutcome.Success -> ""
    is ExportOutcome.ValidationFailed -> context.getString(
        R.string.livetv_transfer_error_validation,
        outcome.errors.firstOrNull().orEmpty(),
    )
    ExportOutcome.CollisionExhausted -> context.getString(R.string.livetv_transfer_error_collision)
    is ExportOutcome.RateLimited -> {
        val retryAfter = outcome.retryAfterSeconds
        if (retryAfter != null && retryAfter > 0) {
            context.getString(R.string.livetv_transfer_error_rate_limited_seconds, retryAfter)
        } else {
            context.getString(R.string.livetv_transfer_error_rate_limited)
        }
    }
    is ExportOutcome.InvalidRequest -> context.getString(R.string.livetv_transfer_error_invalid_request, outcome.status)
    ExportOutcome.ServerUnavailable -> context.getString(R.string.livetv_transfer_error_unavailable)
    ExportOutcome.NetworkError -> context.getString(R.string.livetv_transfer_error_network)
}

private fun importErrorMessage(
    context: Context,
    outcome: ImportPreviewOutcome,
): String = when (outcome) {
    is ImportPreviewOutcome.Success -> ""
    ImportPreviewOutcome.InvalidCode -> context.getString(R.string.livetv_transfer_import_error_invalid_code)
    ImportPreviewOutcome.NotFound -> context.getString(R.string.livetv_transfer_import_error_not_found)
    ImportPreviewOutcome.DecryptionFailed -> context.getString(R.string.livetv_transfer_import_error_crypto)
    ImportPreviewOutcome.LiveTvNotAllowed -> context.getString(R.string.livetv_transfer_import_error_live_tv_only)
    is ImportPreviewOutcome.ValidationFailed -> context.getString(
        R.string.livetv_transfer_error_validation,
        outcome.errors.firstOrNull().orEmpty(),
    )
    is ImportPreviewOutcome.RateLimited -> {
        val retryAfter = outcome.retryAfterSeconds
        if (retryAfter != null && retryAfter > 0) {
            context.getString(R.string.livetv_transfer_error_rate_limited_seconds, retryAfter)
        } else {
            context.getString(R.string.livetv_transfer_error_rate_limited)
        }
    }
    ImportPreviewOutcome.ServerUnavailable -> context.getString(R.string.livetv_transfer_error_unavailable)
    ImportPreviewOutcome.NetworkError -> context.getString(R.string.livetv_transfer_error_network)
}
