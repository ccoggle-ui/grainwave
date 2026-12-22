// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)

package app.grainwave.livetv.phone.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.favorites.ChannelListView
import app.grainwave.livetv.favorites.FavoriteListResult
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.favorites.favoriteChannelKey
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvDialogAction
import app.grainwave.livetv.phone.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Bottom sheet for adding or removing [channel] from the user's extra favorites lists and custom
 * channel groups, plus creating a new list or group inline.
 *
 * If Pro is absent or expires while the sheet is open, any mutation calls [onRequirePro] so the
 * host opens the Pro paywall.
 */
@Composable
internal fun AddToListPhoneSheet(
    channel: LiveChannelEntity,
    onRequirePro: () -> Unit,
    onDismiss: () -> Unit,
    favoriteLists: FavoriteListsRepository = koinInject(),
    entitlements: Entitlements = koinInject(),
) {
    val lists by favoriteLists.channelLists.collectAsState(initial = emptyList())
    val initialReadOnly = remember(entitlements) { !entitlements.has(ProFeature.MULTIPLE_FAVORITES) }
    val isReadOnly by favoriteLists.isReadOnly.collectAsState(initial = initialReadOnly)
    val scope = rememberCoroutineScope()
    var createKind by remember { mutableStateOf<FavoriteListKind?>(null) }
    var busy by remember { mutableStateOf(false) }

    val channelTitle = remember(channel.displayNumber, channel.name) {
        listOf(channel.displayNumber, channel.name)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LiveTvPhoneColors.DialogSurface,
        contentColor = LiveTvPhoneColors.Foreground,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.24f)),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_fav_lists_picker_title),
                    color = LiveTvPhoneColors.OnSurface,
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channelTitle.isNotEmpty()) {
                    Text(
                        text = channelTitle,
                        style = LiveTvPhoneText.Body,
                        color = LiveTvPhoneColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (lists.isEmpty()) {
                    Text(
                        text = stringResource(R.string.livetv_fav_lists_picker_empty),
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .liveTvRowDivider(show = true, startInset = 20.dp)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    )
                } else {
                    lists.forEach { list ->
                        val targetKey = remember(list.sourceId, channel) {
                            favoriteChannelKey(list.sourceId, channel)
                        }
                        val isMember = remember(list.channels, list.sourceId, targetKey) {
                            list.channels.any { favoriteChannelKey(list.sourceId, it) == targetKey }
                        }
                        PickerListRow(
                            list = list,
                            checked = isMember,
                            enabled = !busy,
                            onToggle = {
                                if (busy) return@PickerListRow
                                if (isReadOnly) {
                                    onDismiss()
                                    onRequirePro()
                                    return@PickerListRow
                                }
                                scope.launch {
                                    busy = true
                                    try {
                                        val result = if (isMember) {
                                            favoriteLists.removeChannel(
                                                listId = list.id,
                                                channel = channel,
                                                sourceId = list.sourceId,
                                            )
                                        } else {
                                            favoriteLists.addChannel(
                                                listId = list.id,
                                                channel = channel,
                                                sourceId = list.sourceId,
                                            )
                                        }
                                        if (result is FavoriteListResult.NeedsPro) {
                                            onDismiss()
                                            onRequirePro()
                                        }
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        )
                    }
                }
            }

            PickerActionRow(
                icon = Icons.Outlined.Add,
                label = stringResource(R.string.livetv_fav_lists_picker_new_list),
                enabled = !busy,
                onClick = {
                    if (isReadOnly) {
                        onDismiss()
                        onRequirePro()
                    } else {
                        createKind = FavoriteListKind.FAVORITES
                    }
                },
            )
            PickerActionRow(
                icon = Icons.Outlined.CreateNewFolder,
                label = stringResource(R.string.livetv_fav_lists_picker_new_group),
                enabled = !busy,
                onClick = {
                    if (isReadOnly) {
                        onDismiss()
                        onRequirePro()
                    } else {
                        createKind = FavoriteListKind.GROUP
                    }
                },
            )
            PickerActionRow(
                icon = Icons.Outlined.Close,
                label = stringResource(R.string.livetv_fav_lists_picker_done),
                enabled = true,
                onClick = onDismiss,
            )
        }
    }

    createKind?.let { kind ->
        FavoriteListNameDialog(
            title = stringResource(
                if (kind == FavoriteListKind.GROUP) {
                    R.string.livetv_fav_lists_create_group_title
                } else {
                    R.string.livetv_fav_lists_create_list_title
                },
            ),
            initialName = "",
            confirmLabel = stringResource(R.string.livetv_fav_lists_create_confirm),
            enabled = !busy,
            onConfirm = { trimmedName ->
                if (busy) return@FavoriteListNameDialog
                scope.launch {
                    busy = true
                    try {
                        when (val created = favoriteLists.createList(name = trimmedName, kind = kind)) {
                            is FavoriteListResult.NeedsPro -> {
                                createKind = null
                                onDismiss()
                                onRequirePro()
                            }
                            is FavoriteListResult.Ok -> {
                                createKind = null
                                val added = favoriteLists.addChannel(
                                    listId = created.value,
                                    channel = channel,
                                )
                                if (added is FavoriteListResult.NeedsPro) {
                                    onDismiss()
                                    onRequirePro()
                                }
                            }
                        }
                    } finally {
                        busy = false
                    }
                }
            },
            onDismiss = {
                if (!busy) createKind = null
            },
        )
    }
}

@Composable
private fun PickerListRow(
    list: ChannelListView,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val icon = if (list.kind == FavoriteListKind.GROUP) {
        Icons.Outlined.Folder
    } else {
        Icons.Outlined.StarOutline
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .liveTvRowDivider(show = true, startInset = 20.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LiveTvPhoneColors.MenuIcon,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = list.name,
                color = LiveTvPhoneColors.Foreground,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = favoriteListSummary(list),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(LiveTvPhoneDimens.RowTrailingGap))
        Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            tint = LiveTvPhoneColors.OnSurface.copy(alpha = if (checked) 1f else 0f),
            modifier = Modifier.size(LiveTvPhoneDimens.ChevronSize),
        )
    }
}

