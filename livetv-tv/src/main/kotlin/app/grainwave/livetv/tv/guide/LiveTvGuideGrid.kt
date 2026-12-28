// SPDX-License-Identifier: AGPL-3.0-or-later
// Portions adapted from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.tv.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.recordings.hasScheduledRecordingFor
import app.grainwave.livetv.reminders.hasReminderFor
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.tv.GuideUiState
import app.grainwave.livetv.tv.alignToThirtyMinutesUtcMs
import app.grainwave.livetv.tv.liveRailTrace
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import coil3.compose.AsyncImage

/** Extra vertical headroom above measured 2-line cell text so scaled fonts do not clip. */
private val GUIDE_ROW_TEXT_HEADROOM: Dp = 2.dp

/** Space kept left of a focused cell when the shared lane scrolls to bring it into view. */
private val GUIDE_LANE_LEAD: Dp = 24.dp

/** Opacity for channel column chrome when sports-only is active and the channel has no sports in window. */
private const val GUIDE_CHANNEL_DIMMED_ALPHA = 0.42f

/** Frames to wait for a freshly composed cell to attach before giving up on focusing it. */
private const val FOCUS_ATTACH_MAX_FRAMES = 120

/**
 * Stateless channel-by-time EPG grid for the TV guide.
 *
 * Everything the grid shows comes from [state] and [nowUtcMs]; it keeps only UI-local state
 * (scroll positions, focus requesters, the one-time initial focus). Each channel is a row with a
 * fixed 220dp channel column and a programme lane. All lanes share one horizontal scroll state, so
 * the time axis stays aligned across rows.
 *
 * D-pad: left/right steps between programmes in the row, up/down keeps the time anchor, and Left
 * on the first programme hands focus back to the group rail. OK tunes a programme that is airing
 * now (or past, or a "No data" cell), and OK on a future programme calls [onRequestReminder].
 * Focus that reaches a programme outside the visible window calls [onWindowFollow] so the caller
 * can move the window to it.
 *
 * @param focusActive when false the grid does not steal focus (the group rail or a sheet has it).
 * @param lanesScroll the horizontal scroll shared with [GuideHeader]; the header's ruler reads the
 * same value, so the two stay aligned. The caller creates it once per guide screen.
 * @param entryFocusRequester attached to the cell that focus entering the guide should land on: the
 * cell the user last focused, or the first row's now cell before the initial now-cell focus runs.
 * The caller requests it from its own focus-entry hook. Null leaves cells on their own requesters.
 * @param entryFocusAllowed true while the guide holds focus outside the grid (on its toolbar, say)
 * and the user has not pressed a D-pad key since the screen was entered. Then the grid moves focus
 * onto the entry cell as soon as that cell exists, so a focus-entry request that ran before the data
 * loaded is not lost. False (the default) never moves focus on its own.
 */
