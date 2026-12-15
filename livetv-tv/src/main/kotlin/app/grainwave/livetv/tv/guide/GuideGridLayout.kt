// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.guide.guideGenreOf
import app.grainwave.livetv.guide.parseGuideInstantMs

/** Milliseconds in one timeline minute. */
internal const val GUIDE_MS_PER_MINUTE: Long = 60_000L

/** Narrowest programme cell, so a short programme stays readable and focusable. */
internal val GUIDE_MIN_CELL_WIDTH: Dp = 24.dp

/** Fixed width of the channel column (number, logo, name). */
internal val GUIDE_CHANNEL_COLUMN_WIDTH: Dp = 220.dp

/**
 * One programme cell laid out inside a channel row's lane.
 *
 * [column] indexes the channel's full programme list, which is the column the ViewModel stores as
 * focus. [programme] is null for the "No data" placeholder of a channel with no programmes.
 * [startMs] and [endMs] are the unclipped airtime, used for focus anchoring and past/live checks;
 * [offset] and [width] are the clipped on-screen placement inside the lane. [genre] is resolved
 * once here so cells never re-classify categories during recomposition.
 */
@Immutable
internal data class GuideCell(
    val column: Int,
    val programme: GuideProgrammeDto?,
    val startMs: Long,
    val endMs: Long,
    val offset: Dp,
    val width: Dp,
    val genre: GuideGenre? = null,
    val matchesFilters: Boolean = true,
    val highlightColor: Color = Color.Unspecified,
)

/** Lane width for a duration at the timeline scale. */
internal fun guideDurationDp(durationMs: Long): Dp = GUIDE_DP_PER_MINUTE * (durationMs / GUIDE_MS_PER_MINUTE.toFloat())

/**
 * Lays out the programmes that overlap `[windowStartMs, windowEndMs)`.
 *
 * Off-window programmes produce no cell at all, so the grid never composes them. A channel with
 * no programmes gets one placeholder cell spanning the whole window.
 */
internal fun buildGuideCells(
    programmes: List<GuideProgrammeDto>,
    windowStartMs: Long,
    windowEndMs: Long,
): List<GuideCell> {
    if (programmes.isEmpty()) {
        return listOf(
            GuideCell(
                column = 0,
                programme = null,
                startMs = windowStartMs,
                endMs = windowEndMs,
                offset = 0.dp,
                width = guideDurationDp(windowEndMs - windowStartMs),
            ),
        )
    }
    val cells = ArrayList<GuideCell>(programmes.size)
    programmes.forEachIndexed { column, programme ->
        val start = parseGuideInstantMs(programme.start) ?: return@forEachIndexed
        val end = parseGuideInstantMs(programme.end) ?: return@forEachIndexed
        if (end <= windowStartMs || start >= windowEndMs) return@forEachIndexed
        val visibleStart = maxOf(start, windowStartMs)
        val visibleEnd = minOf(end, windowEndMs)
        cells += GuideCell(
            column = column,
            programme = programme,
            startMs = start,
            endMs = end,
            offset = guideDurationDp(visibleStart - windowStartMs),
            width = maxOf(GUIDE_MIN_CELL_WIDTH, guideDurationDp(visibleEnd - visibleStart)),
            genre = guideGenreOf(programme),
        )
    }
    return cells
}

/** True when [programme] airs at [timeMs]. Unparseable times never cover anything. */
internal fun guideCovers(programme: GuideProgrammeDto, timeMs: Long): Boolean {
    val start = parseGuideInstantMs(programme.start) ?: return false
    val end = parseGuideInstantMs(programme.end) ?: return false
    return timeMs in start until end
}

/** Column of the programme airing at [nowMs], or null when none is cached for the channel. */
internal fun guideAiringColumn(programmes: List<GuideProgrammeDto>, nowMs: Long): Int? =
    programmes.indexOfFirst { guideCovers(it, nowMs) }.takeIf { it >= 0 }

/**
 * Column that keeps a time anchor when focus moves to another row: the programme covering
 * [timeMs], else the first one starting after it, else the last one.
 */
internal fun guideColumnForTime(programmes: List<GuideProgrammeDto>, timeMs: Long): Int {
    if (programmes.isEmpty()) return 0
    var next = -1
    programmes.forEachIndexed { index, programme ->
        val start = parseGuideInstantMs(programme.start)
        val end = if (start != null) parseGuideInstantMs(programme.end) else null
        if (start != null && end != null && timeMs in start until end) return index
        if (next < 0 && (start ?: Long.MIN_VALUE) >= timeMs) next = index
    }
    return if (next >= 0) next else programmes.lastIndex
}

/**
 * Stable item keys for one channel row, one per index of its full programme list. A key is channel,
 * airtime and programme id, so overlapping EPG entries with the same start and end still differ by id.
 * Sibling keys must be unique within a row, or Compose corrupts the slot table. If a list repeats an
 * identical tuple, the n-th repeat gets the suffix `#n`. The keys come from the full list, not the
 * drawn cells, so a window merge that inserts an earlier programme leaves the existing keys unchanged.
 */
internal fun guideCellKeys(channelId: String, programmes: List<GuideProgrammeDto>): List<String> {
    val seen = HashMap<String, Int>(programmes.size)
    return programmes.map { programme ->
        val base = "$channelId|${programme.start}|${programme.end}|${programme.id}"
        val occurrence = (seen[base] ?: 0) + 1
        seen[base] = occurrence
        if (occurrence == 1) base else "$base#$occurrence"
    }
}

/** Key of the "No data" placeholder cell of a channel that has no programmes. */
internal fun guidePlaceholderKey(channelId: String): String = "$channelId|empty"
