// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GuideProgrammeDto

/** Hours per `GET /api/v1/guide` time window; windows start at 00/03/06/09/12/15/18/21 UTC. */
const val GUIDE_WINDOW_HOURS: Int = 3

/**
 * Channels per `/api/v1/guide` request.
 *
 * The focused row window is 50 rows, so one request covers a full screen of rows; the gateway
 * caps `channelIds` at `GuideCacheOptions.MaxChannelIds` (400) and would answer `400` above it.
 */
const val GUIDE_MAX_CHANNELS_PER_REQUEST: Int = 60

/** Hours of guide columns visible next to the focused window, used for the usable marker. */
const val GUIDE_USABLE_VIEWPORT_HOURS: Int = 6

private const val HOUR_MS: Long = 3_600_000L
private const val MINUTE_MS: Long = 60_000L
private const val DAY_MS: Long = 86_400_000L

/** The [windowHours]-aligned start at or before [timeMs]. */
fun guideWindowStartUtcMs(
    timeMs: Long,
    windowHours: Int = GUIDE_WINDOW_HOURS,
): Long = floorToMultiple(timeMs, windowHours * HOUR_MS)

/** The exclusive end of the window that starts at [startUtcMs]. */
fun guideWindowEndUtcMs(
    startUtcMs: Long,
    windowHours: Int = GUIDE_WINDOW_HOURS,
): Long = startUtcMs + windowHours * HOUR_MS

/**
 * The aligned [windowHours] windows whose ranges intersect `[fromUtcMs, fromUtcMs+hours)`.
 *
 * A 48-hour horizon starting mid-window therefore yields 16 or 17 windows, each fetched on its
 * own. A window that only touches the end of the range (its start equals `fromUtcMs+hours`) is
 * not included.
 */
fun guideWindowStartsUtcMs(
    fromUtcMs: Long,
    hours: Long,
    windowHours: Int = GUIDE_WINDOW_HOURS,
): List<Long> {
    val end = fromUtcMs + hours * HOUR_MS
    val starts = mutableListOf<Long>()
    var start = guideWindowStartUtcMs(fromUtcMs, windowHours)
    while (start < end) {
        starts.add(start)
        start = guideWindowEndUtcMs(start, windowHours)
    }
    return starts
}

/**
 * [channelIds] split into requests of at most [max] channels, preserving order.
 *
 * A request above the gateway's cap is rejected with `400 invalid_request`, so the loader never
 * sends more than [GUIDE_MAX_CHANNELS_PER_REQUEST] ids at a time.
 */
fun guideChannelChunks(
    channelIds: List<Int>,
    max: Int = GUIDE_MAX_CHANNELS_PER_REQUEST,
): List<List<Int>> {
    if (channelIds.isEmpty()) return emptyList()
    val size = max.coerceAtLeast(1)
    val chunks = ArrayList<List<Int>>((channelIds.size + size - 1) / size)
    var index = 0
    while (index < channelIds.size) {
        val end = minOf(index + size, channelIds.size)
        chunks.add(channelIds.subList(index, end).toList())
        index = end
    }
    return chunks
}

/**
 * One cached guide window: `[startUtcMs, endUtcMs)` plus programmes keyed by channel id.
 *
 * The same shape [GuideWindowEntry] exposes, so the cache and the merge share one model.
 */
data class GuideWindowSlice(
    val startUtcMs: Long,
    val endUtcMs: Long,
    val programmesByChannelId: Map<Int, List<GuideProgrammeDto>>,
)

/** The slice form of this entry, as [mergeGuideWindows] consumes it. */
fun GuideWindowEntry.toSlice(): GuideWindowSlice =
    GuideWindowSlice(
        startUtcMs = startUtcMs,
        endUtcMs = endUtcMs,
        programmesByChannelId = programmesByChannelId,
    )

/**
 * Merges the programmes of [slices] per channel.
 *
 * Windows overlap at their boundaries: a programme that straddles the boundary is returned by
 * both windows, so the programme id identifies it and the second copy is dropped. Each channel's
 * list is chronological (start, then end), which is the order the guide grid lays cells out in.
 *
 * Duplicate ids that disagree (the backend edited the programme between the two fetches) keep the
 * first occurrence, i.e. the one from the earlier window in [slices].
 */
