// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.favorites

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.favorites.ChannelListView
import app.grainwave.livetv.favorites.FavoriteListResult
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.favorites.favoriteChannelKey
import app.grainwave.livetv.phone.ProScreen
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvNavigationRow
import app.grainwave.livetv.phone.ui.LiveTvPageScaffold
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneConfirmDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvProse
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.LiveTvSectionHeader
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Phone management screen for extra favorites lists and custom channel groups (Pro feature
 * [ProFeature.MULTIPLE_FAVORITES]).
 *
 * Lets the user create, rename, delete (with confirmation), and reorder lists/groups, and open a
 * list to reorder or remove its channels. When Pro is inactive, all lists remain visible and
 * inspectable read-only with a banner and "Get Pro" button, and editing controls are disabled.
 */
@Composable
fun FavoriteListsPhoneScreen(
    onDismiss: () -> Unit,
    favoriteLists: FavoriteListsRepository = koinInject(),
    entitlements: Entitlements = koinInject(),
) {
    val listsState by remember(favoriteLists) {
        favoriteLists.channelLists.map<List<ChannelListView>, List<ChannelListView>?> { it }
    }.collectAsState(initial = null)
    val lists = listsState.orEmpty()
    val initialReadOnly = remember(entitlements) { !entitlements.has(ProFeature.MULTIPLE_FAVORITES) }
    val isReadOnly by favoriteLists.isReadOnly.collectAsState(initial = initialReadOnly)
    val scope = rememberCoroutineScope()

    var selectedListId by rememberSaveable { mutableStateOf<Long?>(null) }
    var createKind by remember { mutableStateOf<FavoriteListKind?>(null) }
    var renamingList by remember { mutableStateOf<ChannelListView?>(null) }
    var deletingList by remember { mutableStateOf<ChannelListView?>(null) }
    var showPro by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    val selectedList = selectedListId?.let { id -> lists.firstOrNull { it.id == id } }

    LaunchedEffect(listsState, selectedListId) {
        if (listsState != null && selectedListId != null && selectedList == null) {
            selectedListId = null
        }
    }

    fun launchMutation(block: suspend () -> FavoriteListResult<*>) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                if (block() is FavoriteListResult.NeedsPro) {
                    showPro = true
                }
            } finally {
                busy = false
            }
        }
    }

    Dialog(
        onDismissRequest = {
            if (selectedList != null) {
                selectedListId = null
            } else {
                onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ConfigureFullScreenDialogWindow()
        if (selectedList != null) {
            FavoriteListDetailContent(
                list = selectedList,
                isReadOnly = isReadOnly,
                busy = busy,
                onBack = { selectedListId = null },
                onGetPro = { showPro = true },
                onMoveChannel = { fromIndex, toIndex ->
                    val keys = selectedList.channels
                        .map { favoriteChannelKey(selectedList.sourceId, it) }
                        .toMutableList()
                    if (fromIndex in keys.indices && toIndex in keys.indices) {
                        val moved = keys.removeAt(fromIndex)
                        keys.add(toIndex, moved)
                        launchMutation {
                            favoriteLists.reorderChannels(
                                listId = selectedList.id,
                                sourceId = selectedList.sourceId,
                                orderedChannelKeys = keys,
                            )
                        }
                    }
                },
                onRemoveChannel = { channel ->
                    launchMutation {
                        favoriteLists.removeChannel(
                            listId = selectedList.id,
                            channel = channel,
                            sourceId = selectedList.sourceId,
                        )
                    }
                },
            )
        } else {
            FavoriteListsOverviewContent(
                lists = lists,
                hasLoaded = listsState != null,
                isReadOnly = isReadOnly,
                busy = busy,
                onBack = onDismiss,
                onGetPro = { showPro = true },
                onCreate = { kind -> createKind = kind },
                onOpenList = { list -> selectedListId = list.id },
                onMoveList = { fromIndex, toIndex ->
                    val ids = lists.map { it.id }.toMutableList()
                    if (fromIndex in ids.indices && toIndex in ids.indices) {
                        val moved = ids.removeAt(fromIndex)
                        ids.add(toIndex, moved)
                        launchMutation { favoriteLists.reorderLists(ids) }
                    }
                },
                onRenameList = { list -> renamingList = list },
                onDeleteList = { list -> deletingList = list },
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
                        val result = favoriteLists.createList(name = trimmedName, kind = kind)
                        createKind = null
                        if (result is FavoriteListResult.NeedsPro) {
                            showPro = true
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

    renamingList?.let { list ->
        FavoriteListNameDialog(
            title = stringResource(
                if (list.kind == FavoriteListKind.GROUP) {
                    R.string.livetv_fav_lists_rename_group_title
                } else {
                    R.string.livetv_fav_lists_rename_list_title
                },
            ),
            initialName = list.name,
            confirmLabel = stringResource(R.string.livetv_fav_lists_save_confirm),
            enabled = !busy,
            onConfirm = { trimmedName ->
                if (busy) return@FavoriteListNameDialog
                scope.launch {
                    busy = true
                    try {
                        val result = favoriteLists.renameList(listId = list.id, name = trimmedName)
                        renamingList = null
                        if (result is FavoriteListResult.NeedsPro) {
                            showPro = true
                        }
                    } finally {
                        busy = false
                    }
                }
            },
            onDismiss = {
                if (!busy) renamingList = null
            },
        )
    }

    deletingList?.let { list ->
        LiveTvPhoneConfirmDialog(
            title = stringResource(R.string.livetv_fav_lists_delete_title, list.name),
            body = stringResource(R.string.livetv_fav_lists_delete_body),
            confirmLabel = stringResource(R.string.livetv_fav_lists_delete_confirm),
            dismissLabel = stringResource(R.string.livetv_fav_lists_cancel),
            destructive = true,
            confirmEnabled = !busy,
            icon = Icons.Outlined.DeleteOutline,
            onConfirm = {
                if (busy) return@LiveTvPhoneConfirmDialog
                scope.launch {
                    busy = true
                    try {
                        val result = favoriteLists.deleteList(list.id)
                        if (selectedListId == list.id) selectedListId = null
                        deletingList = null
                        if (result is FavoriteListResult.NeedsPro) {
                            showPro = true
                        }
                    } finally {
                        busy = false
                    }
                }
            },
            onDismiss = {
                if (!busy) deletingList = null
            },
        )
    }

    if (showPro) {
        ProScreen(onDismiss = { showPro = false })
    }
}

@Composable
private fun FavoriteListsOverviewContent(
    lists: List<ChannelListView>,
    hasLoaded: Boolean,
    isReadOnly: Boolean,
    busy: Boolean,
    onBack: () -> Unit,
    onGetPro: () -> Unit,
    onCreate: (FavoriteListKind) -> Unit,
    onOpenList: (ChannelListView) -> Unit,
    onMoveList: (fromIndex: Int, toIndex: Int) -> Unit,
    onRenameList: (ChannelListView) -> Unit,
    onDeleteList: (ChannelListView) -> Unit,
) {
    LiveTvPageScaffold(
        title = stringResource(R.string.livetv_fav_lists_title),
        onBackClick = onBack,
        backDescription = stringResource(R.string.livetv_fav_lists_back),
    ) {
        if (isReadOnly) {
            item(key = "readonly_banner") {
                ReadOnlyProBanner(onGetPro = onGetPro)
            }
        }

        item(key = "create_actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_fav_lists_new_list),
                    onClick = { onCreate(FavoriteListKind.FAVORITES) },
                    kind = LiveTvButtonKind.Primary,
                    fullWidth = false,
                    compact = true,
                    enabled = !isReadOnly && !busy,
                    icon = Icons.Outlined.Add,
                    modifier = Modifier.weight(1f),
                )
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_fav_lists_new_group),
                    onClick = { onCreate(FavoriteListKind.GROUP) },
                    kind = LiveTvButtonKind.Glass,
                    fullWidth = false,
                    compact = true,
                    enabled = !isReadOnly && !busy,
                    icon = Icons.Outlined.CreateNewFolder,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (hasLoaded && lists.isEmpty()) {
            item(key = "empty") {
                LiveTvSectionCard {
                    LiveTvProse(
                        body = stringResource(R.string.livetv_fav_lists_empty),
                        showDivider = false,
                    )
                }
            }
        } else {
            itemsIndexed(lists, key = { _, list -> list.id }) { index, list ->
                FavoriteListCard(
                    list = list,
                    canMoveUp = !isReadOnly && !busy && index > 0,
                    canMoveDown = !isReadOnly && !busy && index < lists.lastIndex,
                    canEdit = !isReadOnly && !busy,
                    onOpen = { onOpenList(list) },
                    onMoveUp = { onMoveList(index, index - 1) },
                    onMoveDown = { onMoveList(index, index + 1) },
                    onRename = { onRenameList(list) },
                    onDelete = { onDeleteList(list) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FavoriteListCard(
    list: ChannelListView,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canEdit: Boolean,
    onOpen: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val moveUpCd = stringResource(R.string.livetv_fav_lists_move_up_cd, list.name)
    val moveDownCd = stringResource(R.string.livetv_fav_lists_move_down_cd, list.name)

    LiveTvSectionCard {
        LiveTvNavigationRow(
            label = list.name,
            description = favoriteListSummary(list),
            onClick = onOpen,
        )

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .liveTvRowDivider(show = true)
                .padding(horizontal = LiveTvPhoneDimens.RowHorizontalPadding, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircleIconActionButton(
                icon = Icons.Outlined.KeyboardArrowUp,
                description = moveUpCd,
                enabled = canMoveUp,
                onClick = onMoveUp,
            )
            CircleIconActionButton(
                icon = Icons.Outlined.KeyboardArrowDown,
                description = moveDownCd,
                enabled = canMoveDown,
                onClick = onMoveDown,
            )
            LiveTvControlPill(
                label = stringResource(R.string.livetv_fav_lists_action_rename),
                icon = Icons.Outlined.Edit,
                enabled = canEdit,
                onClick = onRename,
            )
            LiveTvControlPill(
                label = stringResource(R.string.livetv_fav_lists_action_delete),
                icon = Icons.Outlined.DeleteOutline,
                destructive = true,
                enabled = canEdit,
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun FavoriteListDetailContent(
    list: ChannelListView,
    isReadOnly: Boolean,
    busy: Boolean,
    onBack: () -> Unit,
    onGetPro: () -> Unit,
    onMoveChannel: (fromIndex: Int, toIndex: Int) -> Unit,
    onRemoveChannel: (LiveChannelEntity) -> Unit,
) {
    val cardRadius = LiveTvPhoneDimens.GroupRadius

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(LiveTvPhoneColors.SettingsBackground),
        topBar = {
            LiveTvTopBar(
                title = list.name,
                onBackClick = onBack,
                backDescription = stringResource(R.string.livetv_fav_lists_back),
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
                bottom = LiveTvPhoneDimens.PageBottomSpacer,
            ),
        ) {
            if (isReadOnly) {
                item(key = "readonly_banner") {
                    ReadOnlyProBanner(onGetPro = onGetPro)
                    Spacer(modifier = Modifier.height(LiveTvPhoneDimens.SectionGap))
                }
            }

            if (list.channels.isEmpty()) {
                item(key = "empty") {
                    LiveTvSectionCard {
                        LiveTvProse(
                            body = stringResource(R.string.livetv_fav_lists_detail_empty),
                            showDivider = false,
                        )
                    }
                }
            } else {
                item(key = "header") {
                    LiveTvSectionHeader(title = favoriteListSummary(list))
                }
                itemsIndexed(
                    items = list.channels,
                    key = { _, channel -> favoriteChannelKey(list.sourceId, channel) },
                ) { index, channel ->
                    val isFirst = index == 0
                    val isLast = index == list.channels.lastIndex
                    val shape: Shape = when {
                        isFirst && isLast -> RoundedCornerShape(cardRadius)
                        isFirst -> RoundedCornerShape(topStart = cardRadius, topEnd = cardRadius)
                        isLast -> RoundedCornerShape(bottomStart = cardRadius, bottomEnd = cardRadius)
                        else -> RectangleShape
                    }
                    ListChannelRow(
                        channel = channel,
                        shape = shape,
                        showDivider = !isFirst,
                        canMoveUp = !isReadOnly && !busy && index > 0,
                        canMoveDown = !isReadOnly && !busy && index < list.channels.lastIndex,
                        canRemove = !isReadOnly && !busy,
                        onMoveUp = { onMoveChannel(index, index - 1) },
                        onMoveDown = { onMoveChannel(index, index + 1) },
                        onRemove = { onRemoveChannel(channel) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ListChannelRow(
    channel: LiveChannelEntity,
    shape: Shape,
    showDivider: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canRemove: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val moveUpCd = stringResource(R.string.livetv_fav_lists_move_up_cd, channel.name)
    val moveDownCd = stringResource(R.string.livetv_fav_lists_move_down_cd, channel.name)
    val removeCd = stringResource(R.string.livetv_fav_lists_remove_channel_cd, channel.name)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvPhoneColors.GroupedCell)
            .liveTvRowDivider(show = showDivider)
            .heightIn(min = LiveTvPhoneDimens.OverviewRowMinHeight)
            .padding(
                horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                vertical = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (channel.displayNumber.isNotEmpty()) {
                Text(
                    text = channel.displayNumber,
                    style = LiveTvPhoneText.TimeTabular,
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                )
            }
            Text(
                text = channel.name,
                style = LiveTvPhoneText.RowLabel,
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        CircleIconActionButton(
            icon = Icons.Outlined.KeyboardArrowUp,
            description = moveUpCd,
            enabled = canMoveUp,
            onClick = onMoveUp,
        )
        CircleIconActionButton(
            icon = Icons.Outlined.KeyboardArrowDown,
            description = moveDownCd,
            enabled = canMoveDown,
            onClick = onMoveDown,
        )
        CircleIconActionButton(
            icon = Icons.Outlined.Close,
            description = removeCd,
            enabled = canRemove,
            destructive = true,
            onClick = onRemove,
        )
    }
}

@Composable
private fun ReadOnlyProBanner(
    onGetPro: () -> Unit,
) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = LiveTvPhoneDimens.RowHorizontalPadding,
                    vertical = LiveTvPhoneDimens.RowVerticalPadding,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = LiveTvPhoneColors.Warning,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(18.dp),
                )
                Text(
                    text = stringResource(R.string.livetv_fav_lists_readonly_banner),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.OnSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            LiveTvActionButton(
                text = stringResource(R.string.livetv_fav_lists_get_pro),
                onClick = onGetPro,
                kind = LiveTvButtonKind.Primary,
                compact = true,
            )
        }
    }
}

@Composable
private fun CircleIconActionButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val tint: Color = if (destructive) LiveTvPhoneColors.Destructive else LiveTvPhoneColors.OnSurface
    val bg: Color = if (destructive) {
        LiveTvPhoneColors.Destructive.copy(alpha = 0.12f)
    } else {
        LiveTvPhoneColors.ControlPillBg
    }
    val border: Color = if (destructive) {
        LiveTvPhoneColors.Destructive.copy(alpha = 0.30f)
    } else {
        LiveTvPhoneColors.Outline
    }
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(34.dp)
            .alpha(if (enabled) 1f else LiveTvPhoneDimens.DisabledAlpha)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, border, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
    }
}
