// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.recordings

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingDecisionsTest {
    @Test
    fun theButtonShowsOnlyForARecordableGatewayChannelBeingWatchedLive() {
        fun visible(
            channelId: Int? = CHANNEL,
            canRecord: Boolean = true,
            playingRecording: Boolean = false,
            profileAllowed: Boolean = true,
            channelHidden: Boolean = false,
        ) = isRecordButtonVisible(channelId, canRecord, playingRecording, profileAllowed, channelHidden)

        assertTrue(visible())
        assertFalse(visible(channelId = null))
        assertFalse(visible(channelId = -3))
        assertFalse(visible(canRecord = false))
        assertFalse(visible(playingRecording = true))
        assertFalse(visible(profileAllowed = false))
        assertFalse(visible(channelHidden = true))
    }

    @Test
    fun anIdlePressRecordsWhatIsOnAirWithTheChosenExtraTime() {
        val press = press(RecordingsUiState(canPadRecordings = true)) as RecordPress.Create
        assertEquals("now", press.request.programmeId)
        assertEquals(0, press.request.padStartMinutes)
        assertEquals(15, press.request.padEndMinutes)
    }

    @Test
    fun anOlderGatewayGetsNoPaddingFields() {
        val press = press(RecordingsUiState()) as RecordPress.Create
        assertNull(press.request.padStartMinutes)
        assertNull(press.request.padEndMinutes)
        assertEquals(onNow.end, press.request.end)
    }

    @Test
    fun withoutGuideDataThePressAsksHowLong() {
        assertEquals(RecordPress.ChooseDuration, press(RecordingsUiState(), programmes = emptyList()))
        assertEquals(RecordPress.ChooseDuration, press(RecordingsUiState(), programmes = listOf(later)))
    }

    @Test
    fun aPressWhileARequestRunsDoesNothing() {
        assertEquals(RecordPress.Ignored, press(RecordingsUiState(pendingCreateChannelIds = setOf(CHANNEL))))
        val stopping = RecordingsUiState(inProgress = listOf(recording(status = "in_progress")), pendingIds = setOf("r1"))
        assertEquals(RecordPress.Ignored, press(stopping))
    }

    @Test
    fun aRunningOrScheduledRecordingIsManagedInsteadOfRecordedTwice() {
        val running = recording(status = "in_progress")
        assertEquals(RecordPress.ManageRunning(running), press(RecordingsUiState(inProgress = listOf(running))))
        val scheduled = recording(status = "scheduled")
        assertEquals(RecordPress.ManageScheduled(scheduled), press(RecordingsUiState(scheduled = listOf(scheduled))))
    }

    @Test
    fun aDueRecordingWithoutAGuideMatchCountsAsScheduled() {
        val manual = recording(status = "scheduled", start = "2026-12-26T20:20:00Z", end = "2026-12-26T20:50:00Z")
        val state = RecordingsUiState(scheduled = listOf(manual))
        assertEquals(RecordButtonState.Scheduled(manual), recordButtonStateAt(state, CHANNEL, emptyList(), NOW))
        assertEquals(RecordButtonState.Idle, recordButtonStateAt(state, CHANNEL + 1, emptyList(), NOW))
        assertEquals(
            RecordButtonState.Busy,
            recordButtonStateAt(state.copy(pendingIds = setOf(manual.id)), CHANNEL, emptyList(), NOW),
        )
    }

    @Test
    fun continuingComesFirstAndStoppingNeedsTheGateway() {
        assertEquals(
            listOf(
                RunningRecordingChoice.Continue,
                RunningRecordingChoice.StopAndKeep,
                RunningRecordingChoice.CancelAndDelete,
            ),
            runningRecordingChoices(canStop = true),
        )
        assertEquals(
            listOf(RunningRecordingChoice.Continue, RunningRecordingChoice.CancelAndDelete),
            runningRecordingChoices(canStop = false),
        )
    }

    @Test
    fun extraTimeIsOfferedOnlyWhereTheRequestCarriesIt() {
        fun choice(programme: GuideProgrammeDto?, canPad: Boolean = true) =
            recordingPaddingChoiceFor(CHANNEL, programme, listOf(onNow, later), NOW, canPad)

        assertEquals(RecordingPaddingChoice.StartAndEnd, choice(later))
        assertEquals(RecordingPaddingChoice.EndOnly, choice(onNow))
        assertEquals(RecordingPaddingChoice.EndOnly, choice(programme = null))
        assertEquals(RecordingPaddingChoice.None, choice(later, canPad = false))
        assertEquals(RecordingPaddingChoice.None, choice(later.copy(id = "")))
    }

    @Test
    fun aNewRecordingIsNamedWhenItRunsNowAndScheduledOtherwise() {
        assertMessage(RecordingMessageKind.RecordingNow, "News", RecordingsEvent.Scheduled(recording(status = "in_progress")))
        assertMessage(RecordingMessageKind.RecordingNow, "News", RecordingsEvent.Scheduled(recording(status = "scheduled")))
        assertMessage(
            RecordingMessageKind.Scheduled,
            null,
            RecordingsEvent.Scheduled(recording(status = "scheduled", start = later.start, end = later.end)),
        )
    }

    @Test
    fun aGatewayNoticeReplacesTheUsualMessage() {
        val late = recording(status = "scheduled", notice = "starts_late", recordStart = "2026-12-26T20:35:00Z")
        assertMessage(RecordingMessageKind.StartsLate, "at 2026-12-26T20:35:00Z", RecordingsEvent.Scheduled(late))
        assertMessage(
            RecordingMessageKind.Scheduled,
            null,
            RecordingsEvent.Scheduled(recording(status = "scheduled", start = later.start, end = later.end, notice = "starts_late", recordStart = "soon")),
        )
        assertMessage(
            RecordingMessageKind.PaddingShortened,
            null,
            RecordingsEvent.Scheduled(recording(status = "in_progress", notice = "padding_shortened")),
        )
    }

    @Test
    fun everyOtherOutcomeHasItsOwnMessage() {
        assertMessage(RecordingMessageKind.Conflict, null, RecordingsEvent.ScheduleFailed(RecordingFailure.Conflict))
        assertMessage(RecordingMessageKind.LimitReached, null, RecordingsEvent.ScheduleFailed(RecordingFailure.LimitReached))
        assertMessage(RecordingMessageKind.Unavailable, null, RecordingsEvent.ScheduleFailed(RecordingFailure.Unavailable))
        assertMessage(RecordingMessageKind.Stopped, null, RecordingsEvent.Stopped(recording(status = "completed")))
        assertMessage(RecordingMessageKind.StopNotActive, null, RecordingsEvent.StopNotActive("r1"))
        assertMessage(RecordingMessageKind.StopFailed, null, RecordingsEvent.StopFailed("r1"))
        assertMessage(RecordingMessageKind.Deleted, null, RecordingsEvent.Deleted("r1"))
    }

    @Test
    fun onlyAScheduledRecordingForNowIsReadAgain() {
        assertTrue(needsFollowUpRefresh(recording(status = "scheduled"), NOW))
        assertFalse(needsFollowUpRefresh(recording(status = "in_progress"), NOW))
        assertFalse(needsFollowUpRefresh(recording(status = "scheduled", start = later.start, end = later.end), NOW))
    }

    @Test
    fun channelChangesReadTheListAtMostEveryThirtySeconds() {
        val gate = RecordingsRefreshGate()
        gate.onRefreshed(1_000L)
        assertFalse(gate.tryAfterZap(30_999L))
        assertTrue(gate.tryAfterZap(31_000L))
        assertFalse(gate.tryAfterZap(32_000L))
        assertTrue(RecordingsRefreshGate().tryAfterZap(0L))
    }

    @Test
    fun focusFollowsAStoppedRowAndMovesOnFromADeletedOne() {
        val before = RecordingsUiState(
            scheduled = listOf(row("a")),
            inProgress = listOf(row("b")),
            completed = listOf(row("c")),
        )
        val stop = RecordingRowAction("b", before.rowIds(), keeps = true)
        assertNull(rowToFocusAfter(stop, before))
        val stopped = before.copy(inProgress = emptyList(), completed = listOf(row("b"), row("c")))
        assertEquals("b", rowToFocusAfter(stop, stopped))
        assertEquals(3, listIndexOf("b", stopped))

        val delete = RecordingRowAction("b", before.rowIds(), keeps = false)
        assertNull(rowToFocusAfter(delete, before))
        assertEquals("c", rowToFocusAfter(delete, before.copy(inProgress = emptyList())))
        val lastDeleted = RecordingRowAction("c", before.rowIds(), keeps = false)
        assertEquals("b", rowToFocusAfter(lastDeleted, before.copy(completed = emptyList())))
        assertNull(rowToFocusAfter(lastDeleted, RecordingsUiState()))
    }

    private fun press(
        state: RecordingsUiState,
        programmes: List<GuideProgrammeDto> = listOf(onNow, later),
    ): RecordPress =
        recordPressFor(state, CHANNEL, programmes, RecordingPadding(startMinutes = 2, endMinutes = 15), NOW)

    private fun assertMessage(kind: RecordingMessageKind, detail: String?, event: RecordingsEvent) {
        val times = listOf("2026-12-26T20:35:00Z").associateBy { parseGuideInstantMs(it) }
        assertEquals(RecordingMessage(kind, detail), recordingMessageFor(event, NOW) { "at ${times[it]}" })
    }

    private fun row(id: String): RecordingDto = recording(status = "completed").copy(id = id)

    private fun recording(
        status: String,
        start: String = onNow.start,
        end: String = onNow.end,
        notice: String? = null,
        recordStart: String? = null,
    ): RecordingDto =
        RecordingDto(
            id = "r1",
            channelId = CHANNEL,
            start = start,
            end = end,
            status = status,
            title = "News",
            playable = false,
            recordStart = recordStart,
            notice = notice,
        )

    private companion object {
        const val CHANNEL = 7
        val NOW: Long = checkNotNull(parseGuideInstantMs("2026-12-26T20:20:05Z"))
        val onNow = GuideProgrammeDto(id = "now", start = "2026-12-26T20:00:00Z", end = "2026-12-26T21:00:00Z", title = "News")
        val later = GuideProgrammeDto(id = "later", start = "2026-12-26T21:00:00Z", end = "2026-12-26T22:00:00Z", title = "Film")
    }
}