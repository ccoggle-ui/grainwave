// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)

package app.grainwave.livetv.tv.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.CardBorder
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.CardGlow
import androidx.tv.material3.CardScale
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

internal enum class LiveTvPillVariant {
    Filled,
    Hollow,
    Ghost,
}

/**
 * Host `TvHeroActionPill` parity: capsule action button whose focused state
 * always inverts to a solid `#EDEDED` pill with `#000000` ink.
 */
@Composable
internal fun LiveTvHeroActionPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    variant: LiveTvPillVariant = LiveTvPillVariant.Filled,
    focusRequester: FocusRequester? = null,
    heightOverride: Dp? = null,
    horizontalPaddingOverride: Dp? = null,
    iconSizeOverride: Dp? = null,
    iconLabelSpacingOverride: Dp? = null,
    selected: Boolean = false,
    labelStyle: TextStyle = LiveTvType.dialogButton(),
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val (baseRestBg, restFg, baseRestBorder) = when (variant) {
        LiveTvPillVariant.Filled -> Triple(
            Color.White.copy(alpha = 0.92f),
            LiveTvColors.DarkInk,
            Color.White.copy(alpha = 0.42f),
        )
        LiveTvPillVariant.Hollow -> Triple(
            LiveTvColors.PillHollowFill,
            Color.White,
            LiveTvColors.PillHollowBorder,
        )
        LiveTvPillVariant.Ghost -> Triple(
            LiveTvColors.PillGhostFill,
            Color.White.copy(alpha = 0.85f),
            Color.Transparent,
        )
    }
    val restBg = if (selected) LiveTvColors.SelectedRest else baseRestBg
    val restBorder = if (selected) LiveTvColors.CardFocusBorder else baseRestBorder
    val controlHeight = heightOverride ?: when (variant) {
        LiveTvPillVariant.Filled -> 44.dp
        LiveTvPillVariant.Hollow -> 40.dp
        LiveTvPillVariant.Ghost -> 38.dp
    }
    val horizontalPadding = horizontalPaddingOverride ?: when (variant) {
        LiveTvPillVariant.Filled -> 26.dp
        LiveTvPillVariant.Hollow -> 22.dp
        LiveTvPillVariant.Ghost -> 16.dp
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.PillShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = restBg,
            contentColor = restFg,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.DarkInk,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.DarkInk,
            disabledContainerColor = restBg.copy(alpha = 0.45f),
            disabledContentColor = restFg.copy(alpha = 0.45f),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        border = ClickableSurfaceDefaults.border(
            border = if (restBorder != Color.Transparent) {
                Border(BorderStroke(1.2.dp, restBorder), shape = LiveTvShapes.PillShape)
            } else {
                Border.None
            },
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        glow = ClickableSurfaceDefaults.glow(
            focusedGlow = Glow(
                elevationColor = Color.White.copy(alpha = 0.20f),
                elevation = 16.dp,
            ),
        ),
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .height(controlHeight)
                .padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(
                        iconSizeOverride ?: if (variant == LiveTvPillVariant.Filled) 18.dp else 16.dp,
                    ),
                )
                if (label.isNotBlank()) {
                    Spacer(modifier = Modifier.width(iconLabelSpacingOverride ?: 8.dp))
                }
            }
            if (label.isNotBlank()) {
                Text(
                    text = label,
                    style = labelStyle,
                    color = (if (isFocused) LiveTvColors.DarkInk else restFg)
                        .copy(alpha = if (enabled) 1f else 0.48f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Host `TvFilterChip` parity: capsule chip with subtle border at rest,
 * translucent or solid Paper when selected, and solid `#EDEDED` inversion on focus.
 *
 * When [distinctSelectedFromFocus] is true (used for secondary sub-tabs), a selected
 * unfocused tab shows `ChromeSelectedFill` (`White@0.14`) with a hairline border so
 * it never competes visually with the focused control elsewhere on the screen.
 */
@Composable
internal fun LiveTvFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    distinctSelectedFromFocus: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
    textStyle: TextStyle = LiveTvType.tabLabel(),
) {
    val restBg = when {
        selected && distinctSelectedFromFocus -> LiveTvColors.SelectedRest
        selected -> LiveTvColors.Paper
        else -> Color.Transparent
    }
    val restFg = when {
        selected && distinctSelectedFromFocus -> LiveTvColors.Paper
        selected -> LiveTvColors.DarkInk
        else -> Color.White.copy(alpha = 0.82f)
    }
    val restBorder = when {
        selected && distinctSelectedFromFocus -> Border(
            BorderStroke(1.dp, LiveTvColors.SelectedBorder),
            shape = LiveTvShapes.PillShape,
        )
        selected -> Border.None
        else -> Border(
            BorderStroke(1.dp, LiveTvColors.ChipRestBorder),
            shape = LiveTvShapes.PillShape,
        )
    }

    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.PillShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = restBg,
            contentColor = restFg,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.DarkInk,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.DarkInk,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        border = ClickableSurfaceDefaults.border(
            border = restBorder,
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier.padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = textStyle,
                maxLines = 1,
            )
        }
    }
}

