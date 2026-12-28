// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.osd

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.NativeKeyEvent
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
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/** Test tags the Compose UI test uses to find nodes in [MiniGuideOverlay]. */
object MiniGuideTestTags {
    const val ROOT: String = "mini_guide_root"
    const val AUDIO_OPTIONS: String = "mini_guide_audio_options"
    const val SUBTITLE_OPTIONS: String = "mini_guide_subtitle_options"
    const val PICTURE_OPTIONS: String = "mini_guide_picture_options"
    const val SLEEP_TIMER: String = "mini_guide_sleep_timer"
    const val ADD_TO_LIST: String = "mini_guide_add_to_list"
    const val ADD_TO_MULTI_VIEW: String = "mini_guide_add_to_multi_view"

    fun row(channelId: String): String = "mini_guide_row_$channelId"
}

/** One programme on a channel, with its parsed bounds. */
internal data class MiniGuideSlot(val title: String, val startMs: Long, val endMs: Long)

/** The programme airing now and the one after it, for one channel row. */
internal data class MiniGuideNowNext(val now: MiniGuideSlot?, val next: MiniGuideSlot?)

/**
 * Picks the programme airing at [nowMs] and the one that follows it.
 */
internal fun nowAndNext(programmes: List<GuideProgrammeDto>, nowMs: Long): MiniGuideNowNext {
    val slots = programmes
        .mapNotNull { programme ->
            val start = parseGuideInstantMs(programme.start) ?: return@mapNotNull null
            val end = parseGuideInstantMs(programme.end) ?: return@mapNotNull null
            MiniGuideSlot(programme.title, start, end)
        }
        .sortedBy { it.startMs }
    val now = slots.firstOrNull { it.startMs <= nowMs && nowMs < it.endMs }
    val from = now?.endMs ?: nowMs
    val next = slots.firstOrNull { it.startMs >= from && it.startMs > nowMs }
    return MiniGuideNowNext(now = now, next = next)
}

private val PANEL_WIDTH = 440.dp
private val PANEL_PADDING = 20.dp
private val ROW_SPACING = 6.dp
private val NUMBER_WIDTH = 56.dp
private val PROGRESS_BAR_SHAPE = RoundedCornerShape(2.dp)

private fun systemClockMs(): Long = System.nanoTime() / 1_000_000L

/** An extra action row shown at the bottom of [MiniGuideOverlay]. */
data class MiniGuideAction(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val testTag: String? = null,
)

/** Action rows in top-to-bottom order that can open a dialog and receive focus back on close. */
internal enum class MiniGuideReturnRow {
    Record,
    Audio,
    Subtitles,
    Picture,
    SleepTimer,
    AddToList,
}

/**
 * Picks the row to focus when a dialog opened from [requested] closes: [requested] itself while
 * still in [available], else the next available row below it, else the nearest available row above
 * it, else null so the caller falls back to the channel list or empty-group control.
 */
internal fun resolveMiniGuideReturnRow(
    requested: MiniGuideReturnRow,
    available: Set<MiniGuideReturnRow>,
): MiniGuideReturnRow? {
    if (requested in available) return requested
    val ordered = MiniGuideReturnRow.entries
    val index = ordered.indexOf(requested)
    return ordered.drop(index + 1).firstOrNull { it in available }
        ?: ordered.take(index).lastOrNull { it in available }
}

/**
 * In-player channel list for the current group, opened with Left on the player, or with OK on a
 * channel that cannot be paused. Holding OK on a channel jumps to the rows below the list, which act on
 * that channel, so nobody has to scroll past every channel to reach them.
 */
