// SPDX-License-Identifier: AGPL-3.0-or-later
// Group filter rail: adapted from `headentclient` (`@2d3a1ccd`, `EpgGridScreen.kt`, MIT).
// Ported from JellyLive `GroupRail.kt` (owner-authored, relicensed by the author) to the Silo TV
// theme and the `:livetv-core` group model.
package app.grainwave.livetv.tv.rail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.liveRailTrace
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType

internal const val LIVE_GROUP_RAIL_TAG: String = "live_group_rail"
internal const val LIVE_GROUP_RAIL_HANDLE_TAG: String = "live_group_rail_handle"
internal const val LIVE_GROUP_RAIL_EDIT_TAG: String = "live_group_rail_edit"

internal fun liveGroupRailItemTag(groupId: String): String = "live_group_rail_item_$groupId"

val LIVE_GROUP_RAIL_WIDTH: Dp = 200.dp
val LIVE_GROUP_RAIL_COLLAPSED_WIDTH: Dp = 48.dp

private val ROW_SHAPE = LiveTvShapes.RowShape
private val LABEL_FONT_SIZE = 15.sp
private val LABEL_LINE_HEIGHT = 18.sp
private const val LABEL_MAX_LINES: Int = 2
private val ROW_MIN_HEIGHT = 44.dp
private val COUNT_BADGE_FONT_SIZE = 13.sp
private const val REVEAL_MAX_FRAMES: Int = 60

/**
 * Left-hand channel group rail for the Live TV guide. Stateless apart from the focus memory of
 * the last row the user visited while the rail is open, which lives in [rememberSaveable] because
 * it is UI state.
 *
 * Collapsed, the rail is a narrow handle. Moving focus onto the handle (the caller points the
 * guide's first column's `left` at [railFocusRequester]) opens it, and focus lands on the selected
 * group. Leaving the rail collapses it again. Pressing right from a row moves focus to
 * [guideFocusRequester].
 *
 * [groups] is the `ChannelRepository` group list: Favorites, All, then the gateway groups. When
 * [onEditGroups] is set, an Edit groups action stays below the list; [enterOnEditGroups] makes it the
 * first focus target, for a rail shown again on the way back from the editor.
 */
