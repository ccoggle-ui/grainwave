// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.guide.parseGuideInstantMs
import java.util.Date

private const val MINUTE_MS: Long = 60_000L
private const val HALF_HOUR_MINUTES: Int = 30

/** Timeline scale: 3 dp per minute, so the 3-hour guide window is 540 dp wide. */
private const val EPG_DP_PER_MINUTE: Float = 3f

private val EPG_LABEL_WIDTH: Dp = 104.dp
private val EPG_HEADER_HEIGHT: Dp = 32.dp
private val EPG_ROW_HEIGHT: Dp = 64.dp

/** Horizontal placement of one programme in the lane, in dp from the window start. */
internal data class EpgSpan(
    val xDp: Float,
    val widthDp: Float,
)

/**
 * The part of [programme] inside the window `[windowStartMs, windowEndMs)` as a lane span, or null
 * when it does not overlap the window or its times do not parse.
 */
internal fun epgCellSpan(programme: GuideProgrammeDto, windowStartMs: Long, windowEndMs: Long): EpgSpan? {
    val start = parseGuideInstantMs(programme.start) ?: return null
    val end = parseGuideInstantMs(programme.end) ?: return null
    val from = maxOf(start, windowStartMs)
    val to = minOf(end, windowEndMs)
    if (to <= from) return null
    return EpgSpan(
        xDp = (from - windowStartMs).toFloat() / MINUTE_MS * EPG_DP_PER_MINUTE,
        widthDp = (to - from).toFloat() / MINUTE_MS * EPG_DP_PER_MINUTE,
    )
}

/**
 * A compact touch-scrollable EPG: a time header over one lane per channel, with a now line.
 *
 * Every lane scrolls with one shared [ScrollState], so the header and all rows stay in step. Tapping
 * a programme calls [onProgramme] (the state machine decides between reminder and tune); tapping an
 * empty lane tunes the channel. Long press opens the actions sheet. Channel rows scroll vertically.
 */
@Composable
internal fun PhoneEpgGrid(
    channels: List<LiveChannelEntity>,
    state: GuideUiState,
    nowUtcMs: Long,
    onProgramme: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onVisibleRow: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onRowPlaced: () -> Unit = {},
) {
    val context = LocalContext.current
    val timeFormat = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val lanes = rememberScrollState()
    val listState = rememberLazyListState()
    ReportFirstVisibleRow(listState = listState, onVisibleRow = onVisibleRow)

    val windowStart = state.windowStartUtcMs
    val windowEnd = state.windowEndUtcMs
    val windowMinutes = (windowEnd - windowStart) / MINUTE_MS
    val laneWidth = (windowMinutes * EPG_DP_PER_MINUTE).dp
    val tickCount = (windowMinutes / HALF_HOUR_MINUTES).toInt()

    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(EPG_HEADER_HEIGHT),
        ) {
            Spacer(modifier = Modifier.width(EPG_LABEL_WIDTH))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(lanes),
            ) {
                Box(modifier = Modifier.width(laneWidth).fillMaxHeight()) {
                    for (tick in 0 until tickCount) {
                        val tickMs = windowStart + tick * HALF_HOUR_MINUTES * MINUTE_MS
                        Text(
                            text = timeFormat.format(Date(tickMs)),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            modifier = Modifier
                                .offset(x = (tick * HALF_HOUR_MINUTES * EPG_DP_PER_MINUTE).dp)
                                .padding(start = 4.dp),
                        )
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            state = listState,
        ) {
            items(channels, key = { it.channelId }) { channel ->
                EpgRow(
                    channel = channel,
                    programmes = state.programmesFor(channel),
                    windowStartMs = windowStart,
                    windowEndMs = windowEnd,
                    laneWidth = laneWidth,
                    lanes = lanes,
                    nowUtcMs = nowUtcMs,
                    onProgramme = onProgramme,
                    onLongPress = onLongPress,
                    onRowPlaced = onRowPlaced,
                )
            }
        }
    }
}

@Composable
private fun EpgRow(
    channel: LiveChannelEntity,
    programmes: List<GuideProgrammeDto>,
    windowStartMs: Long,
    windowEndMs: Long,
    laneWidth: Dp,
    lanes: ScrollState,
    nowUtcMs: Long,
    onProgramme: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onRowPlaced: () -> Unit,
) {
    val label = listOf(channel.displayNumber, channel.name)
        .filter { it.isNotEmpty() }
        .joinToString(separator = " ")
    val cells = programmes.mapNotNull { programme ->
        epgCellSpan(programme, windowStartMs, windowEndMs)?.let { span -> programme to span }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(EPG_ROW_HEIGHT)
            .onGloballyPositioned { onRowPlaced() },
    ) {
        Box(
            modifier = Modifier
                .width(EPG_LABEL_WIDTH)
                .fillMaxHeight()
                .combinedClickable(
                    onClick = { onProgramme(channel, null) },
                    onLongClick = { onLongPress(channel, null) },
                )
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .horizontalScroll(lanes),
        ) {
            Box(modifier = Modifier.width(laneWidth).fillMaxHeight()) {
                if (cells.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 2.dp, horizontal = 1.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .combinedClickable(
                                onClick = { onProgramme(channel, null) },
                                onLongClick = { onLongPress(channel, null) },
                            )
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_phone_no_data),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                cells.forEach { (programme, span) ->
                    ProgrammeCell(
                        channel = channel,
                        programme = programme,
                        span = span,
                        nowUtcMs = nowUtcMs,
                        onProgramme = onProgramme,
                        onLongPress = onLongPress,
                    )
                }
                if (nowUtcMs in windowStartMs until windowEndMs) {
                    val nowX = (nowUtcMs - windowStartMs).toFloat() / MINUTE_MS * EPG_DP_PER_MINUTE
                    Box(
                        modifier = Modifier
                            .offset(x = nowX.dp)
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}

@Composable
private fun ProgrammeCell(
    channel: LiveChannelEntity,
    programme: GuideProgrammeDto,
    span: EpgSpan,
    nowUtcMs: Long,
    onProgramme: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
) {
    val airing = airingAt(programme, nowUtcMs)
    Box(
        modifier = Modifier
            .offset(x = span.xDp.dp)
            .width(span.widthDp.dp)
            .fillMaxHeight()
            .padding(vertical = 2.dp, horizontal = 1.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (airing) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            )
            .combinedClickable(
                onClick = { onProgramme(channel, programme) },
                onLongClick = { onLongPress(channel, programme) },
            )
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = programme.title,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (airing) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}
