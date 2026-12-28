// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.favorites

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.data.FavoriteListKind
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.favorites.ChannelListView
import app.grainwave.livetv.favorites.FavoriteListResult
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.favorites.favoriteChannelKey
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.tv.ProScreen
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialog
import app.grainwave.livetv.tv.ui.LiveTvDialogAction
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.tv.ui.LiveTvPaneHeader
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvInvertedRowBorder
import app.grainwave.livetv.tv.ui.liveTvInvertedRowColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private sealed interface ManagerFocusTarget {
    data class LeftList(val listId: Long) : ManagerFocusTarget

    data object HeaderNewList : ManagerFocusTarget

    data object HeaderNewGroup : ManagerFocusTarget

    data object RenameButton : ManagerFocusTarget

    data object MoveUpButton : ManagerFocusTarget

    data object MoveDownButton : ManagerFocusTarget

    data object DeleteButton : ManagerFocusTarget

    data class RightChannel(
        val listId: Long,
        val channelKey: String,
    ) : ManagerFocusTarget

    data object EmptyCreateList : ManagerFocusTarget

    data object EmptyCreateGroup : ManagerFocusTarget

    data object ReadOnlyGetPro : ManagerFocusTarget
}

private fun ManagerFocusTarget?.isEditableControl(): Boolean = when (this) {
    ManagerFocusTarget.HeaderNewList,
    ManagerFocusTarget.HeaderNewGroup,
    ManagerFocusTarget.RenameButton,
    ManagerFocusTarget.MoveUpButton,
    ManagerFocusTarget.MoveDownButton,
    ManagerFocusTarget.DeleteButton,
    ManagerFocusTarget.EmptyCreateList,
    ManagerFocusTarget.EmptyCreateGroup -> true

    is ManagerFocusTarget.LeftList,
    is ManagerFocusTarget.RightChannel,
    ManagerFocusTarget.ReadOnlyGetPro,
    null -> false
}

private data class ChannelActionTarget(
    val listId: Long,
    val sourceId: String,
    val channelKey: String,
    val channelIndex: Int = 0,
    val initialFocusKey: String = "move_up",
)

private fun rightChannelRowKey(listId: Long, channelKey: String): String = "ch_${listId}_$channelKey"

/**
 * Full-screen Android TV two-pane manager for extra favorites lists and custom groups, opened from
 * TV Live TV settings next to Hidden channels.
 *
 * Left pane: lists and custom groups (focusing selects a list; header buttons create lists/groups).
 * Right pane: selected list actions (rename, move up/down, delete with confirmation) and the
 * channels in the selected list (move up/down, remove). When Pro is absent ([isReadOnly]), shows a
 * read-only banner with a "Get Pro" button opening [ProScreen], keeps existing lists and channels
 * browsable, and hides all editing controls.
 */
