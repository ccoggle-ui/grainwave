// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingNotice
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CHANNEL: Int = 7
private const val LOCAL_CHANNEL: Int = -7
private const val MINUTE_MS: Long = 60_000L
private const val STARTS_AT: String = "2026-12-26T20:00:00Z"
private const val ENDS_AT: String = "2026-12-26T21:00:00Z"

class RecordingPhoneLogicTest {
    private val startMs = requireNotNull(parseGuideInstantMs(STARTS_AT))
    private val duringMs = startMs + 10 * MINUTE_MS
    private val beforeMs = startMs - 10 * MINUTE_MS
    private val afterMs = startMs + 61 * MINUTE_MS

    private val programme = GuideProgrammeDto(id = "p1", start = STARTS_AT, end = ENDS_AT, title = "News")

    private fun recording(status: String, id: String = "r1", title: String? = "News") = RecordingDto(
        id = id,
        channelId = CHANNEL,
        channelName = "One",
        start = STARTS_AT,
        end = ENDS_AT,
        status = status,
        title = title,
        playable = false,
    )

    // --- Messages ---

    private fun message(event: RecordingsEvent, nowMs: Long = beforeMs) =
        recordingMessageFor(event, nowMs) { "at ${it - startMs}" }

    @Test
    fun aRecordingOfALaterProgrammeIsAnnouncedAsScheduled() {
        assertEquals(
            PhoneRecordingMessage(R.string.livetv_phone_recording_scheduled),
            message(RecordingsEvent.Scheduled(recording("scheduled"), notice = null)),
        )
    }

    @Test
    fun aRecordingOfTheProgrammeOnNowNamesItEvenWhileTheServerSaysScheduled() {
        val expected = PhoneRecordingMessage(R.string.livetv_phone_recording_started, "News")
        assertEquals(expected, message(RecordingsEvent.Scheduled(recording("scheduled"), notice = null), duringMs))
        assertEquals(expected, message(RecordingsEvent.Scheduled(recording("in_progress"), notice = null)))
    }

    @Test
    fun aRunningRecordingWithoutATitleIsNamedAfterItsChannel() {
        assertEquals(
            PhoneRecordingMessage(R.string.livetv_phone_recording_started, "One"),
            message(RecordingsEvent.Scheduled(recording("in_progress", title = " "), notice = null), duringMs),
        )
    }

    @Test
    fun aNoticeWinsOverTheRunningMessage() {
        assertEquals(
            PhoneRecordingMessage(R.string.livetv_phone_recording_starts_late, "at ${5 * MINUTE_MS}"),
            message(
                RecordingsEvent.Scheduled(
                    recording("scheduled"),
                    RecordingNotice.StartsLate(formatGuideInstantUtc(startMs + 5 * MINUTE_MS)),
                ),
                duringMs,
            ),
        )
        assertEquals(
            PhoneRecordingMessage(R.string.livetv_phone_recording_padding_shortened),
            message(RecordingsEvent.Scheduled(recording("scheduled"), RecordingNotice.PaddingShortened), duringMs),
        )
    }

    @Test
    fun aLateStartWithoutAUsableTimeIsJustScheduled() {
        assertEquals(
            PhoneRecordingMessage(R.string.livetv_phone_recording_scheduled),
            message(RecordingsEvent.Scheduled(recording("scheduled"), RecordingNotice.StartsLate("soon")), duringMs),
        )
    }

    @Test
    fun eachFailureHasItsOwnMessageAndVisibleOutcomesHaveNone() {
        fun res(event: RecordingsEvent) = message(event)?.textRes

        assertEquals(
            R.string.livetv_phone_recording_limit_reached,
            res(RecordingsEvent.ScheduleFailed(RecordingFailure.LimitReached)),
        )
        assertEquals(
            R.string.livetv_phone_recording_conflict,
            res(RecordingsEvent.ScheduleFailed(RecordingFailure.Conflict)),
        )
        assertEquals(
            R.string.livetv_phone_recording_schedule_failed,
            res(RecordingsEvent.ScheduleFailed(RecordingFailure.Unavailable)),
        )
        assertEquals(R.string.livetv_phone_recording_stopped, res(RecordingsEvent.Stopped(recording("completed"))))
        assertEquals(R.string.livetv_phone_recording_stop_not_active, res(RecordingsEvent.StopNotActive("r1")))
        assertEquals(R.string.livetv_phone_recording_stop_failed, res(RecordingsEvent.StopFailed("r1")))
        assertNull(res(RecordingsEvent.Deleted("r1")))
    }

