// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.backup

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.backup.BackupPreview
import app.grainwave.livetv.backup.BackupPreviewOutcome
import app.grainwave.livetv.backup.BackupRelay
import app.grainwave.livetv.backup.BackupRelayDownloadOutcome
import app.grainwave.livetv.backup.BackupRelayUploadOutcome
import app.grainwave.livetv.backup.BackupRelayUploadResult
import app.grainwave.livetv.backup.BackupRepository
import app.grainwave.livetv.backup.BackupResult
import app.grainwave.livetv.backup.BackupSummary
import app.grainwave.livetv.backup.BackupValidator
import app.grainwave.livetv.backup.RestoreOptions
import app.grainwave.livetv.backup.RestoreOutcome
import app.grainwave.livetv.backup.RestoreSummary
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.transfer.TransferQrCode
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
import app.grainwave.livetv.transfer.ConfigTransferResult
import app.grainwave.livetv.transfer.ConfigTransferValidator
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MIN_PASSPHRASE_LENGTH = 8
private const val MAX_CODE_INPUT_CHARS = 32
private const val BACKUP_MIME_TYPE = "application/octet-stream"
private const val MAX_BACKUP_FILE_BYTES = BackupValidator.MAX_PLAINTEXT_BYTES + 1024 * 1024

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

private sealed interface CreateBackupStep {
    data object Configure : CreateBackupStep
    data class Ready(val result: BackupResult.Success) : CreateBackupStep
    data class RelayCode(
        val backupResult: BackupResult.Success,
        val upload: BackupRelayUploadResult,
    ) : CreateBackupStep
}

/**
 * Full-screen dialog for creating a passphrase-encrypted Live TV backup (Pro), saving it via the
 * system document picker (`grainwave-backup-YYYYMMDD.gwbackup`), and optionally sending it to a TV
 * over the transfer relay when it fits inside the relay size cap.
 */
@Composable
fun PhoneCreateBackupDialog(
    repository: BackupRepository,
    relay: BackupRelay,
    onNeedsPro: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var step by remember { mutableStateOf<CreateBackupStep>(CreateBackupStep.Configure) }
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var includeSources by rememberSaveable { mutableStateOf(true) }

    var isCreating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }

    var isSavingFile by remember { mutableStateOf(false) }
    var savedToFile by remember { mutableStateOf(false) }
    var saveFileError by remember { mutableStateOf<String?>(null) }

    var isUploadingRelay by remember { mutableStateOf(false) }
    var relayUploadError by remember { mutableStateOf<String?>(null) }

    var copied by remember { mutableStateOf(false) }
    var isRevoking by remember { mutableStateOf(false) }
    var isRevoked by remember { mutableStateOf(false) }
    var revokeError by remember { mutableStateOf<String?>(null) }

    val busy = isCreating || isSavingFile || isUploadingRelay || isRevoking

    val createDocumentLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME_TYPE)) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val blob = when (val current = step) {
                is CreateBackupStep.Ready -> current.result.blob
                is CreateBackupStep.RelayCode -> current.backupResult.blob
                CreateBackupStep.Configure -> null
            } ?: return@rememberLauncherForActivityResult
            scope.launch {
                isSavingFile = true
                saveFileError = null
                val ok = writeBackupBlob(context, uri, blob)
                if (ok) {
                    savedToFile = true
                } else {
                    saveFileError = resources.getString(R.string.livetv_backup_error_file_save)
                }
                isSavingFile = false
            }
        }

    val launchSavePicker: (Long) -> Unit = { createdAtEpochMs ->
        saveFileError = null
        try {
            createDocumentLauncher.launch(defaultBackupFileName(createdAtEpochMs))
        } catch (_: ActivityNotFoundException) {
            saveFileError = resources.getString(R.string.livetv_backup_error_no_file_picker)
        }
    }

    val handleBack: (() -> Unit)? = when {
        busy -> null
        step is CreateBackupStep.RelayCode -> {
            val current = step as CreateBackupStep.RelayCode
            {
                step = CreateBackupStep.Ready(current.backupResult)
                revokeError = null
            }
        }
        else -> onDismiss
    }

    val title = when (step) {
        CreateBackupStep.Configure -> stringResource(R.string.livetv_backup_create_title)
        is CreateBackupStep.Ready -> stringResource(R.string.livetv_backup_ready_title)
        is CreateBackupStep.RelayCode -> stringResource(R.string.livetv_backup_relay_title)
    }

    Dialog(
        onDismissRequest = { handleBack?.invoke() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        LiveTvPhoneTheme {
            BackupDialogScaffold(
                title = title,
                onBackClick = handleBack,
            ) {
                when (val current = step) {
                    CreateBackupStep.Configure -> CreateBackupConfigureContent(
                        passphrase = passphrase,
                        confirmPassphrase = confirmPassphrase,
                        includeSources = includeSources,
                        isCreating = isCreating,
                        errorMessage = createError,
                        onPassphraseChange = {
                            passphrase = it
                            createError = null
                        },
                        onConfirmPassphraseChange = {
                            confirmPassphrase = it
                            createError = null
                        },
                        onToggleIncludeSources = {
                            includeSources = it
                            createError = null
                        },
                        onCreate = {
                            if (isCreating) return@CreateBackupConfigureContent
                            if (passphrase.length < MIN_PASSPHRASE_LENGTH || passphrase.isBlank()) {
                                createError = resources.getString(R.string.livetv_backup_error_passphrase_short)
                                return@CreateBackupConfigureContent
                            }
                            if (passphrase != confirmPassphrase) {
                                createError = resources.getString(R.string.livetv_backup_error_passphrase_mismatch)
                                return@CreateBackupConfigureContent
                            }
                            scope.launch {
                                isCreating = true
                                createError = null
                                try {
                                    when (
                                        val outcome = repository.createBackup(
                                            passphrase = passphrase,
                                            includeSources = includeSources,
                                        )
                                    ) {
                                        is BackupResult.Success -> {
                                            passphrase = ""
                                            confirmPassphrase = ""
                                            savedToFile = false
                                            saveFileError = null
                                            relayUploadError = null
                                            step = CreateBackupStep.Ready(outcome)
                                        }

                                        BackupResult.NeedsPro -> {
                                            passphrase = ""
                                            confirmPassphrase = ""
                                            onNeedsPro()
                                        }

                                        BackupResult.InvalidPassphrase -> {
                                            createError = resources.getString(R.string.livetv_backup_error_passphrase_short)
                                        }

                                        is BackupResult.ValidationFailed -> {
                                            createError = resources.getString(
                                                R.string.livetv_backup_error_validation,
                                                outcome.errors.firstOrNull().orEmpty(),
                                            )
                                        }
                                    }
                                } finally {
                                    isCreating = false
                                }
                            }
                        },
                    )

                    is CreateBackupStep.Ready -> CreateBackupReadyContent(
                        result = current.result,
                        isSavingFile = isSavingFile,
                        savedToFile = savedToFile,
                        saveFileError = saveFileError,
                        isUploadingRelay = isUploadingRelay,
                        relayUploadError = relayUploadError,
                        onSaveToFile = { launchSavePicker(current.result.summary.createdAtEpochMs) },
                        onSendToTv = {
                            if (isUploadingRelay || isSavingFile) return@CreateBackupReadyContent
                            scope.launch {
                                isUploadingRelay = true
                                relayUploadError = null
                                copied = false
                                isRevoked = false
                                revokeError = null
                                try {
                                    when (val outcome = relay.upload(current.result.blob)) {
                                        is BackupRelayUploadOutcome.Success -> {
                                            step = CreateBackupStep.RelayCode(
                                                backupResult = current.result,
                                                upload = outcome.result,
                                            )
                                        }

                                        else -> {
                                            relayUploadError = relayUploadErrorMessage(context, outcome)
                                        }
                                    }
                                } finally {
                                    isUploadingRelay = false
                                }
                            }
                        },
                        onDone = onDismiss,
                    )

                    is CreateBackupStep.RelayCode -> CreateBackupRelayCodeContent(
                        upload = current.upload,
                        savedToFile = savedToFile,
                        isSavingFile = isSavingFile,
                        saveFileError = saveFileError,
                        copied = copied,
                        isRevoking = isRevoking,
                        isRevoked = isRevoked,
                        revokeError = revokeError,
                        onCopyCode = {
                            copySensitiveCode(
                                context = context,
                                fallbackClipboard = clipboard,
                                label = resources.getString(R.string.livetv_backup_relay_code_label),
                                code = current.upload.formattedCode,
                            )
                            copied = true
                        },
                        onSaveToFile = { launchSavePicker(current.backupResult.summary.createdAtEpochMs) },
                        onRevoke = {
                            if (isRevoking || isRevoked) return@CreateBackupRelayCodeContent
                            scope.launch {
                                isRevoking = true
                                revokeError = null
                                try {
                                    when (relay.delete(current.upload.lookupId, current.upload.deleteToken)) {
                                        is ConfigTransferResult.Success,
                                        ConfigTransferResult.NotFound,
                                        -> isRevoked = true

                                        is ConfigTransferResult.RateLimited ->
                                            revokeError = resources.getString(R.string.livetv_backup_relay_error_rate_limited)

                                        is ConfigTransferResult.NetworkError ->
                                            revokeError = resources.getString(R.string.livetv_backup_relay_error_network)

                                        else ->
                                            revokeError = resources.getString(R.string.livetv_backup_relay_error_revoke_failed)
                                    }
                                } finally {
                                    isRevoking = false
                                }
                            }
                        },
                        onDone = onDismiss,
                    )
                }
            }
        }
    }
}

