// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import android.database.SQLException
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.GroupOverrideRepository
import app.grainwave.livetv.tv.LiveTvBackHandler
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.favorites.NameEntryTvDialog
import app.grainwave.livetv.tv.rail.revealRow
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialog
import app.grainwave.livetv.tv.ui.LiveTvDialogAction
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvErrorView
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvPaneHeader
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal const val EDIT_GROUPS_TAG: String = "edit_groups"

internal fun editGroupRowTag(groupId: Int): String = "edit_group_row_$groupId"

/** Wider than a settings pane: a row holds the group's name and count next to its two actions. */
private val EDIT_GROUPS_MAX_WIDTH: Dp = 720.dp

/** Stores overrides for [scope]. A write finishes even when the screen closes right after it starts. */
private class RepositoryGroupOverrideWriter(
    private val repository: GroupOverrideRepository,
    private val scope: String,
) : GroupOverrideWriter {
    override suspend fun setOrder(orderedGroupIds: List<Int>) = write { repository.setOrder(scope, orderedGroupIds) }

    override suspend fun rename(groupId: Int, name: String?) = write { repository.rename(scope, groupId, name) }

    override suspend fun reset(groupId: Int) = write { repository.reset(scope, groupId) }

    override suspend fun resetAll() = write { repository.resetAll(scope) }

    private suspend fun write(block: suspend () -> Unit): Boolean =
        try {
            withContext(NonCancellable) { block() }
            true
        } catch (_: SQLException) {
            false
        }
}

/**
 * Moves, renames and resets the active source's channel groups on this device, opened from the group rail.
 *
 * [groups] is the guide's group list, so a stored change comes back through it. OK picks a group up, Up and
 * Down move it, OK drops it. Right from a row reaches Rename and Reset. Focus goes back to the group's row
 * after either one, and Back cancels a move before it leaves through [onBack].
 */