@Composable
private fun PickerActionRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .liveTvRowDivider(show = true, startInset = 20.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LiveTvPhoneColors.MenuIcon,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            color = LiveTvPhoneColors.Foreground,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun favoriteListSummary(list: ChannelListView): String {
    val kindLabel = stringResource(
        if (list.kind == FavoriteListKind.GROUP) {
            R.string.livetv_fav_lists_kind_group
        } else {
            R.string.livetv_fav_lists_kind_favorites
        },
    )
    val countLabel = pluralStringResource(
        R.plurals.livetv_fav_lists_channel_count,
        list.channels.size,
        list.channels.size,
    )
    return stringResource(R.string.livetv_fav_lists_summary, kindLabel, countLabel)
}

/**
 * Shared create / rename prompt dialog for extra favorites lists and channel groups. With
 * [blankHelpText] a blank name is accepted, and the text says what it does.
 */
@Composable
internal fun FavoriteListNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    enabled: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    blankHelpText: String? = null,
) {
    var name by rememberSaveable(title, initialName) { mutableStateOf(initialName) }
    var blankError by remember { mutableStateOf(false) }

    LiveTvPhoneDialog(
        title = title,
        onDismissRequest = onDismiss,
        actions = listOf(
            LiveTvDialogAction(
                label = confirmLabel,
                style = LiveTvDialogActionStyle.Primary,
                enabled = enabled,
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isEmpty() && blankHelpText == null) {
                        blankError = true
                    } else {
                        blankError = false
                        onConfirm(trimmed)
                    }
                },
            ),
            LiveTvDialogAction(
                label = stringResource(R.string.livetv_fav_lists_cancel),
                enabled = enabled,
                onClick = onDismiss,
            ),
        ),
    ) {
        LiveTvTextField(
            value = name,
            onValueChange = {
                name = it
                if (blankError && it.trim().isNotEmpty()) blankError = false
            },
            placeholder = stringResource(R.string.livetv_fav_lists_name_hint),
            icon = Icons.Outlined.Label,
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done,
            showsClearButton = true,
            isError = blankError,
            enabled = enabled,
        )
        if (blankError) {
            LiveTvErrorText(text = stringResource(R.string.livetv_fav_lists_name_error_blank))
        }
        if (blankHelpText != null) {
            Text(
                text = blankHelpText,
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.DialogBody,
            )
        }
    }
}
