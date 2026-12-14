// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.pin

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvDialogAction
import app.grainwave.livetv.phone.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvFieldGroup
import app.grainwave.livetv.phone.ui.LiveTvFieldSeparator
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.pin.PinResult
import kotlinx.coroutines.delay

/** Feedback state returned by [LiveTvPin.verify], [LiveTvPin.change], or [LiveTvPin.clear]. */
internal data class PinVerifyUiState(
    val isError: Boolean = false,
    val remainingAttempts: Int? = null,
    val pauseUntilMs: Long? = null,
)

internal fun PinVerifyUiState.withPinResult(result: PinResult): PinVerifyUiState =
    when (result) {
        PinResult.Ok -> PinVerifyUiState()
        is PinResult.Wrong ->
            PinVerifyUiState(
                isError = true,
                remainingAttempts = result.remainingBeforePause,
                pauseUntilMs = null,
            )
        is PinResult.Paused ->
            PinVerifyUiState(
                isError = true,
                remainingAttempts = null,
                pauseUntilMs = result.untilEpochMs,
            )
    }

/**
 * Shared phone PIN verification dialog used for unlocking adult groups, source edit/delete,
 * hidden-channel manager entry, and PIN removal.
 */
@Composable
internal fun LiveTvPinPromptDialog(
    isError: Boolean,
    remainingAttempts: Int?,
    pauseUntilMs: Long?,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.livetv_pin_enter_title),
    body: String? = null,
    hint: String = stringResource(R.string.livetv_pin_enter_hint),
    confirmLabel: String = stringResource(R.string.livetv_pin_unlock_confirm),
    isSubmitting: Boolean = false,
) {
    var pinInput by remember { mutableStateOf("") }
    val remainingPauseMs = rememberRemainingPauseMs(pauseUntilMs)
    val isPaused = remainingPauseMs > 0L

    LiveTvPhoneDialog(
        title = title,
        icon = Icons.Outlined.LockOpen,
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = confirmLabel,
                onClick = { onSubmit(pinInput) },
                style = LiveTvDialogActionStyle.Primary,
                enabled = !isSubmitting && !isPaused && pinInput.length >= LiveTvPin.MIN_PIN_LENGTH,
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_pin_cancel),
                onClick = onDismiss,
                enabled = !isSubmitting,
            ),
        ),
    ) {
        if (!body.isNullOrBlank()) {
            Text(
                text = body,
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.DialogBody,
            )
        }
        LiveTvTextField(
            value = pinInput,
            onValueChange = { raw -> pinInput = sanitizePinDigits(raw) },
            placeholder = hint,
            icon = Icons.Outlined.Lock,
            isSecure = true,
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Done,
            isError = isError || isPaused,
        )
        LiveTvPinErrorFeedback(
            isError = isError,
            remainingAttempts = remainingAttempts,
            remainingPauseMs = remainingPauseMs,
        )
    }
}

/** Dialog for creating the app-wide Live TV PIN (enter + confirm, 4–8 digits). */
@Composable
internal fun LiveTvSetPinDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(R.string.livetv_pin_set_title),
    body: String = stringResource(R.string.livetv_pin_set_body),
    isSubmitting: Boolean = false,
) {
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<PinFormError?>(null) }

    LiveTvPhoneDialog(
        title = title,
        icon = Icons.Outlined.Lock,
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_pin_set_confirm),
                onClick = {
                    validationError = validateNewPinPair(newPin, confirmPin)
                    if (validationError == null) {
                        onConfirm(newPin)
                    }
                },
                style = LiveTvDialogActionStyle.Primary,
                enabled = !isSubmitting && newPin.isNotEmpty() && confirmPin.isNotEmpty(),
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_pin_cancel),
                onClick = onDismiss,
                enabled = !isSubmitting,
            ),
        ),
    ) {
        Text(
            text = body,
            style = LiveTvPhoneText.RowDescription,
            color = LiveTvPhoneColors.DialogBody,
        )
        LiveTvFieldGroup(isError = validationError != null) {
            LiveTvTextField(
                value = newPin,
                onValueChange = { raw ->
                    newPin = sanitizePinDigits(raw)
                    validationError = null
                },
                placeholder = stringResource(R.string.livetv_pin_new_hint),
                icon = Icons.Outlined.Lock,
                isSecure = true,
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Next,
                isError = validationError == PinFormError.INVALID_FORMAT,
            )
            LiveTvFieldSeparator()
            LiveTvTextField(
                value = confirmPin,
                onValueChange = { raw ->
                    confirmPin = sanitizePinDigits(raw)
                    validationError = null
                },
                placeholder = stringResource(R.string.livetv_pin_confirm_hint),
                icon = Icons.Outlined.Lock,
                isSecure = true,
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done,
                isError = validationError == PinFormError.MISMATCH,
            )
        }
        PinFormErrorText(validationError)
    }
}

