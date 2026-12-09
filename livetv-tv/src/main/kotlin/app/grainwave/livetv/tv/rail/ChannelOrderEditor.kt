// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.rail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.surfaceColorAtElevation
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.tv.R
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

    Column(
        modifier = modifier.fillMaxSize().testTag(CHANNEL_ORDER_EDITOR_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.livetv_order_editor_hint),
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        if (model.saving) {
            Text(text = stringResource(R.string.livetv_order_editor_saving), fontSize = 14.sp)
        }
        if (model.rolledBack) {
            Text(text = stringResource(R.string.livetv_order_editor_rolled_back), fontSize = 14.sp)
        }
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(model.ids, key = { _, id -> id }) { _, id ->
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

@Composable
private fun ChannelOrderRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onKey: (KeyEvent) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor =
                    if (selected) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp)
                    },
                contentColor = MaterialTheme.colorScheme.onSurface,
                focusedContainerColor = MaterialTheme.colorScheme.inverseSurface,
                focusedContentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ),
        border =
            ClickableSurfaceDefaults.border(
                focusedBorder =
                    Border(
                        border = BorderStroke(width = 2.dp, color = MaterialTheme.colorScheme.primary),
                        shape = shape,
                    ),
            ),
        modifier = modifier.fillMaxWidth().onPreviewKeyEvent(onKey),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                fontSize = 18.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
