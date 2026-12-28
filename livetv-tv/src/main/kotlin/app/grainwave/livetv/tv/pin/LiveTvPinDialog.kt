// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.pin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.pin.PinResult
import app.grainwave.livetv.security.VaultException
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Operation requested from [LiveTvPinDialog]. */
enum class LiveTvPinDialogMode {
    VERIFY,
    SET,
    CHANGE,
    REMOVE,
}

private enum class PinDialogStep {
    VERIFY,
    SET_NEW,
    SET_CONFIRM,
    CHANGE_CURRENT,
    CHANGE_NEW,
    CHANGE_CONFIRM,
    REMOVE_CURRENT,
}

private sealed interface PinDialogError {
    data object TooShort : PinDialogError

    data object Mismatch : PinDialogError

    data class Wrong(val remainingBeforePause: Int) : PinDialogError

    data object StorageError : PinDialogError
}

/**
 * Process-local reminder of an active PIN pause deadline so closing and immediately reopening
 * [LiveTvPinDialog] shows the live countdown without waiting for another failed attempt.
 */
internal object LiveTvPinPauseCache {
    @Volatile
    var untilEpochMs: Long = 0L
}

private val KeypadShape = RoundedCornerShape(10.dp)

/**
 * Ten-foot D-pad and remote-number-key PIN dialog supporting verify, set, change, and remove
 * flows against [LiveTvPin].
 *
 * Digits can be entered either via the remote's hardware 0–9 keys (plus Backspace/Delete) or by
 * navigating the on-screen 3×4 keypad with the D-pad. Entry is disabled while a wrong-attempt pause
 * is active, with focus moving to Cancel until the countdown finishes.
 */