/** Host `TvSectionHeader` parity. */
@Composable
internal fun LiveTvSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    icon: ImageVector? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!eyebrow.isNullOrBlank()) {
            Text(
                text = eyebrow.liveTvDisplayUppercase(),
                style = LiveTvType.eyebrow(),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = LiveTvColors.Paper,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = title,
                style = LiveTvType.sectionHeader(),
                color = LiveTvColors.Paper,
            )
        }
    }
}

internal data class LiveTvCardFocus(
    val scale: CardScale,
    val border: CardBorder,
    val glow: CardGlow,
)

/** Host `siloCardDefaults` parity for `tv.material3.Card`. */
@Composable
internal fun liveTvCardDefaults(
    shape: Shape = LiveTvShapes.CellShape,
    focusedScale: Float = 1.05f,
): LiveTvCardFocus {
    val focusedOutline = Border(
        border = BorderStroke(2.dp, LiveTvColors.CardFocusBorder),
        shape = shape,
    )
    val restOutline = Border(
        border = BorderStroke(1.dp, LiveTvColors.CardBorder),
        shape = shape,
    )
    return LiveTvCardFocus(
        scale = CardDefaults.scale(focusedScale = focusedScale),
        border = CardDefaults.border(
            border = restOutline,
            focusedBorder = focusedOutline,
        ),
        glow = CardDefaults.glow(
            focusedGlow = Glow(
                elevationColor = LiveTvColors.CardShadow,
                elevation = 12.dp,
            ),
        ),
    )
}

/**
 * Host `TvMarqueeField`-aligned D-pad-safe text field: dark glass at rest, solid
 * `#EDEDED` with `#000000` ink on focus (`Border.None`), `10.dp` corners, and
 * explicit Up/Down/Tab focus traversal so D-pad navigation is never trapped inside
 * single-line or multiline inputs.
 *
 * When composed inside a [LiveTvSelectToShowImeHost], D-pad focus arrivals do not
 * auto-summon the TV soft keyboard; pressing SELECT/Enter opens it explicitly, and
 * `ImeAction.Next` hands the open keyboard session across fields cleanly.
 */
