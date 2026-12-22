// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties
import app.grainwave.livetv.phone.R

// --- Dialogs (host SiloDialog / SiloConfirmDialog) ---

internal enum class LiveTvDialogActionStyle { Default, Primary, Destructive, DestructiveQuiet }

internal data class LiveTvDialogAction(
    val label: String,
    val onClick: () -> Unit,
    val style: LiveTvDialogActionStyle = LiveTvDialogActionStyle.Default,
    val enabled: Boolean = true,
    val focusedByDefault: Boolean = false,
)

@Composable
internal fun LiveTvPhoneDialog(
    title: String,
    onDismissRequest: () -> Unit,
    actions: List<LiveTvDialogAction>,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = LiveTvPhoneColors.Foreground,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val shape = RoundedCornerShape(LiveTvPhoneDimens.DialogRadius)
        val initialFocus = remember { FocusRequester() }
        Column(
            modifier = modifier
                .padding(horizontal = 22.dp, vertical = 24.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(LiveTvPhoneColors.DialogSurface)
                .border(1.dp, LiveTvPhoneColors.DialogStroke, shape)
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 20.dp),
        ) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .padding(bottom = 16.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(iconTint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
                }
            }
            Text(
                text = title,
                color = LiveTvPhoneColors.Foreground,
                fontSize = 22.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!message.isNullOrBlank()) {
                Text(
                    text = message,
                    color = LiveTvPhoneColors.DialogBody,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            if (content != null) {
                CompositionLocalProvider(
                    LocalContentColor provides LiveTvPhoneColors.DialogBody,
                    LocalTextStyle provides TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
                ) {
                    Column(
                        modifier = Modifier.padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content,
                    )
                }
            }
            if (actions.isNotEmpty()) {
                Column(
                    modifier = Modifier.padding(top = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    actions.forEach { action ->
                        LiveTvDialogButton(action, if (action.focusedByDefault) initialFocus else null)
                    }
                    if (actions.any { it.focusedByDefault && it.enabled }) {
                        LaunchedEffect(Unit) { runCatching { initialFocus.requestFocus() } }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveTvDialogButton(action: LiveTvDialogAction, focusRequester: FocusRequester?) {
    val (fill, textColor) = when (action.style) {
        LiveTvDialogActionStyle.Primary -> LiveTvPhoneColors.Paper to LiveTvPhoneColors.Ink
        LiveTvDialogActionStyle.Destructive -> LiveTvPhoneColors.Destructive to Color.White
        LiveTvDialogActionStyle.DestructiveQuiet -> LiveTvPhoneColors.DialogDefaultButton to LiveTvPhoneColors.Destructive
        LiveTvDialogActionStyle.Default -> LiveTvPhoneColors.DialogDefaultButton to LiveTvPhoneColors.Foreground
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (action.enabled) 1f else 0.4f)
            .clip(shape)
            .background(fill)
            .then(if (focused) Modifier.border(2.dp, LiveTvPhoneColors.Foreground, shape) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clickable(
                enabled = action.enabled,
                role = Role.Button,
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = action.onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = action.label,
            color = textColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun LiveTvPhoneConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = true,
    confirmEnabled: Boolean = true,
    icon: ImageVector? = null,
) {
    LiveTvPhoneDialog(
        title = title,
        message = body,
        onDismissRequest = onDismiss,
        modifier = modifier,
        icon = icon,
        iconTint = if (destructive) LiveTvPhoneColors.Destructive else LiveTvPhoneColors.Foreground,
        actions = listOf(
            LiveTvDialogAction(
                label = confirmLabel,
                onClick = onConfirm,
                style = if (destructive) LiveTvDialogActionStyle.Destructive else LiveTvDialogActionStyle.Primary,
                enabled = confirmEnabled,
            ),
            LiveTvDialogAction(label = dismissLabel, onClick = onDismiss),
        ),
    )
}

// --- Menus (host SiloDropdownMenu / SiloMenuItem / SiloMenuDivider) ---

@Composable
internal fun LiveTvDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    scrollState: ScrollState = rememberScrollState(),
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.widthIn(min = LiveTvPhoneDimens.MenuMinWidth),
        offset = offset,
        scrollState = scrollState,
        properties = properties,
        shape = RoundedCornerShape(LiveTvPhoneDimens.MenuRadius),
        containerColor = LiveTvPhoneColors.MenuSurface,
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
        border = BorderStroke(LiveTvPhoneDimens.MenuBorderThickness, LiveTvPhoneColors.MenuStroke),
        content = content,
    )
}

@Composable
internal fun LiveTvMenuDivider() {
    Box(
        modifier = Modifier
            .padding(vertical = 4.dp)
            .fillMaxWidth()
            .height(1.dp)
            .background(LiveTvPhoneColors.MenuSeparator),
    )
}

@Composable
internal fun LiveTvMenuItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    checked: Boolean = false,
    destructive: Boolean = false,
    showDivider: Boolean = false,
) {
    if (showDivider) LiveTvMenuDivider()
    val labelColor = if (destructive) LiveTvPhoneColors.Destructive else LiveTvPhoneColors.Foreground
    DropdownMenuItem(
        text = {
            ProvideTextStyle(LiveTvPhoneText.MenuLabel) {
                Text(
                    text = label,
                    color = labelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvPhoneDimens.MenuRowMinHeight)
            .then(if (checked) Modifier.background(LiveTvPhoneColors.MenuSelected) else Modifier),
        leadingIcon = icon?.let { vector ->
            { Icon(imageVector = vector, contentDescription = null, modifier = Modifier.size(22.dp)) }
        },
        trailingIcon = if (checked) {
            { Icon(Icons.Rounded.Check, contentDescription = null, tint = LiveTvPhoneColors.Foreground, modifier = Modifier.size(20.dp)) }
        } else {
            null
        },
        colors = MenuDefaults.itemColors(
            textColor = labelColor,
            leadingIconColor = if (destructive) LiveTvPhoneColors.Destructive else LiveTvPhoneColors.MenuIcon,
            trailingIconColor = LiveTvPhoneColors.MenuDetail,
        ),
        contentPadding = PaddingValues(horizontal = LiveTvPhoneDimens.MenuHorizontalPadding),
    )
}

// --- Fields & Action Buttons (host MarqueeTextField / MarqueeFieldGroup / MarqueeButton) ---

private val LocalLiveTvFieldGrouped = compositionLocalOf { false }

@Composable
internal fun LiveTvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    icon: ImageVector? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    imeAction: ImeAction = ImeAction.Next,
    isSecure: Boolean = false,
    showsClearButton: Boolean = false,
    isError: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 4,
) {
    val grouped = LocalLiveTvFieldGrouped.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var reveal by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(LiveTvPhoneDimens.FieldCorner)
    val textStyle = TextStyle(color = LiveTvPhoneColors.Paper, fontSize = 17.sp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (singleLine) {
                    Modifier.height(LiveTvPhoneDimens.FieldHeight)
                } else {
                    Modifier.heightIn(min = LiveTvPhoneDimens.FieldHeight)
                },
            )
            .alpha(if (enabled) 1f else 0.5f)
            .then(
                if (grouped) {
                    if (isError) Modifier.background(LiveTvPhoneColors.Destructive.copy(alpha = 0.08f)) else Modifier
                } else {
                    Modifier
                        .clip(shape)
                        .background(
                            when {
                                isError -> LiveTvPhoneColors.Destructive.copy(alpha = 0.08f)
                                focused -> LiveTvPhoneColors.FieldFocusedFill
                                else -> LiveTvPhoneColors.FieldFill
                            },
                        )
                        .border(
                            1.dp,
                            when {
                                isError -> LiveTvPhoneColors.Destructive.copy(alpha = 0.65f)
                                focused -> LiveTvPhoneColors.FieldFocusedBorder
                                else -> LiveTvPhoneColors.FieldBorder
                            },
                            shape,
                        )
                },
            )
            .padding(horizontal = 16.dp, vertical = if (singleLine) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = LiveTvPhoneColors.TertiaryText,
                modifier = Modifier.size(20.dp),
            )
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = textStyle.copy(color = LiveTvPhoneColors.TertiaryText),
                    maxLines = if (singleLine) 1 else maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = fieldModifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder },
                enabled = enabled,
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                textStyle = textStyle,
                cursorBrush = SolidColor(LiveTvPhoneColors.FieldCursor),
                visualTransformation = if (isSecure && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (
                        isSecure &&
                        keyboardType != KeyboardType.NumberPassword &&
                        keyboardType != KeyboardType.Number
                    ) {
                        KeyboardType.Password
                    } else {
                        keyboardType
                    },
                    capitalization = capitalization,
                    imeAction = imeAction,
                    autoCorrectEnabled = false,
                ),
                interactionSource = interaction,
            )
        }
        if (isSecure) {
            Icon(
                imageVector = if (reveal) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                contentDescription = null,
                tint = LiveTvPhoneColors.TertiaryText,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { reveal = !reveal }
                    .padding(4.dp)
                    .size(20.dp),
            )
        } else if (showsClearButton && value.isNotEmpty() && enabled) {
            Icon(
                imageVector = Icons.Filled.Cancel,
                contentDescription = stringResource(R.string.livetv_settings_clear),
                tint = Color.White.copy(alpha = 0.30f),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onValueChange("") }
                    .padding(4.dp)
                    .size(18.dp),
            )
        }
    }
}

@Composable
internal fun LiveTvFieldGroup(
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(LiveTvPhoneDimens.FieldCorner)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvPhoneColors.FieldFill)
            .border(
                1.dp,
                if (isError) LiveTvPhoneColors.Destructive.copy(alpha = 0.65f) else LiveTvPhoneColors.FieldBorder,
                shape,
            ),
    ) {
        CompositionLocalProvider(LocalLiveTvFieldGrouped provides true) { content() }
    }
}

