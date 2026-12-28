// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(
    ExperimentalTvMaterial3Api::class,
    ExperimentalLayoutApi::class,
)

package app.grainwave.livetv.tv.backup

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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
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
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.backup.BackupPreview
import app.grainwave.livetv.backup.BackupPreviewOutcome
import app.grainwave.livetv.backup.BackupRelay
import app.grainwave.livetv.backup.BackupRelayDownloadOutcome
import app.grainwave.livetv.backup.BackupRelayUploadOutcome
import app.grainwave.livetv.backup.BackupRelayUploadResult
import app.grainwave.livetv.backup.BackupRepository
import app.grainwave.livetv.backup.BackupResult
import app.grainwave.livetv.backup.RestoreOptions
import app.grainwave.livetv.backup.RestoreOutcome
import app.grainwave.livetv.backup.RestoreSummary
import app.grainwave.livetv.transfer.ConfigTransferResult
import app.grainwave.livetv.transfer.ConfigTransferValidator
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.sources.qrBitmap
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvSelectToShowImeHost
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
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
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MIN_PASSPHRASE_LENGTH: Int = 8
private const val MAX_CODE_INPUT_CHARS: Int = 32
private const val BACKUP_QR_BITMAP_SIZE_PX: Int = 320

private enum class PassphraseStrength {
    Empty,
    TooShort,
    Weak,
    Fair,
    Strong,
}

private fun evaluatePassphraseStrength(passphrase: String): PassphraseStrength {
    if (passphrase.isEmpty()) return PassphraseStrength.Empty
    if (passphrase.length < MIN_PASSPHRASE_LENGTH) return PassphraseStrength.TooShort
    var classes = 0
    if (passphrase.any { it.isLowerCase() }) classes++
    if (passphrase.any { it.isUpperCase() }) classes++
    if (passphrase.any { it.isDigit() }) classes++
    if (passphrase.any { !it.isLetterOrDigit() }) classes++
    return when {
        passphrase.length >= 16 ||
            (passphrase.length >= 12 && classes >= 2) ||
            (passphrase.length >= 10 && classes >= 3) -> PassphraseStrength.Strong

        passphrase.length >= 12 || classes >= 2 -> PassphraseStrength.Fair
        else -> PassphraseStrength.Weak
    }
}

private enum class CreateLoadingPhase {
    Encrypting,
    Uploading,
}

private sealed interface CreateBackupStep {
    data object Configure : CreateBackupStep
    data class Loading(val phase: CreateLoadingPhase) : CreateBackupStep
    data class TooLarge(val backupResult: BackupResult.Success) : CreateBackupStep
    data class UploadError(
        val backupResult: BackupResult.Success,
        val message: String,
    ) : CreateBackupStep
    data class Result(
        val backupResult: BackupResult.Success,
        val upload: BackupRelayUploadResult,
    ) : CreateBackupStep
    data object Revoked : CreateBackupStep
}

private sealed interface RestoreDialogStep {
    data object EnterCode : RestoreDialogStep
    class EnterPassphrase(val blob: ByteArray) : RestoreDialogStep
    class Preview(
        val blob: ByteArray,
        val passphrase: String,
        val preview: BackupPreview,
    ) : RestoreDialogStep
    data class Restored(val summary: RestoreSummary) : RestoreDialogStep
}

/**
 * TV dialog for creating a passphrase-encrypted Live TV backup (Pro) and uploading it to the
 * transfer relay when it fits within the 32 KiB relay cap. Never offers file export on TV; if
 * the encrypted backup exceeds the relay cap, directs the viewer to create it on their phone.
 */
