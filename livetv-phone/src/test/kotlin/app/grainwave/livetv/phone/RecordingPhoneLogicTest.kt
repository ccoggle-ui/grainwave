// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingNotice
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingsEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
        assertEquals(expected, message(RecordingsEvent.Scheduled(recording("scheduled"), notice = null), startMs - 10_000L))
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
    fun anEndedSpecificProgrammeIsNotReplacedByTheNextProgramme() {
        val next = GuideProgrammeDto(id = "p2", start = ENDS_AT, end = "2026-12-26T22:00:00Z", title = "Film")
        val ended = guideRecordDecision(
            channelId = CHANNEL,
            programme = programme,
            programmesOnChannel = listOf(programme, next),
            nowMs = afterMs,
            padding = RecordingPadding.DEFAULT,
            paddingSupported = true,
        )
        assertEquals(GuideRecordDecision.ProgrammeEnded, ended)

        val current = guideRecordDecision(
            channelId = CHANNEL,
            programme = programme,
            programmesOnChannel = listOf(programme, next),
            nowMs = duringMs,
            padding = RecordingPadding.DEFAULT,
            paddingSupported = true,
        ) as GuideRecordDecision.Schedule
        assertEquals(programme.id, current.request.programmeId)

        val channelOnly = guideRecordDecision(
            channelId = CHANNEL,
            programme = null,
            programmesOnChannel = listOf(programme, next),
            nowMs = afterMs,
            padding = RecordingPadding.DEFAULT,
            paddingSupported = true,
        ) as GuideRecordDecision.Schedule
        assertEquals(next.id, channelOnly.request.programmeId)

        val nothingOnAir = guideRecordDecision(
            channelId = CHANNEL,
            programme = null,
            programmesOnChannel = emptyList(),
            nowMs = afterMs,
            padding = RecordingPadding.DEFAULT,
            paddingSupported = true,
        )
        assertEquals(GuideRecordDecision.NothingOnAir, nothingOnAir)
    }

    // --- The player's record button ---

    private fun shows(
        channelId: Int? = CHANNEL,
        sourceCanRecord: Boolean = true,
        liveTvAvailable: Boolean = true,
        channelHidden: Boolean = false,
        profileAllowed: Boolean = true,
        inPipMode: Boolean = false,
    ) = showsRecordButton(channelId, sourceCanRecord, liveTvAvailable, channelHidden, profileAllowed, inPipMode)

    @Test
    fun theButtonShowsOnlyForAnAllowedGatewayChannelOnTheFullScreen() {
        assertTrue(shows())
        assertFalse(shows(channelId = null))
        assertFalse(shows(channelId = LOCAL_CHANNEL))
        assertFalse(shows(sourceCanRecord = false))
        assertFalse(shows(liveTvAvailable = false))
        assertFalse(shows(channelHidden = true))
        assertFalse(shows(profileAllowed = false))
        assertFalse(shows(inPipMode = true))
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
        assertFalse(policy.shouldRefresh(RecordingsRefreshTrigger.RESUMED, CHANNEL, 1_000L, sourceCanRecord = false))
        assertFalse(policy.shouldRefresh(RecordingsRefreshTrigger.RESUMED, CHANNEL, 1_000L, liveTvAvailable = false))
        assertTrue(policy.shouldRefresh(RecordingsRefreshTrigger.TUNED, CHANNEL, 1_100L))
    }

    // --- Single-flight guide lookup ---

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lookupSchedulesFoundProgrammeAndRefusesDoubleTap() = runTest {
        val gate = CompletableDeferred<List<GuideProgrammeDto>>()
        var lookups = 0
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val noProgramme = mutableListOf<Int>()
        val lookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, _ ->
                lookups++
                gate.await()
            },
            currentChannelId = { CHANNEL },
            onSchedule = { scheduled += it },
            onNoProgramme = { id, _ -> noProgramme += id },
            clockMs = { duringMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        assertTrue(lookup.isRunning)
        assertEquals(CHANNEL, lookup.searchingChannelId.value)
        assertFalse(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        assertEquals(1, lookups)

        gate.complete(listOf(programme))
        runCurrent()

        assertEquals(1, scheduled.size)
        assertEquals(programme.id, scheduled.single().programmeId)
        assertTrue(noProgramme.isEmpty())
        assertFalse(lookup.isRunning)
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun zapDuringLookupCancelsAndNeverSchedulesOldChannel() = runTest {
        val gate = CompletableDeferred<List<GuideProgrammeDto>>()
        var activeChannel: Int? = CHANNEL
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val noProgramme = mutableListOf<Int>()
        val lookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, _ -> gate.await() },
            currentChannelId = { activeChannel },
            onSchedule = { scheduled += it },
            onNoProgramme = { id, _ -> noProgramme += id },
            clockMs = { duringMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        activeChannel = CHANNEL + 1
        lookup.cancel()
        gate.complete(listOf(programme))
        runCurrent()

        assertTrue(scheduled.isEmpty())
        assertTrue(noProgramme.isEmpty())
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun channelChangeRightBeforeLookupReturnsStillSkipsScheduling() = runTest {
        val gate = CompletableDeferred<List<GuideProgrammeDto>>()
        var activeChannel: Int? = CHANNEL
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val noProgramme = mutableListOf<Int>()
        val lookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, _ -> gate.await() },
            currentChannelId = { activeChannel },
            onSchedule = { scheduled += it },
            onNoProgramme = { id, _ -> noProgramme += id },
            clockMs = { duringMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        activeChannel = CHANNEL + 1
        gate.complete(listOf(programme))
        runCurrent()

        assertTrue(scheduled.isEmpty())
        assertTrue(noProgramme.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lookupTimeoutFallsBackToManualLengthPicker() = runTest {
        val never = CompletableDeferred<List<GuideProgrammeDto>>()
        val picked = mutableListOf<Pair<Int, String>>()
        val lookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, _ -> never.await() },
            currentChannelId = { CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { id, name -> picked += id to name },
            clockMs = { duringMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        advanceTimeBy(FIND_PROGRAMME_TIMEOUT_MS + 1L)
        runCurrent()

        assertEquals(listOf(CHANNEL to "One"), picked)
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelledLookupCleanupDoesNotClearANewerChannelsLookup() = runTest {
        val gateA = CompletableDeferred<List<GuideProgrammeDto>>()
        val gateB = CompletableDeferred<List<GuideProgrammeDto>>()
        var activeChannel: Int? = CHANNEL
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val lookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { id, _ -> if (id == CHANNEL) gateA.await() else gateB.await() },
            currentChannelId = { activeChannel },
            onSchedule = { scheduled += it },
            onNoProgramme = { _, _ -> },
            clockMs = { duringMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        activeChannel = CHANNEL + 1
        lookup.cancel()
        assertTrue(lookup.start(CHANNEL + 1, "Two", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()

        assertEquals(CHANNEL + 1, lookup.searchingChannelId.value)
        assertTrue(lookup.isRunning)

        gateB.complete(listOf(programme))
        runCurrent()
        assertEquals(listOf(CHANNEL + 1), scheduled.map { it.channelId })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lookupLoadsNewWindowOnceWhenThreeHourBoundaryPassesBeforeAnswer() = runTest {
        val boundaryMs = requireNotNull(parseGuideInstantMs("2026-12-26T21:00:00Z"))
        val nextProgramme = GuideProgrammeDto(
            id = "p-next-window",
            start = "2026-12-26T21:00:00Z",
            end = "2026-12-26T22:00:00Z",
            title = "Late News",
        )
        var nowMs = boundaryMs - 1_000L
        val fetchTimes = mutableListOf<Long>()
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val picked = mutableListOf<Int>()
        val lookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, atMs ->
                fetchTimes += atMs
                if (fetchTimes.size == 1) {
                    delay(1_500L)
                    nowMs = boundaryMs + 500L
                    listOf(programme) // ended at 21:00:00Z
                } else {
                    delay(500L)
                    nowMs = boundaryMs + 1_000L
                    listOf(nextProgramme)
                }
            },
            currentChannelId = { CHANNEL },
            onSchedule = { scheduled += it },
            onNoProgramme = { id, _ -> picked += id },
            clockMs = { nowMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        advanceTimeBy(2_000L)
        runCurrent()

        assertEquals(2, fetchTimes.size)
        assertEquals(listOf(nextProgramme.id), scheduled.map { it.programmeId })
        assertTrue(picked.isEmpty())
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun windowBoundaryRetrySharesTheSameOverallTimeout() = runTest {
        val boundaryMs = requireNotNull(parseGuideInstantMs("2026-12-26T21:00:00Z"))
        var nowMs = boundaryMs - 1_000L
        var calls = 0
        val picked = mutableListOf<Pair<Int, String>>()
        val lookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, _ ->
                calls++
                if (calls == 1) {
                    delay(3_000L)
                    nowMs = boundaryMs + 2_000L
                    emptyList()
                } else {
                    delay(3_000L) // exceeds remaining 1s of the 4s overall timeout
                    listOf(GuideProgrammeDto(id = "late", start = "2026-12-26T21:00:00Z", end = "2026-12-26T22:00:00Z", title = "Late"))
                }
            },
            currentChannelId = { CHANNEL },
            onSchedule = { throw AssertionError("should have timed out within the single overall budget") },
            onNoProgramme = { id, name -> picked += id to name },
            clockMs = { nowMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        advanceTimeBy(FIND_PROGRAMME_TIMEOUT_MS + 1L)
        runCurrent()

        assertEquals(2, calls)
        assertEquals(listOf(CHANNEL to "One"), picked)
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun throwingLookupFallsBackToNoProgrammeAndCancelledScopeNeverSticksBusy() = runTest {
        val picked = mutableListOf<Pair<Int, String>>()
        val throwingLookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, _ -> throw IllegalStateException("cache failure") },
            currentChannelId = { CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { id, name -> picked += id to name },
            clockMs = { duringMs },
        )

        assertTrue(throwingLookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        assertEquals(listOf(CHANNEL to "One"), picked)
        assertFalse(throwingLookup.isRunning)
        assertNull(throwingLookup.searchingChannelId.value)

        // CancellationException is rethrown and does not open the manual length picker.
        val cancellingPicked = mutableListOf<Int>()
        val cancellingLookup = PhoneProgrammeRecordLookup(
            scope = this,
            findProgrammes = { _, _ -> throw CancellationException("cancelled") },
            currentChannelId = { CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { id, _ -> cancellingPicked += id },
            clockMs = { duringMs },
        )
        assertTrue(cancellingLookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        assertTrue(cancellingPicked.isEmpty())
        assertNull(cancellingLookup.searchingChannelId.value)

        // Already-cancelled scope refuses start and leaves busy state clear.
        val deadScope = CoroutineScope(coroutineContext + Job()).apply { cancel() }
        val deadLookup = PhoneProgrammeRecordLookup(
            scope = deadScope,
            findProgrammes = { _, _ -> listOf(programme) },
            currentChannelId = { CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { _, _ -> throw AssertionError("unexpected fallback") },
            clockMs = { duringMs },
        )
        assertFalse(deadLookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        assertFalse(deadLookup.isRunning)
        assertNull(deadLookup.searchingChannelId.value)
    }

    // --- Message routing & follow-up refresh ---

    @Test
    fun messageShowsOnlyInTheResumedActivityAndNeverTwiceInSplitScreen() {
        val router = PhoneRecordingMessageRouter()
        val guide = mutableListOf<PhoneRecordingMessage>()
        val player = mutableListOf<PhoneRecordingMessage>()
        val msg = PhoneRecordingMessage(R.string.livetv_phone_recording_scheduled)

        router.register("guide", eligible = false, deliver = guide::add)
        router.register("player", eligible = true, focused = true, deliver = player::add)
        router.post(msg)
        assertEquals(emptyList<PhoneRecordingMessage>(), guide)
        assertEquals(listOf(msg), player)

        // Split screen: both activities RESUMED, user interacted with guide (focused).
        router.update("player", eligible = true, focused = false)
        router.update("guide", eligible = true, focused = true)
        val msg2 = PhoneRecordingMessage(R.string.livetv_phone_recording_stopped)
        router.post(msg2)
        assertEquals(listOf(msg2), guide)
        assertEquals(listOf(msg), player)
    }

    @Test
    fun messageIsQueuedDuringTransitionAndDeliveredWhenAnActivityResumes() {
        val router = PhoneRecordingMessageRouter()
        val guide = mutableListOf<PhoneRecordingMessage>()
        val player = mutableListOf<PhoneRecordingMessage>()
        val msg = PhoneRecordingMessage(R.string.livetv_phone_recording_conflict)

        router.register("guide", eligible = false, deliver = guide::add)
        router.register("player", eligible = false, deliver = player::add)
        router.post(msg)
        assertTrue(guide.isEmpty())
        assertTrue(player.isEmpty())

        router.update("guide", eligible = true, focused = true)
        assertEquals(listOf(msg), guide)
        assertTrue(player.isEmpty())

        // Resuming the other activity afterwards must not replay the already-delivered message.
        router.update("player", eligible = true, focused = true)
        assertTrue(player.isEmpty())
    }

    @Test
    fun messageShowsInGuideWhilePlayerIsInPictureInPicture() {
        val router = PhoneRecordingMessageRouter()
        val guide = mutableListOf<PhoneRecordingMessage>()
        val player = mutableListOf<PhoneRecordingMessage>()
        val msg = PhoneRecordingMessage(R.string.livetv_phone_recording_stopped)

        router.register("guide", eligible = true, focused = true, deliver = guide::add)
        // Player in PiP reports eligible = false even while visible on screen.
        router.register("player", eligible = false, focused = false, deliver = player::add)
        router.post(msg)

        assertEquals(listOf(msg), guide)
        assertTrue(player.isEmpty())
    }

    @Test
    fun queuedMessagesExpireAfterTenSecondsAndPreserveTimestampOnRequeue() {
        var monotonicMs = 1_000L
        val router = PhoneRecordingMessageRouter(clockMs = { monotonicMs })
        val guide = mutableListOf<PhoneRecordingMessage>()
        val player = mutableListOf<StampedPhoneRecordingMessage>()
        val oldMsg = PhoneRecordingMessage(R.string.livetv_phone_recording_conflict)
        val freshMsg = PhoneRecordingMessage(R.string.livetv_phone_recording_stopped)

        router.register("guide", eligible = false, deliver = guide::add)
        router.post(oldMsg)
        monotonicMs = 5_000L
        router.post(freshMsg)

        // At 11_001ms, oldMsg (age 10_001ms) is expired while freshMsg (age 6_001ms) is still valid.
        monotonicMs = 11_001L
        router.update("guide", eligible = true, focused = true)
        assertEquals(listOf(freshMsg), guide)

        // Message delivered to player just as PiP begins is requeued keeping its original timestamp.
        guide.clear()
        router.update("guide", eligible = false, focused = false)
        router.registerStamped("player", eligible = true, focused = true, deliver = player::add)
        monotonicMs = 20_000L
        val pipMsg = PhoneRecordingMessage(R.string.livetv_phone_recording_scheduled)
        router.post(pipMsg)
        val received = player.single()
        assertEquals(20_000L, received.postedAtMs)

        // Requeued at 25_000ms (age 5s): kept in queue, not bounced back to player.
        monotonicMs = 25_000L
        router.requeue(received, excludeToken = "player")
        assertEquals(1, player.size)

        // At 30_001ms (age 10_001ms from original 20_000ms), draining drops it despite the later requeue.
        monotonicMs = 30_001L
        router.update("guide", eligible = true, focused = true)
        assertTrue(guide.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun queuedMessagesAndFollowUpRefreshClearOnIdentityTransition() = runTest {
        var identity = 1L
        val identityFlow = MutableStateFlow(identity)
        val events = MutableSharedFlow<RecordingsEvent>(extraBufferCapacity = 4)
        val router = PhoneRecordingMessageRouter(
            clockMs = { 1_000L },
            currentIdentity = { identity },
        )
        val delivered = mutableListOf<PhoneRecordingMessage>()
        router.register("guide", eligible = false, deliver = delivered::add)
        var refreshes = 0

        val job = collectPhoneRecordingEvents(
            events = events,
            router = router,
            onRefresh = { refreshes++ },
            formatTime = { "time" },
            clockMs = { duringMs },
            identityGeneration = identityFlow,
        )

        events.tryEmit(RecordingsEvent.Scheduled(recording("scheduled"), notice = null))
        runCurrent()

        // Identity switch clears queued messages and cancels the pending 5s follow-up refresh.
        identity = 2L
        identityFlow.value = identity
        runCurrent()

        router.update("guide", eligible = true, focused = true)
        assertTrue("queued message from prior identity was cleared", delivered.isEmpty())
        advanceTimeBy(RECORDING_FOLLOW_UP_REFRESH_MS + 1L)
        runCurrent()
        assertEquals("follow-up refresh from prior identity was cancelled", 0, refreshes)

        job.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun scheduledEventForDueRecordingTriggersOneFollowUpRefreshEvenWithSmallClockSkew() = runTest {
        val events = MutableSharedFlow<RecordingsEvent>(extraBufferCapacity = 4)
        val router = PhoneRecordingMessageRouter()
        val delivered = mutableListOf<PhoneRecordingMessage>()
        router.register("player", eligible = true, deliver = delivered::add)
        var refreshes = 0
        var nowMs = startMs - 10_000L

        val job = collectPhoneRecordingEvents(
            events = events,
            router = router,
            onRefresh = { refreshes++ },
            formatTime = { "time" },
            clockMs = { nowMs },
        )

        // Scheduled recording whose start is 10s ahead of local clock is still due via core clock slack.
        events.tryEmit(RecordingsEvent.Scheduled(recording("scheduled"), notice = null))
        runCurrent()
        advanceTimeBy(RECORDING_FOLLOW_UP_REFRESH_MS - 1L)
        runCurrent()
        assertEquals(0, refreshes)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, refreshes)
        assertEquals(1, delivered.size)

        // A future recording well past clock slack does not trigger a follow-up refresh.
        nowMs = beforeMs
        events.tryEmit(RecordingsEvent.Scheduled(recording("scheduled"), notice = null))
        advanceTimeBy(RECORDING_FOLLOW_UP_REFRESH_MS * 2)
        runCurrent()
        assertEquals(1, refreshes)

        job.cancel()
    }

    // --- Account / server switch availability refresh ---

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun availabilitySignalReemitsAfterAccountSwitchServerSwitchAndRecovery() = runTest {
        val info = GatewayInfoDto(version = "1")
        val me = MeDto(enabled = true, backendId = "b1", streamLimit = 2)
        val availability = MutableStateFlow<LiveTvAvailability>(
            LiveTvAvailability.Enabled("https://gw-a.test", info, me),
        )
        val session = MutableStateFlow<String?>("s1|https://silo-a.test|acct1|false")
        val access = MutableStateFlow(LiveTvProfileAccess.Allowed)
        val keys = mutableListOf<String?>()

        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            recordingsAvailabilitySignal(availability, session, access).collect(keys::add)
        }

        // Same server, account switch: session signal changes.
        session.value = "s1|https://silo-a.test|acct2|false"
        // Server switch through Unknown.
        availability.value = LiveTvAvailability.Unknown
        session.value = "s2|https://silo-b.test|acct3|false"
        availability.value = LiveTvAvailability.Enabled("https://gw-b.test", info, me)
        // Profile blocked then allowed again on the same session.
        access.value = LiveTvProfileAccess.Blocked
        access.value = LiveTvProfileAccess.Allowed

        assertEquals(
            listOf(
                "https://gw-a.test|s1|https://silo-a.test|acct1|false",
                "https://gw-a.test|s1|https://silo-a.test|acct2|false",
                null,
                "https://gw-b.test|s2|https://silo-b.test|acct3|false",
                null,
                "https://gw-b.test|s2|https://silo-b.test|acct3|false",
            ),
            keys,
        )
        collectJob.cancel()
    }
}
