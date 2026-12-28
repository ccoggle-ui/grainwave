// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(
    ExperimentalTvMaterial3Api::class,
    ExperimentalLayoutApi::class,
)

package app.grainwave.livetv.tv.favorites

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvSelectToShowImeHost
import app.grainwave.livetv.tv.ui.LiveTvTextField
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.LocalLiveTvSelectToShowImeGate
import app.grainwave.livetv.tv.ui.effectiveTvDialogImeBottomDp
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvImeAwareFieldContext

/** Mode for [FavoriteListNameTvDialog]. */
internal sealed interface FavoriteListNameDialogMode {
    /** Creating a new list or custom group of [kind]. */
    data class Create(val kind: FavoriteListKind) : FavoriteListNameDialogMode

    /** Renaming an existing list or custom group. */
    data class Rename(
        val listId: Long,
        val currentName: String,
        val kind: FavoriteListKind,
    ) : FavoriteListNameDialogMode
}

/** Name entry for creating or renaming a favorites list or custom group; see [NameEntryTvDialog]. */
@Composable
internal fun FavoriteListNameTvDialog(
    mode: FavoriteListNameDialogMode,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialText = when (mode) {
        is FavoriteListNameDialogMode.Create -> ""
        is FavoriteListNameDialogMode.Rename -> mode.currentName
    }
    val title = when (mode) {
        is FavoriteListNameDialogMode.Create -> when (mode.kind) {
            FavoriteListKind.FAVORITES -> stringResource(R.string.livetv_fav_lists_create_list_title)
            FavoriteListKind.GROUP -> stringResource(R.string.livetv_fav_lists_create_group_title)
        }

        is FavoriteListNameDialogMode.Rename ->
            stringResource(R.string.livetv_fav_lists_rename_title, mode.currentName)
    }
    val kind = when (mode) {
        is FavoriteListNameDialogMode.Create -> mode.kind
        is FavoriteListNameDialogMode.Rename -> mode.kind
    }
    val hint = when (kind) {
        FavoriteListKind.FAVORITES -> stringResource(R.string.livetv_fav_lists_name_hint_list)
        FavoriteListKind.GROUP -> stringResource(R.string.livetv_fav_lists_name_hint_group)
    }
    val confirmLabel = when (mode) {
        is FavoriteListNameDialogMode.Create -> stringResource(R.string.livetv_fav_lists_action_create)
        is FavoriteListNameDialogMode.Rename -> stringResource(R.string.livetv_fav_lists_action_save)
    }
    key(mode) {
        NameEntryTvDialog(
            title = title,
            initialText = initialText,
            hint = hint,
            confirmLabel = confirmLabel,
            blankErrorText = stringResource(R.string.livetv_fav_lists_name_error_blank),
            onConfirm = onConfirm,
            onDismiss = onDismiss,
        )
    }
}

/**
 * Ten-foot name entry dialog. [onConfirm] receives the trimmed text. A blank name shows
 * [blankErrorText] instead of confirming, or is passed on as an empty string when that is null.
 *
 * Uses [LiveTvSelectToShowImeHost] so focusing the field does not auto-open the TV keyboard until
 * the viewer presses SELECT, while reserving IME clearance above the soft keyboard when open.
 */
