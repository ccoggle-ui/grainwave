// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.guide.guideGenreOf
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.guide.LocalGuideGenrePalette
import app.grainwave.livetv.phone.guide.guideCellStyle
import app.grainwave.livetv.phone.guide.labelRes
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import java.util.Date
import java.util.LinkedHashMap

private const val MINUTE_MS: Long = 60_000L
private const val HALF_HOUR_MINUTES: Int = 30

/** Timeline scale: 3 dp per minute, so the 3-hour guide window is 540 dp wide. */
private const val EPG_DP_PER_MINUTE: Float = 3f
private const val EPG_LABEL_WIDTH_FRACTION: Float = 0.18f
private const val EPG_CELL_HORIZONTAL_PADDING_DP: Float = 2f
private const val EPG_CELL_BORDER_DP: Float = 1f
private const val EPG_GENRE_LABEL_MIN_WIDTH_DP: Float = 72f
private const val GENRE_CACHE_MAX_ENTRIES: Int = 2048
internal const val EPG_NOW_LINE_WIDTH_DP: Float = 2f
internal const val EPG_NO_DATA_START_INSET_DP: Float = EPG_CELL_HORIZONTAL_PADDING_DP + 8f
internal const val EPG_NO_DATA_TRAILING_MARGIN_DP: Float = 12f
internal const val EPG_NO_DATA_DEFAULT_CLEARANCE_DP: Float = 84f

private val EPG_HEADER_HEIGHT: Dp = 32.dp
private val EPG_ROW_HEIGHT: Dp = 64.dp
private val EPG_NOW_LINE_WIDTH: Dp = EPG_NOW_LINE_WIDTH_DP.dp
private val EPG_CELL_SHAPE: RoundedCornerShape = RoundedCornerShape(8.dp)

/** Parsed timestamps and resolved genre for one programme, reused across window/tick updates. */
private data class PreparedProgramme(
    val programme: GuideProgrammeDto,
    val startMs: Long,
    val endMs: Long,
    val genre: GuideGenre?,
)

/** Precomputed geometry, bounds, and genre for one visible cell in an EPG row. */
private data class EpgCellModel(
    val programme: GuideProgrammeDto,
    val span: EpgSpan,
    val startMs: Long,
    val endMs: Long,
    val genre: GuideGenre?,
)

private fun createGenreCache(): MutableMap<String, GuideGenre?> =
    object : LinkedHashMap<String, GuideGenre?>(256, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, GuideGenre?>?,
        ): Boolean = size > GENRE_CACHE_MAX_ENTRIES
    }

private fun resolveGenre(
    programme: GuideProgrammeDto,
    cache: MutableMap<String, GuideGenre?>,
): GuideGenre? {
    val id = programme.id
    if (id.isEmpty()) return guideGenreOf(programme)
    if (cache.containsKey(id)) return cache[id]
    return guideGenreOf(programme).also { cache[id] = it }
}

/** Horizontal placement of one programme in the lane, in dp from the window start. */
internal data class EpgSpan(
    val xDp: Float,
    val widthDp: Float,
)

/**
 * Effective x offset (in dp) for the vertical Now indicator across programme cells.
 * When [avoidBorderOverlap] is enabled (wide tablet layouts), nudges past a cell's left
 * border so the bright indicator does not double up with the border stroke.
 */
internal fun effectiveNowLineOffsetDp(
    rawNowXDp: Float,
    spans: List<EpgSpan>,
    avoidBorderOverlap: Boolean,
): Float {
    if (!avoidBorderOverlap) return rawNowXDp
    val borderOffset = EPG_CELL_HORIZONTAL_PADDING_DP + EPG_CELL_BORDER_DP
    val overlapping = spans.firstOrNull { span ->
        rawNowXDp > span.xDp && rawNowXDp < span.xDp + borderOffset
    }
    return if (overlapping != null) overlapping.xDp + borderOffset else rawNowXDp
}

