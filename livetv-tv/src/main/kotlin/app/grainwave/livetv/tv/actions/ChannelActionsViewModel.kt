// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.actions

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.grainwave.livetv.repository.ChannelRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The favorites slice of [ChannelRepository] the channel menu needs.
 *
 * A one-purpose view of the repository rather than the repository itself, because the caller's
 * favorites are replaced wholesale by `PUT /me/favorites`: the menu has to read the caller's order
 * first, then write the whole list back. Declaring it here keeps [ChannelActionsViewModel]
 * constructible in a JVM test without Room, Ktor or a Silo session.
 */
interface ChannelFavorites {
    /** The caller's favorite channel ids in the caller's own order. */
    val favoriteIds: StateFlow<Set<String>>

    /**
     * Replaces the caller's favorites with [channelIds]. Returns false when the gateway rejected
     * the write (offline, or `403`), in which case the previous favorites stay in place.
     */
    suspend fun setFavorites(channelIds: List<String>): Boolean
}

/** [ChannelFavorites] over the real repository: the write reaches `PUT /me/favorites`. */
class ChannelRepositoryFavorites(
    private val channelRepository: ChannelRepository,
) : ChannelFavorites {
    override val favoriteIds: StateFlow<Set<String>> = channelRepository.favoriteIds

    override suspend fun setFavorites(channelIds: List<String>): Boolean =
        channelRepository.setFavorites(channelIds)
}

/** Why a favorites write did not reach the gateway, and what it was trying to do. */
@Immutable
data class FavoriteWriteError(
    val channelId: String,
    val wasFavorite: Boolean,
)

/**
 * State of the channel actions menu's favorites row.
 *
 * [favoriteIds] is the caller's order as the repository has it, with the pending toggle already
 * applied, so the row flips on the key press instead of after the round trip. [pendingFavoriteChannelId]
 * is the channel whose write is in flight; the dialog disables the row while it is set.
 */
@Immutable
data class ChannelActionsUiState(
    val favoriteIds: Set<String> = emptySet(),
    val pendingFavoriteChannelId: String? = null,
    val favoriteError: FavoriteWriteError? = null,
) {
    /** True while a favorites write is in flight; further toggles are ignored until it lands. */
    val isWritingFavorites: Boolean
        get() = pendingFavoriteChannelId != null

    /** True when [channelId] is currently shown as a favorite. */
    fun isFavorite(channelId: String): Boolean = channelId in favoriteIds
}

/**
 * Optimistic favorites writer for the long-press channel menu.
 *
 * The gateway replaces the whole favorites list, so a toggle is one read of the caller's order plus
 * one `PUT /me/favorites`: adding appends the channel at the end of that order, removing drops it
 * from where it is. The state flips before the call and reverts if the gateway rejects it, leaving
 * [ChannelActionsUiState.favoriteError] behind so the menu can tell the viewer.
 *
 * Writes are serialised by refusing a toggle while one is in flight: the payload is the full list,
 * so two overlapping writes could resurrect a favorite the first one removed.
 */
class ChannelActionsViewModel(
    private val favorites: ChannelFavorites,
) : ViewModel() {
    private val _state = MutableStateFlow(ChannelActionsUiState())
    val state: StateFlow<ChannelActionsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            favorites.favoriteIds.collect { ids ->
                // A repository emission is authoritative unless our own write is still in flight;
                // adopting it then would undo the optimistic flip the viewer is looking at.
                if (_state.value.pendingFavoriteChannelId == null) {
                    _state.update { it.copy(favoriteIds = ids) }
                }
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
                _state.update { it.copy(pendingFavoriteChannelId = null) }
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
}
