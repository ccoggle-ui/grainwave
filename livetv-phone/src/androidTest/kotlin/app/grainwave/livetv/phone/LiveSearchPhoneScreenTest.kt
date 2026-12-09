// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTestApi::class)

package app.grainwave.livetv.phone

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.SearchProgrammeHitDto
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private val newsChannel = ChannelDto(id = 1, name = "News One", groupId = 10)

private val eveningNews = SearchProgrammeHitDto(
    channelId = 1,
    programme = GuideProgrammeDto(
        id = "p-news-1",
        start = "2026-12-03T18:00:00Z",
        end = "2026-12-03T19:00:00Z",
        title = "Evening News",
    ),
)

private val resultsState = LiveSearchPhoneUiState(
    query = "news",
    status = LiveSearchPhoneStatus.Results(
        channels = listOf(newsChannel),
        programmes = listOf(eveningNews),
    ),
)

class LiveSearchPhoneScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resultsShowTheChannelAndTheProgramme() {
        composeRule.setContent {
            LiveSearchPhoneScreen(
                state = resultsState,
                programmeAction = { SearchProgrammeAction.Watch },
                onQueryChange = {},
                onTuneChannel = {},
                onTuneProgramme = {},
                onRequestReminder = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithText("News One").assertIsDisplayed()
        composeRule.onNodeWithText("Evening News").assertIsDisplayed()
        composeRule.onNodeWithText("Watch now").assertIsDisplayed()
    }

    @Test
    fun tappingAChannelTunesIt() {
        val tuned = mutableListOf<Int>()
        composeRule.setContent {
            LiveSearchPhoneScreen(
                state = resultsState,
                programmeAction = { SearchProgrammeAction.Watch },
                onQueryChange = {},
                onTuneChannel = { channel -> tuned.add(channel.id) },
                onTuneProgramme = {},
                onRequestReminder = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithText("News One").performClick()

        assertEquals(listOf(1), tuned)
    }

    @Test
    fun tappingAProgrammeThatIsAiringTunesItsChannel() {
        val tuned = mutableListOf<Int>()
        composeRule.setContent {
            LiveSearchPhoneScreen(
                state = resultsState,
                programmeAction = { SearchProgrammeAction.Watch },
                onQueryChange = {},
                onTuneChannel = {},
                onTuneProgramme = { hit -> tuned.add(hit.channelId) },
                onRequestReminder = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithText("Evening News").performClick()

        assertEquals(listOf(1), tuned)
    }

    @Test
    fun typingReportsTheQueryText() {
        val queries = mutableListOf<String>()
        composeRule.setContent {
            LiveSearchPhoneScreen(
                state = LiveSearchPhoneUiState(),
                programmeAction = { SearchProgrammeAction.Watch },
                onQueryChange = { text -> queries.add(text) },
                onTuneChannel = {},
                onTuneProgramme = {},
                onRequestReminder = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithTag(LiveSearchPhoneTestTags.FIELD).performTextInput("news")

        assertEquals(listOf("news"), queries)
    }

    @Test
    fun emptyResultsShowTheEmptyMessage() {
        composeRule.setContent {
            LiveSearchPhoneScreen(
                state = LiveSearchPhoneUiState(query = "zzz", status = LiveSearchPhoneStatus.Empty),
                programmeAction = { SearchProgrammeAction.Watch },
                onQueryChange = {},
                onTuneChannel = {},
                onTuneProgramme = {},
                onRequestReminder = {},
                onBack = {},
            )
        }

        composeRule.onNodeWithTag(LiveSearchPhoneTestTags.EMPTY).assertIsDisplayed()
    }
}