@Composable
fun MiniGuideOverlay(
    groups: List<ChannelGroupView>,
    selectedGroupId: String,
    channels: List<LiveChannelEntity>,
    programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
    currentChannelId: String?,
    onTune: (LiveChannelEntity) -> Unit,
    onSelectGroup: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onAddToList: ((channelId: String) -> Unit)? = null,
    onAddToMultiView: ((channelId: String) -> Unit)? = null,
    onOpenAudio: (() -> Unit)? = null,
    onOpenSubtitles: (() -> Unit)? = null,
    onOpenPicture: (() -> Unit)? = null,
    onOpenSleepTimer: (() -> Unit)? = null,
    sleepTimerDetail: String? = null,
    /** Each new value above zero takes focus back to the Sleep timer row after its sheet closes. */
    sleepTimerFocusTick: Int = 0,
    extraActions: List<MiniGuideAction> = emptyList(),
    idleTimeoutMs: Long = MINI_GUIDE_IDLE_TIMEOUT_MS,
    clockMs: () -> Long = ::systemClockMs,
    nowUtcMs: Long? = null,
    /** The record row for the channel playing, above the other actions; null when it can't be recorded. */
    recordRow: (@Composable (Modifier) -> Unit)? = null,
    /** Opens with focus on [recordRow] instead of the playing channel. */
    openOnRecord: Boolean = false,
    /** Each new value above zero takes focus back to [recordRow], after a dialog opened from it closes. */
    recordFocusTick: Int = 0,
    /** Holds the idle timer while a dialog covers the overlay. */
    keepOpen: Boolean = false,
    /** Each new value above zero takes focus back to the Audio row after its dialog closes. */
    audioFocusTick: Int = 0,
    /** Each new value above zero takes focus back to the Subtitles row after its dialog closes. */
    subtitlesFocusTick: Int = 0,
    /** Each new value above zero takes focus back to the Picture row after its dialog closes. */
    pictureFocusTick: Int = 0,
    /** Each new value above zero takes focus back to the Add-to-list row after its dialog closes. */
    addToListFocusTick: Int = 0,
) {
    val currentOnClose by rememberUpdatedState(onClose)
    val idleTimer = remember(idleTimeoutMs, clockMs) { MiniGuideIdleTimer(idleTimeoutMs, clockMs) }
    var activityCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(activityCount, keepOpen) {
        if (keepOpen) return@LaunchedEffect
        // Time spent in a dialog is not idle time. On a key press this repeats what markActivity just did.
        idleTimer.onActivity()
        var remaining = idleTimer.remainingMs()
        while (remaining > 0L) {
            delay(remaining)
            remaining = idleTimer.remainingMs()
        }
        currentOnClose()
    }
    fun markActivity() {
        idleTimer.onActivity()
        activityCount++
    }

    val selectedIndex = groups.indexOfFirst { it.id == selectedGroupId }
    val selectedGroup = groups.getOrNull(selectedIndex)
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val recordFocus = remember { FocusRequester() }
    val audioFocus = remember { FocusRequester() }
    val subtitlesFocus = remember { FocusRequester() }
    val pictureFocus = remember { FocusRequester() }
    val sleepTimerFocus = remember { FocusRequester() }
    val addToListFocus = remember { FocusRequester() }
    val holdFocus = remember { FocusRequester() }
    var recordFocusPending by remember { mutableStateOf(openOnRecord) }
    var navMoveCount by remember { mutableIntStateOf(0) }
    val focusTargetIndex = channels.indexOfFirst { it.channelId == currentChannelId }.coerceAtLeast(0)
    var highlightedChannelId by remember { mutableStateOf(currentChannelId) }
    var focusedChannelId by remember { mutableStateOf<String?>(null) }
    val okPress = remember { MiniGuideOkPress() }
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()) }
    // Keep clockMs monotonic for the idle timer; always compare programme bounds against epoch wall-clock time.
    val nowMs = remember(nowUtcMs) { nowUtcMs ?: System.currentTimeMillis() }
    val firstEnabledExtraIndex = extraActions.indexOfFirst { it.enabled }.takeIf { it >= 0 }
    val firstAction = when {
        onOpenAudio != null -> "audio"
        onOpenSubtitles != null -> "subtitles"
        onOpenPicture != null -> "picture"
        onOpenSleepTimer != null -> "sleep_timer"
        onAddToList != null && highlightedChannelId != null -> "add_to_list"
        onAddToMultiView != null && highlightedChannelId != null -> "add_to_multi_view"
        firstEnabledExtraIndex != null -> "extra_$firstEnabledExtraIndex"
        recordRow != null -> "record"
        else -> null
    }
    val emptyFocusTarget = if (channels.isEmpty()) firstAction ?: "empty" else null
    val holdTarget = when {
        channels.isEmpty() -> null
        onAddToMultiView != null -> "add_to_multi_view"
        else -> firstAction
    }
    val availableReturnRows = buildSet {
        if (recordRow != null) add(MiniGuideReturnRow.Record)
        if (onOpenAudio != null) add(MiniGuideReturnRow.Audio)
        if (onOpenSubtitles != null) add(MiniGuideReturnRow.Subtitles)
        if (onOpenPicture != null) add(MiniGuideReturnRow.Picture)
        if (onOpenSleepTimer != null) add(MiniGuideReturnRow.SleepTimer)
        if (onAddToList != null && highlightedChannelId != null) add(MiniGuideReturnRow.AddToList)
    }
    val currentAvailableReturnRows by rememberUpdatedState(availableReturnRows)
    val currentChannelsNotEmpty by rememberUpdatedState(channels.isNotEmpty())
    val currentFocusTargetIndex by rememberUpdatedState(focusTargetIndex)
    val currentHasRecordRow by rememberUpdatedState(recordRow != null)
    fun Modifier.actionFocus(action: String): Modifier = when (action) {
        emptyFocusTarget -> focusRequester(focusRequester)
        holdTarget -> focusRequester(holdFocus)
        else -> this
    }

    suspend fun focusReturnRow(requested: MiniGuideReturnRow) {
        val startNavMove = navMoveCount
        if (resolveMiniGuideReturnRow(requested, currentAvailableReturnRows) == null && currentChannelsNotEmpty) {
            listState.scrollToItem(currentFocusTargetIndex)
        }
        requestFocusWhenAttached(stopWhen = { navMoveCount != startNavMove }) {
            when (resolveMiniGuideReturnRow(requested, currentAvailableReturnRows)) {
                MiniGuideReturnRow.Record -> recordFocus
                MiniGuideReturnRow.Audio -> audioFocus
                MiniGuideReturnRow.Subtitles -> subtitlesFocus
                MiniGuideReturnRow.Picture -> pictureFocus
                MiniGuideReturnRow.SleepTimer -> sleepTimerFocus
                MiniGuideReturnRow.AddToList -> addToListFocus
                null -> focusRequester
            }
        }
    }

    // Only opening and group switches move focus on their own; background channel, programme or
    // action updates leave the viewer's cursor where it is.
    LaunchedEffect(selectedGroupId) {
        val focusRecord = recordFocusPending
        recordFocusPending = false
        val startNavMove = navMoveCount
        if (currentChannelsNotEmpty) listState.scrollToItem(currentFocusTargetIndex)
        val stopWhen = { navMoveCount != startNavMove }
        if (focusRecord && currentHasRecordRow) {
            requestFocusWhenAttached(stopWhen = stopWhen) {
                if (currentHasRecordRow) recordFocus else focusRequester
            }
        } else {
            requestFocusWhenAttached(stopWhen = stopWhen) { focusRequester }
        }
    }
    LaunchedEffect(recordFocusTick) {
        if (recordFocusTick > 0) focusReturnRow(MiniGuideReturnRow.Record)
    }
    LaunchedEffect(audioFocusTick) {
        if (audioFocusTick > 0) focusReturnRow(MiniGuideReturnRow.Audio)
    }
    LaunchedEffect(subtitlesFocusTick) {
        if (subtitlesFocusTick > 0) focusReturnRow(MiniGuideReturnRow.Subtitles)
    }
    LaunchedEffect(pictureFocusTick) {
        if (pictureFocusTick > 0) focusReturnRow(MiniGuideReturnRow.Picture)
    }
    LaunchedEffect(sleepTimerFocusTick) {
        if (sleepTimerFocusTick > 0) focusReturnRow(MiniGuideReturnRow.SleepTimer)
    }
    LaunchedEffect(addToListFocusTick) {
        if (addToListFocusTick > 0) focusReturnRow(MiniGuideReturnRow.AddToList)
    }

    // OK on a channel is handled here, not by its row: the hold moves focus while the key is still down,
    // and the row or the action under the new focus must not take the rest of that press as its own.
    fun onOkDown(native: NativeKeyEvent): Boolean {
        if (native.repeatCount == 0 && !native.isLongPress) {
            okPress.held = false
            okPress.channelId = focusedChannelId
            return focusedChannelId != null
        }
        if (okPress.held) return true
        // A hold that began before the list opened belongs to whatever opened it.
        if (okPress.channelId == null) return focusedChannelId != null
        if (holdTarget != null) {
            okPress.held = true
            navMoveCount++
            runCatching { holdFocus.requestFocus() }
        }
        return true
    }
    fun onOkUp(): Boolean {
        val pressed = okPress.channelId
        val held = okPress.held
        okPress.channelId = null
        okPress.held = false
        if (held) return true
        if (pressed == null) return focusedChannelId != null
        if (pressed == focusedChannelId) channels.firstOrNull { it.channelId == pressed }?.let(onTune)
        return true
    }

    Box(
        modifier = modifier
            .testTag(MiniGuideTestTags.ROOT)
            .fillMaxSize()
            .background(LiveTvColors.MiniGuideScrim)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp && event.isOk) return@onPreviewKeyEvent onOkUp()
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                markActivity()
                if (event.isOk) return@onPreviewKeyEvent onOkDown(event.nativeKeyEvent)
                when (event.key) {
                    Key.Back, Key.Escape -> {
                        currentOnClose()
                        true
                    }
                    Key.DirectionLeft -> {
                        groups.getOrNull(selectedIndex - 1)?.let { onSelectGroup(it.id) }
                        true
                    }
                    Key.DirectionRight -> {
                        groups.getOrNull(selectedIndex + 1)?.let { onSelectGroup(it.id) }
                        true
                    }
                    Key.DirectionUp, Key.DirectionDown -> {
                        navMoveCount++
                        false
                    }
                    else -> false
                }
            },
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .width(PANEL_WIDTH)
                .background(LiveTvColors.Smoke),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(PANEL_PADDING),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = selectedGroup?.name.orEmpty(),
                    style = LiveTvType.dialogTitle(),
                    color = LiveTvColors.Paper,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (holdTarget != null) {
                    Text(
                        text = stringResource(R.string.mini_guide_hold_hint),
                        style = LiveTvType.rowDetail(),
                        color = LiveTvColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(LiveTvColors.Hairline),
                )
                if (channels.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .then(
                                if (emptyFocusTarget == "empty") {
                                    Modifier.focusRequester(focusRequester).focusable()
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.mini_guide_empty_group),
                            style = LiveTvType.dialogBody(),
                            color = LiveTvColors.SecondaryText,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(ROW_SPACING),
                    ) {
                        itemsIndexed(channels, key = { _, channel -> channel.channelId }) { index, channel ->
                            val programmes = channel.channelId.toIntOrNull()?.let { programmesByChannel[it] }.orEmpty()
                            val nowNext = remember(programmes, nowMs) { nowAndNext(programmes, nowMs) }
                            val nowProgress = nowNext.now?.let { slot ->
                                val durationMs = slot.endMs - slot.startMs
                                if (durationMs > 0L) {
                                    ((nowMs - slot.startMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    null
                                }
                            }
                            MiniGuideRow(
                                channel = channel,
                                isPlaying = channel.channelId == currentChannelId,
                                nowNext = nowNext,
                                nowProgress = nowProgress,
                                timeFormat = timeFormat,
                                onFocusChanged = { focused ->
                                    if (focused) {
                                        highlightedChannelId = channel.channelId
                                        focusedChannelId = channel.channelId
                                    } else if (focusedChannelId == channel.channelId) {
                                        focusedChannelId = null
                                    }
                                },
                                onTune = { onTune(channel) },
                                modifier = if (index == focusTargetIndex) {
                                    Modifier.focusRequester(focusRequester)
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }
                }
                recordRow?.invoke(
                    Modifier
                        .actionFocus("record")
                        .focusRequester(recordFocus),
                )
                onOpenAudio?.let { openAudio ->
                    MiniGuideActionRow(
                        label = stringResource(R.string.livetv_player_audio),
                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                        onClick = openAudio,
                        modifier = Modifier
                            .actionFocus("audio")
                            .focusRequester(audioFocus)
                            .testTag(MiniGuideTestTags.AUDIO_OPTIONS),
                    )
                }
                onOpenSubtitles?.let { openSubtitles ->
                    MiniGuideActionRow(
                        label = stringResource(R.string.livetv_player_subtitles),
                        icon = Icons.Rounded.Subtitles,
                        onClick = openSubtitles,
                        modifier = Modifier
                            .actionFocus("subtitles")
                            .focusRequester(subtitlesFocus)
                            .testTag(MiniGuideTestTags.SUBTITLE_OPTIONS),
                    )
                }
                onOpenPicture?.let { openPicture ->
                    MiniGuideActionRow(
                        label = stringResource(R.string.livetv_player_picture),
                        icon = Icons.Rounded.AspectRatio,
                        onClick = openPicture,
                        modifier = Modifier
                            .actionFocus("picture")
                            .focusRequester(pictureFocus)
                            .testTag(MiniGuideTestTags.PICTURE_OPTIONS),
                    )
                }
                onOpenSleepTimer?.let { openSleepTimer ->
                    MiniGuideActionRow(
                        label = stringResource(R.string.livetv_sleep_timer),
                        icon = Icons.Rounded.Bedtime,
                        detail = sleepTimerDetail,
                        onClick = openSleepTimer,
                        modifier = Modifier
                            .actionFocus("sleep_timer")
                            .focusRequester(sleepTimerFocus)
                            .testTag(MiniGuideTestTags.SLEEP_TIMER),
                    )
                }
                onAddToList?.let { addToList ->
                    val target = highlightedChannelId
                    MiniGuideActionRow(
                        label = stringResource(R.string.livetv_fav_lists_add_to_list),
                        icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                        enabled = target != null,
                        onClick = { target?.let(addToList) },
                        modifier = Modifier
                            .actionFocus("add_to_list")
                            .focusRequester(addToListFocus)
                            .testTag(MiniGuideTestTags.ADD_TO_LIST),
                    )
                }
                onAddToMultiView?.let { addToMultiView ->
                    val target = highlightedChannelId
                    MiniGuideActionRow(
                        label = stringResource(R.string.mini_guide_add_to_multi_view),
                        icon = Icons.Outlined.GridView,
                        enabled = target != null,
                        onClick = { target?.let(addToMultiView) },
                        modifier = Modifier
                            .actionFocus("add_to_multi_view")
                            .testTag(MiniGuideTestTags.ADD_TO_MULTI_VIEW),
                    )
                }
                extraActions.forEachIndexed { index, action ->
                    var actionModifier: Modifier = Modifier.actionFocus("extra_$index")
                    action.testTag?.let { tag ->
                        actionModifier = actionModifier.testTag(tag)
                    }
                    MiniGuideActionRow(
                        label = action.label,
                        icon = action.icon,
                        enabled = action.enabled,
                        onClick = action.onClick,
                        modifier = actionModifier,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(1.dp)
                    .background(LiveTvColors.PanelStroke),
            )
        }
    }
}

/** The OK press in progress on a channel: the channel it began on, and whether it already counted as a hold. */
private class MiniGuideOkPress {
    var channelId: String? = null
    var held: Boolean = false
}

private val KeyEvent.isOk: Boolean
    get() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

@Composable
private fun MiniGuideActionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    detail: String? = null,
) {
    val actionInteraction = remember { MutableInteractionSource() }
    val actionFocused by actionInteraction.collectIsFocusedAsState()
    val actionContent = if (actionFocused) LiveTvColors.Ink else LiveTvColors.Paper
    val detailColor = if (actionFocused) LiveTvColors.InkMuted else LiveTvColors.SecondaryText
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = actionInteraction,
        shape = ClickableSurfaceDefaults.shape(LiveTvShapes.OptionRowShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = LiveTvColors.RowRest,
            contentColor = LiveTvColors.Paper,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.Ink,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.Ink,
            disabledContainerColor = LiveTvColors.RowRest.copy(alpha = 0.5f),
            disabledContentColor = LiveTvColors.Faint,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, LiveTvColors.RowBorder), shape = LiveTvShapes.OptionRowShape),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = actionContent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = LiveTvType.optionRow(),
                color = actionContent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    style = LiveTvType.rowDetail().copy(fontFeatureSettings = "tnum"),
                    color = detailColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MiniGuideRow(
    channel: LiveChannelEntity,
    isPlaying: Boolean,
    nowNext: MiniGuideNowNext,
    nowProgress: Float?,
    timeFormat: DateFormat,
    onFocusChanged: (Boolean) -> Unit,
    onTune: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val foreground = if (focused) LiveTvColors.Ink else LiveTvColors.Paper
    val secondary = if (focused) LiveTvColors.InkMuted else LiveTvColors.SecondaryText
    val tertiary = if (focused) LiveTvColors.InkMuted else LiveTvColors.Graphite

    Surface(
        onClick = onTune,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(LiveTvShapes.OptionRowShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (isPlaying) LiveTvColors.OptionSelected else Color.Transparent,
            contentColor = LiveTvColors.Paper,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.Ink,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.Ink,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        border = ClickableSurfaceDefaults.border(
            border = if (isPlaying) {
                Border(BorderStroke(1.dp, LiveTvColors.PanelStroke), shape = LiveTvShapes.OptionRowShape)
            } else {
                Border.None
            },
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        modifier = modifier
            .testTag(MiniGuideTestTags.row(channel.channelId))
            .fillMaxWidth()
            .onFocusChanged { state -> onFocusChanged(state.isFocused) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = channel.displayNumber,
                    style = LiveTvType.time(),
                    color = secondary,
                    modifier = Modifier.width(NUMBER_WIDTH),
                )
                Text(
                    text = channel.name,
                    style = LiveTvType.optionRow(),
                    fontWeight = FontWeight.SemiBold,
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .clip(LiveTvShapes.PillShape)
                            .background(foreground.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.mini_guide_playing),
                            style = LiveTvType.time().copy(fontSize = 11.sp),
                            color = foreground,
                            maxLines = 1,
                        )
                    }
                }
            }
            val nowSlot = nowNext.now
            val nowLine = if (nowSlot == null) {
                stringResource(R.string.mini_guide_no_programme)
            } else {
                "${timeFormat.format(Date(nowSlot.startMs))}  ${nowSlot.title}"
            }
            Text(
                text = "${stringResource(R.string.mini_guide_now)} - $nowLine",
                style = LiveTvType.rowDetail().copy(fontFeatureSettings = "tnum"),
                color = secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (nowProgress != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .height(3.dp)
                        .clip(PROGRESS_BAR_SHAPE)
                        .background(foreground.copy(alpha = 0.20f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(nowProgress)
                            .height(3.dp)
                            .clip(PROGRESS_BAR_SHAPE)
                            .background(foreground),
                    )
                }
            }
            nowNext.next?.let { nextSlot ->
                Text(
                    text = "${stringResource(R.string.mini_guide_next)} - " +
                        "${timeFormat.format(Date(nextSlot.startMs))}  ${nextSlot.title}",
                    style = LiveTvType.rowDetail().copy(fontFeatureSettings = "tnum"),
                    color = tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