@Composable
internal fun EditGroupsTvScreen(
    groups: List<ChannelGroupView>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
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
    val overriddenIds = remember(overrides) { overrides.mapTo(HashSet()) { it.groupId } }

    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var renaming by remember { mutableStateOf<EditableGroup?>(null) }
    var confirmResetAll by remember { mutableStateOf(false) }

    // The row focus was last in (its body or its actions), and the row a focus request is for.
    var lastRowId by remember { mutableStateOf<Int?>(null) }
    var focusTargetId by remember { mutableStateOf<Int?>(null) }
    var focusRequests by remember { mutableIntStateOf(0) }
    val rowFocus = remember { FocusRequester() }
    val emptyFocus = remember { FocusRequester() }

    fun focusRow(groupId: Int?) {
        val shown = state.model.value.groups
        focusTargetId = (shown.firstOrNull { it.groupId == groupId } ?: shown.firstOrNull())?.groupId
        focusRequests++
    }

    LaunchedEffect(focusRequests) {
        if (focusRequests == 0) return@LaunchedEffect
        val index = state.model.value.groups.indexOfFirst { it.groupId == focusTargetId }
        if (index < 0) return@LaunchedEffect
        listState.revealRow(index)
        requestFocusWhenAttached(traceLabel = "editGroupsRow") { rowFocus }
    }

    LaunchedEffect(model.groups.isEmpty()) {
        if (model.groups.isEmpty()) {
            requestFocusWhenAttached(traceLabel = "editGroupsEmpty") { emptyFocus }
        } else {
            focusRow(lastRowId)
        }
    }

    // A move, a cancel or a reset changes a row's index, not the focus: keep that row on screen.
    val shownIds = remember(model.groups) { model.groups.map { it.groupId } }
    LaunchedEffect(shownIds) {
        val index = shownIds.indexOf(lastRowId)
        if (index >= 0) listState.revealRow(index)
    }

    // The only Back handler for a move. The shell turns a Back key-up into this callback, so also
    // cancelling on the key-down would make one press cancel and then leave.
    LiveTvBackHandler(
        enabled = true,
        reattachKey = null,
        onBack = {
            val selectedId = state.model.value.selectedId
            if (selectedId != null) {
                state.cancel()
                focusRow(selectedId)
            } else {
                onBack()
            }
        },
    )

    fun onMoveKey(event: KeyEvent): Boolean {
        val delta = when (event.key) {
            Key.DirectionUp -> -1
            Key.DirectionDown -> 1
            // The picked-up row keeps focus until it is dropped.
            Key.DirectionLeft, Key.DirectionRight -> 0
            else -> return false
        }
        if (event.type == KeyEventType.KeyDown && delta != 0) {
            // Without this the list follows its first visible row when that row is the one moving.
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            state.moveSelected(delta)
        }
        return true
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvColors.Background)
            .padding(start = LiveTvDimens.SafeArea, end = LiveTvDimens.SafeArea, bottom = LiveTvDimens.SafeAreaVertical)
            .focusGroup()
            .testTag(EDIT_GROUPS_TAG),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(max = EDIT_GROUPS_MAX_WIDTH)
                .fillMaxWidth(),
        ) {
            LiveTvPaneHeader(
                icon = Icons.Outlined.Edit,
                title = stringResource(R.string.livetv_edit_groups_title),
                blurb = if (model.groups.isEmpty()) null else stringResource(R.string.livetv_edit_groups_hint),
                trailing = {
                    if (model.groups.isNotEmpty()) {
                        EditGroupsPill(
                            label = stringResource(R.string.livetv_edit_groups_reset_all),
                            onClick = { confirmResetAll = true },
                            enabled = overrides.isNotEmpty(),
                        )
                    }
                },
            )
            if (model.saveFailed) {
                LiveTvSettingsFooterText(
                    text = stringResource(R.string.livetv_edit_groups_save_failed),
                    color = LiveTvColors.StopText,
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (model.groups.isEmpty()) {
                LiveTvErrorView(
                    message = stringResource(R.string.livetv_edit_groups_empty),
                    modifier = Modifier.weight(1f),
                    retryLabel = stringResource(R.string.livetv_edit_groups_back),
                    onRetry = onBack,
                    retryFocusRequester = emptyFocus,
                )
            } else {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
                    // Room for a focused action to grow without being clipped.
                    contentPadding = PaddingValues(start = 4.dp, top = 4.dp, end = 4.dp, bottom = 12.dp),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    items(model.groups, key = { it.groupId }) { group ->
                        val selected = group.groupId == model.selectedId
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { if (it.hasFocus) lastRowId = group.groupId },
                        ) {
                            EditGroupRow(
                                group = group,
                                selected = selected,
                                onClick = {
                                    if (selected) {
                                        coroutineScope.launch { state.drop() }
                                    } else {
                                        state.pickUp(group.groupId)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .then(
                                        if (group.groupId == focusTargetId) {
                                            Modifier.focusRequester(rowFocus)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .onPreviewKeyEvent { event -> selected && onMoveKey(event) }
                                    .testTag(editGroupRowTag(group.groupId)),
                            )
                            EditGroupsPill(
                                label = stringResource(R.string.livetv_edit_groups_rename),
                                description = stringResource(R.string.livetv_edit_groups_rename_description, group.name),
                                onClick = { renaming = group },
                            )
                            EditGroupsPill(
                                label = stringResource(R.string.livetv_edit_groups_reset),
                                description = stringResource(R.string.livetv_edit_groups_reset_description, group.name),
                                onClick = {
                                    // Before the write: it disables this button and can move the row.
                                    focusRow(group.groupId)
                                    coroutineScope.launch { state.reset(group.groupId) }
                                },
                                enabled = group.groupId in overriddenIds,
                            )
                        }
                    }
                }
            }
        }
    }

    renaming?.let { group ->
        fun close() {
            renaming = null
            focusRow(group.groupId)
        }
        NameEntryTvDialog(
            title = stringResource(R.string.livetv_edit_groups_rename_description, group.name),
            initialText = group.name,
            hint = stringResource(R.string.livetv_edit_groups_name_hint),
            helpText = stringResource(R.string.livetv_edit_groups_name_help),
            confirmLabel = stringResource(R.string.livetv_fav_lists_action_save),
            blankErrorText = null,
            onConfirm = { name ->
                close()
                coroutineScope.launch { state.rename(group.groupId, name) }
            },
            onDismiss = ::close,
        )
    }

    if (confirmResetAll) {
        fun close() {
            confirmResetAll = false
            focusRow(lastRowId)
        }
        LiveTvDialog(
            title = stringResource(R.string.livetv_edit_groups_reset_all_title),
            message = stringResource(R.string.livetv_edit_groups_reset_all_body),
            onDismissRequest = ::close,
            actions = listOf(
                LiveTvDialogAction(
                    label = stringResource(R.string.livetv_fav_lists_action_cancel),
                    onClick = ::close,
                ),
                LiveTvDialogAction(
                    label = stringResource(R.string.livetv_edit_groups_reset_all),
                    onClick = {
                        close()
                        coroutineScope.launch { state.resetAll() }
                    },
                    style = LiveTvDialogActionStyle.Destructive,
                ),
            ),
        )
    }
}

/** One group: its name and channel count. Matches the channel-order editor's row, with a picked-up state. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EditGroupRow(
    group: EditableGroup,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = LiveTvShapes.RowShape
    val foreground = if (isFocused) LiveTvColors.DarkInk else Color.White

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) LiveTvColors.SelectedRest else LiveTvColors.RowRest,
            contentColor = Color.White,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.DarkInk,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.DarkInk,
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) {
                Border(BorderStroke(1.5.dp, LiveTvColors.Paper), shape = shape)
            } else {
                Border(BorderStroke(1.dp, LiveTvColors.RowBorder), shape = shape)
            },
            focusedBorder = if (selected) {
                Border(BorderStroke(1.5.dp, LiveTvColors.DarkInk), shape = shape)
            } else {
                Border.None
            },
            pressedBorder = Border.None,
        ),
        modifier = modifier.semantics { this.selected = selected },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Outlined.SwapVert,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = group.name,
                style = LiveTvType.settingsRow(),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = pluralStringResource(
                    R.plurals.livetv_fav_lists_channel_count,
                    group.channelCount,
                    group.channelCount,
                ),
                style = LiveTvType.rowDetail(),
                color = foreground.copy(alpha = 0.68f),
                maxLines = 1,
            )
        }
    }
}

/** Compact action. A disabled one is skipped by the D-pad; a TV surface would otherwise still take focus. */
@Composable
private fun EditGroupsPill(
    label: String,
    onClick: () -> Unit,
    description: String = label,
    enabled: Boolean = true,
) {
    LiveTvHeroActionPill(
        label = label,
        onClick = onClick,
        variant = LiveTvPillVariant.Hollow,
        heightOverride = 34.dp,
        horizontalPaddingOverride = 14.dp,
        labelStyle = LiveTvType.tabLabel(),
        enabled = enabled,
        modifier = Modifier
            .focusProperties { canFocus = enabled }
            .semantics { contentDescription = description },
    )
}
