// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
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
 * The phone channel list: one row per visible channel with its logo tile, number, name, now title
 * with slim progress bar, and next title, separated by inset hairlines.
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
    val bottomPadding = rememberLiveTvBottomContentPadding(8.dp)
    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        itemsIndexed(channels, key = { _, ch -> ch.channelId }) { index, channel ->
            ChannelRow(
                channel = channel,
                programmes = state.programmesFor(channel),
                nowUtcMs = nowUtcMs,
                showDivider = index > 0,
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

/**
 * Square channel logo tile with letterboxed [ContentScale.Fit] rendering on a subtle
 * [LiveTvPhoneColors.GroupedCell] surface, showing [Icons.Outlined.LiveTv] while loading or
 * when [logoUrl] is absent or fails to load.
 */
@Composable
internal fun ChannelLogoTile(
    logoUrl: String?,
    modifier: Modifier = Modifier,
) {
    val normalizedUrl = logoUrl?.trim()?.takeIf { it.isNotEmpty() }
    var logoLoaded by remember(normalizedUrl) { mutableStateOf(false) }
    var logoFailed by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(LiveTvPhoneColors.GroupedCell)
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (normalizedUrl == null || logoFailed || !logoLoaded) {
            Icon(
                imageVector = Icons.Outlined.LiveTv,
                contentDescription = null,
                tint = LiveTvPhoneColors.SecondaryText,
                modifier = Modifier.size(20.dp),
            )
        }
        if (normalizedUrl != null && !logoFailed) {
            AsyncImage(
                model = normalizedUrl,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                onLoading = { logoLoaded = false },
                onSuccess = {
                    logoLoaded = true
                    logoFailed = false
                },
                onError = {
                    logoLoaded = false
                    logoFailed = true
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ChannelRow(
    channel: LiveChannelEntity,
    programmes: List<GuideProgrammeDto>,
    nowUtcMs: Long,
    showDivider: Boolean,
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
            .liveTvRowDivider(show = showDivider, startInset = 76.dp)
            .onGloballyPositioned { onRowPlaced() }
            .combinedClickable(onClick = onPlay, onLongClick = onLongPress)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelLogoTile(logoUrl = channel.logoUrl)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = numberAndName,
                style = LiveTvPhoneText.Headline.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (now != null) {
                    stringResource(R.string.livetv_phone_now, now.title)
                } else {
                    stringResource(R.string.livetv_phone_no_data)
                },
                style = LiveTvPhoneText.Body,
                color = LiveTvPhoneColors.SecondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (now != null) {
                ChannelProgressBar(
                    fraction = progressOf(now, nowUtcMs),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp),
                )
            }
            if (next != null) {
                Text(
                    text = stringResource(R.string.livetv_phone_next, next.title),
                    style = LiveTvPhoneText.Caption,
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ChannelProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(2.5.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.15f)),
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(LiveTvPhoneColors.Paper),
            )
        }
    }
}