    // --- Extra time ---

    @Test
    fun startEarlyIsOfferedOnlyBeforeTheProgrammeStarts() {
        assertEquals(RecordingPaddingChoice.START_AND_END, recordingPaddingChoice(programme, beforeMs, canPad = true))
        assertEquals(RecordingPaddingChoice.END_ONLY, recordingPaddingChoice(programme, startMs, canPad = true))
        assertEquals(RecordingPaddingChoice.NONE, recordingPaddingChoice(programme, afterMs, canPad = true))
    }

    @Test
    fun noExtraTimeIsOfferedWithoutServerSupportOrGuideProgramme() {
        assertEquals(RecordingPaddingChoice.NONE, recordingPaddingChoice(programme, beforeMs, canPad = false))
        assertEquals(RecordingPaddingChoice.NONE, recordingPaddingChoice(null, beforeMs, canPad = true))
        assertEquals(
            RecordingPaddingChoice.NONE,
            recordingPaddingChoice(programme.copy(id = ""), beforeMs, canPad = true),
        )
    }

    @Test
    fun anEndedSelectionRecordsTheProgrammeOnNow() {
        val next = GuideProgrammeDto(id = "p2", start = ENDS_AT, end = "2026-12-26T22:00:00Z", title = "Film")
        assertEquals(programme, programmeToRecord(programme, onNow = next, nowMs = duringMs))
        assertEquals(next, programmeToRecord(programme, onNow = next, nowMs = afterMs))
    }

    // --- The player's record button ---

    private fun shows(
        channelId: Int? = CHANNEL,
        channelHidden: Boolean = false,
        profileAllowed: Boolean = true,
        inPipMode: Boolean = false,
    ) = showsRecordButton(channelId, channelHidden, profileAllowed, inPipMode)

    @Test
    fun theButtonShowsOnlyForAnAllowedGatewayChannelOnTheFullScreen() {
        assertTrue(shows())
        assertFalse(shows(channelId = null))
        assertFalse(shows(channelId = LOCAL_CHANNEL))
        assertFalse(shows(channelHidden = true))
        assertFalse(shows(profileAllowed = false))
        assertFalse(shows(inPipMode = true))
    }

    @Test
    fun aRecordingTheServerCallsRunningShowsEvenBeforeThisDevicesClockReachesItsStart() {
        val running = recording("in_progress")
        assertEquals(
            RecordButtonState.Recording(running),
            playerRecordState(RecordingsUiState(inProgress = listOf(running)), CHANNEL, null, beforeMs),
        )
        assertEquals(
            RecordButtonState.Busy,
            playerRecordState(
                RecordingsUiState(inProgress = listOf(running), pendingIds = setOf(running.id)),
                CHANNEL,
                null,
                beforeMs,
            ),
        )
        assertEquals(
            RecordButtonState.Idle,
            playerRecordState(RecordingsUiState(inProgress = listOf(running)), CHANNEL, null, afterMs),
        )
    }

    @Test
    fun anAcceptedManualRecordingShowsAsScheduledOnAChannelWithoutGuideData() {
        val waiting = recording("scheduled")
        val state = RecordingsUiState(scheduled = listOf(waiting))
        assertEquals(RecordButtonState.Scheduled(waiting), playerRecordState(state, CHANNEL, null, duringMs))
        assertEquals(RecordButtonState.Idle, playerRecordState(state, CHANNEL, null, beforeMs))
        assertEquals(RecordButtonState.Idle, playerRecordState(state, CHANNEL + 1, null, duringMs))
    }

    @Test
    fun largeTextDropsTheLabelAtAWidthThatFitsItOtherwise() {
        assertTrue(recordButtonShowsLabel(windowWidthDp = 568f, fontScale = 1f))
        assertFalse(recordButtonShowsLabel(windowWidthDp = 568f, fontScale = 2f))
        assertFalse(recordButtonShowsLabel(windowWidthDp = 360f, fontScale = 1f))
    }

    // --- What a press leads to ---

    private val request = CreateRecordingRequest(channelId = CHANNEL, start = STARTS_AT, end = ENDS_AT)

    private fun press(button: RecordButtonState, known: CreateRecordingRequest? = request, canStop: Boolean = true) =
        recordPressStep(button, known, canStop)

