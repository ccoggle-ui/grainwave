// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.multiview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.MultiViewPlayerPool
import app.grainwave.livetv.player.MultiViewTileState
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.tv.LiveTvBackHandler
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.osd.MiniGuideOverlay
import app.grainwave.livetv.tv.player.LIVE_PLAYER_KEYCODE_BACK

/** Test tags the Compose UI test uses to find nodes in [MultiViewTvScreen]. */
object MultiViewTestTags {
    const val ROOT: String = "multi_view_root"

    fun tile(slot: Int): String = "multi_view_tile_$slot"
}

private val TILE_GAP = 4.dp
private val FOCUS_BORDER_WIDTH = 3.dp
private val LABEL_PADDING = 12.dp
private val CENTER_KEYS: Set<Key> = setOf(Key.DirectionCenter, Key.Enter)

/**
 * The channels a new multi-view opens with: the channel on screen first, then the one picked, with
 * no repeats. Opening multi-view from the channel that is already playing gives one tile, and the
 * viewer adds the rest from the mini-guide.
 */
internal fun initialMultiViewChannels(playing: LiveChannel?, picked: LiveChannel): List<LiveChannel> =
    listOfNotNull(playing, picked).distinctBy { it.id }

/**
 * The multi-view screen: up to four live tiles over one [MultiViewPlayerPool].
 *
 * Tiles are the pool's slots that hold a state other than [MultiViewTileState.Idle], so removing a
 * tile through the pool relays the remaining tiles out with no extra bookkeeping. The pool owns
 * focus and audio: the focused tile is the only one with sound.
 *
 * Keys, while the mini-guide is closed:
 * - D-pad: move focus to the neighbouring tile.
 * - OK (press and release): open the mini-guide. Tuning from it replaces the focused tile's channel.
 * - OK held (long press): remove the focused tile. Removing the last tile leaves multi-view.
 * - Play / Pause: fullscreen the focused tile ([onFullscreen]).
 * - Back: close the mini-guide first, then [onExit] (the caller releases every tile).
 *
 * The pool is owned by the caller, which releases it on exit. This screen never releases it.
 */