@Composable
fun LiveTvGuideGrid(
    state: GuideUiState,
    nowUtcMs: Long,
    onMoveFocus: (row: Int, column: Int) -> Unit,
    onWindowFollow: (windowStartUtcMs: Long) -> Unit,
    // Focuses the programme airing at nowMs on the row, read from the state machine's own list; returns the column.
    onFocusAiringProgramme: (row: Int, nowMs: Long) -> Int?,
    // Called once when the first row is placed (same instant as the guide_first_paint mark):
    // releases the local source's deferred full-catalog load. Default keeps previews working.
    onFirstPaint: () -> Unit = {},
    onTune: (LiveChannelEntity) -> Unit,
    onRequestReminder: (LiveChannelEntity, GuideProgrammeDto) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    modifier: Modifier = Modifier,
    focusActive: Boolean = true,
    lanesScroll: ScrollState = rememberScrollState(),
    railFocusRequester: FocusRequester = FocusRequester.Default,
    entryFocusRequester: FocusRequester? = null,
    entryFocusAllowed: Boolean = false,
    reminderKeys: Set<String> = emptySet(),
    scheduledRecordingKeys: Set<String> = emptySet(),
    guideLook: ResolvedGuideLook = ResolvedGuideLook.Default,
    followedTeams: List<FollowedTeam> = emptyList(),
    focusRequestToken: Int = 0,
    externalFocusActive: Boolean = false,
    expectInitialGridFocus: Boolean = false,
) {
    val channels = state.channels
    val currentOnFirstPaint by rememberUpdatedState(onFirstPaint)
    val windowStart = state.windowStartUtcMs
    val windowEnd = state.windowEndUtcMs
    val density = LocalDensity.current
    val initialListRow = remember {
        if (state.focusPlaced) (state.focusedPosition.row - 2).coerceAtLeast(0) else 0
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialListRow)
    val requesters = remember { HashMap<String, FocusRequester>() }
    val paintMarked = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val usableMarked = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val contentMarked = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    // Channel logos stay uncomposed until the first content frame has placed its rows: the first
    // AsyncImage in the process initialises the image loader on the main thread, and that cost
    // belongs after first paint, not inside it. Logos are placeholders until they load anyway.
    var logosReady by remember { mutableStateOf(false) }
    LaunchedEffect(channels.isNotEmpty()) {
        if (channels.isEmpty()) return@LaunchedEffect
        if (contentMarked.compareAndSet(false, true)) LivePerf.mark("guide_grid_first_content")
        withFrameNanos { }
        logosReady = true
    }
    var gridWidthPx by remember { mutableIntStateOf(0) }
    val channelColumnPx = with(density) { GUIDE_CHANNEL_COLUMN_WIDTH.roundToPx() }

    val focusedRow = state.focusedPosition.row
    val focusedColumn = state.focusedPosition.column
    val focusedChannel = channels.getOrNull(focusedRow)
    val focusedProgrammes = focusedChannel?.let { state.programmesFor(it) }.orEmpty()
    val focusedRowCells = remember(focusedProgrammes, windowStart, windowEnd) {
        buildGuideCells(focusedProgrammes, windowStart, windowEnd)
    }
    val focusedCell = focusedRowCells.firstOrNull { it.column == focusedColumn }
    val effectiveFocusedCell = focusedCell ?: focusedRowCells.firstOrNull()
    val focusedKeys = remember(focusedChannel?.channelId, focusedProgrammes) {
        focusedChannel?.let { guideCellKeys(it.channelId, focusedProgrammes) }.orEmpty()
    }
    val focusedKey = focusedChannel?.let { channel ->
        effectiveFocusedCell?.let { cell ->
            if (cell.programme == null) guidePlaceholderKey(channel.channelId) else focusedKeys[cell.column]
        }
    }
    val currentCell by rememberUpdatedState(effectiveFocusedCell)
    // Set by the initial now move, until the state's cell takes focus or the user presses a D-pad key in the
    // grid. Until then, a focus event on another cell is the default focus landing, not the user.
    var initialNowPending by remember { mutableStateOf(false) }
    val currentInitialNowPending by rememberUpdatedState(initialNowPending)
    // Set when returning to a previously placed channel cell so stray default focus on row 0 cannot overwrite it.
    var awaitTargetFocus by remember { mutableStateOf(state.focusPlaced && expectInitialGridFocus) }
    val currentAwaitTargetFocus by rememberUpdatedState(awaitTargetFocus)
    LaunchedEffect(expectInitialGridFocus) {
        if (!expectInitialGridFocus) awaitTargetFocus = false
    }
    // Tracks whether focus belongs to the grid (surviving a 1-2 frame cell replacement on data loads,
    // cleared immediately when focus leaves to toolbar/rail/top bar).
    var gridHasFocus by remember { mutableStateOf(false) }
    var gridOwnsFocus by remember { mutableStateOf(false) }
    val currentGridHasFocus by rememberUpdatedState(gridHasFocus)
    val currentGridOwnsFocus by rememberUpdatedState(gridOwnsFocus)
    val currentEntryAllowed by rememberUpdatedState(entryFocusAllowed)
    val currentFocusActive by rememberUpdatedState(focusActive)
    val currentExternalFocusActive by rememberUpdatedState(externalFocusActive)
    LaunchedEffect(focusActive, externalFocusActive) {
        if (!focusActive || externalFocusActive) gridOwnsFocus = false
    }
    LaunchedEffect(gridHasFocus) {
        if (gridHasFocus) {
            gridOwnsFocus = true
        } else if (gridOwnsFocus) {
            withFrameNanos { }
            withFrameNanos { }
            if (!currentGridHasFocus) gridOwnsFocus = false
        }
    }
    LaunchedEffect(Unit) { liveRailTrace { "guideGrid open nowUtcMs=$nowUtcMs" } }
    LaunchedEffect(focusedRow, focusedColumn) { liveRailTrace { "stateColumn row=$focusedRow column=$focusedColumn" } }

    val currentNowUtcMs by rememberUpdatedState(nowUtcMs)
    val currentOnMoveFocus by rememberUpdatedState(onMoveFocus)
    val currentOnWindowFollow by rememberUpdatedState(onWindowFollow)
    val currentOnTune by rememberUpdatedState(onTune)
    val currentOnRequestReminder by rememberUpdatedState(onRequestReminder)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentChannels by rememberUpdatedState(channels)
    val currentState by rememberUpdatedState(state)
    val currentWindowStart by rememberUpdatedState(windowStart)
    val currentWindowEnd by rememberUpdatedState(windowEnd)
    val currentFocusedKey by rememberUpdatedState(focusedKey)

    fun programmesAt(row: Int): List<GuideProgrammeDto> =
        currentChannels.getOrNull(row)?.let { currentState.programmesFor(it) }.orEmpty()

    fun moveTo(row: Int, column: Int) {
        currentOnMoveFocus(row, column)
        val programme = programmesAt(row).getOrNull(column) ?: return
        val start = parseGuideInstantMs(programme.start) ?: return
        val end = parseGuideInstantMs(programme.end) ?: return
        if (end <= currentWindowStart || start >= currentWindowEnd) {
            currentOnWindowFollow(alignToThirtyMinutesUtcMs(start))
        }
    }

    fun moveRow(row: Int, anchorMs: Long) {
        val anchor = anchorMs.coerceIn(currentWindowStart, currentWindowEnd - 1)
        moveTo(row, guideColumnForTime(programmesAt(row), anchor))
    }

    // Focus landing on a cell: the grid's own request, the default focus search, or a pointer. While the
    // initial now move is pending, a focus event on another cell is the default focus landing on the first
    // cell before the move took effect, so it must not move the state back to that cell. The move is done
    // when the state's focused programme takes focus. Cells are compared by programme key, not column, so a
    // window merge that re-indexes columns cannot make the grid match or move to a stale position.
    fun onCellFocused(row: Int, column: Int, key: String) {
        if (usableMarked.compareAndSet(false, true)) LivePerf.mark("guide_usable")
        val stateKey = currentFocusedKey
        val pendingNow = currentInitialNowPending
        val awaitingTarget = currentAwaitTargetFocus
        liveRailTrace {
            "cellFocus row=$row column=$column key=$key pendingNow=$pendingNow awaitingTarget=$awaitingTarget stateKey=$stateKey"
        }
        if (pendingNow || awaitingTarget) {
            if (key == stateKey) {
                initialNowPending = false
                awaitTargetFocus = false
            } else {
                liveRailTrace { "cellFocus ignored row=$row column=$column pendingNow=$pendingNow awaitingTarget=$awaitingTarget" }
            }
            return
        }
        if (key != stateKey) moveTo(row, column)
    }

    fun onStep(row: Int, column: Int, step: GuideStep, anchorMs: Long): Boolean {
        initialNowPending = false
        awaitTargetFocus = false
        return when (step) {
            GuideStep.Left -> if (column > 0) {
                moveTo(row, column - 1)
                true
            } else {
                gridOwnsFocus = false
                false
            }
            GuideStep.Right -> {
                if (column < programmesAt(row).lastIndex) moveTo(row, column + 1)
                true
            }
            // Row 0 has nothing above it in the grid: returning false lets the focus search reach the toolbar.
            GuideStep.Up -> if (row > 0) {
                moveRow(row - 1, anchorMs)
                true
            } else {
                gridOwnsFocus = false
                false
            }
            GuideStep.Down -> {
                if (row < currentChannels.lastIndex) moveRow(row + 1, anchorMs)
                true
            }
        }
    }

    val stableOnStep = remember {
        { r: Int, c: Int, step: GuideStep, anchorMs: Long -> onStep(r, c, step, anchorMs) }
    }
    val stableOnFocusCell = remember {
        { r: Int, c: Int, key: String -> onCellFocused(r, c, key) }
    }
    val stableOnTune = remember {
        { ch: LiveChannelEntity -> currentOnTune(ch) }
    }
    val stableOnRequestReminder = remember {
        { ch: LiveChannelEntity, prog: GuideProgrammeDto -> currentOnRequestReminder(ch, prog) }
    }
    val stableOnLongPress = remember {
        { ch: LiveChannelEntity, prog: GuideProgrammeDto? -> currentOnLongPress(ch, prog) }
    }
    val stableOnRowPlaced = remember {
        {
            if (paintMarked.compareAndSet(false, true)) {
                LivePerf.mark("guide_first_paint")
                currentOnFirstPaint()
            }
        }
    }

    // One-time initial focus: a fresh grid lands on the programme airing now. When the state machine
    // already placed focus (e.g. returning from fullscreen player), start settled so frame 1 attaches
    // the entry requester directly to the focused channel instead of row 0.
    var initialNowFocusDone by remember { mutableStateOf(state.focusPlaced) }
    val initialFocusSettled = initialNowFocusDone || state.focusPlaced
    LaunchedEffect(channels.isNotEmpty(), state.programmesByChannel, state.focusPlaced) {
        if (state.focusPlaced) {
            initialNowFocusDone = true
            return@LaunchedEffect
        }
        if (initialNowFocusDone || channels.isEmpty()) return@LaunchedEffect
        // Nothing airing in the cached snapshot yet: wait for the next programme load.
        if (guideAiringColumn(programmesAt(0), nowUtcMs) == null) return@LaunchedEffect
        initialNowFocusDone = true
        val column = onFocusAiringProgramme(0, nowUtcMs)
        liveRailTrace { "initialNow atomic row=0 column=$column" }
        if (column != null && column != 0) initialNowPending = true
    }

    // Where focus entering the guide lands. Until initial focus is settled, that is the first row's
    // airing cell (falling back to its first visible cell when row 0 has no airing programme); after
    // it, the cell the user or returnToChannel focused.
    val row0Programmes = channels.firstOrNull()?.let { state.programmesFor(it) }.orEmpty()
    val row0AiringColumn = guideAiringColumn(row0Programmes, nowUtcMs)
    val row0FallbackColumn = remember(row0Programmes, windowStart, windowEnd) {
        buildGuideCells(row0Programmes, windowStart, windowEnd).firstOrNull()?.column
    }
    val entryIsFocused = initialFocusSettled && effectiveFocusedCell != null
    val entryRow = if (entryIsFocused) focusedRow else 0
    val entryColumn = if (initialFocusSettled && effectiveFocusedCell != null) {
        effectiveFocusedCell.column
    } else {
        row0AiringColumn ?: row0FallbackColumn
    }

    // Focus entering the guide can run before the data is loaded. Then no entry cell is composed, the
    // entry request is refused, and the default focus search lands on the toolbar. Once the entry cell
    // exists, this moves focus onto it, but only while the guide holds focus outside the grid and the
    // user has not pressed a D-pad key (entryFocusAllowed). It keys on the cell's availability and on
    // entryFocusAllowed, so it restarts when the guide gains focus after the data loaded, and stops as
    // soon as the grid holds focus on a settled target, the rail or a sheet takes it, or the request lands.
    // While the initial now move or target-channel return is pending, the grid holding focus is not enough:
    // the focus may be on the default first cell, so the claim keeps asking for the entry cell.
    val entryReady = entryFocusRequester != null && channels.isNotEmpty() && entryColumn != null
    LaunchedEffect(entryReady, entryFocusAllowed) {
        if (!entryReady || !entryFocusAllowed) return@LaunchedEffect
        val requester = entryFocusRequester ?: return@LaunchedEffect
        requestFocusWhenAttached(
            traceLabel = "gridEntry",
            stopWhen = {
                !currentEntryAllowed ||
                    (currentGridHasFocus && !currentInitialNowPending && !currentAwaitTargetFocus) ||
                    !currentFocusActive
            },
        ) { requester }
    }
    LaunchedEffect(entryRow, entryColumn) { liveRailTrace { "entryAttach row=$entryRow column=$entryColumn" } }

    // Keep the focused row and cell in view, then move real focus onto it only when the grid owns focus,
    // an explicit focus transfer was requested (closing a dialog/rail), or the grid is used standalone.
    var handledFocusRequestToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(focusActive, focusedRow, focusedKey, windowStart, focusRequestToken) {
        val key = focusedKey ?: return@LaunchedEffect
        val hasExplicitRequest = focusRequestToken > handledFocusRequestToken

        val layoutInfo = listState.layoutInfo
        val visible = layoutInfo.visibleItemsInfo
        val firstVisible = visible.firstOrNull()
        val lastVisible = visible.lastOrNull()
        if (firstVisible == null || lastVisible == null) {
            listState.animateScrollToItem(focusedRow)
        } else {
            val rowPx = firstVisible.size.coerceAtLeast(1)
            val viewportStart = layoutInfo.viewportStartOffset
            val viewportEnd = layoutInfo.viewportEndOffset
            val viewportHeight = (viewportEnd - viewportStart).coerceAtLeast(rowPx)
            when {
                focusedRow == lastVisible.index + 1 -> {
                    val needed = (lastVisible.offset + lastVisible.size + rowPx) - viewportEnd
                    if (needed > 0) listState.animateScrollBy(needed.toFloat())
                }
                focusedRow > lastVisible.index + 1 -> {
                    val rowsPerPage = (viewportHeight / rowPx).coerceAtLeast(1)
                    listState.animateScrollToItem((focusedRow - rowsPerPage + 1).coerceAtLeast(0))
                    val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == focusedRow }
                    if (target == null) {
                        listState.animateScrollToItem(focusedRow)
                    } else if (target.offset + target.size > viewportEnd) {
                        listState.animateScrollBy((target.offset + target.size - viewportEnd).toFloat())
                    }
                }
                focusedRow == firstVisible.index - 1 -> {
                    val needed = (firstVisible.offset - rowPx) - viewportStart
                    if (needed < 0) listState.animateScrollBy(needed.toFloat())
                }
                focusedRow < firstVisible.index - 1 -> {
                    listState.animateScrollToItem(focusedRow)
                }
                else -> {
                    val target = visible.firstOrNull { it.index == focusedRow }
                    if (target != null) {
                        if (target.offset < viewportStart) {
                            listState.animateScrollBy((target.offset - viewportStart).toFloat())
                        } else if (target.offset + target.size > viewportEnd) {
                            listState.animateScrollBy((target.offset + target.size - viewportEnd).toFloat())
                        }
                    }
                }
            }
        }

        val cell = currentCell
        val viewportPx = gridWidthPx - channelColumnPx
        if (cell != null && viewportPx > 0) {
            val leftPx = with(density) { cell.offset.roundToPx() }
            val rightPx = with(density) { (cell.offset + cell.width).roundToPx() }
            val leadPx = with(density) { GUIDE_LANE_LEAD.roundToPx() }
            val current = lanesScroll.value
            if (leftPx < current || rightPx > current + viewportPx) {
                lanesScroll.animateScrollTo((leftPx - leadPx).coerceAtLeast(0))
            }
        }

        if (!focusActive) return@LaunchedEffect
        val standalone = entryFocusRequester == null
        val shouldFocus = standalone || hasExplicitRequest || (currentGridOwnsFocus && !currentExternalFocusActive)
        if (!shouldFocus) return@LaunchedEffect
        if (hasExplicitRequest) {
            handledFocusRequestToken = focusRequestToken
            // Let any closing Dialog window finish releasing focus before requesting it here.
            withFrameNanos { }
        }
        liveRailTrace { "gridFocus target row=$focusedRow column=$focusedColumn key=$key explicit=$hasExplicitRequest" }
        requestFocusWhenAttached(
            traceLabel = "gridFocus",
            stopWhen = {
                !currentFocusActive ||
                    (!standalone && !hasExplicitRequest && currentExternalFocusActive)
            },
        ) { requesters[key] }
    }

    val laneWidth = guideDurationDp(state.windowDurationMs)
    val textMeasurer = rememberTextMeasurer()
    val densitySpec = guideLook.density
    val baseTitleStyle = LiveTvType.optionRow()
    val baseTimeStyle = LiveTvType.time()
    val titleStyle = remember(baseTitleStyle, densitySpec) {
        baseTitleStyle.copy(
            fontSize = densitySpec.titleFontSize,
            lineHeight = densitySpec.titleLineHeight,
        )
    }
    val timeStyle = remember(baseTimeStyle, densitySpec) {
        baseTimeStyle.copy(
            fontSize = densitySpec.timeFontSize,
            lineHeight = densitySpec.timeLineHeight,
        )
    }
    val rowHeight = remember(textMeasurer, density, titleStyle, timeStyle, densitySpec) {
        val titleHeightPx = textMeasurer.measure("Ag", style = titleStyle, maxLines = 1).size.height
        val secondaryHeightPx = textMeasurer.measure("Ag", style = timeStyle, maxLines = 1).size.height
        val measuredTextDp = with(density) { (titleHeightPx + secondaryHeightPx).toDp() }
        val cellChromeDp = (densitySpec.cellVerticalGap + densitySpec.textPaddingV) * 2
        maxOf(densitySpec.minRowHeight, measuredTextDp + cellChromeDp + GUIDE_ROW_TEXT_HEADROOM)
    }

    val rowKeys = remember(channels) {
        val seen = HashMap<String, Int>(channels.size)
        channels.map { ch ->
            val count = seen.getOrDefault(ch.channelId, 0)
            seen[ch.channelId] = count + 1
            if (count == 0) ch.channelId else "${ch.channelId}#$count"
        }
    }

    Box(
        modifier = modifier
            .focusProperties {
                onEnter = {
                    if (!currentGridHasFocus && !currentInitialNowPending && !currentAwaitTargetFocus) {
                        currentFocusedKey?.let { key ->
                            runCatching { requesters[key]?.requestFocus() }
                        }
                    }
                }
            }
            .focusGroup()
            .fillMaxSize()
            .background(guideLook.theme.surface)
            .onSizeChanged { gridWidthPx = it.width }
            .onFocusChanged { gridHasFocus = it.hasFocus }
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Back) {
                    gridOwnsFocus = false
                }
                false
            },
    ) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(
                count = channels.size,
                key = { index -> rowKeys[index] },
                contentType = { "guideRow" },
            ) { row ->
                val channel = channels[row]
                GuideGridRow(
                    rowIndex = row,
                    channel = channel,
                    showLogo = logosReady,
                    programmes = state.programmesFor(channel),
                    windowStartUtcMs = windowStart,
                    windowEndUtcMs = windowEnd,
                    laneWidth = laneWidth,
                    rowHeight = rowHeight,
                    nowUtcMsProvider = { currentNowUtcMs },
                    lanesScroll = lanesScroll,
                    requesters = requesters,
                    onStep = stableOnStep,
                    onFocusCell = stableOnFocusCell,
                    onTune = stableOnTune,
                    onRequestReminder = stableOnRequestReminder,
                    onLongPress = stableOnLongPress,
                    railFocusRequester = railFocusRequester,
                    entryColumn = if (row == entryRow) entryColumn else null,
                    entryFocusRequester = entryFocusRequester,
                    reminderKeys = reminderKeys,
                    scheduledRecordingKeys = scheduledRecordingKeys,
                    guideLook = guideLook,
                    followedTeams = followedTeams,
                    titleStyle = titleStyle,
                    timeStyle = timeStyle,
                    onRowPlaced = stableOnRowPlaced,
                )
            }
        }
    }
}