@Composable
fun FavoriteListsTvScreen(
    onDismiss: () -> Unit,
    repository: FavoriteListsRepository = koinInject(),
    entitlements: Entitlements = koinInject(),
) {
    val listsOrNull by repository.channelLists.collectAsState(initial = null)
    val initialReadOnly = remember(entitlements) { !entitlements.has(ProFeature.MULTIPLE_FAVORITES) }
    val isReadOnly by repository.isReadOnly.collectAsState(initial = initialReadOnly)
    val scope = rememberCoroutineScope()

    var selectedListId by remember { mutableStateOf<Long?>(null) }
    var nameDialogMode by remember { mutableStateOf<FavoriteListNameDialogMode?>(null) }
    var nameDialogCancelFocus by remember { mutableStateOf<ManagerFocusTarget?>(null) }
    var pendingDeleteList by remember { mutableStateOf<ChannelListView?>(null) }
    var channelActionTarget by remember { mutableStateOf<ChannelActionTarget?>(null) }
    var showPro by remember { mutableStateOf(false) }
    var mutating by remember { mutableStateOf(false) }

    val lists = listsOrNull.orEmpty()
    val activeListIndex = remember(lists, selectedListId) {
        if (lists.isEmpty()) {
            -1
        } else {
            lists.indexOfFirst { it.id == selectedListId }.takeIf { it >= 0 } ?: 0
        }
    }
    val activeList = lists.getOrNull(activeListIndex)

    val leftListState = rememberLazyListState()
    val channelListState = rememberLazyListState()
    val leftRowFocusMap = remember { LinkedHashMap<Long, FocusRequester>() }
    val rightRowFocusMap = remember { LinkedHashMap<String, FocusRequester>() }
    val headerNewListFocus = remember { FocusRequester() }
    val headerNewGroupFocus = remember { FocusRequester() }
    val renameFocus = remember { FocusRequester() }
    val moveUpFocus = remember { FocusRequester() }
    val moveDownFocus = remember { FocusRequester() }
    val deleteFocus = remember { FocusRequester() }
    val emptyCreateListFocus = remember { FocusRequester() }
    val emptyCreateGroupFocus = remember { FocusRequester() }
    val getProFocus = remember { FocusRequester() }

    var currentFocus by remember { mutableStateOf<ManagerFocusTarget?>(null) }
    var lastFocusedWasEditable by remember { mutableStateOf(false) }
    var pendingFocus by remember { mutableStateOf<ManagerFocusTarget?>(null) }
    var focusTick by remember { mutableIntStateOf(0) }
    var initialFocusDone by remember { mutableStateOf(false) }
    var wasReadOnly by remember { mutableStateOf(isReadOnly) }

    val subDialogOpen = showPro || nameDialogMode != null || pendingDeleteList != null || channelActionTarget != null

    fun scheduleFocus(target: ManagerFocusTarget) {
        pendingFocus = target
        focusTick++
    }

    fun updateControlFocus(target: ManagerFocusTarget, isFocused: Boolean) {
        if (isFocused) {
            currentFocus = target
            lastFocusedWasEditable = target.isEditableControl()
        } else if (currentFocus == target) {
            currentFocus = null
        }
    }

    // Close edit actions and recover focus if Pro ends while this screen is open.
    LaunchedEffect(isReadOnly) {
        val expired = !wasReadOnly && isReadOnly
        wasReadOnly = isReadOnly
        if (isReadOnly) {
            val hadEditDialogOpen =
                channelActionTarget != null || nameDialogMode != null || pendingDeleteList != null
            channelActionTarget = null
            nameDialogMode = null
            pendingDeleteList = null
            val lostEditableFocus = currentFocus == null && lastFocusedWasEditable
            if (expired && (
                    hadEditDialogOpen ||
                        lostEditableFocus ||
                        currentFocus.isEditableControl() ||
                        pendingFocus.isEditableControl()
                    )
            ) {
                scheduleFocus(ManagerFocusTarget.ReadOnlyGetPro)
            }
        }
    }

    LaunchedEffect(listsOrNull != null) {
        val loaded = listsOrNull ?: return@LaunchedEffect
        if (initialFocusDone) return@LaunchedEffect
        initialFocusDone = true
        if (loaded.isNotEmpty()) {
            selectedListId = loaded.first().id
            scheduleFocus(ManagerFocusTarget.LeftList(loaded.first().id))
        } else if (isReadOnly) {
            scheduleFocus(ManagerFocusTarget.ReadOnlyGetPro)
        } else {
            scheduleFocus(ManagerFocusTarget.EmptyCreateList)
        }
    }

    LaunchedEffect(activeList?.id) {
        runCatching { channelListState.scrollToItem(0) }
    }

    LaunchedEffect(focusTick, listsOrNull, isReadOnly, subDialogOpen) {
        if (subDialogOpen) return@LaunchedEffect
        val target = pendingFocus ?: return@LaunchedEffect
        if (focusTick == 0) return@LaunchedEffect
        val loaded = listsOrNull ?: return@LaunchedEffect

        when (target) {
            is ManagerFocusTarget.LeftList -> {
                val idx = loaded.indexOfFirst { it.id == target.listId }
                if (idx >= 0) {
                    runCatching { leftListState.scrollToItem(idx) }
                }
            }

            is ManagerFocusTarget.RightChannel -> {
                val targetList = loaded.firstOrNull { it.id == target.listId }
                val idx = targetList?.channels?.indexOfFirst { ch ->
                    favoriteChannelKey(targetList.sourceId, ch) == target.channelKey
                } ?: -1
                if (idx >= 0) {
                    runCatching { channelListState.scrollToItem(idx) }
                }
            }

            else -> Unit
        }

        val granted = requestFocusWhenAttached(
            stopWhen = {
                subDialogOpen || pendingFocus != target || currentFocus == target
            },
            lookup = {
                when (target) {
                    is ManagerFocusTarget.LeftList -> leftRowFocusMap[target.listId]
                    ManagerFocusTarget.HeaderNewList -> headerNewListFocus
                    ManagerFocusTarget.HeaderNewGroup -> headerNewGroupFocus
                    ManagerFocusTarget.RenameButton -> renameFocus
                    ManagerFocusTarget.MoveUpButton -> moveUpFocus
                    ManagerFocusTarget.MoveDownButton -> moveDownFocus
                    ManagerFocusTarget.DeleteButton -> deleteFocus
                    is ManagerFocusTarget.RightChannel ->
                        rightRowFocusMap[rightChannelRowKey(target.listId, target.channelKey)]

                    ManagerFocusTarget.EmptyCreateList -> emptyCreateListFocus
                    ManagerFocusTarget.EmptyCreateGroup -> emptyCreateGroupFocus
                    ManagerFocusTarget.ReadOnlyGetPro -> getProFocus
                }
            },
        )
        if ((granted || currentFocus == target) && pendingFocus == target) {
            pendingFocus = null
        }
    }

    fun openCreateDialog(
        kind: FavoriteListKind,
        cancelFocus: ManagerFocusTarget,
    ) {
        if (isReadOnly) {
            showPro = true
            return
        }
        nameDialogCancelFocus = cancelFocus
        nameDialogMode = FavoriteListNameDialogMode.Create(kind)
    }

    fun moveActiveList(delta: Int) {
        val current = activeList ?: return
        if (mutating || isReadOnly) return
        val fromIndex = activeListIndex
        val toIndex = fromIndex + delta
        if (fromIndex !in lists.indices || toIndex !in lists.indices) return
        val reorderedIds = lists.map { it.id }.swapped(fromIndex, toIndex)
        val pressedButton = if (delta < 0) ManagerFocusTarget.MoveUpButton else ManagerFocusTarget.MoveDownButton
        val nextFocus = when {
            delta < 0 && toIndex == 0 ->
                if (lists.size > 1) ManagerFocusTarget.MoveDownButton else ManagerFocusTarget.RenameButton

            delta < 0 -> ManagerFocusTarget.MoveUpButton
            delta > 0 && toIndex == lists.lastIndex ->
                if (lists.size > 1) ManagerFocusTarget.MoveUpButton else ManagerFocusTarget.RenameButton

            else -> ManagerFocusTarget.MoveDownButton
        }
        mutating = true
        scope.launch {
            try {
                when (repository.reorderLists(reorderedIds)) {
                    FavoriteListResult.NeedsPro -> showPro = true
                    is FavoriteListResult.Ok -> {
                        selectedListId = current.id
                        runCatching { leftListState.scrollToItem(toIndex) }
                        if (nextFocus != pressedButton && (currentFocus == null || currentFocus == pressedButton)) {
                            scheduleFocus(nextFocus)
                        }
                    }
                }
            } finally {
                mutating = false
            }
        }
    }

    fun focusRightPaneFor(list: ChannelListView) {
        selectedListId = list.id
        if (!isReadOnly) {
            scheduleFocus(ManagerFocusTarget.RenameButton)
        } else if (list.channels.isNotEmpty()) {
            val firstKey = favoriteChannelKey(list.sourceId, list.channels.first())
            scheduleFocus(ManagerFocusTarget.RightChannel(list.id, firstKey))
        }
    }

    fun focusSelectedListInLeftPane() {
        val current = activeList ?: return
        scheduleFocus(ManagerFocusTarget.LeftList(current.id))
    }

    BackHandler(enabled = !subDialogOpen, onBack = onDismiss)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Only a key press cancels a pending focus move: when a control disappears, focus lands
                // on another one by itself.
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) pendingFocus = null
                    false
                }
                .background(LiveTvColors.Background)
                .safeDrawingPadding()
                .padding(horizontal = LiveTvDimens.SafeAreaX, vertical = LiveTvDimens.SafeAreaVertical),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = 860.dp)
                    .fillMaxWidth(),
            ) {
                LiveTvPaneHeader(
                    icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                    title = stringResource(R.string.livetv_fav_lists_title),
                    blurb = stringResource(R.string.livetv_fav_lists_blurb),
                    trailing = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // The empty state carries its own create buttons; skip the duplicate D-pad stops.
                            if (!isReadOnly && lists.isNotEmpty()) {
                                LiveTvHeroActionPill(
                                    label = stringResource(R.string.livetv_fav_lists_new_list),
                                    icon = Icons.Outlined.Add,
                                    onClick = {
                                        openCreateDialog(
                                            kind = FavoriteListKind.FAVORITES,
                                            cancelFocus = ManagerFocusTarget.HeaderNewList,
                                        )
                                    },
                                    variant = LiveTvPillVariant.Hollow,
                                    focusRequester = headerNewListFocus,
                                    heightOverride = 34.dp,
                                    horizontalPaddingOverride = 14.dp,
                                    iconSizeOverride = 16.dp,
                                    iconLabelSpacingOverride = 6.dp,
                                    labelStyle = LiveTvType.tabLabel(),
                                    modifier = Modifier.onFocusChanged { state ->
                                        updateControlFocus(ManagerFocusTarget.HeaderNewList, state.isFocused)
                                    },
                                )
                                LiveTvHeroActionPill(
                                    label = stringResource(R.string.livetv_fav_lists_new_group),
                                    icon = Icons.Outlined.Add,
                                    onClick = {
                                        openCreateDialog(
                                            kind = FavoriteListKind.GROUP,
                                            cancelFocus = ManagerFocusTarget.HeaderNewGroup,
                                        )
                                    },
                                    variant = LiveTvPillVariant.Hollow,
                                    focusRequester = headerNewGroupFocus,
                                    heightOverride = 34.dp,
                                    horizontalPaddingOverride = 14.dp,
                                    iconSizeOverride = 16.dp,
                                    iconLabelSpacingOverride = 6.dp,
                                    labelStyle = LiveTvType.tabLabel(),
                                    modifier = Modifier.onFocusChanged { state ->
                                        updateControlFocus(ManagerFocusTarget.HeaderNewGroup, state.isFocused)
                                    },
                                )
                            }
                            LiveTvHeroActionPill(
                                label = stringResource(R.string.livetv_fav_lists_close),
                                onClick = onDismiss,
                                variant = LiveTvPillVariant.Hollow,
                                heightOverride = 34.dp,
                                horizontalPaddingOverride = 16.dp,
                                labelStyle = LiveTvType.tabLabel(),
                                modifier = Modifier.onFocusChanged { state ->
                                    if (state.isFocused) {
                                        currentFocus = null
                                        lastFocusedWasEditable = false
                                    }
                                },
                            )
                        }
                    },
                )

                if (isReadOnly) {
                    FavoriteListsReadOnlyBanner(
                        getProFocus = getProFocus,
                        onGetPro = { showPro = true },
                        onFocusChanged = { focused ->
                            updateControlFocus(ManagerFocusTarget.ReadOnlyGetPro, focused)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp),
                    )
                }

                when {
                    listsOrNull == null -> {
                        LiveTvLoadingView(modifier = Modifier.weight(1f).fillMaxWidth())
                    }

                    lists.isEmpty() -> {
                        FavoriteListsEmptyState(
                            isReadOnly = isReadOnly,
                            createListFocus = emptyCreateListFocus,
                            createGroupFocus = emptyCreateGroupFocus,
                            onCreateList = {
                                openCreateDialog(
                                    kind = FavoriteListKind.FAVORITES,
                                    cancelFocus = ManagerFocusTarget.EmptyCreateList,
                                )
                            },
                            onCreateGroup = {
                                openCreateDialog(
                                    kind = FavoriteListKind.GROUP,
                                    cancelFocus = ManagerFocusTarget.EmptyCreateGroup,
                                )
                            },
                            onCreateListFocusChanged = { focused ->
                                updateControlFocus(ManagerFocusTarget.EmptyCreateList, focused)
                            },
                            onCreateGroupFocusChanged = { focused ->
                                updateControlFocus(ManagerFocusTarget.EmptyCreateGroup, focused)
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }

                    else -> {
                        val currentList = activeList ?: lists.first()
                        val kindFavorites = stringResource(R.string.livetv_fav_lists_kind_favorites)
                        val kindGroup = stringResource(R.string.livetv_fav_lists_kind_group)

                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            // Left pane: extra favorites lists and custom groups
                            Column(
                                modifier = Modifier
                                    .width(290.dp)
                                    .fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.livetv_fav_lists_lists_header)
                                        .liveTvDisplayUppercase(),
                                    style = LiveTvType.groupHeader(),
                                    color = LiveTvColors.SecondaryText,
                                    modifier = Modifier.padding(start = 12.dp, top = 2.dp),
                                )
                                LazyColumn(
                                    state = leftListState,
                                    verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                                    contentPadding = PaddingValues(bottom = 12.dp),
                                    modifier = Modifier.fillMaxSize(),
                                ) {
                                    items(
                                        items = lists,
                                        key = { it.id },
                                    ) { list ->
                                        val requester = remember(list.id) { FocusRequester() }
                                        DisposableEffect(leftRowFocusMap, list.id) {
                                            leftRowFocusMap[list.id] = requester
                                            onDispose { leftRowFocusMap.remove(list.id) }
                                        }
                                        val kindLabel = when (list.kind) {
                                            FavoriteListKind.FAVORITES -> kindFavorites
                                            FavoriteListKind.GROUP -> kindGroup
                                        }
                                        val countLabel = pluralStringResource(
                                            R.plurals.livetv_fav_lists_channel_count,
                                            list.channels.size,
                                            list.channels.size,
                                        )
                                        val detail = stringResource(
                                            R.string.livetv_fav_lists_detail_format,
                                            kindLabel,
                                            countLabel,
                                        )
                                        val listFocusTarget = ManagerFocusTarget.LeftList(list.id)

                                        FavoriteListNavRow(
                                            title = list.name,
                                            detail = detail,
                                            kind = list.kind,
                                            selected = list.id == currentList.id,
                                            onClick = { focusRightPaneFor(list) },
                                            modifier = Modifier
                                                .focusRequester(requester)
                                                .onFocusChanged { state ->
                                                    if (state.isFocused) {
                                                        selectedListId = list.id
                                                    }
                                                    updateControlFocus(listFocusTarget, state.isFocused)
                                                }
                                                .onPreviewKeyEvent { event ->
                                                    if (event.type == KeyEventType.KeyDown &&
                                                        event.key == Key.DirectionRight
                                                    ) {
                                                        focusRightPaneFor(list)
                                                        true
                                                    } else {
                                                        false
                                                    }
                                                },
                                        )
                                    }
                                }
                            }

                            // Right pane: selected list actions + channels
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val currentKindLabel = when (currentList.kind) {
                                    FavoriteListKind.FAVORITES -> kindFavorites
                                    FavoriteListKind.GROUP -> kindGroup
                                }
                                val currentCountLabel = pluralStringResource(
                                    R.plurals.livetv_fav_lists_channel_count,
                                    currentList.channels.size,
                                    currentList.channels.size,
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = currentList.name.liveTvDisplayUppercase(),
                                        style = LiveTvType.groupHeader(),
                                        color = LiveTvColors.SecondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.livetv_fav_lists_detail_format,
                                            currentKindLabel,
                                            currentCountLabel,
                                        ),
                                        style = LiveTvType.rowDetail(),
                                        color = LiveTvColors.Graphite,
                                        maxLines = 1,
                                    )
                                }

                                if (!isReadOnly) {
                                    val canMoveUp = activeListIndex > 0
                                    val canMoveDown = activeListIndex in 0 until lists.lastIndex

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        FavoriteListActionPill(
                                            label = stringResource(R.string.livetv_fav_lists_action_rename),
                                            icon = Icons.Outlined.Edit,
                                            busy = mutating,
                                            onClick = {
                                                if (mutating) return@FavoriteListActionPill
                                                nameDialogCancelFocus = ManagerFocusTarget.RenameButton
                                                nameDialogMode = FavoriteListNameDialogMode.Rename(
                                                    listId = currentList.id,
                                                    currentName = currentList.name,
                                                    kind = currentList.kind,
                                                )
                                            },
                                            modifier = Modifier
                                                .focusRequester(renameFocus)
                                                .onFocusChanged { state ->
                                                    updateControlFocus(ManagerFocusTarget.RenameButton, state.isFocused)
                                                }
                                                .onPreviewKeyEvent { event ->
                                                    if (event.type == KeyEventType.KeyDown &&
                                                        event.key == Key.DirectionLeft
                                                    ) {
                                                        focusSelectedListInLeftPane()
                                                        true
                                                    } else {
                                                        false
                                                    }
                                                },
                                        )
                                        FavoriteListActionPill(
                                            label = stringResource(R.string.livetv_fav_lists_action_move_up),
                                            icon = Icons.Outlined.ArrowUpward,
                                            enabled = canMoveUp,
                                            busy = mutating,
                                            onClick = { moveActiveList(delta = -1) },
                                            modifier = Modifier
                                                .focusRequester(moveUpFocus)
                                                .onFocusChanged { state ->
                                                    updateControlFocus(ManagerFocusTarget.MoveUpButton, state.isFocused)
                                                },
                                        )
                                        FavoriteListActionPill(
                                            label = stringResource(R.string.livetv_fav_lists_action_move_down),
                                            icon = Icons.Outlined.ArrowDownward,
                                            enabled = canMoveDown,
                                            busy = mutating,
                                            onClick = { moveActiveList(delta = 1) },
                                            modifier = Modifier
                                                .focusRequester(moveDownFocus)
                                                .onFocusChanged { state ->
                                                    updateControlFocus(ManagerFocusTarget.MoveDownButton, state.isFocused)
                                                },
                                        )
                                        FavoriteListActionPill(
                                            label = stringResource(R.string.livetv_fav_lists_action_delete),
                                            icon = Icons.Outlined.Delete,
                                            destructive = true,
                                            busy = mutating,
                                            onClick = {
                                                if (!mutating) pendingDeleteList = currentList
                                            },
                                            modifier = Modifier
                                                .focusRequester(deleteFocus)
                                                .onFocusChanged { state ->
                                                    updateControlFocus(ManagerFocusTarget.DeleteButton, state.isFocused)
                                                },
                                        )
                                    }
                                }

                                if (currentList.channels.isEmpty()) {
                                    LiveTvSettingsFooterText(
                                        text = stringResource(
                                            if (isReadOnly) {
                                                R.string.livetv_fav_lists_empty_channels_readonly
                                            } else {
                                                R.string.livetv_fav_lists_empty_channels
                                            },
                                        ),
                                        maxWidth = 620.dp,
                                        modifier = Modifier.padding(top = 8.dp),
                                    )
                                } else {
                                    LazyColumn(
                                        state = channelListState,
                                        verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                                        contentPadding = PaddingValues(bottom = 12.dp),
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        itemsIndexed(
                                            items = currentList.channels,
                                            key = { _, channel ->
                                                rightChannelRowKey(
                                                    currentList.id,
                                                    favoriteChannelKey(currentList.sourceId, channel),
                                                )
                                            },
                                        ) { index, channel ->
                                            val chKey = favoriteChannelKey(currentList.sourceId, channel)
                                            val rowKey = rightChannelRowKey(currentList.id, chKey)
                                            val rowFocusTarget = ManagerFocusTarget.RightChannel(
                                                listId = currentList.id,
                                                channelKey = chKey,
                                            )
                                            val requester = remember(rowKey) { FocusRequester() }
                                            DisposableEffect(rightRowFocusMap, rowKey) {
                                                rightRowFocusMap[rowKey] = requester
                                                onDispose { rightRowFocusMap.remove(rowKey) }
                                            }

                                            FavoriteListChannelRow(
                                                position = index + 1,
                                                channel = channel,
                                                editable = !isReadOnly,
                                                onClick = {
                                                    if (!isReadOnly && !mutating) {
                                                        channelActionTarget = ChannelActionTarget(
                                                            listId = currentList.id,
                                                            sourceId = currentList.sourceId,
                                                            channelKey = chKey,
                                                            channelIndex = index,
                                                            initialFocusKey = when {
                                                                index > 0 -> "move_up"
                                                                currentList.channels.size > 1 -> "move_down"
                                                                else -> "remove"
                                                            },
                                                        )
                                                    }
                                                },
                                                modifier = Modifier
                                                    .focusRequester(requester)
                                                    .onFocusChanged { state ->
                                                        updateControlFocus(rowFocusTarget, state.isFocused)
                                                    }
                                                    .onPreviewKeyEvent { event ->
                                                        if (event.type == KeyEventType.KeyDown &&
                                                            event.key == Key.DirectionLeft
                                                        ) {
                                                            focusSelectedListInLeftPane()
                                                            true
                                                        } else {
                                                            false
                                                        }
                                                    },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    nameDialogMode?.let { mode ->
        val cancelFocus = nameDialogCancelFocus
        FavoriteListNameTvDialog(
            mode = mode,
            onConfirm = { trimmedName ->
                pendingFocus = null
                nameDialogMode = null
                if (mutating) {
                    cancelFocus?.let(::scheduleFocus)
                    return@FavoriteListNameTvDialog
                }
                mutating = true
                scope.launch {
                    var needsCancelFocus = true
                    try {
                        when (mode) {
                            is FavoriteListNameDialogMode.Create -> {
                                when (val created = repository.createList(name = trimmedName, kind = mode.kind)) {
                                    FavoriteListResult.NeedsPro -> {
                                        needsCancelFocus = false
                                        showPro = true
                                    }

                                    is FavoriteListResult.Ok -> {
                                        needsCancelFocus = false
                                        selectedListId = created.value
                                        scheduleFocus(ManagerFocusTarget.LeftList(created.value))
                                    }
                                }
                            }

                            is FavoriteListNameDialogMode.Rename -> {
                                when (repository.renameList(listId = mode.listId, name = trimmedName)) {
                                    FavoriteListResult.NeedsPro -> {
                                        needsCancelFocus = false
                                        showPro = true
                                    }

                                    is FavoriteListResult.Ok -> {
                                        needsCancelFocus = false
                                        scheduleFocus(ManagerFocusTarget.RenameButton)
                                    }
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        needsCancelFocus = false
                        throw e
                    } finally {
                        mutating = false
                        if (needsCancelFocus) {
                            cancelFocus?.let(::scheduleFocus)
                        }
                    }
                }
            },
            onDismiss = {
                nameDialogMode = null
                cancelFocus?.let(::scheduleFocus)
            },
        )
    }

    pendingDeleteList?.let { target ->
        LiveTvDialog(
            title = stringResource(R.string.livetv_fav_lists_delete_title, target.name),
            message = stringResource(R.string.livetv_fav_lists_delete_body),
            onDismissRequest = {
                pendingDeleteList = null
                scheduleFocus(ManagerFocusTarget.DeleteButton)
            },
            actions = listOf(
                LiveTvDialogAction(
                    label = stringResource(R.string.livetv_fav_lists_action_cancel),
                    onClick = {
                        pendingDeleteList = null
                        scheduleFocus(ManagerFocusTarget.DeleteButton)
                    },
                    style = LiveTvDialogActionStyle.Default,
                ),
                LiveTvDialogAction(
                    label = stringResource(R.string.livetv_fav_lists_delete_confirm),
                    onClick = {
                        val deletedIndex = lists.indexOfFirst { it.id == target.id }
                        val neighborId = lists.getOrNull(deletedIndex + 1)?.id
                            ?: lists.getOrNull(deletedIndex - 1)?.id
                        pendingFocus = null
                        pendingDeleteList = null
                        if (mutating) {
                            scheduleFocus(ManagerFocusTarget.DeleteButton)
                            return@LiveTvDialogAction
                        }
                        mutating = true
                        scope.launch {
                            var needsDeleteFocus = true
                            try {
                                when (repository.deleteList(target.id)) {
                                    FavoriteListResult.NeedsPro -> {
                                        needsDeleteFocus = false
                                        showPro = true
                                    }

                                    is FavoriteListResult.Ok -> {
                                        needsDeleteFocus = false
                                        selectedListId = neighborId
                                        if (neighborId != null) {
                                            scheduleFocus(ManagerFocusTarget.LeftList(neighborId))
                                        } else {
                                            scheduleFocus(ManagerFocusTarget.EmptyCreateList)
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                needsDeleteFocus = false
                                throw e
                            } finally {
                                mutating = false
                                if (needsDeleteFocus) {
                                    scheduleFocus(ManagerFocusTarget.DeleteButton)
                                }
                            }
                        }
                    },
                    style = LiveTvDialogActionStyle.Destructive,
                ),
            ),
        )
    }

    channelActionTarget?.let { target ->
        val targetList = lists.firstOrNull { it.id == target.listId }
        val channels = targetList?.channels.orEmpty()
        val channelIndex = channels.indexOfFirst { ch ->
            favoriteChannelKey(target.sourceId, ch) == target.channelKey
        }
        val channel = channels.getOrNull(channelIndex)
        if (targetList == null || channel == null) {
            LaunchedEffect(target) {
                if (channelActionTarget != target) return@LaunchedEffect
                val fallback = when {
                    targetList != null && channels.isNotEmpty() -> {
                        val fallbackChannel = channels.getOrNull(target.channelIndex) ?: channels.last()
                        ManagerFocusTarget.RightChannel(
                            targetList.id,
                            favoriteChannelKey(targetList.sourceId, fallbackChannel),
                        )
                    }

                    targetList != null && !isReadOnly -> ManagerFocusTarget.RenameButton
                    targetList != null -> ManagerFocusTarget.LeftList(targetList.id)
                    activeList != null -> ManagerFocusTarget.LeftList(activeList.id)
                    isReadOnly -> ManagerFocusTarget.ReadOnlyGetPro
                    else -> ManagerFocusTarget.EmptyCreateList
                }
                channelActionTarget = null
                scheduleFocus(fallback)
            }
        } else {
            val canMoveUp = channelIndex > 0
            val canMoveDown = channelIndex in 0 until channels.lastIndex

            fun reorderChannel(delta: Int) {
                val toIndex = channelIndex + delta
                if (mutating || toIndex !in channels.indices) return
                val reorderedKeys = channels
                    .map { favoriteChannelKey(target.sourceId, it) }
                    .swapped(channelIndex, toIndex)
                val nextKey = when {
                    delta < 0 && toIndex > 0 -> "move_up"
                    delta < 0 && channels.size > 1 -> "move_down"
                    delta > 0 && toIndex < channels.lastIndex -> "move_down"
                    delta > 0 && channels.size > 1 -> "move_up"
                    else -> "remove"
                }
                mutating = true
                scope.launch {
                    try {
                        when (
                            repository.reorderChannels(
                                listId = target.listId,
                                sourceId = target.sourceId,
                                orderedChannelKeys = reorderedKeys,
                            )
                        ) {
                            FavoriteListResult.NeedsPro -> {
                                channelActionTarget = null
                                showPro = true
                            }

                            is FavoriteListResult.Ok -> {
                                channelActionTarget = target.copy(
                                    channelIndex = toIndex,
                                    initialFocusKey = nextKey,
                                )
                            }
                        }
                    } finally {
                        mutating = false
                    }
                }
            }

            LiveTvOptionDialog(
                title = channel.name,
                eyebrow = channel.displayNumber.takeIf { it.isNotEmpty() },
                initialFocusKey = target.initialFocusKey,
                onDismiss = {
                    channelActionTarget = null
                    scheduleFocus(ManagerFocusTarget.RightChannel(target.listId, target.channelKey))
                },
                options = listOf(
                    LiveTvDialogOption(
                        key = "move_up",
                        title = stringResource(R.string.livetv_fav_lists_action_move_up),
                        icon = Icons.Outlined.ArrowUpward,
                        enabled = canMoveUp,
                        onClick = { reorderChannel(delta = -1) },
                    ),
                    LiveTvDialogOption(
                        key = "move_down",
                        title = stringResource(R.string.livetv_fav_lists_action_move_down),
                        icon = Icons.Outlined.ArrowDownward,
                        enabled = canMoveDown,
                        onClick = { reorderChannel(delta = 1) },
                    ),
                    LiveTvDialogOption(
                        key = "remove",
                        title = stringResource(R.string.livetv_fav_lists_action_remove),
                        icon = Icons.Outlined.RemoveCircleOutline,
                        onClick = {
                            val neighborKey = channels.getOrNull(channelIndex + 1)
                                ?.let { favoriteChannelKey(target.sourceId, it) }
                                ?: channels.getOrNull(channelIndex - 1)
                                    ?.let { favoriteChannelKey(target.sourceId, it) }
                            channelActionTarget = null
                            if (mutating) return@LiveTvDialogOption
                            mutating = true
                            scope.launch {
                                try {
                                    when (
                                        repository.removeChannel(
                                            listId = target.listId,
                                            sourceId = target.sourceId,
                                            channelKey = target.channelKey,
                                        )
                                    ) {
                                        FavoriteListResult.NeedsPro -> showPro = true
                                        is FavoriteListResult.Ok -> {
                                            if (neighborKey != null) {
                                                scheduleFocus(
                                                    ManagerFocusTarget.RightChannel(target.listId, neighborKey),
                                                )
                                            } else {
                                                scheduleFocus(ManagerFocusTarget.RenameButton)
                                            }
                                        }
                                    }
                                } finally {
                                    mutating = false
                                }
                            }
                        },
                    ),
                    LiveTvDialogOption(
                        key = "close",
                        title = stringResource(R.string.livetv_fav_lists_close),
                        icon = Icons.Outlined.Close,
                        onClick = {
                            channelActionTarget = null
                            scheduleFocus(ManagerFocusTarget.RightChannel(target.listId, target.channelKey))
                        },
                    ),
                ),
            )
        }
    }

    if (showPro) {
        ProScreen(
            onDismiss = {
                showPro = false
                val target = when {
                    isReadOnly -> ManagerFocusTarget.ReadOnlyGetPro
                    activeList != null -> ManagerFocusTarget.LeftList(activeList.id)
                    else -> ManagerFocusTarget.EmptyCreateList
                }
                scheduleFocus(target)
            },
        )
    }
}

@Composable
private fun FavoriteListsReadOnlyBanner(
    getProFocus: FocusRequester,
    onGetPro: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(LiveTvShapes.NestedGroupShape)
            .background(LiveTvColors.SelectedRest)
            .border(1.dp, LiveTvColors.WarningAmber.copy(alpha = 0.45f), LiveTvShapes.NestedGroupShape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Lock,
            contentDescription = null,
            tint = LiveTvColors.WarningAmber,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(R.string.livetv_fav_lists_readonly_banner),
            style = LiveTvType.dialogBody(),
            color = LiveTvColors.Paper,
            modifier = Modifier.weight(1f),
        )
        LiveTvHeroActionPill(
            label = stringResource(R.string.livetv_fav_lists_get_pro),
            onClick = onGetPro,
            variant = LiveTvPillVariant.Filled,
            focusRequester = getProFocus,
            heightOverride = 34.dp,
            horizontalPaddingOverride = 16.dp,
            labelStyle = LiveTvType.tabLabel(),
            modifier = Modifier.onFocusChanged { onFocusChanged(it.isFocused) },
        )
    }
}

@Composable
private fun FavoriteListNavRow(
    title: String,
    detail: String,
    kind: FavoriteListKind,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White
    val detailColor = if (isFocused) LiveTvColors.DarkInk.copy(alpha = 0.72f) else LiveTvColors.SecondaryText
    val icon = when (kind) {
        FavoriteListKind.FAVORITES -> Icons.Outlined.StarBorder
        FavoriteListKind.GROUP -> Icons.Outlined.Folder
    }

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(
            containerColor = if (selected) LiveTvColors.SelectedRest else LiveTvColors.RowRest,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                BorderStroke(1.dp, if (selected) LiveTvColors.SelectedBorder else LiveTvColors.RowBorder),
                shape = LiveTvShapes.RowShape,
            ),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .fillMaxWidth()
            .semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier.size(16.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = LiveTvType.settingsRow(),
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detail,
                    style = LiveTvType.rowDetail(),
                    color = detailColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FavoriteListActionPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    destructive: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val restBg = if (destructive) LiveTvColors.StopRest else LiveTvColors.RowRest
    val restFg = if (destructive) LiveTvColors.StopText else LiveTvColors.Paper
    val focusedBg = if (destructive) LiveTvColors.Stop else LiveTvColors.Paper
    val focusedFg = if (destructive) Color.White else LiveTvColors.DarkInk
    val fg = when {
        isFocused -> focusedFg
        !enabled -> restFg.copy(alpha = 0.42f)
        else -> restFg
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.PillShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = restBg,
            contentColor = restFg,
            focusedContainerColor = focusedBg,
            focusedContentColor = focusedFg,
            pressedContainerColor = focusedBg,
            pressedContentColor = focusedFg,
            disabledContainerColor = restBg.copy(alpha = 0.45f),
            disabledContentColor = restFg.copy(alpha = 0.42f),
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                BorderStroke(
                    1.dp,
                    if (destructive) LiveTvColors.Stop.copy(alpha = 0.35f) else LiveTvColors.RowBorder,
                ),
                shape = LiveTvShapes.PillShape,
            ),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        modifier = modifier.alpha(if (busy && enabled) 0.55f else 1f),
    ) {
        Row(
            modifier = Modifier
                .height(34.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = LiveTvType.tabLabel(),
                color = fg,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun FavoriteListChannelRow(
    position: Int,
    channel: LiveChannelEntity,
    editable: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White
    val secondary = if (isFocused) LiveTvColors.DarkInk.copy(alpha = 0.70f) else LiveTvColors.SecondaryText
    val label = channel.displayNumber
        .takeIf { it.isNotEmpty() }
        ?.let { number -> "$number  ${channel.name}" }
        ?: channel.name

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = LiveTvShapes.RowShape),
        colors = liveTvInvertedRowColors(),
        border = liveTvInvertedRowBorder(),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvDimens.RowHeight),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = position.toString(),
                style = LiveTvType.time(),
                color = secondary,
                modifier = Modifier.widthIn(min = 24.dp),
            )
            Text(
                text = label,
                style = LiveTvType.settingsRow(),
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (editable) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = null,
                    tint = secondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun FavoriteListsEmptyState(
    isReadOnly: Boolean,
    createListFocus: FocusRequester,
    createGroupFocus: FocusRequester,
    onCreateList: () -> Unit,
    onCreateGroup: () -> Unit,
    onCreateListFocusChanged: (Boolean) -> Unit,
    onCreateGroupFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.widthIn(max = 460.dp),
        ) {
            Text(
                text = stringResource(
                    if (isReadOnly) {
                        R.string.livetv_fav_lists_empty_readonly
                    } else {
                        R.string.livetv_fav_lists_empty
                    },
                ),
                style = LiveTvType.dialogBody(),
                color = LiveTvColors.SecondaryText,
                textAlign = TextAlign.Center,
            )
            if (!isReadOnly) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiveTvHeroActionPill(
                        label = stringResource(R.string.livetv_fav_lists_new_list),
                        icon = Icons.Outlined.Add,
                        onClick = onCreateList,
                        variant = LiveTvPillVariant.Filled,
                        focusRequester = createListFocus,
                        modifier = Modifier.onFocusChanged { onCreateListFocusChanged(it.isFocused) },
                    )
                    LiveTvHeroActionPill(
                        label = stringResource(R.string.livetv_fav_lists_new_group),
                        icon = Icons.Outlined.Add,
                        onClick = onCreateGroup,
                        variant = LiveTvPillVariant.Hollow,
                        focusRequester = createGroupFocus,
                        modifier = Modifier.onFocusChanged { onCreateGroupFocusChanged(it.isFocused) },
                    )
                }
            }
        }
    }
}

private fun <T> List<T>.swapped(first: Int, second: Int): List<T> {
    if (first !in indices || second !in indices || first == second) return this
    val copy = toMutableList()
    val tmp = copy[first]
    copy[first] = copy[second]
    copy[second] = tmp
    return copy
}
