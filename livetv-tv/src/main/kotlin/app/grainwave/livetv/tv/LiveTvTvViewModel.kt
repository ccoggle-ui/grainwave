// SPDX-License-Identifier: AGPL-3.0-or-later
// Portions adapted from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.tv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.GuideEffectSink
import app.grainwave.livetv.guide.GuideFocusScheduler
import app.grainwave.livetv.guide.GuideStateMachine
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.guide.alignToThirtyMinutesUtcMs as alignGuideToThirtyMinutesUtcMs
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.tv.actions.isLocalChannelId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow

/** Step size for guide window alignment and 30-minute timeline ticks. */
const val GUIDE_TIME_STEP_MS: Long = app.grainwave.livetv.guide.GUIDE_TIME_STEP_MS

/** Default visible guide span rendered by the grid and header (3 hours = six 30-minute ticks). */
const val DEFAULT_GUIDE_WINDOW_DURATION_MS: Long = app.grainwave.livetv.guide.DEFAULT_GUIDE_WINDOW_DURATION_MS

/** Horizontal prefetch radius around the focused time window (±2 three-hour windows). */
const val GUIDE_HORIZONTAL_WINDOW_RADIUS: Int = app.grainwave.livetv.guide.GUIDE_HORIZONTAL_WINDOW_RADIUS

/** Vertical prefetch radius around the focused channel row (±30 rows). */
const val GUIDE_VERTICAL_PREFETCH_ROWS: Int = app.grainwave.livetv.guide.GUIDE_VERTICAL_PREFETCH_ROWS

/** Aligns [epochMs] down to the nearest 30-minute UTC boundary. */
fun alignToThirtyMinutesUtcMs(epochMs: Long): Long = alignGuideToThirtyMinutesUtcMs(epochMs)

/** The guide state shared with the phone; the TV screens keep the name they were written against. */
typealias GuideUiState = app.grainwave.livetv.guide.GuideUiState

/** Error reported when loading guide programme windows fails with no cached fallback. */
typealias GuideLoadError = app.grainwave.livetv.guide.GuideLoadError

/** User intents handled by [LiveTvTvViewModel]. */
sealed interface GuideAction {
    data class SelectGroup(
        val groupId: String,
    ) : GuideAction

    data class ShiftWindow(
        val deltaMs: Long,
    ) : GuideAction

    data class SetWindowStart(
        val startUtcMs: Long,
    ) : GuideAction

    data object JumpToNow : GuideAction

    data class MoveFocus(
        val row: Int,
        val column: Int,
    ) : GuideAction

    data class FocusChannel(
        val channelId: String,
    ) : GuideAction

    data class FocusProgramme(
        val row: Int,
        val column: Int,
        val programme: GuideProgrammeDto?,
    ) : GuideAction

    data class RequestPreview(
        val channel: LiveChannelEntity,
        val programme: GuideProgrammeDto? = null,
    ) : GuideAction

    data class ActivateProgramme(
        val channel: LiveChannelEntity,
        val programme: GuideProgrammeDto?,
    ) : GuideAction

    data class TuneChannel(
        val channel: LiveChannelEntity,
    ) : GuideAction

    data class RequestReminder(
        val channel: LiveChannelEntity,
        val programme: GuideProgrammeDto,
    ) : GuideAction

    data class ToggleFavorite(
        val channelId: String,
    ) : GuideAction

    /** Drops the preview target, e.g. when the guide is left for another screen. */
    data object ClearPreview : GuideAction

    data object Refresh : GuideAction
}

/** One-shot side effects emitted by [LiveTvTvViewModel] for tuning, reminder and action-menu requests. */
sealed interface GuideEffect {
    data class TuneChannel(
        val channelId: Int,
        val channelName: String,
        val displayNumber: String,
        val logoUrl: String?,
    ) : GuideEffect

    data class RequestReminder(
        val channelId: String,
        val channelName: String,
        val programme: GuideProgrammeDto,
    ) : GuideEffect

    /** A long press on a channel row or guide cell: open the channel actions menu for it. */
    data class ShowChannelActions(
        val channelId: String,
        val programme: GuideProgrammeDto?,
    ) : GuideEffect
}