    @Test
    fun anIdlePressRecordsAtOnceOrLooksForTheProgramme() {
        assertEquals(RecordStep.Schedule(request), press(RecordButtonState.Idle))
        assertEquals(RecordStep.FindProgramme, press(RecordButtonState.Idle, known = null))
    }

    @Test
    fun aBusyPressSendsNothing() {
        assertEquals(RecordStep.None, press(RecordButtonState.Busy))
    }

    @Test
    fun aScheduledPressAsksBeforeCancelling() {
        val waiting = recording("scheduled")
        val sheet = RecordSheet.ConfirmUnschedule(waiting)
        assertEquals(RecordStep.OpenSheet(sheet), press(RecordButtonState.Scheduled(waiting)))
        assertEquals(listOf(RecordOption.KEEP_SCHEDULED, RecordOption.CANCEL_SCHEDULED), recordOptions(sheet))
        assertEquals(RecordStep.CloseSheet, recordOptionStep(sheet, RecordOption.KEEP_SCHEDULED))
        assertEquals(RecordStep.Delete("r1"), recordOptionStep(sheet, RecordOption.CANCEL_SCHEDULED))
    }

    @Test
    fun aRunningPressOffersToKeepRecordingFirstAndConfirmsEitherEnding() {
        val running = recording("in_progress")
        val choices = RecordSheet.Running(running)
        assertEquals(RecordStep.OpenSheet(choices), press(RecordButtonState.Recording(running)))
        assertEquals(
            listOf(RecordOption.CONTINUE_RECORDING, RecordOption.STOP_AND_KEEP, RecordOption.CANCEL_AND_DELETE),
            recordOptions(choices),
        )

        val confirmStop = RecordSheet.ConfirmStop(running)
        assertEquals(RecordStep.OpenSheet(confirmStop), recordOptionStep(choices, RecordOption.STOP_AND_KEEP))
        assertEquals(RecordStep.Stop("r1"), recordOptionStep(confirmStop, RecordOption.STOP_AND_KEEP))

        val confirmDelete = RecordSheet.ConfirmDelete(running)
        assertEquals(RecordStep.OpenSheet(confirmDelete), recordOptionStep(choices, RecordOption.CANCEL_AND_DELETE))
        assertEquals(RecordStep.Delete("r1"), recordOptionStep(confirmDelete, RecordOption.CANCEL_AND_DELETE))
    }

    @Test
    fun aGatewayWithoutStopOffersOnlyDeletion() {
        val running = recording("in_progress")
        assertEquals(
            RecordStep.OpenSheet(RecordSheet.ConfirmDelete(running)),
            press(RecordButtonState.Recording(running), canStop = false),
        )
        assertFalse(RecordOption.STOP_AND_KEEP in recordOptions(RecordSheet.ConfirmDelete(running)))
    }

    // --- Refreshing the list ---

    @Test
    fun zappingReadsTheListAtMostOncePerThirtySeconds() {
        val policy = RecordingsRefreshPolicy()
        assertTrue(policy.shouldRefresh(RecordingsRefreshTrigger.TUNED, CHANNEL, 1_000L))
        assertFalse(policy.shouldRefresh(RecordingsRefreshTrigger.TUNED, CHANNEL + 1, 30_999L))
        assertTrue(policy.shouldRefresh(RecordingsRefreshTrigger.TUNED, CHANNEL + 1, 31_000L))
    }

    @Test
    fun openingReadsOnceAndALaterResumeReadsAgain() {
        val policy = RecordingsRefreshPolicy()
        assertTrue(policy.shouldRefresh(RecordingsRefreshTrigger.TUNED, CHANNEL, 1_000L))
        assertFalse(policy.shouldRefresh(RecordingsRefreshTrigger.RESUMED, CHANNEL, 1_100L))
        assertTrue(policy.shouldRefresh(RecordingsRefreshTrigger.RESUMED, CHANNEL, 5_000L))
    }

    @Test
    fun aDirectSourceChannelNeverReadsTheListOrUsesUpTheNextRead() {
        val policy = RecordingsRefreshPolicy()
        assertFalse(policy.shouldRefresh(RecordingsRefreshTrigger.TUNED, LOCAL_CHANNEL, 1_000L))
        assertFalse(policy.shouldRefresh(RecordingsRefreshTrigger.RESUMED, null, 1_000L))
        assertTrue(policy.shouldRefresh(RecordingsRefreshTrigger.TUNED, CHANNEL, 1_100L))
    }
}
