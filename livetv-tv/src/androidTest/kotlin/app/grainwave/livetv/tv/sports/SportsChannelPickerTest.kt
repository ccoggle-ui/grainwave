// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.NativeKeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.pressKey
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.SportsPlaybackHelper
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class SportsChannelPickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var channels by mutableStateOf<List<DetailChannelDto>?>(null)
    private val tuned = mutableListOf<String>()

    @Test
    fun focusMovesToTheFirstRankedChannelInALowerSectionWhenChannelsArrive() {
        setPicker()
        composeRule.onNodeWithTag(SPORTS_CHANNEL_PICKER_DETAILS_TAG).assertIsFocused()

        composeRule.runOnIdle { channels = CHANNELS }

        composeRule.onNodeWithTag(sportsChannelPickerRowTag(FIRST_RANKED)).assertIsFocused()
    }

    @Test
    fun focusStaysWhenTheViewerMovedBeforeTheChannelsArrived() {
        setPicker()
        composeRule.onNodeWithTag(SPORTS_CHANNEL_PICKER_DETAILS_TAG).performKeyInput { pressKey(Key.DirectionUp) }

        composeRule.runOnIdle { channels = CHANNELS }

        composeRule.onNodeWithTag(SPORTS_CHANNEL_PICKER_DETAILS_TAG).assertIsFocused()
    }

    @Test
    fun theReleaseOfTheOpeningPressDoesNotTune() {
        channels = CHANNELS
        setPicker()
        val row = composeRule.onNodeWithTag(sportsChannelPickerRowTag(FIRST_RANKED))
        row.assertIsFocused()

        row.performKeyPress(okKey(NativeKeyEvent.ACTION_DOWN, repeat = 1))
        row.performKeyPress(okKey(NativeKeyEvent.ACTION_UP))
        composeRule.runOnIdle { assertEquals(emptyList<String>(), tuned) }

        row.performKeyPress(okKey(NativeKeyEvent.ACTION_DOWN))
        row.performKeyPress(okKey(NativeKeyEvent.ACTION_UP))
        composeRule.runOnIdle { assertEquals(listOf(FIRST_RANKED), tuned) }
    }

    @Test
    fun numPadEnterReleaseOfOpeningPressDoesNotTune() {
        channels = CHANNELS
        setPicker()
        val row = composeRule.onNodeWithTag(sportsChannelPickerRowTag(FIRST_RANKED))
        row.assertIsFocused()

        row.performKeyPress(confirmKey(NativeKeyEvent.KEYCODE_NUMPAD_ENTER, NativeKeyEvent.ACTION_DOWN, repeat = 1))
        row.performKeyPress(confirmKey(NativeKeyEvent.KEYCODE_NUMPAD_ENTER, NativeKeyEvent.ACTION_UP))
        composeRule.runOnIdle { assertEquals(emptyList<String>(), tuned) }

        row.performKeyPress(confirmKey(NativeKeyEvent.KEYCODE_NUMPAD_ENTER, NativeKeyEvent.ACTION_DOWN))
        row.performKeyPress(confirmKey(NativeKeyEvent.KEYCODE_NUMPAD_ENTER, NativeKeyEvent.ACTION_UP))
        composeRule.runOnIdle { assertEquals(listOf(FIRST_RANKED), tuned) }
    }

    private fun okKey(
        action: Int,
        repeat: Int = 0,
    ): KeyEvent = confirmKey(NativeKeyEvent.KEYCODE_DPAD_CENTER, action, repeat)

    private fun confirmKey(
        keyCode: Int,
        action: Int,
        repeat: Int = 0,
    ): KeyEvent = KeyEvent(NativeKeyEvent(0L, 0L, action, keyCode, repeat))

    private fun setPicker() {
        composeRule.setContent {
            SportsChannelPickerContent(
                game = GAME,
                channels = channels,
                playback = SportsPlaybackHelper(),
                teamChannels = true,
                isFollowed = { false },
                today = LocalDate.parse("2026-12-05"),
                actions = SportsChannelPickerActions(onTune = { tuned.add(it.channelId) }),
            )
        }
    }

    private companion object {
        const val FIRST_RANKED = "boxd:2"
        val GAME =
            ScheduleGameDto(
                id = "1",
                league = "nba",
                leagueName = "NBA",
                title = "Jazz at Nuggets",
                away = ScheduleTeamDto(espnId = "26", name = "Utah Jazz", abbr = "UTA"),
                home = ScheduleTeamDto(espnId = "7", name = "Denver Nuggets", abbr = "DEN"),
                startUtc = "2026-12-05T13:00:00Z",
                state = SportsContract.STATE_IN,
            )

        /** The event channel has the higher section but the lower rank. */
        val CHANNELS =
            listOf(
                channel(idx = 1, id = "boxd:1", source = SportsContract.CHANNEL_SOURCE_EVENT),
                channel(idx = 0, id = FIRST_RANKED, source = SportsContract.CHANNEL_SOURCE_LINEAR),
            )

        fun channel(
            idx: Int,
            id: String,
            source: String,
        ): DetailChannelDto = DetailChannelDto(idx = idx, id = id, num = "$idx", name = "Channel $idx", source = source, title = "Game")
    }
}
