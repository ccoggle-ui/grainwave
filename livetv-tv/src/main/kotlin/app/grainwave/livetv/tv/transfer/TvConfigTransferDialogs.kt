// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(
    ExperimentalTvMaterial3Api::class,
    ExperimentalLayoutApi::class,
)

package app.grainwave.livetv.tv.transfer

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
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
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.sources.qrBitmap
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvSelectToShowImeHost
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
import app.grainwave.livetv.tv.ui.LiveTvSettingsInfoRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsToggleRow
import app.grainwave.livetv.tv.ui.LiveTvSettingsValueRow
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.LiveTvTextField
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.LocalLiveTvSelectToShowImeGate
import app.grainwave.livetv.tv.ui.effectiveTvDialogImeBottomDp
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvImeAwareFieldContext
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TRANSFER_QR_BITMAP_SIZE_PX: Int = 320
private const val TTL_15_MINUTES_SECONDS: Int = 900
private const val TTL_1_HOUR_SECONDS: Int = 3600
private const val TTL_24_HOURS_SECONDS: Int = 86_400
private const val APPLY_IMPORT_ERROR_MESSAGE = "Could not apply setup on this device. Try again."

private sealed interface ExportDialogStep {
    data object Options : ExportDialogStep
    data object Loading : ExportDialogStep
    data class Result(val result: ExportResult) : ExportDialogStep
    data object Revoked : ExportDialogStep
}

private sealed interface ImportDialogStep {
    data object EnterCode : ImportDialogStep
    data class Preview(val preview: ImportPreview) : ImportDialogStep
}

/**
 * TV dialog to export the current Silo server, Live TV preferences, and optional M3U sources
 * to `https://codes.beaconops.io` encrypted under a freshly minted split code.
 */