@Composable
fun TvCreateBackupDialog(
    repository: BackupRepository,
    relay: BackupRelay,
    onNeedsPro: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf<CreateBackupStep>(CreateBackupStep.Configure) }
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var includeSources by rememberSaveable { mutableStateOf(true) }
    var configureError by remember { mutableStateOf<String?>(null) }

    var isRevoking by remember { mutableStateOf(false) }
    var revokeError by remember { mutableStateOf<String?>(null) }

    val passphraseFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    val includeSourcesFocus = remember { FocusRequester() }
    val createFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    var passphraseHasFocus by remember { mutableStateOf(false) }

    val tooLargeDoneFocus = remember { FocusRequester() }
    val tooLargeBackFocus = remember { FocusRequester() }
    var tooLargeDoneHasFocus by remember { mutableStateOf(false) }

    val uploadRetryFocus = remember { FocusRequester() }
    val uploadCancelFocus = remember { FocusRequester() }
    var uploadRetryHasFocus by remember { mutableStateOf(false) }

    val resultDoneFocus = remember { FocusRequester() }
    val resultRevokeFocus = remember { FocusRequester() }
    var resultDoneHasFocus by remember { mutableStateOf(false) }

    val revokedDoneFocus = remember { FocusRequester() }
    var revokedDoneHasFocus by remember { mutableStateOf(false) }

    val isBusy = step is CreateBackupStep.Loading || isRevoking

    fun uploadBackup(backupResult: BackupResult.Success) {
        if (!backupResult.fitsRelay) {
            step = CreateBackupStep.TooLarge(backupResult)
            return
        }
        revokeError = null
        step = CreateBackupStep.Loading(CreateLoadingPhase.Uploading)
        scope.launch {
            try {
                when (val outcome = relay.upload(backupResult.blob)) {
                    is BackupRelayUploadOutcome.Success -> {
                        step = CreateBackupStep.Result(
                            backupResult = backupResult,
                            upload = outcome.result,
                        )
                    }

                    BackupRelayUploadOutcome.TooLarge -> {
                        step = CreateBackupStep.TooLarge(backupResult)
                    }

                    else -> {
                        step = CreateBackupStep.UploadError(
                            backupResult = backupResult,
                            message = formatRelayUploadError(context, outcome),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                step = CreateBackupStep.UploadError(
                    backupResult = backupResult,
                    message = resources.getString(R.string.livetv_tv_backup_relay_error_unavailable),
                )
            }
        }
    }

    fun startCreateBackup() {
        if (isBusy) return
        if (passphrase.length < MIN_PASSPHRASE_LENGTH || passphrase.isBlank()) {
            configureError = resources.getString(R.string.livetv_tv_backup_error_passphrase_short)
            return
        }
        if (passphrase != confirmPassphrase) {
            configureError = resources.getString(R.string.livetv_tv_backup_error_passphrase_mismatch)
            return
        }
        configureError = null
        val chosenPassphrase = passphrase
        val chosenIncludeSources = includeSources
        step = CreateBackupStep.Loading(CreateLoadingPhase.Encrypting)
        scope.launch {
            try {
                when (
                    val outcome = repository.createBackup(
                        passphrase = chosenPassphrase,
                        includeSources = chosenIncludeSources,
                    )
                ) {
                    is BackupResult.Success -> {
                        passphrase = ""
                        confirmPassphrase = ""
                        if (!outcome.fitsRelay) {
                            step = CreateBackupStep.TooLarge(outcome)
                        } else {
                            uploadBackup(outcome)
                        }
                    }

                    BackupResult.NeedsPro -> {
                        passphrase = ""
                        confirmPassphrase = ""
                        onNeedsPro()
                    }

                    BackupResult.InvalidPassphrase -> {
                        configureError = resources.getString(R.string.livetv_tv_backup_error_passphrase_short)
                        step = CreateBackupStep.Configure
                    }

                    is BackupResult.ValidationFailed -> {
                        configureError = resources.getString(
                            R.string.livetv_tv_backup_error_validation,
                            outcome.errors.firstOrNull().orEmpty(),
                        )
                        step = CreateBackupStep.Configure
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                configureError = resources.getString(R.string.livetv_tv_backup_relay_error_unavailable)
                step = CreateBackupStep.Configure
            }
        }
    }

    val handleBack = {
        if (!isBusy) {
            when (step) {
                CreateBackupStep.Configure,
                is CreateBackupStep.Result,
                CreateBackupStep.Revoked,
                -> onDismiss()

                is CreateBackupStep.TooLarge,
                is CreateBackupStep.UploadError,
                -> {
                    configureError = null
                    step = CreateBackupStep.Configure
                }

                is CreateBackupStep.Loading -> Unit
            }
        }
    }
    BackHandler(enabled = !isBusy, onBack = handleBack)

    val onText = stringResource(R.string.livetv_settings_value_on)
    val offText = stringResource(R.string.livetv_settings_value_off)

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
                    CreateBackupStep.Configure -> requestBackupFocus(passphraseFocus) { passphraseHasFocus }
                    is CreateBackupStep.TooLarge -> requestBackupFocus(tooLargeDoneFocus) { tooLargeDoneHasFocus }
                    is CreateBackupStep.UploadError -> requestBackupFocus(uploadRetryFocus) { uploadRetryHasFocus }
                    is CreateBackupStep.Result -> requestBackupFocus(resultDoneFocus) { resultDoneHasFocus }
                    CreateBackupStep.Revoked -> requestBackupFocus(revokedDoneFocus) { revokedDoneHasFocus }
                    is CreateBackupStep.Loading -> Unit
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
                        when (val current = step) {
                            CreateBackupStep.Configure -> {
                                val configureScrollState = rememberScrollState()
                                val strength = remember(passphrase) { evaluatePassphraseStrength(passphrase) }
                                val hasMismatch = confirmPassphrase.isNotEmpty() && passphrase != confirmPassphrase
                                val passphraseLabel = stringResource(R.string.livetv_tv_backup_passphrase_label)
                                val confirmLabel = stringResource(R.string.livetv_tv_backup_passphrase_confirm_label)

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_create_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_create_subtitle),
                                        style = LiveTvType.dialogBody(),
                                    )
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .verticalScroll(configureScrollState),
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
                                            text = passphraseLabel.liveTvDisplayUppercase(),
                                            style = LiveTvType.groupHeader(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                        LiveTvTextField(
                                            value = passphrase,
                                            onValueChange = {
                                                passphrase = it
                                                configureError = null
                                            },
                                            hint = stringResource(R.string.livetv_tv_backup_passphrase_hint),
                                            fieldDescription = passphraseLabel,
                                            leadingIcon = Icons.Outlined.Lock,
                                            maskInput = true,
                                            isError = strength == PassphraseStrength.TooShort,
                                            imeAction = ImeAction.Next,
                                            focusRequester = passphraseFocus,
                                            downFocus = confirmFocus,
                                            nextFocus = confirmFocus,
                                            modifier = Modifier.onFocusChanged {
                                                passphraseHasFocus = it.hasFocus
                                                if (it.hasFocus) {
                                                    scope.launch { configureScrollState.scrollTo(0) }
                                                }
                                            },
                                        )
                                    }

                                    val (strengthText, strengthColor) = when (strength) {
                                        PassphraseStrength.Empty ->
                                            stringResource(R.string.livetv_tv_backup_passphrase_rule) to LiveTvColors.FooterText
                                        PassphraseStrength.TooShort ->
                                            stringResource(R.string.livetv_tv_backup_strength_too_short) to LiveTvColors.WarningAmber
                                        PassphraseStrength.Weak ->
                                            stringResource(R.string.livetv_tv_backup_strength_weak) to LiveTvColors.WarningAmber
                                        PassphraseStrength.Fair ->
                                            stringResource(R.string.livetv_tv_backup_strength_fair) to LiveTvColors.SecondaryText
                                        PassphraseStrength.Strong ->
                                            stringResource(R.string.livetv_tv_backup_strength_strong) to LiveTvColors.SuccessGreen
                                    }
                                    LiveTvSettingsFooterText(
                                        text = strengthText,
                                        color = strengthColor,
                                        maxWidth = Dp.Unspecified,
                                    )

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
                                            value = confirmPassphrase,
                                            onValueChange = {
                                                confirmPassphrase = it
                                                configureError = null
                                            },
                                            hint = stringResource(R.string.livetv_tv_backup_passphrase_confirm_hint),
                                            fieldDescription = confirmLabel,
                                            leadingIcon = Icons.Outlined.Lock,
                                            maskInput = true,
                                            isError = hasMismatch,
                                            imeAction = ImeAction.Done,
                                            onImeAction = {
                                                runCatching { includeSourcesFocus.requestFocus() }
                                            },
                                            focusRequester = confirmFocus,
                                            upFocus = passphraseFocus,
                                            downFocus = includeSourcesFocus,
                                            previousFocus = passphraseFocus,
                                            nextFocus = includeSourcesFocus,
                                        )
                                    }

                                    if (hasMismatch) {
                                        BackupErrorText(
                                            text = stringResource(R.string.livetv_tv_backup_passphrase_mismatch),
                                        )
                                    }

                                    BackupWarningBanner(
                                        messages = listOf(
                                            stringResource(R.string.livetv_tv_backup_passphrase_warning),
                                        ),
                                    )

                                    LiveTvSettingsToggleRow(
                                        label = stringResource(R.string.livetv_tv_backup_include_sources),
                                        checked = includeSources,
                                        onCheckedChange = {
                                            includeSources = it
                                            configureError = null
                                        },
                                        onText = onText,
                                        offText = offText,
                                        focusRequester = includeSourcesFocus,
                                        maxWidth = Dp.Unspecified,
                                        modifier = Modifier.focusProperties {
                                            up = confirmFocus
                                            down = createFocus
                                            previous = confirmFocus
                                            next = createFocus
                                        },
                                    )

                                    LiveTvSettingsFooterText(
                                        text = stringResource(R.string.livetv_tv_backup_include_sources_help),
                                        maxWidth = Dp.Unspecified,
                                    )

                                    configureError?.let { msg ->
                                        BackupErrorText(text = msg)
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .liveTvImeAwareFieldContext(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_create_action),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = ::startCreateBackup,
                                        modifier = Modifier
                                            .focusRequester(createFocus)
                                            .focusProperties {
                                                up = includeSourcesFocus
                                                right = cancelFocus
                                                previous = includeSourcesFocus
                                                next = cancelFocus
                                            },
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_cancel),
                                        style = LiveTvDialogActionStyle.Default,
                                        onClick = onDismiss,
                                        modifier = Modifier
                                            .focusRequester(cancelFocus)
                                            .focusProperties {
                                                up = includeSourcesFocus
                                                left = createFocus
                                                previous = createFocus
                                            },
                                    )
                                }
                            }

                            is CreateBackupStep.Loading -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_create_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 20.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    LiveTvSpinner(size = 36.dp)
                                    Text(
                                        text = stringResource(
                                            when (current.phase) {
                                                CreateLoadingPhase.Encrypting -> R.string.livetv_tv_backup_creating
                                                CreateLoadingPhase.Uploading -> R.string.livetv_tv_backup_uploading_relay
                                            },
                                        ),
                                        style = LiveTvType.dialogBody(),
                                        color = LiveTvColors.Paper,
                                    )
                                }
                            }

                            is CreateBackupStep.TooLarge -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_too_large_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.livetv_tv_backup_summary_size,
                                            formatByteSize(current.backupResult.blob.size),
                                        ),
                                        style = LiveTvType.rowDetail(),
                                        color = LiveTvColors.SecondaryText,
                                    )
                                }

                                BackupWarningBanner(
                                    messages = listOf(
                                        stringResource(R.string.livetv_tv_backup_too_large_message),
                                    ),
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_done),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = onDismiss,
                                        modifier = Modifier
                                            .focusRequester(tooLargeDoneFocus)
                                            .focusProperties {
                                                right = tooLargeBackFocus
                                                next = tooLargeBackFocus
                                            }
                                            .onFocusChanged { tooLargeDoneHasFocus = it.hasFocus },
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_back),
                                        style = LiveTvDialogActionStyle.Default,
                                        onClick = {
                                            configureError = null
                                            step = CreateBackupStep.Configure
                                        },
                                        modifier = Modifier
                                            .focusRequester(tooLargeBackFocus)
                                            .focusProperties {
                                                left = tooLargeDoneFocus
                                                previous = tooLargeDoneFocus
                                            },
                                    )
                                }
                            }

                            is CreateBackupStep.UploadError -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_upload_error_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                }

                                BackupErrorText(text = current.message)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_try_again),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = { uploadBackup(current.backupResult) },
                                        modifier = Modifier
                                            .focusRequester(uploadRetryFocus)
                                            .focusProperties {
                                                right = uploadCancelFocus
                                                next = uploadCancelFocus
                                            }
                                            .onFocusChanged { uploadRetryHasFocus = it.hasFocus },
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_cancel),
                                        style = LiveTvDialogActionStyle.Default,
                                        onClick = onDismiss,
                                        modifier = Modifier
                                            .focusRequester(uploadCancelFocus)
                                            .focusProperties {
                                                left = uploadRetryFocus
                                                previous = uploadRetryFocus
                                            },
                                    )
                                }
                            }

                            is CreateBackupStep.Result -> {
                                val upload = current.upload
                                val summary = current.backupResult.summary
                                val resultScrollState = rememberScrollState()
                                var nowSeconds by remember(upload.expiresAtEpochSeconds) {
                                    mutableLongStateOf(System.currentTimeMillis() / 1000L)
                                }
                                LaunchedEffect(upload.expiresAtEpochSeconds) {
                                    while (nowSeconds < upload.expiresAtEpochSeconds) {
                                        delay(1_000L)
                                        nowSeconds = System.currentTimeMillis() / 1000L
                                    }
                                }
                                val remainingSeconds = (upload.expiresAtEpochSeconds - nowSeconds).coerceAtLeast(0L)
                                val qrImage = remember(upload.formattedCode) {
                                    runCatching {
                                        qrBitmap(upload.formattedCode, BACKUP_QR_BITMAP_SIZE_PX).asImageBitmap()
                                    }.getOrNull()
                                }
                                val qrCd = stringResource(R.string.livetv_tv_backup_qr_cd, upload.formattedCode)

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_relay_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_relay_subtitle),
                                        style = LiveTvType.dialogBody(),
                                    )
                                }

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
                                                text = stringResource(R.string.livetv_tv_backup_relay_code_label)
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
                                                    text = upload.formattedCode,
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
                                                            R.string.livetv_tv_backup_relay_expires_in,
                                                            formatRemainingDuration(remainingSeconds),
                                                        )
                                                    } else {
                                                        stringResource(R.string.livetv_tv_backup_relay_expired)
                                                    },
                                                    style = LiveTvType.time(),
                                                    color = LiveTvColors.SecondaryText,
                                                )
                                                Text(
                                                    text = stringResource(
                                                        R.string.livetv_tv_backup_relay_max_uses,
                                                        upload.maxRedemptions,
                                                    ),
                                                    style = LiveTvType.time(),
                                                    color = LiveTvColors.SecondaryText,
                                                )
                                            }
                                            Text(
                                                text = stringResource(
                                                    R.string.livetv_tv_backup_summary_size,
                                                    formatByteSize(current.backupResult.blob.size),
                                                ),
                                                style = LiveTvType.rowDetail(),
                                                color = LiveTvColors.SecondaryText,
                                            )
                                            if (summary.includedSourceCount > 0) {
                                                Text(
                                                    text = pluralStringResource(
                                                        R.plurals.livetv_tv_backup_summary_sources,
                                                        summary.includedSourceCount,
                                                        summary.includedSourceCount,
                                                    ),
                                                    style = LiveTvType.rowDetail(),
                                                    color = LiveTvColors.SecondaryText,
                                                )
                                            }
                                        }
                                    }

                                    val notices = buildList {
                                        if (summary.skippedLocalFileCount > 0) {
                                            add(
                                                pluralStringResource(
                                                    R.plurals.livetv_tv_backup_skipped_local_files,
                                                    summary.skippedLocalFileCount,
                                                    summary.skippedLocalFileCount,
                                                ),
                                            )
                                        }
                                        if (summary.truncatedSourceCount > 0) {
                                            add(
                                                pluralStringResource(
                                                    R.plurals.livetv_tv_backup_truncated_sources,
                                                    summary.truncatedSourceCount,
                                                    summary.truncatedSourceCount,
                                                ),
                                            )
                                        }
                                        if (summary.skippedGatewayChannelOrder) {
                                            add(stringResource(R.string.livetv_tv_backup_skipped_gateway_order))
                                        }
                                    }
                                    if (notices.isNotEmpty()) {
                                        BackupWarningBanner(messages = notices)
                                    }

                                    LiveTvSettingsFooterText(
                                        text = stringResource(R.string.livetv_tv_backup_relay_note),
                                        maxWidth = Dp.Unspecified,
                                    )

                                    revokeError?.let { msg ->
                                        BackupErrorText(text = msg)
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_done),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = { if (!isRevoking) onDismiss() },
                                        modifier = Modifier
                                            .alpha(if (isRevoking) 0.4f else 1f)
                                            .then(if (isRevoking) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(resultDoneFocus)
                                            .focusProperties {
                                                right = resultRevokeFocus
                                                next = resultRevokeFocus
                                            }
                                            .onFocusChanged { resultDoneHasFocus = it.hasFocus },
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(
                                            if (isRevoking) {
                                                R.string.livetv_tv_backup_relay_revoking
                                            } else {
                                                R.string.livetv_tv_backup_relay_revoke
                                            },
                                        ),
                                        style = LiveTvDialogActionStyle.Destructive,
                                        onClick = {
                                            if (isRevoking) return@LiveTvDialogButton
                                            isRevoking = true
                                            revokeError = null
                                            scope.launch {
                                                try {
                                                    when (relay.delete(upload.lookupId, upload.deleteToken)) {
                                                        is ConfigTransferResult.Success,
                                                        ConfigTransferResult.NotFound,
                                                        -> {
                                                            step = CreateBackupStep.Revoked
                                                        }

                                                        is ConfigTransferResult.RateLimited -> {
                                                            revokeError = resources.getString(
                                                                R.string.livetv_tv_backup_relay_error_rate_limited,
                                                            )
                                                        }

                                                        is ConfigTransferResult.NetworkError -> {
                                                            revokeError = resources.getString(
                                                                R.string.livetv_tv_backup_relay_error_network,
                                                            )
                                                        }

                                                        else -> {
                                                            revokeError = resources.getString(
                                                                R.string.livetv_tv_backup_relay_error_revoke_failed,
                                                            )
                                                        }
                                                    }
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    revokeError = resources.getString(
                                                        R.string.livetv_tv_backup_relay_error_revoke_failed,
                                                    )
                                                } finally {
                                                    isRevoking = false
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .alpha(if (isRevoking) 0.4f else 1f)
                                            .then(if (isRevoking) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(resultRevokeFocus)
                                            .focusProperties {
                                                left = resultDoneFocus
                                                previous = resultDoneFocus
                                            },
                                    )
                                }
                            }

                            CreateBackupStep.Revoked -> {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_relay_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.livetv_tv_backup_relay_revoked_message),
                                    style = LiveTvType.dialogBody(),
                                    color = LiveTvColors.Paper,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_done),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = onDismiss,
                                        modifier = Modifier
                                            .focusRequester(revokedDoneFocus)
                                            .onFocusChanged { revokedDoneHasFocus = it.hasFocus },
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

/**
 * TV dialog for redeeming an encrypted backup from the transfer relay by split code (always free),
 * decrypting it with the user's passphrase, previewing each section with toggles, restoring, and
 * displaying a summary of what was applied.
 */
@Composable
fun TvRestoreBackupFromCodeDialog(
    repository: BackupRepository,
    relay: BackupRelay,
    onRestored: (RestoreSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf<RestoreDialogStep>(RestoreDialogStep.EnterCode) }
    var codeInput by rememberSaveable { mutableStateOf("") }
    var isDownloading by remember { mutableStateOf(false) }
    var codeError by remember { mutableStateOf<String?>(null) }

    var passphrase by remember { mutableStateOf("") }
    var isUnlocking by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var applyServer by remember { mutableStateOf(true) }
    var applyPrefs by remember { mutableStateOf(true) }
    var applySources by remember { mutableStateOf(true) }
    var applyHidden by remember { mutableStateOf(true) }
    var applyFavorites by remember { mutableStateOf(true) }
    var applyChannelOrder by remember { mutableStateOf(true) }
    var applyFavoriteLists by remember { mutableStateOf(true) }
    var applyGuideCustomization by remember { mutableStateOf(true) }
    var isRestoring by remember { mutableStateOf(false) }
    var restoreError by remember { mutableStateOf<String?>(null) }

    val codeFocus = remember { FocusRequester() }
    val downloadFocus = remember { FocusRequester() }
    val codeCancelFocus = remember { FocusRequester() }
    var codeFieldHasFocus by remember { mutableStateOf(false) }

    val unlockPassphraseFocus = remember { FocusRequester() }
    val unlockFocus = remember { FocusRequester() }
    val changeCodeFocus = remember { FocusRequester() }
    var unlockPassphraseHasFocus by remember { mutableStateOf(false) }

    val firstPreviewFocus = remember { FocusRequester() }
    val restoreConfirmFocus = remember { FocusRequester() }
    val previewCancelFocus = remember { FocusRequester() }
    var firstPreviewHasFocus by remember { mutableStateOf(false) }

    val restoredDoneFocus = remember { FocusRequester() }
    var restoredDoneHasFocus by remember { mutableStateOf(false) }

    val isBusy = isDownloading || isUnlocking || isRestoring

    val handleBack = {
        if (!isBusy) {
            when (val current = step) {
                RestoreDialogStep.EnterCode,
                is RestoreDialogStep.Restored,
                -> onDismiss()

                is RestoreDialogStep.EnterPassphrase -> {
                    passphrase = ""
                    unlockError = null
                    codeError = null
                    step = RestoreDialogStep.EnterCode
                }

                is RestoreDialogStep.Preview -> {
                    restoreError = null
                    step = RestoreDialogStep.EnterPassphrase(current.blob)
                }
            }
        }
    }
    BackHandler(enabled = !isBusy, onBack = handleBack)

    fun startDownload() {
        if (isDownloading) return
        codeError = null
        isDownloading = true
        val rawCode = codeInput
        scope.launch {
            try {
                when (val outcome = relay.download(rawCode)) {
                    is BackupRelayDownloadOutcome.Success -> {
                        val blob = outcome.result.blob
                        when (val headerCheck = repository.previewRestore(blob, "")) {
                            is BackupPreviewOutcome.UnsupportedVersion -> {
                                codeError = resources.getString(
                                    R.string.livetv_tv_backup_error_unsupported_version,
                                    headerCheck.version,
                                )
                            }

                            is BackupPreviewOutcome.Corrupt -> {
                                codeError = resources.getString(R.string.livetv_tv_backup_error_corrupt)
                            }

                            else -> {
                                passphrase = ""
                                unlockError = null
                                step = RestoreDialogStep.EnterPassphrase(blob = blob)
                            }
                        }
                    }

                    else -> {
                        codeError = formatRelayDownloadError(context, outcome)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                codeError = resources.getString(R.string.livetv_tv_backup_relay_error_unavailable)
            } finally {
                isDownloading = false
            }
        }
    }

    fun startUnlock(blob: ByteArray) {
        if (isUnlocking) return
        unlockError = null
        isUnlocking = true
        val enteredPassphrase = passphrase
        scope.launch {
            try {
                when (val outcome = repository.previewRestore(blob, enteredPassphrase)) {
                    is BackupPreviewOutcome.Success -> {
                        val preview = outcome.preview
                        applyServer = preview.payload.siloServer != null
                        applyPrefs = preview.payload.liveTvPrefs != null
                        applySources = !preview.payload.m3uSources.isNullOrEmpty()
                        applyHidden = preview.hiddenCount > 0
                        applyFavorites = preview.favoriteSourceCount > 0
                        applyChannelOrder = preview.channelOrderSourceCount > 0
                        applyFavoriteLists = preview.favoriteListCount > 0
                        applyGuideCustomization = preview.payload.hasGuide
                        restoreError = null
                        step = RestoreDialogStep.Preview(
                            blob = blob,
                            passphrase = enteredPassphrase,
                            preview = preview,
                        )
                    }

                    else -> {
                        unlockError = formatPreviewError(context, outcome)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unlockError = resources.getString(R.string.livetv_tv_backup_error_restore_failed)
            } finally {
                isUnlocking = false
            }
        }
    }

    val onText = stringResource(R.string.livetv_settings_value_on)
    val offText = stringResource(R.string.livetv_settings_value_off)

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
                    RestoreDialogStep.EnterCode -> requestBackupFocus(codeFocus) { codeFieldHasFocus }
                    is RestoreDialogStep.EnterPassphrase ->
                        requestBackupFocus(unlockPassphraseFocus) { unlockPassphraseHasFocus }
                    is RestoreDialogStep.Preview -> requestBackupFocus(firstPreviewFocus) { firstPreviewHasFocus }
                    is RestoreDialogStep.Restored -> requestBackupFocus(restoredDoneFocus) { restoredDoneHasFocus }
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
                        when (val current = step) {
                            RestoreDialogStep.EnterCode -> {
                                val enterScrollState = rememberScrollState()
                                val codeLabel = stringResource(R.string.livetv_tv_backup_code_label)

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_restore_code_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_restore_code_subtitle),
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
                                            onValueChange = { raw ->
                                                if (isDownloading) return@LiveTvTextField
                                                codeInput = raw
                                                    .replace("\n", "")
                                                    .replace("\r", "")
                                                    .uppercase(Locale.ROOT)
                                                    .take(MAX_CODE_INPUT_CHARS)
                                                codeError = null
                                            },
                                            hint = stringResource(R.string.livetv_tv_backup_code_hint),
                                            fieldDescription = codeLabel,
                                            leadingIcon = Icons.Outlined.QrCode2,
                                            isError = codeError != null,
                                            keyboardType = KeyboardType.Ascii,
                                            imeAction = ImeAction.Done,
                                            onImeAction = {
                                                if (isDownloading) return@LiveTvTextField
                                                if (codeInput.isNotBlank()) {
                                                    startDownload()
                                                } else {
                                                    runCatching { downloadFocus.requestFocus() }
                                                }
                                            },
                                            focusRequester = codeFocus,
                                            downFocus = downloadFocus,
                                            nextFocus = downloadFocus,
                                            modifier = Modifier
                                                .alpha(if (isDownloading) 0.4f else 1f)
                                                .then(if (isDownloading) Modifier.semantics { disabled() } else Modifier)
                                                .onFocusChanged { codeFieldHasFocus = it.hasFocus },
                                        )
                                    }

                                    LiveTvSettingsFooterText(
                                        text = stringResource(R.string.livetv_tv_backup_code_help),
                                        maxWidth = Dp.Unspecified,
                                    )

                                    if (isDownloading) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            modifier = Modifier.padding(top = 4.dp),
                                        ) {
                                            LiveTvSpinner(size = 24.dp)
                                            Text(
                                                text = stringResource(R.string.livetv_tv_backup_code_downloading),
                                                style = LiveTvType.dialogBody(),
                                                color = LiveTvColors.Paper,
                                            )
                                        }
                                    }

                                    codeError?.let { msg ->
                                        BackupErrorText(text = msg)
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .liveTvImeAwareFieldContext(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_code_download_action),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = ::startDownload,
                                        modifier = Modifier
                                            .alpha(if (isDownloading) 0.4f else 1f)
                                            .then(if (isDownloading) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(downloadFocus)
                                            .focusProperties {
                                                up = codeFocus
                                                right = codeCancelFocus
                                                previous = codeFocus
                                                next = codeCancelFocus
                                            },
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_cancel),
                                        style = LiveTvDialogActionStyle.Default,
                                        onClick = handleBack,
                                        modifier = Modifier
                                            .alpha(if (isDownloading) 0.4f else 1f)
                                            .then(if (isDownloading) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(codeCancelFocus)
                                            .focusProperties {
                                                up = codeFocus
                                                left = downloadFocus
                                                previous = downloadFocus
                                            },
                                    )
                                }
                            }

                            is RestoreDialogStep.EnterPassphrase -> {
                                val unlockScrollState = rememberScrollState()
                                val passphraseLabel = stringResource(R.string.livetv_tv_backup_unlock_passphrase_label)
                                val formattedSize = remember(current.blob.size) { formatByteSize(current.blob.size) }

                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_unlock_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_unlock_subtitle),
                                        style = LiveTvType.dialogBody(),
                                    )
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .verticalScroll(unlockScrollState),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    BackupInfoBanner(
                                        text = stringResource(
                                            R.string.livetv_tv_backup_unlock_code_label,
                                            formattedSize,
                                        ),
                                    )

                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 4.dp)
                                            .liveTvImeAwareFieldContext(),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = passphraseLabel.liveTvDisplayUppercase(),
                                            style = LiveTvType.groupHeader(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                        LiveTvTextField(
                                            value = passphrase,
                                            onValueChange = {
                                                if (isUnlocking) return@LiveTvTextField
                                                passphrase = it
                                                unlockError = null
                                            },
                                            hint = stringResource(R.string.livetv_tv_backup_unlock_passphrase_hint),
                                            fieldDescription = passphraseLabel,
                                            leadingIcon = Icons.Outlined.Lock,
                                            maskInput = true,
                                            isError = unlockError != null,
                                            imeAction = ImeAction.Done,
                                            onImeAction = {
                                                if (isUnlocking) return@LiveTvTextField
                                                if (passphrase.isNotEmpty()) {
                                                    startUnlock(current.blob)
                                                } else {
                                                    runCatching { unlockFocus.requestFocus() }
                                                }
                                            },
                                            focusRequester = unlockPassphraseFocus,
                                            downFocus = unlockFocus,
                                            nextFocus = unlockFocus,
                                            modifier = Modifier
                                                .alpha(if (isUnlocking) 0.4f else 1f)
                                                .then(if (isUnlocking) Modifier.semantics { disabled() } else Modifier)
                                                .onFocusChanged {
                                                    unlockPassphraseHasFocus = it.hasFocus
                                                },
                                        )
                                    }

                                    LiveTvSettingsFooterText(
                                        text = stringResource(R.string.livetv_tv_backup_unlock_passphrase_help),
                                        maxWidth = Dp.Unspecified,
                                    )

                                    if (isUnlocking) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            modifier = Modifier.padding(top = 4.dp),
                                        ) {
                                            LiveTvSpinner(size = 24.dp)
                                            Text(
                                                text = stringResource(R.string.livetv_tv_backup_unlocking),
                                                style = LiveTvType.dialogBody(),
                                                color = LiveTvColors.Paper,
                                            )
                                        }
                                    }

                                    unlockError?.let { msg ->
                                        BackupErrorText(text = msg)
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .liveTvImeAwareFieldContext(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_unlock_action),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = { startUnlock(current.blob) },
                                        modifier = Modifier
                                            .alpha(if (isUnlocking) 0.4f else 1f)
                                            .then(if (isUnlocking) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(unlockFocus)
                                            .focusProperties {
                                                up = unlockPassphraseFocus
                                                right = changeCodeFocus
                                                previous = unlockPassphraseFocus
                                                next = changeCodeFocus
                                            },
                                    )
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_use_different_code),
                                        style = LiveTvDialogActionStyle.Default,
                                        onClick = {
                                            if (isUnlocking) return@LiveTvDialogButton
                                            passphrase = ""
                                            unlockError = null
                                            codeError = null
                                            step = RestoreDialogStep.EnterCode
                                        },
                                        modifier = Modifier
                                            .alpha(if (isUnlocking) 0.4f else 1f)
                                            .then(if (isUnlocking) Modifier.semantics { disabled() } else Modifier)
                                            .focusRequester(changeCodeFocus)
                                            .focusProperties {
                                                up = unlockPassphraseFocus
                                                left = unlockFocus
                                                previous = unlockFocus
                                            },
                                    )
                                }
                            }

                            is RestoreDialogStep.Preview -> {
                                val preview = current.preview
                                val payload = preview.payload
                                val sources = payload.m3uSources.orEmpty()
                                val previewScrollState = rememberScrollState()
                                val favoriteChannelTotal = remember(payload.favorites) {
                                    payload.favorites.orEmpty().sumOf { it.channelKeys.size }
                                }
                                val favoriteListItemTotal = remember(payload.favoriteLists) {
                                    payload.favoriteLists.orEmpty().sumOf { list ->
                                        list.sources.sumOf { it.channelKeys.size }
                                    }
                                }
                                val hasGuideSection = payload.hasGuide
                                val hasAnySection = payload.siloServer != null ||
                                    payload.liveTvPrefs != null ||
                                    sources.isNotEmpty() ||
                                    preview.hiddenCount > 0 ||
                                    preview.favoriteSourceCount > 0 ||
                                    preview.channelOrderSourceCount > 0 ||
                                    preview.favoriteListCount > 0 ||
                                    hasGuideSection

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
                                        text = stringResource(R.string.livetv_tv_backup_preview_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                    Text(
                                        text = stringResource(R.string.livetv_tv_backup_preview_subtitle),
                                        style = LiveTvType.paneSubtitle(),
                                    )
                                    if (payload.createdAtEpochMs > 0L) {
                                        val createdFormatted = remember(payload.createdAtEpochMs) {
                                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                                .format(Date(payload.createdAtEpochMs))
                                        }
                                        Text(
                                            text = stringResource(
                                                R.string.livetv_tv_backup_preview_created,
                                                createdFormatted,
                                            ),
                                            style = LiveTvType.rowDetail(),
                                            color = LiveTvColors.SecondaryText,
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .verticalScroll(previewScrollState),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (preview.warnings.isNotEmpty()) {
                                        BackupWarningBanner(
                                            header = stringResource(R.string.livetv_tv_backup_preview_warnings_title),
                                            messages = preview.warnings,
                                        )
                                    }

                                    if (!hasAnySection) {
                                        BackupInfoBanner(
                                            text = stringResource(R.string.livetv_tv_backup_preview_empty),
                                        )
                                    } else {
                                        payload.siloServer?.let { server ->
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
                                                    text = stringResource(R.string.livetv_tv_backup_preview_server_header)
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
                                                            R.string.livetv_tv_backup_preview_server_name,
                                                            displayName,
                                                        ),
                                                        style = LiveTvType.rowDetail(),
                                                        color = LiveTvColors.SecondaryText,
                                                    )
                                                }
                                                preview.existingActiveServerUrl?.takeIf { it.isNotBlank() }?.let { existingUrl ->
                                                    Text(
                                                        text = stringResource(
                                                            R.string.livetv_tv_backup_preview_server_existing,
                                                            ConfigTransferValidator.extractDisplayOrigin(existingUrl),
                                                        ),
                                                        style = LiveTvType.footer(),
                                                        color = LiveTvColors.FooterText,
                                                    )
                                                }
                                            }

                                            LiveTvSettingsToggleRow(
                                                label = stringResource(R.string.livetv_tv_backup_preview_server_toggle),
                                                checked = applyServer,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applyServer = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                        }

                                        if (payload.liveTvPrefs != null) {
                                            LiveTvSettingsToggleRow(
                                                label = stringResource(R.string.livetv_tv_backup_preview_prefs_title),
                                                checked = applyPrefs,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applyPrefs = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                            LiveTvSettingsFooterText(
                                                text = stringResource(R.string.livetv_tv_backup_preview_prefs_desc),
                                                maxWidth = Dp.Unspecified,
                                            )
                                        }

                                        if (sources.isNotEmpty()) {
                                            val duplicateCount = sources.count {
                                                ConfigTransferValidator.normalizeUrl(it.playlistUrl) in
                                                    preview.duplicateSourceUrls
                                            }
                                            LiveTvSettingsToggleRow(
                                                label = pluralStringResource(
                                                    R.plurals.livetv_tv_backup_preview_sources_title,
                                                    sources.size,
                                                    sources.size,
                                                ),
                                                checked = applySources,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applySources = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                            sources.forEach { source ->
                                                val sourceOrigin = remember(source.playlistUrl) {
                                                    ConfigTransferValidator.extractDisplayOrigin(source.playlistUrl)
                                                }
                                                LiveTvSettingsFooterText(
                                                    text = "${source.label} · $sourceOrigin",
                                                    maxWidth = Dp.Unspecified,
                                                )
                                            }
                                            if (duplicateCount > 0) {
                                                LiveTvSettingsFooterText(
                                                    text = pluralStringResource(
                                                        R.plurals.livetv_tv_backup_preview_sources_duplicates,
                                                        duplicateCount,
                                                        duplicateCount,
                                                    ),
                                                    color = LiveTvColors.WarningAmber,
                                                    maxWidth = Dp.Unspecified,
                                                )
                                            }
                                        }

                                        if (preview.hiddenCount > 0) {
                                            LiveTvSettingsToggleRow(
                                                label = pluralStringResource(
                                                    R.plurals.livetv_tv_backup_preview_hidden_title,
                                                    preview.hiddenCount,
                                                    preview.hiddenCount,
                                                ),
                                                checked = applyHidden,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applyHidden = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                        }

                                        if (preview.favoriteSourceCount > 0) {
                                            LiveTvSettingsToggleRow(
                                                label = pluralStringResource(
                                                    R.plurals.livetv_tv_backup_preview_favorites_title,
                                                    favoriteChannelTotal,
                                                    favoriteChannelTotal,
                                                ),
                                                checked = applyFavorites,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applyFavorites = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                            LiveTvSettingsFooterText(
                                                text = pluralStringResource(
                                                    R.plurals.livetv_tv_backup_preview_favorites_sources_desc,
                                                    preview.favoriteSourceCount,
                                                    preview.favoriteSourceCount,
                                                ),
                                                maxWidth = Dp.Unspecified,
                                            )
                                        }

                                        if (preview.channelOrderSourceCount > 0) {
                                            LiveTvSettingsToggleRow(
                                                label = pluralStringResource(
                                                    R.plurals.livetv_tv_backup_preview_order_title,
                                                    preview.channelOrderSourceCount,
                                                    preview.channelOrderSourceCount,
                                                ),
                                                checked = applyChannelOrder,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applyChannelOrder = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                        }

                                        if (preview.favoriteListCount > 0) {
                                            LiveTvSettingsToggleRow(
                                                label = pluralStringResource(
                                                    R.plurals.livetv_tv_backup_preview_lists_title,
                                                    preview.favoriteListCount,
                                                    preview.favoriteListCount,
                                                ),
                                                checked = applyFavoriteLists,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applyFavoriteLists = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                            LiveTvSettingsFooterText(
                                                text = pluralStringResource(
                                                    R.plurals.livetv_tv_backup_preview_lists_items_desc,
                                                    favoriteListItemTotal,
                                                    favoriteListItemTotal,
                                                ),
                                                maxWidth = Dp.Unspecified,
                                            )
                                        }

                                        if (hasGuideSection) {
                                            LiveTvSettingsToggleRow(
                                                label = stringResource(R.string.livetv_tv_backup_preview_guide_title),
                                                checked = applyGuideCustomization,
                                                onCheckedChange = {
                                                    if (isRestoring) return@LiveTvSettingsToggleRow
                                                    applyGuideCustomization = it
                                                    restoreError = null
                                                },
                                                onText = onText,
                                                offText = offText,
                                                maxWidth = Dp.Unspecified,
                                                modifier = claimFirstFocusModifier()
                                                    .alpha(if (isRestoring) 0.4f else 1f)
                                                    .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier),
                                            )
                                        }

                                        LiveTvSettingsFooterText(
                                            text = stringResource(R.string.livetv_tv_backup_preview_merge_note),
                                            maxWidth = Dp.Unspecified,
                                        )
                                    }

                                    if (isRestoring) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            LiveTvSpinner(size = 24.dp)
                                            Text(
                                                text = stringResource(R.string.livetv_tv_backup_restoring),
                                                style = LiveTvType.dialogBody(),
                                                color = LiveTvColors.Paper,
                                            )
                                        }
                                    }

                                    restoreError?.let { msg ->
                                        BackupErrorText(text = msg)
                                    }
                                }

                                val hasAnySelection = (applyServer && payload.siloServer != null) ||
                                    (applyPrefs && payload.liveTvPrefs != null) ||
                                    (applySources && sources.isNotEmpty()) ||
                                    (applyHidden && preview.hiddenCount > 0) ||
                                    (applyFavorites && preview.favoriteSourceCount > 0) ||
                                    (applyChannelOrder && preview.channelOrderSourceCount > 0) ||
                                    (applyFavoriteLists && preview.favoriteListCount > 0) ||
                                    (applyGuideCustomization && hasGuideSection)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (!hasAnySection) {
                                        LiveTvDialogButton(
                                            label = stringResource(R.string.livetv_tv_backup_done),
                                            style = LiveTvDialogActionStyle.Primary,
                                            onClick = onDismiss,
                                            modifier = claimFirstFocusModifier(),
                                        )
                                    } else {
                                        LiveTvDialogButton(
                                            label = stringResource(
                                                if (isRestoring) {
                                                    R.string.livetv_tv_backup_restoring
                                                } else {
                                                    R.string.livetv_tv_backup_restore_confirm_action
                                                },
                                            ),
                                            style = LiveTvDialogActionStyle.Primary,
                                            onClick = {
                                                if (isRestoring) return@LiveTvDialogButton
                                                if (!hasAnySelection) {
                                                    restoreError = resources.getString(
                                                        R.string.livetv_tv_backup_preview_error_none_selected,
                                                    )
                                                    return@LiveTvDialogButton
                                                }
                                                restoreError = null
                                                isRestoring = true
                                                val options = RestoreOptions(
                                                    applySiloServer = applyServer,
                                                    applyLiveTvPrefs = applyPrefs,
                                                    selectedSourceIndices = if (applySources) null else emptySet(),
                                                    applyHidden = applyHidden,
                                                    applyFavorites = applyFavorites,
                                                    applyChannelOrder = applyChannelOrder,
                                                    applyFavoriteLists = applyFavoriteLists,
                                                    applyGuideCustomization = applyGuideCustomization,
                                                    allowWeakeningAdultFilter = false,
                                                    persistServerInRegistry = true,
                                                )
                                                scope.launch {
                                                    try {
                                                        when (
                                                            val outcome = repository.restore(
                                                                blob = current.blob,
                                                                passphrase = current.passphrase,
                                                                options = options,
                                                            )
                                                        ) {
                                                            is RestoreOutcome.Success -> {
                                                                passphrase = ""
                                                                step = RestoreDialogStep.Restored(outcome.summary)
                                                                onRestored(outcome.summary)
                                                            }

                                                            else -> {
                                                                restoreError = formatRestoreError(context, outcome)
                                                            }
                                                        }
                                                    } catch (cancelled: CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        restoreError = resources.getString(
                                                            R.string.livetv_tv_backup_error_restore_failed,
                                                        )
                                                    } finally {
                                                        isRestoring = false
                                                    }
                                                }
                                            },
                                            modifier = Modifier
                                                .alpha(if (isRestoring) 0.4f else 1f)
                                                .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier)
                                                .focusRequester(restoreConfirmFocus)
                                                .focusProperties {
                                                    right = previewCancelFocus
                                                    next = previewCancelFocus
                                                },
                                        )
                                        LiveTvDialogButton(
                                            label = stringResource(R.string.livetv_tv_backup_cancel),
                                            style = LiveTvDialogActionStyle.Default,
                                            onClick = { if (!isRestoring) onDismiss() },
                                            modifier = Modifier
                                                .alpha(if (isRestoring) 0.4f else 1f)
                                                .then(if (isRestoring) Modifier.semantics { disabled() } else Modifier)
                                                .focusRequester(previewCancelFocus)
                                                .focusProperties {
                                                    left = restoreConfirmFocus
                                                    previous = restoreConfirmFocus
                                                },
                                        )
                                    }
                                }
                            }

                            is RestoreDialogStep.Restored -> {
                                val summary = current.summary
                                val summaryScrollState = rememberScrollState()
                                val hadAnyApplied = summary.appliedServerUrl != null ||
                                    summary.appliedPrefs ||
                                    summary.insertedSources.isNotEmpty() ||
                                    summary.skippedDuplicateSourceCount > 0 ||
                                    summary.preservedAdultFilterCount > 0 ||
                                    summary.appliedHiddenCount > 0 ||
                                    summary.appliedFavoritesSourceCount > 0 ||
                                    summary.appliedChannelOrderSourceCount > 0 ||
                                    summary.appliedFavoriteListCount > 0 ||
                                    summary.appliedGuideCustomization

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
                                        text = stringResource(R.string.livetv_tv_backup_restored_title),
                                        style = LiveTvType.confirmTitle(),
                                    )
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                        .verticalScroll(summaryScrollState)
                                        .clip(LiveTvShapes.CellShape)
                                        .background(LiveTvColors.RowRest)
                                        .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.CellShape)
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    summary.appliedServerUrl?.let { url ->
                                        BackupSummaryLine(
                                            text = stringResource(
                                                R.string.livetv_tv_backup_restored_server,
                                                ConfigTransferValidator.extractDisplayOrigin(url),
                                            ),
                                        )
                                    }
                                    if (summary.appliedPrefs) {
                                        BackupSummaryLine(
                                            text = stringResource(R.string.livetv_tv_backup_restored_prefs),
                                        )
                                    }
                                    if (summary.insertedSources.isNotEmpty()) {
                                        BackupSummaryLine(
                                            text = pluralStringResource(
                                                R.plurals.livetv_tv_backup_restored_sources,
                                                summary.insertedSources.size,
                                                summary.insertedSources.size,
                                            ),
                                        )
                                    }
                                    if (summary.skippedDuplicateSourceCount > 0) {
                                        BackupSummaryLine(
                                            text = pluralStringResource(
                                                R.plurals.livetv_tv_backup_restored_duplicates,
                                                summary.skippedDuplicateSourceCount,
                                                summary.skippedDuplicateSourceCount,
                                            ),
                                        )
                                    }
                                    if (summary.preservedAdultFilterCount > 0) {
                                        BackupSummaryLine(
                                            text = pluralStringResource(
                                                R.plurals.livetv_tv_backup_restored_adult_preserved,
                                                summary.preservedAdultFilterCount,
                                                summary.preservedAdultFilterCount,
                                            ),
                                        )
                                    }
                                    if (summary.appliedHiddenCount > 0) {
                                        BackupSummaryLine(
                                            text = pluralStringResource(
                                                R.plurals.livetv_tv_backup_restored_hidden,
                                                summary.appliedHiddenCount,
                                                summary.appliedHiddenCount,
                                            ),
                                        )
                                    }
                                    if (summary.appliedFavoritesSourceCount > 0) {
                                        BackupSummaryLine(
                                            text = pluralStringResource(
                                                R.plurals.livetv_tv_backup_restored_favorites,
                                                summary.appliedFavoritesSourceCount,
                                                summary.appliedFavoritesSourceCount,
                                            ),
                                        )
                                    }
                                    if (summary.appliedChannelOrderSourceCount > 0) {
                                        BackupSummaryLine(
                                            text = pluralStringResource(
                                                R.plurals.livetv_tv_backup_restored_order,
                                                summary.appliedChannelOrderSourceCount,
                                                summary.appliedChannelOrderSourceCount,
                                            ),
                                        )
                                    }
                                    if (summary.appliedFavoriteListCount > 0) {
                                        BackupSummaryLine(
                                            text = pluralStringResource(
                                                R.plurals.livetv_tv_backup_restored_lists,
                                                summary.appliedFavoriteListCount,
                                                summary.appliedFavoriteListCount,
                                                summary.appliedFavoriteListItemCount,
                                            ),
                                        )
                                    }
                                    if (summary.appliedGuideCustomization) {
                                        BackupSummaryLine(
                                            text = stringResource(R.string.livetv_tv_backup_restored_guide),
                                        )
                                    }
                                    if (!hadAnyApplied) {
                                        BackupSummaryLine(
                                            text = stringResource(R.string.livetv_tv_backup_restored_no_changes),
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiveTvDialogButton(
                                        label = stringResource(R.string.livetv_tv_backup_done),
                                        style = LiveTvDialogActionStyle.Primary,
                                        onClick = onDismiss,
                                        modifier = Modifier
                                            .focusRequester(restoredDoneFocus)
                                            .onFocusChanged { restoredDoneHasFocus = it.hasFocus },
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
private fun BackupSummaryLine(text: String) {
    Text(
        text = "• $text",
        style = LiveTvType.dialogBody(),
        color = LiveTvColors.Paper,
    )
}

@Composable
private fun BackupInfoBanner(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(LiveTvShapes.CellShape)
            .background(LiveTvColors.RowRest)
            .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.CellShape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = LiveTvType.rowDetail(),
            color = LiveTvColors.Paper,
        )
    }
}

@Composable
private fun BackupWarningBanner(
    messages: List<String>,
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
        messages.forEach { message ->
            Text(
                text = if (!header.isNullOrBlank()) "• $message" else message,
                style = LiveTvType.rowDetail(),
                color = if (header.isNullOrBlank()) LiveTvColors.WarningAmber else LiveTvColors.Paper,
            )
        }
    }
}

