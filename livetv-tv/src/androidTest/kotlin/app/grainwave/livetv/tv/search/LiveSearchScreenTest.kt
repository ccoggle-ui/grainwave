// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.search

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.waitUntilExactlyOneExists
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.SearchResponse
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The debounce window is widened to [TYPING_WINDOW_MS] so the separate keystroke inputs below land
 * inside one window on any machine; the production window stays [LIVE_SEARCH_DEBOUNCE_MS].
 */
@OptIn(ExperimentalTestApi::class)
class LiveSearchScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun typingABurstCallsTheGatewayOnce() {
        val queries = CopyOnWriteArrayList<String>()
        setSearchContent(
            search = { query ->
                queries += query
                GatewayResult.Success(SearchResponse(channels = listOf(CHANNEL)))
            },
        )

        composeRule.onNodeWithTag(LiveSearchTestTags.FIELD).performTextInput("e")
        composeRule.onNodeWithTag(LiveSearchTestTags.FIELD).performTextInput("s")
        composeRule.onNodeWithTag(LiveSearchTestTags.FIELD).performTextInput("pn")

        composeRule.waitUntilExactlyOneExists(hasTestTag(LiveSearchTestTags.CHANNEL_ROW), TIMEOUT_MS)
        assertEquals(listOf("espn"), queries.toList())
    }

    @Test
    fun anEmptyResultRendersTheEmptyState() {
        setSearchContent(search = { _ -> GatewayResult.Success(SearchResponse()) })

        composeRule.onNodeWithTag(LiveSearchTestTags.FIELD).performTextInput("zzz")

        composeRule.waitUntilExactlyOneExists(hasTestTag(LiveSearchTestTags.EMPTY), TIMEOUT_MS)
        composeRule.onNodeWithTag(LiveSearchTestTags.EMPTY).assertIsDisplayed()
    }

    private fun setSearchContent(search: LiveSearchFn) {
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            val holder = remember {
                LiveSearchStateHolder(
                    search = search,
                    scope = scope,
                    clock = { 0L },
                    debounceMs = TYPING_WINDOW_MS,
                )
            }
            val state by holder.state.collectAsState()
            LiveSearchScreen(
                state = state,
                programmeAction = holder::programmeAction,
                onQueryChange = holder::onQueryChange,
                onTuneChannel = {},
                onTuneProgramme = { _, _ -> },
                onRequestReminder = { _, _ -> },
                onBack = {},
            )
        }
    }

    private companion object {
        const val TYPING_WINDOW_MS = 1_000L
        const val TIMEOUT_MS = 5_000L
        val CHANNEL = ChannelDto(id = 7, name = "ESPN", groupId = 1)
    }
}
