// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.parseGuideInstantMs

/** How long the channel banner stays up after a zap or an INFO press. */
const val LIVE_BANNER_TIMEOUT_MS: Long = 4_000L

/** How far back ended programmes are retained for the watched channel while paused or behind live. */
internal const val LIVE_PROGRAMME_HISTORY_WINDOW_MS: Long = 2L * 60L * 60L * 1_000L

/**
 * The banner's visibility, as a value: a zap shows it and starts a new [sequence]; the timer that
 * hides it carries the sequence it was started for, so a stale timer from an earlier zap cannot hide
 * the banner of a newer one.
 */
data class LiveBannerVisibility(
    val visible: Boolean = false,
    val sequence: Long = 0L,
) {
    /** The banner is shown again, with a fresh timer sequence. */
    fun shown(): LiveBannerVisibility = LiveBannerVisibility(visible = true, sequence = sequence + 1L)

    /** The timer for [expiredSequence] fired: hide only if no newer show replaced it. */
    fun expired(expiredSequence: Long): LiveBannerVisibility =
        if (expiredSequence == sequence) copy(visible = false) else this
}

/** One programme of a channel, with its times in epoch milliseconds. */
data class LiveProgrammeSpan(
    val title: String,
    val startMs: Long,
    val endMs: Long,
) {
    /** Share of the programme that has aired at [nowMs], from 0f to 1f. */
    fun progressAt(nowMs: Long): Float = ((nowMs - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0f, 1f)
}

/** The programme airing now and the one after it, for one channel. */
data class LiveNowNext(
    val now: LiveProgrammeSpan?,
    val next: LiveProgrammeSpan?,
)

/** Parses valid guide programmes into sorted [LiveProgrammeSpan]s once per guide update. */
internal fun parseProgrammeSpans(programmes: List<GuideProgrammeDto>): List<LiveProgrammeSpan> =
    programmes
        .mapNotNull { programme ->
            val start = parseGuideInstantMs(programme.start) ?: return@mapNotNull null
            val end = parseGuideInstantMs(programme.end) ?: return@mapNotNull null
            if (end <= start) return@mapNotNull null
            LiveProgrammeSpan(programme.title.trim(), start, end)
        }.sortedBy { it.startMs }

/**
 * Merges [incoming] guide programmes with [previous] parsed spans for the same channel, keeping
 * ended programmes from the last [historyWindowMs] that precede [incoming]'s first programme.
 */
internal fun mergeProgrammeHistory(
    previous: List<LiveProgrammeSpan>,
    incoming: List<GuideProgrammeDto>,
    nowMs: Long,
    historyWindowMs: Long = LIVE_PROGRAMME_HISTORY_WINDOW_MS,
): List<LiveProgrammeSpan> {
    val cutoffMs = nowMs - historyWindowMs
    val current = parseProgrammeSpans(incoming)
    val firstStartMs = current.firstOrNull()?.startMs
    val earlier = previous.filter { span ->
        span.endMs > cutoffMs && (firstStartMs == null || span.endMs <= firstStartMs)
    }
    return earlier + current
}

/** Picks the programme on air at [nowMs] and the one that follows it from already-parsed [spans]. */
internal fun liveNowNextFromSpans(
    spans: List<LiveProgrammeSpan>,
    nowMs: Long,
): LiveNowNext {
    val now = spans.firstOrNull { it.startMs <= nowMs && nowMs < it.endMs }
    val after = now?.endMs ?: nowMs
    val next = spans.firstOrNull { it.startMs >= after && it !== now }
    return LiveNowNext(now, next)
}

/** The programme title airing at [nowMs] from already-parsed [spans], or null when none airs. */
internal fun liveProgrammeTitleAt(
    spans: List<LiveProgrammeSpan>,
    nowMs: Long,
): String? = spans.firstOrNull { it.startMs <= nowMs && nowMs < it.endMs }?.title?.takeIf { it.isNotEmpty() }

/**
 * Picks the programme on air at [nowMs] and the one that follows it. Programmes whose times do not
 * parse, or that end before they start, are skipped. The next programme begins at or after the
 * end of the current one (or after [nowMs] when nothing airs).
 */
fun liveNowNext(
    programmes: List<GuideProgrammeDto>,
    nowMs: Long,
): LiveNowNext = liveNowNextFromSpans(parseProgrammeSpans(programmes), nowMs)

/** The strings and progress the banner draws for one channel. Built by the caller, never by the banner. */
data class LiveBannerContent(
    val number: String,
    val name: String,
    val logoUrl: String?,
    val nowTitle: String?,
    val nowProgress: Float?,
    val nextTitle: String?,
)

/** Builds the banner content for a cached channel and already-parsed [spans] at [nowMs]. */
internal fun liveBannerContentFromSpans(
    channel: LiveChannelEntity,
    spans: List<LiveProgrammeSpan>,
    nowMs: Long,
): LiveBannerContent {
    val nowNext = liveNowNextFromSpans(spans, nowMs)
    return LiveBannerContent(
        number = channel.displayNumber,
        name = channel.name.trim(),
        logoUrl = channel.logoUrl?.takeIf { it.isNotBlank() },
        nowTitle = nowNext.now?.title?.takeIf { it.isNotEmpty() },
        nowProgress = nowNext.now?.progressAt(nowMs),
        nextTitle = nowNext.next?.title?.takeIf { it.isNotEmpty() },
    )
}

/** Builds the banner content for a cached channel and its guide programmes at [nowMs]. */
fun liveBannerContent(
    channel: LiveChannelEntity,
    programmes: List<GuideProgrammeDto>,
    nowMs: Long,
): LiveBannerContent = liveBannerContentFromSpans(channel, parseProgrammeSpans(programmes), nowMs)
