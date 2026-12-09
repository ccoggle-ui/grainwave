// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.rail

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the editor shows: the order being edited, the picked-up channel, and the save state.
 * [rolledBack] is true after a failed save until the next pick-up.
 */
data class ChannelOrderEditorModel(
    val ids: List<String>,
    val selectedId: String? = null,
    val saving: Boolean = false,
    val rolledBack: Boolean = false,
)

/**
 * D-pad reorder state for one gateway group, with no Compose or Android types.
 *
 * [pickUp] selects a channel, [moveSelected] shifts it one row, [cancel] restores the saved order,
 * and [drop] saves the shown order through [save]. The shown order changes at once (optimistic);
 * when [save] returns false, or throws, the last saved order comes back. Moves and pick-ups are
 * ignored while a save is in flight.
 *
 * [save] receives the ids of the group being edited. The caller must send the whole custom order:
 * `/me/channel-order` replaces every position, so the other gateway groups' ids have to be sent
 * too, in their current order, or their custom order is lost.
 */
class ChannelOrderEditorState(
    committedIds: List<String>,
    private val save: suspend (List<String>) -> Boolean,
) {
    private var savedIds: List<String> = committedIds
    private val _model = MutableStateFlow(ChannelOrderEditorModel(ids = committedIds))
    val model: StateFlow<ChannelOrderEditorModel> = _model.asStateFlow()

    fun pickUp(channelId: String) {
        val current = _model.value
        if (current.saving || channelId !in current.ids) return
        _model.update { it.copy(selectedId = channelId, rolledBack = false) }
    }

    fun moveSelected(delta: Int) {
        val current = _model.value
        val selected = current.selectedId ?: return
        if (current.saving) return
        val from = current.ids.indexOf(selected)
        val to = from + delta
        if (to !in current.ids.indices) return
        _model.update { it.copy(ids = it.ids.swapped(from, to)) }
    }

    fun cancel() {
        val current = _model.value
        if (current.saving) return
        _model.update { it.copy(ids = savedIds, selectedId = null) }
    }

    /**
     * Saves the shown order and returns true when it was stored. Returns false without saving when
     * nothing is picked up or a save is already in flight. A thrown [save] restores the saved order
     * and rethrows.
     */
    suspend fun drop(): Boolean {
        val current = _model.value
        if (current.saving || current.selectedId == null) return false
        val attempted = current.ids
        _model.update { it.copy(selectedId = null, saving = true, rolledBack = false) }
        val saved =
            try {
                save(attempted)
            } catch (failure: Throwable) {
                _model.update { it.copy(ids = savedIds, saving = false, rolledBack = true) }
                throw failure
            }
        if (saved) savedIds = attempted
        _model.update {
            it.copy(ids = savedIds, saving = false, rolledBack = !saved)
        }
        return saved
    }

    private fun List<String>.swapped(
        a: Int,
        b: Int,
    ): List<String> = toMutableList().also { it[a] = this[b]; it[b] = this[a] }
}
