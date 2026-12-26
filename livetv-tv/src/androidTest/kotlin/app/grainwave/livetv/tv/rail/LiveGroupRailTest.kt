// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.rail

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LiveGroupRailTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectingAGroupEmitsItsId() {
        val selected = mutableListOf<String>()
        val railRequester = FocusRequester()
        val guideRequester = FocusRequester()
        composeRule.setContent {
            RailHost(
                railRequester = railRequester,
                guideRequester = guideRequester,
                onSelect = { selected.add(it) },
            )
        }

        composeRule.runOnIdle { railRequester.requestFocus() }
        composeRule.onNodeWithTag(liveGroupRailItemTag(ChannelGroupIds.ALL)).assertIsFocused()
        composeRule
            .onNodeWithTag(liveGroupRailItemTag(ChannelGroupIds.ALL))
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag(liveGroupRailItemTag(SPORTS_GROUP_ID)).assertIsFocused()

        // Tv Surface handles selection on DPad Enter, not on pointer clicks.
        composeRule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.waitForIdle()

        assertEquals(listOf(SPORTS_GROUP_ID), selected)
    }

    @Test
    fun reopeningTheRailRestoresFocusToTheLastRow() {
        val railRequester = FocusRequester()
        val guideRequester = FocusRequester()
        composeRule.setContent {
            RailHost(railRequester = railRequester, guideRequester = guideRequester, onSelect = {})
        }

        composeRule.runOnIdle { railRequester.requestFocus() }
        composeRule.onNodeWithTag(liveGroupRailItemTag(ChannelGroupIds.ALL)).assertIsFocused()

        composeRule
            .onNodeWithTag(liveGroupRailItemTag(ChannelGroupIds.ALL))
            .performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag(liveGroupRailItemTag(SPORTS_GROUP_ID)).assertIsFocused()

        composeRule
            .onNodeWithTag(liveGroupRailItemTag(SPORTS_GROUP_ID))
            .performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNodeWithTag(GUIDE_TAG).assertIsFocused()

        composeRule.runOnIdle { railRequester.requestFocus() }
        composeRule.waitUntil(timeoutMillis = FOCUS_TIMEOUT_MS) {
            runCatching {
                composeRule.onNodeWithTag(liveGroupRailItemTag(SPORTS_GROUP_ID)).assertIsFocused()
            }.isSuccess
        }
    }

    @Composable
    private fun RailHost(
        railRequester: FocusRequester,
        guideRequester: FocusRequester,
        onSelect: (String) -> Unit,
    ) {
        var expanded by remember { mutableStateOf(true) }
        var selected by remember { mutableStateOf(ChannelGroupIds.ALL) }
        Row {
            LiveGroupRail(
                groups = testGroups(),
                selectedGroupId = selected,
                expanded = expanded,
                onExpandedChange = { expanded = it },
                onSelectGroup = {
                    selected = it
                    onSelect(it)
                },
                railFocusRequester = railRequester,
                guideFocusRequester = guideRequester,
            )
            Box(
                modifier =
                    Modifier
                        .size(GUIDE_SIZE_DP)
                        .focusRequester(guideRequester)
                        .focusable()
                        .testTag(GUIDE_TAG),
            )
        }
    }

    private fun testGroups(): List<ChannelGroupView> =
        listOf(
            ChannelGroupView(id = ChannelGroupIds.FAVORITES, name = "Favorites", order = 0, isVirtual = true),
            ChannelGroupView(id = ChannelGroupIds.ALL, name = "All", order = 1, isVirtual = true),
            ChannelGroupView(id = SPORTS_GROUP_ID, name = "Sports", order = 2, gatewayGroupId = 10),
            ChannelGroupView(id = NEWS_GROUP_ID, name = "News", order = 3, gatewayGroupId = 20),
        )

    private companion object {
        const val SPORTS_GROUP_ID = "10"
        const val NEWS_GROUP_ID = "20"
        const val GUIDE_TAG = "guide_stub"
        const val FOCUS_TIMEOUT_MS = 5_000L
        val GUIDE_SIZE_DP = 100.dp
    }
}