fun mergeGuideWindows(slices: List<GuideWindowSlice>): Map<Int, List<GuideProgrammeDto>> =
    mergeTimedWindows(slices.map { it.programmesByChannelId.withTimes() })

/** A programme with its times parsed; a time that does not parse sorts last. */
internal class TimedProgramme(
    val programme: GuideProgrammeDto,
) {
    val startMs: Long = parseGuideInstantMs(programme.start) ?: Long.MAX_VALUE
    val endMs: Long = parseGuideInstantMs(programme.end) ?: Long.MAX_VALUE
}

private val CHRONOLOGICAL: Comparator<TimedProgramme> =
    compareBy({ it.startMs }, { it.endMs }, { it.programme.title })

/** One window's programmes per channel with their times parsed. */
internal fun Map<Int, List<GuideProgrammeDto>>.withTimes(): Map<Int, List<TimedProgramme>> =
    mapValues { (_, programmes) -> programmes.map { TimedProgramme(it) } }

/** [mergeGuideWindows] for windows whose times are already parsed. */
internal fun mergeTimedWindows(windows: List<Map<Int, List<TimedProgramme>>>): Map<Int, List<GuideProgrammeDto>> =
    timedListsByChannel(windows) { true }.mapValues { (_, lists) -> mergeTimedLists(lists) }

/** The lists the [windows] hold for each channel that [includes] accepts, in window order. */
internal fun timedListsByChannel(
    windows: List<Map<Int, List<TimedProgramme>>>,
    includes: (Int) -> Boolean,
): Map<Int, List<List<TimedProgramme>>> {
    val byChannel = LinkedHashMap<Int, MutableList<List<TimedProgramme>>>()
    for (window in windows) {
        for ((channelId, programmes) in window) {
            if (includes(channelId)) byChannel.getOrPut(channelId) { ArrayList() }.add(programmes)
        }
    }
    return byChannel
}

/** One channel's [lists] merged: chronological, and the first occurrence of an id wins. */
internal fun mergeTimedLists(lists: List<List<TimedProgramme>>): List<GuideProgrammeDto> {
    val byId = LinkedHashMap<String, TimedProgramme>()
    for (list in lists) {
        for (timed in list) byId.putIfAbsent(timed.programme.id, timed)
    }
    return byId.values.sortedWith(CHRONOLOGICAL).map { it.programme }
}

/**
 * Formats [epochMs] as the `yyyy-MM-ddTHH:mm:ssZ` UTC timestamp the gateway accepts for
 * `start`/`end` (`DateTimeOffset.TryParse` with `AssumeUniversal`).
 */
fun formatGuideInstantUtc(epochMs: Long): String {
    val days = floorToMultiple(epochMs, DAY_MS) / DAY_MS
    val msOfDay = epochMs - days * DAY_MS
    val date = civilFromEpochDays(days)
    val hour = (msOfDay / HOUR_MS).toInt()
    val minute = ((msOfDay / MINUTE_MS) % 60L).toInt()
    val second = ((msOfDay / 1_000L) % 60L).toInt()
    return buildString(20) {
        append(date.year.toString().padStart(4, '0'))
        append('-')
        append(date.month.toString().padStart(2, '0'))
        append('-')
        append(date.day.toString().padStart(2, '0'))
        append('T')
        append(hour.toString().padStart(2, '0'))
        append(':')
        append(minute.toString().padStart(2, '0'))
        append(':')
        append(second.toString().padStart(2, '0'))
        append('Z')
    }
}

/**
 * The epoch milliseconds of an ISO-8601 timestamp as the gateway emits it
 * (`2026-12-03T18:00:00+00:00`, `...Z`, fractional seconds optional), or `null` when [value] is
 * not a timestamp this module understands.
 *
 * Only the guide needs timestamps, and only to order programmes and to build window bounds, so
 * this is hand-written rather than `java.time`: `:livetv-core` targets minSdk 24 and does not
 * enable core-library desugaring, where `java.time` classes are missing on API 24-25.
 */