@Composable
fun LiveGroupRail(
    groups: List<ChannelGroupView>,
    selectedGroupId: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectGroup: (String) -> Unit,
    railFocusRequester: FocusRequester,
    guideFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    backgroundColor: Color = LiveTvColors.Background,
    onEditGroups: (() -> Unit)? = null,
    enterOnEditGroups: Boolean = false,
    onExitToGuide: () -> Unit = {},
) {
    val entryFocusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var railHasFocus by remember { mutableStateOf(false) }
    var lastFocusedGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    // Set when the handle takes focus. Opening replaces the handle with the rows, which drops
    // focus from the rail; that blur must not collapse the rail again.
    var reopening by remember { mutableStateOf(false) }
    // Cleared once focus reaches a group row or the rail collapses, so later visits restore a group as usual.
    var entryOnEdit by remember { mutableStateOf(enterOnEditGroups && onEditGroups != null) }
    val canExpand = groups.isNotEmpty() || onEditGroups != null
    LaunchedEffect(expanded) {
        if (!expanded) {
            entryOnEdit = false
            lastFocusedGroupId = null
        }
    }
    LaunchedEffect(expanded, canExpand) { if (expanded && !canExpand) onExpandedChange(false) }

    val restoreId = lastFocusedGroupId?.takeIf { id -> groups.any { it.id == id } } ?: selectedGroupId
    val restoreIndex = groups.indexOfFirst { it.id == restoreId }
    val resolvedRestoreIndex = when {
        restoreIndex >= 0 -> restoreIndex
        groups.isNotEmpty() -> 0
        else -> -1
    }
    val focusEditGroups = onEditGroups != null && (entryOnEdit || resolvedRestoreIndex < 0)

    // Only when the rail itself holds focus, so a rail that starts expanded does not steal focus
    // from the guide.
    LaunchedEffect(expanded, railHasFocus) {
        if (expanded && railHasFocus && canExpand) {
            withFrameNanos { }
            val granted = entryFocusRequester.tryRequestFocus()
            liveRailTrace { "expanded with rail focus: entry requestFocus granted=$granted" }
        }
    }

    // Opening from the handle hands focus to the restore row once that row is composed and fully
    // visible. Keyed on `reopening` alone, so the focus loss from replacing the handle cannot cancel it.
    LaunchedEffect(expanded, reopening) {
        if (expanded && reopening) {
            if (!canExpand) {
                reopening = false
                return@LaunchedEffect
            }
            liveRailTrace { "reopen start restoreIndex=$resolvedRestoreIndex focusEdit=$focusEditGroups railHasFocus=$railHasFocus" }
            try {
                if (!focusEditGroups && resolvedRestoreIndex >= 0) listState.revealRow(resolvedRestoreIndex)
                liveRailTrace { "reopen revealRow done firstVisible=${listState.firstVisibleItemIndex}" }
                // A refused request (the row is not attached or focusable yet) retries on later frames.
                requestFocusWhenAttached(traceLabel = "reopenRow", stopWhen = { railHasFocus }) { entryFocusRequester }
            } finally {
                reopening = false
                liveRailTrace { "reopen finished, reopening=false" }
            }
        }
    }

    val groupKeys = remember(groups) {
        val seen = HashMap<String, Int>(groups.size)
        groups.map { group ->
            val count = seen.getOrDefault(group.id, 0)
            seen[group.id] = count + 1
            if (count == 0) group.id else "${group.id}#$count"
        }
    }

    Box(
        modifier =
            modifier
                .width(if (expanded && canExpand) LIVE_GROUP_RAIL_WIDTH else LIVE_GROUP_RAIL_COLLAPSED_WIDTH)
                .fillMaxHeight()
                .background(backgroundColor)
                .testTag(LIVE_GROUP_RAIL_TAG)
                .onFocusChanged { focus ->
                    liveRailTrace {
                        "rail hasFocus=${focus.hasFocus} expanded=$expanded reopening=$reopening railHasFocus=$railHasFocus"
                    }
                    if (railHasFocus && !focus.hasFocus && !reopening) onExpandedChange(false)
                    railHasFocus = focus.hasFocus
                }
                .focusRequester(railFocusRequester)
                .focusGroup()
                .focusProperties {
                    onEnter = {
                        liveRailTrace { "rail onEnter expanded=$expanded" }
                        entryFocusRequester.tryRequestFocus()
                    }
                },
    ) {
        if (expanded && canExpand) {
            Column(modifier = Modifier.fillMaxSize().padding(end = 4.dp)) {
                LazyColumn(
                    state = listState,
                    contentPadding = groupRailContentPadding(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    itemsIndexed(groups, key = { index, _ -> groupKeys[index] }) { index, group ->
                        val label =
                            when (group.id) {
                                ChannelGroupIds.FAVORITES -> stringResource(R.string.livetv_group_rail_favorites)
                                ChannelGroupIds.ALL -> stringResource(R.string.livetv_group_rail_all)
                                else -> group.name
                            }
                        GroupRailRow(
                            label = label,
                            count = group.count,
                            selected = group.id == selectedGroupId,
                            onClick = { onSelectGroup(group.id) },
                            modifier =
                                Modifier
                                    .testTag(liveGroupRailItemTag(group.id))
                                    .then(
                                        if (index == resolvedRestoreIndex && !focusEditGroups) {
                                            Modifier.focusRequester(entryFocusRequester)
                                        } else {
                                            Modifier
                                        },
                                    ).onFocusChanged {
                                        liveRailTrace { "row $index focused=${it.isFocused}" }
                                        if (it.isFocused) {
                                            lastFocusedGroupId = group.id
                                            entryOnEdit = false
                                        }
                                    }
                                    .onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                                            onExitToGuide()
                                        }
                                        false
                                    }
                                    .focusProperties { right = guideFocusRequester },
                        )
                    }
                }
                if (onEditGroups != null) {
                    GroupRailRow(
                        label = stringResource(R.string.livetv_edit_groups_title),
                        count = null,
                        selected = false,
                        onClick = onEditGroups,
                        icon = Icons.Outlined.Edit,
                        modifier =
                            Modifier
                                .padding(start = 2.dp, top = 4.dp, end = 2.dp)
                                .testTag(LIVE_GROUP_RAIL_EDIT_TAG)
                                .then(if (focusEditGroups) Modifier.focusRequester(entryFocusRequester) else Modifier)
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                                        onExitToGuide()
                                    }
                                    false
                                }
                                .focusProperties { right = guideFocusRequester },
                    )
                }
            }
        } else {
            CollapsedRailHandle(
                onOpen = {
                    if (!canExpand) return@CollapsedRailHandle
                    liveRailTrace { "handle open: reopening=true, expanding" }
                    reopening = true
                    onExpandedChange(true)
                },
                entryFocusRequester = entryFocusRequester,
                guideFocusRequester = guideFocusRequester,
            )
        }
    }
}

