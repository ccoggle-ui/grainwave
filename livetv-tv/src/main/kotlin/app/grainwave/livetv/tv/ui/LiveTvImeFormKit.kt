// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(
    ExperimentalComposeUiApi::class,
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)

package app.grainwave.livetv.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation

/**
 * Fallback bottom clearance (dp) reserved when a floating TV soft keyboard (such as Gboard TV on
 * Chromecast with Google TV) reports `WindowInsets.isImeVisible == true` with a zero-height IME
 * inset frame. On a standard 1080p TV viewport (540 dp tall), 240 dp clears the floating keyboard
 * while leaving ~284 dp above it for the focused field, its label, and surrounding context.
 */
internal const val TV_FLOATING_IME_CLEARANCE_DP: Float = 240f

/** Upper bound on fallback IME clearance as a fraction of viewport height for shorter viewports. */
internal const val TV_FLOATING_IME_MAX_FRACTION: Float = 0.46f

private val LiveTvImeFieldBottomClearance: Dp = 28.dp
private val LiveTvFieldRestBottomClearance: Dp = 8.dp

/**
 * Computes the bottom padding (in dp) a TV form dialog should reserve so the focused text field
 * stays above the soft keyboard.
 *
 * - When the keyboard is closed and unrequested (and the platform inset is 0), returns `0f`.
 * - When the keyboard is visible or explicitly requested on TV, uses the larger of the platform
 *   IME inset and the capped floating-IME fallback clearance so floating TV keyboards that report
 *   a 0 px inset frame cannot cover the lower fields (Guide URL, Custom headers).
 */
internal fun effectiveTvDialogImeBottomDp(
    imeBottomDp: Float,
    imeVisible: Boolean,
    imeRequested: Boolean,
    viewportHeightDp: Float,
): Float {
    val safeViewport = viewportHeightDp.coerceAtLeast(0f)
    val safeInset = imeBottomDp.coerceAtLeast(0f)
    if (!imeVisible && !imeRequested && safeInset <= 0f) return 0f
    val fallback = minOf(TV_FLOATING_IME_CLEARANCE_DP, safeViewport * TV_FLOATING_IME_MAX_FRACTION)
    return maxOf(safeInset, fallback)
}

/** True when the platform IME just transitioned from visible to hidden (e.g. Back dismissed Gboard). */
internal fun shouldCloseImeGateOnImeHidden(
    previousImeVisible: Boolean,
    currentImeVisible: Boolean,
): Boolean = previousImeVisible && !currentImeVisible

/**
 * Shared permission to start a platform text-input session inside a [LiveTvSelectToShowImeHost].
 *
 * Held by per-field tokens so focus transfers between two fields never let the outgoing field
 * revoke permission the incoming field already adopted (mirrors `androidTvApp`'s
 * `TvSelectToShowImeGate`).
 */
@Stable
internal class LiveTvSelectToShowImeGate {
    private var holder by mutableStateOf<Any?>(null)

    /** True while a field has earned the keyboard via SELECT or an IME Next handoff. */
    val isOpen: Boolean
        get() = holder != null

    fun open(token: Any) {
        holder = token
    }

    fun close(token: Any) {
        if (holder === token || (holder as? Parked)?.token === token) {
            holder = null
        }
    }

    /** Leaves permission standing across a programmatic IME-Next handoff to the next field. */
    fun park(token: Any) {
        if (holder === token) {
            holder = Parked(token)
        }
    }

    /** Drops any active or parked permission (e.g. when Back dismisses the IME or D-pad leaves). */
    fun closeAll() {
        holder = null
    }

    private class Parked(val token: Any)
}

internal val LocalLiveTvSelectToShowImeGate =
    staticCompositionLocalOf<LiveTvSelectToShowImeGate?> { null }

/**
 * Blocks the legacy `BasicTextField` from popping the TV soft keyboard automatically on D-pad
 * focus arrival; a field earns the keyboard only on an explicit SELECT press or touch input.
 *
 * Without this host, focusing the first field of a TV form opens Gboard TV immediately, after
 * which Gboard intercepts D-pad Down/Up while covering the lower half of the dialog.
 */
@Composable
internal fun LiveTvSelectToShowImeHost(
    content: @Composable () -> Unit,
) {
    val gate = remember { LiveTvSelectToShowImeGate() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val touchMode = LocalInputModeManager.current.inputMode == InputMode.Touch
    val imeVisible = WindowInsets.isImeVisible
    var previousImeVisible by remember { mutableStateOf(imeVisible) }

    LaunchedEffect(imeVisible) {
        if (shouldCloseImeGateOnImeHidden(previousImeVisible, imeVisible)) {
            gate.closeAll()
        }
        previousImeVisible = imeVisible
    }

    DisposableEffect(Unit) {
        onDispose {
            gate.closeAll()
            keyboardController?.hide()
        }
    }

    val allowIme = gate.isOpen || touchMode
    val interceptor = remember(allowIme) {
        PlatformTextInputInterceptor { request, nextHandler ->
            if (allowIme) {
                nextHandler.startInputMethod(request)
            } else {
                awaitCancellation()
            }
        }
    }

    CompositionLocalProvider(LocalLiveTvSelectToShowImeGate provides gate) {
        InterceptPlatformTextInput(interceptor = interceptor, content = content)
    }
}

/**
 * Keeps a focused field (along with its visible label) scrolled into view above the TV soft
 * keyboard whenever focus arrives or the keyboard opens/resizes.
 *
 * Apply to the smallest container holding both the field's header label and its [LiveTvTextField].
 */
@Composable
internal fun Modifier.liveTvImeAwareFieldContext(
    bottomClearance: Dp = LiveTvImeFieldBottomClearance,
): Modifier {
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val density = LocalDensity.current
    val imeVisible = WindowInsets.isImeVisible
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val imeGateOpen = LocalLiveTvSelectToShowImeGate.current?.isOpen == true
    val imeActive = imeVisible || imeGateOpen || imeBottomPx > 0
    val bottomClearancePx = with(density) { bottomClearance.toPx() }
    val restClearancePx = with(density) { LiveTvFieldRestBottomClearance.toPx() }
    var hasFocus by remember { mutableStateOf(false) }
    var fieldSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(hasFocus, imeActive, imeBottomPx, fieldSize, bottomClearancePx) {
        if (!hasFocus || fieldSize.width <= 0 || fieldSize.height <= 0) return@LaunchedEffect
        withFrameNanos { }
        if (imeActive) {
            // Second frame lets the parent dialog container finish re-measuring with its IME
            // bottom padding before BringIntoView computes the scroll delta.
            withFrameNanos { }
        }
        val extraBottom = if (imeActive) bottomClearancePx else restClearancePx
        runCatching {
            bringIntoViewRequester.bringIntoView(
                Rect(
                    left = 0f,
                    top = 0f,
                    right = fieldSize.width.toFloat(),
                    bottom = fieldSize.height + extraBottom,
                ),
            )
        }
    }

    return this
        .bringIntoViewRequester(bringIntoViewRequester)
        .onSizeChanged { fieldSize = it }
        .onFocusEvent { hasFocus = it.hasFocus }
        .focusGroup()
}

/**
 * Moves focus to an explicit [target] when provided and attached, falling back to [focusManager]'s
 * directional search otherwise.
 */
internal fun moveLiveTvFieldFocus(
    target: FocusRequester?,
    direction: FocusDirection,
    focusManager: FocusManager,
): Boolean {
    if (target != null && runCatching { target.requestFocus() }.getOrDefault(false)) {
        return true
    }
    return focusManager.moveFocus(direction)
}
