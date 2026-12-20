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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
) {
    val model by state.model.collectAsState()
    val byId = remember(channels) { channels.associateBy { it.channelId } }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val selectedIndex = model.selectedId?.let { model.ids.indexOf(it) } ?: -1

    // Keep the moved channel on screen; a move changes its index, not the focus target.
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0 &&
            listState.layoutInfo.visibleItemsInfo.none { it.index == selectedIndex }
        ) {
            listState.scrollToItem(selectedIndex)
        }
    }

    val rowKeys = remember(model.ids) {
        val seen = HashMap<String, Int>(model.ids.size)
        model.ids.map { id ->
            val count = seen.getOrDefault(id, 0)
            seen[id] = count + 1
            if (count == 0) id else "$id#$count"
        }
    }

    Column(
        modifier = modifier.fillMaxSize().testTag(CHANNEL_ORDER_EDITOR_TAG),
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
            itemsIndexed(model.ids, key = { index, _ -> rowKeys[index] }) { _, id ->
                val channel = byId[id] ?: return@itemsIndexed
                val selected = id == model.selectedId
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
                    onKey = { event ->
                        if (event.type != KeyEventType.KeyDown || !selected) {
                            false
                        } else {
                            when (event.key) {
                                Key.DirectionUp -> {
                                    state.moveSelected(-1)
                                    true
                                }

                                Key.DirectionDown -> {
                                    state.moveSelected(1)
                                    true
                                }

                                Key.Back -> {
                                    state.cancel()
                                    true
                                }

                                else -> false
                            }
                        }
                    },
                    modifier = Modifier.testTag(channelOrderRowTag(id)),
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
