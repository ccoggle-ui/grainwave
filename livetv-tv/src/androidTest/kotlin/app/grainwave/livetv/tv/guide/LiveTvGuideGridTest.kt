// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideFocus
import app.grainwave.livetv.tv.GuideUiState
import java.time.Instant
import org.junit.Rule
import org.junit.Test

class LiveTvGuideGridTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun nowCellIsFocusedInitially() {
        setGuide()

        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsSelected()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun focusMovesRightAcrossProgrammes() {
        setGuide()
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsSelected()

        composeTestRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }

        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 2)).assertIsSelected()
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsNotSelected()
    }

    @Test
    fun nowCellIsFocusedWhenProgrammesArriveAfterTheGridIsShown() {
        val loaded = guideGridFakeState()
        var initial by mutableStateOf(loaded.copy(programmesByChannel = emptyMap()))
        composeTestRule.setContent {
            GuideHost(initial = initial, nowUtcMs = GUIDE_FIXTURE_NOW_UTC_MS)
        }

        composeTestRule.runOnIdle { initial = loaded }

        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsSelected()
    }

    /**
     * Layout guard: the window starts at 09:30 and the programme before the airing one ends at 09:36, so it is
     * drawn as a sliver at the left edge. The airing cell is column 2 and must take the initial focus.
     */
    @Test
    fun airingCellIsFocusedWhenAnEndedSliverIsDrawnBeforeIt() {
        composeTestRule.setContent {
            GuideHost(initial = sliverGuideState(earlier = true), nowUtcMs = SLIVER_NOW_UTC_MS)
        }

        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 2)).assertIsSelected()
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsNotSelected()
    }

    /**
     * Reproduces the device symptom: a window merge inserts an earlier programme in front of the focused
     * airing cell. The state machine re-indexes focus to the airing programme's new column (2 -> 3), so focus
     * must stay on that programme's cell, not move to the drawn neighbour now at the old column.
     */
    @Test
    fun focusStaysOnTheAiringProgrammeWhenAnEarlierOneIsMergedIn() {
        var initial by mutableStateOf(sliverGuideState(earlier = false))
        composeTestRule.setContent {
            GuideHost(initial = initial, nowUtcMs = SLIVER_NOW_UTC_MS)
        }
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsSelected()

        composeTestRule.runOnIdle { initial = sliverGuideState(earlier = true, focusColumn = 2) }

        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 2)).assertIsSelected()
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsNotSelected()
    }

    /**
     * Two programmes with the same airtime on one channel (overlapping EPG entries). Both must be composed with
     * distinct keys, and focus must move from the first to the second.
     */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun twoProgrammesWithIdenticalAirtimesBothRenderAndFocusMovesAcrossThem() {
        val channel = LiveChannelEntity(
            scope = "fixture",
            channelId = "101",
            sortIndex = 0,
            number = 101.0,
            name = "Silo One",
            groupId = 0,
        )
        fun programme(id: String) = GuideProgrammeDto(
            id = id,
            start = "2026-12-04T09:30:00Z",
            end = "2026-12-04T10:00:00Z",
            title = id,
        )
        val state = GuideUiState(
            channels = listOf(channel),
            windowStartUtcMs = Instant.parse("2026-12-04T09:30:00Z").toEpochMilli(),
            programmesByChannel = mapOf(101 to listOf(programme("dup-a"), programme("dup-b"))),
            focusedPosition = GuideFocus(row = 0, column = 0),
            isLoading = false,
        )
        composeTestRule.setContent {
            GuideHost(initial = state, nowUtcMs = Instant.parse("2026-12-04T09:40:00Z").toEpochMilli())
        }
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 0)).assertIsSelected()
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertExists()

        composeTestRule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }

        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 1)).assertIsSelected()
        composeTestRule.onNodeWithTag(guideCellTestTag(row = 0, column = 0)).assertIsNotSelected()
    }

    private fun setGuide() {
        composeTestRule.setContent {
            GuideHost(initial = guideGridFakeState(), nowUtcMs = GUIDE_FIXTURE_NOW_UTC_MS)
        }
    }

    /**
     * Channel 101 in a 09:30-12:30 window, "now" at 09:40. Without [earlier] the airing programme is column 1;
     * with it, an 08:30-09:06 programme (not drawn) is merged in front, so the airing one is column 2 and
     * "Extra" (09:06-09:36) is drawn as a sliver. [focusColumn] is the focus the state carries.
     */
    private fun sliverGuideState(earlier: Boolean, focusColumn: Int = 0): GuideUiState {
        val channel = LiveChannelEntity(
            scope = "fixture",
            channelId = "101",
            sortIndex = 0,
            number = 101.0,
            name = "Silo One",
            groupId = 0,
        )
        fun programme(id: String, start: String, end: String) = GuideProgrammeDto(
            id = id,
            start = "2026-12-04T$start:00Z",
            end = "2026-12-04T$end:00Z",
            title = id,
        )
        val programmes = buildList {
            if (earlier) add(programme("early", "08:30", "09:06"))
            add(programme("extra", "09:06", "09:36"))
            add(programme("perfect", "09:36", "10:06"))
            add(programme("comics", "10:06", "10:36"))
        }
        return GuideUiState(
            channels = listOf(channel),
            windowStartUtcMs = Instant.parse("2026-12-04T09:30:00Z").toEpochMilli(),
            programmesByChannel = mapOf(101 to programmes),
            focusedPosition = GuideFocus(row = 0, column = focusColumn),
            isLoading = false,
        )
    }

    private companion object {
        val SLIVER_NOW_UTC_MS: Long = Instant.parse("2026-12-04T09:40:00Z").toEpochMilli()
    }
}

/**
 * Feeds the grid's focus callback back into its state, the way the ViewModel does. Focus is kept per loaded
 * programme list: a new [initial] brings its own focus position, as the state machine gives it after a window
 * merge. A window follow would mean focus left the fixture window, which these tests never do, so it fails loudly.
 */
@Composable
private fun GuideHost(initial: GuideUiState, nowUtcMs: Long) {
    var focus by remember(initial.programmesByChannel) { mutableStateOf(initial.focusedPosition) }
    LiveTvGuideGrid(
        state = initial.copy(focusedPosition = focus),
        nowUtcMs = nowUtcMs,
        onMoveFocus = { row, column -> focus = GuideFocus(row, column) },
        onWindowFollow = { throw AssertionError("unexpected window follow to $it") },
        // Stands in for the state machine: the airing column comes from the list this host holds at the call.
        onFocusAiringProgramme = { row, nowMs ->
            val programmes = initial.channels.getOrNull(row)?.let { initial.programmesFor(it) }.orEmpty()
            guideAiringColumn(programmes, nowMs)?.also { focus = GuideFocus(row, it) }
        },
        onTune = {},
        onRequestReminder = { _, _ -> },
        onLongPress = { _, _ -> },
    )
}