@Composable
internal fun LiveTvFieldSeparator(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(LiveTvPhoneColors.Separator))
}

internal enum class LiveTvButtonKind { Primary, Glass, Plain, Destructive }

@Composable
internal fun LiveTvActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: LiveTvButtonKind = LiveTvButtonKind.Primary,
    fullWidth: Boolean = true,
    isLoading: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
    icon: ImageVector? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val ink = when (kind) {
        LiveTvButtonKind.Primary -> Color.Black
        LiveTvButtonKind.Glass -> LiveTvPhoneColors.Paper
        LiveTvButtonKind.Plain -> LiveTvPhoneColors.SecondaryText
        LiveTvButtonKind.Destructive -> LiveTvPhoneColors.Destructive
    }
    val height = when {
        compact -> 40.dp
        kind == LiveTvButtonKind.Plain -> LiveTvPhoneDimens.ButtonHeight - 8.dp
        else -> LiveTvPhoneDimens.ButtonHeight
    }
    val fontSize = if (compact) 14.5.sp else 17.sp
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            .height(height)
            // Before the background, so a disabled or pressed button dims its fill too, not
            // only its label.
            .alpha(if (!enabled) 0.45f else if (pressed) 0.7f else 1f)
            .clip(CircleShape)
            .then(
                when (kind) {
                    LiveTvButtonKind.Primary -> Modifier.background(LiveTvPhoneColors.Paper)
                    LiveTvButtonKind.Glass -> Modifier
                        .background(LiveTvPhoneColors.GlassFill)
                        .border(1.dp, LiveTvPhoneColors.Hairline, CircleShape)
                    LiveTvButtonKind.Destructive -> Modifier
                        .background(LiveTvPhoneColors.Destructive.copy(alpha = 0.14f))
                        .border(1.dp, LiveTvPhoneColors.Destructive.copy(alpha = 0.35f), CircleShape)
                    LiveTvButtonKind.Plain -> Modifier
                },
            )
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = if (compact) 16.dp else LiveTvPhoneDimens.ButtonPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isLoading) {
            CircularProgressIndicator(color = ink, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        } else if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = ink, modifier = Modifier.size(if (compact) 16.dp else 18.dp))
        }
        Text(
            text = text,
            color = ink,
            fontSize = fontSize,
            fontWeight = if (kind == LiveTvButtonKind.Plain) FontWeight.Medium else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LiveTvErrorText(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = LiveTvPhoneColors.Destructive,
            modifier = Modifier.size(16.dp).offset(y = 2.dp),
        )
        Text(
            text = text,
            color = LiveTvPhoneColors.Destructive,
            fontSize = 14.sp,
            lineHeight = 19.sp,
        )
    }
}

