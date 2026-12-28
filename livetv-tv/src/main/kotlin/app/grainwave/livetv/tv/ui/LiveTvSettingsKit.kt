// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text

/**
 * Host `SettingsPaneHeader` parity: a `36.dp` `#3A3A3C` rounded-square icon tile
 * beside a `21.sp` bold title and an optional `14.sp` subtitle.
 */
@Composable
internal fun LiveTvPaneHeader(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    blurb: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier.padding(bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(LiveTvShapes.HeaderTileShape)
                .background(LiveTvColors.PaneHeaderTile),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f, fill = trailing != null),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = LiveTvType.paneTitle(),
                color = LiveTvColors.Paper,
            )
            if (!blurb.isNullOrBlank()) {
                Text(
                    text = blurb,
                    style = LiveTvType.paneSubtitle(),
                    color = LiveTvColors.SecondaryText,
                )
            }
        }
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Host `SettingsGroup` parity: uppercase tracked `14.sp` header above tightly
 * packed `4.dp`-spaced rows.
 */
@Composable
internal fun LiveTvSettingsGroup(
    title: String,
    modifier: Modifier = Modifier,
    uppercaseTitle: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
    ) {
        Text(
            text = if (uppercaseTitle) title.liveTvDisplayUppercase() else title,
            style = LiveTvType.groupHeader(),
            color = LiveTvColors.SecondaryText,
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp),
        )
        content()
    }
}

@Composable
internal fun LiveTvSettingsNestedGroup(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .clip(LiveTvShapes.NestedGroupShape)
            .background(LiveTvColors.NestedGroupFill)
            .border(1.dp, LiveTvColors.NestedGroupBorder, LiveTvShapes.NestedGroupShape)
            .padding(8.dp)
            .alpha(if (enabled) 1f else 0.42f),
        verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
        content = content,
    )
}

@Composable
internal fun liveTvInvertedRowColors(
    containerColor: Color = LiveTvColors.RowRest,
) = ClickableSurfaceDefaults.colors(
    containerColor = containerColor,
    contentColor = Color.White,
    focusedContainerColor = LiveTvColors.Paper,
    focusedContentColor = LiveTvColors.DarkInk,
    pressedContainerColor = LiveTvColors.Paper,
    pressedContentColor = LiveTvColors.DarkInk,
    disabledContainerColor = containerColor.copy(alpha = 0.5f),
    disabledContentColor = Color.White.copy(alpha = 0.42f),
)

@Composable
internal fun liveTvInvertedRowBorder(
    borderColor: Color = LiveTvColors.RowBorder,
) = ClickableSurfaceDefaults.border(
    border = Border(BorderStroke(1.dp, borderColor), shape = LiveTvShapes.RowShape),
    focusedBorder = Border.None,
    pressedBorder = Border.None,
)