@Composable
internal fun LiveTvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    fieldDescription: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    isError: Boolean = false,
    maskInput: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 3,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    upFocus: FocusRequester? = null,
    downFocus: FocusRequester? = null,
    nextFocus: FocusRequester? = null,
    previousFocus: FocusRequester? = null,
    fieldModifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val inputMode = LocalInputModeManager.current.inputMode
    val imeVisible = WindowInsets.isImeVisible
    val imeGate = LocalLiveTvSelectToShowImeGate.current
    val gateToken = remember { Any() }
    val sawSelectKeyDown = remember { AtomicBoolean(false) }
    var focused by remember { mutableStateOf(false) }
    var imeRequested by remember { mutableStateOf(false) }

    DisposableEffect(imeGate, gateToken) {
        onDispose {
            // If this field held/requested the IME when it left the composition
            // (e.g. a wizard step change), hide the keyboard so it cannot stay
            // stuck on screen inside the long-lived IME host. `isOpen` also
            // covers a parked token whose focus loss already cleared the flags.
            val heldIme = focused || imeRequested || imeGate?.isOpen == true
            imeGate?.close(gateToken)
            if (heldIme) {
                keyboardController?.hide()
            }
        }
    }

    // Drop a parked handoff one frame after focus leaves if no sibling claimed it.
    LaunchedEffect(focused) {
        if (focused) return@LaunchedEffect
        withFrameNanos { }
        imeGate?.close(gateToken)
    }

    // Safety net when the host is absent: without the interceptor gating the
    // platform text input, drop a keyboard that appears on D-pad focus
    // without an explicit SELECT request.
    LaunchedEffect(focused, imeRequested, inputMode, imeVisible) {
        if (imeGate == null && focused && !imeRequested && inputMode != InputMode.Touch && imeVisible) {
            withFrameNanos { }
            keyboardController?.hide()
        }
    }

    val containerColor = when {
        focused -> LiveTvColors.Paper
        isError -> LiveTvColors.StopRest
        else -> LiveTvColors.RowRest
    }
    val borderColor = when {
        focused -> Color.Transparent
        isError -> LiveTvColors.StopText.copy(alpha = 0.8f)
        else -> LiveTvColors.ChipRestBorder
    }
    val inkColor = if (focused) LiveTvColors.DarkInk else LiveTvColors.Paper
    val hintColor = if (focused) LiveTvColors.DarkInk.copy(alpha = 0.45f) else LiveTvColors.Graphite

    val effectiveNext = nextFocus ?: downFocus
    val effectivePrevious = previousFocus ?: upFocus

    fun handleImeAction() {
        when (imeAction) {
            ImeAction.Next -> {
                imeGate?.park(gateToken)
                if (onImeAction != null) {
                    onImeAction()
                } else {
                    moveLiveTvFieldFocus(effectiveNext, FocusDirection.Next, focusManager)
                }
            }

            else -> {
                imeRequested = false
                imeGate?.close(gateToken)
                keyboardController?.hide()
                onImeAction?.invoke()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvDimens.FieldHeight)
            .clip(LiveTvShapes.FieldShape)
            .background(containerColor, LiveTvShapes.FieldShape)
            .border(width = if (isError && !focused) 1.5.dp else 1.dp, color = borderColor, shape = LiveTvShapes.FieldShape)
            .semantics { contentDescription = fieldDescription }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            maxLines = maxLines,
            visualTransformation = if (maskInput) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (maskInput) KeyboardType.Password else keyboardType,
                imeAction = imeAction,
                autoCorrectEnabled = false,
                showKeyboardOnFocus = false,
            ),
            keyboardActions = KeyboardActions(
                onNext = { handleImeAction() },
                onDone = { handleImeAction() },
                onGo = { handleImeAction() },
                onSearch = { handleImeAction() },
                onSend = { handleImeAction() },
            ),
            textStyle = LiveTvType.settingsRow().copy(color = inkColor),
            cursorBrush = SolidColor(inkColor),
            modifier = fieldModifier
                .fillMaxWidth()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .focusProperties {
                    if (upFocus != null) up = upFocus
                    if (downFocus != null) down = downFocus
                    if (effectiveNext != null) next = effectiveNext
                    if (effectivePrevious != null) previous = effectivePrevious
                }
                .onFocusChanged { focusState ->
                    val isNowFocused = focusState.isFocused
                    if (isNowFocused) {
                        if (imeVisible && imeGate?.isOpen == true) {
                            imeGate.open(gateToken)
                            imeRequested = true
                        }
                    } else {
                        imeRequested = false
                        sawSelectKeyDown.set(false)
                        if (imeVisible) imeGate?.park(gateToken) else imeGate?.close(gateToken)
                    }
                    focused = isNowFocused
                }
                .onPreviewKeyEvent { event ->
                    val isSelectKey = event.key == Key.DirectionCenter ||
                        event.key == Key.Enter ||
                        event.key == Key.NumPadEnter
                    when {
                        event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown -> {
                            imeRequested = false
                            imeGate?.closeAll()
                            keyboardController?.hide()
                            moveLiveTvFieldFocus(downFocus, FocusDirection.Down, focusManager)
                            true
                        }

                        event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp -> {
                            imeRequested = false
                            imeGate?.closeAll()
                            keyboardController?.hide()
                            moveLiveTvFieldFocus(upFocus, FocusDirection.Up, focusManager)
                            true
                        }

                        event.type == KeyEventType.KeyDown && event.key == Key.Tab -> {
                            imeRequested = false
                            imeGate?.closeAll()
                            keyboardController?.hide()
                            if (event.isShiftPressed) {
                                moveLiveTvFieldFocus(effectivePrevious, FocusDirection.Previous, focusManager)
                            } else {
                                moveLiveTvFieldFocus(effectiveNext, FocusDirection.Next, focusManager)
                            }
                            true
                        }

                        isSelectKey && event.type == KeyEventType.KeyDown -> {
                            val gateClosed = imeGate != null && !imeVisible && !imeGate.isOpen
                            if (event.key == Key.DirectionCenter || gateClosed) {
                                sawSelectKeyDown.set(true)
                                true
                            } else {
                                false
                            }
                        }

                        isSelectKey && event.type == KeyEventType.KeyUp -> {
                            if (sawSelectKeyDown.compareAndSet(true, false)) {
                                imeRequested = true
                                imeGate?.open(gateToken)
                                keyboardController?.show()
                                true
                            } else {
                                // Swallow stray KeyUp when a button's SELECT moved focus here
                                // so it never pops the keyboard uninvited.
                                imeGate != null && !imeVisible && !imeGate.isOpen
                            }
                        }

                        else -> false
                    }
                },
            decorationBox = { innerTextField ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (leadingIcon != null) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = hintColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = hint,
                                style = LiveTvType.settingsRow(),
                                color = hintColor,
                                maxLines = if (singleLine) 1 else maxLines,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                }
            },
        )
    }
}

