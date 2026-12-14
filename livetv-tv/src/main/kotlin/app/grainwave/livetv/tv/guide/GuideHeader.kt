// SPDX-License-Identifier: AGPL-3.0-or-later
// Layout structure adapted from JellyLive (owner-authored, relicensed by the author). Reused lines are attributed in git history; see NOTICE.md.
package app.grainwave.livetv.tv.guide

import android.text.format.DateFormat
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.GUIDE_TIME_STEP_MS
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvType
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Horizontal scale of the guide: one minute of programme time is this wide. Grid and header must agree. */
val GUIDE_DP_PER_MINUTE: Dp = 4.dp

private val GUIDE_HEADER_HEIGHT = 32.dp
private const val MS_PER_MINUTE: Long = 60_000L
private const val GUIDE_NOW_REFRESH_MS: Long = 30_000L
private val NOW_LINE_WIDTH = 2.dp
private val TICK_LINE_WIDTH = 1.dp

/**
 * The guide's timeline header: the date on the left, then a time ruler in 30-minute ticks and
 * a now-line overlay on the right. The ruler is offset by [scrollState] so it lines up with the
 * programme lane, which must scroll the same [ScrollState].
 *
 * [windowStartUtcMs] is expected to be aligned to 30 minutes, as the ViewModel guarantees.
 * [channelColumnWidth] must match the grid's fixed channel column so the two line up.
 * [nowUtcMs] defaults to a clock that ticks every 30 seconds; pass a value to pin it in tests.
 */
@Composable
fun GuideHeader(
    windowStartUtcMs: Long,
    windowDurationMs: Long,
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    channelColumnWidth: Dp = 220.dp,
    nowUtcMs: Long = rememberGuideNowUtcMs(),
    guideLook: ResolvedGuideLook = ResolvedGuideLook.Default,
) {
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }
    val dateFormat = remember(context) { DateFormat.getMediumDateFormat(context) }
    val tickCount = (windowDurationMs / GUIDE_TIME_STEP_MS).toInt()
    val tickWidth = GUIDE_DP_PER_MINUTE * (GUIDE_TIME_STEP_MS / MS_PER_MINUTE).toFloat()
    val rulerWidth = GUIDE_DP_PER_MINUTE * (windowDurationMs / MS_PER_MINUTE).toFloat()
    val windowEndUtcMs = windowStartUtcMs + windowDurationMs
    val nowInWindow = nowUtcMs >= windowStartUtcMs && nowUtcMs < windowEndUtcMs
    val theme = guideLook.theme

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(GUIDE_HEADER_HEIGHT)
            .background(theme.headerBackground),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = dateFormat.format(Date(windowStartUtcMs)),
            style = LiveTvType.time(),
            color = LiveTvColors.SecondaryText,
            maxLines = 1,
            modifier = Modifier
                .width(channelColumnWidth)
                .padding(start = 16.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds(),
        ) {
            Row(
                modifier = Modifier
                    .width(rulerWidth)
                    .fillMaxHeight()
                    .offset { IntOffset(-scrollState.value, 0) },
            ) {
                repeat(tickCount) { index ->
                    val tickUtcMs = windowStartUtcMs + index * GUIDE_TIME_STEP_MS
                    Box(
                        modifier = Modifier
                            .width(tickWidth)
                            .fillMaxHeight(),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(TICK_LINE_WIDTH)
                                .fillMaxHeight()
                                .background(theme.hairline),
                        )
                        Text(
                            text = timeFormat.format(Date(tickUtcMs)),
                            style = LiveTvType.time(),
                            color = LiveTvColors.SecondaryText,
                            maxLines = 1,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .padding(start = 6.dp),
                        )
                    }
                }
            }
            if (nowInWindow) {
                Box(
                    modifier = Modifier
                        .width(NOW_LINE_WIDTH)
                        .fillMaxHeight()
                        .background(theme.nowLineColor)
                        .offset {
                            val minutes = (nowUtcMs - windowStartUtcMs).toFloat() / MS_PER_MINUTE
                            IntOffset((GUIDE_DP_PER_MINUTE.toPx() * minutes).roundToInt() - scrollState.value, 0)
                        },
                )
            }
        }
    }
}

/**
 * The current UTC time in epoch milliseconds, refreshed every 30 seconds. The now-line
 * position depends on it, so a guide that stays open keeps the line moving.
 */
@Composable
fun rememberGuideNowUtcMs(): Long {
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            delay(GUIDE_NOW_REFRESH_MS)
            value = System.currentTimeMillis()
        }
    }
    return now
}
