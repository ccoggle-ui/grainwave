// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.recordings

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.recordings.RecordingFailure
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
    fun withoutGuideDataThePressLooksUpTheProgrammeBeforeAskingHowLong() {
        assertEquals(RecordPress.FindProgramme, press(RecordingsUiState(), programmes = emptyList()))
        assertEquals(RecordPress.FindProgramme, press(RecordingsUiState(), programmes = listOf(later)))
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
    fun aDueManualRecordingWithoutAGuideMatchCountsAsScheduledOrBusy() {
        val manual = recording(status = "scheduled", start = "2026-12-26T20:20:00Z", end = "2026-12-26T20:50:00Z")
        val state = RecordingsUiState(scheduled = listOf(manual))
        assertEquals(RecordPress.ManageScheduled(manual), press(state, programmes = emptyList()))
        assertEquals(
            RecordPress.Ignored,
            press(state.copy(pendingIds = setOf(manual.id)), programmes = emptyList()),
        )
    }

    @Test
    fun paddingPlanResolvesAPastProgrammeToWhatIsOnNow() {
        val plan = recordPaddingPlanFor(
            channelId = CHANNEL,
            selected = past,
            programmesOnChannel = listOf(past, onNow, later),
            nowMs = NOW,
            canPad = true,
        )
        assertEquals(RecordPaddingPlan(programme = onNow, choice = RecordingPaddingChoice.EndOnly), plan)

        val futurePlan = recordPaddingPlanFor(
            channelId = CHANNEL,
            selected = later,
            programmesOnChannel = listOf(past, onNow, later),
            nowMs = NOW,
            canPad = true,
        )
        assertEquals(RecordPaddingPlan(programme = later, choice = RecordingPaddingChoice.StartAndEnd), futurePlan)

        assertNull(
            recordPaddingPlanFor(
                channelId = CHANNEL,
                selected = past,
                programmesOnChannel = listOf(past, later),
                nowMs = NOW,
                canPad = true,
            ),
        )
        assertNull(
            recordPaddingPlanFor(
                channelId = CHANNEL,
                selected = onNow,
                programmesOnChannel = listOf(onNow),
                nowMs = NOW,
                canPad = false,
            ),
        )
    }

    @Test
    fun endedProgrammeIsReportedWhenFallbackIsOffWhilePlainRecordRecordsWhatIsOnNow() {
        val withPadding = guideRecordDecision(
            channelId = CHANNEL,
            programme = past,
            programmesOnChannel = listOf(past, onNow, later),
            nowMs = NOW,
            padding = RecordingPadding(startMinutes = 2, endMinutes = 10),
            paddingSupported = true,
            fallbackToOnNow = false,
        )
        assertEquals(GuideRecordDecision.ProgrammeEnded, withPadding)

        val plainRecord = guideRecordDecision(
            channelId = CHANNEL,
            programme = past,
            programmesOnChannel = listOf(past, onNow, later),
            nowMs = NOW,
            padding = RecordingPadding(startMinutes = 2, endMinutes = 10),
            paddingSupported = true,
            fallbackToOnNow = true,
        ) as GuideRecordDecision.Schedule
        assertEquals(onNow.id, plainRecord.request.programmeId)

        val emptyChannel = guideRecordDecision(
            channelId = CHANNEL,
            programme = null,
            programmesOnChannel = emptyList(),
            nowMs = NOW,
            padding = RecordingPadding.DEFAULT,
            paddingSupported = true,
            fallbackToOnNow = true,
        )
        assertEquals(GuideRecordDecision.NothingOnAir, emptyChannel)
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
    fun aNewRecordingIsNamedWhenItRunsNowOrStartsWithinClockSlack() {
        assertMessage(RecordingMessageKind.RecordingNow, "News", RecordingsEvent.Scheduled(recording(status = "in_progress")))
        assertMessage(RecordingMessageKind.RecordingNow, "News", RecordingsEvent.Scheduled(recording(status = "scheduled")))
        val slightlyAhead = recording(status = "scheduled", start = "2026-12-26T20:20:15Z", end = onNow.end)
        assertMessage(RecordingMessageKind.RecordingNow, "News", RecordingsEvent.Scheduled(slightlyAhead))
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
    fun channelChangesReadTheListAtMostEveryThirtySeconds() {
        val gate = RecordingsRefreshGate()
        gate.onRefreshed(1_000L)
        assertFalse(gate.tryAfterZap(30_999L))
        assertTrue(gate.tryAfterZap(31_000L))
        assertFalse(gate.tryAfterZap(32_000L))
        assertTrue(RecordingsRefreshGate().tryAfterZap(0L))
    }

    @Test
    fun comingBackFromThePlayerFocusesTheRecordingThatPlayed() {
        val state = RecordingsUiState(scheduled = listOf(row("a")), completed = listOf(row("b"), row("c")))
        assertEquals("c", rowToFocusOnEntry(RecordingsEntry("c"), state))
        assertEquals("a", rowToFocusOnEntry(RecordingsEntry("gone"), state))
        assertEquals("a", rowToFocusOnEntry(RecordingsEntry(null), state))
        assertNull(rowToFocusOnEntry(RecordingsEntry("c"), RecordingsUiState()))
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

    @Test
    fun failedStopOrDeleteClearsOnlyTheMatchingRowAction() {
        val action = RecordingRowAction("b", listOf("a", "b", "c"), keeps = true)
        assertEquals(action, clearRowActionOnFailure(action, "a"))
        assertNull(clearRowActionOnFailure(action, "b"))
        assertNull(clearRowActionOnFailure(null, "b"))
    }

    @Test
    fun doublePressAfterDeleteOrFocusHandOffNeverDeletesTwoRows() {
        val guard = DeleteDoublePressGuard(guardMs = 500L)
        assertTrue(guard.tryDelete(1_000L))
        assertFalse(guard.tryDelete(1_000L))
        assertFalse(guard.tryDelete(1_499L))
        assertTrue(guard.tryDelete(1_500L))

        // Slow network delete: focus lands on the next row at 2_800ms, re-arming the guard.
        guard.blockFrom(2_800L)
        assertFalse(guard.tryDelete(2_850L))
        assertFalse(guard.tryDelete(3_299L))
        assertTrue(guard.tryDelete(3_300L))

        // Reset on DeleteFailed lets the viewer retry immediately.
        assertFalse(guard.tryDelete(3_400L))
        guard.reset()
        assertTrue(guard.tryDelete(3_400L))
    }

    @Test
    fun focusTargetSkipsBusyRowsAndPicksNewRowWhenOnlyRowWasDeleted() {
        val before = RecordingsUiState(
            scheduled = listOf(row("a")),
            inProgress = listOf(row("b")),
            completed = listOf(row("c")),
        )
        // Next row c is busy -> pick non-busy row a before it instead of busy c.
        val deleteB = RecordingRowAction("b", before.rowIds(), keeps = false)
        assertEquals(
            "a",
            rowToFocusAfter(deleteB, before.copy(inProgress = emptyList(), pendingIds = setOf("c"))),
        )
        // All remaining rows busy -> wait (null).
        assertNull(
            rowToFocusAfter(deleteB, before.copy(inProgress = emptyList(), pendingIds = setOf("a", "c"))),
        )
        // Stopped row still busy -> wait (null).
        val stopB = RecordingRowAction("b", before.rowIds(), keeps = true)
        assertNull(
            rowToFocusAfter(
                stopB,
                before.copy(inProgress = emptyList(), completed = listOf(row("b"), row("c")), pendingIds = setOf("b")),
            ),
        )
        // Only row deleted while a new non-busy row has appeared -> focus the new row.
        val onlyDeleted = RecordingRowAction("a", listOf("a"), keeps = false)
        val newRowState = RecordingsUiState(scheduled = listOf(row("d")))
        assertEquals("d", rowToFocusAfter(onlyDeleted, newRowState))
        assertNull(rowToFocusAfter(onlyDeleted, newRowState.copy(pendingIds = setOf("d"))))
    }

    @Test
    fun failureFocusRestoresFailedActionOnlyWhenFocusWasLostAndViewerDidNotMoveOn() {
        val running = recording(status = "in_progress").copy(id = "live", playable = false)
        val playableDone = recording(status = "completed").copy(id = "done", playable = true)
        val state = RecordingsUiState(
            inProgress = listOf(running),
            completed = listOf(playableDone),
            canStopRecordings = true,
        )

        // Focus lost on failed delete -> returns to Delete button (even on a playable row).
        val deleteRestore = rowFocusTargetOnFailure(
            failedRecordingId = "done",
            isDelete = true,
            state = state,
            focusedRowId = null,
            viewerMovedOn = false,
        )
        assertEquals(
            RecordingFocusTarget("done", RecordingRowFocusButton.Delete, afterDelete = false, restoreAfterFailure = true),
            deleteRestore,
        )
        assertEquals(
            ResolvedRowFocusButton.Delete,
            resolvedFocusButton("done", deleteRestore!!.button, state),
        )

        // Focus lost on failed stop -> returns to Stop and keep button.
        val stopRestore = rowFocusTargetOnFailure(
            failedRecordingId = "live",
            isDelete = false,
            state = state,
            focusedRowId = null,
            viewerMovedOn = false,
        )
        assertEquals(
            ResolvedRowFocusButton.StopAndKeep,
            resolvedFocusButton("live", stopRestore!!.button, state),
        )

        // Viewer moved on, another row is focused, row still has focus, dialog is open, or row is busy -> never steal.
        assertNull(rowFocusTargetOnFailure("done", true, state, focusedRowId = "live", viewerMovedOn = false))
        assertNull(rowFocusTargetOnFailure("done", true, state, focusedRowId = "done", viewerMovedOn = false))
        assertNull(rowFocusTargetOnFailure("done", true, state, focusedRowId = null, viewerMovedOn = true))
        assertNull(rowFocusTargetOnFailure("done", true, state, focusedRowId = null, viewerMovedOn = false, dialogOpen = true))
        assertNull(rowFocusTargetOnFailure("done", true, state.copy(pendingIds = setOf("done")), focusedRowId = null, viewerMovedOn = false))
    }

    @Test
    fun deleteGuardReArmsOnlyWhenPostDeleteFocusLandsOnDirectDeleteButton() {
        val scheduledNonPlayable = recording(status = "scheduled").copy(id = "sched", playable = false)
        val runningRow = recording(status = "in_progress").copy(id = "run", playable = false)
        val completedPlayable = recording(status = "completed").copy(id = "play", playable = true)
        val completedNonPlayable = recording(status = "completed").copy(id = "del", playable = false)
        val state = RecordingsUiState(
            scheduled = listOf(scheduledNonPlayable),
            inProgress = listOf(runningRow),
            completed = listOf(completedPlayable, completedNonPlayable),
            canStopRecordings = true,
        )

        assertTrue(shouldArmDeleteGuardOnFocus(RecordingFocusTarget("sched", afterDelete = true), state))
        assertTrue(shouldArmDeleteGuardOnFocus(RecordingFocusTarget("del", afterDelete = true), state))
        assertFalse(shouldArmDeleteGuardOnFocus(RecordingFocusTarget("play", afterDelete = true), state))
        assertFalse(shouldArmDeleteGuardOnFocus(RecordingFocusTarget("run", afterDelete = true), state))
        assertFalse(
            "running row without stop shows Cancel and delete behind confirmation, not direct Delete",
            shouldArmDeleteGuardOnFocus(
                RecordingFocusTarget("run", afterDelete = true),
                state.copy(canStopRecordings = false),
            ),
        )
        assertFalse(shouldArmDeleteGuardOnFocus(RecordingFocusTarget("sched", afterDelete = false), state))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playerLookupSchedulesFoundProgrammeAndRefusesDoublePress() = runTest {
        val gate = CompletableDeferred<List<GuideProgrammeDto>>()
        var lookups = 0
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val lookup = PlayerProgrammeLookup(
            scope = this,
            findProgrammes = { _, _ ->
                lookups++
                gate.await()
            },
            isChannelStillCurrent = { it == CHANNEL },
            onSchedule = { scheduled += it },
            onNoProgramme = { _, _ -> throw AssertionError("unexpected fallback") },
            clockMs = { NOW },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding(2, 15), paddingSupported = true))
        assertEquals(CHANNEL, lookup.searchingChannelId.value)
        assertFalse(lookup.start(CHANNEL, "One", RecordingPadding(2, 15), paddingSupported = true))
        runCurrent()
        assertEquals(1, lookups)

        gate.complete(listOf(onNow, later))
        runCurrent()

        assertEquals(1, scheduled.size)
        assertEquals(onNow.id, scheduled.single().programmeId)
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun zapDuringPlayerLookupCancelsAndDoesNotScheduleOrPrompt() = runTest {
        val gate = CompletableDeferred<List<GuideProgrammeDto>>()
        var current = CHANNEL
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val prompted = mutableListOf<Int>()
        val lookup = PlayerProgrammeLookup(
            scope = this,
            findProgrammes = { _, _ -> gate.await() },
            isChannelStillCurrent = { it == current },
            onSchedule = { scheduled += it },
            onNoProgramme = { id, _ -> prompted += id },
            clockMs = { NOW },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        current = CHANNEL + 1
        lookup.cancel()
        gate.complete(listOf(onNow))
        runCurrent()

        assertTrue(scheduled.isEmpty())
        assertTrue(prompted.isEmpty())
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playerLookupTimeoutFallsBackToManualDurationPicker() = runTest {
        val never = CompletableDeferred<List<GuideProgrammeDto>>()
        val prompted = mutableListOf<Pair<Int, String>>()
        val lookup = PlayerProgrammeLookup(
            scope = this,
            findProgrammes = { _, _ -> never.await() },
            isChannelStillCurrent = { it == CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { id, name -> prompted += id to name },
            clockMs = { NOW },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        advanceTimeBy(FIND_PROGRAMME_TIMEOUT_MS + 1L)
        runCurrent()

        assertEquals(listOf(CHANNEL to "One"), prompted)
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playerLookupLoadsNewWindowOnceWhenBoundaryPassesWithinSameTimeout() = runTest {
        val boundaryMs = checkNotNull(parseGuideInstantMs("2026-12-26T21:00:00Z"))
        var nowMs = boundaryMs - 1_000L
        val fetchTimes = mutableListOf<Long>()
        val scheduled = mutableListOf<CreateRecordingRequest>()
        val lookup = PlayerProgrammeLookup(
            scope = this,
            findProgrammes = { _, atMs ->
                fetchTimes += atMs
                if (fetchTimes.size == 1) {
                    delay(1_500L)
                    nowMs = boundaryMs + 500L
                    listOf(onNow) // ended at 21:00:00Z
                } else {
                    delay(500L)
                    nowMs = boundaryMs + 1_000L
                    listOf(later) // 21:00:00Z - 22:00:00Z
                }
            },
            isChannelStillCurrent = { it == CHANNEL },
            onSchedule = { scheduled += it },
            onNoProgramme = { _, _ -> throw AssertionError("unexpected fallback") },
            clockMs = { nowMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        advanceTimeBy(2_000L)
        runCurrent()

        assertEquals(2, fetchTimes.size)
        assertEquals(listOf(later.id), scheduled.map { it.programmeId })
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playerLookupBoundaryRetryRespectsSingleOverallTimeout() = runTest {
        val boundaryMs = checkNotNull(parseGuideInstantMs("2026-12-26T21:00:00Z"))
        var nowMs = boundaryMs - 1_000L
        var calls = 0
        val prompted = mutableListOf<Pair<Int, String>>()
        val lookup = PlayerProgrammeLookup(
            scope = this,
            findProgrammes = { _, _ ->
                calls++
                if (calls == 1) {
                    delay(3_000L)
                    nowMs = boundaryMs + 2_000L
                    emptyList()
                } else {
                    delay(3_000L)
                    listOf(later)
                }
            },
            isChannelStillCurrent = { it == CHANNEL },
            onSchedule = { throw AssertionError("expected overall timeout") },
            onNoProgramme = { id, name -> prompted += id to name },
            clockMs = { nowMs },
        )

        assertTrue(lookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        advanceTimeBy(FIND_PROGRAMME_TIMEOUT_MS + 1L)
        runCurrent()

        assertEquals(2, calls)
        assertEquals(listOf(CHANNEL to "One"), prompted)
        assertNull(lookup.searchingChannelId.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun throwingPlayerLookupFallsBackAndCancelledScopeNeverSticksBusy() = runTest {
        val prompted = mutableListOf<Pair<Int, String>>()
        val throwingLookup = PlayerProgrammeLookup(
            scope = this,
            findProgrammes = { _, _ -> throw IllegalStateException("loader error") },
            isChannelStillCurrent = { it == CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { id, name -> prompted += id to name },
            clockMs = { NOW },
        )
        assertTrue(throwingLookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        assertEquals(listOf(CHANNEL to "One"), prompted)
        assertFalse(throwingLookup.isRunning)
        assertNull(throwingLookup.searchingChannelId.value)

        val cancelledPrompted = mutableListOf<Int>()
        val cancellingLookup = PlayerProgrammeLookup(
            scope = this,
            findProgrammes = { _, _ -> throw CancellationException("cancelled") },
            isChannelStillCurrent = { it == CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { id, _ -> cancelledPrompted += id },
            clockMs = { NOW },
        )
        assertTrue(cancellingLookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        runCurrent()
        assertTrue(cancelledPrompted.isEmpty())
        assertNull(cancellingLookup.searchingChannelId.value)

        val deadScope = CoroutineScope(coroutineContext + Job()).apply { cancel() }
        val deadLookup = PlayerProgrammeLookup(
            scope = deadScope,
            findProgrammes = { _, _ -> listOf(onNow) },
            isChannelStillCurrent = { it == CHANNEL },
            onSchedule = { throw AssertionError("unexpected schedule") },
            onNoProgramme = { _, _ -> throw AssertionError("unexpected fallback") },
            clockMs = { NOW },
        )
        assertFalse(deadLookup.start(CHANNEL, "One", RecordingPadding.DEFAULT, paddingSupported = true))
        assertFalse(deadLookup.isRunning)
        assertNull(deadLookup.searchingChannelId.value)
    }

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

        session.value = "s1|https://silo-a.test|acct2|false"
        availability.value = LiveTvAvailability.NotEnabled
        availability.value = LiveTvAvailability.Enabled("https://gw-a.test", info, me)
        access.value = LiveTvProfileAccess.Blocked
        access.value = LiveTvProfileAccess.Allowed

        assertEquals(
            listOf(
                "https://gw-a.test|s1|https://silo-a.test|acct1|false",
                "https://gw-a.test|s1|https://silo-a.test|acct2|false",
                null,
                "https://gw-a.test|s1|https://silo-a.test|acct2|false",
                null,
                "https://gw-a.test|s1|https://silo-a.test|acct2|false",
            ),
            keys,
        )
        collectJob.cancel()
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
        val past = GuideProgrammeDto(id = "past", start = "2026-12-26T19:00:00Z", end = "2026-12-26T20:00:00Z", title = "Earlier")
        val onNow = GuideProgrammeDto(id = "now", start = "2026-12-26T20:00:00Z", end = "2026-12-26T21:00:00Z", title = "News")
        val later = GuideProgrammeDto(id = "later", start = "2026-12-26T21:00:00Z", end = "2026-12-26T22:00:00Z", title = "Film")
    }
}