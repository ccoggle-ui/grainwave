// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.multiview

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.media3.common.Player
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LivePlayerEngine
import app.grainwave.livetv.player.LiveStreamIssue
import app.grainwave.livetv.player.LiveStreamSource
import app.grainwave.livetv.player.LiveTrackProfile
import app.grainwave.livetv.player.MultiViewPlayerPool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Focus, audio and relayout over a real [MultiViewPlayerPool] whose engines are fakes: no Media3
 * player is built, and every state change happens on the test thread, so nothing waits on time.
 */
@OptIn(ExperimentalTestApi::class)
class MultiViewTvScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val pools = mutableListOf<MultiViewPlayerPool>()

    /** One fake engine per tile slot, in slot order: the pool builds its tiles in that order. */
    private val engines = mutableListOf<FakeEngine>()

    @After
    fun tearDown() {
        rule.runOnUiThread { pools.forEach { it.release() } }
        scope.cancel()
    }

    @Test
    fun dpadMovesFocusAndAudioFollowsIt() {
        val pool = newPool(maxTiles = 2)
        tuneAll(pool, listOf(1, 2))
        setScreen(pool)
        rule.waitForIdle()

        rule.onNodeWithTag(MultiViewTestTags.tile(0)).assertIsSelected()
        assertTrue(audioOn(0))
        assertFalse(audioOn(1))

        rule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()

        assertEquals(1, pool.focusedIndex.value)
        rule.onNodeWithTag(MultiViewTestTags.tile(1)).assertIsSelected()
        assertFalse(audioOn(0))
        assertTrue(audioOn(1))
    }

    @Test
    fun removingATileRelaysOutTheRestAndMovesFocusOntoIt() {
        val pool = newPool(maxTiles = 3)
        tuneAll(pool, listOf(1, 2, 3))
        setScreen(pool)
        rule.waitForIdle()
        val widthBefore = rule.onNodeWithTag(MultiViewTestTags.tile(1)).fetchSemanticsNode().size.width

        rule.runOnIdle { pool.remove(0) }
        rule.waitForIdle()

        rule.onNodeWithTag(MultiViewTestTags.tile(0)).assertDoesNotExist()
        val widthAfter = rule.onNodeWithTag(MultiViewTestTags.tile(1)).fetchSemanticsNode().size.width
        assertTrue("tile 1 should widen once tile 0 is removed: $widthBefore -> $widthAfter", widthAfter > widthBefore)
        assertEquals(1, pool.focusedIndex.value)
        rule.onNodeWithTag(MultiViewTestTags.tile(1)).assertIsSelected()
        assertTrue(audioOn(1))
    }

    private fun setScreen(pool: MultiViewPlayerPool) {
        rule.setContent {
            MultiViewTvScreen(
                pool = pool,
                groups = emptyList(),
                selectedGroupId = "",
                channels = emptyList(),
                programmesByChannel = emptyMap(),
                onSelectGroup = {},
                onFullscreen = {},
                onExit = {},
            )
        }
    }

    private fun newPool(maxTiles: Int): MultiViewPlayerPool =
        MultiViewPlayerPool(
            maxTiles = maxTiles,
            engineFactory = { FakeEngine().also { engines += it } },
            controllerFactory = { engine ->
                LivePlayerController(
                    streamSource = InstantStreamSource,
                    engine = engine,
                    scope = scope,
                    profileGate = AllowedProfileGate,
                )
            },
            scope = scope,
        ).also { pools += it }

    private fun tuneAll(pool: MultiViewPlayerPool, channelIds: List<Int>) {
        channelIds.forEachIndexed { slot, id ->
            pool.tune(slot, LiveChannel(id = id, name = "Channel $id"))
        }
    }

    /** The audio state the pool last gave a tile's engine: only the focused tile is audible. */
    private fun audioOn(slot: Int): Boolean = engines[slot].profile?.audioEnabled == true

    /** A player-less engine that records the track profile it was given. */
    private class FakeEngine : LivePlayerEngine {
        override val player: Player? = null

        var profile: LiveTrackProfile? = null
            private set

        override fun prepare(url: String) = Unit

        override fun play() = Unit

        override fun stop() = Unit

        override fun clearMediaItems() = Unit

        override fun release() = Unit

        override fun addListener(listener: LivePlayerEngine.Listener) = Unit

        override fun removeListener(listener: LivePlayerEngine.Listener) = Unit

        override fun setTrackProfile(profile: LiveTrackProfile) {
            this.profile = profile
        }
    }

    private object InstantStreamSource : LiveStreamSource {
        override suspend fun issue(channelId: Int): LiveStreamIssue =
            LiveStreamIssue.Issued("https://multi-view.test/$channelId.ts")
    }
}

/** Every profile may watch: these tests are about the grid. */
private object AllowedProfileGate : LiveTvProfileGate {
    override val access = MutableStateFlow(LiveTvProfileAccess.Allowed)

    override suspend fun check(): LiveTvProfileAccess = access.value

    override suspend fun awaitDenied(): Unit = awaitCancellation()
}