/**
 * Returns true when the vertical Now indicator at [nowXDp] falls inside the leading `"No data"`
 * label and horizontal clearance band (`0f until labelEndDp`) on an empty EPG row, so the line
 * does not strike behind or crowd the label.
 */
internal fun shouldHideNowLineOverEmptyLabel(
    nowXDp: Float,
    labelEndDp: Float = EPG_NO_DATA_DEFAULT_CLEARANCE_DP,
    nowLineWidthDp: Float = EPG_NOW_LINE_WIDTH_DP,
): Boolean = nowXDp + nowLineWidthDp > 0f && nowXDp < labelEndDp

/**
 * The part of [programme] inside the window `[windowStartMs, windowEndMs)` as a lane span, or null
 * when it does not overlap the window or its times do not parse.
 */
internal fun epgCellSpan(
    programme: GuideProgrammeDto,
    windowStartMs: Long,
    windowEndMs: Long,
    dpPerMinute: Float = EPG_DP_PER_MINUTE,
): EpgSpan? {
    val start = parseGuideInstantMs(programme.start) ?: return null
    val end = parseGuideInstantMs(programme.end) ?: return null
    val from = maxOf(start, windowStartMs)
    val to = minOf(end, windowEndMs)
    if (to <= from) return null
    return EpgSpan(
        xDp = (from - windowStartMs).toFloat() / MINUTE_MS * dpPerMinute,
        widthDp = (to - from).toFloat() / MINUTE_MS * dpPerMinute,
    )
}