@Composable
private fun BackupErrorText(text: String) {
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

private fun formatByteSize(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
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

private fun formatPreviewError(
    context: Context,
    outcome: BackupPreviewOutcome,
): String = when (outcome) {
    is BackupPreviewOutcome.Success -> ""
    BackupPreviewOutcome.WrongPassphrase ->
        context.getString(R.string.livetv_tv_backup_error_wrong_passphrase)
    is BackupPreviewOutcome.UnsupportedVersion ->
        context.getString(R.string.livetv_tv_backup_error_unsupported_version, outcome.version)
    is BackupPreviewOutcome.Corrupt ->
        context.getString(R.string.livetv_tv_backup_error_corrupt)
    is BackupPreviewOutcome.ValidationFailed ->
        context.getString(
            R.string.livetv_tv_backup_error_validation,
            outcome.errors.firstOrNull().orEmpty(),
        )
}

private fun formatRestoreError(
    context: Context,
    outcome: RestoreOutcome,
): String = when (outcome) {
    is RestoreOutcome.Success -> ""
    RestoreOutcome.WrongPassphrase ->
        context.getString(R.string.livetv_tv_backup_error_wrong_passphrase)
    is RestoreOutcome.UnsupportedVersion ->
        context.getString(R.string.livetv_tv_backup_error_unsupported_version, outcome.version)
    is RestoreOutcome.Corrupt ->
        context.getString(R.string.livetv_tv_backup_error_corrupt)
    is RestoreOutcome.ValidationFailed ->
        context.getString(
            R.string.livetv_tv_backup_error_validation,
            outcome.errors.firstOrNull().orEmpty(),
        )
}

private fun formatRelayUploadError(
    context: Context,
    outcome: BackupRelayUploadOutcome,
): String = when (outcome) {
    is BackupRelayUploadOutcome.Success -> ""
    BackupRelayUploadOutcome.InvalidBlob ->
        context.getString(R.string.livetv_tv_backup_error_corrupt)
    BackupRelayUploadOutcome.TooLarge ->
        context.getString(R.string.livetv_tv_backup_too_large_message)
    BackupRelayUploadOutcome.CollisionExhausted ->
        context.getString(R.string.livetv_tv_backup_relay_error_collision)
    is BackupRelayUploadOutcome.RateLimited -> {
        val retryAfter = outcome.retryAfterSeconds
        if (retryAfter != null && retryAfter > 0L) {
            context.getString(R.string.livetv_tv_backup_relay_error_rate_limited_seconds, retryAfter)
        } else {
            context.getString(R.string.livetv_tv_backup_relay_error_rate_limited)
        }
    }
    is BackupRelayUploadOutcome.InvalidRequest ->
        context.getString(R.string.livetv_tv_backup_relay_error_invalid_request, outcome.status)
    BackupRelayUploadOutcome.ServerUnavailable ->
        context.getString(R.string.livetv_tv_backup_relay_error_unavailable)
    BackupRelayUploadOutcome.NetworkError ->
        context.getString(R.string.livetv_tv_backup_relay_error_network)
}

private fun formatRelayDownloadError(
    context: Context,
    outcome: BackupRelayDownloadOutcome,
): String = when (outcome) {
    is BackupRelayDownloadOutcome.Success -> ""
    BackupRelayDownloadOutcome.InvalidCode ->
        context.getString(R.string.livetv_tv_backup_relay_error_invalid_code)
    BackupRelayDownloadOutcome.NotFound ->
        context.getString(R.string.livetv_tv_backup_relay_error_not_found)
    BackupRelayDownloadOutcome.DecryptionFailed ->
        context.getString(R.string.livetv_tv_backup_relay_error_decrypt)
    BackupRelayDownloadOutcome.NotABackup ->
        context.getString(R.string.livetv_tv_backup_relay_error_not_a_backup)
    is BackupRelayDownloadOutcome.RateLimited -> {
        val retryAfter = outcome.retryAfterSeconds
        if (retryAfter != null && retryAfter > 0L) {
            context.getString(R.string.livetv_tv_backup_relay_error_rate_limited_seconds, retryAfter)
        } else {
            context.getString(R.string.livetv_tv_backup_relay_error_rate_limited)
        }
    }
    BackupRelayDownloadOutcome.ServerUnavailable ->
        context.getString(R.string.livetv_tv_backup_relay_error_unavailable)
    BackupRelayDownloadOutcome.NetworkError ->
        context.getString(R.string.livetv_tv_backup_relay_error_network)
}

private suspend fun requestBackupFocus(
    focusRequester: FocusRequester,
    isFocused: () -> Boolean,
) {
    requestFocusWhenAttached(stopWhen = isFocused) { focusRequester }
}