// --- Pills & Chips (host ControlPill / FilterChip) ---

@Composable
internal fun LiveTvControlPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    active: Boolean = false,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val baseContentColor = when {
        destructive -> LiveTvPhoneColors.Destructive
        else -> LiveTvPhoneColors.OnSurface
    }
    val baseContainerColor = when {
        destructive -> LiveTvPhoneColors.Destructive.copy(alpha = 0.12f)
        active -> LiveTvPhoneColors.ControlPillActiveBg
        else -> LiveTvPhoneColors.ControlPillBg
    }
    val contentColor = if (enabled) baseContentColor else baseContentColor.copy(alpha = LiveTvPhoneDimens.DisabledAlpha)
    val containerColor = if (enabled) baseContainerColor else baseContainerColor.copy(alpha = 0.5f)
    val borderColor = when {
        destructive -> LiveTvPhoneColors.Destructive.copy(alpha = 0.30f)
        else -> LiveTvPhoneColors.Outline
    }
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .widthIn(min = ButtonDefaults.MinWidth)
            .heightIn(min = LiveTvPhoneDimens.ControlPillHeight)
            .clip(CircleShape)
            .background(containerColor)
            .border(1.dp, borderColor, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = label,
            color = contentColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Capsule selection chip matching host `PersonDetailScreen.FilterChip` / `SiloNavPillSelected`:
 * solid `#EDEDED` / `#0B0B0C` when selected, translucent `White@0.08` + `1.dp` `White@0.12` border
 * when unselected, inside a `48.dp` minimum touch target. [detail] is a short value after the label,
 * such as a count; it stays whole when a long label is cut.
 */
@Composable
internal fun LiveTvFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: Role = Role.RadioButton,
    selectedBackgroundColor: Color = LiveTvPhoneColors.Paper,
    selectedContentColor: Color = LiveTvPhoneColors.Ink,
    detail: String? = null,
) {
    val bg = if (selected) selectedBackgroundColor else LiveTvPhoneColors.ChipUnselectedBg
    val fg = if (selected) selectedContentColor else LiveTvPhoneColors.SecondaryText
    val borderColor = if (selected) Color.Transparent else LiveTvPhoneColors.Outline
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = LiveTvPhoneDimens.FilterChipHeight)
            .clip(CircleShape)
            .background(bg)
            .then(if (!selected) Modifier.border(1.dp, borderColor, CircleShape) else Modifier)
            .selectable(selected = selected, role = role, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (detail != null) {
                Text(
                    text = detail,
                    color = fg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

// --- Empty / Error / Loading Views (host EmptyStateView / ErrorView / LoadingIndicator) ---

@Composable
internal fun LiveTvEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector = Icons.Outlined.Inbox,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = LiveTvPhoneColors.OnSurface.copy(alpha = 0.30f),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = LiveTvPhoneText.Subheadline,
            color = LiveTvPhoneColors.OnSurface,
            textAlign = TextAlign.Center,
        )
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = subtitle,
                style = LiveTvPhoneText.Caption,
                color = LiveTvPhoneColors.SecondaryText,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }
}

