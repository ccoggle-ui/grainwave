// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Row height and gap of the order list. Fixed, so a drag step is known without measuring. */
private val ORDER_ROW_HEIGHT_DP = 56.dp
private val ORDER_ROW_GAP_DP = 4.dp

/** What the order editor shows: the order being edited, whether a save is in flight, and the last failure. */
internal data class ChannelOrderPhoneModel(
    val ids: List<String>,
    val saving: Boolean = false,
    val rolledBack: Boolean = false,
)

/**
 * Editable custom order of one gateway group.
 *
 * [move] swaps a channel with its neighbour in the shown order; [commit] saves the shown order
 * through [save] and, when the gateway refuses it or the call throws, restores the last saved
 * order. Moves are refused while a save is in flight.
 */
internal class ChannelOrderPhoneState(
    committedIds: List<String>,
    private val save: suspend (List<String>) -> Boolean,
) {
    private var savedIds: List<String> = committedIds
    private val _model = MutableStateFlow(ChannelOrderPhoneModel(ids = committedIds))
    val model: StateFlow<ChannelOrderPhoneModel> = _model.asStateFlow()

    fun move(channelId: String, delta: Int): Boolean {
        val current = _model.value
        if (current.saving) return false
        val from = current.ids.indexOf(channelId)
        val to = from + delta
        if (from < 0 || to !in current.ids.indices) return false
        val swapped = current.ids.toMutableList().also {
            it[from] = current.ids[to]
            it[to] = current.ids[from]
        }
        _model.value = current.copy(ids = swapped, rolledBack = false)
        return true
    }

    fun revert() {
        if (_model.value.saving) return
        _model.value = ChannelOrderPhoneModel(ids = savedIds)
    }

    suspend fun commit(): Boolean {
        val current = _model.value
        if (current.saving || current.ids == savedIds) return true
        val attempted = current.ids
        _model.value = current.copy(saving = true, rolledBack = false)
        val saved =
            try {
                save(attempted)
            } catch (cancelled: CancellationException) {
                _model.value = ChannelOrderPhoneModel(ids = savedIds, rolledBack = false)
                throw cancelled
            } catch (_: Throwable) {
                _model.value = ChannelOrderPhoneModel(ids = savedIds, rolledBack = true)
                return false
            }
        if (saved) savedIds = attempted
        _model.value = ChannelOrderPhoneModel(ids = savedIds, rolledBack = !saved)
        return saved
    }
}

/**
 * The channel-order screen for one gateway group. Each row has a drag handle: press and drag it to
 * move the channel. Letting go saves the order; a refused save puts the previous order back.
 */
@Composable
internal fun ChannelOrderPhoneEditor(
    channels: List<LiveChannelEntity>,
    state: ChannelOrderPhoneState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    commitScope: CoroutineScope? = null,
) {
    val model by state.model.collectAsState()
    val byId = remember(channels) { channels.associateBy { it.channelId } }
    val localScope = rememberCoroutineScope()
    val scope = commitScope ?: localScope
    val stepPx = with(LocalDensity.current) { (ORDER_ROW_HEIGHT_DP + ORDER_ROW_GAP_DP).toPx() }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragPx by remember { mutableFloatStateOf(0f) }
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)

    fun dragBy(channelId: String, deltaPx: Float) {
        dragPx += deltaPx
        while (dragPx >= stepPx) {
            if (!state.move(channelId, 1)) {
                dragPx = 0f
                break
            }
            dragPx -= stepPx
        }
        while (dragPx <= -stepPx) {
            if (!state.move(channelId, -1)) {
                dragPx = 0f
                break
            }
            dragPx += stepPx
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvPhoneColors.SettingsBackground),
        topBar = {
            LiveTvTopBar(
                title = stringResource(R.string.livetv_phone_order_title),
                onBackClick = onBack,
                backDescription = stringResource(R.string.livetv_phone_back),
                containerColor = LiveTvPhoneColors.SettingsBackground,
                centerTitle = true,
            )
        },
        containerColor = LiveTvPhoneColors.SettingsBackground,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .padding(horizontal = LiveTvPhoneDimens.PageGutter, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.livetv_phone_order_hint),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            if (model.saving) {
                Text(
                    text = stringResource(R.string.livetv_phone_order_saving),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.OnSurface,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (model.rolledBack) {
                Text(
                    text = stringResource(R.string.livetv_phone_order_rolled_back),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.Destructive,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(ORDER_ROW_GAP_DP),
            ) {
                items(model.ids, key = { id -> id }) { id ->
                    val channel = byId[id] ?: return@items
                    val dragging = dragId == id
                    ChannelOrderPhoneRow(
                        label = "${channel.displayNumber}  ${channel.name}",
                        dragging = dragging,
                        offsetPx = if (dragging) dragPx else 0f,
                        onDragStart = {
                            dragId = id
                            dragPx = 0f
                        },
                        onDrag = { deltaPx -> dragBy(id, deltaPx) },
                        onDragEnd = {
                            dragId = null
                            dragPx = 0f
                            scope.launch { state.commit() }
                        },
                        onDragCancel = {
                            dragId = null
                            dragPx = 0f
                            state.revert()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelOrderPhoneRow(
    label: String,
    dragging: Boolean,
    offsetPx: Float,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    val handleLabel = stringResource(R.string.livetv_phone_order_drag_handle)
    val rowShape = RoundedCornerShape(14.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ORDER_ROW_HEIGHT_DP)
            .offset { IntOffset(x = 0, y = offsetPx.roundToInt()) }
            .clip(rowShape)
            .background(
                color = if (dragging) {
                    LiveTvPhoneColors.SurfaceContainerHighest
                } else {
                    LiveTvPhoneColors.GroupedCell
                },
            )
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(ORDER_ROW_HEIGHT_DP)
                .semantics { contentDescription = handleLabel }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { currentOnDragStart() },
                        onDrag = { _, dragAmount -> currentOnDrag(dragAmount.y) },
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
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = LiveTvPhoneText.RowLabel.copy(fontFeatureSettings = "tnum"),
            color = LiveTvPhoneColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        )
    }
}
