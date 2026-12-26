// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)

package app.grainwave.livetv.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.phone.R
import kotlin.math.ceil

/**
 * Top bar matching host `SiloTopBar`: centered semi-bold title on settings/sub-pages, back arrow
 * via `Icons.AutoMirrored.Filled.ArrowBack`, and matching `safeDrawing` horizontal+top insets.
 */
@Composable
internal fun LiveTvTopBar(
    title: String,
    onBackClick: (() -> Unit)? = null,
    backDescription: String = stringResource(R.string.livetv_phone_back),
    actions: @Composable RowScope.() -> Unit = {},
    containerColor: Color = LiveTvPhoneColors.SettingsBackground,
    centerTitle: Boolean = true,
) {
    val titleSlot: @Composable () -> Unit = {
        Text(
            text = title,
            style = if (centerTitle) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = if (centerTitle) FontWeight.SemiBold else FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val navigationSlot: @Composable () -> Unit = {
        if (onBackClick != null) {
            IconButton(onClick = onBackClick) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = backDescription,
                )
            }
        }
    }
    val colors = TopAppBarDefaults.topAppBarColors(
        containerColor = containerColor,
        scrolledContainerColor = containerColor,
        titleContentColor = LiveTvPhoneColors.OnSurface,
        navigationIconContentColor = LiveTvPhoneColors.OnSurface,
        actionIconContentColor = LiveTvPhoneColors.OnSurface,
    )
    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    if (centerTitle) {
        CenterAlignedTopAppBar(
            title = titleSlot,
            navigationIcon = navigationSlot,
            actions = actions,
            windowInsets = insets,
            colors = colors,
        )
    } else {
        TopAppBar(
            title = titleSlot,
            navigationIcon = navigationSlot,
            actions = actions,
            windowInsets = insets,
            colors = colors,
        )
    }
}

/**
 * Grouped settings scaffold matching host `SettingsPageScaffold`: `#000000` background, centered
 * [LiveTvTopBar], `16.dp` page gutters, and `20.dp` section spacing.
 */
@Composable
internal fun LiveTvPageScaffold(
    title: String,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    backDescription: String = stringResource(R.string.livetv_phone_back),
    actions: @Composable RowScope.() -> Unit = {},
    bottomExtraPadding: Dp = 0.dp,
    content: LazyListScope.() -> Unit,
) {
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvPhoneColors.SettingsBackground),
        topBar = {
            LiveTvTopBar(
                title = title,
                onBackClick = onBackClick,
                backDescription = backDescription,
                actions = actions,
                containerColor = LiveTvPhoneColors.SettingsBackground,
                centerTitle = true,
            )
        },
        containerColor = LiveTvPhoneColors.SettingsBackground,
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
        ),
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(
                start = LiveTvPhoneDimens.PageGutter,
                end = LiveTvPhoneDimens.PageGutter,
                top = LiveTvPhoneDimens.PageTopPadding,
                bottom = LiveTvPhoneDimens.PageBottomSpacer + bottomExtraPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.SectionGap),
            content = content,
        )
    }
}

/** Draws the grouped-list hairline along this element's top edge, inset to the row's label. */
internal fun Modifier.liveTvRowDivider(
    show: Boolean,
    startInset: Dp = LiveTvPhoneDimens.DividerStartInset,
    color: Color = LiveTvPhoneColors.GroupedSeparator,
): Modifier =
    if (!show) {
        this
    } else {
        drawBehind {
            val start = startInset.toPx()
            val end = LiveTvPhoneDimens.DividerEndInset.toPx()
            drawRect(
                color = color,
                topLeft = Offset(start, 0f),
                size = Size((size.width - start - end).coerceAtLeast(0f), LiveTvPhoneDimens.SeparatorThickness.toPx()),
            )
        }
    }

/** Settings group: title-case header above [LiveTvSectionCard] and optional footer below it. */
@Composable
internal fun LiveTvSection(
    title: String?,
    modifier: Modifier = Modifier,
    footer: String? = null,
    footerColor: Color = LiveTvPhoneColors.SecondaryText,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            LiveTvSectionHeader(title)
        }
        LiveTvSectionCard(content = content)
        if (!footer.isNullOrBlank()) {
            LiveTvSectionFooter(footer, color = footerColor)
        }
    }
}

/**
 * Grouped card (`#1C1C1E`, `26.dp` radius) that paints over its own top edge so whichever row is
 * first never shows a top hairline.
 */
@Composable
internal fun LiveTvSectionCard(
    modifier: Modifier = Modifier,
    containerColor: Color = LiveTvPhoneColors.GroupedCell,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(LiveTvPhoneDimens.GroupRadius))
            .background(containerColor)
            .drawWithContent {
                drawContent()
                drawRect(
                    color = containerColor,
                    size = Size(size.width, ceil(LiveTvPhoneDimens.SeparatorThickness.toPx())),
                )
            },
        content = content,
    )
}

