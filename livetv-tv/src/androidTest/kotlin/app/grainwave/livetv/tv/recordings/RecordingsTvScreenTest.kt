// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.recordings

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.recordings.RecordingsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Recordings screen's content: section order, the delete and play callbacks, and the
 * retry on a failed load. Each test sets a fixed state and waits on nothing; Compose's rule drives the
 * frame, so there is no sleep and no timing dependency.
 */
class RecordingsTvScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sectionsDrawInScheduledInProgressCompletedOrder() {
        composeRule.setContent {
            RecordingsTvContent(
                state = RecordingsUiState(
                    scheduled = listOf(recording("soon", "scheduled", playable = false)),
                    inProgress = listOf(recording("live", "in_progress", playable = true)),
                    completed = listOf(recording("done", "completed", playable = true)),
                ),
                notice = null,
                onPlay = {},
                onDelete = {},
                onRetry = {},
            )
        }

        val scheduledTop = composeRule.onNodeWithText("Scheduled", ignoreCase = true).fetchSemanticsNode().boundsInRoot.top
        val progressTop = composeRule.onNodeWithText("In progress", ignoreCase = true).fetchSemanticsNode().boundsInRoot.top
        val completedTop = composeRule.onNodeWithText("Completed", ignoreCase = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue("Scheduled sits above In progress", scheduledTop < progressTop)
        assertTrue("In progress sits above Completed", progressTop < completedTop)
    }

    @Test
    fun deleteReportsTheRecordingItWasPressedOn() {
        val deleted = mutableListOf<String>()
        composeRule.setContent {
            RecordingsTvContent(
                state = RecordingsUiState(completed = listOf(recording("done", "completed", playable = true))),
                notice = null,
                onPlay = {},
                onDelete = { id -> deleted.add(id) },
                onRetry = {},
            )
        }

        composeRule.onNodeWithText("Delete").performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf("done"), deleted)
    }

    @Test
    fun playIsOfferedOnlyForPlayableRecordings() {
        val played = mutableListOf<String>()
        composeRule.setContent {
            RecordingsTvContent(
                state = RecordingsUiState(
                    scheduled = listOf(recording("soon", "scheduled", playable = false)),
                    completed = listOf(recording("done", "completed", playable = true)),
                ),
                notice = null,
                onPlay = { id -> played.add(id) },
                onDelete = {},
                onRetry = {},
            )
        }

        composeRule.onNodeWithText("Play").performSemanticsAction(SemanticsActions.OnClick)

        assertEquals("only the completed recording has a Play button", listOf("done"), played)
    }

    @Test
    fun aFailedLoadOffersRetry() {
        var retried = false
        composeRule.setContent {
            RecordingsTvContent(
                state = RecordingsUiState(listFailed = true),
                notice = null,
                onPlay = {},
                onDelete = {},
                onRetry = { retried = true },
            )
        }

        composeRule.onNodeWithText("Try again").performSemanticsAction(SemanticsActions.OnClick)

        assertTrue("the retry action re-reads the list", retried)
    }

    private fun recording(id: String, status: String, playable: Boolean): RecordingDto =
        RecordingDto(
            id = id,
            channelId = 7,
            channelName = "News",
            start = "2026-12-05T18:00:00Z",
            end = "2026-12-05T19:00:00Z",
            status = status,
            title = "Show $id",
            playable = playable,
        )
}