@Composable
private fun GuideGridRow(
    rowIndex: Int,
    channel: LiveChannelEntity,
    showLogo: Boolean,
    programmes: List<GuideProgrammeDto>,
    windowStartUtcMs: Long,
    windowEndUtcMs: Long,
    laneWidth: Dp,
    rowHeight: Dp,
    nowUtcMsProvider: () -> Long,
    lanesScroll: ScrollState,
    requesters: MutableMap<String, FocusRequester>,
    onStep: (row: Int, column: Int, step: GuideStep, anchorMs: Long) -> Boolean,
    onFocusCell: (row: Int, column: Int, key: String) -> Unit,
    onTune: (LiveChannelEntity) -> Unit,
    onRequestReminder: (LiveChannelEntity, GuideProgrammeDto) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    railFocusRequester: FocusRequester,
    entryColumn: Int?,
    entryFocusRequester: FocusRequester?,
    reminderKeys: Set<String>,
    scheduledRecordingKeys: Set<String>,
    guideLook: ResolvedGuideLook,
    followedTeams: List<FollowedTeam>,
    titleStyle: TextStyle,
    timeStyle: TextStyle,
    onRowPlaced: () -> Unit,
) {
    val baseCells = remember(programmes, windowStartUtcMs, windowEndUtcMs) {
        buildGuideCells(programmes, windowStartUtcMs, windowEndUtcMs)
    }
    val cells = remember(baseCells, channel.name, guideLook, followedTeams) {
        applyGuideCustomization(baseCells, channel.name, guideLook, followedTeams)
    }
    val keys = remember(channel.channelId, programmes) { guideCellKeys(channel.channelId, programmes) }
    val dimChannelColumn = remember(cells, guideLook.customization.sportsOnly) {
        guideLook.customization.sportsOnly &&
            cells.any { it.programme != null } &&
            cells.none { it.matchesFilters }
    }
    val currentOnStep by rememberUpdatedState(onStep)
    val currentOnFocusCell by rememberUpdatedState(onFocusCell)
    val currentOnTune by rememberUpdatedState(onTune)
    val currentOnRequestReminder by rememberUpdatedState(onRequestReminder)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val rowPlacedModifier = remember(onRowPlaced) {
        Modifier.onGloballyPositioned { onRowPlaced() }
    }
    Row(modifier = Modifier.fillMaxWidth().height(rowHeight).then(rowPlacedModifier)) {
        GuideChannelColumn(
            channel = channel,
            showLogo = showLogo,
            guideLook = guideLook,
            titleStyle = titleStyle,
            timeStyle = timeStyle,
            dimmed = dimChannelColumn,
        )
        Box(modifier = Modifier.weight(1f).fillMaxHeight().horizontalScroll(lanesScroll)) {
            Box(modifier = Modifier.width(laneWidth).fillMaxHeight()) {
                cells.forEach { cell ->
                    // Only the true start of the row (column 0) exits Left to the group rail. When column > 0 is
                    // the leftmost drawn cell, earlier programmes exist off-window and Left steps back to them.
                    val isLeftmost = cell.column == 0
                    val cellKey = if (cell.programme == null) {
                        guidePlaceholderKey(channel.channelId)
                    } else {
                        keys[cell.column]
                    }
                    // Keyed by programme, not by drawn position: a window merge that inserts an earlier programme
                    // shifts every later cell's column, and focus must stay on the same programme's node.
                    key(cellKey) {
                        val cellProgramme = cell.programme
                        val hasReminder = remember(reminderKeys, cellKey) {
                            cellProgramme != null &&
                                reminderKeys.hasReminderFor(channel.channelId, cellProgramme.id, cell.startMs)
                        }
                        val hasRecording = remember(scheduledRecordingKeys, cellKey) {
                            cellProgramme != null &&
                                scheduledRecordingKeys.hasScheduledRecordingFor(
                                    channel.channelId,
                                    cell.startMs,
                                    cell.endMs,
                                )
                        }
                        val airing by remember(cellProgramme, cell.startMs, cell.endMs) {
                            derivedStateOf {
                                cellProgramme != null && nowUtcMsProvider() in cell.startMs until cell.endMs
                            }
                        }
                        val past by remember(cellProgramme, cell.endMs) {
                            derivedStateOf {
                                cellProgramme != null && cell.endMs <= nowUtcMsProvider()
                            }
                        }
                        val progress by remember(cellProgramme, cell.startMs, cell.endMs) {
                            derivedStateOf {
                                val now = nowUtcMsProvider()
                                if (cellProgramme != null && now in cell.startMs until cell.endMs) {
                                    guideElapsedFraction(cell.startMs, cell.endMs, now)
                                } else {
                                    null
                                }
                            }
                        }
                        val cellOnKey = remember(rowIndex, cell.column, cell.startMs) {
                            { step: GuideStep ->
                                currentOnStep(rowIndex, cell.column, step, cell.startMs)
                            }
                        }
                        val cellOnFocused = remember(rowIndex, cell.column, cellKey) {
                            { currentOnFocusCell(rowIndex, cell.column, cellKey) }
                        }
                        val cellOnTune = remember(channel) {
                            { currentOnTune(channel) }
                        }
                        val cellOnRequestReminder = remember(channel) {
                            { programme: GuideProgrammeDto -> currentOnRequestReminder(channel, programme) }
                        }
                        val cellOnLongPress = remember(channel, cellProgramme) {
                            { currentOnLongPress(channel, cellProgramme) }
                        }
                        GuideGridCell(
                            rowIndex = rowIndex,
                            channel = channel,
                            cell = cell,
                            cellKey = cellKey,
                            airing = airing,
                            past = past,
                            progress = progress,
                            requesters = requesters,
                            hasReminder = hasReminder,
                            hasRecording = hasRecording,
                            entryFocusRequester = entryFocusRequester.takeIf { cell.column == entryColumn },
                            guideLook = guideLook,
                            titleTextStyle = titleStyle,
                            timeTextStyle = timeStyle,
                            modifier = Modifier
                                .offset(x = cell.offset)
                                .width(cell.width)
                                .fillMaxHeight()
                                // Left from column 0 (true start of the guide) goes to the group rail; every other
                                // cell keeps the default left focus search (FocusRequester.Default means "no
                                // override"). The modifier stays unconditional on purpose: an `if` inside a
                                // modifier expression puts the compiler's memoization slots for this lambda
                                // behind a condition, and the leftmost drawn cell changes when a guide window
                                // merge inserts earlier programmes, after which the rest of the group reads
                                // shifted slots.
                                .focusProperties {
                                    left = if (isLeftmost) railFocusRequester else FocusRequester.Default
                                },
                            // Returning false hands Left to the focus search, which follows `left` above.
                            onKey = cellOnKey,
                            onFocused = cellOnFocused,
                            onTune = cellOnTune,
                            onRequestReminder = cellOnRequestReminder,
                            onLongPress = cellOnLongPress,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideChannelColumn(
    channel: LiveChannelEntity,
    showLogo: Boolean,
    guideLook: ResolvedGuideLook,
    titleStyle: TextStyle,
    timeStyle: TextStyle,
    dimmed: Boolean,
) {
    Row(
        modifier = Modifier
            .width(GUIDE_CHANNEL_COLUMN_WIDTH)
            .fillMaxHeight()
            .alpha(if (dimmed) GUIDE_CHANNEL_DIMMED_ALPHA else 1f)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = channel.displayNumber,
            style = timeStyle,
            color = LiveTvColors.SecondaryText,
            maxLines = 1,
            modifier = Modifier.width(40.dp),
        )
        Box(
            modifier = Modifier
                .size(guideLook.density.logoSize)
                .clip(LiveTvShapes.CellShape)
                .background(guideLook.theme.channelLogoFill)
                .border(1.dp, guideLook.theme.channelLogoBorder, LiveTvShapes.CellShape)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (showLogo && !channel.logoUrl.isNullOrBlank()) {
                AsyncImage(
                    model = channel.logoUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = channel.name,
            style = titleStyle,
            fontWeight = FontWeight.SemiBold,
            color = LiveTvColors.Paper,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Attempts logged for a labelled focus request; later refusals are not logged, the outcome always is. */
private const val FOCUS_TRACE_ATTEMPTS = 3

/**
 * Requests focus once the target cell is composed. Lazy items attach a frame or two after the
 * scroll, so the lookup is retried for a bounded number of frames. `requestFocus()` returns false
 * without throwing when focus is refused (the cell is not focusable yet, as during the shell's
 * content handoff), so only a true result ends the retries. A cell that never composes (off-window,
 * or disposed) gives up here; the window-follow path brings it into view instead. [stopWhen] is
 * checked before each attempt, so a retry never takes focus the caller no longer wants to move.
 * A non-empty [traceLabel] enables the debug focus trace for this request (see [liveRailTrace]).
 */
internal suspend fun requestFocusWhenAttached(
    traceLabel: String = "",
    stopWhen: () -> Boolean = { false },
    lookup: () -> FocusRequester?,
): Boolean {
    var attempt = 0
    fun trace(outcome: String, final: Boolean) {
        if (traceLabel.isEmpty() || (!final && attempt > FOCUS_TRACE_ATTEMPTS)) return
        liveRailTrace { "$traceLabel attempt=$attempt $outcome" }
    }
    repeat(FOCUS_ATTACH_MAX_FRAMES) {
        if (stopWhen()) {
            trace("stopped", final = true)
            return false
        }
        attempt++
        val requester = lookup()
        val outcome = if (requester == null) {
            "no target"
        } else {
            try {
                if (requester.requestFocus()) "granted" else "refused"
            } catch (_: IllegalStateException) {
                // Not attached to the focus tree yet; wait for the next frame.
                "not attached"
            }
        }
        if (outcome == "granted") {
            trace(outcome, final = true)
            return true
        }
        trace(outcome, final = false)
        withFrameNanos { }
    }
    trace("gave up", final = true)
    return false
}
