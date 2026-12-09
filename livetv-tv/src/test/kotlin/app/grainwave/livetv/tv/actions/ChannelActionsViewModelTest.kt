// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.actions

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelActionsViewModelTest {
    private val mainDispatcher = StandardTestDispatcher()
    private val viewModels = mutableListOf<ChannelActionsViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        viewModels.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `toggling a channel that is not a favorite appends it to the caller order`() = runTest(mainDispatcher) {
        val favorites = FakeChannelFavorites(listOf("3", "7"))
        val viewModel = track(ChannelActionsViewModel(favorites = favorites))

        awaitFavorites(viewModel, listOf("3", "7"))
        viewModel.toggleFavorite("9")

        assertEquals(
            "an added favorite goes to the end of the caller's order instead of being sorted in",
            listOf("3", "7", "9"),
            favorites.awaitWrite(),
        )
        awaitPendingCleared(viewModel)
        awaitFavorites(viewModel, listOf("3", "7", "9"))
        assertNull("a settled write reports no error", viewModel.state.value.favoriteError)
    }

    @Test
    fun `toggling a favorite removes it and keeps the order of the rest`() = runTest(mainDispatcher) {
        val favorites = FakeChannelFavorites(listOf("3", "7", "9"))
        val viewModel = track(ChannelActionsViewModel(favorites = favorites))

        awaitFavorites(viewModel, listOf("3", "7", "9"))
        viewModel.toggleFavorite("7")

        assertEquals(
            "the remaining favorites keep the caller's order",
            listOf("3", "9"),
            favorites.awaitWrite(),
        )
        awaitPendingCleared(viewModel)
        awaitFavorites(viewModel, listOf("3", "9"))
        assertFalse("the removed channel reads as not a favorite", viewModel.state.value.isFavorite("7"))
    }

    @Test
    fun `the favorite flips before the gateway answers`() = runTest(mainDispatcher) {
        val favorites = FakeChannelFavorites(listOf("3"))
        val gate = CompletableDeferred<Unit>()
        favorites.gate = gate
        val viewModel = track(ChannelActionsViewModel(favorites = favorites))

        awaitFavorites(viewModel, listOf("3"))
        viewModel.toggleFavorite("9")

        // The optimistic half: the new favorite is visible while the PUT is still open, and the row
        // reports itself busy so the menu can disable it.
        awaitFavorites(viewModel, listOf("3", "9"))
        assertEquals("9", viewModel.state.value.pendingFavoriteChannelId)
        assertTrue("the menu disables the row while the write is open", viewModel.state.value.isWritingFavorites)
        assertEquals("the payload is the optimistic list", listOf("3", "9"), favorites.awaitWrite())

        gate.complete(Unit)
        awaitPendingCleared(viewModel)
        assertEquals("the favorite survives the successful write", listOf("3", "9"), viewModel.state.value.favoriteIds.toList())
    }

    @Test
    fun `a rejected add reverts the favorite and reports the failure`() = runTest(mainDispatcher) {
        val favorites = FakeChannelFavorites(listOf("3", "7"))
        favorites.accept = false
        val viewModel = track(ChannelActionsViewModel(favorites = favorites))

        awaitFavorites(viewModel, listOf("3", "7"))
        viewModel.toggleFavorite("9")
        awaitPendingCleared(viewModel)

        assertEquals(
            "the rejected add is rolled back to the caller's order",
            listOf("3", "7"),
            viewModel.state.value.favoriteIds.toList(),
        )
        val error = viewModel.state.value.favoriteError
        assertEquals("9", error?.channelId)
        assertEquals("it was an add, so the message says add", false, error?.wasFavorite)
        assertFalse("the reverted channel is not a favorite", viewModel.state.value.isFavorite("9"))

        viewModel.dismissFavoriteError()
        assertNull("the menu can clear the message once it is shown", viewModel.state.value.favoriteError)
    }

    @Test
    fun `a rejected removal keeps the favorite and reports a removal failure`() = runTest(mainDispatcher) {
        val favorites = FakeChannelFavorites(listOf("3", "7"))
        favorites.accept = false
        val viewModel = track(ChannelActionsViewModel(favorites = favorites))

        awaitFavorites(viewModel, listOf("3", "7"))
        viewModel.toggleFavorite("3")
        awaitPendingCleared(viewModel)

        awaitFavorites(viewModel, listOf("3", "7"))
        assertEquals(
            "the menu tells the viewer a removal failed",
            true,
            viewModel.state.value.favoriteError?.wasFavorite,
        )
    }

    @Test
    fun `a second toggle while a write is open is ignored`() = runTest(mainDispatcher) {
        val favorites = FakeChannelFavorites(listOf("3"))
        val gate = CompletableDeferred<Unit>()
        favorites.gate = gate
        val viewModel = track(ChannelActionsViewModel(favorites = favorites))

        awaitFavorites(viewModel, listOf("3"))
        viewModel.toggleFavorite("9")
        favorites.awaitWrite()
        // The payload is the whole list, so a toggle now could resurrect what the open write is
        // removing. The row is disabled in the UI; the view model refuses it as well.
        viewModel.toggleFavorite("3")
        assertEquals("the second toggle never reached the repository", 1, favorites.writes.size)

        gate.complete(Unit)
        awaitPendingCleared(viewModel)
        awaitFavorites(viewModel, listOf("3", "9"))
    }

    private fun track(viewModel: ChannelActionsViewModel): ChannelActionsViewModel =
        viewModel.also { viewModels += it }

    /**
     * Awaits the state an assertion needs instead of draining the scheduler: `advanceUntilIdle()` is
     * not a completion barrier for these flows (see this module's learnings).
     */
    private suspend fun awaitFavorites(viewModel: ChannelActionsViewModel, expected: List<String>) {
        val state = viewModel.state.first { it.favoriteIds.toList() == expected }
        assertEquals(expected, state.favoriteIds.toList())
    }

    private suspend fun awaitPendingCleared(viewModel: ChannelActionsViewModel) {
        viewModel.state.first { it.pendingFavoriteChannelId == null }
    }

    /** Runs the queued write coroutine until it has recorded its payload. */
    private suspend fun FakeChannelFavorites.awaitWrite(): List<String> {
        while (writes.isEmpty()) yield()
        return writes.first()
    }
}

/**
 * The favorites slice of the repository with the gateway cut out: it records every payload, can
 * reject one, and can hold one open so the optimistic state is observable.
 */
private class FakeChannelFavorites(
    initial: List<String>,
) : ChannelFavorites {
    private val ids = MutableStateFlow<Set<String>>(initial.toCollection(LinkedHashSet()))

    override val favoriteIds: StateFlow<Set<String>> = ids.asStateFlow()

    /** Every payload the view model sent, in order. */
    val writes: MutableList<List<String>> = java.util.concurrent.CopyOnWriteArrayList()

    /** False makes [setFavorites] answer like a gateway rejection and leaves the mirror alone. */
    var accept: Boolean = true

    /** When set, a write waits here, so the optimistic state can be observed before it lands. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun setFavorites(channelIds: List<String>): Boolean {
        writes += channelIds
        gate?.await()
        if (!accept) return false
        ids.value = channelIds.toCollection(LinkedHashSet())
        return true
    }
}
