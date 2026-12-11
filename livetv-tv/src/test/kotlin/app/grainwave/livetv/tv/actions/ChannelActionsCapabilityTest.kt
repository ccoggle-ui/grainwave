// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.actions

import androidx.lifecycle.viewModelScope
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.source.SourceCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelActionsCapabilityTest {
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
    fun `LOCAL capabilities exclude Record, Reminder and Follow`() = runTest(mainDispatcher) {
        val viewModel = track(
            ChannelActionsViewModel(
                favorites = emptyFavorites(),
                capabilities = flowOf(SourceCapabilities.LOCAL),
            ),
        )

        val state = viewModel.state.first { it.capabilities == SourceCapabilities.LOCAL }
        assertFalse(state.canRecord)
        assertFalse(state.canReminder)
        assertFalse(state.canFollow)
    }

    @Test
    fun `GATEWAY capabilities include Record, Reminder and Follow`() = runTest(mainDispatcher) {
        val viewModel = track(
            ChannelActionsViewModel(
                favorites = emptyFavorites(),
                capabilities = flowOf(SourceCapabilities.GATEWAY),
            ),
        )

        val state = viewModel.state.first { it.capabilities == SourceCapabilities.GATEWAY }
        assertTrue(state.canRecord)
        assertTrue(state.canReminder)
        assertTrue(state.canFollow)
    }

    @Test
    fun `local reminder and follow attempts make no gateway endpoint call`() = runTest(mainDispatcher) {
        val reminderCalls = CopyOnWriteArrayList<Pair<String, GuideProgrammeDto>>()
        val followCalls = CopyOnWriteArrayList<Pair<String, String>>()
        val reminderWriter = object : ChannelReminderWriter {
            override suspend fun addReminder(channelId: String, programme: GuideProgrammeDto): Boolean {
                reminderCalls += channelId to programme
                return true
            }
        }
        val followWriter = object : ChannelFollowWriter {
            override suspend fun toggleFollow(league: String, teamKey: String): Boolean {
                followCalls += league to teamKey
                return true
            }
        }
        val capabilities = MutableStateFlow(SourceCapabilities.LOCAL)
        val viewModel = track(
            ChannelActionsViewModel(
                favorites = emptyFavorites(),
                capabilities = capabilities,
                reminderWriter = reminderWriter,
                followWriter = followWriter,
            ),
        )

        viewModel.state.first { it.capabilities == SourceCapabilities.LOCAL }

        val programme = GuideProgrammeDto(
            id = "prog-1",
            start = "2026-12-09T12:00:00Z",
            end = "2026-12-09T13:00:00Z",
            title = "Local News",
        )
        viewModel.requestReminder(channelId = "-2", programme = programme)
        viewModel.toggleFollow(league = "nfl", teamKey = "buf")
        advanceUntilIdle()

        assertEquals(0, reminderCalls.size)
        assertEquals(0, followCalls.size)

        // Even if capabilities flip to GATEWAY, a negative local channel id still drops reminder calls.
        capabilities.value = SourceCapabilities.GATEWAY
        viewModel.state.first { it.capabilities == SourceCapabilities.GATEWAY }
        viewModel.requestReminder(channelId = "-2", programme = programme)
        advanceUntilIdle()
        assertEquals(0, reminderCalls.size)

        // Positive gateway channel id under GATEWAY capabilities reaches the writers.
        viewModel.requestReminder(channelId = "42", programme = programme)
        viewModel.toggleFollow(league = "nfl", teamKey = "buf")
        advanceUntilIdle()
        assertEquals(1, reminderCalls.size)
        assertEquals("42", reminderCalls.single().first)
        assertEquals(1, followCalls.size)
        assertEquals("nfl" to "buf", followCalls.single())
    }

    private fun track(viewModel: ChannelActionsViewModel): ChannelActionsViewModel =
        viewModel.also { viewModels += it }

    private fun emptyFavorites(): ChannelFavorites = object : ChannelFavorites {
        private val ids = MutableStateFlow<Set<String>>(emptySet())
        override val favoriteIds: StateFlow<Set<String>> = ids.asStateFlow()
        override suspend fun setFavorites(channelIds: List<String>): Boolean = true
    }
}
