// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.guide.parseGuideInstantMs
import coil3.compose.AsyncImage

/** The current and the following programme of one channel at a given instant. */
internal data class NowNext(
    val now: GuideProgrammeDto?,
    val next: GuideProgrammeDto?,
)

/** True when [programme] airs at [nowUtcMs]: start inclusive, end exclusive. */
internal fun airingAt(programme: GuideProgrammeDto, nowUtcMs: Long): Boolean {
    val start = parseGuideInstantMs(programme.start) ?: return false
    val end = parseGuideInstantMs(programme.end) ?: return false
    return nowUtcMs in start until end
}

/** The programme airing at [nowUtcMs] and the first one that starts after it, from chronological [programmes]. */
internal fun nowNextFor(programmes: List<GuideProgrammeDto>, nowUtcMs: Long): NowNext {
    val now = programmes.firstOrNull { airingAt(it, nowUtcMs) }
    val next = programmes.firstOrNull { programme ->
        parseGuideInstantMs(programme.start)?.let { it > nowUtcMs } == true
    }
    return NowNext(now = now, next = next)
}

/** How far through [programme] [nowUtcMs] is, clamped to 0..1; zero when its times do not parse. */
internal fun progressOf(programme: GuideProgrammeDto, nowUtcMs: Long): Float {
    val start = parseGuideInstantMs(programme.start) ?: return 0f
    val end = parseGuideInstantMs(programme.end) ?: return 0f
    val length = end - start
    if (length <= 0L) return 0f
    return ((nowUtcMs - start).toFloat() / length).coerceIn(0f, 1f)
}

/**
 * The phone channel list: one row per visible channel with its logo, number, name, now title with
 * progress, and next title. Tap plays the channel; long press opens the actions sheet.
 *
 * [onVisibleRow] reports the first visible row so the state machine can prefetch the rows on screen.
 */
@Composable
internal fun GuideChannelList(
    channels: List<LiveChannelEntity>,
    state: GuideUiState,
    nowUtcMs: Long,
    onPlay: (LiveChannelEntity) -> Unit,
    onLongPress: (LiveChannelEntity) -> Unit,
    onVisibleRow: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onRowPlaced: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    ReportFirstVisibleRow(listState = listState, onVisibleRow = onVisibleRow)
    LazyColumn(
        modifier = modifier,
        state = listState,
    ) {
        items(channels, key = { it.channelId }) { channel ->
            ChannelRow(
                channel = channel,
                programmes = state.programmesFor(channel),
                nowUtcMs = nowUtcMs,
                onPlay = { onPlay(channel) },
                onLongPress = { onLongPress(channel) },
                onRowPlaced = onRowPlaced,
            )
        }
    }
}

/** Reports the first visible row of [listState] to [onVisibleRow] whenever it changes. */
@Composable
internal fun ReportFirstVisibleRow(
    listState: LazyListState,
    onVisibleRow: (Int) -> Unit,
) {
    val currentOnVisibleRow by rememberUpdatedState(onVisibleRow)
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
            currentOnVisibleRow(index)
        }
    }
}

@Composable
private fun ChannelRow(
    channel: LiveChannelEntity,
    programmes: List<GuideProgrammeDto>,
    nowUtcMs: Long,
    onPlay: () -> Unit,
    onLongPress: () -> Unit,
    onRowPlaced: () -> Unit,
) {
    val nowNext = nowNextFor(programmes, nowUtcMs)
    val now = nowNext.now
    val next = nowNext.next
    val numberAndName = listOf(channel.displayNumber, channel.name)
        .filter { it.isNotEmpty() }
        .joinToString(separator = " ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .onGloballyPositioned { onRowPlaced() }
            .combinedClickable(onClick = onPlay, onLongClick = onLongPress)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = channel.logoUrl,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = numberAndName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (now != null) {
                    stringResource(R.string.livetv_phone_now, now.title)
                } else {
                    stringResource(R.string.livetv_phone_no_data)
                },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (now != null) {
                LinearProgressIndicator(
                    progress = { progressOf(now, nowUtcMs) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                )
            }
            if (next != null) {
                Text(
                    text = stringResource(R.string.livetv_phone_next, next.title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
