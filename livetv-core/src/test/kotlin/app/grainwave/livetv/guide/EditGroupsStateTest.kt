// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditGroupsStateTest {
    private val writer = FakeWriter()

    @Test
    fun editableGroupsLeavesOutVirtualGroupsAndKeepsNegativeIds() {
        val groups =
            listOf(
                ChannelGroupView(id = ChannelGroupIds.FAVORITES, name = "Favorites", order = 0),
                ChannelGroupView(id = ChannelGroupIds.forList(4), name = "Weekend", order = 1),
                ChannelGroupView(id = ChannelGroupIds.ALL, name = "All", order = 2),
                ChannelGroupView(id = "99", name = "Virtual", order = 3, isVirtual = true),
                ChannelGroupView(id = "merged", name = "Sports", order = 4, gatewayGroupId = -7, totalCount = 12),
                ChannelGroupView(id = "-8", name = "News", order = 5),
            )

        assertEquals(
            listOf(EditableGroup(-7, "Sports", 12), EditableGroup(-8, "News", 0)),
            editableGroups(groups),
        )
    }

    @Test
    fun scopeComesFromTheFirstLoadedChannel() {
        val channel =
            LiveChannelEntity(scope = "src:abc", channelId = "1", sortIndex = 0, number = 1.0, name = "One", groupId = 10)
        val groups =
            listOf(
                ChannelGroupView(id = ChannelGroupIds.FAVORITES, name = "Favorites", order = 0, isVirtual = true),
                ChannelGroupView(id = ChannelGroupIds.ALL, name = "All", order = 1, channels = listOf(channel)),
            )

        assertEquals("src:abc", groupOverrideScope(groups))
        assertNull(groupOverrideScope(groups.take(1)))
    }

    @Test
    fun dropSavesTheMovedOrderWithNegativeIds() =
        runTest {
            val state = state(-1, 2, 3)

            state.pickUp(-1)
            state.moveSelected(1)
            state.moveSelected(1)
            state.moveSelected(1)

            assertTrue(state.drop())
            assertEquals(listOf("order [2, 3, -1]"), writer.calls)
            assertEquals(listOf(2, 3, -1), state.shownIds())
            assertNull(state.model.value.selectedId)
        }

    @Test
    fun dropWithoutANetMoveSavesNothing() =
        runTest {
            val state = state(1, 2, 3)

            state.pickUp(2)
            assertFalse(state.drop())
            assertNull(state.model.value.selectedId)

            state.pickUp(2)
            state.moveSelected(-1)
            state.moveSelected(1)
            assertFalse(state.drop())

            assertEquals(emptyList<String>(), writer.calls)
        }

    @Test
    fun cancelRestoresTheOrderWithoutSaving() {
        val state = state(1, 2, 3)

        state.pickUp(3)
        state.moveSelected(-1)
        state.cancel()

        assertEquals(listOf(1, 2, 3), state.shownIds())
        assertNull(state.model.value.selectedId)
        assertEquals(emptyList<String>(), writer.calls)
    }

    @Test
    fun failedSaveRestoresTheOrder() =
        runTest {
            val state = state(1, 2)
            writer.succeeds = false

            state.pickUp(1)
            state.moveSelected(1)
            assertFalse(state.drop())

            assertEquals(listOf(1, 2), state.shownIds())
            assertTrue(state.model.value.saveFailed)
            assertFalse(state.model.value.saving)
        }

    @Test
    fun refreshDuringAMoveKeepsTheDraftAndUpdatesTheRest() =
        runTest {
            val state = state(1, 2, 3)
            state.pickUp(1)
            state.moveSelected(1)

            state.submitGroups(listOf(group(4), group(1), group(2, name = "Renamed")))

            assertEquals(listOf(2, 1, 4), state.shownIds())
            assertEquals("Renamed", state.model.value.groups.first().name)
            assertEquals(1, state.model.value.selectedId)

            state.submitGroups(listOf(group(4), group(2)))
            assertNull("the picked-up group is gone", state.model.value.selectedId)
            assertEquals(listOf(4, 2), state.shownIds())
        }

    @Test
    fun refreshBeforeTheFirstMoveDoesNotCountAsAMove() =
        runTest {
            val state = state(1, 2)
            state.pickUp(1)

            state.submitGroups(listOf(group(3), group(1), group(2)))
            assertFalse(state.drop())

            assertEquals(listOf(3, 1, 2), state.shownIds())
            assertEquals(emptyList<String>(), writer.calls)
        }

    @Test
    fun renameTrimsClearsOnBlankAndSkipsAnUnchangedName() =
        runTest {
            val state = state(-1, 2)

            assertTrue(state.rename(-1, "  Sports  "))
            assertTrue(state.rename(-1, "   "))
            assertFalse(state.rename(2, " Group 2 "))

            assertEquals(listOf("rename -1 Sports", "rename -1 null"), writer.calls)
        }

    @Test
    fun resetNameKeepsTheSavedPosition() =
        runTest {
            val state = state(1, 2)

            assertTrue(state.resetName(2))

            assertEquals(listOf("rename 2 null"), writer.calls)
            assertEquals(listOf(1, 2), state.shownIds())
        }

    @Test
    fun nothingIsRenamedOrResetWhileAGroupIsPickedUp() =
        runTest {
            val state = state(1, 2)
            state.pickUp(1)

            assertFalse(state.rename(2, "News"))
            assertFalse(state.resetName(2))
            assertFalse(state.resetAll())

            assertEquals(emptyList<String>(), writer.calls)
        }

    @Test
    fun overlappingWriteIsRefusedWhileSaving() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            writer.gate = gate
            val state = state(1, 2)

            var firstResult: Boolean? = null
            val first = launch { firstResult = state.rename(1, "Sports") }
            runCurrent()

            assertTrue(state.model.value.saving)
            assertFalse(state.rename(2, "News"))
            assertFalse(state.resetName(1))
            assertFalse(state.resetAll())
            state.pickUp(1)
            assertNull(state.model.value.selectedId)
            assertEquals(listOf("rename 1 Sports"), writer.calls)

            gate.complete(Unit)
            first.join()

            assertEquals(true, firstResult)
            assertFalse(state.model.value.saving)
            assertFalse(state.model.value.saveFailed)
        }

    @Test
    fun savingIsReleasedAfterFailureExceptionAndCancellation() =
        runTest {
            val state = state(1, 2)

            writer.succeeds = false
            assertFalse(state.rename(1, "Sports"))
            assertFalse(state.model.value.saving)
            assertTrue(state.model.value.saveFailed)

            val gate = CompletableDeferred<Unit>()
            writer.succeeds = true
            writer.gate = gate
            val retry = launch { state.rename(1, "Sports") }
            runCurrent()
            assertTrue(state.model.value.saving)
            assertFalse(state.model.value.saveFailed)
            gate.complete(Unit)
            retry.join()
            assertFalse(state.model.value.saving)
            assertFalse(state.model.value.saveFailed)

            writer.gate = null
            writer.failure = IllegalStateException("disk full")
            var renameThrown: Throwable? = null
            try {
                state.rename(1, "News")
            } catch (e: IllegalStateException) {
                renameThrown = e
            }
            assertTrue(renameThrown is IllegalStateException)
            assertFalse(state.model.value.saving)
            assertTrue(state.model.value.saveFailed)

            state.pickUp(1)
            state.moveSelected(1)
            var dropThrown: Throwable? = null
            try {
                state.drop()
            } catch (e: IllegalStateException) {
                dropThrown = e
            }
            assertTrue(dropThrown is IllegalStateException)
            assertFalse(state.model.value.saving)
            assertTrue(state.model.value.saveFailed)
            assertEquals(listOf(1, 2), state.shownIds())

            writer.failure = null
            val cancelGate = CompletableDeferred<Unit>()
            writer.gate = cancelGate
            val cancelled = launch { state.resetAll() }
            runCurrent()
            assertTrue(state.model.value.saving)
            cancelled.cancel()
            cancelled.join()
            assertFalse(state.model.value.saving)

            writer.gate = null
            assertTrue(state.resetAll())
            assertFalse(state.model.value.saving)
            assertFalse(state.model.value.saveFailed)
        }

    @Test
    fun repositoryEmissionDuringResetAllAndRenameIsDisplayed() =
        runTest {
            val resetGate = CompletableDeferred<Unit>()
            writer.gate = resetGate
            val state = state(2, 1)

            val reset = launch { state.resetAll() }
            runCurrent()
            assertTrue(state.model.value.saving)

            state.submitGroups(listOf(group(1), group(2)))
            assertEquals(listOf(1, 2), state.shownIds())

            resetGate.complete(Unit)
            reset.join()
            assertEquals(listOf(1, 2), state.shownIds())
            assertFalse(state.model.value.saving)

            val renameGate = CompletableDeferred<Unit>()
            writer.gate = renameGate
            val rename = launch { state.rename(1, "Sports") }
            runCurrent()

            state.submitGroups(listOf(group(1, "Sports"), group(2)))
            assertEquals("Sports", state.model.value.groups.first().name)

            renameGate.complete(Unit)
            rename.join()
            assertEquals("Sports", state.model.value.groups.first().name)
            assertFalse(state.model.value.saving)
        }

    private fun state(vararg ids: Int) = EditGroupsState(ids.map { group(it) }, writer)

    private fun group(id: Int, name: String = "Group $id") = EditableGroup(id, name, channelCount = 1)

    private fun EditGroupsState.shownIds(): List<Int> = model.value.groups.map { it.groupId }

    private class FakeWriter : GroupOverrideWriter {
        val calls = mutableListOf<String>()
        var succeeds = true
        var gate: CompletableDeferred<Unit>? = null
        var failure: Throwable? = null

        override suspend fun setOrder(orderedGroupIds: List<Int>) = record("order $orderedGroupIds")

        override suspend fun rename(groupId: Int, name: String?) = record("rename $groupId $name")

        override suspend fun resetAll() = record("resetAll")

        private suspend fun record(call: String): Boolean {
            calls.add(call)
            gate?.await()
            failure?.let { throw it }
            return succeeds
        }
    }
}
