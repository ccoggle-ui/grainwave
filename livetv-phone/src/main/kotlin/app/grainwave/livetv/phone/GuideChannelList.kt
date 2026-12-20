// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.guide.LocalPhoneGuideLook
import app.grainwave.livetv.phone.guide.PHONE_GUIDE_FILTERED_OUT_ALPHA
import app.grainwave.livetv.phone.guide.PhoneGuideBadgeKind
import app.grainwave.livetv.phone.guide.PhoneGuideBadgePill
import app.grainwave.livetv.phone.guide.PhoneGuideHighlightStarMarker
import app.grainwave.livetv.phone.guide.PhoneGuideRecordingMarker
import app.grainwave.livetv.phone.guide.PhoneGuideReminderMarker
import app.grainwave.livetv.phone.guide.ResolvedPhoneGuideLook
import app.grainwave.livetv.phone.guide.isSportsGuideProgramme
import app.grainwave.livetv.phone.guide.phoneGuideElapsedFraction
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.recordings.hasScheduledRecordingFor
import app.grainwave.livetv.reminders.hasReminderFor
import app.grainwave.livetv.sports.FollowedTeam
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
    reminderKeys: Set<String> = emptySet(),
    scheduledRecordingKeys: Set<String> = emptySet(),
    followedTeams: List<FollowedTeam> = emptyList(),
) {
    val look = LocalPhoneGuideLook.current
    val sportsOnly = look.customization.sportsOnly
    val visibleChannels = remember(channels, state.programmesByChannel, sportsOnly) {
        if (!sportsOnly || state.programmesByChannel.isEmpty()) {
            channels
        } else {
            channels.filter { channel ->
                state.programmesFor(channel).any(::isSportsGuideProgramme)
            }
        }
    }
    val unfilteredIndexOfVisible = remember(channels, visibleChannels) {
        if (visibleChannels === channels) {
            null
        } else {
            val indexById = HashMap<String, Int>(channels.size)
            channels.forEachIndexed { idx, ch -> indexById[ch.channelId] = idx }
            IntArray(visibleChannels.size) { i -> indexById[visibleChannels[i].channelId] ?: 0 }
        }
    }
    val listState = rememberLazyListState()
    ReportFirstVisibleRow(
        listState = listState,
        onVisibleRow = { visibleIndex ->
            val mapped = if (unfilteredIndexOfVisible != null) {
                unfilteredIndexOfVisible.getOrNull(visibleIndex) ?: return@ReportFirstVisibleRow
            } else {
                visibleIndex
            }
            onVisibleRow(mapped)
        },
    )
    val bottomPadding = rememberLiveTvBottomContentPadding(8.dp)
    if (sportsOnly && state.programmesByChannel.isNotEmpty() && visibleChannels.isEmpty()) {
        LazyColumn(modifier = modifier) {
            item {
                Box(
                    modifier = Modifier
                        .fillParentMaxSize()
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    LiveTvEmptyState(
                        title = stringResource(R.string.livetv_phone_guide_look_sports_only_empty),
                        icon = Icons.Outlined.LiveTv,
                    )
                }
            }
        }
        return
    }
    LazyColumn(
        modifier = modifier,
        state = listState,
        contentPadding = PaddingValues(bottom = bottomPadding),
    ) {
        itemsIndexed(visibleChannels, key = { _, ch -> ch.channelId }) { index, channel ->
            ChannelRow(
                channel = channel,
                programmes = state.programmesFor(channel),
                nowUtcMs = nowUtcMs,
                showDivider = index > 0,
                reminderKeys = reminderKeys,
                scheduledRecordingKeys = scheduledRecordingKeys,
                look = look,
                followedTeams = followedTeams,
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
    size: Dp = 48.dp,
    backgroundColor: Color = LiveTvPhoneColors.GroupedCell,
) {
    val normalizedUrl = logoUrl?.trim()?.takeIf { it.isNotEmpty() }
    var logoLoaded by remember(normalizedUrl) { mutableStateOf(false) }
    var logoFailed by remember(normalizedUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(backgroundColor)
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
    reminderKeys: Set<String>,
    scheduledRecordingKeys: Set<String>,
    look: ResolvedPhoneGuideLook,
    followedTeams: List<FollowedTeam>,
    onPlay: () -> Unit,
    onLongPress: () -> Unit,
    onRowPlaced: () -> Unit,
) {
    val nowNext = remember(programmes, nowUtcMs) { nowNextFor(programmes, nowUtcMs) }
    val now = nowNext.now
    val next = nowNext.next
    val isLocalChannel = remember(channel.channelId) { isLocalChannelId(channel.channelId) }
    val nowStartMs = remember(now?.start) { now?.let { parseGuideInstantMs(it.start) } }
    val nowEndMs = remember(now?.end) { now?.let { parseGuideInstantMs(it.end) } }
    val nowProgress = remember(nowStartMs, nowEndMs, nowUtcMs) {
        if (nowStartMs != null && nowEndMs != null) {
            phoneGuideElapsedFraction(nowStartMs, nowEndMs, nowUtcMs) ?: 0f
        } else {
            0f
        }
    }
    val nowHasReminder = remember(reminderKeys, isLocalChannel, channel.channelId, now?.id, nowStartMs) {
        !isLocalChannel && now != null && nowStartMs != null &&
            reminderKeys.hasReminderFor(channel.channelId, now.id, nowStartMs)
    }
    val nowHasRecording = remember(scheduledRecordingKeys, isLocalChannel, channel.channelId, nowStartMs, nowEndMs) {
        !isLocalChannel && nowStartMs != null && nowEndMs != null &&
            scheduledRecordingKeys.hasScheduledRecordingFor(channel.channelId, nowStartMs, nowEndMs)
    }
    val nextStartMs = remember(next?.start) { next?.let { parseGuideInstantMs(it.start) } }
    val nextEndMs = remember(next?.end) { next?.let { parseGuideInstantMs(it.end) } }
    val nextHasReminder = remember(reminderKeys, isLocalChannel, channel.channelId, next?.id, nextStartMs) {
        !isLocalChannel && next != null && nextStartMs != null &&
            reminderKeys.hasReminderFor(channel.channelId, next.id, nextStartMs)
    }
    val nextHasRecording = remember(scheduledRecordingKeys, isLocalChannel, channel.channelId, nextStartMs, nextEndMs) {
        !isLocalChannel && nextStartMs != null && nextEndMs != null &&
            scheduledRecordingKeys.hasScheduledRecordingFor(channel.channelId, nextStartMs, nextEndMs)
    }
    val nowMatches = remember(now, look) {
        if (!look.hasFilters) {
            true
        } else if (now != null) {
            look.compiled.matchesFilters(now)
        } else {
            !look.customization.sportsOnly
        }
    }
    val nextMatches = remember(next, look) {
        if (!look.hasFilters || next == null) {
            true
        } else {
            look.compiled.matchesFilters(next)
        }
    }
    val nowHighlightColor = remember(now, channel.name, look, followedTeams) {
        if (!look.hasHighlights || now == null) {
            Color.Unspecified
        } else {
            look.compiled.highlightFor(
                programme = now,
                channelName = channel.name,
                followedTeams = followedTeams,
            )?.let(look::highlightColorFor) ?: Color.Unspecified
        }
    }
    val numberAndName = remember(channel.displayNumber, channel.name) {
        listOf(channel.displayNumber, channel.name)
            .filter { it.isNotEmpty() }
            .joinToString(separator = " ")
    }
    val densitySpec = look.density
    val theme = look.theme

    // Cap list-row status badges at 2 in priority order (LIVE > PREMIERE > NEW > REPEAT) so the
    // Now title keeps room on narrow screens; never show NEW and REPEAT together.
    var remainingBadges = 2
    val showNowLive = now != null && now.isLive && remainingBadges > 0
    if (showNowLive) remainingBadges--
    val showNowPremiere = now != null && now.isPremiere && remainingBadges > 0
    if (showNowPremiere) remainingBadges--
    val showNowNew = now != null && now.isNew && remainingBadges > 0
    if (showNowNew) remainingBadges--
    val showNowRepeat = now != null && now.isRepeat && !now.isNew && remainingBadges > 0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = densitySpec.listRowMinHeight)
            .liveTvRowDivider(
                show = showDivider,
                startInset = densitySpec.listLogoSize + 28.dp,
                color = theme.rowDivider,
            )
            .onGloballyPositioned { onRowPlaced() }
            .combinedClickable(onClick = onPlay, onLongClick = onLongPress)
            .padding(horizontal = 16.dp, vertical = densitySpec.listRowPaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelLogoTile(
            logoUrl = channel.logoUrl,
            size = densitySpec.listLogoSize,
            backgroundColor = theme.logoTileBackground,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = numberAndName,
                style = densitySpec.listChannelStyle,
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!nowMatches) Modifier.alpha(PHONE_GUIDE_FILTERED_OUT_ALPHA) else Modifier),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (now != null) {
                        stringResource(R.string.livetv_phone_now, now.title)
                    } else {
                        stringResource(R.string.livetv_phone_no_data)
                    },
                    style = densitySpec.listNowStyle,
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (nowHighlightColor != Color.Unspecified) {
                    PhoneGuideHighlightStarMarker(accentColor = nowHighlightColor)
                }
                if (showNowLive) PhoneGuideBadgePill(PhoneGuideBadgeKind.LIVE, compact = true)
                if (showNowPremiere) PhoneGuideBadgePill(PhoneGuideBadgeKind.PREMIERE, compact = true)
                if (showNowNew) PhoneGuideBadgePill(PhoneGuideBadgeKind.NEW, compact = true)
                if (showNowRepeat) PhoneGuideBadgePill(PhoneGuideBadgeKind.REPEAT, compact = true)
                if (nowHasReminder) PhoneGuideReminderMarker()
                if (nowHasRecording) PhoneGuideRecordingMarker()
            }
            if (now != null) {
                ChannelProgressBar(
                    fraction = nowProgress,
                    fillColor = theme.progressFillColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (!nowMatches) Modifier.alpha(PHONE_GUIDE_FILTERED_OUT_ALPHA) else Modifier)
                        .padding(vertical = 5.dp),
                )
            }
            if (next != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (!nextMatches) Modifier.alpha(PHONE_GUIDE_FILTERED_OUT_ALPHA) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.livetv_phone_next, next.title),
                        style = densitySpec.listNextStyle,
                        color = LiveTvPhoneColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (nextHasReminder) PhoneGuideReminderMarker(size = 11.dp)
                    if (nextHasRecording) PhoneGuideRecordingMarker(size = 9.dp)
                }
            }
        }
    }
}

@Composable
private fun ChannelProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    fillColor: Color = LiveTvPhoneColors.Paper,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(2.5.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.15f))
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) },
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(fillColor),
            )
        }
    }
}
