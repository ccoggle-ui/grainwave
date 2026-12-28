// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.multiview

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalViewConfiguration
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
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.MultiViewFourTileLayout
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.MultiViewCapability
import app.grainwave.livetv.player.MultiViewPlayerPool
import app.grainwave.livetv.player.MultiViewTileState
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.sleep.WatchedProgramme
import app.grainwave.livetv.tv.LiveTvBackHandler
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.osd.MiniGuideAction
import app.grainwave.livetv.tv.osd.MiniGuideOverlay
import app.grainwave.livetv.tv.player.LIVE_PLAYER_KEYCODE_BACK
import app.grainwave.livetv.tv.player.LiveSleepTimerPickerDialog
import app.grainwave.livetv.tv.player.LiveSleepTimerWarningBanner
import app.grainwave.livetv.tv.player.SleepTimerWarningKeyGuard
import app.grainwave.livetv.tv.player.SleepTimerWarningKeyOutcome
import app.grainwave.livetv.tv.player.StreamLimitReason
import app.grainwave.livetv.tv.player.isSleepTimerWarningInteractive
import app.grainwave.livetv.tv.player.isSleepTimerWarningVisible
import app.grainwave.livetv.tv.player.rememberSleepTimerReadout
import app.grainwave.livetv.tv.player.streamLimitReason
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Test tags the Compose UI test uses to find nodes in [MultiViewTvScreen]. */
object MultiViewTestTags {
    const val ROOT: String = "multi_view_root"
    const val ACTION_MAKE_MAIN: String = "multi_view_action_make_main"
    const val ACTION_LAYOUT_TOGGLE: String = "multi_view_action_layout_toggle"
    const val ACTION_FOLLOWED_LIVE: String = "multi_view_action_followed_live"
    const val ACTION_SLEEP_TIMER: String = "multi_view_action_sleep_timer"

    fun tile(slot: Int): String = "multi_view_tile_$slot"
}

private val TILE_GAP = 4.dp
private val FOCUS_BORDER_WIDTH = 3.dp
private val LABEL_PADDING = 12.dp
private val CENTER_KEYS: Set<Key> = setOf(Key.DirectionCenter, Key.Enter)
private const val NOTICE_DURATION_MS: Long = 4_000L

/** Press state for OK on a tile: short press opens the mini-guide, long press opens tile actions. */
private class CenterKeyPress {
    var job: Job? = null
    var longPressed: Boolean = false