@Composable
fun TvExportSetupCodeDialog(
    repository: ConfigTransferRepository,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf<ExportDialogStep>(ExportDialogStep.Options) }
    var includeSiloServer by remember { mutableStateOf(true) }
    var includeLiveTvPrefs by remember { mutableStateOf(true) }
    var includeM3uSources by remember { mutableStateOf(false) }
    var ttlSeconds by remember { mutableIntStateOf(TTL_1_HOUR_SECONDS) }
    var maxRedemptions by remember { mutableIntStateOf(1) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isRevoking by remember { mutableStateOf(false) }
    var revokeErrorMessage by remember { mutableStateOf<String?>(null) }

    val firstOptionFocus = remember { FocusRequester() }
    var firstOptionHasFocus by remember { mutableStateOf(false) }
    val doneFocus = remember { FocusRequester() }
    var doneHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(step) {
        when (step) {
            ExportDialogStep.Options -> requestTransferFocus(firstOptionFocus) { firstOptionHasFocus }
            is ExportDialogStep.Result, ExportDialogStep.Revoked -> requestTransferFocus(doneFocus) { doneHasFocus }
            ExportDialogStep.Loading -> Unit
        }
    }

    val canDismiss = step !is ExportDialogStep.Loading && !isRevoking
    BackHandler(enabled = canDismiss, onBack = onDismiss)

    val onText = stringResource(R.string.livetv_settings_value_on)
    val offText = stringResource(R.string.livetv_settings_value_off)
    val optionsScrollState = rememberScrollState()

    Dialog(
        onDismissRequest = { if (canDismiss) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = LiveTvDimens.SafeAreaX, vertical = LiveTvDimens.SafeAreaVertical),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .liveTvDialogSurface()
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.livetv_tv_transfer_export_title),
                        style = LiveTvType.confirmTitle(),
                    )
                    Text(
                        text = stringResource(R.string.livetv_tv_transfer_export_subtitle),
                        style = LiveTvType.dialogBody(),
                    )
                }

                when (val currentStep = step) {
                    ExportDialogStep.Options -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(optionsScrollState),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LiveTvSettingsToggleRow(
                                label = stringResource(R.string.livetv_tv_transfer_export_silo_server),
                                checked = includeSiloServer,
                                onCheckedChange = {
                                    includeSiloServer = it
                                    errorMessage = null
                                },
                                onText = onText,
                                offText = offText,
                                focusRequester = firstOptionFocus,
                                maxWidth = Dp.Unspecified,
                                modifier = Modifier.onFocusChanged {
                                    firstOptionHasFocus = it.hasFocus
                                    if (it.isFocused) {
                                        scope.launch { optionsScrollState.scrollTo(0) }
                                    }
                                },
                            )

                            LiveTvSettingsToggleRow(
                                label = stringResource(R.string.livetv_tv_transfer_export_livetv_prefs),
                                checked = includeLiveTvPrefs,
                                onCheckedChange = {
                                    includeLiveTvPrefs = it
                                    errorMessage = null
                                },
                                onText = onText,
                                offText = offText,
                                maxWidth = Dp.Unspecified,
                            )

                            LiveTvSettingsToggleRow(
                                label = stringResource(R.string.livetv_tv_transfer_export_m3u_sources),
                                checked = includeM3uSources,
                                onCheckedChange = { enabled ->
                                    includeM3uSources = enabled
                                    if (enabled && maxRedemptions > ExportOptions.MAX_REDEMPTIONS_WITH_M3U) {
                                        maxRedemptions = ExportOptions.MAX_REDEMPTIONS_WITH_M3U
                                    }
                                    errorMessage = null
                                },
                                onText = onText,
                                offText = offText,
                                maxWidth = Dp.Unspecified,
                            )

                            if (includeM3uSources) {
                                TransferWarningBanner(
                                    warnings = listOf(stringResource(R.string.livetv_tv_transfer_export_m3u_warning)),
                                )
                            }

                            LiveTvSettingsValueRow(
                                label = stringResource(R.string.livetv_tv_transfer_export_ttl_label),
                                value = ttlDisplayLabel(ttlSeconds),
                                showChevron = false,
                                maxWidth = Dp.Unspecified,
                                onClick = { ttlSeconds = nextTtlSeconds(ttlSeconds) },
                            )

                            val maxUsesLimit = if (includeM3uSources) {
                                ExportOptions.MAX_REDEMPTIONS_WITH_M3U
                            } else {
                                ExportOptions.MAX_REDEMPTIONS_WITHOUT_M3U
                            }
                            LiveTvSettingsValueRow(
                                label = stringResource(R.string.livetv_tv_transfer_export_uses_label),
                                value = if (maxRedemptions == 1) {
                                    stringResource(R.string.livetv_tv_transfer_export_uses_one)
                                } else {
                                    stringResource(R.string.livetv_tv_transfer_export_uses_many, maxRedemptions)
                                },
                                showChevron = false,
                                maxWidth = Dp.Unspecified,
                                onClick = {
                                    maxRedemptions = if (maxRedemptions >= maxUsesLimit) 1 else maxRedemptions + 1
                                },
                            )

                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_tv_transfer_export_privacy_note),
                                maxWidth = Dp.Unspecified,
                            )

                            errorMessage?.let { msg ->
                                TransferErrorText(text = msg)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LiveTvDialogButton(
                                label = stringResource(R.string.livetv_tv_transfer_export_generate),
                                style = LiveTvDialogActionStyle.Primary,
                                onClick = {
                                    if (!includeSiloServer && !includeLiveTvPrefs && !includeM3uSources) {
                                        errorMessage = resources.getString(R.string.livetv_tv_transfer_export_none_selected)
                                        return@LiveTvDialogButton
                                    }
                                    errorMessage = null
                                    revokeErrorMessage = null
                                    step = ExportDialogStep.Loading
                                    val options = ExportOptions(
                                        includeSiloServer = includeSiloServer,
                                        includeLiveTvPrefs = includeLiveTvPrefs,
                                        includeM3uSources = includeM3uSources,
                                        ttlSeconds = ttlSeconds,
                                        maxRedemptions = maxRedemptions,
                                    )
                                    scope.launch {
                                        try {
                                            when (val outcome = repository.exportConfig(options)) {
                                                is ExportOutcome.Success -> {
                                                    step = ExportDialogStep.Result(outcome.result)
                                                }
                                                else -> {
                                                    errorMessage = formatExportError(context, outcome)
                                                    step = ExportDialogStep.Options
                                                }
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            errorMessage = resources.getString(R.string.livetv_tv_transfer_error_unavailable)
                                            step = ExportDialogStep.Options
                                        }
                                    }
                                },
                            )
                            LiveTvDialogButton(
                                label = stringResource(R.string.livetv_tv_transfer_export_cancel),
                                style = LiveTvDialogActionStyle.Default,
                                onClick = onDismiss,
                            )
                        }
                    }

                    ExportDialogStep.Loading -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            LiveTvSpinner(size = 36.dp)
                            Text(
                                text = stringResource(R.string.livetv_tv_transfer_export_loading),
                                style = LiveTvType.dialogBody(),
                                color = LiveTvColors.Paper,
                            )
                        }
                    }

                    is ExportDialogStep.Result -> {
                        val result = currentStep.result
                        val resultScrollState = rememberScrollState()
                        var nowSeconds by remember(result.expiresAtEpochSeconds) {
                            mutableLongStateOf(System.currentTimeMillis() / 1000L)
                        }
                        LaunchedEffect(result.expiresAtEpochSeconds) {
                            while (nowSeconds < result.expiresAtEpochSeconds) {
                                delay(1_000L)
                                nowSeconds = System.currentTimeMillis() / 1000L
                            }
                        }
                        val remainingSeconds = (result.expiresAtEpochSeconds - nowSeconds).coerceAtLeast(0L)
                        val qrImage = remember(result.formattedCode) {
                            runCatching {
                                qrBitmap(result.formattedCode, TRANSFER_QR_BITMAP_SIZE_PX).asImageBitmap()
                            }.getOrNull()
                        }
                        val qrCd = stringResource(R.string.livetv_tv_transfer_export_qr_cd)

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(resultScrollState),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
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
                                            contentDescription = qrCd,
                                            modifier = Modifier.size(124.dp),
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_transfer_export_code_label)
                                            .liveTvDisplayUppercase(),
                                        style = LiveTvType.groupHeader(),
                                        color = LiveTvColors.SecondaryText,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(LiveTvShapes.CellShape)
                                            .background(LiveTvColors.RowRest)
                                            .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.CellShape)
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        Text(
                                            text = result.formattedCode,
                                            style = MaterialTheme.typography.headlineSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 22.sp,
                                                lineHeight = 28.sp,
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 1.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                            color = LiveTvColors.Paper,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                        Text(
                                            text = if (remainingSeconds > 0L) {
                                                stringResource(
                                                    R.string.livetv_tv_transfer_export_expires_in,
                                                    formatRemainingDuration(remainingSeconds),
                                                )
                                            } else {
                                                stringResource(R.string.livetv_tv_transfer_export_expired)
                                            },
                                            style = LiveTvType.time(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.livetv_tv_transfer_export_max_uses,
                                                result.maxRedemptions,
                                            ),
                                            style = LiveTvType.time(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                    }
                                    if (result.includedSourceCount > 0) {
                                        Text(
                                            text = if (result.includedSourceCount == 1) {
                                                stringResource(R.string.livetv_tv_transfer_export_included_m3u_one)
                                            } else {
                                                stringResource(
                                                    R.string.livetv_tv_transfer_export_included_m3u_many,
                                                    result.includedSourceCount,
                                                )
                                            },
                                            style = LiveTvType.rowDetail(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                    }
                                    if (result.skippedLocalFileCount > 0) {
                                        Text(
                                            text = if (result.skippedLocalFileCount == 1) {
                                                stringResource(R.string.livetv_tv_transfer_export_skipped_local_one)
                                            } else {
                                                stringResource(
                                                    R.string.livetv_tv_transfer_export_skipped_local_many,
                                                    result.skippedLocalFileCount,
                                                )
                                            },
                                            style = LiveTvType.rowDetail(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                    }
                                }
                            }

                            LiveTvSettingsFooterText(
                                text = stringResource(R.string.livetv_tv_transfer_export_result_note),
                                maxWidth = Dp.Unspecified,
                            )

                            revokeErrorMessage?.let { msg ->
                                TransferErrorText(text = msg)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LiveTvDialogButton(
                                label = stringResource(R.string.livetv_tv_transfer_export_done),
                                style = LiveTvDialogActionStyle.Primary,
                                onClick = { if (!isRevoking) onDismiss() },
                                modifier = Modifier
                                    .alpha(if (isRevoking) 0.4f else 1f)
                                    .then(if (isRevoking) Modifier.semantics { disabled() } else Modifier)
                                    .focusRequester(doneFocus)
                                    .onFocusChanged { doneHasFocus = it.hasFocus },
                            )
                            LiveTvDialogButton(
                                label = if (isRevoking) {
                                    stringResource(R.string.livetv_tv_transfer_export_revoking)
                                } else {
                                    stringResource(R.string.livetv_tv_transfer_export_revoke)
                                },
                                style = LiveTvDialogActionStyle.Destructive,
                                onClick = {
                                    if (isRevoking) return@LiveTvDialogButton
                                    isRevoking = true
                                    revokeErrorMessage = null
                                    scope.launch {
                                        try {
                                            when (repository.deleteExport(result.lookupId, result.deleteToken)) {
                                                is ConfigTransferResult.Success,
                                                ConfigTransferResult.NotFound,
                                                -> step = ExportDialogStep.Revoked
                                                else -> revokeErrorMessage = resources.getString(
                                                    R.string.livetv_tv_transfer_error_revoke_failed,
                                                )
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            revokeErrorMessage = resources.getString(
                                                R.string.livetv_tv_transfer_error_revoke_failed,
                                            )
                                        } finally {
                                            isRevoking = false
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .alpha(if (isRevoking) 0.4f else 1f)
                                    .then(if (isRevoking) Modifier.semantics { disabled() } else Modifier),
                            )
                        }
                    }

                    ExportDialogStep.Revoked -> {
                        Text(
                            text = stringResource(R.string.livetv_tv_transfer_export_revoked_message),
                            style = LiveTvType.dialogBody(),
                            color = LiveTvColors.Paper,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LiveTvDialogButton(
                                label = stringResource(R.string.livetv_tv_transfer_export_done),
                                style = LiveTvDialogActionStyle.Primary,
                                onClick = onDismiss,
                                modifier = Modifier
                                    .focusRequester(doneFocus)
                                    .onFocusChanged { doneHasFocus = it.hasFocus },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * TV dialog to redeem a split setup code from `https://codes.beaconops.io`, preview the
 * decrypted server origin, preferences, and M3U sources with explicit consent, and merge them
 * into this device's configuration.
 */
@Composable
fun TvImportSetupCodeDialog(
    repository: ConfigTransferRepository,
    onApplied: (ApplySummary) -> Unit,
    onDismiss: () -> Unit,
    persistServerInRegistry: Boolean = true,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf<ImportDialogStep>(ImportDialogStep.EnterCode) }
    var codeInput by remember { mutableStateOf("") }
    var isLookingUp by remember { mutableStateOf(false) }
    var lookupError by remember { mutableStateOf<String?>(null) }

    var applySiloServer by remember { mutableStateOf(true) }
    var applyLiveTvPrefs by remember { mutableStateOf(true) }
    var selectedSourceIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var lawfulSourceConfirmed by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var isApplying by remember { mutableStateOf(false) }

    val codeFocus = remember { FocusRequester() }
    val lookupFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    var codeFieldHasFocus by remember { mutableStateOf(false) }

    val firstPreviewFocus = remember { FocusRequester() }
    var firstPreviewHasFocus by remember { mutableStateOf(false) }

    val handleBack = {
        when (step) {
            ImportDialogStep.EnterCode -> if (!isLookingUp) onDismiss()
            is ImportDialogStep.Preview -> if (!isApplying) {
                previewError = null
                step = ImportDialogStep.EnterCode
            }
        }
    }
    BackHandler(onBack = handleBack)

    fun startLookup() {
        if (isLookingUp) return
        lookupError = null
        isLookingUp = true
        val raw = codeInput
        scope.launch {
            try {
                when (val outcome = repository.previewImport(raw)) {
                    is ImportPreviewOutcome.Success -> {
                        val preview = outcome.preview
                        applySiloServer = preview.payload.siloServer != null
                        applyLiveTvPrefs = preview.payload.liveTvPrefs != null
                        selectedSourceIndices = preview.payload.m3uSources.mapIndexedNotNull { index, source ->
                            val normalized = ConfigTransferValidator.normalizeUrl(source.playlistUrl)
                            if (normalized in preview.duplicateSourceUrls) null else index
                        }.toSet()
                        lawfulSourceConfirmed = false
                        previewError = null
                        step = ImportDialogStep.Preview(preview)
                    }
                    else -> {
                        lookupError = formatImportPreviewError(context, outcome)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                lookupError = resources.getString(R.string.livetv_tv_transfer_error_unavailable)
            } finally {
                isLookingUp = false
            }
        }
    }

    Dialog(
        onDismissRequest = handleBack,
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

            LaunchedEffect(step) {
                imeGate?.closeAll()
                keyboardController?.hide()
                when (step) {
                    ImportDialogStep.EnterCode -> {
                        requestTransferFocus(codeFocus) { codeFieldHasFocus }
                    }
                    is ImportDialogStep.Preview -> {
                        requestTransferFocus(firstPreviewFocus) { firstPreviewHasFocus }
                    }
                }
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
                            vertical = if (imeActive) 12.dp else LiveTvDimens.SafeAreaVertical,
                        ),
                    contentAlignment = if (imeActive) Alignment.TopCenter else Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 620.dp)
                            .liveTvDialogSurface()
                            .padding(horizontal = 28.dp, vertical = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (val currentStep = step) {
                            ImportDialogStep.EnterCode -> {
                                val enterScrollState = rememberScrollState()
                                val codeLabel = stringResource(R.string.livetv_tv_transfer_import_code_label)

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_transfer_import_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(R.string.livetv_tv_transfer_import_subtitle),
                                        style = LiveTvType.dialogBody(),
                                    )
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .verticalScroll(enterScrollState),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 4.dp)
                                            .liveTvImeAwareFieldContext(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = codeLabel.liveTvDisplayUppercase(),
                                            style = LiveTvType.groupHeader(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                        LiveTvTextField(
                                            value = codeInput,
                                            onValueChange = {
                                                if (isLookingUp) return@LiveTvTextField
                                                codeInput = it
                                                lookupError = null
                                            },
                                            hint = stringResource(R.string.livetv_tv_transfer_import_code_hint),
                                            fieldDescription = codeLabel,
                                            leadingIcon = Icons.Outlined.QrCode2,
                                            isError = lookupError != null,
                                            keyboardType = KeyboardType.Ascii,
                                            imeAction = ImeAction.Done,
                                            onImeAction = {
                                                if (isLookingUp) return@LiveTvTextField
                                                if (codeInput.isNotBlank()) {
                                                    startLookup()
                                                } else {
                                                    runCatching { lookupFocus.requestFocus() }
                                                }
                                            },
                                            focusRequester = codeFocus,
                                            downFocus = lookupFocus,
                                            nextFocus = lookupFocus,
                                            modifier = Modifier
                                                .alpha(if (isLookingUp) 0.4f else 1f)
                                                .then(if (isLookingUp) Modifier.semantics { disabled() } else Modifier)
                                                .onFocusChanged { codeFieldHasFocus = it.hasFocus },
                                        )
                                    }

                                    LiveTvSettingsFooterText(
                                        text = stringResource(R.string.livetv_tv_transfer_import_code_help),
                                        maxWidth = Dp.Unspecified,
                                    )

                                    if (isLookingUp) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            modifier = Modifier.padding(top = 4.dp),
                                        ) {
                                            LiveTvSpinner(size = 24.dp)
                                            Text(
                                                text = stringResource(R.string.livetv_tv_transfer_import_looking_up),
                                                style = LiveTvType.dialogBody(),
                                                color = LiveTvColors.Paper,
                                            )
                                        }
                                    }

                                    lookupError?.let { msg ->
                                        TransferErrorText(text = msg)
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .liveTvImeAwareFieldContext(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_transfer_import_lookup),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = ::startLookup,
                                        modifier = Modifier
                                            .alpha(if (isLookingUp) 0.4f else 1f)
                                            .then(if (isLookingUp) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(lookupFocus)
                                            .focusProperties {
                                                up = codeFocus
                                                right = cancelFocus
                                                previous = codeFocus
                                                next = cancelFocus
                                            },
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_transfer_import_cancel),
                                        style = LiveTvDialogActionStyle.Default,
                                        onClick = handleBack,
                                        modifier = Modifier
                                            .alpha(if (isLookingUp) 0.4f else 1f)
                                            .then(if (isLookingUp) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(cancelFocus)
                                            .focusProperties {
                                                up = codeFocus
                                                left = lookupFocus
                                                previous = lookupFocus
                                            },
                                    )
                                }
                            }

                            is ImportDialogStep.Preview -> {
                                val preview = currentStep.preview
                                val previewScrollState = rememberScrollState()
                                val onText = stringResource(R.string.livetv_settings_value_on)
                                val offText = stringResource(R.string.livetv_settings_value_off)

                                val hasSiloServer = preview.payload.siloServer != null
                                val hasLiveTvPrefs = preview.payload.liveTvPrefs != null
                                val firstNonDupSourceIndex = preview.payload.m3uSources.indexOfFirst { source ->
                                    ConfigTransferValidator.normalizeUrl(source.playlistUrl) !in preview.duplicateSourceUrls
                                }
                                var firstFocusAssigned = false
                                fun claimFirstFocusModifier(): Modifier {
                                    if (firstFocusAssigned) return Modifier
                                    firstFocusAssigned = true
                                    return Modifier
                                        .focusRequester(firstPreviewFocus)
                                        .onFocusChanged { state ->
                                            firstPreviewHasFocus = state.isFocused
                                            if (state.isFocused) {
                                                scope.launch { previewScrollState.scrollTo(0) }
                                            }
                                        }
                                }

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_transfer_preview_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(R.string.livetv_tv_transfer_preview_subtitle),
                                        style = LiveTvType.paneSubtitle(),
                                    )
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .verticalScroll(previewScrollState),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    preview.payload.siloServer?.let { server ->
                                        val origin = preview.rawServerOrigin
                                            ?: ConfigTransferValidator.extractDisplayOrigin(server.serverUrl)
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(LiveTvShapes.CellShape)
                                                .background(LiveTvColors.RowRest)
                                                .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.CellShape)
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.livetv_tv_transfer_preview_server_header)
                                                    .liveTvDisplayUppercase(),
                                                style = LiveTvType.groupHeader(),
                                                color = LiveTvColors.SecondaryText,
                                            )
                                            Text(
                                                text = origin,
                                                style = MaterialTheme.typography.titleMedium.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 18.sp,
                                                    lineHeight = 24.sp,
                                                    fontWeight = FontWeight.Bold,
                                                ),
                                                color = LiveTvColors.Paper,
                                            )
                                            server.displayName?.takeIf { it.isNotBlank() }?.let { displayName ->
                                                Text(
                                                    text = stringResource(
                                                        R.string.livetv_tv_transfer_preview_server_name,
                                                        displayName,
                                                    ),
                                                    style = LiveTvType.rowDetail(),
                                                    color = LiveTvColors.SecondaryText,
                                                )
                                            }
                                            preview.existingActiveServerUrl?.takeIf { it.isNotBlank() }?.let { currentUrl ->
                                                Text(
                                                    text = stringResource(
                                                        R.string.livetv_tv_transfer_preview_server_current,
                                                        ConfigTransferValidator.extractDisplayOrigin(currentUrl),
                                                    ),
                                                    style = LiveTvType.footer(),
                                                    color = LiveTvColors.FooterText,
                                                )
                                            }
                                        }

                                        LiveTvSettingsToggleRow(
                                            label = stringResource(R.string.livetv_tv_transfer_preview_include_server),
                                            checked = applySiloServer,
                                            onCheckedChange = {
                                                if (isApplying) return@LiveTvSettingsToggleRow
                                                applySiloServer = it
                                                previewError = null
                                            },
                                            onText = onText,
                                            offText = offText,
                                            maxWidth = Dp.Unspecified,
                                            modifier = claimFirstFocusModifier()
                                                .alpha(if (isApplying) 0.4f else 1f)
                                                .then(if (isApplying) Modifier.semantics { disabled() } else Modifier),
                                        )
                                    }

                                    if (preview.warnings.isNotEmpty()) {
                                        TransferWarningBanner(
                                            header = stringResource(R.string.livetv_tv_transfer_preview_warnings_header),
                                            warnings = preview.warnings,
                                        )
                                    }

                                    preview.payload.liveTvPrefs?.let { transferredPrefs ->
                                        LiveTvSettingsToggleRow(
                                            label = stringResource(R.string.livetv_tv_transfer_preview_apply_prefs),
                                            checked = applyLiveTvPrefs,
                                            onCheckedChange = {
                                                if (isApplying) return@LiveTvSettingsToggleRow
                                                applyLiveTvPrefs = it
                                                previewError = null
                                            },
                                            onText = onText,
                                            offText = offText,
                                            maxWidth = Dp.Unspecified,
                                            modifier = (if (!hasSiloServer) claimFirstFocusModifier() else Modifier)
                                                .alpha(if (isApplying) 0.4f else 1f)
                                                .then(if (isApplying) Modifier.semantics { disabled() } else Modifier),
                                        )

                                        val bufferLabel = startBufferDisplayLabel(
                                            LiveStartBufferPreset.fromWire(transferredPrefs.startBufferPreset),
                                        )
                                        LiveTvSettingsFooterText(
                                            text = stringResource(
                                                R.string.livetv_tv_transfer_preview_prefs_summary,
                                                bufferLabel,
                                                if (transferredPrefs.hideSportsScores) onText else offText,
                                                transferredPrefs.reminderLeadMinutes,
                                                if (transferredPrefs.preferLan) onText else offText,
                                            ),
                                            maxWidth = Dp.Unspecified,
                                        )
                                        transferredPrefs.manualOverrideUrl?.takeIf { it.isNotBlank() }?.let { manual ->
                                            LiveTvSettingsFooterText(
                                                text = stringResource(
                                                    R.string.livetv_tv_transfer_preview_prefs_manual_gateway,
                                                    ConfigTransferValidator.extractDisplayOrigin(manual),
                                                ),
                                                maxWidth = Dp.Unspecified,
                                            )
                                        }
                                    }

                                    if (preview.payload.m3uSources.isNotEmpty()) {
                                        Text(
                                            text = stringResource(R.string.livetv_tv_transfer_preview_m3u_header)
                                                .liveTvDisplayUppercase(),
                                            style = LiveTvType.groupHeader(),
                                            color = LiveTvColors.SecondaryText,
                                            modifier = Modifier.padding(top = 4.dp),
                                        )

                                        preview.payload.m3uSources.forEachIndexed { index, source ->
                                            val normalizedUrl = remember(source.playlistUrl) {
                                                ConfigTransferValidator.normalizeUrl(source.playlistUrl)
                                            }
                                            val isDuplicate = normalizedUrl in preview.duplicateSourceUrls
                                            val sourceOrigin = remember(source.playlistUrl) {
                                                ConfigTransferValidator.extractDisplayOrigin(source.playlistUrl)
                                            }

                                            if (isDuplicate) {
                                                LiveTvSettingsInfoRow(
                                                    label = source.label,
                                                    value = stringResource(R.string.livetv_tv_transfer_preview_m3u_duplicate),
                                                    maxWidth = Dp.Unspecified,
                                                )
                                            } else {
                                                val isFirstAvailableSource =
                                                    !hasSiloServer && !hasLiveTvPrefs && index == firstNonDupSourceIndex
                                                LiveTvSettingsToggleRow(
                                                    label = source.label,
                                                    checked = index in selectedSourceIndices,
                                                    onCheckedChange = { checked ->
                                                        if (isApplying) return@LiveTvSettingsToggleRow
                                                        selectedSourceIndices = if (checked) {
                                                            selectedSourceIndices + index
                                                        } else {
                                                            selectedSourceIndices - index
                                                        }
                                                        if (selectedSourceIndices.isEmpty()) {
                                                            lawfulSourceConfirmed = false
                                                        }
                                                        previewError = null
                                                    },
                                                    onText = onText,
                                                    offText = offText,
                                                    maxWidth = Dp.Unspecified,
                                                    modifier = (if (isFirstAvailableSource) {
                                                        claimFirstFocusModifier()
                                                    } else {
                                                        Modifier
                                                    })
                                                        .alpha(if (isApplying) 0.4f else 1f)
                                                        .then(if (isApplying) Modifier.semantics { disabled() } else Modifier),
                                                )
                                            }
                                            LiveTvSettingsFooterText(
                                                text = sourceOrigin,
                                                maxWidth = Dp.Unspecified,
                                            )
                                        }

                                        val willPreserveAdultFilter = preview.existingHideAdultActive &&
                                            selectedSourceIndices.any { idx ->
                                                preview.payload.m3uSources.getOrNull(idx)?.hideAdultGroups == false
                                            }
                                        if (willPreserveAdultFilter) {
                                            LiveTvSettingsFooterText(
                                                text = stringResource(R.string.livetv_tv_transfer_preview_m3u_adult_preserved),
                                                color = LiveTvColors.SecondaryText,
                                                maxWidth = Dp.Unspecified,
                                            )
                                        }

                                        if (selectedSourceIndices.isNotEmpty()) {
                                            LiveTvSettingsToggleRow(
                                                label = stringResource(R.string.livetv_tv_transfer_preview_lawful_confirm),
                                                checked = lawfulSourceConfirmed,
                                                onCheckedChange = {
                                                    if (isApplying) return@LiveTvSettingsToggleRow
                                                    lawfulSourceConfirmed = it
                                                    previewError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = Modifier
                                                    .alpha(if (isApplying) 0.4f else 1f)
                                                    .then(if (isApplying) Modifier.semantics { disabled() } else Modifier),
                                            )
                                            LiveTvSettingsFooterText(
                                                text = stringResource(R.string.livetv_tv_transfer_preview_lawful_help),
                                                maxWidth = Dp.Unspecified,
                                            )
                                        }
                                    }

                                    if (preview.hiddenCount > 0) {
                                        LiveTvSettingsFooterText(
                                            text = if (preview.hiddenCount == 1) {
                                                stringResource(R.string.livetv_tv_transfer_preview_hidden_one)
                                            } else {
                                                stringResource(
                                                    R.string.livetv_tv_transfer_preview_hidden_many,
                                                    preview.hiddenCount,
                                                )
                                            },
                                            maxWidth = Dp.Unspecified,
                                        )
                                    }

                                    if (!hasSiloServer && !hasLiveTvPrefs && preview.payload.m3uSources.isEmpty() && preview.hiddenCount == 0) {
                                        Text(
                                            text = stringResource(R.string.livetv_tv_transfer_preview_empty),
                                            style = LiveTvType.dialogBody(),
                                        )
                                    }

                                    if (isApplying) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            LiveTvSpinner(size = 24.dp)
                                            Text(
                                                text = stringResource(R.string.livetv_tv_transfer_preview_applying),
                                                style = LiveTvType.dialogBody(),
                                                color = LiveTvColors.Paper,
                                            )
                                        }
                                    }

                                    previewError?.let { msg ->
                                        TransferErrorText(text = msg)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    val applyModifier = if (!firstFocusAssigned) {
                                        claimFirstFocusModifier()
                                    } else {
                                        Modifier
                                    }
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_transfer_preview_apply),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = {
                                            if (isApplying) return@LiveTvDialogButton
                                            val nothingSelected = !applySiloServer &&
                                                !applyLiveTvPrefs &&
                                                selectedSourceIndices.isEmpty() &&
                                                (hasSiloServer || hasLiveTvPrefs || preview.payload.m3uSources.isNotEmpty() || preview.hiddenCount == 0)
                                            if (nothingSelected) {
                                                previewError = resources.getString(
                                                    R.string.livetv_tv_transfer_preview_error_none_selected,
                                                )
                                                return@LiveTvDialogButton
                                            }
                                            if (selectedSourceIndices.isNotEmpty() && !lawfulSourceConfirmed) {
                                                previewError = resources.getString(
                                                    R.string.livetv_tv_transfer_preview_error_lawful_required,
                                                )
                                                return@LiveTvDialogButton
                                            }
                                            previewError = null
                                            isApplying = true
                                            scope.launch {
                                                try {
                                                    val summary = repository.applyImport(
                                                        preview = preview,
                                                        selection = ImportSelection(
                                                            applySiloServer = applySiloServer,
                                                            applyLiveTvPrefs = applyLiveTvPrefs,
                                                            selectedSourceIndices = selectedSourceIndices,
                                                            persistServerInRegistry = persistServerInRegistry,
                                                        ),
                                                    )
                                                    isApplying = false
                                                    if (summary.liveTvWithheld && summary.appliedServerUrl == null) {
                                                        // Blocked since the preview, which must not stay on screen.
                                                        lookupError = resources.getString(R.string.livetv_root_profile_blocked)
                                                        step = ImportDialogStep.EnterCode
                                                    } else {
                                                        onApplied(summary)
                                                    }
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    previewError = APPLY_IMPORT_ERROR_MESSAGE
                                                } finally {
                                                    isApplying = false
                                                }
                                            }
                                        },
                                        modifier = applyModifier
                                            .alpha(if (isApplying) 0.4f else 1f)
                                            .then(if (isApplying) Modifier.semantics { disabled() } else Modifier),
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_transfer_preview_back),
                                        style = LiveTvDialogActionStyle.Default,
                                        onClick = {
                                            if (isApplying) return@LiveTvDialogButton
                                            previewError = null
                                            step = ImportDialogStep.EnterCode
                                        },
                                        modifier = Modifier
                                            .alpha(if (isApplying) 0.4f else 1f)
                                            .then(if (isApplying) Modifier.semantics { disabled() } else Modifier),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferWarningBanner(
    warnings: List<String>,
    header: String? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(LiveTvShapes.CellShape)
            .background(LiveTvColors.WarningAmber.copy(alpha = 0.12f))
            .border(1.dp, LiveTvColors.WarningAmber.copy(alpha = 0.45f), LiveTvShapes.CellShape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!header.isNullOrBlank()) {
            Text(
                text = header,
                style = LiveTvType.rowDetail(),
                fontWeight = FontWeight.SemiBold,
                color = LiveTvColors.WarningAmber,
            )
        }
        warnings.forEach { warning ->
            Text(
                text = warning,
                style = LiveTvType.rowDetail(),
                color = if (header.isNullOrBlank()) LiveTvColors.WarningAmber else LiveTvColors.Paper,
            )
        }
    }
}

@Composable
private fun TransferErrorText(text: String) {
    Text(
        text = text,
        style = LiveTvType.rowDetail(),
        color = LiveTvColors.StopText,
        modifier = Modifier
            .padding(top = 2.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                error(text)
            },
    )
}

@Composable
private fun ttlDisplayLabel(ttlSeconds: Int): String = when (ttlSeconds) {
    TTL_15_MINUTES_SECONDS -> stringResource(R.string.livetv_tv_transfer_export_ttl_15m)
    TTL_24_HOURS_SECONDS -> stringResource(R.string.livetv_tv_transfer_export_ttl_24h)
    else -> stringResource(R.string.livetv_tv_transfer_export_ttl_1h)
}

private fun nextTtlSeconds(current: Int): Int = when (current) {
    TTL_15_MINUTES_SECONDS -> TTL_1_HOUR_SECONDS
    TTL_1_HOUR_SECONDS -> TTL_24_HOURS_SECONDS
    else -> TTL_15_MINUTES_SECONDS
}

@Composable
private fun startBufferDisplayLabel(preset: LiveStartBufferPreset): String = when (preset) {
    LiveStartBufferPreset.FAST -> stringResource(R.string.livetv_settings_start_buffer_fast)
    LiveStartBufferPreset.BALANCED -> stringResource(R.string.livetv_settings_start_buffer_balanced)
    LiveStartBufferPreset.STABLE -> stringResource(R.string.livetv_settings_start_buffer_stable)
}

private fun formatRemainingDuration(remainingSeconds: Long): String {
    val hours = remainingSeconds / 3600L
    val minutes = (remainingSeconds % 3600L) / 60L
    val seconds = remainingSeconds % 60L
    return when {
        hours > 0L -> String.format(Locale.ROOT, "%d hr %02d min", hours, minutes)
        minutes > 0L -> String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        else -> String.format(Locale.ROOT, "0:%02d", seconds)
    }
}

private fun formatExportError(
    context: Context,
    outcome: ExportOutcome,
): String = when (outcome) {
    is ExportOutcome.Success -> ""
    is ExportOutcome.ValidationFailed -> context.getString(
        R.string.livetv_tv_transfer_error_validation,
        outcome.errors.firstOrNull().orEmpty(),
    )
    ExportOutcome.CollisionExhausted -> context.getString(R.string.livetv_tv_transfer_error_collision)
    is ExportOutcome.RateLimited -> {
        val retry = outcome.retryAfterSeconds
        if (retry != null && retry > 0L) {
            context.getString(R.string.livetv_tv_transfer_error_rate_limited_seconds, retry)
        } else {
            context.getString(R.string.livetv_tv_transfer_error_rate_limited)
        }
    }
    is ExportOutcome.InvalidRequest -> context.getString(
        R.string.livetv_tv_transfer_error_invalid_request,
        outcome.status,
    )
    ExportOutcome.ServerUnavailable -> context.getString(R.string.livetv_tv_transfer_error_unavailable)
    ExportOutcome.NetworkError -> context.getString(R.string.livetv_tv_transfer_error_network)
}

private fun formatImportPreviewError(
    context: Context,
    outcome: ImportPreviewOutcome,
): String = when (outcome) {
    is ImportPreviewOutcome.Success -> ""
    ImportPreviewOutcome.InvalidCode -> context.getString(R.string.livetv_tv_transfer_import_error_invalid_code)
    ImportPreviewOutcome.NotFound -> context.getString(R.string.livetv_tv_transfer_import_error_not_found)
    ImportPreviewOutcome.DecryptionFailed -> context.getString(R.string.livetv_tv_transfer_import_error_decryption)
    ImportPreviewOutcome.LiveTvNotAllowed -> context.getString(R.string.livetv_tv_transfer_import_error_live_tv_only)
    is ImportPreviewOutcome.ValidationFailed -> context.getString(
        R.string.livetv_tv_transfer_import_error_validation,
        outcome.errors.firstOrNull().orEmpty(),
    )
    is ImportPreviewOutcome.RateLimited -> {
        val retry = outcome.retryAfterSeconds
        if (retry != null && retry > 0L) {
            context.getString(R.string.livetv_tv_transfer_error_rate_limited_seconds, retry)
        } else {
            context.getString(R.string.livetv_tv_transfer_error_rate_limited)
        }
    }
    ImportPreviewOutcome.ServerUnavailable -> context.getString(R.string.livetv_tv_transfer_error_unavailable)
    ImportPreviewOutcome.NetworkError -> context.getString(R.string.livetv_tv_transfer_error_network)
}

private suspend fun requestTransferFocus(
    focusRequester: FocusRequester,
    isFocused: () -> Boolean,
) {
    requestFocusWhenAttached(stopWhen = isFocused) { focusRequester }
}