@Composable
internal fun LiveTvSettingsValueRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .height(LiveTvDimens.RowHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (value.isNotBlank()) {
                Text(
                    text = value,
                    style = LiveTvType.settingsRow(),
                    color = foreground.copy(alpha = 0.68f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showChevron) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = foreground.copy(alpha = 0.55f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun LiveTvSettingsToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onText: String,
    offText: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    Surface(
        onClick = { onCheckedChange(!checked) },
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .height(LiveTvDimens.RowHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (checked) onText else offText,
                style = LiveTvType.settingsRow(),
                fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground.copy(alpha = if (checked) 0.9f else 0.55f),
            )
        }
    }
}

@Composable
internal fun LiveTvSettingsProLockedRow(
    label: String,
    badgeText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .height(LiveTvDimens.RowHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .clip(LiveTvShapes.PillShape)
                    .background(foreground.copy(alpha = 0.14f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = foreground.copy(alpha = 0.85f),
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = badgeText,
                    style = LiveTvType.eyebrow(),
                    color = foreground.copy(alpha = 0.9f),
                    maxLines = 1,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = foreground.copy(alpha = 0.55f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
internal fun LiveTvSettingsActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    showChevron: Boolean = !destructive,
    leadingIcon: ImageVector? = null,
    trailingText: String? = null,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val textColor = when {
        isFocused && destructive -> LiveTvColors.DestructiveRedOnPlatter
        isFocused -> LiveTvColors.DarkInk
        destructive -> LiveTvColors.DestructiveRed
        else -> Color.White
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .height(LiveTvDimens.RowHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!trailingText.isNullOrBlank()) {
                Text(
                    text = trailingText,
                    style = LiveTvType.settingsRow(),
                    color = textColor.copy(alpha = 0.68f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showChevron) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = textColor.copy(alpha = 0.55f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun LiveTvSettingsInfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
) {
    Row(
        modifier = modifier
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .let { if (singleLine) it.height(LiveTvDimens.RowHeight) else it.heightIn(min = LiveTvDimens.RowHeight) }
            .clip(LiveTvShapes.RowShape)
            .background(LiveTvColors.RowRest)
            .border(1.dp, LiveTvColors.RowBorder, LiveTvShapes.RowShape)
            .padding(horizontal = 12.dp, vertical = if (singleLine) 0.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = LiveTvType.settingsRow(),
            color = LiveTvColors.Paper,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = LiveTvType.settingsRow(),
            color = LiveTvColors.SecondaryText,
            maxLines = if (singleLine) 1 else 3,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.6f),
        )
    }
}

@Composable
internal fun LiveTvSettingsFooterText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LiveTvColors.FooterText,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    maxWidth: Dp = LiveTvDimens.RowMaxWidth,
) {
    Text(
        text = text,
        style = LiveTvType.footer(),
        color = color,
        maxLines = maxLines,
        overflow = overflow,
        modifier = modifier
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
    )
}

internal data class LiveTvPickerOption(
    val id: String,
    val label: String,
    val detail: String? = null,
)

@Composable
internal fun LiveTvSettingsPickerSheet(
    title: String,
    chooseOptionText: String,
    backToCloseText: String,
    options: List<LiveTvPickerOption>,
    selectedId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val targetFocus = remember(title) { FocusRequester() }
    val initialKey = remember(title) {
        options.firstOrNull { it.id == selectedId }?.id ?: options.firstOrNull()?.id
    }
    var targetKey by remember(title) { mutableStateOf(initialKey) }
    var focusedKey by remember(title) { mutableStateOf<String?>(null) }
    var initialFocusHandled by remember(title) { mutableStateOf(initialKey != null) }
    var requestToken by remember(title) { mutableIntStateOf(if (initialKey != null) 1 else 0) }
    var previousOptions by remember(title) { mutableStateOf(options) }
    val currentOptions by rememberUpdatedState(options)
    val listState: LazyListState = rememberLazyListState()
    val optionIds = options.map { it.id }

    LaunchedEffect(title, optionIds) {
        if (options.isEmpty()) {
            focusedKey = null
            targetKey = null
            initialFocusHandled = false
            previousOptions = options
            return@LaunchedEffect
        }
        if (!initialFocusHandled) {
            targetKey = options.firstOrNull { it.id == selectedId }?.id ?: options.first().id
            initialFocusHandled = true
            requestToken++
            previousOptions = options
            return@LaunchedEffect
        }
        val lostKey = focusedKey ?: targetKey
        if (lostKey != null && options.none { it.id == lostKey }) {
            val oldIndex = previousOptions.indexOfFirst { it.id == lostKey }.coerceAtLeast(0)
            val nextIndex = if (oldIndex < options.size) oldIndex else options.lastIndex
            if (focusedKey != null && options.none { it.id == focusedKey }) {
                focusedKey = null
            }
            targetKey = options[nextIndex].id
            requestToken++
        }
        previousOptions = options
    }

    LaunchedEffect(title, requestToken) {
        val requestedKey = targetKey
        if (requestToken <= 0 || requestedKey == null) return@LaunchedEffect
        val targetIndex = currentOptions.indexOfFirst { it.id == requestedKey }
        if (targetIndex >= 0) {
            runCatching { listState.scrollToItem(targetIndex) }
        }
        requestFocusWhenAttached(stopWhen = { focusedKey == requestedKey }) { targetFocus }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.PickerScrim),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(LiveTvDimens.OptionDialogWidth)
                    .heightIn(max = 460.dp)
                    .liveTvDialogSurface(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 14.dp, top = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title,
                            style = LiveTvType.paneTitle(),
                            color = Color.White,
                        )
                        Text(
                            text = chooseOptionText,
                            style = LiveTvType.paneSubtitle(),
                            color = Color.White.copy(alpha = 0.6f),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.055f))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = backToCloseText,
                            style = LiveTvType.paneSubtitle(),
                            color = Color.White.copy(alpha = 0.6f),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(LiveTvColors.Hairline),
                )
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                ) {
                    items(options, key = { it.id }) { option ->
                        val isFocusTarget = option.id == targetKey
                        LiveTvSettingsPickerOptionRow(
                            option = option,
                            selected = option.id == selectedId,
                            onClick = { onSelect(option.id) },
                            modifier = Modifier
                                .then(if (isFocusTarget) Modifier.focusRequester(targetFocus) else Modifier)
                                .onFocusChanged { state ->
                                    if (state.isFocused) {
                                        focusedKey = option.id
                                    } else if (focusedKey == option.id) {
                                        focusedKey = null
                                    }
                                },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveTvSettingsPickerOptionRow(
    option: LiveTvPickerOption,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(
            containerColor = if (selected) LiveTvColors.SelectedRest else LiveTvColors.RowRest,
        ),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .fillMaxWidth()
            .semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LiveTvDimens.RowHeight)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = option.label,
                    style = LiveTvType.settingsRow(),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = foreground,
                )
                option.detail?.let { detail ->
                    Text(
                        text = detail,
                        style = LiveTvType.paneSubtitle(),
                        color = foreground.copy(alpha = 0.72f),
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
