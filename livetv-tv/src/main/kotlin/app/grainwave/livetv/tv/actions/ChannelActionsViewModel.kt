// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.actions

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.source.SourceCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** True when [channelId] is a negative local channel id allocated for a direct source. */
internal fun isLocalChannelId(channelId: String): Boolean =
    channelId.toIntOrNull()?.let { it < 0 } == true

/** Gateway-backed reminder writer for channel actions; dropped for local sources. */
interface ChannelReminderWriter {
    suspend fun addReminder(channelId: String, programme: GuideProgrammeDto): Boolean
}

/** Gateway-backed team follow writer for channel actions; dropped for local sources. */
interface ChannelFollowWriter {
    suspend fun toggleFollow(league: String, teamKey: String): Boolean
}

/**
 * The favorites slice of the active channel source the channel menu needs.
 *
 * A one-purpose view of the source rather than the source itself, because the caller's
 * favorites are replaced wholesale (the gateway's `PUT /me/favorites`, or the local source's
 * scoped Room rows): the menu has to read the caller's order first, then write the whole list
 * back. Declaring it here keeps [ChannelActionsViewModel] constructible in a JVM test without
 * Room, Ktor or a Silo session.
 */
interface ChannelFavorites {
    /** The caller's favorite channel ids in the caller's own order. */
    val favoriteIds: StateFlow<Set<String>>

    /**
     * Replaces the caller's favorites with [channelIds]. Returns false when the active source
     * rejected the write (offline, or `403` on the gateway), in which case the previous
     * favorites stay in place.
     */
    suspend fun setFavorites(channelIds: List<String>): Boolean
}

/**
 * [ChannelFavorites] over the guide's [GuideChannelSource], which in production is the
 * composite routing to the active local or gateway source: reads follow
 * `guideChannelSource.state`'s `favoriteIds`, and writes delegate to its `setFavorites`, so a
 * local (direct) source's favorites stay in its local Room scope and never reach the gateway.
 *
 * The adapter owns no scope of its own: [ChannelActionsViewModel] binds it to its
 * `viewModelScope` on init (see [bind]), and a caller that constructs the adapter outside a
 * view model passes its scope to the secondary constructor instead. Binding is idempotent
 * while a collection is active, and rebinds after the previous scope is cancelled.
 */
class GuideSourceFavorites(
    private val guideChannelSource: GuideChannelSource,
) : ChannelFavorites {
    private val _favoriteIds = MutableStateFlow<Set<String>>(emptySet())

    override val favoriteIds: StateFlow<Set<String>> = _favoriteIds.asStateFlow()

    private val bindLock = Any()
    private var collectJob: Job? = null

    /** Starts (once, while active) mirroring `guideChannelSource.state`'s favorite ids in [scope]. */
    internal fun bind(scope: CoroutineScope) {
        synchronized(bindLock) {
            if (collectJob?.isActive == true) return
            collectJob = scope.launch {
                guideChannelSource.state
                    .map { it.favoriteIds }
                    .distinctUntilChanged()
                    .collect { ids -> _favoriteIds.value = ids }
            }
        }
    }

    override suspend fun setFavorites(channelIds: List<String>): Boolean =
        guideChannelSource.setFavorites(channelIds)

    /** Creates the adapter already bound to [scope]: see [bind]. */
    constructor(guideChannelSource: GuideChannelSource, scope: CoroutineScope) :
        this(guideChannelSource) {
        bind(scope)
    }
}

/** Why a favorites write did not reach the active source, and what it was trying to do. */
@Immutable
data class FavoriteWriteError(
    val channelId: String,
    val wasFavorite: Boolean,
)

/**
 * State of the channel actions menu's favorites row.
 *
 * [favoriteIds] is the caller's order as the active source has it, with the pending toggle already
 * applied, so the row flips on the key press instead of after the round trip. [pendingFavoriteChannelId]
 * is the channel whose write is in flight; the dialog disables the row while it is set.
 */
