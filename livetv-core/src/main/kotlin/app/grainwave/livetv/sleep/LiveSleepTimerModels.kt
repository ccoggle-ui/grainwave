// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sleep

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.parseGuideInstantMs

/** What the Live TV sleep timer is set to. */
sealed interface LiveSleepTimerChoice {
    /** Fixed countdown measured on a monotonic clock that includes device sleep. */
    data class Minutes(
        val minutes: Int,
    ) : LiveSleepTimerChoice {
        init {
            require(minutes > 0) { "minutes must be positive, got $minutes" }
        }
    }

    /** Stops when the watched programme reaches its guide end time (following behind-live and pauses). */
    data object EndOfProgramme : LiveSleepTimerChoice

    companion object {
        /** Standard duration options offered by phone and TV Live TV sleep timer pickers. */
        val PRESET_MINUTES: List<Int> = listOf(15, 30, 45, 60, 90)

        /** Typed [Minutes] entries corresponding to [PRESET_MINUTES]. */
        val MINUTE_PRESETS: List<Minutes> = PRESET_MINUTES.map(::Minutes)
    }
}

/** Current state of the process-wide Live TV sleep timer. */
sealed interface LiveSleepTimerState {
    /** No sleep timer is active. */
    data object Off : LiveSleepTimerState

    /**
     * A sleep timer is active.
     *
     * When counting down, [deadlineElapsedMs] holds the monotonic deadline (`elapsedRealtime` ms)
     * and [pausedRemainingMs] is null. When [choice] is [LiveSleepTimerChoice.EndOfProgramme] and
     * playback is paused, the timer waits: [deadlineElapsedMs] is null, [pausedRemainingMs] holds
     * the frozen time left, and [warning] is false until playback resumes.
     */
    data class Running(
        val choice: LiveSleepTimerChoice,
        val deadlineElapsedMs: Long?,
        val pausedRemainingMs: Long?,
        val warning: Boolean,
        val channelId: Int? = null,
        val tileSlot: Int? = null,
        val programmeEndUtcMs: Long? = null,
    ) : LiveSleepTimerState {
        /** True while an end-of-programme timer is waiting for paused playback to resume. */
        val paused: Boolean
            get() = deadlineElapsedMs == null

        /** Remaining time in milliseconds at [nowElapsedMs], or the held time while [paused]. */
        fun remainingMsAt(nowElapsedMs: Long): Long =
            deadlineElapsedMs?.let { (it - nowElapsedMs).coerceAtLeast(0L) }
                ?: (pausedRemainingMs ?: 0L).coerceAtLeast(0L)
    }
}

/** One-shot events emitted by [LiveSleepTimer]. Never replayed to late collectors. */
sealed interface LiveSleepTimerEvent {
    /** The timer reached its deadline; the running host should stop Live TV playback now. */
    data class Fired(
        val choice: LiveSleepTimerChoice,
    ) : LiveSleepTimerEvent
}

/** A guide programme covering the viewer's watched position, with parsed UTC epoch bounds. */
data class WatchedProgramme(
    val id: String,
    val title: String,
    val startUtcMs: Long,
    val endUtcMs: Long,
)

/**
 * Finds the guide programme covering [watchedUtcMs] using the guide's own start and end times
 * (never recording padding). Returns null when no valid guide programme covers [watchedUtcMs].
 */
fun findWatchedProgramme(
    programmes: List<GuideProgrammeDto>,
    watchedUtcMs: Long,
): WatchedProgramme? {
    for (programme in programmes) {
        val startMs = parseGuideInstantMs(programme.start) ?: continue
        val endMs = parseGuideInstantMs(programme.end) ?: continue
        if (endMs <= startMs) continue
        if (startMs <= watchedUtcMs && watchedUtcMs < endMs) {
            return WatchedProgramme(
                id = programme.id,
                title = programme.title.trim(),
                startUtcMs = startMs,
                endUtcMs = endMs,
            )
        }
    }
    return null
}
