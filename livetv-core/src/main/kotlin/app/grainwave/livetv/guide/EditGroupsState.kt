// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One group the user can move and rename. [groupId] is the id overrides are stored under. */
data class EditableGroup(
    val groupId: Int,
    val name: String,
    val channelCount: Int,
)

/**
 * What the editor shows: the order being edited, the picked-up group, and the save state.
 * [saveFailed] is true after a failed write until the next pick-up or write.
 */
data class EditGroupsModel(
    val groups: List<EditableGroup>,
    val selectedId: Int? = null,
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
)

/** Stores group overrides for one source. Each call returns false when the write failed. */
interface GroupOverrideWriter {
    suspend fun setOrder(orderedGroupIds: List<Int>): Boolean

    suspend fun rename(groupId: Int, name: String?): Boolean

    suspend fun resetAll(): Boolean
}

/**
 * The groups that can be edited, in shown order. Favorites, All and custom lists are left out: overrides
 * never apply to them. Ids resolve as in `applyGroupOverrides`, so merged groups keep their negative id.
 */
fun editableGroups(groups: List<ChannelGroupView>): List<EditableGroup> =
    groups
        .filterNot { group ->
            group.isVirtual ||
                group.id == ChannelGroupIds.FAVORITES ||
                group.id == ChannelGroupIds.ALL ||
                ChannelGroupIds.isCustomList(group.id)
        }.mapNotNull { group ->
            val groupId = group.gatewayGroupId ?: group.id.toIntOrNull() ?: return@mapNotNull null
            EditableGroup(groupId = groupId, name = group.name, channelCount = group.count)
        }.distinctBy { it.groupId }

/**
 * The scope the shown catalog was read from, which is also the scope its overrides are stored under: a
 * channel row carries the cache partition its repository uses for both. Null until a channel is loaded.
 */
fun groupOverrideScope(groups: List<ChannelGroupView>): String? =
    groups.firstNotNullOfOrNull { group -> group.channels.firstOrNull()?.scope }

/**
 * Edit state for a source's channel groups, shared by TV and phone, with no Compose or Android types.
 *
 * Moving works as in `ChannelOrderEditorState`: [pickUp], [moveSelected], then [drop] to save or [cancel]
 * to restore the saved order. A drop that leaves the order as it was saves nothing, because saving an
 * order pins every group. [submitGroups] feeds in what the repository emits, including the result of
 * this editor's own writes.
 */
class EditGroupsState(
    groups: List<EditableGroup>,
    private val writer: GroupOverrideWriter,
) {
    private val stateLock = Any()
    private var committed: List<EditableGroup> = groups
    private var savingOrder: Boolean = false
    private val _model = MutableStateFlow(EditGroupsModel(groups = groups))
    val model: StateFlow<EditGroupsModel> = _model.asStateFlow()

    /** Takes the current groups. An order the user is changing stays; names, counts and membership update. */
    fun submitGroups(groups: List<EditableGroup>) {
        synchronized(stateLock) {
            val current = _model.value
            val previousIds = committed.ids()
            committed = groups
            val selectedId = current.selectedId?.takeIf { id -> groups.any { it.groupId == id } }
            val orderChanged = current.groups.ids() != previousIds
            val keepOrder = orderChanged && (savingOrder || selectedId != null)
            _model.value =
                current.copy(
                    groups = if (keepOrder) groups.inOrderOf(current.groups) else groups,
                    selectedId = selectedId,
                )
        }
    }

    fun pickUp(groupId: Int) {
        synchronized(stateLock) {
            val current = _model.value
            if (current.saving || current.groups.none { it.groupId == groupId }) return
            _model.value = current.copy(selectedId = groupId, saveFailed = false)
        }
    }

    fun moveSelected(delta: Int) {
        synchronized(stateLock) {
            val current = _model.value
            val selected = current.selectedId ?: return
            if (current.saving) return
            val from = current.groups.indexOfFirst { it.groupId == selected }
            val to = from + delta
            if (to !in current.groups.indices) return
            _model.value = current.copy(groups = current.groups.moved(from, to))
        }
    }

    fun cancel() {
        synchronized(stateLock) {
            val current = _model.value
            if (current.saving) return
            _model.value = current.copy(groups = committed, selectedId = null)
        }
    }

    /** Drops the picked-up group. Returns true when a changed order was stored. */
    suspend fun drop(): Boolean {
        val attempted =
            synchronized(stateLock) {
                val current = _model.value
                if (current.saving || current.selectedId == null) return false
                val ids = current.groups.ids()
                if (ids == committed.ids()) {
                    _model.value = current.copy(selectedId = null)
                    return false
                }
                savingOrder = true
                _model.value = current.copy(selectedId = null, saving = true, saveFailed = false)
                ids
            }
        var saved = false
        var cancelled = false
        try {
            saved = writer.setOrder(attempted)
            return saved
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            synchronized(stateLock) {
                savingOrder = false
                val current = _model.value
                if (saved) committed = current.groups
                _model.value =
                    current.copy(
                        groups = committed,
                        saving = false,
                        saveFailed = !saved && !cancelled,
                    )
            }
        }
    }

    /**
     * Stores [input] as the group's name; blank goes back to the server name. An unchanged name is not
     * stored, so a later rename on the server still shows.
     */
    suspend fun rename(groupId: Int, input: String): Boolean {
        val name = input.trim()
        synchronized(stateLock) {
            val current = _model.value
            if (current.saving || current.selectedId != null) return false
            val group = current.groups.firstOrNull { it.groupId == groupId } ?: return false
            if (name == group.name.trim()) return false
            _model.value = current.copy(saving = true, saveFailed = false)
        }
        return runClaimedWrite { writer.rename(groupId, name.ifEmpty { null }) }
    }

    /**
     * Goes back to the server name. The position stays: a saved order pins every group, so clearing one
     * group's position would send it to the end. [resetAll] brings back the server order.
     */
    suspend fun resetName(groupId: Int): Boolean = write { writer.rename(groupId, null) }

    /** Removes every stored name and position for the source. */
    suspend fun resetAll(): Boolean = write { writer.resetAll() }

    private suspend fun write(block: suspend () -> Boolean): Boolean {
        synchronized(stateLock) {
            val current = _model.value
            if (current.saving || current.selectedId != null) return false
            _model.value = current.copy(saving = true, saveFailed = false)
        }
        return runClaimedWrite(block)
    }

    private suspend fun runClaimedWrite(block: suspend () -> Boolean): Boolean {
        var saved = false
        var cancelled = false
        try {
            saved = block()
            return saved
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            synchronized(stateLock) {
                _model.value = _model.value.copy(saving = false, saveFailed = !saved && !cancelled)
            }
        }
    }

    private fun List<EditableGroup>.ids(): List<Int> = map { it.groupId }

    private fun List<EditableGroup>.moved(from: Int, to: Int): List<EditableGroup> =
        toMutableList().also { it.add(to, it.removeAt(from)) }

    /** Sorts by the position each group has in [draft]; groups new since then go last. */
    private fun List<EditableGroup>.inOrderOf(draft: List<EditableGroup>): List<EditableGroup> {
        val positions = draft.withIndex().associate { (index, group) -> group.groupId to index }
        return sortedBy { positions[it.groupId] ?: Int.MAX_VALUE }
    }
}