fun parseGuideInstantMs(value: String): Long? {
    val text = value.trim()
    if (text.length < 19) return null

    val year = text.substring(0, 4).toIntOrNull() ?: return null
    if (text[4] != '-') return null
    val month = text.substring(5, 7).toIntOrNull() ?: return null
    if (text[7] != '-') return null
    val day = text.substring(8, 10).toIntOrNull() ?: return null
    val separator = text[10]
    if (separator != 'T' && separator != 't' && separator != ' ') return null
    val hour = text.substring(11, 13).toIntOrNull() ?: return null
    if (text[13] != ':') return null
    val minute = text.substring(14, 16).toIntOrNull() ?: return null
    if (text[16] != ':') return null
    val second = text.substring(17, 19).toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31 || hour > 23 || minute > 59 || second > 60) return null

    var index = 19
    var millis = 0
    if (index < text.length && (text[index] == '.' || text[index] == ',')) {
        index++
        var digits = 0
        var scale = 100
        while (index < text.length && text[index].isDigit()) {
            if (digits < 3) {
                millis += (text[index] - '0') * scale
                scale /= 10
            }
            digits++
            index++
        }
        if (digits == 0) return null
    }

    val offsetMinutes =
        when {
            index >= text.length -> 0
            text[index] == 'Z' || text[index] == 'z' -> 0
            text[index] == '+' || text[index] == '-' -> {
                val sign = if (text[index] == '-') -1 else 1
                index++
                if (index + 1 >= text.length) return null
                val offsetHours = text.substring(index, index + 2).toIntOrNull() ?: return null
                index += 2
                if (index < text.length && text[index] == ':') index++
                val offsetRemainder =
                    if (index + 1 < text.length) {
                        text.substring(index, index + 2).toIntOrNull() ?: return null
                    } else {
                        0
                    }
                sign * (offsetHours * 60 + offsetRemainder)
            }

            else -> return null
        }

    return epochDaysFromCivil(year, month, day) * DAY_MS +
        hour * HOUR_MS +
        minute * MINUTE_MS +
        second * 1_000L +
        millis -
        offsetMinutes * MINUTE_MS
}

/** [value] rounded down to the nearest multiple of [unit], also for negative values. */
private fun floorToMultiple(
    value: Long,
    unit: Long,
): Long {
    val remainder = value % unit
    return if (remainder < 0) value - remainder - unit else value - remainder
}

private data class CivilDate(
    val year: Int,
    val month: Int,
    val day: Int,
)

/** Days since 1970-01-01 for a Gregorian date (Howard Hinnant's `days_from_civil`). */
internal fun epochDaysFromCivil(
    year: Int,
    month: Int,
    day: Int,
): Long {
    val adjustedYear = year - if (month <= 2) 1 else 0
    val era = (if (adjustedYear >= 0) adjustedYear else adjustedYear - 399) / 400
    val yearOfEra = adjustedYear - era * 400
    val dayOfYear = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    return (era.toLong() * 146_097L + dayOfEra - 719_468L)
}

/** The Gregorian date of [epochDays] (Howard Hinnant's `civil_from_days`). */
private fun civilFromEpochDays(epochDays: Long): CivilDate {
    val shifted = epochDays + 719_468L
    val era = (if (shifted >= 0) shifted else shifted - 146_096L) / 146_097L
    val dayOfEra = shifted - era * 146_097L
    val yearOfEra =
        (dayOfEra - dayOfEra / 1_460L + dayOfEra / 36_524L - dayOfEra / 146_096L) / 365L
    var year = (yearOfEra + era * 400L).toInt()
    val dayOfYear = dayOfEra - (365L * yearOfEra + yearOfEra / 4L - yearOfEra / 100L)
    val monthPosition = (5L * dayOfYear + 2L) / 153L
    val day = (dayOfYear - (153L * monthPosition + 2L) / 5L + 1L).toInt()
    val month = (monthPosition + if (monthPosition < 10L) 3L else -9L).toInt()
    if (month <= 2) year += 1
    return CivilDate(year = year, month = month, day = day)
}
