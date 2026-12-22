// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract

/** The words the sports screens draw for a game's status, so the caller can localize them. */
data class SportsLabels(
    val live: String,
    val liveHidden: String,
    val final: String,
    val postponed: String,
    val canceled: String,
    val delayed: String,
    val tbd: String,
)

/**
 * Spoiler-mode rules for sports text.
 *
 * With `hideScores` set, no score, record, clock or winner emphasis reaches the text. Callers leave
 * those values out of the composition instead of drawing them transparent, so nothing is readable
 * by a screen reader either.
 */
object SportsSpoiler {
    /** True when a score may be drawn for a game in [state]. */
    fun shouldShowScore(
        state: String,
        hideScores: Boolean,
    ): Boolean {
        if (hideScores) return false
        return when (SportsContract.normalizeGameState(state)) {
            SportsContract.STATE_IN,
            SportsContract.STATE_POST,
            SportsContract.STATE_DELAYED,
            -> true
            else -> false
        }
    }

    /** True when a game in [state] has a score that only [hideScores] keeps off the screen. */
    fun isScoreHidden(
        state: String,
        hideScores: Boolean,
    ): Boolean = hideScores && shouldShowScore(state = state, hideScores = false)

    /** True when [team] won a finished game and its emphasis may be drawn. */
    fun isWinnerEmphasis(
        team: ScheduleTeamDto?,
        state: String,
        hideScores: Boolean,
    ): Boolean {
        if (hideScores || team?.winner != true) return false
        return SportsContract.normalizeGameState(state) == SportsContract.STATE_POST
    }

    /** The team's score, or null while scores are hidden or the team has none. */
    fun visibleScore(
        team: ScheduleTeamDto?,
        hideScores: Boolean,
    ): String? {
        if (hideScores) return null
        return team?.score?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** The team's season record, or null while scores are hidden or the team has none. */
    fun visibleRecord(
        team: ScheduleTeamDto?,
        hideScores: Boolean,
    ): String? {
        if (hideScores) return null
        return team?.record?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * The status pill text. With scores hidden, the live clock and the final period suffix (such as
     * OT) are dropped with the score.
     */
    fun statusLabel(
        labels: SportsLabels,
        state: String,
        detail: String?,
        hideScores: Boolean,
        upcomingTimeLabel: String? = null,
    ): String {
        val trimmedDetail = detail?.trim()?.takeIf { it.isNotEmpty() }
        val trimmedTime = upcomingTimeLabel?.trim()?.takeIf { it.isNotEmpty() }
        return when (SportsContract.normalizeGameState(state)) {
            SportsContract.STATE_IN ->
                when {
                    hideScores -> labels.liveHidden
                    trimmedDetail != null && !trimmedDetail.equals(labels.live, ignoreCase = true) ->
                        "${labels.live} - $trimmedDetail"
                    else -> labels.live
                }
            SportsContract.STATE_POST -> if (hideScores) labels.final else trimmedDetail ?: labels.final
            SportsContract.STATE_PRE -> pendingLabel(labels, trimmedTime, trimmedDetail, hideScores)
            SportsContract.STATE_POSTPONED -> labels.postponed
            SportsContract.STATE_CANCELED -> labels.canceled
            SportsContract.STATE_DELAYED -> if (hideScores) labels.delayed else trimmedDetail ?: labels.delayed
            else -> pendingLabel(labels, trimmedTime, trimmedDetail, hideScores)
        }
    }

    private fun pendingLabel(
        labels: SportsLabels,
        trimmedTime: String?,
        trimmedDetail: String?,
        hideScores: Boolean,
    ): String = trimmedTime ?: (if (!hideScores) trimmedDetail ?: labels.tbd else labels.tbd)
}