@Composable
internal fun LiveTvErrorState(
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    onRetry: (() -> Unit)? = null,
    retryLabel: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = LiveTvPhoneColors.Destructive,
        )
        if (!title.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = title,
                style = LiveTvPhoneText.Headline,
                color = LiveTvPhoneColors.OnSurface,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(modifier = Modifier.height(if (title.isNullOrBlank()) 16.dp else 8.dp))
        Text(
            text = message,
            style = LiveTvPhoneText.Body,
            color = LiveTvPhoneColors.SecondaryText,
            textAlign = TextAlign.Center,
        )
        if (onRetry != null && !retryLabel.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(24.dp))
            LiveTvActionButton(
                text = retryLabel,
                onClick = onRetry,
                kind = LiveTvButtonKind.Primary,
                fullWidth = false,
                compact = true,
            )
        }
    }
}

@Composable
internal fun LiveTvLoadingState(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(48.dp),
            color = LiveTvPhoneColors.Primary,
            strokeWidth = 4.dp,
        )
    }
}

/**
 * Row action wrapper with `clearAndSetSemantics` safety for decorative icons on player discs.
 */
@Composable
internal fun LiveTvPlayerDisc(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = LiveTvPhoneDimens.PlayerDiscSize,
    enabled: Boolean = true,
    fill: Color = LiveTvPhoneColors.PlayerDisc,
    stroke: Color = LiveTvPhoneColors.PlayerDiscStroke,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, stroke, CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            )
            .alpha(if (enabled) 1f else 0.32f),
        contentAlignment = Alignment.Center,
    ) {
        Box(modifier = Modifier.clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            content()
        }
    }
}