    fun cancel() {
        job?.cancel()
        job = null
        longPressed = false
    }
}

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
 * Tiles are the pool's slots that hold a state other than [MultiViewTileState.Idle], arranged in
 * presentation order so swapping a small tile into the main frame moves its [PlayerView] in place
 * without re-tuning any player. The pool owns focus and audio: the focused tile is the only one
 * with sound.
 *
 * Keys, while overlays are closed:
 * - D-pad: move focus to the neighbouring tile.
 * - OK (press and release): open the mini-guide (replace channel, add tile, layout toggle, presets).
 * - OK held (long press) or Menu: open the tile actions menu (make main, layout, preset, remove).
 * - Play / Pause: fullscreen the focused tile ([onFullscreen]).
 * - Back: close the open overlay first, then [onExit] (the caller releases every tile).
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
    fourTileLayout: MultiViewFourTileLayout = MultiViewFourTileLayout.DEFAULT,
    onToggleFourTileLayout: (() -> Unit)? = null,
    onLoadFollowedLivePreset: (suspend (maxTiles: Int) -> List<LiveChannel>)? = null,
    nowUtcMs: Long? = null,
    sleepTimerState: LiveSleepTimerState = LiveSleepTimerState.Off,
    sleepTimerNowElapsedMs: () -> Long = SystemClock::elapsedRealtime,
    resolveWatchedProgramme: ((List<GuideProgrammeDto>) -> WatchedProgramme?)? = null,
    loadProgrammesForChannel: (suspend (Int) -> List<GuideProgrammeDto>)? = null,
    onSleepTimerChooseMinutes: ((Int) -> Unit)? = null,
    onSleepTimerChooseEndOfProgramme: ((channelId: Int, programme: WatchedProgramme, tileSlot: Int) -> Unit)? = null,
    onSleepTimerTurnOff: (() -> Unit)? = null,
    onSleepTimerKeepWatching: (() -> Unit)? = null,
    onTileRemoved: ((slot: Int) -> Unit)? = null,
    onTileReplaced: ((slot: Int, newChannelId: Int?) -> Unit)? = null,
    initialFocusedSlot: Int? = null,
) {
    val tileStates by pool.tileStates.collectAsState(
        initial = List<MultiViewTileState>(pool.tileCount) { MultiViewTileState.Idle },
    )
    val focused by pool.focusedIndex.collectAsState()
    var miniGuideOpen by remember { mutableStateOf(false) }
    var tileActionsOpen by remember { mutableStateOf(false) }
    var sleepTimerPickerOpen by remember { mutableStateOf(false) }
    var sleepTimerOpenedFromMiniGuide by remember { mutableStateOf(false) }
    var sleepTimerOpenedFromTileActions by remember { mutableStateOf(false) }
    var sleepTimerFocusTick by remember { mutableIntStateOf(0) }
    var tileActionsInitialFocusKey by remember { mutableStateOf<String?>(null) }
    var tileOrder by remember(pool) { mutableStateOf<List<Int>>(emptyList()) }
    var presetLoading by remember { mutableStateOf(false) }
    var noticeRes by remember { mutableStateOf<Int?>(null) }
    var initialFocusApplied by remember(pool, initialFocusedSlot) { mutableStateOf(false) }
    val press = remember { CenterKeyPress() }
    val escapePendingClose = remember { BooleanArray(1) }
    val warningKeyGuard = remember { SleepTimerWarningKeyGuard() }
    val retiredDecoderSlots = remember(pool) { mutableSetOf<Int>() }
    val scope = rememberCoroutineScope()
    val longPressTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    val rootFocus = remember { FocusRequester() }
    val sleepTimerEnabled = onSleepTimerChooseMinutes != null && onSleepTimerTurnOff != null
    val otherPanelOpen = miniGuideOpen || tileActionsOpen || sleepTimerPickerOpen
    val sleepWarningVisible = isSleepTimerWarningVisible(sleepTimerState, playingRecording = false)
    val sleepWarningInteractive = isSleepTimerWarningInteractive(
        state = sleepTimerState,
        playingRecording = false,
        otherPanelOpen = otherPanelOpen,
    )

    // A tile is on screen while its slot holds anything but Idle; a removed or never-tuned slot is Idle.
    val shown: List<Int> = tileStates.indices.filter { tileStates[it] != MultiViewTileState.Idle }
    val orderedShown: List<Int> = remember(shown, tileOrder) {
        reconcileTileOrder(currentOrder = tileOrder, activeSlots = shown)
    }
    val frameBySlot: Map<Int, MultiViewFrame> =
        orderedShown.zip(multiViewFrames(orderedShown.size, fourTileLayout)).toMap()
    val mainSlot: Int? = orderedShown.firstOrNull()
    val canMakeMain: Boolean =
        hasMainTileLayout(orderedShown.size, fourTileLayout) &&
            mainSlot != null &&
            focused != mainSlot &&
            focused in orderedShown
    val canToggleFourTileLayout: Boolean =
        orderedShown.size == MultiViewCapability.MAX_TILES && onToggleFourTileLayout != null
    val firstIdleSlot: Int? = tileStates.indices.firstOrNull { tileStates[it] == MultiViewTileState.Idle }

    fun closeSleepTimerPicker() {
        sleepTimerPickerOpen = false
        when {
            sleepTimerOpenedFromMiniGuide -> {
                sleepTimerOpenedFromMiniGuide = false
                sleepTimerFocusTick++
            }
            sleepTimerOpenedFromTileActions -> {
                sleepTimerOpenedFromTileActions = false
                tileActionsInitialFocusKey = "sleep_timer"
                tileActionsOpen = true
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            press.cancel()
            escapePendingClose[0] = false
            warningKeyGuard.reset()
        }
    }
    LaunchedEffect(miniGuideOpen, tileActionsOpen, sleepTimerPickerOpen) {
        if (miniGuideOpen || tileActionsOpen || sleepTimerPickerOpen) {
            press.cancel()
        } else if (!sleepTimerOpenedFromTileActions && !sleepTimerOpenedFromMiniGuide) {
            requestFocusWhenAttached(
                stopWhen = { miniGuideOpen || tileActionsOpen || sleepTimerPickerOpen },
            ) { rootFocus }
        }
    }
    LaunchedEffect(miniGuideOpen) {
        if (!miniGuideOpen) {
            sleepTimerOpenedFromMiniGuide = false
            sleepTimerFocusTick = 0
            escapePendingClose[0] = false
        }
    }
    LaunchedEffect(tileActionsOpen, sleepTimerPickerOpen) {
        if (!tileActionsOpen && !sleepTimerPickerOpen) {
            tileActionsInitialFocusKey = null
        }
    }
    LaunchedEffect(tileStates) {
        tileStates.forEachIndexed { slot, state ->
            if (state == MultiViewTileState.NotEnoughDecoders) {
                if (retiredDecoderSlots.add(slot)) {
                    onTileRemoved?.invoke(slot)
                }
            } else {
                retiredDecoderSlots.remove(slot)
            }
        }
    }
    LaunchedEffect(pool, initialFocusedSlot, orderedShown) {
        val targetSlot = initialFocusedSlot ?: return@LaunchedEffect
        if (initialFocusApplied) return@LaunchedEffect
        if (targetSlot in orderedShown) {
            initialFocusApplied = true
            pool.focus(targetSlot)
        }
    }
    // Removing the focused tile leaves focus on an empty slot, so move it to a tile that is on screen.
    LaunchedEffect(orderedShown, focused) {
        if (orderedShown.isNotEmpty() && focused !in orderedShown) pool.focus(orderedShown.first())
    }
    LaunchedEffect(noticeRes) {
        if (noticeRes != null) {
            delay(NOTICE_DURATION_MS)
            noticeRes = null
        }
    }

    var wallNowMs by remember(miniGuideOpen) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(miniGuideOpen) {
        if (!miniGuideOpen) return@LaunchedEffect
        while (true) {
            wallNowMs = System.currentTimeMillis()
            delay(30_000L)
        }
    }

    LiveTvBackHandler(enabled = true, reattachKey = listOf(miniGuideOpen, tileActionsOpen, sleepTimerPickerOpen)) {
        when {
            sleepTimerPickerOpen -> closeSleepTimerPicker()
            tileActionsOpen -> tileActionsOpen = false
            miniGuideOpen -> miniGuideOpen = false
            else -> onExit()
        }
    }

    fun move(direction: MultiViewDirection) {
        initialFocusApplied = true
        multiViewNeighbor(frameBySlot, focused, direction)?.let(pool::focus)
    }

    fun makeFocusedTileMain() {
        if (!canMakeMain) return
        tileOrder = swapTileWithMain(orderedShown, focused)
        // Focus (and therefore audio + full track profile) stays on the promoted tile without re-tuning.
        pool.focus(focused)
    }

    fun removeTile(slot: Int) {
        val others = orderedShown.filter { it != slot }
        if (others.isEmpty()) {
            onExit()
            return
        }
        tileOrder = others
        pool.remove(slot)
        onTileRemoved?.invoke(slot)
        if (focused == slot) pool.focus(others.first())
    }

    fun applyFollowedLivePreset() {
        val loader = onLoadFollowedLivePreset ?: return
        if (presetLoading) return
        miniGuideOpen = false
        tileActionsOpen = false
        noticeRes = null
        presetLoading = true
        scope.launch {
            try {
                val resolved = loader(pool.tileCount).take(pool.tileCount)
                if (resolved.isEmpty()) {
                    noticeRes = R.string.multi_view_sports_preset_no_channels
                    return@launch
                }
                for (slot in 0 until pool.tileCount) {
                    if (slot < resolved.size) {
                        val target = resolved[slot]
                        val current = pool.state(slot).value
                        val alreadyTuned =
                            (current is MultiViewTileState.Playing ||
                                current is MultiViewTileState.Tuning ||
                                current is MultiViewTileState.Retrying) &&
                                current.channelOrNull()?.id == target.id
                        if (!alreadyTuned) {
                            pool.tune(slot, target)
                            onTileReplaced?.invoke(slot, target.id)
                        }
                    } else if (pool.state(slot).value != MultiViewTileState.Idle) {
                        pool.remove(slot)
                        onTileRemoved?.invoke(slot)
                    }
                }
                tileOrder = resolved.indices.toList()
                initialFocusApplied = true
                pool.focus(0)
            } finally {
                presetLoading = false
            }
        }
    }

    fun onKey(event: KeyEvent): Boolean {
        // Back is LiveTvBackHandler's. Consuming the key here stops the same press from running twice.
        if (event.nativeKeyEvent.keyCode == LIVE_PLAYER_KEYCODE_BACK) return true
        // Close the mini-guide through one layer per Escape press so MiniGuideOverlay's KeyDown
        // close cannot combine with TvMainShell's KeyUp fallback to exit multi-view.
        if (event.key == Key.Escape) {
            if (miniGuideOpen && !tileActionsOpen && !sleepTimerPickerOpen) {
                return when (event.type) {
                    KeyEventType.KeyDown -> {
                        escapePendingClose[0] = true
                        true
                    }
                    KeyEventType.KeyUp -> {
                        val pending = escapePendingClose[0]
                        escapePendingClose[0] = false
                        if (pending && !event.nativeKeyEvent.isCanceled) miniGuideOpen = false
                        true
                    }
                    else -> false
                }
            }
            return false
        }
        val warningAction = warningKeyGuard.onKeyEvent(
            keyCode = event.nativeKeyEvent.keyCode,
            isKeyDown = event.type == KeyEventType.KeyDown,
            isKeyUp = event.type == KeyEventType.KeyUp,
            isRepeat = event.nativeKeyEvent.repeatCount > 0,
            warningInteractive = sleepWarningInteractive,
        )
        when (warningAction) {
            SleepTimerWarningKeyOutcome.KeepWatching -> {
                press.cancel()
                onSleepTimerKeepWatching?.invoke()
                return true
            }
            SleepTimerWarningKeyOutcome.Consume -> {
                press.cancel()
                return true
            }
            SleepTimerWarningKeyOutcome.PassThrough -> Unit
        }
        // The mini-guide, tile-actions dialog, and sleep timer sheet handle their own keys.
        if (otherPanelOpen) return false
        if (event.key in CENTER_KEYS) {
            when (event.type) {
                KeyEventType.KeyDown -> {
                    val native = event.nativeKeyEvent
                    if (native.repeatCount == 0 && !native.isLongPress) {
                        press.job?.cancel()
                        press.longPressed = false
                        press.job =
                            scope.launch {
                                delay(longPressTimeoutMs)
                                press.longPressed = true
                                tileActionsOpen = true
                            }
                    } else if (!press.longPressed) {
                        press.job?.cancel()
                        press.job = null
                        press.longPressed = true
                        tileActionsOpen = true
                    }
                }
                KeyEventType.KeyUp -> {
                    press.job?.cancel()
                    press.job = null
                    if (press.longPressed) {
                        press.longPressed = false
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
            Key.Menu -> tileActionsOpen = true
            else -> return false
        }
        return true
    }

    val focusedChannel = tileStates.getOrNull(focused)?.channelOrNull()
    val focusedChannelId = focusedChannel?.id?.toString()
    val sleepTimerDetail = if (sleepTimerEnabled) {
        rememberSleepTimerReadout(
            state = sleepTimerState,
            nowElapsedMs = sleepTimerNowElapsedMs,
            visible = miniGuideOpen || tileActionsOpen,
        )
    } else {
        null
    }
    val openSleepTimerFromMiniGuide: () -> Unit = {
        sleepTimerOpenedFromMiniGuide = true
        sleepTimerPickerOpen = true
    }
    val onOpenSleepTimerFromMiniGuide: (() -> Unit)? = if (sleepTimerEnabled) openSleepTimerFromMiniGuide else null
    val focusedProgrammes = focusedChannel?.id?.let { programmesByChannel[it] }.orEmpty()
    val fallbackFocusedProgrammes by produceState(
        initialValue = emptyList<GuideProgrammeDto>(),
        key1 = sleepTimerPickerOpen,
        key2 = focusedChannel?.id,
        key3 = focusedProgrammes.isEmpty(),
    ) {
        val channelId = focusedChannel?.id
        value = if (sleepTimerPickerOpen && channelId != null && focusedProgrammes.isEmpty() && loadProgrammesForChannel != null) {
            loadProgrammesForChannel(channelId)
        } else {
            emptyList()
        }
    }
    val layoutToggleLabel = stringResource(
        if (fourTileLayout == MultiViewFourTileLayout.GRID_2X2) {
            R.string.multi_view_layout_switch_one_large
        } else {
            R.string.multi_view_layout_switch_grid
        },
    )
    val layoutToggleIcon =
        if (fourTileLayout == MultiViewFourTileLayout.GRID_2X2) Icons.Outlined.Dashboard else Icons.Outlined.GridView
    val makeMainLabel = stringResource(R.string.multi_view_action_make_main)
    val followedLiveLabel = stringResource(
        if (presetLoading) R.string.multi_view_sports_preset_loading else R.string.multi_view_sports_preset_followed_live,
    )

    fun addChannelAction(slot: Int): (String) -> Unit = { channelId ->
        channelId.toIntOrNull()?.let { id ->
            val name = channels.firstOrNull { it.channelId == channelId }?.name.orEmpty()
            pool.tune(slot, LiveChannel(id = id, name = name))
            onTileReplaced?.invoke(slot, id)
            pool.focus(slot)
        }
        miniGuideOpen = false
    }
    val onAddToMultiView: ((String) -> Unit)? = firstIdleSlot?.let { slot -> addChannelAction(slot) }

    val miniGuideExtraActions = buildList {
        if (canMakeMain) {
            add(
                MiniGuideAction(
                    key = "make_main",
                    label = makeMainLabel,
                    icon = Icons.Outlined.SwapHoriz,
                    testTag = MultiViewTestTags.ACTION_MAKE_MAIN,
                    onClick = {
                        makeFocusedTileMain()
                        miniGuideOpen = false
                    },
                ),
            )
        }
        if (canToggleFourTileLayout) {
            add(
                MiniGuideAction(
                    key = "layout_toggle",
                    label = layoutToggleLabel,
                    icon = layoutToggleIcon,
                    testTag = MultiViewTestTags.ACTION_LAYOUT_TOGGLE,
                    onClick = {
                        onToggleFourTileLayout?.invoke()
                        miniGuideOpen = false
                    },
                ),
            )
        }
        if (onLoadFollowedLivePreset != null) {
            add(
                MiniGuideAction(
                    key = "followed_live_preset",
                    label = followedLiveLabel,
                    icon = Icons.Filled.Star,
                    enabled = !presetLoading,
                    testTag = MultiViewTestTags.ACTION_FOLLOWED_LIVE,
                    onClick = ::applyFollowedLivePreset,
                ),
            )
        }
    }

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
                key(slot) {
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
        }
        val statusNotice = when {
            presetLoading -> stringResource(R.string.multi_view_sports_preset_loading)
            noticeRes != null -> stringResource(noticeRes!!)
            else -> null
        }
        if (statusNotice != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp)
                    .clip(LiveTvShapes.PillShape)
                    .background(LiveTvColors.Smoke)
                    .border(1.dp, LiveTvColors.PanelStroke, LiveTvShapes.PillShape)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(
                    text = statusNotice,
                    style = LiveTvType.optionRow(),
                    color = LiveTvColors.Paper,
                )
            }
        }
        if (sleepWarningVisible) {
            (sleepTimerState as? LiveSleepTimerState.Running)?.let { runningSleepTimer ->
                LiveSleepTimerWarningBanner(
                    state = runningSleepTimer,
                    nowElapsedMs = sleepTimerNowElapsedMs,
                    showKeepWatchingHint = !otherPanelOpen,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = if (statusNotice != null) 76.dp else 24.dp),
                )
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
                        onTileReplaced?.invoke(focused, id)
                    }
                    miniGuideOpen = false
                },
                onSelectGroup = onSelectGroup,
                onClose = { miniGuideOpen = false },
                onAddToMultiView = onAddToMultiView,
                onOpenSleepTimer = onOpenSleepTimerFromMiniGuide,
                sleepTimerDetail = sleepTimerDetail,
                sleepTimerFocusTick = sleepTimerFocusTick,
                extraActions = miniGuideExtraActions,
                nowUtcMs = nowUtcMs ?: wallNowMs,
                keepOpen = sleepTimerPickerOpen,
            )
        }
        if (tileActionsOpen) {
            val tileTitle = focusedChannel?.name?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.multi_view_tile_fallback_title, focused + 1)
            val changeChannelLabel = stringResource(R.string.multi_view_action_change_channel)
            val fullscreenLabel = stringResource(R.string.multi_view_action_fullscreen)
            val removeTileLabel = stringResource(R.string.multi_view_action_remove_tile)
            val sleepTimerLabel = stringResource(R.string.livetv_sleep_timer)
            val options = buildList {
                if (canMakeMain) {
                    add(
                        LiveTvDialogOption(
                            key = "make_main",
                            title = makeMainLabel,
                            icon = Icons.Outlined.SwapHoriz,
                            testTag = MultiViewTestTags.ACTION_MAKE_MAIN,
                            onClick = {
                                makeFocusedTileMain()
                                tileActionsOpen = false
                            },
                        ),
                    )
                }
                if (canToggleFourTileLayout) {
                    add(
                        LiveTvDialogOption(
                            key = "layout_toggle",
                            title = layoutToggleLabel,
                            icon = layoutToggleIcon,
                            testTag = MultiViewTestTags.ACTION_LAYOUT_TOGGLE,
                            onClick = {
                                onToggleFourTileLayout?.invoke()
                                tileActionsOpen = false
                            },
                        ),
                    )
                }
                if (onLoadFollowedLivePreset != null) {
                    add(
                        LiveTvDialogOption(
                            key = "followed_live_preset",
                            title = followedLiveLabel,
                            icon = Icons.Filled.Star,
                            enabled = !presetLoading,
                            testTag = MultiViewTestTags.ACTION_FOLLOWED_LIVE,
                            onClick = ::applyFollowedLivePreset,
                        ),
                    )
                }
                if (sleepTimerEnabled) {
                    add(
                        LiveTvDialogOption(
                            key = "sleep_timer",
                            title = sleepTimerLabel,
                            subtitle = sleepTimerDetail,
                            icon = Icons.Rounded.Bedtime,
                            testTag = MultiViewTestTags.ACTION_SLEEP_TIMER,
                            onClick = {
                                tileActionsOpen = false
                                sleepTimerOpenedFromTileActions = true
                                sleepTimerPickerOpen = true
                            },
                        ),
                    )
                }
                add(
                    LiveTvDialogOption(
                        key = "change_channel",
                        title = changeChannelLabel,
                        icon = Icons.Outlined.Tv,
                        onClick = {
                            tileActionsOpen = false
                            miniGuideOpen = true
                        },
                    ),
                )
                add(
                    LiveTvDialogOption(
                        key = "fullscreen",
                        title = fullscreenLabel,
                        icon = Icons.Outlined.Fullscreen,
                        onClick = {
                            tileActionsOpen = false
                            onFullscreen(focused)
                        },
                    ),
                )
                add(
                    LiveTvDialogOption(
                        key = "remove_tile",
                        title = removeTileLabel,
                        icon = Icons.Outlined.Close,
                        onClick = {
                            tileActionsOpen = false
                            removeTile(focused)
                        },
                    ),
                )
            }
            LiveTvOptionDialog(
                title = tileTitle,
                eyebrow = stringResource(R.string.multi_view_tile_actions_eyebrow),
                options = options,
                initialFocusKey = tileActionsInitialFocusKey,
                onDismiss = { tileActionsOpen = false },
            )
        }
        if (sleepTimerPickerOpen && sleepTimerEnabled) {
            val effectiveProgrammes =
                if (focusedProgrammes.isNotEmpty()) focusedProgrammes else fallbackFocusedProgrammes
            val watchedProgramme = focusedChannel?.let { resolveWatchedProgramme?.invoke(effectiveProgrammes) }
            LiveSleepTimerPickerDialog(
                state = sleepTimerState,
                watchedProgramme = watchedProgramme,
                onTurnOff = { onSleepTimerTurnOff?.invoke() },
                onChooseMinutes = { minutes -> onSleepTimerChooseMinutes?.invoke(minutes) },
                onChooseEndOfProgramme = { programme ->
                    focusedChannel?.id?.let { channelId ->
                        onSleepTimerChooseEndOfProgramme?.invoke(channelId, programme, focused)
                    }
                },
                onDismiss = ::closeSleepTimerPicker,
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
            val keepScreenOn =
                state is MultiViewTileState.Playing ||
                    state is MultiViewTileState.Tuning ||
                    state is MultiViewTileState.Retrying
            AndroidView(
                factory = { context -> PlayerView(context).apply { useController = false } },
                update = { playerView ->
                    playerView.player = player
                    playerView.keepScreenOn = keepScreenOn
                },
                onRelease = { playerView ->
                    playerView.keepScreenOn = false
                    playerView.player = null
                },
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
        is MultiViewTileState.Failed -> when (val kind = state.kind) {
            is LiveErrorKind.StreamLimit -> when (streamLimitReason(kind.reason)) {
                StreamLimitReason.USER_LIMIT -> R.string.livetv_player_stream_limit_user
                StreamLimitReason.GLOBAL_LIMIT -> R.string.livetv_player_stream_limit_global
                StreamLimitReason.GROUP_LIMIT -> R.string.livetv_player_stream_limit_group
                StreamLimitReason.OTHER -> R.string.livetv_player_stream_limit_other
            }
            LiveErrorKind.NotEnabled -> R.string.livetv_player_not_enabled
            LiveErrorKind.ChannelHidden -> R.string.livetv_player_channel_hidden
            LiveErrorKind.UpstreamUnavailable,
            LiveErrorKind.StreamUnauthorized,
            is LiveErrorKind.Unexpected -> R.string.multi_view_tile_failed
        }
        MultiViewTileState.NotEnoughDecoders -> R.string.multi_view_tile_no_decoder
        MultiViewTileState.Idle, is MultiViewTileState.Playing -> null
    }