/**
 * Central state holder for the Android TV Live TV guide and zapping flows.
 *
 * The guide logic lives in [GuideStateMachine] in `:livetv-core`, shared with the phone guide.
 * This ViewModel owns the TV-only pieces: the [GuideEffect] channel the screens collect, and the
 * [GuideAction] dispatcher the stateless components call.
 */
class LiveTvTvViewModel(
    private val channelRepository: ChannelRepository,
    private val guideChannelSource: GuideChannelSource,
    private val guideWindowCache: GuideWindowCache,
    private val guideWindowLoader: GuideWindowLoader,
    private val clockMs: () -> Long = System::currentTimeMillis,
    focusDebounceMs: Long = GuideFocusScheduler.DEFAULT_DEBOUNCE_MS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _effects = Channel<GuideEffect>(Channel.BUFFERED)

    /** One-shot tune and reminder requests triggered from the guide or search/OSD surfaces. */
    val effects: Flow<GuideEffect> = _effects.receiveAsFlow()

    /** Routes the state machine's requests into [effects]; the order of emission is unchanged. */
    private inner class TvGuideEffects : GuideEffectSink {
        override fun tuneChannel(channelId: Int, channelName: String, displayNumber: String, logoUrl: String?) {
            _effects.trySend(
                GuideEffect.TuneChannel(
                    channelId = channelId,
                    channelName = channelName,
                    displayNumber = displayNumber,
                    logoUrl = logoUrl,
                ),
            )
        }

        override fun requestReminder(channelId: String, channelName: String, programme: GuideProgrammeDto) {
            // Local (direct-source) channels have no gateway reminder to save; drop silently.
            if (isLocalChannelId(channelId)) return
            _effects.trySend(
                GuideEffect.RequestReminder(
                    channelId = channelId,
                    channelName = channelName,
                    programme = programme,
                ),
            )
        }

        override fun showChannelActions(channelId: String, programme: GuideProgrammeDto?) {
            _effects.trySend(GuideEffect.ShowChannelActions(channelId = channelId, programme = programme))
        }
    }

    private val machine = GuideStateMachine(
        scope = viewModelScope,
        channelRepository = guideChannelSource,
        guideWindowCache = guideWindowCache,
        guideWindowLoader = guideWindowLoader,
        clockMs = clockMs,
        focusDebounceMs = focusDebounceMs,
        ioDispatcher = ioDispatcher,
        effects = TvGuideEffects(),
    )

    /** Observable guide state for TV guide screens, group rail, header, preview, and OSD. */
    val state: StateFlow<GuideUiState> = machine.state

    /** The epoch clock the guide reads for "now"; the screen re-reads it as its ticker advances. */
    val nowUtcMs: Long
        get() = machine.nowUtcMs

    /** Dispatches a [GuideAction] from stateless UI components. */
    fun onAction(action: GuideAction) {
        when (action) {
            is GuideAction.SelectGroup -> machine.selectGroup(action.groupId)
            is GuideAction.ShiftWindow -> machine.shiftWindow(action.deltaMs)
            is GuideAction.SetWindowStart -> machine.setWindowStart(action.startUtcMs)
            GuideAction.JumpToNow -> machine.jumpToNow()
            is GuideAction.MoveFocus -> machine.moveFocus(action.row, action.column)
            is GuideAction.FocusChannel -> machine.focusChannelById(action.channelId)
            is GuideAction.FocusProgramme -> machine.focusProgramme(action.row, action.column, action.programme)
            is GuideAction.RequestPreview -> machine.requestPreview(action.channel, action.programme)
            is GuideAction.ActivateProgramme -> machine.activateProgramme(action.channel, action.programme)
            is GuideAction.TuneChannel -> machine.tuneChannel(action.channel)
            is GuideAction.RequestReminder -> machine.requestReminder(action.channel, action.programme)
            is GuideAction.ToggleFavorite -> machine.toggleFavorite(action.channelId)
            GuideAction.ClearPreview -> machine.clearPreview()
            GuideAction.Refresh -> machine.refresh()
        }
    }

    /** Clears the preview target. Emits no effect; the preview pane then has nothing to show. */
    fun clearPreview() = machine.clearPreview()

    /**
     * The guide grid has placed its first row. Forwards to the machine, which releases the
     * local source's deferred full-catalog load now that first paint is done.
     */
    fun onGuideFirstPaint() = machine.onGuideFirstPaint()

    /**
     * Emits [GuideEffect.ShowChannelActions] for a long press on [channel] at [programme]
     * (null on an empty cell).
     */
    fun onLongPress(channel: LiveChannelEntity, programme: GuideProgrammeDto?) =
        machine.onLongPress(channel, programme)

    /**
     * The full custom channel order to send to `/me/channel-order`, which replaces every position.
     *
     * Walks the gateway groups in group order and puts [editedIds] in place of the edited group's
     * segment; every other group keeps its current order, so saving one group cannot drop another's.
     */
    fun fullCustomOrder(editedGroupId: String, editedIds: List<String>): List<String> =
        machine.fullCustomOrder(editedGroupId, editedIds)

    /**
     * Switches the active channel group, resets focus to `(0, 0)`, updates visible channel rows
     * immediately, and triggers guide window loading for the new group.
     */
    fun selectGroup(groupId: String) = machine.selectGroup(groupId)

    /** Shifts the visible guide window by [deltaMs], aligned down to 30 minutes, and loads windows. */
    fun shiftWindow(deltaMs: Long) = machine.shiftWindow(deltaMs)

    /** Moves the visible guide window start to [startUtcMs] (aligned to 30 minutes) and loads windows. */
    fun setWindowStart(startUtcMs: Long) = machine.setWindowStart(startUtcMs)

    /** Aligns the guide window back to the current 30-minute slot and loads windows. */
    fun jumpToNow() = machine.jumpToNow()

    /**
     * Moves grid focus to `(row, column)`, updates the focused channel/programme, and schedules
     * debounced prefetch through [GuideFocusScheduler].
     */
    fun moveFocus(row: Int, column: Int) = machine.moveFocus(row, column)

    /**
     * Focuses the programme airing at [nowMs] on [row] of the machine's current list, for the initial focus of
     * a fresh guide. Returns the column focused, or null when nothing was focused.
     */
    fun focusAiringProgramme(row: Int, nowMs: Long): Int? = machine.focusAiringProgramme(row, nowMs)

    /** Moves focus to the row matching [channelId] (used when returning from fullscreen player). */
    fun focusChannelById(channelId: String) = machine.focusChannelById(channelId)

    /**
     * Returns the guide to [channelId] in one state update, preferring [preferredGroupId],
     * then the current group, then All, then [preferredGroupId] if it still exists.
     */
    fun returnToChannel(channelId: String, preferredGroupId: String?) =
        machine.returnToChannel(channelId, preferredGroupId)

    /**
     * Records focus on an explicit [programme] cell at `(row, column)` and feeds [GuideFocusScheduler].
     */
    fun focusProgramme(row: Int, column: Int, programme: GuideProgrammeDto?) =
        machine.focusProgramme(row, column, programme)

    /**
     * Updates the preview pane target for [channel] and optional [programme]. When [programme] is
     * `null`, resolves the currently airing programme at [clockMs] if cached.
     */
    fun requestPreview(channel: LiveChannelEntity, programme: GuideProgrammeDto? = null) =
        machine.requestPreview(channel, programme)

    /**
     * Handles OK/click on [programme] for [channel]: future programmes emit a reminder request,
     * while airing or empty ("No data") cells tune the channel.
     */
    fun activateProgramme(channel: LiveChannelEntity, programme: GuideProgrammeDto?) =
        machine.activateProgramme(channel, programme)

    /** Emits a one-shot tune request for [channel]. */
    fun tuneChannel(channel: LiveChannelEntity) = machine.tuneChannel(channel)

    /** Emits a one-shot reminder request for [programme] on [channel]. */
    fun requestReminder(channel: LiveChannelEntity, programme: GuideProgrammeDto) =
        machine.requestReminder(channel, programme)

    /** Toggles [channelId] in the caller's `/me/favorites` list. */
    fun toggleFavorite(channelId: String) = machine.toggleFavorite(channelId)

    /** Revalidates the channel catalog and forces a reload of the focused guide windows. */
    fun refresh() = machine.refresh()

    override fun onCleared() {
        machine.close()
        super.onCleared()
    }
}