@Composable
internal fun NameEntryTvDialog(
    title: String,
    initialText: String,
    hint: String,
    confirmLabel: String,
    blankErrorText: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    helpText: String? = null,
) {
    var draft by remember { mutableStateOf(initialText) }
    var showBlankError by remember { mutableStateOf(false) }

    val fieldFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    var fieldHasFocus by remember { mutableStateOf(false) }
    var confirmHasFocus by remember { mutableStateOf(false) }
    var focusConfirmPending by remember { mutableStateOf(false) }
    var focusConfirmTick by remember { mutableIntStateOf(0) }
    var focusFieldTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        fieldHasFocus = false
        requestFocusWhenAttached(
            stopWhen = { fieldHasFocus },
            lookup = { fieldFocus },
        )
    }

    LaunchedEffect(focusConfirmTick) {
        if (focusConfirmTick == 0) return@LaunchedEffect
        val granted = requestFocusWhenAttached(
            stopWhen = { !focusConfirmPending || confirmHasFocus },
            lookup = { confirmFocus },
        )
        if (granted || confirmHasFocus) {
            focusConfirmPending = false
        }
    }

    LaunchedEffect(focusFieldTick) {
        if (focusFieldTick == 0) return@LaunchedEffect
        requestFocusWhenAttached(
            stopWhen = { fieldHasFocus },
            lookup = { fieldFocus },
        )
    }

    val labelText = stringResource(R.string.livetv_fav_lists_name_label)
    val cancelLabel = stringResource(R.string.livetv_fav_lists_action_cancel)

    fun submit() {
        val trimmed = draft.trim()
        if (trimmed.isEmpty() && blankErrorText != null) {
            showBlankError = true
            focusFieldTick++
            return
        }
        onConfirm(trimmed)
    }

    BackHandler(onBack = onDismiss)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        LiveTvSelectToShowImeHost {
            val density = LocalDensity.current
            val imeVisible = WindowInsets.isImeVisible
            val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp().value }
            val imeRequested = LocalLiveTvSelectToShowImeGate.current?.isOpen == true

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
                            .widthIn(max = 520.dp)
                            .liveTvDialogSurface()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = title,
                            style = LiveTvType.confirmTitle(),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .liveTvImeAwareFieldContext(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = labelText.liveTvDisplayUppercase(),
                                style = LiveTvType.groupHeader(),
                                color = LiveTvColors.SecondaryText,
                            )
                            LiveTvTextField(
                                value = draft,
                                onValueChange = {
                                    draft = it
                                    showBlankError = false
                                },
                                hint = hint,
                                fieldDescription = labelText,
                                isError = showBlankError,
                                singleLine = true,
                                imeAction = ImeAction.Done,
                                onImeAction = {
                                    focusConfirmPending = true
                                    focusConfirmTick++
                                },
                                focusRequester = fieldFocus,
                                downFocus = confirmFocus,
                                nextFocus = confirmFocus,
                                modifier = Modifier.onFocusChanged { fieldHasFocus = it.hasFocus },
                            )
                            if (helpText != null) {
                                Text(text = helpText, style = LiveTvType.rowDetail())
                            }
                        }

                        if (showBlankError && blankErrorText != null) {
                            Text(
                                text = blankErrorText,
                                style = LiveTvType.rowDetail(),
                                color = LiveTvColors.StopText,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    error(blankErrorText)
                                },
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .liveTvImeAwareFieldContext(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LiveTvDialogButton(
                                label = cancelLabel,
                                onClick = onDismiss,
                                style = LiveTvDialogActionStyle.Default,
                                modifier = Modifier
                                    .focusRequester(cancelFocus)
                                    .onFocusChanged { state ->
                                        if (state.isFocused) {
                                            focusConfirmPending = false
                                        }
                                    }
                                    .focusProperties {
                                        up = fieldFocus
                                        right = confirmFocus
                                        previous = fieldFocus
                                        next = confirmFocus
                                    },
                            )
                            LiveTvDialogButton(
                                label = confirmLabel,
                                onClick = ::submit,
                                style = LiveTvDialogActionStyle.Primary,
                                modifier = Modifier
                                    .focusRequester(confirmFocus)
                                    .onFocusChanged { state ->
                                        confirmHasFocus = state.isFocused
                                        if (state.isFocused) {
                                            focusConfirmPending = false
                                        }
                                    }
                                    .focusProperties {
                                        up = fieldFocus
                                        left = cancelFocus
                                        previous = cancelFocus
                                    },
                            )
                        }
                    }
                }
            }
        }
    }
}