/** Dialog for changing the app-wide Live TV PIN (current + new + confirm). */
@Composable
internal fun LiveTvChangePinDialog(
    verifyState: PinVerifyUiState,
    onSubmit: (currentPin: String, newPin: String) -> Unit,
    onDismiss: () -> Unit,
    isSubmitting: Boolean = false,
) {
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<PinFormError?>(null) }
    val remainingPauseMs = rememberRemainingPauseMs(verifyState.pauseUntilMs)
    val isPaused = remainingPauseMs > 0L

    LiveTvPhoneDialog(
        title = stringResource(R.string.livetv_pin_change_title),
        icon = Icons.Outlined.Lock,
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_pin_change_confirm),
                onClick = {
                    val error = validateNewPinPair(newPin, confirmPin)
                    validationError = error
                    if (error == null) {
                        onSubmit(currentPin, newPin)
                    }
                },
                style = LiveTvDialogActionStyle.Primary,
                enabled =
                    !isSubmitting &&
                        !isPaused &&
                        currentPin.length >= LiveTvPin.MIN_PIN_LENGTH &&
                        newPin.isNotEmpty() &&
                        confirmPin.isNotEmpty(),
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_pin_cancel),
                onClick = onDismiss,
                enabled = !isSubmitting,
            ),
        ),
    ) {
        LiveTvTextField(
            value = currentPin,
            onValueChange = { raw -> currentPin = sanitizePinDigits(raw) },
            placeholder = stringResource(R.string.livetv_pin_current_hint),
            icon = Icons.Outlined.LockOpen,
            isSecure = true,
            keyboardType = KeyboardType.NumberPassword,
            imeAction = ImeAction.Next,
            isError = verifyState.isError || isPaused,
        )
        LiveTvFieldGroup(isError = validationError != null) {
            LiveTvTextField(
                value = newPin,
                onValueChange = { raw ->
                    newPin = sanitizePinDigits(raw)
                    validationError = null
                },
                placeholder = stringResource(R.string.livetv_pin_new_hint),
                icon = Icons.Outlined.Lock,
                isSecure = true,
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Next,
                isError = validationError == PinFormError.INVALID_FORMAT,
            )
            LiveTvFieldSeparator()
            LiveTvTextField(
                value = confirmPin,
                onValueChange = { raw ->
                    confirmPin = sanitizePinDigits(raw)
                    validationError = null
                },
                placeholder = stringResource(R.string.livetv_pin_confirm_hint),
                icon = Icons.Outlined.Lock,
                isSecure = true,
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done,
                isError = validationError == PinFormError.MISMATCH,
            )
        }
        if (validationError != null) {
            PinFormErrorText(validationError)
        } else {
            LiveTvPinErrorFeedback(
                isError = verifyState.isError,
                remainingAttempts = verifyState.remainingAttempts,
                remainingPauseMs = remainingPauseMs,
            )
        }
    }
}

private enum class PinFormError {
    INVALID_FORMAT,
    MISMATCH,
}

private fun validateNewPinPair(
    pin: String,
    confirm: String,
): PinFormError? =
    when {
        !LiveTvPin.isValidPin(pin) -> PinFormError.INVALID_FORMAT
        pin != confirm -> PinFormError.MISMATCH
        else -> null
    }

private fun sanitizePinDigits(raw: String): String =
    raw.filter { it in '0'..'9' }.take(LiveTvPin.MAX_PIN_LENGTH)

@Composable
private fun rememberRemainingPauseMs(pauseUntilMs: Long?): Long {
    var nowMs by remember(pauseUntilMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(pauseUntilMs) {
        val target = pauseUntilMs ?: return@LaunchedEffect
        while (nowMs < target) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    return pauseUntilMs?.let { (it - nowMs).coerceAtLeast(0L) } ?: 0L
}

@Composable
private fun PinFormErrorText(error: PinFormError?) {
    when (error) {
        PinFormError.INVALID_FORMAT ->
            LiveTvErrorText(text = stringResource(R.string.livetv_pin_error_format))
        PinFormError.MISMATCH ->
            LiveTvErrorText(text = stringResource(R.string.livetv_pin_error_mismatch))
        null -> Unit
    }
}

@Composable
private fun LiveTvPinErrorFeedback(
    isError: Boolean,
    remainingAttempts: Int?,
    remainingPauseMs: Long,
) {
    if (remainingPauseMs > 0L) {
        val remainingSeconds = ((remainingPauseMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        val duration =
            if (remainingSeconds < 60) {
                stringResource(R.string.livetv_pin_pause_seconds, remainingSeconds)
            } else {
                val minutes = ((remainingSeconds + 59) / 60).coerceAtLeast(1)
                stringResource(R.string.livetv_pin_pause_minutes, minutes)
            }
        LiveTvErrorText(text = stringResource(R.string.livetv_pin_paused, duration))
    } else if (isError) {
        val errorText =
            if (remainingAttempts != null && remainingAttempts > 0) {
                pluralStringResource(
                    R.plurals.livetv_pin_error_attempts,
                    remainingAttempts,
                    remainingAttempts,
                )
            } else {
                stringResource(R.string.livetv_pin_error_wrong)
            }
        LiveTvErrorText(text = errorText)
    }
}