@Immutable
data class ChannelActionsUiState(
    val favoriteIds: Set<String> = emptySet(),
    val pendingFavoriteChannelId: String? = null,
    val favoriteError: FavoriteWriteError? = null,
    val capabilities: SourceCapabilities = SourceCapabilities.GATEWAY,
) {
    /** True while a favorites write is in flight; further toggles are ignored until it lands. */
    val isWritingFavorites: Boolean
        get() = pendingFavoriteChannelId != null

    /** True when [channelId] is currently shown as a favorite. */
    fun isFavorite(channelId: String): Boolean = channelId in favoriteIds

    /** True when DVR recording is available for the active source. */
    val canRecord: Boolean
        get() = capabilities.canRecord

    /** True when programme reminders are available for the active source. */
    val canReminder: Boolean
        get() = capabilities.canReminders

    /** True when sports / team follows are available for the active source. */
    val canFollow: Boolean
        get() = capabilities.canSports
}

/**
 * Optimistic favorites writer for the long-press channel menu.
 *
 * The active source replaces the whole favorites list, so a toggle is one read of the caller's
 * order plus one write to it (the gateway's `PUT /me/favorites`, or the local source's Room
 * rows): adding appends the channel at the end of that order, removing drops it from where it
 * is. The state flips before the call and reverts if the source rejects it, leaving
 * [ChannelActionsUiState.favoriteError] behind so the menu can tell the viewer.
 *
 * Writes are serialised by refusing a toggle while one is in flight: the payload is the full list,
 * so two overlapping writes could resurrect a favorite the first one removed.
 */
class ChannelActionsViewModel(
    private val favorites: ChannelFavorites,
    private val capabilities: Flow<SourceCapabilities> = flowOf(SourceCapabilities.GATEWAY),
    private val reminderWriter: ChannelReminderWriter? = null,
    private val followWriter: ChannelFollowWriter? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(ChannelActionsUiState())
    val state: StateFlow<ChannelActionsUiState> = _state.asStateFlow()

    init {
        // The adapter mirroring the active source's favorites lives as long as this view model:
        // binding it here ties its collection to viewModelScope instead of a composition scope
        // that would die with the dialog while this view model is still retained.
        (favorites as? GuideSourceFavorites)?.bind(viewModelScope)
        viewModelScope.launch {
            favorites.favoriteIds.collect { ids ->
                // A source emission is authoritative unless our own write is still in flight;
                // adopting it then would undo the optimistic flip the viewer is looking at.
                if (_state.value.pendingFavoriteChannelId == null) {
                    _state.update { it.copy(favoriteIds = ids) }
                }
            }
        }
        viewModelScope.launch {
            capabilities.collect { caps ->
                _state.update { it.copy(capabilities = caps) }
            }
        }
    }

    /**
     * Adds [channelId] to the end of the caller's favorites, or removes it from where it is.
     *
     * Ignored while another write is pending. A rejected write restores the previous list and
     * records a [FavoriteWriteError].
     */
    fun toggleFavorite(channelId: String) {
        if (_state.value.isWritingFavorites) return
        val previous = _state.value.favoriteIds
        val wasFavorite = channelId in previous
        val next = if (wasFavorite) previous - channelId else previous + channelId
        _state.update {
            it.copy(
                favoriteIds = next,
                pendingFavoriteChannelId = channelId,
                favoriteError = null,
            )
        }
        viewModelScope.launch {
            val written = favorites.setFavorites(next.toList())
            if (written) {
                _state.update { it.copy(pendingFavoriteChannelId = null, favoriteError = null) }
            } else {
                _state.update {
                    it.copy(
                        favoriteIds = previous,
                        pendingFavoriteChannelId = null,
                        favoriteError = FavoriteWriteError(channelId = channelId, wasFavorite = wasFavorite),
                    )
                }
            }
        }
    }

    /** Drops [ChannelActionsUiState.favoriteError] once the menu has shown it. */
    fun dismissFavoriteError() {
        _state.update { it.copy(favoriteError = null) }
    }

    /**
     * Requests a programme reminder for [channelId]; dropped when the active source does not
     * support reminders or [channelId] is a negative local id.
     */
    fun requestReminder(channelId: String, programme: GuideProgrammeDto) {
        if (!_state.value.canReminder || isLocalChannelId(channelId)) return
        val writer = reminderWriter ?: return
        viewModelScope.launch {
            writer.addReminder(channelId = channelId, programme = programme)
        }
    }

    /**
     * Requests toggling a team follow; dropped when the active source does not support sports.
     */
    fun toggleFollow(league: String, teamKey: String) {
        if (!_state.value.canFollow) return
        val writer = followWriter ?: return
        viewModelScope.launch {
            writer.toggleFollow(league = league, teamKey = teamKey)
        }
    }
}
