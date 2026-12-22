// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.guide

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.grainwave.livetv.guide.EditGroupsState
import app.grainwave.livetv.guide.EditableGroup
import app.grainwave.livetv.guide.RepositoryGroupOverrideWriter
import app.grainwave.livetv.guide.editableGroups
import app.grainwave.livetv.guide.groupOverrideScope
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.favorites.FavoriteListNameDialog
import app.grainwave.livetv.phone.groupChannelCount
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvDropdownMenu
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvLoadingState
import app.grainwave.livetv.phone.ui.LiveTvMenuItem
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneConfirmDialog
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.GroupOverrideRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private val GROUP_ROW_MIN_HEIGHT = 56.dp
private val GROUP_ROW_GAP = 4.dp

/** How close to the list's edge a dragged row starts scrolling it, and the speed per second at the edge. */
private val DRAG_SCROLL_EDGE = 72.dp
private val DRAG_SCROLL_SPEED = 900.dp

/**
 * Moves, renames and resets the active source's channel groups on this device, opened from the All
 * groups sheet.
 *
 * [groups] is the guide's group list, so a stored change comes back through it. Press and drag a row's
 * handle to move the group; near the top or bottom the list scrolls along. Letting go saves the order.
 * Each row's menu also moves it by one, renames it and resets its name. Back cancels a drag before it
 * leaves through [onBack]. Saves run in [commitScope], so leaving right after a change keeps it.
 */