@Composable
fun LiveTvPinDialog(
    mode: LiveTvPinDialogMode,
    liveTvPin: LiveTvPin,
    onSuccess: () -> Unit,
    onDismiss: () -> Unit,
    titleOverride: String? = null,
    subtitleOverride: String? = null,
) {
    val scope = rememberCoroutineScope()
    val initialStep = remember(mode) {
        when (mode) {
            LiveTvPinDialogMode.VERIFY -> PinDialogStep.VERIFY
            LiveTvPinDialogMode.SET -> PinDialogStep.SET_NEW
            LiveTvPinDialogMode.CHANGE -> PinDialogStep.CHANGE_CURRENT
            LiveTvPinDialogMode.REMOVE -> PinDialogStep.REMOVE_CURRENT
        }
    }

    var step by remember(mode) { mutableStateOf(initialStep) }
    var digits by remember(mode) { mutableStateOf("") }
    var verifiedCurrentPin by remember(mode) { mutableStateOf("") }
    var pendingNewPin by remember(mode) { mutableStateOf("") }
    var error by remember(mode) { mutableStateOf<PinDialogError?>(null) }
    var isBusy by remember(mode) { mutableStateOf(false) }
    var wrongPinFocusTick by remember(mode) { mutableIntStateOf(0) }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var pauseUntilEpochMs by remember(mode) {
        val cached = LiveTvPinPauseCache.untilEpochMs
        val initialPause = if (mode != LiveTvPinDialogMode.SET && cached > nowMs) cached else 0L
        mutableLongStateOf(initialPause)
    }
    val isPaused = pauseUntilEpochMs > nowMs

    LaunchedEffect(pauseUntilEpochMs) {
        if (pauseUntilEpochMs <= 0L) return@LaunchedEffect
        while (true) {
            val current = System.currentTimeMillis()
            nowMs = current
            if (current >= pauseUntilEpochMs) {
                pauseUntilEpochMs = 0L
                if (LiveTvPinPauseCache.untilEpochMs <= current) {
                    LiveTvPinPauseCache.untilEpochMs = 0L
                }
                break
            }
            delay(500L)
        }
    }

    // 3x4 keypad focus requesters: [0..8] = 1..9, [9] = Backspace, [10] = 0, [11] = OK.
    val keypadFocus = remember { Array(12) { FocusRequester() } }
    val cancelFocus = remember { FocusRequester() }
    var key1HasFocus by remember { mutableStateOf(false) }
    var cancelHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(isPaused, step, wrongPinFocusTick) {
        val target = if (isPaused) cancelFocus else keypadFocus[0]
        val isFocused: () -> Boolean = if (isPaused) {
            { cancelHasFocus }
        } else {
            { key1HasFocus }
        }
        requestFocusWhenAttached(stopWhen = isFocused) { target }
    }

    fun applyPaused(untilEpochMs: Long) {
        nowMs = System.currentTimeMillis()
        pauseUntilEpochMs = untilEpochMs
        LiveTvPinPauseCache.untilEpochMs = untilEpochMs
        digits = ""
        error = null
    }

    fun clearPause() {
        pauseUntilEpochMs = 0L
        LiveTvPinPauseCache.untilEpochMs = 0L
    }

    fun appendDigit(ch: Char) {
        if (isPaused || isBusy) return
        if (digits.length >= LiveTvPin.MAX_PIN_LENGTH) return
        digits += ch
        error = null
    }

    fun deleteLastDigit() {
        if (isPaused || isBusy || digits.isEmpty()) return
        digits = digits.dropLast(1)
        error = null
    }

    fun handleBack() {
        if (isBusy) return
        when (step) {
            PinDialogStep.SET_CONFIRM -> {
                step = PinDialogStep.SET_NEW
                digits = ""
                pendingNewPin = ""
                error = null
            }

            PinDialogStep.CHANGE_CONFIRM -> {
                step = PinDialogStep.CHANGE_NEW
                digits = ""
                pendingNewPin = ""
                error = null
            }

            PinDialogStep.CHANGE_NEW -> {
                step = PinDialogStep.CHANGE_CURRENT
                digits = ""
                verifiedCurrentPin = ""
                error = null
            }

            else -> onDismiss()
        }
    }

    fun submitPin() {
        if (isPaused || isBusy) return
        val entered = digits
        if (!LiveTvPin.isValidPin(entered)) {
            error = PinDialogError.TooShort
            return
        }

        when (step) {
            PinDialogStep.VERIFY -> {
                isBusy = true
                scope.launch {
                    try {
                        when (val result = liveTvPin.verify(entered)) {
                            PinResult.Ok -> {
                                clearPause()
                                onSuccess()
                            }

                            is PinResult.Wrong -> {
                                digits = ""
                                error = PinDialogError.Wrong(result.remainingBeforePause)
                                wrongPinFocusTick++
                            }

                            is PinResult.Paused -> applyPaused(result.untilEpochMs)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: VaultException) {
                        digits = ""
                        error = PinDialogError.StorageError
                    } finally {
                        isBusy = false
                    }
                }
            }

            PinDialogStep.SET_NEW -> {
                pendingNewPin = entered
                digits = ""
                error = null
                step = PinDialogStep.SET_CONFIRM
            }

            PinDialogStep.SET_CONFIRM -> {
                if (entered != pendingNewPin) {
                    digits = ""
                    error = PinDialogError.Mismatch
                    return
                }
                isBusy = true
                scope.launch {
                    try {
                        liveTvPin.set(entered)
                        liveTvPin.verify(entered)
                        clearPause()
                        onSuccess()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: VaultException) {
                        digits = ""
                        error = PinDialogError.StorageError
                    } finally {
                        isBusy = false
                    }
                }
            }

            PinDialogStep.CHANGE_CURRENT -> {
                isBusy = true
                scope.launch {
                    try {
                        when (val result = liveTvPin.verify(entered)) {
                            PinResult.Ok -> {
                                clearPause()
                                verifiedCurrentPin = entered
                                digits = ""
                                error = null
                                step = PinDialogStep.CHANGE_NEW
                            }

                            is PinResult.Wrong -> {
                                digits = ""
                                error = PinDialogError.Wrong(result.remainingBeforePause)
                                wrongPinFocusTick++
                            }

                            is PinResult.Paused -> applyPaused(result.untilEpochMs)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: VaultException) {
                        digits = ""
                        error = PinDialogError.StorageError
                    } finally {
                        isBusy = false
                    }
                }
            }

            PinDialogStep.CHANGE_NEW -> {
                pendingNewPin = entered
                digits = ""
                error = null
                step = PinDialogStep.CHANGE_CONFIRM
            }

            PinDialogStep.CHANGE_CONFIRM -> {
                if (entered != pendingNewPin) {
                    digits = ""
                    error = PinDialogError.Mismatch
                    return
                }
                val currentPin = verifiedCurrentPin
                isBusy = true
                scope.launch {
                    try {
                        when (val result = liveTvPin.change(currentPin, entered)) {
                            PinResult.Ok -> {
                                clearPause()
                                onSuccess()
                            }

                            is PinResult.Wrong -> {
                                verifiedCurrentPin = ""
                                pendingNewPin = ""
                                digits = ""
                                step = PinDialogStep.CHANGE_CURRENT
                                error = PinDialogError.Wrong(result.remainingBeforePause)
                                wrongPinFocusTick++
                            }

                            is PinResult.Paused -> {
                                verifiedCurrentPin = ""
                                pendingNewPin = ""
                                step = PinDialogStep.CHANGE_CURRENT
                                applyPaused(result.untilEpochMs)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: VaultException) {
                        digits = ""
                        error = PinDialogError.StorageError
                    } finally {
                        isBusy = false
                    }
                }
            }

            PinDialogStep.REMOVE_CURRENT -> {
                isBusy = true
                scope.launch {
                    try {
                        when (val result = liveTvPin.clear(entered)) {
                            PinResult.Ok -> {
                                clearPause()
                                onSuccess()
                            }

                            is PinResult.Wrong -> {
                                digits = ""
                                error = PinDialogError.Wrong(result.remainingBeforePause)
                                wrongPinFocusTick++
                            }

                            is PinResult.Paused -> applyPaused(result.untilEpochMs)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: VaultException) {
                        digits = ""
                        error = PinDialogError.StorageError
                    } finally {
                        isBusy = false
                    }
                }
            }
        }
    }

    val title = when (step) {
        PinDialogStep.VERIFY -> titleOverride ?: stringResource(R.string.livetv_pin_verify_title)
        PinDialogStep.SET_NEW -> titleOverride ?: stringResource(R.string.livetv_pin_set_title)
        PinDialogStep.SET_CONFIRM -> stringResource(R.string.livetv_pin_confirm_title)
        PinDialogStep.CHANGE_CURRENT -> stringResource(R.string.livetv_pin_change_title)
        PinDialogStep.CHANGE_NEW -> stringResource(R.string.livetv_pin_change_new_title)
        PinDialogStep.CHANGE_CONFIRM -> stringResource(R.string.livetv_pin_change_confirm_title)
        PinDialogStep.REMOVE_CURRENT -> stringResource(R.string.livetv_pin_remove_title)
    }
    val subtitle = when (step) {
        PinDialogStep.VERIFY -> subtitleOverride ?: stringResource(R.string.livetv_pin_verify_subtitle)
        PinDialogStep.SET_NEW -> subtitleOverride ?: stringResource(R.string.livetv_pin_set_subtitle)
        PinDialogStep.SET_CONFIRM -> stringResource(R.string.livetv_pin_confirm_subtitle)
        PinDialogStep.CHANGE_CURRENT -> stringResource(R.string.livetv_pin_change_current_subtitle)
        PinDialogStep.CHANGE_NEW -> stringResource(R.string.livetv_pin_change_new_subtitle)
        PinDialogStep.CHANGE_CONFIRM -> stringResource(R.string.livetv_pin_confirm_subtitle)
        PinDialogStep.REMOVE_CURRENT -> stringResource(R.string.livetv_pin_remove_subtitle)
    }

    val statusErrorText: String? = when {
        isPaused -> {
            val remainingMs = (pauseUntilEpochMs - nowMs).coerceAtLeast(1L)
            val remainingSeconds = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            if (remainingSeconds < 60) {
                stringResource(R.string.livetv_pin_error_paused_seconds, remainingSeconds)
            } else {
                val remainingMinutes = (remainingSeconds + 59) / 60
                stringResource(R.string.livetv_pin_error_paused_minutes, remainingMinutes)
            }
        }

        error is PinDialogError.TooShort -> stringResource(R.string.livetv_pin_error_too_short)
        error is PinDialogError.Mismatch -> stringResource(R.string.livetv_pin_error_mismatch)
        error is PinDialogError.Wrong -> {
            val remaining = (error as PinDialogError.Wrong).remainingBeforePause
            pluralStringResource(R.plurals.livetv_pin_error_wrong, remaining, remaining)
        }
        error is PinDialogError.StorageError -> stringResource(R.string.livetv_pin_error_storage)

        else -> null
    }

    val dotsDescription = stringResource(R.string.livetv_pin_dots_cd, digits.length)
    val backspaceCd = stringResource(R.string.livetv_pin_key_backspace_cd)
    val okLabel = stringResource(R.string.livetv_pin_key_ok)
    val okCd = stringResource(R.string.livetv_pin_key_ok_cd)
    val cancelLabel = stringResource(R.string.livetv_pin_cancel)
    // Keep keypad focusable while busy (rule 5) so focus stays put on failure; disable only when paused.
    val keypadEnabled = !isPaused
    val canConfirm = digits.length in LiveTvPin.MIN_PIN_LENGTH..LiveTvPin.MAX_PIN_LENGTH

    BackHandler(onBack = ::handleBack)

    Dialog(
        onDismissRequest = ::handleBack,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .safeDrawingPadding()
                .padding(horizontal = LiveTvDimens.SafeAreaX, vertical = LiveTvDimens.SafeAreaVertical)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val digit = pinDigitFromKey(event.key)
                    if (digit != null) {
                        appendDigit(digit)
                        return@onPreviewKeyEvent true
                    }
                    if (event.key == Key.Backspace || event.key == Key.Delete) {
                        deleteLastDigit()
                        return@onPreviewKeyEvent true
                    }
                    false
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(420.dp)
                    .liveTvDialogSurface()
                    .focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = title,
                    style = LiveTvType.dialogTitle(),
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = subtitle,
                    style = LiveTvType.paneSubtitle(),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )

                PinMaskedDots(
                    enteredCount = digits.length,
                    isError = statusErrorText != null,
                    contentDescriptionText = dotsDescription,
                    modifier = Modifier.padding(top = 14.dp),
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 24.dp)
                        .padding(top = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (statusErrorText != null) {
                        Text(
                            text = statusErrorText,
                            style = LiveTvType.rowDetail(),
                            color = LiveTvColors.StopText,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                                error(statusErrorText)
                            },
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val digitRows = listOf(
                        listOf('1', '2', '3'),
                        listOf('4', '5', '6'),
                        listOf('7', '8', '9'),
                    )
                    digitRows.forEachIndexed { rowIndex, rowDigits ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowDigits.forEachIndexed { colIndex, digitChar ->
                                val cellIndex = rowIndex * 3 + colIndex
                                PinKeypadButton(
                                    label = digitChar.toString(),
                                    enabled = keypadEnabled,
                                    busy = isBusy,
                                    onClick = { appendDigit(digitChar) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(keypadFocus[cellIndex])
                                        .then(
                                            if (cellIndex == 0) {
                                                Modifier.onFocusChanged { key1HasFocus = it.isFocused }
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .focusProperties {
                                            if (rowIndex > 0) up = keypadFocus[(rowIndex - 1) * 3 + colIndex]
                                            down = keypadFocus[(rowIndex + 1) * 3 + colIndex]
                                            if (colIndex > 0) left = keypadFocus[rowIndex * 3 + (colIndex - 1)]
                                            if (colIndex < 2) right = keypadFocus[rowIndex * 3 + (colIndex + 1)]
                                        },
                                )
                            }
                        }
                    }

                    // Bottom keypad row: Backspace, 0, OK.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PinKeypadButton(
                            icon = Icons.AutoMirrored.Outlined.Backspace,
                            iconContentDescription = backspaceCd,
                            enabled = keypadEnabled,
                            busy = isBusy,
                            muted = digits.isEmpty(),
                            onClick = ::deleteLastDigit,
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(keypadFocus[9])
                                .focusProperties {
                                    up = keypadFocus[6]
                                    down = cancelFocus
                                    right = keypadFocus[10]
                                },
                        )
                        PinKeypadButton(
                            label = "0",
                            enabled = keypadEnabled,
                            busy = isBusy,
                            onClick = { appendDigit('0') },
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(keypadFocus[10])
                                .focusProperties {
                                    up = keypadFocus[7]
                                    down = cancelFocus
                                    left = keypadFocus[9]
                                    right = keypadFocus[11]
                                },
                        )
                        PinKeypadButton(
                            label = okLabel,
                            accessibilityDescription = okCd,
                            enabled = keypadEnabled,
                            busy = isBusy,
                            emphasized = canConfirm,
                            muted = !canConfirm,
                            onClick = ::submitPin,
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(keypadFocus[11])
                                .focusProperties {
                                    up = keypadFocus[8]
                                    down = cancelFocus
                                    left = keypadFocus[10]
                                },
                        )
                    }
                }

                LiveTvDialogButton(
                    label = cancelLabel,
                    onClick = { if (!isBusy) onDismiss() },
                    style = LiveTvDialogActionStyle.Default,
                    modifier = Modifier
                        .padding(top = 14.dp)
                        .alpha(if (isBusy) 0.4f else 1f)
                        .then(if (isBusy) Modifier.semantics { disabled() } else Modifier)
                        .focusRequester(cancelFocus)
                        .onFocusChanged { cancelHasFocus = it.isFocused }
                        .focusProperties {
                            if (keypadEnabled) up = keypadFocus[10]
                        },
                )
            }
        }
    }
}

@Composable
private fun PinMaskedDots(
    enteredCount: Int,
    isError: Boolean,
    contentDescriptionText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.semantics { contentDescription = contentDescriptionText },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (index in 0 until LiveTvPin.MAX_PIN_LENGTH) {
            val filled = index < enteredCount
            val requiredSlot = index < LiveTvPin.MIN_PIN_LENGTH
            val fillColor = when {
                filled && isError -> LiveTvColors.StopText
                filled -> LiveTvColors.Paper
                else -> Color.Transparent
            }
            val borderColor = when {
                filled -> fillColor
                isError && requiredSlot -> LiveTvColors.StopText.copy(alpha = 0.7f)
                requiredSlot -> LiveTvColors.Paper.copy(alpha = 0.48f)
                else -> LiveTvColors.Paper.copy(alpha = 0.20f)
            }
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(fillColor)
                    .border(1.5.dp, borderColor, CircleShape),
            )
        }
    }
}

@Composable
private fun PinKeypadButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: ImageVector? = null,
    iconContentDescription: String? = null,
    accessibilityDescription: String? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    emphasized: Boolean = false,
    muted: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val interactive = enabled && !busy
    val restContainer = when {
        emphasized -> LiveTvColors.SelectedRest
        else -> LiveTvColors.RowRest
    }
    val contentAlpha = when {
        !interactive -> 0.35f
        isFocused -> 1f
        muted -> 0.52f
        else -> 1f
    }
    val foreground = (if (isFocused) LiveTvColors.DarkInk else LiveTvColors.Paper).copy(alpha = contentAlpha)

    Surface(
        onClick = { if (!busy) onClick() },
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = KeypadShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = restContainer,
            contentColor = LiveTvColors.Paper,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.DarkInk,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.DarkInk,
            disabledContainerColor = LiveTvColors.RowRest.copy(alpha = 0.45f),
            disabledContentColor = LiveTvColors.Paper.copy(alpha = 0.35f),
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, LiveTvColors.RowBorder), shape = KeypadShape),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .height(44.dp)
            .alpha(if (interactive) 1f else 0.5f)
            .then(if (busy) Modifier.semantics { disabled() } else Modifier)
            .then(
                if (accessibilityDescription != null) {
                    Modifier.semantics { contentDescription = accessibilityDescription }
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = iconContentDescription,
                    tint = foreground,
                    modifier = Modifier.size(20.dp),
                )
            } else if (label != null) {
                Text(
                    text = label,
                    style = LiveTvType.dialogButton().copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = foreground,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun pinDigitFromKey(key: Key): Char? = when (key) {
    Key.Zero, Key.NumPad0 -> '0'
    Key.One, Key.NumPad1 -> '1'
    Key.Two, Key.NumPad2 -> '2'
    Key.Three, Key.NumPad3 -> '3'
    Key.Four, Key.NumPad4 -> '4'
    Key.Five, Key.NumPad5 -> '5'
    Key.Six, Key.NumPad6 -> '6'
    Key.Seven, Key.NumPad7 -> '7'
    Key.Eight, Key.NumPad8 -> '8'
    Key.Nine, Key.NumPad9 -> '9'
    else -> null
}