@Composable
internal fun LiveTvSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = LiveTvPhoneText.SectionHeader,
        color = LiveTvPhoneColors.SecondaryText,
        modifier = modifier.padding(
            start = LiveTvPhoneDimens.HeaderStartInset,
            end = LiveTvPhoneDimens.HeaderStartInset,
            bottom = LiveTvPhoneDimens.HeaderBottomGap,
        ),
    )
}

@Composable
internal fun LiveTvSectionFooter(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LiveTvPhoneColors.SecondaryText,
) {
    Text(
        text = text,
        style = LiveTvPhoneText.RowDescription,
        color = color,
        modifier = modifier.padding(
            start = LiveTvPhoneDimens.HeaderStartInset,
            end = LiveTvPhoneDimens.HeaderStartInset,
            top = LiveTvPhoneDimens.FooterTopGap,
        ),
    )
}

@Composable
internal fun LiveTvRowChevron(enabled: Boolean = true) {
    Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = LiveTvPhoneColors.OnSurface.copy(
            alpha = LiveTvPhoneDimens.ChevronAlpha * if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha,
        ),
        modifier = Modifier.size(LiveTvPhoneDimens.ChevronSize),
    )
}

@Composable
internal fun LiveTvRow(
    label: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    value: String? = null,
    labelColor: Color = LiveTvPhoneColors.OnSurface,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    showDivider: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val contentAlpha = if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvPhoneDimens.RowMinHeight)
            .liveTvRowDivider(showDivider)
            .then(
                if (onClick != null) {
                    Modifier.clickable(enabled = enabled, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(
                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                vertical = LiveTvPhoneDimens.RowVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.RowLabelGap),
        ) {
            val labelText: @Composable () -> Unit = {
                Text(
                    text = label,
                    style = LiveTvPhoneText.RowLabel,
                    color = labelColor.copy(alpha = labelColor.alpha * contentAlpha),
                )
            }
            if (value != null) {
                LiveTvLabelValueLine(
                    label = labelText,
                    value = {
                        Text(
                            text = value,
                            style = LiveTvPhoneText.RowValue,
                            color = LiveTvPhoneColors.SecondaryText.copy(
                                alpha = LiveTvPhoneColors.SecondaryText.alpha * contentAlpha,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.End,
                            modifier = Modifier.widthIn(max = LiveTvPhoneDimens.RowValueMaxWidth),
                        )
                    },
                    gap = LiveTvPhoneDimens.RowLabelValueGap,
                    valueMaxWidth = LiveTvPhoneDimens.RowValueMaxWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                labelText()
            }
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText.copy(
                        alpha = LiveTvPhoneColors.SecondaryText.alpha * contentAlpha,
                    ),
                )
            }
        }
        trailing()
    }
}

@Composable
internal fun LiveTvNavigationRow(
    label: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    showChevron: Boolean = onClick != null,
    enabled: Boolean = true,
    labelColor: Color = LiveTvPhoneColors.OnSurface,
) {
    LiveTvRow(
        label = label,
        modifier = modifier,
        description = description,
        value = value,
        labelColor = labelColor,
        enabled = enabled,
        onClick = onClick,
    ) {
        if (showChevron) {
            Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
            LiveTvRowChevron(enabled = enabled)
        }
    }
}

@Composable
internal fun LiveTvButtonRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    labelColor: Color = LiveTvPhoneColors.OnSurface,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvPhoneDimens.RowMinHeight)
            .liveTvRowDivider(show = true)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = LiveTvPhoneDimens.RowHorizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = LiveTvPhoneText.RowLabel,
            color = labelColor.copy(alpha = if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun LiveTvSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    LiveTvRow(
        label = label,
        description = description,
        enabled = enabled,
        modifier = modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
    ) {
        Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            thumbContent = {},
            colors = liveTvSwitchColors(),
        )
    }
}

/** Host phone switch colors: `#30D158` green track while on, full-size white thumb in both states. */
@Composable
internal fun liveTvSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = LiveTvPhoneColors.SwitchOn,
    checkedBorderColor = Color.Transparent,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = LiveTvPhoneColors.SwitchOff,
    uncheckedBorderColor = Color.Transparent,
    disabledCheckedThumbColor = Color.White.copy(alpha = LiveTvPhoneDimens.DisabledAlpha),
    disabledCheckedTrackColor = LiveTvPhoneColors.SwitchOn.copy(alpha = LiveTvPhoneDimens.DisabledAlpha),
    disabledCheckedBorderColor = Color.Transparent,
    disabledUncheckedThumbColor = Color.White.copy(alpha = LiveTvPhoneDimens.DisabledAlpha),
    disabledUncheckedTrackColor = LiveTvPhoneColors.SwitchOff.copy(alpha = LiveTvPhoneDimens.DisabledAlpha),
    disabledUncheckedBorderColor = Color.Transparent,
)

@Composable
internal fun LiveTvChoiceRow(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    LiveTvRow(
        label = label,
        description = description,
        enabled = enabled,
        modifier = modifier.selectable(
            selected = selected,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = onSelect,
        ),
    ) {
        Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
        Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            tint = LiveTvPhoneColors.OnSurface.copy(alpha = if (selected) 1f else 0f),
            modifier = Modifier.size(LiveTvPhoneDimens.ChevronSize),
        )
    }
}