@Composable
internal fun MultiViewTvScreen(
    pool: MultiViewPlayerPool,
    groups: List<ChannelGroupView>,
    selectedGroupId: String,
    channels: List<LiveChannelEntity>,
    programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
    onSelectGroup: (String) -> Unit,
    onFullscreen: (slot: Int) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileStates by pool.tileStates.collectAsState(
        initial = List<MultiViewTileState>(pool.tileCount) { MultiViewTileState.Idle },
    )
    val focused by pool.focusedIndex.collectAsState()
    var miniGuideOpen by remember { mutableStateOf(false) }
    var longPressHandled by remember { mutableStateOf(false) }
    val rootFocus = remember { FocusRequester() }

    // A tile is on screen while its slot holds anything but Idle; a removed or never-tuned slot is Idle.
    val shown: List<Int> = tileStates.indices.filter { tileStates[it] != MultiViewTileState.Idle }
    val frameBySlot: Map<Int, MultiViewFrame> = shown.zip(multiViewFrames(shown.size)).toMap()

    LaunchedEffect(Unit) { rootFocus.requestFocus() }
    LaunchedEffect(miniGuideOpen) {
        if (!miniGuideOpen) rootFocus.requestFocus()
    }
    // Removing the focused tile leaves focus on an empty slot, so move it to a tile that is on screen.
    LaunchedEffect(shown, focused) {
        if (shown.isNotEmpty() && focused !in shown) pool.focus(shown.first())
    }

    LiveTvBackHandler(enabled = true, reattachKey = miniGuideOpen) {
        if (miniGuideOpen) {
            miniGuideOpen = false
        } else {
            onExit()
        }
    }

    fun move(direction: MultiViewDirection) {
        multiViewNeighbor(frameBySlot, focused, direction)?.let(pool::focus)
    }

    fun removeTile(slot: Int) {
        val others = shown.filter { it != slot }
        if (others.isEmpty()) {
            onExit()
            return
        }
        pool.remove(slot)
        if (focused == slot) pool.focus(others.first())
    }

    fun onKey(event: KeyEvent): Boolean {
        // Back is LiveTvBackHandler's. Consuming the key here stops the same press from running twice.
        if (event.nativeKeyEvent.keyCode == LIVE_PLAYER_KEYCODE_BACK) return true
        // The mini-guide is a child of this box and handles its own keys.
        if (miniGuideOpen) return false
        if (event.key in CENTER_KEYS) {
            when (event.type) {
                KeyEventType.KeyDown -> {
                    if (event.nativeKeyEvent.isLongPress) {
                        longPressHandled = true
                        removeTile(focused)
                    }
                }
                KeyEventType.KeyUp -> {
                    if (longPressHandled) {
                        longPressHandled = false
                    } else {
                        miniGuideOpen = true
                    }
                }
                else -> Unit
            }
            return true
        }
        if (event.type != KeyEventType.KeyDown) return false
        when (event.key) {
            Key.DirectionLeft -> move(MultiViewDirection.Left)
            Key.DirectionRight -> move(MultiViewDirection.Right)
            Key.DirectionUp -> move(MultiViewDirection.Up)
            Key.DirectionDown -> move(MultiViewDirection.Down)
            Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> onFullscreen(focused)
            else -> return false
        }
        return true
    }

    val focusedChannelId = tileStates.getOrNull(focused)?.channelOrNull()?.id?.toString()

    Box(
        modifier = modifier
            .testTag(MultiViewTestTags.ROOT)
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent(::onKey),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            for (slot in shown) {
                val frame = frameBySlot.getValue(slot)
                Box(
                    modifier = Modifier
                        .offset(x = maxWidth * frame.left, y = maxHeight * frame.top)
                        .size(width = maxWidth * frame.width, height = maxHeight * frame.height)
                        .padding(TILE_GAP),
                ) {
                    MultiViewTile(
                        slot = slot,
                        state = tileStates[slot],
                        player = pool.player(slot),
                        focused = slot == focused,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        if (miniGuideOpen) {
            MiniGuideOverlay(
                groups = groups,
                selectedGroupId = selectedGroupId,
                channels = channels,
                programmesByChannel = programmesByChannel,
                currentChannelId = focusedChannelId,
                onTune = { channel ->
                    channel.channelId.toIntOrNull()?.let { id ->
                        pool.tune(focused, LiveChannel(id = id, name = channel.name))
                    }
                    miniGuideOpen = false
                },
                onSelectGroup = onSelectGroup,
                onClose = { miniGuideOpen = false },
            )
        }
    }
}

/** One tile: its Media3 player (when it has one) and a label with the channel and its status. */
@Composable
private fun MultiViewTile(
    slot: Int,
    state: MultiViewTileState,
    player: Player?,
    focused: Boolean,
    modifier: Modifier = Modifier,
) {
    val audioLabel = stringResource(if (focused) R.string.multi_view_audio_on else R.string.multi_view_audio_muted)
    val statusRes = tileStatusRes(state)
    val status = statusRes?.let { stringResource(it) }
    val channelName = state.channelOrNull()?.name.orEmpty()
    val label = listOfNotNull(channelName.takeIf { it.isNotEmpty() }, status).joinToString("  ")

    Box(
        modifier = modifier
            .testTag(MultiViewTestTags.tile(slot))
            .semantics {
                selected = focused
                stateDescription = audioLabel
            }
            .background(Color.Black)
            .border(
                width = if (focused) FOCUS_BORDER_WIDTH else 0.dp,
                color = if (focused) LiveTvColors.Paper else Color.Transparent,
                shape = RectangleShape,
            ),
    ) {
        if (player != null) {
            AndroidView(
                factory = { context -> PlayerView(context).apply { useController = false } },
                update = { playerView -> playerView.player = player },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (label.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(LABEL_PADDING)
                    .clip(LiveTvShapes.CellShape)
                    .background(LiveTvColors.SmokeChip)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = label,
                    style = LiveTvType.time(),
                    color = LiveTvColors.Paper,
                    maxLines = 1,
                )
            }
        }
    }
}

/** The channel a tile state is about, when it names one. */
private fun MultiViewTileState.channelOrNull(): LiveChannel? =
    when (this) {
        is MultiViewTileState.Tuning -> channel
        is MultiViewTileState.Playing -> channel
        is MultiViewTileState.Retrying -> channel
        is MultiViewTileState.Failed -> channel
        MultiViewTileState.Idle, MultiViewTileState.NotEnoughDecoders -> null
    }

/** The label for a tile that is not simply playing, or null when the label is the channel name alone. */
private fun tileStatusRes(state: MultiViewTileState): Int? =
    when (state) {
        is MultiViewTileState.Tuning, is MultiViewTileState.Retrying -> R.string.multi_view_tile_tuning
        is MultiViewTileState.Failed -> R.string.multi_view_tile_failed
        MultiViewTileState.NotEnoughDecoders -> R.string.multi_view_tile_no_decoder
        MultiViewTileState.Idle, is MultiViewTileState.Playing -> null
    }
