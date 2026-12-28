// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

internal enum class LiveTvDialogActionStyle { Default, Primary, Destructive }

internal data class LiveTvDialogAction(
    val label: String,
    val onClick: () -> Unit,
    val style: LiveTvDialogActionStyle = LiveTvDialogActionStyle.Default,
    val enabled: Boolean = true,
    val contentDescription: String? = null,
    val testTag: String? = null,
)

internal fun Modifier.liveTvDialogSurface(shape: Shape = LiveTvShapes.DialogShape): Modifier = this
    .shadow(elevation = 30.dp, shape = shape, ambientColor = Color.Black, spotColor = Color.Black)
    .clip(shape)
    .background(LiveTvColors.DialogCard)
    .border(1.dp, LiveTvColors.PanelStroke, shape)

internal fun defaultLiveTvDialogFocusIndex(actions: List<LiveTvDialogAction>): Int =
    actions.indexOfFirst { it.style == LiveTvDialogActionStyle.Default }.coerceAtLeast(0)

/**
 * Host `TvDialog` parity: opaque `#17181B` card with `1.dp` `White@0.10` border
 * and `30.dp` shadow over `Black@0.78` scrim. Focus starts on the safe/Default action
 * by default unless [initialFocusIndex] overrides it.
 */
@Composable
internal fun LiveTvDialog(
    title: String,
    onDismissRequest: () -> Unit,
    actions: List<LiveTvDialogAction>,
    modifier: Modifier = Modifier,
    message: String? = null,
    initialFocusIndex: Int = defaultLiveTvDialogFocusIndex(actions),
    width: Dp = LiveTvDimens.DialogWidth,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    BackHandler(onBack = onDismissRequest)
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim),
            contentAlignment = Alignment.Center,
        ) {
            LiveTvDialogCard(
                title = title,
                actions = actions,
                modifier = modifier,
                message = message,
                initialFocusIndex = initialFocusIndex,
                width = width,
                content = content,
            )
        }
    }
}

@Composable
internal fun LiveTvDialogCard(
    title: String,
    actions: List<LiveTvDialogAction>,
    modifier: Modifier = Modifier,
    message: String? = null,
    initialFocusIndex: Int = defaultLiveTvDialogFocusIndex(actions),
    width: Dp = LiveTvDimens.DialogWidth,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val initialFocus = remember { FocusRequester() }
    var focusedIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(initialFocusIndex) {
        if (actions.isNotEmpty()) {
            requestFocusWhenAttached(stopWhen = { focusedIndex >= 0 }) { initialFocus }
        }
    }

    Column(
        modifier = modifier
            .width(width)
            .liveTvDialogSurface()
            .focusGroup()
            .padding(start = 32.dp, end = 32.dp, top = 30.dp, bottom = 28.dp),
    ) {
        Text(text = title, style = LiveTvType.confirmTitle())
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                style = LiveTvType.dialogBody(),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (content != null) {
            Column(
                modifier = Modifier.padding(top = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
        if (actions.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(top = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                actions.forEachIndexed { index, action ->
                    LiveTvDialogButton(
                        label = action.label,
                        onClick = action.onClick,
                        style = action.style,
                        enabled = action.enabled,
                        modifier = Modifier
                            .then(if (index == initialFocusIndex) Modifier.focusRequester(initialFocus) else Modifier)
                            .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier)
                            .then(
                                if (action.contentDescription != null) {
                                    Modifier.semantics { contentDescription = action.contentDescription }
                                } else {
                                    Modifier
                                },
                            )
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    focusedIndex = index
                                } else if (focusedIndex == index) {
                                    focusedIndex = -1
                                }
                            },
                    )
                }
            }
        }
    }
}

private val DIALOG_BUTTON_HEIGHT: Dp = 44.dp

private fun liveTvDialogButtonColors(
    style: LiveTvDialogActionStyle,
    isFocused: Boolean,
): Pair<Color, Color> {
    val destructive = style == LiveTvDialogActionStyle.Destructive
    val primary = style == LiveTvDialogActionStyle.Primary
    return when {
        isFocused && destructive -> LiveTvColors.Stop to Color.White
        isFocused -> LiveTvColors.Paper to LiveTvColors.Ink
        destructive -> LiveTvColors.StopRest to LiveTvColors.StopText
        primary -> Color.White.copy(alpha = 0.14f) to LiveTvColors.Paper
        else -> Color.White.copy(alpha = 0.08f) to LiveTvColors.Paper
    }
}