@Composable
internal fun LiveTvIndexedDropdownRow(
    label: String,
    value: String,
    options: List<String>,
    selectedIndex: Int,
    onIndexSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        LiveTvRow(
            label = label,
            description = description,
            value = value,
            enabled = enabled,
            onClick = { expanded = true },
        ) {
            Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
            Icon(
                imageVector = Icons.Filled.UnfoldMore,
                contentDescription = null,
                tint = LiveTvPhoneColors.OnSurface.copy(
                    alpha = LiveTvPhoneDimens.MenuIndicatorAlpha * if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha,
                ),
                modifier = Modifier.size(LiveTvPhoneDimens.MenuIndicatorSize),
            )
        }

        Box(modifier = Modifier.align(Alignment.BottomEnd)) {
            LiveTvDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                options.forEachIndexed { index, option ->
                    LiveTvDropdownSelectionItem(
                        label = option,
                        selected = index == selectedIndex,
                        onClick = {
                            onIndexSelected(index)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveTvDropdownSelectionItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(min = LiveTvPhoneDimens.MenuMinWidth)
            .heightIn(min = LiveTvPhoneDimens.MenuRowMinHeight)
            .clickable(onClick = onClick)
            .padding(
                horizontal = LiveTvPhoneDimens.MenuHorizontalPadding,
                vertical = LiveTvPhoneDimens.MenuVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(LiveTvPhoneDimens.MenuCheckWidth)) {
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = LiveTvPhoneColors.Foreground,
                    modifier = Modifier.size(LiveTvPhoneDimens.MenuIndicatorSize),
                )
            }
        }
        Text(
            text = label,
            style = LiveTvPhoneText.MenuLabel,
            color = LiveTvPhoneColors.Foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LiveTvProse(
    body: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    showDivider: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .liveTvRowDivider(show = showDivider)
            .padding(
                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                vertical = LiveTvPhoneDimens.RowVerticalPadding,
            ),
        verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.RowLabelGap),
    ) {
        if (title != null) {
            Text(
                text = title,
                style = LiveTvPhoneText.RowLabel,
                color = LiveTvPhoneColors.OnSurface,
            )
        }
        Text(
            text = body,
            style = LiveTvPhoneText.RowDescription,
            color = LiveTvPhoneColors.SecondaryText,
        )
    }
}

/**
 * Search capsule matching host `SettingsSearchField` (`44.dp`, `CircleShape`, `#1C1C1E`).
 * [fieldModifier] is applied directly to the `BasicTextField` so callers can attach test tags.
 */
@Composable
internal fun LiveTvSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    clearDescription: String = stringResource(R.string.livetv_settings_clear),
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(LiveTvPhoneDimens.SearchFieldHeight)
            .clip(CircleShape)
            .background(LiveTvPhoneColors.GroupedCell)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = LiveTvPhoneColors.SecondaryText,
            modifier = Modifier.size(LiveTvPhoneDimens.MenuIndicatorSize),
        )
        Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = LiveTvPhoneText.RowLabel.copy(color = LiveTvPhoneColors.OnSurface),
                cursorBrush = SolidColor(LiveTvPhoneColors.OnSurface),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Search,
                ),
                modifier = fieldModifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Filled.Cancel,
                contentDescription = clearDescription,
                tint = LiveTvPhoneColors.SecondaryText,
                modifier = Modifier
                    .size(LiveTvPhoneDimens.MenuIndicatorSize + 4.dp)
                    .clip(CircleShape)
                    .clickable { onQueryChange("") },
            )
        }
    }
}

/** Port of host `LabelValueLine` so long labels wrap cleanly instead of being crushed by a trailing value. */
@Composable
private fun LiveTvLabelValueLine(
    label: @Composable () -> Unit,
    value: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    gap: Dp = 0.dp,
    valueMaxWidth: Dp = Dp.Infinity,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
) {
    Layout(contents = listOf(label, value), modifier = modifier) { (labels, values), constraints ->
        val labelNode = labels.first()
        val valueNode = values.first()
        val width = constraints.maxWidth
        val gapPx = gap.roundToPx()
        val valueLimit = if (valueMaxWidth == Dp.Infinity) width else minOf(width, valueMaxWidth.roundToPx())
        val longestWord = labelNode.minIntrinsicWidth(Constraints.Infinity)
        val valueRoom = maxOf(width - gapPx - longestWord, width / 3)
        val valuePlaceable = valueNode.measure(Constraints(maxWidth = minOf(valueLimit, valueRoom)))
        val usedGap = if (valuePlaceable.width > 0) gapPx else 0
        val labelWidth = maxOf(0, width - usedGap - valuePlaceable.width)
        val labelPlaceable = labelNode.measure(Constraints.fixedWidth(labelWidth))
        val height = maxOf(labelPlaceable.height, valuePlaceable.height)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            labelPlaceable.placeRelative(0, verticalAlignment.align(labelPlaceable.height, height))
            valuePlaceable.placeRelative(
                width - valuePlaceable.width,
                verticalAlignment.align(valuePlaceable.height, height),
            )
        }
    }
}
