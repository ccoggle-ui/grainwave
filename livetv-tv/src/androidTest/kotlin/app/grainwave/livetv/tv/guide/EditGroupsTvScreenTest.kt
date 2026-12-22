// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTestApi::class)

package app.grainwave.livetv.tv.guide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import app.grainwave.livetv.data.GroupOverrideDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveGroupOverrideEntity
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.repository.GroupOverrideRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditGroupsTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val commitScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        commitScope.cancel()
    }

    @Test
    fun dropCompletesOnCommitScopeAfterScreenLeaves() {
        val gate = CompletableDeferred<Unit>()
        val dao = FakeGroupOverrideDao(gate)
        val repository = GroupOverrideRepository(dao, ioDispatcher = Dispatchers.Unconfined)
        var shown by mutableStateOf(true)
        composeRule.setContent {
            if (shown) {
                EditGroupsTvScreen(
                    groups = GROUPS,
                    onBack = { shown = false },
                    commitScope = commitScope,
                    repository = repository,
                )
            }
        }
        val firstRow = composeRule.onNodeWithTag(editGroupRowTag(10))
        firstRow.assertIsFocused()

        firstRow.performSemanticsAction(SemanticsActions.OnClick)
        firstRow.performKeyInput { pressKey(Key.DirectionDown) }
        firstRow.performSemanticsAction(SemanticsActions.OnClick)

        composeRule.runOnIdle {
            assertTrue(dao.started)
            shown = false
        }
        composeRule.waitForIdle()
        gate.complete(Unit)

        assertEquals(listOf(20, 10), dao.savedOrder)
    }

    private class FakeGroupOverrideDao(
        private val gate: CompletableDeferred<Unit>,
    ) : GroupOverrideDao {
        var started: Boolean = false
        var savedOrder: List<Int>? = null

        override fun observeForScope(scope: String): Flow<List<LiveGroupOverrideEntity>> = flowOf(emptyList())

        override suspend fun getForScope(scope: String): List<LiveGroupOverrideEntity> = emptyList()

        override suspend fun get(
            scope: String,
            groupId: Int,
        ): LiveGroupOverrideEntity? = null

        override suspend fun upsert(row: LiveGroupOverrideEntity) = Unit

        override suspend fun upsertAll(rows: List<LiveGroupOverrideEntity>) = Unit

        override suspend fun updateMissedRefreshes(
            scope: String,
            groupIds: List<Int>,
            missedRefreshes: Int,
        ) = Unit

        override suspend fun delete(
            scope: String,
            groupId: Int,
        ) = Unit

        override suspend fun deleteOrphaned(
            scope: String,
            groupIds: List<Int>,
            minMissedRefreshes: Int,
        ) = Unit

        override suspend fun deleteForScope(scope: String) = Unit

        override suspend fun setOrder(
            scope: String,
            orderedGroupIds: List<Int>,
        ) {
            started = true
            gate.await()
            savedOrder = orderedGroupIds
        }
    }

    private companion object {
        val GROUPS =
            listOf(
                ChannelGroupView(
                    id = "10",
                    name = "Sports",
                    order = 0,
                    gatewayGroupId = 10,
                    channels =
                        listOf(
                            LiveChannelEntity(
                                scope = "gw:test",
                                channelId = "1",
                                sortIndex = 0,
                                number = 1.0,
                                name = "ESPN",
                                groupId = 10,
                            ),
                        ),
                ),
                ChannelGroupView(
                    id = "20",
                    name = "News",
                    order = 1,
                    gatewayGroupId = 20,
                    channels =
                        listOf(
                            LiveChannelEntity(
                                scope = "gw:test",
                                channelId = "2",
                                sortIndex = 1,
                                number = 2.0,
                                name = "CNN",
                                groupId = 20,
                            ),
                        ),
                ),
            )
    }
}
