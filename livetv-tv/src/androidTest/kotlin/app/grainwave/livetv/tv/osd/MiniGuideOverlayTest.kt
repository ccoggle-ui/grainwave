// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.osd

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.repository.ChannelGroupView
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class MiniGuideOverlayTest {
    @get:Rule
    val rule = createComposeRule()

    private val groups = listOf(
        ChannelGroupView(id = "a", name = "Alpha", order = 0),
        ChannelGroupView(id = "b", name = "Beta", order = 1),
        ChannelGroupView(id = "c", name = "Gamma", order = 2),
    )
    private val channels = listOf(
        channel(id = "1", number = 1.0, name = "One"),
        channel(id = "2", number = 2.0, name = "Two"),
        channel(id = "3", number = 3.0, name = "Three"),
    )

    /** One hour, so the idle auto-close cannot fire while these tests run. */
    private val longIdleTimeoutMs = 60L * 60_000L

    @Test
    fun okTunesFocusedChannelAndOverlayStaysOpen() {
        val tuned = mutableListOf<String>()
        var closed = 0
        setOverlay(onTune = { tuned += it.channelId }, onClose = { closed++ })
        rule.waitForIdle()

        rule.onNodeWithTag(MiniGuideTestTags.row("2")).assertIsFocused()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()

        assertEquals(listOf("2"), tuned)
        assertEquals(0, closed)
        rule.onNodeWithTag(MiniGuideTestTags.ROOT).assertIsDisplayed()
    }

    @Test
    fun backClosesTheOverlay() {
        var closed = 0
        setOverlay(onClose = { closed++ })
        rule.waitForIdle()

        rule.onRoot().performKeyInput { pressKey(Key.Back) }
        rule.waitForIdle()

        assertEquals(1, closed)
    }

    @Test
    fun leftAndRightChangeGroupWithoutWrapping() {
        val selected = mutableListOf<String>()
        setOverlay(onSelectGroup = { selected += it })
        rule.waitForIdle()

        rule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        assertEquals(listOf("b"), selected)

        rule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        rule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        rule.waitForIdle()
        assertEquals(listOf("b"), selected)
    }

    @Test
    fun multiViewActionIsHiddenWithoutCallback() {
        setOverlay(onAddToMultiView = null)
        rule.waitForIdle()

        rule.onNodeWithTag(MiniGuideTestTags.ADD_TO_MULTI_VIEW).assertDoesNotExist()
    }

    @Test
    fun multiViewActionIsShownWithCallback() {
        setOverlay(onAddToMultiView = {})
        rule.waitForIdle()

        rule.onNodeWithTag(MiniGuideTestTags.ADD_TO_MULTI_VIEW).assertIsDisplayed()
    }

    private fun setOverlay(
        onTune: (LiveChannelEntity) -> Unit = {},
        onSelectGroup: (String) -> Unit = {},
        onClose: () -> Unit = {},
        onAddToMultiView: ((String) -> Unit)? = null,
    ) {
        rule.setContent {
            MiniGuideOverlay(
                groups = groups,
                selectedGroupId = "a",
                channels = channels,
                programmesByChannel = emptyMap(),
                currentChannelId = "2",
                onTune = onTune,
                onSelectGroup = onSelectGroup,
                onClose = onClose,
                onAddToMultiView = onAddToMultiView,
                idleTimeoutMs = longIdleTimeoutMs,
            )
        }
    }

    private fun channel(id: String, number: Double, name: String) = LiveChannelEntity(
        scope = "test",
        channelId = id,
        sortIndex = number.toInt(),
        number = number,
        name = name,
        groupId = 0,
    )
}