@Composable
internal fun LiveTvDialogButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: LiveTvDialogActionStyle = LiveTvDialogActionStyle.Default,
    enabled: Boolean = true,
    horizontalPadding: Dp = 26.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val (fill, textColor) = liveTvDialogButtonColors(style = style, isFocused = isFocused)
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .height(DIALOG_BUTTON_HEIGHT)
            .then(
                if (isFocused) {
                    Modifier.shadow(elevation = 12.dp, shape = shape, ambientColor = Color.Black, spotColor = Color.Black)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(fill)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .alpha(if (enabled) 1f else 0.4f)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = LiveTvType.dialogButton(),
            color = textColor,
            maxLines = 1,
        )
    }
}

/** Round icon button matching [LiveTvDialogButton]'s height and focus/rest colours. */
@Composable
internal fun LiveTvDialogIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: LiveTvDialogActionStyle = LiveTvDialogActionStyle.Default,
    enabled: Boolean = true,
    content: @Composable (contentColor: Color) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val (fill, contentColor) = liveTvDialogButtonColors(style = style, isFocused = isFocused)
    Box(
        modifier = modifier
            .size(DIALOG_BUTTON_HEIGHT)
            .then(
                if (isFocused) {
                    Modifier.shadow(elevation = 12.dp, shape = CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                } else {
                    Modifier
                },
            )
            .clip(CircleShape)
            .background(fill)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription }
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        content(contentColor)
    }
}

internal data class LiveTvDialogOption(
    val key: String,
    val title: String,
    val subtitle: String? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val icon: ImageVector? = null,
    val testTag: String? = null,
    val onClick: () -> Unit,
)

/**
 * Host `TvOptionDialog` parity: `380.dp` `20.dp`-rounded `#17181B` card with
 * leading-icon rows (`38.dp`, `10.dp` corner) inverting to `#EDEDED` on focus.
 */
@Composable
internal fun LiveTvOptionDialog(
    title: String,
    options: List<LiveTvDialogOption>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    initialFocusKey: String? = null,
    width: Dp = LiveTvDimens.OptionDialogWidth,
    listTestTag: String? = null,
    footerContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val firstRowFocus = remember { FocusRequester() }
    val focusedKey = initialFocusKey?.takeIf { key -> options.any { it.key == key && it.enabled } }
        ?: options.firstOrNull { it.selected && it.enabled }?.key
        ?: options.firstOrNull { it.enabled }?.key
    val focusedIndex = options.indexOfFirst { it.key == focusedKey }
    val listState: LazyListState = rememberLazyListState()

    LaunchedEffect(title, focusedKey) {
        if (focusedIndex >= 0) {
            runCatching { listState.scrollToItem(focusedIndex) }
        }
        withFrameNanos { }
        runCatching { firstRowFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .padding(horizontal = 36.dp, vertical = 42.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = modifier
                    .width(width)
                    .liveTvDialogSurface(LiveTvShapes.OptionDialogShape)
                    .focusGroup()
                    .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 10.dp),
            ) {
                Column(
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (!eyebrow.isNullOrBlank()) {
                        Text(
                            text = eyebrow.liveTvDisplayUppercase(),
                            style = LiveTvType.eyebrow(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = title,
                        style = LiveTvType.dialogTitle(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .height(1.dp)
                        .background(LiveTvColors.Hairline),
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .padding(top = 6.dp)
                        .then(if (listTestTag != null) Modifier.testTag(listTestTag) else Modifier),
                ) {
                    items(
                        options,
                        key = { it.key },
                        contentType = { "dialog-option" },
                    ) { option ->
                        LiveTvOptionDialogRow(
                            title = option.title,
                            subtitle = option.subtitle,
                            selected = option.selected,
                            enabled = option.enabled,
                            icon = option.icon,
                            onClick = option.onClick,
                            modifier = Modifier
                                .then(if (option.key == focusedKey) Modifier.focusRequester(firstRowFocus) else Modifier)
                                .then(if (option.testTag != null) Modifier.testTag(option.testTag) else Modifier),
                        )
                    }
                }
                if (footerContent != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        content = footerContent,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LiveTvOptionDialogRow(
    title: String,
    subtitle: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val content = when {
        isFocused -> LiveTvColors.Ink
        enabled -> LiveTvColors.Paper
        else -> LiveTvColors.Faint
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.OptionRowShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) LiveTvColors.OptionSelected else Color.Transparent,
            contentColor = content,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.Ink,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.Ink,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = LiveTvColors.Faint,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.width(28.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val leadingIcon = icon ?: if (selected) Icons.Rounded.Check else null
                if (leadingIcon != null) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = content,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = LiveTvType.optionRow(),
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                subtitle?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        style = LiveTvType.rowDetail(),
                        color = if (isFocused) LiveTvColors.InkMuted else LiveTvColors.Graphite,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}