@Composable
internal fun EditGroupsPhoneScreen(
    groups: List<ChannelGroupView>,
    isLoading: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    commitScope: CoroutineScope? = null,
    repository: GroupOverrideRepository = koinInject(),
) {
    val scopeKey = remember(groups) { groupOverrideScope(groups) }
    // Without a scope there is nowhere to store a change, so there is nothing to edit.
    val editable = remember(groups) { if (scopeKey == null) emptyList() else editableGroups(groups) }
    val state = remember(scopeKey) {
        EditGroupsState(editable, RepositoryGroupOverrideWriter(repository, scopeKey.orEmpty()))
    }
    LaunchedEffect(state, editable) { state.submitGroups(editable) }
    val model by state.model.collectAsState()
    val overrides by remember(repository, scopeKey) {
        scopeKey?.let(repository::observeOverrides) ?: flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    val renamedIds = remember(overrides) {
        overrides.filter { !it.displayName.isNullOrBlank() }.mapTo(HashSet()) { it.groupId }
    }

    val localScope = rememberCoroutineScope()
    val saveScope = commitScope ?: localScope
    val listState = rememberLazyListState()
    var renamingId by rememberSaveable { mutableStateOf<Int?>(null) }
    var confirmResetAll by rememberSaveable { mutableStateOf(false) }

    // The dragged row's center follows the finger in list coordinates. Rows can differ in height, so
    // the row trades places when that center passes a neighbour's, not after a fixed distance.
    var draggingId by remember(state) { mutableStateOf<Int?>(null) }
    var dragCenter by remember(state) { mutableFloatStateOf(0f) }
    var dragStartCenter by remember(state) { mutableFloatStateOf(0f) }

    fun shownDragCenter(): Float = dragCenter.coerceIn(0f, listState.layoutInfo.contentEnd.toFloat())

    fun moveSelected(delta: Int) {
        // Without this the list follows its first visible row when that row is the one moving.
        listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        state.moveSelected(delta)
    }

    fun moveDraggedRow() {
        // Null once a refresh dropped the group; its row is about to go too.
        val selectedId = state.model.value.selectedId ?: return
        val center = shownDragCenter()
        fun passed(delta: Int): Boolean {
            val shown = state.model.value.groups
            val neighbour = shown.getOrNull(shown.indexOfFirst { it.groupId == selectedId } + delta) ?: return false
            val row = listState.layoutInfo.row(neighbour.groupId) ?: return false
            return if (delta > 0) center > row.center else center < row.center
        }
        if (passed(1)) {
            while (passed(1)) moveSelected(1)
        } else {
            while (passed(-1)) moveSelected(-1)
        }
    }

    fun startDrag(groupId: Int) {
        // A second finger cannot take over a drag, and a move that is still being stored finishes first.
        if (draggingId != null || state.model.value.selectedId != null) return
        val row = listState.layoutInfo.row(groupId) ?: return
        state.pickUp(groupId)
        if (state.model.value.selectedId != groupId) return
        dragCenter = row.center
        dragStartCenter = row.center
        draggingId = groupId
    }

    fun dragBy(groupId: Int, deltaPx: Float) {
        if (draggingId != groupId) return
        dragCenter += deltaPx
        moveDraggedRow()
    }

    fun endDrag(groupId: Int) {
        if (draggingId != groupId) return
        draggingId = null
        saveScope.launch { state.drop() }
    }

    fun cancelDrag(groupId: Int) {
        if (draggingId != groupId) return
        draggingId = null
        state.cancel()
    }

    /** Moves a group one place and saves, for the row menu and TalkBack. */
    fun step(groupId: Int, delta: Int) {
        localScope.launch {
            // First show the place it moves to: a row that leaves the screen would lose TalkBack's focus.
            val layout = listState.layoutInfo
            layout.row(groupId)?.let { row ->
                val target = layout.visibleItemsInfo.firstOrNull { it.index == row.index + delta }
                val hidden = if (delta > 0) {
                    ((target?.end ?: (row.end + row.size)) - layout.contentEnd).coerceAtLeast(0)
                } else {
                    (target?.offset ?: (row.offset - row.size)).coerceAtMost(0)
                }
                if (hidden != 0) listState.scrollBy(hidden.toFloat())
            }
            if (draggingId != null || state.model.value.selectedId != null) return@launch
            state.pickUp(groupId)
            moveSelected(delta)
            saveScope.launch { state.drop() }
        }
    }

    val scrollEdgePx = with(LocalDensity.current) { DRAG_SCROLL_EDGE.toPx() }
    val scrollSpeedPx = with(LocalDensity.current) { DRAG_SCROLL_SPEED.toPx() }
    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        var lastFrame = withFrameNanos { it }
        while (true) {
            val frame = withFrameNanos { it }
            val center = shownDragCenter()
            val end = listState.layoutInfo.contentEnd.toFloat()
            val edge = scrollEdgePx.coerceAtMost(end / 4f)
            // Only toward where the row was dragged, so picking up a row near an edge does not scroll.
            val speed = when {
                edge <= 0f -> 0f
                center < edge && dragCenter < dragStartCenter -> (center - edge) / edge
                center > end - edge && dragCenter > dragStartCenter -> (center - (end - edge)) / edge
                else -> 0f
            }
            if (speed != 0f) {
                listState.scrollBy(speed * scrollSpeedPx * (frame - lastFrame) / 1_000_000_000f)
                moveDraggedRow()
            }
            lastFrame = frame
        }
    }

    BackHandler(enabled = draggingId != null) { draggingId?.let(::cancelDrag) }

    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvPhoneColors.SettingsBackground),
        topBar = {
            LiveTvTopBar(
                title = stringResource(R.string.livetv_edit_groups_title),
                onBackClick = { draggingId?.let(::cancelDrag) ?: onBack() },
                backDescription = stringResource(R.string.livetv_phone_back),
                containerColor = LiveTvPhoneColors.SettingsBackground,
                centerTitle = true,
            )
        },
        containerColor = LiveTvPhoneColors.SettingsBackground,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            when {
                model.groups.isEmpty() && isLoading -> LiveTvLoadingState()
                model.groups.isEmpty() -> LiveTvEmptyState(title = stringResource(R.string.livetv_edit_groups_empty))
                else -> Column(
                    modifier = Modifier
                        .widthIn(max = LiveTvPhoneDimens.FormMaxWidth)
                        .fillMaxSize()
                        .padding(horizontal = LiveTvPhoneDimens.PageGutter),
                ) {
                    if (model.saveFailed) {
                        LiveTvErrorText(
                            text = stringResource(R.string.livetv_edit_groups_save_failed),
                            modifier = Modifier
                                .padding(horizontal = 4.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomPadding),
                        verticalArrangement = Arrangement.spacedBy(GROUP_ROW_GAP),
                        userScrollEnabled = draggingId == null,
                    ) {
                        item(key = "header") {
                            Column(modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
                                Text(
                                    text = stringResource(R.string.livetv_edit_groups_hint),
                                    style = LiveTvPhoneText.RowDescription,
                                    color = LiveTvPhoneColors.SecondaryText,
                                )
                                LiveTvControlPill(
                                    label = stringResource(R.string.livetv_edit_groups_reset_all),
                                    icon = Icons.Outlined.RestartAlt,
                                    enabled = overrides.isNotEmpty() && draggingId == null,
                                    onClick = { confirmResetAll = true },
                                )
                            }
                        }
                        itemsIndexed(model.groups, key = { _, group -> group.groupId }) { index, group ->
                            val dragging = draggingId == group.groupId
                            EditGroupPhoneRow(
                                group = group,
                                position = index + 1,
                                total = model.groups.size,
                                renamed = group.groupId in renamedIds,
                                dragging = dragging,
                                menuEnabled = draggingId == null,
                                onDragStart = { startDrag(group.groupId) },
                                onDrag = { deltaPx -> dragBy(group.groupId, deltaPx) },
                                onDragEnd = { endDrag(group.groupId) },
                                onDragCancel = { cancelDrag(group.groupId) },
                                onMove = { delta -> step(group.groupId, delta) },
                                onRename = { renamingId = group.groupId },
                                onResetName = { saveScope.launch { state.resetName(group.groupId) } },
                                modifier = if (dragging) {
                                    Modifier
                                        .zIndex(1f)
                                        .graphicsLayer {
                                            val row = listState.layoutInfo.row(group.groupId)
                                            translationY = if (row == null) 0f else shownDragCenter() - row.center
                                        }
                                } else {
                                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    model.groups.firstOrNull { it.groupId == renamingId }?.let { group ->
        FavoriteListNameDialog(
            title = stringResource(R.string.livetv_edit_groups_rename_description, group.name),
            initialName = group.name,
            confirmLabel = stringResource(R.string.livetv_fav_lists_save_confirm),
            enabled = true,
            blankHelpText = stringResource(R.string.livetv_edit_groups_name_help),
            onConfirm = { name ->
                renamingId = null
                saveScope.launch { state.rename(group.groupId, name) }
            },
            onDismiss = { renamingId = null },
        )
    }

    if (confirmResetAll) {
        LiveTvPhoneConfirmDialog(
            title = stringResource(R.string.livetv_edit_groups_reset_all_title),
            body = stringResource(R.string.livetv_edit_groups_reset_all_body),
            confirmLabel = stringResource(R.string.livetv_edit_groups_reset_all),
            dismissLabel = stringResource(R.string.livetv_fav_lists_cancel),
            onConfirm = {
                confirmResetAll = false
                saveScope.launch { state.resetAll() }
            },
            onDismiss = { confirmResetAll = false },
        )
    }
}

/** The end of the area rows can rest in: the list's bottom padding lies under the app's navigation. */
private val LazyListLayoutInfo.contentEnd: Int get() = (viewportEndOffset - afterContentPadding).coerceAtLeast(0)

private fun LazyListLayoutInfo.row(groupId: Int): LazyListItemInfo? =
    visibleItemsInfo.firstOrNull { it.key == groupId }

private val LazyListItemInfo.end: Int get() = offset + size

private val LazyListItemInfo.center: Float get() = offset + size / 2f

/** One group: drag handle, name with its channel count, and the options menu. */
@Composable
private fun EditGroupPhoneRow(
    group: EditableGroup,
    position: Int,
    total: Int,
    renamed: Boolean,
    dragging: Boolean,
    menuEnabled: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onMove: (delta: Int) -> Unit,
    onRename: () -> Unit,
    onResetName: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    // A refresh can take the row away mid-drag, and then the gesture reports neither end nor cancel.
    DisposableEffect(Unit) {
        onDispose { currentOnDragCancel() }
    }
    val moveUpLabel = stringResource(R.string.livetv_edit_groups_move_up)
    val moveDownLabel = stringResource(R.string.livetv_edit_groups_move_down)
    val positionLabel = stringResource(R.string.livetv_edit_groups_position, position, total)
    val canMoveUp = position > 1
    val canMoveDown = position < total

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = GROUP_ROW_MIN_HEIGHT)
            .clip(RoundedCornerShape(LiveTvPhoneDimens.FieldCorner))
            .background(
                color = if (dragging) {
                    LiveTvPhoneColors.SurfaceContainerHighest
                } else {
                    LiveTvPhoneColors.GroupedCell
                },
            )
            .semantics(mergeDescendants = true) {
                stateDescription = positionLabel
                customActions = buildList {
                    if (canMoveUp) add(CustomAccessibilityAction(moveUpLabel) { onMove(-1); true })
                    if (canMoveDown) add(CustomAccessibilityAction(moveDownLabel) { onMove(1); true })
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // No spoken label: TalkBack moves the row with the actions above.
        Box(
            modifier = Modifier
                .size(GROUP_ROW_MIN_HEIGHT)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { currentOnDragStart() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            currentOnDrag(dragAmount.y)
                        },
                        onDragEnd = { currentOnDragEnd() },
                        onDragCancel = { currentOnDragCancel() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.DragHandle,
                contentDescription = null,
                tint = LiveTvPhoneColors.SecondaryText,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.RowLabelGap),
        ) {
            Text(
                text = group.name,
                style = LiveTvPhoneText.RowLabel,
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = groupChannelCount(group.channelCount),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
        }
        EditGroupMenu(
            groupName = group.name,
            enabled = menuEnabled,
            onMoveUp = if (canMoveUp) ({ onMove(-1) }) else null,
            onMoveDown = if (canMoveDown) ({ onMove(1) }) else null,
            onRename = onRename,
            onResetName = if (renamed) onResetName else null,
        )
    }
}

/** The options button of one row. An action that would do nothing is null and left out. */
@Composable
private fun EditGroupMenu(
    groupName: String,
    enabled: Boolean,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onRename: () -> Unit,
    onResetName: (() -> Unit)?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    fun choose(action: () -> Unit): () -> Unit = {
        menuOpen = false
        action()
    }
    Box {
        IconButton(onClick = { menuOpen = true }, enabled = enabled) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.livetv_edit_groups_options_description, groupName),
                tint = LiveTvPhoneColors.OnSurface,
            )
        }
        LiveTvDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            onMoveUp?.let { moveUp ->
                LiveTvMenuItem(
                    label = stringResource(R.string.livetv_edit_groups_move_up),
                    icon = Icons.Outlined.KeyboardArrowUp,
                    onClick = choose(moveUp),
                )
            }
            onMoveDown?.let { moveDown ->
                LiveTvMenuItem(
                    label = stringResource(R.string.livetv_edit_groups_move_down),
                    icon = Icons.Outlined.KeyboardArrowDown,
                    onClick = choose(moveDown),
                )
            }
            LiveTvMenuItem(
                label = stringResource(R.string.livetv_edit_groups_rename),
                icon = Icons.Outlined.Edit,
                onClick = choose(onRename),
            )
            onResetName?.let { resetName ->
                LiveTvMenuItem(
                    label = stringResource(R.string.livetv_edit_groups_reset),
                    icon = Icons.Outlined.RestartAlt,
                    onClick = choose(resetName),
                )
            }
        }
    }
}
