// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.common.player

import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.playback.nextPlaybackPartFileId

/**
 * End-of-title sleep choice for movies and episodes on phone and TV.
 */
enum class EndOfTitleSleepKind(@StringRes val labelRes: Int) {
    Episode(CommonR.string.grainwave_sleepTimer_endOfEpisode),
    Movie(CommonR.string.grainwave_sleepTimer_endOfMovie),
}

/**
 * Returns the end-of-title choice for the currently playing item, or `null`
 * when the choice must be hidden:
 * - in a Watch Party,
 * - whenever the title's end is unknown to this device (for example while the
 *   phone controls another device or casts playback),
 * - for trailers, extras, or unknown/unloaded titles.
 */
fun resolveEndOfTitleSleepKind(
    contentId: String,
    contentType: String?,
    localIsEpisode: Boolean = false,
    localIsMovie: Boolean = false,
    inWatchParty: Boolean = false,
    titleEndKnownToDevice: Boolean = true,
): EndOfTitleSleepKind? {
    if (contentId.isBlank() || inWatchParty || !titleEndKnownToDevice) return null
    return when {
        contentType.equals("episode", ignoreCase = true) || localIsEpisode -> EndOfTitleSleepKind.Episode
        contentType.equals("movie", ignoreCase = true) || localIsMovie -> EndOfTitleSleepKind.Movie
        else -> null
    }
}

/**
 * True when [currentFileId] is part of a multi-part movie or split episode with
 * another part still queued to play after it.
 */
fun titleHasRemainingPart(
    versions: List<FileVersion>,
    currentFileId: Int?,
    shuffleNextPartFileId: Int? = null,
): Boolean = shuffleNextPartFileId != null || nextPlaybackPartFileId(versions, currentFileId) != null

/**
 * Live state of the end-of-title sleep timer.
 */
sealed interface EndOfTitleSleepState {
    data object Idle : EndOfTitleSleepState
    data class Active(
        val contentId: String,
        val kind: EndOfTitleSleepKind,
    ) : EndOfTitleSleepState
}

/** Active kind for UI readouts, or `null` when idle. */
val EndOfTitleSleepState.activeKind: EndOfTitleSleepKind?
    get() = (this as? EndOfTitleSleepState.Active)?.kind

/**
 * Per-player state machine for the "End of episode" / "End of movie" sleep
 * choice.
 *
 * - Scoped to the [EndOfTitleSleepState.Active.contentId] playing when chosen:
 *   reloading the same title (quality change, retry, audio reload, version
 *   switch, or a later part of a multi-part title) keeps it armed.
 * - Switching to another title, starting another title by hand, entering a
 *   Watch Party, casting, choosing a minutes timer, cancelling, or closing the
 *   player clears it.
 * - While armed (and after taking effect on the finished title),
 *   [suppressesAutoAdvance] returns `true` so every self-starting path behaves
 *   as though "autoplay next" is off, without changing the saved preference.
 * - When the final part finishes ([onPlaybackEnded] with `hasMoreParts = false`),
 *   [state] clears immediately to [EndOfTitleSleepState.Idle] while a one-title
 *   latch prevents late next-episode / shuffle lookups for that finished title
 *   from starting a countdown.
 */
class EndOfTitleSleepTimer {
    private val _state = MutableStateFlow<EndOfTitleSleepState>(EndOfTitleSleepState.Idle)
    val state: StateFlow<EndOfTitleSleepState> = _state.asStateFlow()

    private var completedContentId: String? = null

    /** Arms end-of-title sleep for [contentId] if [kind] is offered. */
    fun arm(contentId: String, kind: EndOfTitleSleepKind?): Boolean {
        if (contentId.isBlank() || kind == null) return false
        completedContentId = null
        _state.value = EndOfTitleSleepState.Active(contentId = contentId, kind = kind)
        return true
    }

    /** Clears both the active choice and any finished-title latch. */
    fun clear() {
        completedContentId = null
        if (_state.value != EndOfTitleSleepState.Idle) {
            _state.value = EndOfTitleSleepState.Idle
        }
    }

    /**
     * Notifies that playback is loading [contentId]. Same-title loads keep the
     * armed choice; loading any other title clears it and any finished latch.
     */
    fun onContentLoading(contentId: String) {
        val current = _state.value
        if (current is EndOfTitleSleepState.Active && current.contentId != contentId) {
            _state.value = EndOfTitleSleepState.Idle
        }
        if (completedContentId != null && completedContentId != contentId) {
            completedContentId = null
        }
    }

    /** Clears the choice when the current playback surface can no longer use it. */
    fun onAvailabilityChanged(available: Boolean) {
        if (!available) clear()
    }

    /**
     * True when automatic next-title behaviour (countdown, credits-skip
     * advance, shuffle advance) must be suppressed for [contentId].
     */
    fun suppressesAutoAdvance(contentId: String): Boolean {
        if (contentId.isBlank()) return false
        val current = _state.value
        if (current is EndOfTitleSleepState.Active && current.contentId == contentId) return true
        return completedContentId == contentId
    }

    /**
     * Called when [contentId] genuinely ends (`STATE_ENDED`, after early-end
     * checks). Multi-part titles stay armed until the final part ends; once
     * the final part ends, [state] clears to [EndOfTitleSleepState.Idle] and
     * [completedContentId] holds the suppression latch for that finished title.
     *
     * Returns `true` when the timer took effect on this end event.
     */
    fun onPlaybackEnded(contentId: String, hasMoreParts: Boolean): Boolean {
        val current = _state.value
        if (current !is EndOfTitleSleepState.Active || current.contentId != contentId) return false
        if (hasMoreParts) return false
        completedContentId = contentId
        _state.value = EndOfTitleSleepState.Idle
        return true
    }
}