private enum class RestoreMode {
    File,
    Code,
}

private sealed interface RestoreStep {
    data object Entry : RestoreStep
    data class EnterPassphrase(
        val blob: ByteArray,
        val sourceLabel: String?,
    ) : RestoreStep
    data class Preview(
        val blob: ByteArray,
        val sourceLabel: String?,
        val passphrase: String,
        val preview: BackupPreview,
    ) : RestoreStep
    data class Restored(val summary: RestoreSummary) : RestoreStep
}

/** Full-screen dialog for restoring a `.gwbackup` file via the system file picker (always free). */
@Composable
fun PhoneRestoreFromFileDialog(
    repository: BackupRepository,
    onRestored: (RestoreSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    PhoneRestoreBackupDialog(
        mode = RestoreMode.File,
        repository = repository,
        relay = null,
        onRestored = onRestored,
        onDismiss = onDismiss,
    )
}

/** Full-screen dialog for downloading and restoring an encrypted backup by relay code (always free). */
@Composable
fun PhoneRestoreFromCodeDialog(
    repository: BackupRepository,
    relay: BackupRelay,
    onRestored: (RestoreSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    PhoneRestoreBackupDialog(
        mode = RestoreMode.Code,
        repository = repository,
        relay = relay,
        onRestored = onRestored,
        onDismiss = onDismiss,
    )
}

@Composable
private fun PhoneRestoreBackupDialog(
    mode: RestoreMode,
    repository: BackupRepository,
    relay: BackupRelay?,
    onRestored: (RestoreSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf<RestoreStep>(RestoreStep.Entry) }
    var codeInput by rememberSaveable { mutableStateOf("") }
    var entryBusy by remember { mutableStateOf(false) }
    var entryError by remember { mutableStateOf<String?>(null) }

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
    var isRestoring by remember { mutableStateOf(false) }
    var restoreError by remember { mutableStateOf<String?>(null) }

    var hasLaunchedInitialPicker by rememberSaveable { mutableStateOf(false) }
    var dismissOnPickerCancel by remember { mutableStateOf(false) }

    val busy = entryBusy || isUnlocking || isRestoring

    val openDocumentLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) {
                if (dismissOnPickerCancel) {
                    dismissOnPickerCancel = false
                    onDismiss()
                }
                return@rememberLauncherForActivityResult
            }
            dismissOnPickerCancel = false
            scope.launch {
                entryBusy = true
                entryError = null
                try {
                    when (val read = readBackupBlobBounded(context, uri)) {
                        is BackupFileReadResult.Ok -> {
                            when (val headerCheck = repository.previewRestore(read.blob, "")) {
                                is BackupPreviewOutcome.UnsupportedVersion -> {
                                    entryError = resources.getString(
                                        R.string.livetv_backup_error_unsupported_version,
                                        headerCheck.version,
                                    )
                                }

                                is BackupPreviewOutcome.Corrupt -> {
                                    entryError = resources.getString(R.string.livetv_backup_error_corrupt)
                                }

                                else -> {
                                    passphrase = ""
                                    unlockError = null
                                    step = RestoreStep.EnterPassphrase(
                                        blob = read.blob,
                                        sourceLabel = read.displayName,
                                    )
                                }
                            }
                        }

                        BackupFileReadResult.TooLarge -> {
                            entryError = resources.getString(R.string.livetv_backup_error_file_too_large)
                        }

                        BackupFileReadResult.Empty -> {
                            entryError = resources.getString(R.string.livetv_backup_error_file_empty)
                        }

                        BackupFileReadResult.ReadFailed -> {
                            entryError = resources.getString(R.string.livetv_backup_error_file_read)
                        }
                    }
                } finally {
                    entryBusy = false
                }
            }
        }

    val launchFilePicker: (Boolean) -> Unit = { dismissIfCancelled ->
        entryError = null
        dismissOnPickerCancel = dismissIfCancelled
        try {
            openDocumentLauncher.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            dismissOnPickerCancel = false
            entryError = resources.getString(R.string.livetv_backup_error_no_file_picker)
        }
    }

    LaunchedEffect(mode) {
        if (mode == RestoreMode.File && !hasLaunchedInitialPicker) {
            hasLaunchedInitialPicker = true
            launchFilePicker(true)
        }
    }

    val handleBack: (() -> Unit)? = when {
        busy -> null
        step is RestoreStep.EnterPassphrase -> {
            {
                passphrase = ""
                unlockError = null
                entryError = null
                step = RestoreStep.Entry
            }
        }
        step is RestoreStep.Preview -> {
            val current = step as RestoreStep.Preview
            {
                restoreError = null
                step = RestoreStep.EnterPassphrase(
                    blob = current.blob,
                    sourceLabel = current.sourceLabel,
                )
            }
        }
        else -> onDismiss
    }

    val title = when (step) {
        RestoreStep.Entry -> stringResource(
            if (mode == RestoreMode.File) {
                R.string.livetv_backup_restore_file_title
            } else {
                R.string.livetv_backup_restore_code_title
            },
        )
        is RestoreStep.EnterPassphrase -> stringResource(R.string.livetv_backup_unlock_title)
        is RestoreStep.Preview -> stringResource(R.string.livetv_backup_preview_title)
        is RestoreStep.Restored -> stringResource(R.string.livetv_backup_restored_title)
    }

    Dialog(
        onDismissRequest = { handleBack?.invoke() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        LiveTvPhoneTheme {
            BackupDialogScaffold(
                title = title,
                onBackClick = handleBack,
            ) {
                when (val current = step) {
                    RestoreStep.Entry -> {
                        if (mode == RestoreMode.File) {
                            RestorePickFileContent(
                                isReading = entryBusy,
                                errorMessage = entryError,
                                onPickFile = { launchFilePicker(false) },
                            )
                        } else {
                            RestoreEnterCodeContent(
                                codeInput = codeInput,
                                isDownloading = entryBusy,
                                errorMessage = entryError,
                                onCodeChange = { raw ->
                                    codeInput = raw
                                        .replace("\n", "")
                                        .replace("\r", "")
                                        .uppercase(Locale.ROOT)
                                        .take(MAX_CODE_INPUT_CHARS)
                                    entryError = null
                                },
                                onDownload = {
                                    if (entryBusy || relay == null) return@RestoreEnterCodeContent
                                    scope.launch {
                                        entryBusy = true
                                        entryError = null
                                        try {
                                            when (val outcome = relay.download(codeInput)) {
                                                is BackupRelayDownloadOutcome.Success -> {
                                                    val blob = outcome.result.blob
                                                    when (val headerCheck = repository.previewRestore(blob, "")) {
                                                        is BackupPreviewOutcome.UnsupportedVersion -> {
                                                            entryError = resources.getString(
                                                                R.string.livetv_backup_error_unsupported_version,
                                                                headerCheck.version,
                                                            )
                                                        }

                                                        is BackupPreviewOutcome.Corrupt -> {
                                                            entryError = resources.getString(
                                                                R.string.livetv_backup_error_corrupt,
                                                            )
                                                        }

                                                        else -> {
                                                            passphrase = ""
                                                            unlockError = null
                                                            step = RestoreStep.EnterPassphrase(
                                                                blob = blob,
                                                                sourceLabel = null,
                                                            )
                                                        }
                                                    }
                                                }

                                                else -> {
                                                    entryError = relayDownloadErrorMessage(context, outcome)
                                                }
                                            }
                                        } finally {
                                            entryBusy = false
                                        }
                                    }
                                },
                            )
                        }
                    }

                    is RestoreStep.EnterPassphrase -> RestorePassphraseContent(
                        mode = mode,
                        blobSizeBytes = current.blob.size,
                        sourceLabel = current.sourceLabel,
                        passphrase = passphrase,
                        isUnlocking = isUnlocking,
                        errorMessage = unlockError,
                        onPassphraseChange = {
                            passphrase = it
                            unlockError = null
                        },
                        onUnlock = {
                            if (isUnlocking) return@RestorePassphraseContent
                            scope.launch {
                                isUnlocking = true
                                unlockError = null
                                try {
                                    when (val outcome = repository.previewRestore(current.blob, passphrase)) {
                                        is BackupPreviewOutcome.Success -> {
                                            val preview = outcome.preview
                                            applyServer = preview.payload.siloServer != null
                                            applyPrefs = preview.payload.liveTvPrefs != null
                                            applySources = !preview.payload.m3uSources.isNullOrEmpty()
                                            applyHidden = preview.hiddenCount > 0
                                            applyFavorites = preview.favoriteSourceCount > 0
                                            applyChannelOrder = preview.channelOrderSourceCount > 0
                                            applyFavoriteLists = preview.favoriteListCount > 0
                                            restoreError = null
                                            step = RestoreStep.Preview(
                                                blob = current.blob,
                                                sourceLabel = current.sourceLabel,
                                                passphrase = passphrase,
                                                preview = preview,
                                            )
                                        }

                                        else -> {
                                            unlockError = previewErrorMessage(context, outcome)
                                        }
                                    }
                                } finally {
                                    isUnlocking = false
                                }
                            }
                        },
                        onChangeSource = {
                            passphrase = ""
                            unlockError = null
                            entryError = null
                            step = RestoreStep.Entry
                            if (mode == RestoreMode.File) {
                                launchFilePicker(false)
                            }
                        },
                    )

                    is RestoreStep.Preview -> RestorePreviewContent(
                        preview = current.preview,
                        applyServer = applyServer,
                        applyPrefs = applyPrefs,
                        applySources = applySources,
                        applyHidden = applyHidden,
                        applyFavorites = applyFavorites,
                        applyChannelOrder = applyChannelOrder,
                        applyFavoriteLists = applyFavoriteLists,
                        isRestoring = isRestoring,
                        errorMessage = restoreError,
                        onToggleServer = {
                            applyServer = it
                            restoreError = null
                        },
                        onTogglePrefs = {
                            applyPrefs = it
                            restoreError = null
                        },
                        onToggleSources = {
                            applySources = it
                            restoreError = null
                        },
                        onToggleHidden = {
                            applyHidden = it
                            restoreError = null
                        },
                        onToggleFavorites = {
                            applyFavorites = it
                            restoreError = null
                        },
                        onToggleChannelOrder = {
                            applyChannelOrder = it
                            restoreError = null
                        },
                        onToggleFavoriteLists = {
                            applyFavoriteLists = it
                            restoreError = null
                        },
                        onConfirmRestore = {
                            if (isRestoring) return@RestorePreviewContent
                            scope.launch {
                                isRestoring = true
                                restoreError = null
                                try {
                                    val options = RestoreOptions(
                                        applySiloServer = applyServer,
                                        applyLiveTvPrefs = applyPrefs,
                                        selectedSourceIndices = if (applySources) null else emptySet(),
                                        applyHidden = applyHidden,
                                        applyFavorites = applyFavorites,
                                        applyChannelOrder = applyChannelOrder,
                                        applyFavoriteLists = applyFavoriteLists,
                                        allowWeakeningAdultFilter = false,
                                        persistServerInRegistry = true,
                                    )
                                    when (
                                        val outcome = repository.restore(
                                            blob = current.blob,
                                            passphrase = current.passphrase,
                                            options = options,
                                        )
                                    ) {
                                        is RestoreOutcome.Success -> {
                                            passphrase = ""
                                            step = RestoreStep.Restored(outcome.summary)
                                            onRestored(outcome.summary)
                                        }

                                        else -> {
                                            restoreError = restoreErrorMessage(context, outcome)
                                        }
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    restoreError = resources.getString(R.string.livetv_backup_error_restore_failed)
                                } finally {
                                    isRestoring = false
                                }
                            }
                        },
                        onCancel = onDismiss,
                    )

                    is RestoreStep.Restored -> RestoreSummaryContent(
                        summary = current.summary,
                        onDone = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupDialogScaffold(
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
                backDescription = stringResource(R.string.livetv_backup_back),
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
private fun CreateBackupConfigureContent(
    passphrase: String,
    confirmPassphrase: String,
    includeSources: Boolean,
    isCreating: Boolean,
    errorMessage: String?,
    onPassphraseChange: (String) -> Unit,
    onConfirmPassphraseChange: (String) -> Unit,
    onToggleIncludeSources: (Boolean) -> Unit,
    onCreate: () -> Unit,
) {
    val strength = remember(passphrase) { evaluatePassphraseStrength(passphrase) }
    val hasMismatch = confirmPassphrase.isNotEmpty() && passphrase != confirmPassphrase
    val canSubmit = passphrase.length >= MIN_PASSPHRASE_LENGTH &&
        passphrase.isNotBlank() &&
        passphrase == confirmPassphrase &&
        !isCreating

    Text(
        text = stringResource(R.string.livetv_backup_create_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LiveTvSectionHeader(title = stringResource(R.string.livetv_backup_passphrase_header))
        LiveTvTextField(
            value = passphrase,
            onValueChange = onPassphraseChange,
            placeholder = stringResource(R.string.livetv_backup_passphrase_hint),
            icon = Icons.Outlined.Lock,
            imeAction = ImeAction.Next,
            isSecure = true,
            isError = strength == PassphraseStrength.TooShort,
            enabled = !isCreating,
        )
        val (strengthText, strengthColor) = when (strength) {
            PassphraseStrength.Empty ->
                stringResource(R.string.livetv_backup_passphrase_rule) to LiveTvPhoneColors.SecondaryText
            PassphraseStrength.TooShort ->
                stringResource(R.string.livetv_backup_strength_too_short) to LiveTvPhoneColors.Warning
            PassphraseStrength.Weak ->
                stringResource(R.string.livetv_backup_strength_weak) to LiveTvPhoneColors.Warning
            PassphraseStrength.Fair ->
                stringResource(R.string.livetv_backup_strength_fair) to LiveTvPhoneColors.SecondaryText
            PassphraseStrength.Strong ->
                stringResource(R.string.livetv_backup_strength_strong) to LiveTvPhoneColors.Success
        }
        Text(
            text = strengthText,
            style = LiveTvPhoneText.RowDescription,
            color = strengthColor,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        LiveTvTextField(
            value = confirmPassphrase,
            onValueChange = onConfirmPassphraseChange,
            placeholder = stringResource(R.string.livetv_backup_passphrase_confirm_hint),
            icon = Icons.Outlined.Lock,
            imeAction = ImeAction.Done,
            isSecure = true,
            isError = hasMismatch,
            enabled = !isCreating,
        )
        if (hasMismatch) {
            Text(
                text = stringResource(R.string.livetv_backup_passphrase_mismatch),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.Destructive,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }

    BackupNoticeBanner(
        text = stringResource(R.string.livetv_backup_passphrase_warning),
        isWarning = true,
    )

    LiveTvSection(title = stringResource(R.string.livetv_backup_options_header)) {
        LiveTvSwitchRow(
            label = stringResource(R.string.livetv_backup_include_sources),
            description = stringResource(R.string.livetv_backup_include_sources_desc),
            checked = includeSources,
            enabled = !isCreating,
            onCheckedChange = onToggleIncludeSources,
        )
    }

    if (!errorMessage.isNullOrBlank()) {
        LiveTvErrorText(text = errorMessage)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LiveTvActionButton(
            text = stringResource(R.string.livetv_backup_create_action),
            onClick = onCreate,
            kind = LiveTvButtonKind.Primary,
            isLoading = isCreating,
            enabled = canSubmit,
        )
        if (isCreating) {
            Text(
                text = stringResource(R.string.livetv_backup_creating),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun CreateBackupReadyContent(
    result: BackupResult.Success,
    isSavingFile: Boolean,
    savedToFile: Boolean,
    saveFileError: String?,
    isUploadingRelay: Boolean,
    relayUploadError: String?,
    onSaveToFile: () -> Unit,
    onSendToTv: () -> Unit,
    onDone: () -> Unit,
) {
    val summary = result.summary
    val busy = isSavingFile || isUploadingRelay

    Text(
        text = stringResource(R.string.livetv_backup_ready_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.livetv_backup_summary_header),
                style = LiveTvPhoneText.Headline,
                color = LiveTvPhoneColors.OnSurface,
            )
            Text(
                text = stringResource(R.string.livetv_backup_summary_size, formatByteSize(result.blob.size)),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
            BackupSummaryLines(summary = summary)
        }
    }

    if (summary.skippedLocalFileCount > 0) {
        BackupNoticeBanner(
            text = pluralStringResource(
                R.plurals.livetv_backup_skipped_local_files,
                summary.skippedLocalFileCount,
                summary.skippedLocalFileCount,
            ),
            isWarning = true,
        )
    }
    if (summary.truncatedSourceCount > 0) {
        BackupNoticeBanner(
            text = pluralStringResource(
                R.plurals.livetv_backup_truncated_sources,
                summary.truncatedSourceCount,
                summary.truncatedSourceCount,
            ),
            isWarning = true,
        )
    }
    if (summary.skippedGatewayChannelOrder) {
        BackupNoticeBanner(
            text = stringResource(R.string.livetv_backup_skipped_gateway_order),
            isWarning = false,
        )
    }

    if (savedToFile) {
        BackupNoticeBanner(
            text = stringResource(R.string.livetv_backup_saved_banner),
            isWarning = false,
        )
    }

    if (!saveFileError.isNullOrBlank()) {
        LiveTvErrorText(text = saveFileError)
    }
    if (!relayUploadError.isNullOrBlank()) {
        LiveTvErrorText(text = relayUploadError)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LiveTvActionButton(
            text = stringResource(
                if (isSavingFile) R.string.livetv_backup_saving_file else R.string.livetv_backup_save_file_action,
            ),
            onClick = onSaveToFile,
            kind = LiveTvButtonKind.Primary,
            isLoading = isSavingFile,
            enabled = !busy,
            icon = Icons.Outlined.FolderOpen,
        )

        if (result.fitsRelay) {
            LiveTvActionButton(
                text = stringResource(
                    if (isUploadingRelay) R.string.livetv_backup_uploading_relay else R.string.livetv_backup_send_tv_action,
                ),
                onClick = onSendToTv,
                kind = LiveTvButtonKind.Glass,
                isLoading = isUploadingRelay,
                enabled = !busy,
                icon = Icons.Outlined.Key,
            )
        } else {
            BackupNoticeBanner(
                text = stringResource(R.string.livetv_backup_too_large_for_relay),
                isWarning = false,
            )
        }

        LiveTvActionButton(
            text = stringResource(R.string.livetv_backup_done),
            onClick = onDone,
            kind = LiveTvButtonKind.Plain,
            enabled = !busy,
        )
    }
}

@Composable
private fun BackupSummaryLines(summary: BackupSummary) {
    if (summary.includesServer) {
        SummaryBullet(stringResource(R.string.livetv_backup_summary_server))
    }
    if (summary.includesPrefs) {
        SummaryBullet(stringResource(R.string.livetv_backup_summary_prefs))
    }
    if (summary.includedSourceCount > 0) {
        SummaryBullet(
            pluralStringResource(
                R.plurals.livetv_backup_summary_sources,
                summary.includedSourceCount,
                summary.includedSourceCount,
            ),
        )
    }
    if (summary.hiddenCount > 0) {
        SummaryBullet(
            pluralStringResource(
                R.plurals.livetv_backup_summary_hidden,
                summary.hiddenCount,
                summary.hiddenCount,
            ),
        )
    }
    if (summary.favoriteSourceCount > 0) {
        SummaryBullet(
            pluralStringResource(
                R.plurals.livetv_backup_summary_favorites_sources,
                summary.favoriteSourceCount,
                summary.favoriteSourceCount,
            ),
        )
    }
    if (summary.channelOrderSourceCount > 0) {
        SummaryBullet(
            pluralStringResource(
                R.plurals.livetv_backup_summary_order_sources,
                summary.channelOrderSourceCount,
                summary.channelOrderSourceCount,
            ),
        )
    }
    if (summary.favoriteListCount > 0) {
        SummaryBullet(
            pluralStringResource(
                R.plurals.livetv_backup_summary_lists,
                summary.favoriteListCount,
                summary.favoriteListCount,
            ),
        )
    }
}

@Composable
private fun SummaryBullet(text: String) {
    Text(
        text = "• $text",
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
    )
}

@Composable
private fun CreateBackupRelayCodeContent(
    upload: BackupRelayUploadResult,
    savedToFile: Boolean,
    isSavingFile: Boolean,
    saveFileError: String?,
    copied: Boolean,
    isRevoking: Boolean,
    isRevoked: Boolean,
    revokeError: String?,
    onCopyCode: () -> Unit,
    onSaveToFile: () -> Unit,
    onRevoke: () -> Unit,
    onDone: () -> Unit,
) {
    val expiryFormatted = remember(upload.expiresAtEpochSeconds) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(upload.expiresAtEpochSeconds * 1000L))
    }
    val busy = isRevoking || isSavingFile

    Text(
        text = stringResource(R.string.livetv_backup_relay_hint),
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
                    text = upload.formattedCode,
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
                text = stringResource(if (copied) R.string.livetv_backup_copied else R.string.livetv_backup_copy_code),
                onClick = onCopyCode,
                kind = LiveTvButtonKind.Glass,
                compact = true,
                fullWidth = false,
                icon = if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                enabled = !isRevoked,
            )

            TransferQrCode(
                content = upload.formattedCode,
                contentDescription = stringResource(R.string.livetv_backup_qr_cd, upload.formattedCode),
                size = 200.dp,
            )

            Text(
                text = pluralStringResource(
                    R.plurals.livetv_backup_relay_uses_summary,
                    upload.maxRedemptions,
                    upload.maxRedemptions,
                    expiryFormatted,
                ),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                textAlign = TextAlign.Center,
            )
        }
    }

    if (savedToFile) {
        BackupNoticeBanner(
            text = stringResource(R.string.livetv_backup_saved_banner),
            isWarning = false,
        )
    }
    if (isRevoked) {
        BackupNoticeBanner(
            text = stringResource(R.string.livetv_backup_relay_revoked),
            isWarning = false,
        )
    }
    if (!saveFileError.isNullOrBlank()) {
        LiveTvErrorText(text = saveFileError)
    }
    if (!revokeError.isNullOrBlank()) {
        LiveTvErrorText(text = revokeError)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!savedToFile) {
            LiveTvActionButton(
                text = stringResource(
                    if (isSavingFile) R.string.livetv_backup_saving_file else R.string.livetv_backup_save_file_action,
                ),
                onClick = onSaveToFile,
                kind = LiveTvButtonKind.Glass,
                isLoading = isSavingFile,
                enabled = !busy,
                icon = Icons.Outlined.FolderOpen,
            )
        }
        if (!isRevoked) {
            LiveTvActionButton(
                text = stringResource(
                    if (isRevoking) R.string.livetv_backup_relay_revoking else R.string.livetv_backup_relay_revoke,
                ),
                onClick = onRevoke,
                kind = LiveTvButtonKind.Destructive,
                isLoading = isRevoking,
                enabled = !busy,
                icon = Icons.Outlined.DeleteOutline,
            )
        }
        LiveTvActionButton(
            text = stringResource(R.string.livetv_backup_done),
            onClick = onDone,
            kind = LiveTvButtonKind.Primary,
            enabled = !busy,
        )
    }
}

@Composable
private fun RestorePickFileContent(
    isReading: Boolean,
    errorMessage: String?,
    onPickFile: () -> Unit,
) {
    Text(
        text = stringResource(R.string.livetv_backup_restore_file_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    if (!errorMessage.isNullOrBlank()) {
        LiveTvErrorText(text = errorMessage)
    }

    LiveTvActionButton(
        text = stringResource(
            if (isReading) R.string.livetv_backup_reading_file else R.string.livetv_backup_pick_file_action,
        ),
        onClick = onPickFile,
        kind = LiveTvButtonKind.Primary,
        isLoading = isReading,
        enabled = !isReading,
        icon = Icons.Outlined.FolderOpen,
    )
}

@Composable
private fun RestoreEnterCodeContent(
    codeInput: String,
    isDownloading: Boolean,
    errorMessage: String?,
    onCodeChange: (String) -> Unit,
    onDownload: () -> Unit,
) {
    Text(
        text = stringResource(R.string.livetv_backup_restore_code_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LiveTvSectionHeader(title = stringResource(R.string.livetv_backup_code_label))
        LiveTvTextField(
            value = codeInput,
            onValueChange = onCodeChange,
            placeholder = stringResource(R.string.livetv_backup_code_hint),
            icon = Icons.Outlined.Key,
            keyboardType = KeyboardType.Ascii,
            capitalization = KeyboardCapitalization.Characters,
            imeAction = ImeAction.Done,
            showsClearButton = true,
            isError = !errorMessage.isNullOrBlank(),
            enabled = !isDownloading,
        )
        Text(
            text = stringResource(R.string.livetv_backup_code_help),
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
            text = stringResource(R.string.livetv_backup_code_download_action),
            onClick = onDownload,
            kind = LiveTvButtonKind.Primary,
            isLoading = isDownloading,
            enabled = codeInput.isNotBlank() && !isDownloading,
        )
        if (isDownloading) {
            Text(
                text = stringResource(R.string.livetv_backup_code_downloading),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun RestorePassphraseContent(
    mode: RestoreMode,
    blobSizeBytes: Int,
    sourceLabel: String?,
    passphrase: String,
    isUnlocking: Boolean,
    errorMessage: String?,
    onPassphraseChange: (String) -> Unit,
    onUnlock: () -> Unit,
    onChangeSource: () -> Unit,
) {
    Text(
        text = stringResource(R.string.livetv_backup_unlock_subtitle),
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    val formattedSize = remember(blobSizeBytes) { formatByteSize(blobSizeBytes) }
    BackupNoticeBanner(
        text = if (mode == RestoreMode.File && !sourceLabel.isNullOrBlank()) {
            stringResource(R.string.livetv_backup_unlock_file_label, sourceLabel, formattedSize)
        } else {
            stringResource(R.string.livetv_backup_unlock_code_label, formattedSize)
        },
        isWarning = false,
    )

    LiveTvTextField(
        value = passphrase,
        onValueChange = onPassphraseChange,
        placeholder = stringResource(R.string.livetv_backup_unlock_passphrase_hint),
        icon = Icons.Outlined.Lock,
        imeAction = ImeAction.Done,
        isSecure = true,
        isError = !errorMessage.isNullOrBlank(),
        enabled = !isUnlocking,
    )

    if (!errorMessage.isNullOrBlank()) {
        LiveTvErrorText(text = errorMessage)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LiveTvActionButton(
            text = stringResource(R.string.livetv_backup_unlock_action),
            onClick = onUnlock,
            kind = LiveTvButtonKind.Primary,
            isLoading = isUnlocking,
            enabled = passphrase.isNotEmpty() && !isUnlocking,
        )
        if (isUnlocking) {
            Text(
                text = stringResource(R.string.livetv_backup_unlocking),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        LiveTvActionButton(
            text = stringResource(
                if (mode == RestoreMode.File) {
                    R.string.livetv_backup_choose_different_file
                } else {
                    R.string.livetv_backup_use_different_code
                },
            ),
            onClick = onChangeSource,
            kind = LiveTvButtonKind.Glass,
            enabled = !isUnlocking,
        )
    }
}

@Composable
private fun RestorePreviewContent(
    preview: BackupPreview,
    applyServer: Boolean,
    applyPrefs: Boolean,
    applySources: Boolean,
    applyHidden: Boolean,
    applyFavorites: Boolean,
    applyChannelOrder: Boolean,
    applyFavoriteLists: Boolean,
    isRestoring: Boolean,
    errorMessage: String?,
    onToggleServer: (Boolean) -> Unit,
    onTogglePrefs: (Boolean) -> Unit,
    onToggleSources: (Boolean) -> Unit,
    onToggleHidden: (Boolean) -> Unit,
    onToggleFavorites: (Boolean) -> Unit,
    onToggleChannelOrder: (Boolean) -> Unit,
    onToggleFavoriteLists: (Boolean) -> Unit,
    onConfirmRestore: () -> Unit,
    onCancel: () -> Unit,
) {
    val payload = preview.payload
    val sources = payload.m3uSources.orEmpty()
    val favoriteChannelTotal = remember(payload.favorites) {
        payload.favorites.orEmpty().sumOf { it.channelKeys.size }
    }
    val favoriteListItemTotal = remember(payload.favoriteLists) {
        payload.favoriteLists.orEmpty().sumOf { list -> list.sources.sumOf { it.channelKeys.size } }
    }
    val hasAnySection = payload.siloServer != null ||
        payload.liveTvPrefs != null ||
        sources.isNotEmpty() ||
        preview.hiddenCount > 0 ||
        preview.favoriteSourceCount > 0 ||
        preview.channelOrderSourceCount > 0 ||
        preview.favoriteListCount > 0

    Column(
        modifier = Modifier.padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_backup_preview_subtitle),
            style = LiveTvPhoneText.Body,
            color = LiveTvPhoneColors.SecondaryText,
        )
        if (payload.createdAtEpochMs > 0L) {
            val createdFormatted = remember(payload.createdAtEpochMs) {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(payload.createdAtEpochMs))
            }
            Text(
                text = stringResource(R.string.livetv_backup_preview_created, createdFormatted),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
        }
    }

    if (preview.warnings.isNotEmpty()) {
        BackupWarningsCard(warnings = preview.warnings)
    }

    if (!hasAnySection) {
        BackupNoticeBanner(
            text = stringResource(R.string.livetv_backup_preview_empty),
            isWarning = false,
        )
        LiveTvActionButton(
            text = stringResource(R.string.livetv_backup_done),
            onClick = onCancel,
            kind = LiveTvButtonKind.Primary,
        )
        return
    }

    LiveTvSection(title = stringResource(R.string.livetv_backup_preview_sections_header)) {
        var rowIndex = 0

        payload.siloServer?.let { server ->
            val origin = preview.rawServerOrigin ?: ConfigTransferValidator.extractDisplayOrigin(server.serverUrl)
            BackupCheckRow(
                checked = applyServer,
                enabled = !isRestoring,
                showDivider = rowIndex++ > 0,
                onCheckedChange = onToggleServer,
            ) {
                Text(
                    text = stringResource(R.string.livetv_backup_preview_server_title),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
                Text(
                    text = origin,
                    style = LiveTvPhoneText.RowDescription.copy(fontFamily = FontFamily.Monospace),
                    color = LiveTvPhoneColors.OnSurface,
                )
                server.displayName?.takeIf { it.isNotBlank() }?.let { displayName ->
                    Text(
                        text = stringResource(R.string.livetv_backup_preview_server_name, displayName),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                }
                preview.existingActiveServerUrl?.takeIf { it.isNotBlank() }?.let { existingUrl ->
                    Text(
                        text = stringResource(
                            R.string.livetv_backup_preview_server_existing,
                            ConfigTransferValidator.extractDisplayOrigin(existingUrl),
                        ),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                }
            }
        }

        if (payload.liveTvPrefs != null) {
            BackupCheckRow(
                checked = applyPrefs,
                enabled = !isRestoring,
                showDivider = rowIndex++ > 0,
                onCheckedChange = onTogglePrefs,
            ) {
                Text(
                    text = stringResource(R.string.livetv_backup_preview_prefs_title),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
                Text(
                    text = stringResource(R.string.livetv_backup_preview_prefs_desc),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }

        if (sources.isNotEmpty()) {
            val duplicateCount = sources.count {
                ConfigTransferValidator.normalizeUrl(it.playlistUrl) in preview.duplicateSourceUrls
            }
            BackupCheckRow(
                checked = applySources,
                enabled = !isRestoring,
                showDivider = rowIndex++ > 0,
                onCheckedChange = onToggleSources,
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_backup_preview_sources_title,
                        sources.size,
                        sources.size,
                    ),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
                sources.forEach { source ->
                    val origin = ConfigTransferValidator.extractDisplayOrigin(source.playlistUrl)
                    Text(
                        text = "${source.label} · $origin",
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                }
                if (duplicateCount > 0) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.livetv_backup_preview_sources_duplicates,
                            duplicateCount,
                            duplicateCount,
                        ),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.Warning,
                    )
                }
            }
        }

        if (preview.hiddenCount > 0) {
            BackupCheckRow(
                checked = applyHidden,
                enabled = !isRestoring,
                showDivider = rowIndex++ > 0,
                onCheckedChange = onToggleHidden,
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_backup_preview_hidden_title,
                        preview.hiddenCount,
                        preview.hiddenCount,
                    ),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
            }
        }

        if (preview.favoriteSourceCount > 0) {
            BackupCheckRow(
                checked = applyFavorites,
                enabled = !isRestoring,
                showDivider = rowIndex++ > 0,
                onCheckedChange = onToggleFavorites,
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_backup_preview_favorites_title,
                        favoriteChannelTotal,
                        favoriteChannelTotal,
                    ),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_backup_preview_favorites_sources_desc,
                        preview.favoriteSourceCount,
                        preview.favoriteSourceCount,
                    ),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }

        if (preview.channelOrderSourceCount > 0) {
            BackupCheckRow(
                checked = applyChannelOrder,
                enabled = !isRestoring,
                showDivider = rowIndex++ > 0,
                onCheckedChange = onToggleChannelOrder,
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_backup_preview_order_title,
                        preview.channelOrderSourceCount,
                        preview.channelOrderSourceCount,
                    ),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
            }
        }

        if (preview.favoriteListCount > 0) {
            BackupCheckRow(
                checked = applyFavoriteLists,
                enabled = !isRestoring,
                showDivider = rowIndex > 0,
                onCheckedChange = onToggleFavoriteLists,
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_backup_preview_lists_title,
                        preview.favoriteListCount,
                        preview.favoriteListCount,
                    ),
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.livetv_backup_preview_lists_items_desc,
                        favoriteListItemTotal,
                        favoriteListItemTotal,
                    ),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }
    }

    BackupNoticeBanner(
        text = stringResource(R.string.livetv_backup_preview_merge_note),
        isWarning = false,
    )

    if (!errorMessage.isNullOrBlank()) {
        LiveTvErrorText(text = errorMessage)
    }

    val hasAnySelection = (applyServer && payload.siloServer != null) ||
        (applyPrefs && payload.liveTvPrefs != null) ||
        (applySources && sources.isNotEmpty()) ||
        (applyHidden && preview.hiddenCount > 0) ||
        (applyFavorites && preview.favoriteSourceCount > 0) ||
        (applyChannelOrder && preview.channelOrderSourceCount > 0) ||
        (applyFavoriteLists && preview.favoriteListCount > 0)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LiveTvActionButton(
            text = stringResource(
                if (isRestoring) R.string.livetv_backup_restoring else R.string.livetv_backup_restore_confirm_action,
            ),
            onClick = onConfirmRestore,
            kind = LiveTvButtonKind.Primary,
            isLoading = isRestoring,
            enabled = hasAnySelection && !isRestoring,
        )
        LiveTvActionButton(
            text = stringResource(R.string.livetv_backup_cancel),
            onClick = onCancel,
            kind = LiveTvButtonKind.Glass,
            enabled = !isRestoring,
        )
    }
}

@Composable
private fun RestoreSummaryContent(
    summary: RestoreSummary,
    onDone: () -> Unit,
) {
    val hadAnyApplied = summary.appliedServerUrl != null ||
        summary.appliedPrefs ||
        summary.insertedSources.isNotEmpty() ||
        summary.skippedDuplicateSourceCount > 0 ||
        summary.preservedAdultFilterCount > 0 ||
        summary.appliedHiddenCount > 0 ||
        summary.appliedFavoritesSourceCount > 0 ||
        summary.appliedChannelOrderSourceCount > 0 ||
        summary.appliedFavoriteListCount > 0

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
                text = stringResource(R.string.livetv_backup_restored_title),
                color = LiveTvPhoneColors.OnSurface,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
            )

            summary.appliedServerUrl?.let { url ->
                SummaryLine(
                    stringResource(
                        R.string.livetv_backup_restored_server,
                        ConfigTransferValidator.extractDisplayOrigin(url),
                    ),
                )
            }
            if (summary.appliedPrefs) {
                SummaryLine(stringResource(R.string.livetv_backup_restored_prefs))
            }
            if (summary.insertedSources.isNotEmpty()) {
                SummaryLine(
                    pluralStringResource(
                        R.plurals.livetv_backup_restored_sources,
                        summary.insertedSources.size,
                        summary.insertedSources.size,
                    ),
                )
            }
            if (summary.skippedDuplicateSourceCount > 0) {
                SummaryLine(
                    pluralStringResource(
                        R.plurals.livetv_backup_restored_duplicates,
                        summary.skippedDuplicateSourceCount,
                        summary.skippedDuplicateSourceCount,
                    ),
                )
            }
            if (summary.preservedAdultFilterCount > 0) {
                SummaryLine(
                    pluralStringResource(
                        R.plurals.livetv_backup_restored_adult_preserved,
                        summary.preservedAdultFilterCount,
                        summary.preservedAdultFilterCount,
                    ),
                )
            }
            if (summary.appliedHiddenCount > 0) {
                SummaryLine(
                    pluralStringResource(
                        R.plurals.livetv_backup_restored_hidden,
                        summary.appliedHiddenCount,
                        summary.appliedHiddenCount,
                    ),
                )
            }
            if (summary.appliedFavoritesSourceCount > 0) {
                SummaryLine(
                    pluralStringResource(
                        R.plurals.livetv_backup_restored_favorites,
                        summary.appliedFavoritesSourceCount,
                        summary.appliedFavoritesSourceCount,
                    ),
                )
            }
            if (summary.appliedChannelOrderSourceCount > 0) {
                SummaryLine(
                    pluralStringResource(
                        R.plurals.livetv_backup_restored_order,
                        summary.appliedChannelOrderSourceCount,
                        summary.appliedChannelOrderSourceCount,
                    ),
                )
            }
            if (summary.appliedFavoriteListCount > 0) {
                SummaryLine(
                    pluralStringResource(
                        R.plurals.livetv_backup_restored_lists,
                        summary.appliedFavoriteListCount,
                        summary.appliedFavoriteListCount,
                        summary.appliedFavoriteListItemCount,
                    ),
                )
            }
            if (!hadAnyApplied) {
                SummaryLine(stringResource(R.string.livetv_backup_restored_no_changes))
            }

            Spacer(modifier = Modifier.height(4.dp))
            LiveTvActionButton(
                text = stringResource(R.string.livetv_backup_done),
                onClick = onDone,
                kind = LiveTvButtonKind.Primary,
            )
        }
    }
}

@Composable
private fun SummaryLine(text: String) {
    Text(
        text = text,
        style = LiveTvPhoneText.Body,
        color = LiveTvPhoneColors.SecondaryText,
    )
}

@Composable
private fun BackupCheckRow(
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
private fun BackupNoticeBanner(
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
private fun BackupWarningsCard(warnings: List<String>) {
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
                text = stringResource(R.string.livetv_backup_preview_warnings_title),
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

private fun defaultBackupFileName(createdAtEpochMs: Long): String {
    val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(
        Date(if (createdAtEpochMs > 0L) createdAtEpochMs else System.currentTimeMillis()),
    )
    return "grainwave-backup-$stamp.gwbackup"
}

private fun formatByteSize(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Suppress("DEPRECATION")
private fun copySensitiveCode(
    context: Context,
    fallbackClipboard: androidx.compose.ui.platform.ClipboardManager,
    label: String,
    code: String,
) {
    val systemClipboard = context.getSystemService(ClipboardManager::class.java)
    if (systemClipboard != null) {
        val clip = ClipData.newPlainText(label, code)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = (clip.description.extras ?: PersistableBundle()).apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        systemClipboard.setPrimaryClip(clip)
    } else {
        fallbackClipboard.setText(AnnotatedString(code))
    }
}

private suspend fun writeBackupBlob(
    context: Context,
    uri: Uri,
    blob: ByteArray,
): Boolean = withContext(Dispatchers.IO) {
    try {
        val stream = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: context.contentResolver.openOutputStream(uri)
            ?: return@withContext false
        stream.use { out ->
            out.write(blob)
            out.flush()
        }
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: Exception) {
        false
    }
}

private sealed interface BackupFileReadResult {
    data class Ok(val blob: ByteArray, val displayName: String?) : BackupFileReadResult
    data object TooLarge : BackupFileReadResult
    data object Empty : BackupFileReadResult
    data object ReadFailed : BackupFileReadResult
}

private suspend fun readBackupBlobBounded(
    context: Context,
    uri: Uri,
): BackupFileReadResult = withContext(Dispatchers.IO) {
    try {
        val displayName = resolveDocumentDisplayName(context, uri)
        val input = context.contentResolver.openInputStream(uri)
            ?: return@withContext BackupFileReadResult.ReadFailed
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_BACKUP_FILE_BYTES) {
                    return@withContext BackupFileReadResult.TooLarge
                }
                out.write(buffer, 0, read)
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) {
                BackupFileReadResult.Empty
            } else {
                BackupFileReadResult.Ok(bytes, displayName)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        BackupFileReadResult.ReadFailed
    } catch (_: SecurityException) {
        BackupFileReadResult.ReadFailed
    } catch (_: Exception) {
        BackupFileReadResult.ReadFailed
    }
}

private fun resolveDocumentDisplayName(
    context: Context,
    uri: Uri,
): String? = runCatching {
    context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
        } else {
            null
        }
    }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }

private fun previewErrorMessage(
    context: Context,
    outcome: BackupPreviewOutcome,
): String = when (outcome) {
    is BackupPreviewOutcome.Success -> ""
    BackupPreviewOutcome.WrongPassphrase ->
        context.getString(R.string.livetv_backup_error_wrong_passphrase)
    is BackupPreviewOutcome.UnsupportedVersion ->
        context.getString(R.string.livetv_backup_error_unsupported_version, outcome.version)
    is BackupPreviewOutcome.Corrupt ->
        context.getString(R.string.livetv_backup_error_corrupt)
    is BackupPreviewOutcome.ValidationFailed ->
        context.getString(R.string.livetv_backup_error_validation, outcome.errors.firstOrNull().orEmpty())
}

private fun restoreErrorMessage(
    context: Context,
    outcome: RestoreOutcome,
): String = when (outcome) {
    is RestoreOutcome.Success -> ""
    RestoreOutcome.WrongPassphrase ->
        context.getString(R.string.livetv_backup_error_wrong_passphrase)
    is RestoreOutcome.UnsupportedVersion ->
        context.getString(R.string.livetv_backup_error_unsupported_version, outcome.version)
    is RestoreOutcome.Corrupt ->
        context.getString(R.string.livetv_backup_error_corrupt)
    is RestoreOutcome.ValidationFailed ->
        context.getString(R.string.livetv_backup_error_validation, outcome.errors.firstOrNull().orEmpty())
}

private fun relayUploadErrorMessage(
    context: Context,
    outcome: BackupRelayUploadOutcome,
): String = when (outcome) {
    is BackupRelayUploadOutcome.Success -> ""
    BackupRelayUploadOutcome.InvalidBlob ->
        context.getString(R.string.livetv_backup_error_corrupt)
    BackupRelayUploadOutcome.TooLarge ->
        context.getString(R.string.livetv_backup_too_large_for_relay)
    BackupRelayUploadOutcome.CollisionExhausted ->
        context.getString(R.string.livetv_backup_relay_error_collision)
    is BackupRelayUploadOutcome.RateLimited -> {
        val retryAfter = outcome.retryAfterSeconds
        if (retryAfter != null && retryAfter > 0L) {
            context.getString(R.string.livetv_backup_relay_error_rate_limited_seconds, retryAfter)
        } else {
            context.getString(R.string.livetv_backup_relay_error_rate_limited)
        }
    }
    is BackupRelayUploadOutcome.InvalidRequest ->
        context.getString(R.string.livetv_backup_relay_error_invalid_request, outcome.status)
    BackupRelayUploadOutcome.ServerUnavailable ->
        context.getString(R.string.livetv_backup_relay_error_unavailable)
    BackupRelayUploadOutcome.NetworkError ->
        context.getString(R.string.livetv_backup_relay_error_network)
}

private fun relayDownloadErrorMessage(
    context: Context,
    outcome: BackupRelayDownloadOutcome,
): String = when (outcome) {
    is BackupRelayDownloadOutcome.Success -> ""
    BackupRelayDownloadOutcome.InvalidCode ->
        context.getString(R.string.livetv_backup_relay_error_invalid_code)
    BackupRelayDownloadOutcome.NotFound ->
        context.getString(R.string.livetv_backup_relay_error_not_found)
    BackupRelayDownloadOutcome.DecryptionFailed ->
        context.getString(R.string.livetv_backup_relay_error_decrypt)
    BackupRelayDownloadOutcome.NotABackup ->
        context.getString(R.string.livetv_backup_relay_error_not_a_backup)
    is BackupRelayDownloadOutcome.RateLimited -> {
        val retryAfter = outcome.retryAfterSeconds
        if (retryAfter != null && retryAfter > 0L) {
            context.getString(R.string.livetv_backup_relay_error_rate_limited_seconds, retryAfter)
        } else {
            context.getString(R.string.livetv_backup_relay_error_rate_limited)
        }
    }
    BackupRelayDownloadOutcome.ServerUnavailable ->
        context.getString(R.string.livetv_backup_relay_error_unavailable)
    BackupRelayDownloadOutcome.NetworkError ->
        context.getString(R.string.livetv_backup_relay_error_network)
}