/**
 * A compact touch-scrollable EPG: a time header over one lane per channel, with a now line.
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
    selectedChannelId: String? = null,
    selectedProgrammeId: String? = null,
) {
    val context = LocalContext.current
    val timeFormat = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val lanes = rememberScrollState()
    val listState = rememberLazyListState()
    val genreCache = remember { createGenreCache() }
    ReportFirstVisibleRow(listState = listState, onVisibleRow = onVisibleRow)
    val bottomPadding = rememberLiveTvBottomContentPadding(8.dp)

    val windowStart = state.windowStartUtcMs
    val windowEnd = state.windowEndUtcMs
    val windowMinutes = (windowEnd - windowStart) / MINUTE_MS
    val tickCount = (windowMinutes / HALF_HOUR_MINUTES).toInt()

    BoxWithConstraints(modifier = modifier) {
        val isWide = maxWidth >= LiveTvPhoneDimens.TabletBreakpoint
        val labelWidth = if (isWide) {
            (maxWidth * EPG_LABEL_WIDTH_FRACTION).coerceIn(
                LiveTvPhoneDimens.EpgLabelWidthPhone,
                LiveTvPhoneDimens.EpgLabelWidthMax,
            )
        } else {
            LiveTvPhoneDimens.EpgLabelWidthPhone
        }
        val viewportLaneWidth = (maxWidth - labelWidth).coerceAtLeast(0.dp)
        val minLaneWidth = (windowMinutes * EPG_DP_PER_MINUTE).dp
        val laneWidth = maxOf(minLaneWidth, viewportLaneWidth)
        val dpPerMinute = if (windowMinutes > 0L) {
            laneWidth.value / windowMinutes.toFloat()
        } else {
            EPG_DP_PER_MINUTE
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(EPG_HEADER_HEIGHT),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(modifier = Modifier.width(labelWidth))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .horizontalScroll(lanes),
                ) {
                    Box(modifier = Modifier.width(laneWidth).fillMaxHeight()) {
                        for (tick in 0 until tickCount) {
                            val tickMs = windowStart + tick * HALF_HOUR_MINUTES * MINUTE_MS
                            Box(
                                modifier = Modifier
                                    .offset(x = (tick * HALF_HOUR_MINUTES * dpPerMinute).dp)
                                    .fillMaxHeight()
                                    .padding(start = 4.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = timeFormat.format(Date(tickMs)),
                                    style = LiveTvPhoneText.TimeTabular.copy(fontSize = 12.sp),
                                    color = LiveTvPhoneColors.SecondaryText,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                state = listState,
                contentPadding = PaddingValues(bottom = bottomPadding),
            ) {
                items(channels, key = { it.channelId }) { channel ->
                    EpgRow(
                        channel = channel,
                        programmes = state.programmesFor(channel),
                        genreCache = genreCache,
                        windowStartMs = windowStart,
                        windowEndMs = windowEnd,
                        labelWidth = labelWidth,
                        laneWidth = laneWidth,
                        dpPerMinute = dpPerMinute,
                        avoidBorderOverlap = isWide,
                        lanes = lanes,
                        nowUtcMs = nowUtcMs,
                        selectedProgrammeId = if (selectedChannelId == channel.channelId) selectedProgrammeId else null,
                        onProgramme = onProgramme,
                        onLongPress = onLongPress,
                        onRowPlaced = onRowPlaced,
                    )
                }
            }
        }
    }
}

@Composable
private fun EpgRow(
    channel: LiveChannelEntity,
    programmes: List<GuideProgrammeDto>,
    genreCache: MutableMap<String, GuideGenre?>,
    windowStartMs: Long,
    windowEndMs: Long,
    labelWidth: Dp,
    laneWidth: Dp,
    dpPerMinute: Float,
    avoidBorderOverlap: Boolean,
    lanes: ScrollState,
    nowUtcMs: Long,
    selectedProgrammeId: String?,
    onProgramme: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onRowPlaced: () -> Unit,
) {
    val label = listOf(channel.displayNumber, channel.name)
        .filter { it.isNotEmpty() }
        .joinToString(separator = " ")
    val preparedProgrammes = remember(programmes, genreCache) {
        programmes.mapNotNull { programme ->
            val startMs = parseGuideInstantMs(programme.start) ?: return@mapNotNull null
            val endMs = parseGuideInstantMs(programme.end) ?: return@mapNotNull null
            PreparedProgramme(
                programme = programme,
                startMs = startMs,
                endMs = endMs,
                genre = resolveGenre(programme, genreCache),
            )
        }
    }
    val cells = remember(preparedProgrammes, windowStartMs, windowEndMs, dpPerMinute) {
        preparedProgrammes.mapNotNull { prepared ->
            val from = maxOf(prepared.startMs, windowStartMs)
            val to = minOf(prepared.endMs, windowEndMs)
            if (to <= from) return@mapNotNull null
            EpgCellModel(
                programme = prepared.programme,
                span = EpgSpan(
                    xDp = (from - windowStartMs).toFloat() / MINUTE_MS * dpPerMinute,
                    widthDp = (to - from).toFloat() / MINUTE_MS * dpPerMinute,
                ),
                startMs = prepared.startMs,
                endMs = prepared.endMs,
                genre = prepared.genre,
            )
        }
    }
    val cellSpans = remember(cells) { cells.map { it.span } }
    val density = LocalDensity.current
    var noDataBadgeEndDp by remember { mutableFloatStateOf(0f) }
    val emptyLabelClearanceEndDp = maxOf(
        EPG_NO_DATA_DEFAULT_CLEARANCE_DP,
        noDataBadgeEndDp + EPG_NO_DATA_TRAILING_MARGIN_DP,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(EPG_ROW_HEIGHT)
            .liveTvRowDivider(show = true, startInset = 12.dp)
            .onGloballyPositioned { onRowPlaced() },
    ) {
        Box(
            modifier = Modifier
                .width(labelWidth)
                .fillMaxHeight()
                .combinedClickable(
                    onClick = { onProgramme(channel, null) },
                    onLongClick = { onLongPress(channel, null) },
                )
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = label,
                style = LiveTvPhoneText.Subheadline.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = LiveTvPhoneColors.OnSurface,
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
                            .padding(vertical = 3.dp, horizontal = 2.dp)
                            .clip(EPG_CELL_SHAPE)
                            .background(LiveTvPhoneColors.GroupedCell)
                            .border(1.dp, LiveTvPhoneColors.EpgCellBorder, EPG_CELL_SHAPE)
                            .combinedClickable(
                                onClick = { onProgramme(channel, null) },
                                onLongClick = { onLongPress(channel, null) },
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        // The "No data" label itself is drawn after the now line below, on top
                        // of it, with an opaque background so the line breaks behind the label
                        // instead of striking through it.
                    }
                }
                cells.forEach { cell ->
                    ProgrammeCell(
                        channel = channel,
                        cell = cell,
                        nowUtcMs = nowUtcMs,
                        selected = selectedProgrammeId != null && selectedProgrammeId == cell.programme.id,
                        onProgramme = onProgramme,
                        onLongPress = onLongPress,
                    )
                }
                if (nowUtcMs in windowStartMs until windowEndMs) {
                    val rawNowX = (nowUtcMs - windowStartMs).toFloat() / MINUTE_MS * dpPerMinute
                    val nowX = effectiveNowLineOffsetDp(
                        rawNowXDp = rawNowX,
                        spans = cellSpans,
                        avoidBorderOverlap = avoidBorderOverlap,
                    )
                    val hideOverEmptyLabel = cells.isEmpty() && shouldHideNowLineOverEmptyLabel(
                        nowXDp = nowX,
                        labelEndDp = emptyLabelClearanceEndDp,
                    )
                    if (!hideOverEmptyLabel) {
                        Box(
                            modifier = Modifier
                                .offset(x = nowX.dp)
                                .width(EPG_NOW_LINE_WIDTH)
                                .fillMaxHeight()
                                .background(LiveTvPhoneColors.Paper),
                        )
                    }
                }
                if (cells.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = 3.dp, horizontal = 2.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_phone_no_data),
                            style = LiveTvPhoneText.Caption,
                            color = LiveTvPhoneColors.SecondaryText,
                            modifier = Modifier
                                .background(LiveTvPhoneColors.GroupedCell, RoundedCornerShape(4.dp))
                                .onSizeChanged { size ->
                                    noDataBadgeEndDp = EPG_NO_DATA_START_INSET_DP +
                                        with(density) { size.width.toDp().value }
                                }
                                .padding(horizontal = 10.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgrammeCell(
    channel: LiveChannelEntity,
    cell: EpgCellModel,
    nowUtcMs: Long,
    selected: Boolean,
    onProgramme: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
) {
    val airing = nowUtcMs in cell.startMs until cell.endMs
    val past = !airing && cell.endMs <= nowUtcMs
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val style = guideCellStyle(
        genre = cell.genre,
        airing = airing,
        past = past,
        pressed = pressed || selected,
        palette = LocalGuideGenrePalette.current,
    )
    val genreLabel = cell.genre?.let { stringResource(it.labelRes()) }
    val showGenreLabel = genreLabel != null && cell.span.widthDp >= EPG_GENRE_LABEL_MIN_WIDTH_DP
    val narrowAccessibilityLabel = if (genreLabel != null && !showGenreLabel) {
        "${cell.programme.title}, $genreLabel"
    } else {
        null
    }

    Box(
        modifier = Modifier
            .offset(x = cell.span.xDp.dp)
            .width(cell.span.widthDp.dp)
            .fillMaxHeight()
            .padding(vertical = 3.dp, horizontal = 2.dp)
            .clip(EPG_CELL_SHAPE)
            .background(style.background)
            .border(style.borderWidth, style.border, EPG_CELL_SHAPE)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = { onProgramme(channel, cell.programme) },
                onLongClick = { onLongPress(channel, cell.programme) },
            )
            .then(
                if (narrowAccessibilityLabel != null) {
                    Modifier.semantics { contentDescription = narrowAccessibilityLabel }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = cell.programme.title,
                style = LiveTvPhoneText.Caption.copy(
                    fontWeight = if (airing) FontWeight.SemiBold else FontWeight.Normal,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = style.titleColor,
            )
            if (showGenreLabel && genreLabel != null) {
                Text(
                    text = genreLabel,
                    style = LiveTvPhoneText.Small,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = style.genreLabelColor,
                )
            }
        }
    }
}