/**
 * Pure Foundation indeterminate spinner so `:livetv-tv` does not need a
 * dependency on `androidx.compose.material3`.
 */
@Composable
internal fun LiveTvSpinner(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    color: Color = LiveTvColors.Paper,
    strokeWidth: Dp = 3.dp,
) {
    val transition = rememberInfiniteTransition(label = "liveTvSpinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "liveTvSpinnerAngle",
    )
    Canvas(modifier = modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        drawArc(
            color = color.copy(alpha = 0.16f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        drawArc(
            color = color,
            startAngle = angle,
            sweepAngle = 240f,
            useCenter = false,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}

/** Host `TvLoadingScreen` parity. */
@Composable
internal fun LiveTvLoadingView(
    modifier: Modifier = Modifier,
    message: String? = null,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            LiveTvSpinner(size = 48.dp)
            if (!message.isNullOrBlank()) {
                Text(
                    text = message,
                    style = LiveTvType.dialogBody(),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Host `TvErrorScreen` parity using `LiveTvHeroActionPill`. */
@Composable
internal fun LiveTvErrorView(
    message: String,
    modifier: Modifier = Modifier,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
    retryFocusRequester: FocusRequester? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(LiveTvDimens.SafeArea),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                text = message,
                style = LiveTvType.dialogTitle(),
                color = LiveTvColors.Paper,
                textAlign = TextAlign.Center,
            )
            if (onRetry != null && !retryLabel.isNullOrBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LiveTvHeroActionPill(
                        label = retryLabel,
                        onClick = onRetry,
                        variant = LiveTvPillVariant.Filled,
                        focusRequester = retryFocusRequester,
                    )
                    if (onSecondary != null && !secondaryLabel.isNullOrBlank()) {
                        LiveTvHeroActionPill(
                            label = secondaryLabel,
                            onClick = onSecondary,
                            variant = LiveTvPillVariant.Hollow,
                        )
                    }
                }
            } else if (onSecondary != null && !secondaryLabel.isNullOrBlank()) {
                LiveTvHeroActionPill(
                    label = secondaryLabel,
                    onClick = onSecondary,
                    variant = LiveTvPillVariant.Hollow,
                )
            }
        }
    }
}
