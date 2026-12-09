// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.osd

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.repository.ChannelGroupView
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/** Test tags the Compose UI test uses to find nodes in [MiniGuideOverlay]. */
object MiniGuideTestTags {
    const val ROOT: String = "mini_guide_root"
    const val ADD_TO_MULTI_VIEW: String = "mini_guide_add_to_multi_view"

    fun row(channelId: String): String = "mini_guide_row_$channelId"
}

/** One programme on a channel, with its parsed bounds. */
internal data class MiniGuideSlot(val title: String, val startMs: Long, val endMs: Long)

/** The programme airing now and the one after it, for one channel row. */
internal data class MiniGuideNowNext(val now: MiniGuideSlot?, val next: MiniGuideSlot?)

/**
 * Picks the programme airing at [nowMs] and the one that follows it.
 *
 * [programmes] may arrive in any order and may carry unparseable times; those entries are skipped.
 * When nothing airs at [nowMs], [MiniGuideNowNext.next] is the first programme that starts after it.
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

private const val SCRIM_ALPHA: Float = 0.6f
private val PANEL_WIDTH = 440.dp
private val PANEL_PADDING = 24.dp
private val ROW_PADDING = 12.dp
private val ROW_SPACING = 6.dp
private val NUMBER_WIDTH = 56.dp
private val FOCUS_BORDER_WIDTH = 2.dp

private fun systemClockMs(): Long = System.nanoTime() / 1_000_000L

/**
 * In-player channel list for the current group, opened with OK on the player.
 *
 * Stateless: the caller owns the group, the channels and the programmes (from `GuideUiState`) and
 * the tuning. Key handling while visible:
 * - Left / Right: previous / next group through [onSelectGroup]; no wrap at either end.
 * - Up / Down: move focus through the rows, which scrolls the list.
 * - OK / Enter / DPAD center: [onTune] on the focused row. The overlay stays open.
 * - Back / Escape: [onClose].
 * Every other key is passed on to the player. Any key press restarts the [idleTimeoutMs] window;
 * when it runs out the overlay calls [onClose] by itself.
 *
 * Focus starts on the row for [currentChannelId], or the first row when that channel is not in
 * this group, and returns there after every group change.
 *
 * @param onAddToMultiView action for the highlighted channel. When `null` the action is not shown.
 * @param clockMs must be a stable function reference: a new lambda each composition restarts the
 * idle window.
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
    onAddToMultiView: ((channelId: String) -> Unit)? = null,
    idleTimeoutMs: Long = MINI_GUIDE_IDLE_TIMEOUT_MS,
    clockMs: () -> Long = ::systemClockMs,
) {
    val currentOnClose by rememberUpdatedState(onClose)
    val idleTimer = remember(idleTimeoutMs, clockMs) { MiniGuideIdleTimer(idleTimeoutMs, clockMs) }
    var activityCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(activityCount) {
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
    val focusTargetIndex = channels.indexOfFirst { it.channelId == currentChannelId }.coerceAtLeast(0)
    var highlightedChannelId by remember { mutableStateOf(currentChannelId) }
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()) }
    val nowMs = clockMs()

    LaunchedEffect(selectedGroupId) {
        if (channels.isNotEmpty()) {
            listState.scrollToItem(focusTargetIndex)
            focusRequester.requestFocus()
        }
    }

    Box(
        modifier = modifier
            .testTag(MiniGuideTestTags.ROOT)
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background.copy(alpha = SCRIM_ALPHA))
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                markActivity()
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
                    else -> false
                }
            },
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .width(PANEL_WIDTH)
                .background(MaterialTheme.colorScheme.surface)
                .padding(PANEL_PADDING),
            verticalArrangement = Arrangement.spacedBy(ROW_SPACING),
        ) {
            Text(
                text = selectedGroup?.name.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
            )
            if (channels.isEmpty()) {
                Text(
                    text = stringResource(R.string.mini_guide_empty_group),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(ROW_SPACING),
                ) {
                    itemsIndexed(channels, key = { _, channel -> channel.channelId }) { index, channel ->
                        MiniGuideRow(
                            channel = channel,
                            isPlaying = channel.channelId == currentChannelId,
                            nowNext = nowAndNext(
                                channel.channelId.toIntOrNull()?.let { programmesByChannel[it] }.orEmpty(),
                                nowMs,
                            ),
                            timeFormat = timeFormat,
                            onFocused = { highlightedChannelId = channel.channelId },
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
            onAddToMultiView?.let { addToMultiView ->
                val target = highlightedChannelId
                Text(
                    text = stringResource(R.string.mini_guide_add_to_multi_view),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .testTag(MiniGuideTestTags.ADD_TO_MULTI_VIEW)
                        .fillMaxWidth()
                        .clickable(enabled = target != null) { target?.let(addToMultiView) }
                        .padding(ROW_PADDING),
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
    timeFormat: DateFormat,
    onFocused: () -> Unit,
    onTune: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .testTag(MiniGuideTestTags.row(channel.channelId))
            .fillMaxWidth()
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .border(
                width = if (focused) FOCUS_BORDER_WIDTH else 0.dp,
                color = MaterialTheme.colorScheme.onSurface,
                shape = MaterialTheme.shapes.small,
            )
            .clickable(onClick = onTune)
            .padding(ROW_PADDING),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = channel.displayNumber,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.width(NUMBER_WIDTH),
            )
            Text(
                text = channel.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isPlaying) {
                Text(
                    text = stringResource(R.string.mini_guide_playing),
                    style = MaterialTheme.typography.labelLarge,
                )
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
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        nowNext.next?.let { nextSlot ->
            Text(
                text = "${stringResource(R.string.mini_guide_next)} - " +
                    "${timeFormat.format(Date(nextSlot.startMs))}  ${nextSlot.title}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
