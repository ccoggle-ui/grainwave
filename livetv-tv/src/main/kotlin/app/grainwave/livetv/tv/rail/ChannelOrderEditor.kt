// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.rail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvSettingsFooterText
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.launch

internal const val CHANNEL_ORDER_EDITOR_TAG: String = "channel_order_editor"

internal fun channelOrderRowTag(channelId: String): String = "channel_order_row_$channelId"

/**
 * Lists one gateway group in the order held by [state] and lets the user reorder it with the
 * D-pad: OK picks a channel up, Up and Down move it, OK again drops it (which saves), and Back
 * cancels the pick-up. [channels] supplies the names for the ids in [state].
 */
@Composable
fun ChannelOrderEditor(
    channels: List<LiveChannelEntity>,
    state: ChannelOrderEditorState,
    modifier: Modifier = Modifier,
    initialFocusChannelId: String? = null,
) {
    val model by state.model.collectAsState()
    val byId = remember(channels) { channels.associateBy { it.channelId } }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val initialFocus = remember { FocusRequester() }
    val initialTargetId = remember(state, initialFocusChannelId) {
        val ids = state.model.value.ids
        initialFocusChannelId?.takeIf { it in ids } ?: ids.firstOrNull()
    }
    var lastFocusedId by remember(state) { mutableStateOf(initialTargetId) }
    var editorHasFocus by remember { mutableStateOf(false) }
    val currentEditorHasFocus by rememberUpdatedState(editorHasFocus)

    LaunchedEffect(state, initialTargetId) {
        val targetId = initialTargetId ?: return@LaunchedEffect
        val index = state.model.value.ids.indexOf(targetId)
        if (index >= 0) listState.revealRow(index)
        requestFocusWhenAttached(
            traceLabel = "channelOrderInitial",
            stopWhen = { currentEditorHasFocus },
        ) { initialFocus }
    }

    // Keep the focused or moved channel on screen; a move or cancel changes its index, not the focus target.
    LaunchedEffect(model.ids, model.selectedId) {
        val targetId = model.selectedId ?: lastFocusedId ?: return@LaunchedEffect
        val index = model.ids.indexOf(targetId)
        if (index >= 0) listState.revealRow(index)
    }

    val rowKeys = remember(model.ids) {
        val seen = HashMap<String, Int>(model.ids.size)
        model.ids.map { id ->
            val count = seen.getOrDefault(id, 0)
            seen[id] = count + 1
            if (count == 0) id else "$id#$count"
        }
    }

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .onFocusChanged { editorHasFocus = it.hasFocus }
            .testTag(CHANNEL_ORDER_EDITOR_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (model.saving) {
            LiveTvSettingsFooterText(text = stringResource(R.string.livetv_order_editor_saving))
        }
        if (model.rolledBack) {
            LiveTvSettingsFooterText(
                text = stringResource(R.string.livetv_order_editor_rolled_back),
                color = LiveTvColors.StopText,
            )
        }
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(LiveTvDimens.RowSpacing),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(model.ids, key = { index, _ -> rowKeys[index] }) { index, id ->
                val channel = byId[id] ?: return@itemsIndexed
                val selected = id == model.selectedId
                val isFirst = index == 0
                val isLast = index == model.ids.lastIndex
                ChannelOrderRow(
                    label = "${channel.displayNumber}  ${channel.name}",
                    selected = selected,
                    onClick = {
                        if (selected) {
                            scope.launch { state.drop() }
                        } else {
                            state.pickUp(id)
                        }
                    },
                    // Back is owned solely by the overlay's LiveTvBackHandler so one press cannot
                    // both cancel a pickup on KeyDown and close the overlay on Back dispatch.
                    onKey = { event -> selected && onMoveKey(event) },
                    modifier = Modifier
                        .testTag(channelOrderRowTag(id))
                        .then(if (id == initialTargetId) Modifier.focusRequester(initialFocus) else Modifier)
                        .onFocusChanged { if (it.isFocused) lastFocusedId = id }
                        .focusProperties {
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            up = if (isFirst) FocusRequester.Cancel else FocusRequester.Default
                            down = if (isLast) FocusRequester.Cancel else FocusRequester.Default
                        },
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ChannelOrderRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onKey: (KeyEvent) -> Boolean,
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
            containerColor = if (selected) Color.White.copy(alpha = 0.18f) else LiveTvColors.RowRest,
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
        modifier = modifier
            .fillMaxWidth()
            .onPreviewKeyEvent(onKey),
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
                text = label,
                style = LiveTvType.settingsRow(),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