private fun groupRailContentPadding(): PaddingValues =
    PaddingValues(start = 2.dp, top = 4.dp, end = 2.dp, bottom = 8.dp)

@Composable
private fun CollapsedRailHandle(
    onOpen: () -> Unit,
    entryFocusRequester: FocusRequester,
    guideFocusRequester: FocusRequester,
) {
    val description = stringResource(R.string.livetv_group_rail_expand_description)
    Surface(
        onClick = onOpen,
        shape = ClickableSurfaceDefaults.shape(ROW_SHAPE),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = LiveTvColors.RowRest,
                contentColor = LiveTvColors.SecondaryText,
                focusedContainerColor = LiveTvColors.Paper,
                focusedContentColor = LiveTvColors.DarkInk,
            ),
        border =
            ClickableSurfaceDefaults.border(
                border = Border(
                    border = BorderStroke(width = 1.dp, color = LiveTvColors.RowBorder),
                    shape = ROW_SHAPE,
                ),
                focusedBorder = Border.None,
                pressedBorder = Border.None,
            ),
        modifier =
            Modifier
                .fillMaxSize()
                .padding(4.dp)
                .testTag(LIVE_GROUP_RAIL_HANDLE_TAG)
                .semantics { contentDescription = description }
                .focusRequester(entryFocusRequester)
                .onFocusChanged {
                    liveRailTrace { "handle focused=${it.isFocused}" }
                    if (it.isFocused) onOpen()
                }
                .focusProperties { right = guideFocusRequester },
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun GroupRailRow(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(ROW_SHAPE),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = if (selected) LiveTvColors.SelectedRest else Color.Transparent,
                contentColor = if (selected) Color.White else Color.White.copy(alpha = 0.85f),
                focusedContainerColor = LiveTvColors.Paper,
                focusedContentColor = LiveTvColors.DarkInk,
                pressedContainerColor = LiveTvColors.Paper,
                pressedContentColor = LiveTvColors.DarkInk,
            ),
        border =
            ClickableSurfaceDefaults.border(
                border = if (selected) {
                    Border(
                        border = BorderStroke(width = 1.dp, color = LiveTvColors.SelectedBorder),
                        shape = ROW_SHAPE,
                    )
                } else {
                    Border.None
                },
                focusedBorder = Border.None,
                pressedBorder = Border.None,
            ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = ROW_MIN_HEIGHT)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            if (icon != null) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = LABEL_FONT_SIZE,
                    lineHeight = LABEL_LINE_HEIGHT,
                ),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = LABEL_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (count != null) {
                Box(
                    modifier =
                        Modifier
                            .background(
                                color = LocalContentColor.current.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(6.dp),
                            ).padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = count.coerceAtLeast(0).toString(),
                        style = LiveTvType.time().copy(fontSize = COUNT_BADGE_FONT_SIZE),
                        fontWeight = FontWeight.Medium,
                        color = LocalContentColor.current.copy(alpha = 0.85f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Requests focus and reports whether it was accepted. `requestFocus()` returns false when focus is
 * refused and throws when the requester is not attached yet; both mean focus did not move.
 */
private fun FocusRequester.tryRequestFocus(): Boolean = runCatching { requestFocus() }.getOrDefault(false)

/**
 * Scrolls the list the least that makes the row at [index] composed and fully inside the viewport.
 * A row already fully visible does not move the list, so a rail that opens with its first rows in
 * view keeps them. A row outside the composed window is pinned to the top first, then revealed.
 */
internal suspend fun LazyListState.revealRow(index: Int) {
    // Nothing is measured before the first layout; one frame lets the list measure its items.
    withFrameNanos { }
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) {
        scrollToItem(index)
        var frames = 0
        while (layoutInfo.visibleItemsInfo.none { it.index == index } && frames < REVEAL_MAX_FRAMES) {
            withFrameNanos { }
            frames++
        }
    }
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    val overflowBelow = item.offset + item.size - info.viewportEndOffset
    val overflowAbove = info.viewportStartOffset - item.offset
    when {
        overflowBelow > 0 -> scrollBy(overflowBelow.toFloat())
        overflowAbove > 0 -> scrollBy(-overflowAbove.toFloat())
    }
}
