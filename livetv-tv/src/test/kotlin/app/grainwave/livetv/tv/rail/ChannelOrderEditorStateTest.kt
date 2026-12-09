// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.rail

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ChannelOrderEditorStateTest {
    @Test
    fun dropSavesTheShownOrder() =
        runTest {
            val saved = mutableListOf<List<String>>()
            val state =
                ChannelOrderEditorState(listOf("a", "b", "c")) { ids ->
                    saved.add(ids)
                    true
                }

            state.pickUp("b")
            state.moveSelected(-1)
            assertEquals(listOf("b", "a", "c"), state.model.value.ids)

            assertTrue(state.drop())
            assertEquals(listOf(listOf("b", "a", "c")), saved)
            assertEquals(listOf("b", "a", "c"), state.model.value.ids)
            assertEquals(null, state.model.value.selectedId)
            assertFalse(state.model.value.rolledBack)
        }

    @Test
    fun refusedSaveRestoresTheLastSavedOrder() =
        runTest {
            val state = ChannelOrderEditorState(listOf("a", "b", "c")) { false }

            state.pickUp("a")
            state.moveSelected(1)
            assertFalse(state.drop())

            assertEquals(listOf("a", "b", "c"), state.model.value.ids)
            assertFalse(state.model.value.saving)
            assertTrue(state.model.value.rolledBack)
        }

    @Test
    fun thrownSaveRestoresTheOrderAndRethrows() =
        runTest {
            val state = ChannelOrderEditorState(listOf("a", "b")) { error("write failed") }

            state.pickUp("a")
            state.moveSelected(1)
            try {
                state.drop()
                fail("drop must rethrow the save failure")
            } catch (expected: IllegalStateException) {
                assertEquals("write failed", expected.message)
            }

            assertEquals(listOf("a", "b"), state.model.value.ids)
            assertFalse(state.model.value.saving)
            assertTrue(state.model.value.rolledBack)
        }

    @Test
    fun movesAreIgnoredWhileASaveIsInFlight() =
        runTest {
            val gate = CompletableDeferred<Boolean>()
            val state = ChannelOrderEditorState(listOf("a", "b", "c")) { gate.await() }

            state.pickUp("a")
            val drop = async { state.drop() }
            state.model.first { it.saving }

            state.moveSelected(1)
            assertEquals(listOf("a", "b", "c"), state.model.value.ids)

            gate.complete(true)
            assertTrue(drop.await())
            assertFalse(state.model.value.saving)
        }

    @Test
    fun cancelRevertsTheDraftWithoutSaving() =
        runTest {
            var calls = 0
            val state =
                ChannelOrderEditorState(listOf("a", "b")) {
                    calls += 1
                    true
                }

            state.pickUp("a")
            state.moveSelected(1)
            state.cancel()

            assertEquals(listOf("a", "b"), state.model.value.ids)
            assertEquals(null, state.model.value.selectedId)
            assertEquals(0, calls)
        }

    @Test
    fun dropWithNothingPickedUpDoesNotSave() =
        runTest {
            var calls = 0
            val state =
                ChannelOrderEditorState(listOf("a", "b")) {
                    calls += 1
                    true
                }

            assertFalse(state.drop())
            assertEquals(0, calls)
        }
}
