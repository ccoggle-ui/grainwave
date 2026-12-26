// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

import androidx.media3.common.C
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.api.RecordingsListResponse
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.player.effectiveRecordingDurationMs
import app.grainwave.livetv.player.recordingCapturedDurationMs
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recordings ViewModel: sections, delete, stop, schedule, play outcomes, capability flags,
 * record button state, double-press guard, captured-window helpers, and request building. Every wait
 * is an explicit state or event (`first { ... }`), never a drained scheduler, so the test is
 * deterministic without a sleep.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingsViewModelTest {
    @Test
    fun `recordings land in scheduled, in progress and completed sections in order`() =
        runTest {
            val source = FakeRecordingsSource(
                listed = listOf(
                    recording("late", STATUS_SCHEDULED, START_MS + 2 * HOUR_MS),
                    recording("early", STATUS_SCHEDULED, START_MS),
                    recording("live", STATUS_IN_PROGRESS, START_MS + HOUR_MS),
                    recording("old", STATUS_COMPLETED, START_MS - 2 * HOUR_MS),
                    recording("recent", STATUS_COMPLETED, START_MS - HOUR_MS),
                    recording("stopped", STATUS_STOPPED, START_MS - 90 * MINUTE_MS),
                ),
            )
            val viewModel = viewModel(source)

            viewModel.refresh()
            val state = viewModel.state.first { !it.loading && !it.isEmpty }

            assertEquals("scheduled runs earliest first", listOf("early", "late"), state.scheduled.map { it.id })
            assertEquals(listOf("live"), state.inProgress.map { it.id })
            assertEquals(
                "completed (and stopped) runs latest first",
                listOf("recent", "stopped", "old"),
                state.completed.map { it.id },
            )
            assertNull("a successful list is not a failed list", state.pendingId)
        }

    @Test
    fun `a delete removes the recording from its section and reports it`() =
        runTest {
            val source = FakeRecordingsSource(listed = listOf(recording("done", STATUS_COMPLETED, START_MS)))
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            viewModel.state.first { it.completed.isNotEmpty() }

            viewModel.delete("done")

            val state = viewModel.state.first { it.isEmpty }
            assertNull("the busy row clears once the delete lands", state.pendingId)
            val deleted = log.await { it is RecordingsEvent.Deleted } as RecordingsEvent.Deleted
            assertEquals("done", deleted.recordingId)
        }

    @Test
    fun `a failed delete keeps the recording and reports it`() =
        runTest {
            val source = FakeRecordingsSource(
                listed = listOf(recording("done", STATUS_COMPLETED, START_MS)),
                deleteResult = GatewayResult.Problem(status = 503, code = GatewayProblemCodes.BACKEND_UNAVAILABLE),
            )
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            viewModel.state.first { it.completed.isNotEmpty() }

            viewModel.delete("done")

            val failed = log.await { it is RecordingsEvent.DeleteFailed }
            assertEquals("done", (failed as RecordingsEvent.DeleteFailed).recordingId)
            val state = viewModel.state.first { it.pendingId == null }
            assertEquals("the failed delete leaves the row in place", listOf("done"), state.completed.map { it.id })
        }

    @Test
    fun `stop replaces the row with the stopped recording and clears pending`() =
        runTest {
            val running = recording("live", STATUS_IN_PROGRESS, START_MS)
            val stopped = running.copy(
                status = STATUS_STOPPED,
                playable = true,
                recordStart = formatGuideInstantUtc(START_MS),
                recordEnd = formatGuideInstantUtc(START_MS + 15 * MINUTE_MS),
            )
            val gate = CompletableDeferred<GatewayResult<RecordingDto>>()
            val source = FakeRecordingsSource(
                listed = listOf(running),
                onStop = { gate.await() },
            )
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            viewModel.state.first { it.inProgress.size == 1 }

            viewModel.stop("live")
            viewModel.state.first { it.pendingId == "live" }

            gate.complete(GatewayResult.Success(stopped))

            val event = log.await { it is RecordingsEvent.Stopped } as RecordingsEvent.Stopped
            assertEquals(stopped, event.recording)
            val state = viewModel.state.first { it.pendingId == null && it.inProgress.isEmpty() }
            assertEquals(listOf("live"), state.completed.map { it.id })
            assertEquals(stopped.recordEnd, state.completed.single().recordEnd)
        }

    @Test
    fun `stop on recording_not_active emits StopNotActive and refreshes the list`() =
        runTest {
            val running = recording("live", STATUS_IN_PROGRESS, START_MS)
            val finished = running.copy(status = STATUS_COMPLETED, playable = true)
            val source = FakeRecordingsSource(
                listed = listOf(running),
                stopResult = GatewayResult.Problem(status = 409, code = GatewayProblemCodes.RECORDING_NOT_ACTIVE),
            )
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            viewModel.state.first { it.inProgress.size == 1 }

            source.listed = listOf(finished)
            viewModel.stop("live")

            val event = log.await { it is RecordingsEvent.StopNotActive } as RecordingsEvent.StopNotActive
            assertEquals("live", event.recordingId)
            val refreshed = viewModel.state.first { !it.loading && it.inProgress.isEmpty() && it.completed.size == 1 }
            assertNull(refreshed.pendingId)
            assertEquals("live", refreshed.completed.single().id)
            assertEquals(2, source.listCalls)
        }

    @Test
    fun `a failed stop keeps the recording in progress and reports StopFailed`() =
        runTest {
            val running = recording("live", STATUS_IN_PROGRESS, START_MS)
            val source = FakeRecordingsSource(
                listed = listOf(running),
                stopResult = GatewayResult.Problem(status = 503, code = GatewayProblemCodes.BACKEND_UNAVAILABLE),
            )
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            viewModel.state.first { it.inProgress.size == 1 }

            viewModel.stop("live")

            val event = log.await { it is RecordingsEvent.StopFailed } as RecordingsEvent.StopFailed
            assertEquals("live", event.recordingId)
            val state = viewModel.state.first { it.pendingId == null }
            assertEquals(listOf("live"), state.inProgress.map { it.id })
            assertEquals(1, source.listCalls)
        }

    @Test
    fun `an overlapping schedule is reported as a conflict`() =
        runTest {
            val source = FakeRecordingsSource(
                createResult = GatewayResult.Problem(status = 409, code = GatewayProblemCodes.RECORDING_CONFLICT),
            )
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)

            viewModel.schedule(CreateRecordingRequest(channelId = 7, programmeId = "p-1"))

            val failed = log.await { it is RecordingsEvent.ScheduleFailed } as RecordingsEvent.ScheduleFailed
            assertEquals(RecordingFailure.Conflict, failed.reason)
        }

    @Test
    fun `a successful schedule joins the scheduled section and parses known notices while ignoring unknown ones`() =
        runTest {
            val startsLateTime = formatGuideInstantUtc(START_MS + HOUR_MS + 3 * MINUTE_MS)
            val createdLate = recording(
                id = "late-1",
                status = STATUS_SCHEDULED,
                startMs = START_MS + HOUR_MS,
                recordStart = startsLateTime,
                notice = "starts_late",
            )
            val source = FakeRecordingsSource(createResult = GatewayResult.Success(createdLate))
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)

            viewModel.schedule(CreateRecordingRequest(channelId = 7, programmeId = "p-1"))

            val lateEvent = log.await { it is RecordingsEvent.Scheduled } as RecordingsEvent.Scheduled
            val lateNotice = lateEvent.notice as RecordingNotice.StartsLate
            assertEquals(startsLateTime, lateNotice.recordStart)
            assertEquals(START_MS + HOUR_MS + 3 * MINUTE_MS, lateNotice.recordStartMs)
            val state = viewModel.state.first { it.scheduled.isNotEmpty() }
            assertEquals(listOf("late-1"), state.scheduled.map { it.id })

            val shortened = recording(
                id = "short-1",
                status = STATUS_SCHEDULED,
                startMs = START_MS + 2 * HOUR_MS,
                notice = "padding_shortened",
            )
            source.createResult = GatewayResult.Success(shortened)
            viewModel.schedule(CreateRecordingRequest(channelId = 8, programmeId = "p-2"))
            val shortEvent = log.await {
                it is RecordingsEvent.Scheduled && it.recording.id == "short-1"
            } as RecordingsEvent.Scheduled
            assertEquals(RecordingNotice.PaddingShortened, shortEvent.notice)

            val unknown = recording(
                id = "unk-1",
                status = STATUS_SCHEDULED,
                startMs = START_MS + 3 * HOUR_MS,
                notice = "future_unknown_notice",
            )
            source.createResult = GatewayResult.Success(unknown)
            viewModel.schedule(CreateRecordingRequest(channelId = 9, programmeId = "p-3"))
            val unknownEvent = log.await {
                it is RecordingsEvent.Scheduled && it.recording.id == "unk-1"
            } as RecordingsEvent.Scheduled
            assertNull("unknown notice values are ignored", unknownEvent.notice)
        }

    @Test
    fun `double press drops a second create for the same channel while one is in flight`() =
        runTest {
            val ch7Started = CompletableDeferred<Unit>()
            val ch8Started = CompletableDeferred<Unit>()
            val ch7Gate = CompletableDeferred<GatewayResult<RecordingDto>>()
            val ch8Gate = CompletableDeferred<GatewayResult<RecordingDto>>()
            val source = FakeRecordingsSource(
                onCreate = { req ->
                    if (req.channelId == 7) {
                        ch7Started.complete(Unit)
                        ch7Gate.await()
                    } else {
                        ch8Started.complete(Unit)
                        ch8Gate.await()
                    }
                },
            )
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)

            val req7 = CreateRecordingRequest(channelId = 7, programmeId = "p-7")
            val req8 = CreateRecordingRequest(channelId = 8, programmeId = "p-8")
            viewModel.schedule(req7)
            viewModel.schedule(req7) // dropped
            viewModel.schedule(req8) // different channel: allowed

            ch7Started.await()
            ch8Started.await()
            val busyState = viewModel.state.first { 7 in it.pendingCreateChannelIds && 8 in it.pendingCreateChannelIds }
            assertEquals(
                RecordButtonState.Busy,
                recordButtonStateFor(busyState, channelId = 7, programmeOnNow = null, nowMs = NOW_MS),
            )
            assertEquals("second create on channel 7 was dropped", 2, source.createCalls)

            ch7Gate.complete(GatewayResult.Success(recording("r-7", STATUS_SCHEDULED, START_MS + HOUR_MS)))
            ch8Gate.complete(GatewayResult.Success(recording("r-8", STATUS_SCHEDULED, START_MS + HOUR_MS, channelId = 8)))
            log.await { it is RecordingsEvent.Scheduled && it.recording.id == "r-7" }
            log.await { it is RecordingsEvent.Scheduled && it.recording.id == "r-8" }
            viewModel.state.first { it.pendingCreateChannelIds.isEmpty() }

            // Once the first finishes, another create on channel 7 is accepted again.
            source.onCreate = null
            source.createResult = GatewayResult.Success(recording("r-7b", STATUS_SCHEDULED, START_MS + 2 * HOUR_MS))
            viewModel.schedule(CreateRecordingRequest(channelId = 7, programmeId = "p-7b"))
            log.await { it is RecordingsEvent.Scheduled && it.recording.id == "r-7b" }
            assertEquals(3, source.createCalls)
        }

    @Test
    fun `play hands the signed playback url to the caller`() =
        runTest {
            val source = FakeRecordingsSource(
                listed = listOf(recording("done", STATUS_COMPLETED, START_MS)),
                playResult = GatewayResult.Success(
                    RecordingPlayResponse(
                        url = "https://silo.example/livetv/rec/tok",
                        token = "tok",
                        kind = RecordingPlaybackKind.FILE,
                        expiresAt = formatGuideInstantUtc(START_MS + HOUR_MS),
                    ),
                ),
            )
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            viewModel.state.first { it.completed.isNotEmpty() }

            viewModel.play("done")

            val ready = log.await { it is RecordingsEvent.Ready } as RecordingsEvent.Ready
            assertEquals("done", ready.recording.id)
            assertEquals("https://silo.example/livetv/rec/tok", ready.playback.url)
        }

    @Test
    fun `a blocked profile gets no playback url`() =
        runTest {
            val source = FakeRecordingsSource(listed = listOf(recording("done", STATUS_COMPLETED, START_MS)))
            val viewModel = viewModel(source, FakeLiveTvProfileGate(LiveTvProfileAccess.Blocked))
            val log = recordEvents(viewModel)
            viewModel.refresh()
            viewModel.state.first { it.completed.isNotEmpty() }

            viewModel.play("done")

            val failed = log.await { it is RecordingsEvent.PlayFailed } as RecordingsEvent.PlayFailed
            assertEquals("done", failed.recordingId)
            assertEquals("the gateway is never asked", 0, source.playCalls)
        }

    @Test
    fun `a future programme is recorded by id and an airing one from now to its end when padding is not advertised`() {
        val upcoming = programme("p-future", NOW_MS + MINUTE_MS, NOW_MS + HOUR_MS)
        val future = recordingRequestFor(
            channelId = 7,
            programme = upcoming,
            programmesOnChannel = emptyList(),
            nowMs = NOW_MS,
            padding = RecordingPadding(startMinutes = 2, endMinutes = 10),
            paddingSupported = false,
        )
        assertEquals("p-future", future?.programmeId)
        assertNull("a future programme sends no explicit window", future?.start)
        assertNull("no padStartMinutes on old gateway", future?.padStartMinutes)
        assertNull("no padEndMinutes on old gateway", future?.padEndMinutes)

        val airing = programme("p-airing", NOW_MS - MINUTE_MS, NOW_MS + HOUR_MS)
        val remainder = recordingRequestFor(
            channelId = 7,
            programme = airing,
            programmesOnChannel = emptyList(),
            nowMs = NOW_MS,
            padding = RecordingPadding(startMinutes = 2, endMinutes = 10),
            paddingSupported = false,
        )
        assertEquals("an airing programme records from now", formatGuideInstantUtc(NOW_MS), remainder?.start)
        assertEquals("…to the programme's end", airing.end, remainder?.end)
        assertNull("an airing programme sends no programme id", remainder?.programmeId)
        assertNull(remainder?.padStartMinutes)
        assertNull(remainder?.padEndMinutes)
    }

    @Test
    fun `when padding is advertised, future and on-air programmes send programmeId and both pad fields`() {
        val padding = RecordingPadding(startMinutes = 2, endMinutes = 10)

        val upcoming = programme("p-future", NOW_MS + MINUTE_MS, NOW_MS + HOUR_MS)
        val future = recordingRequestFor(
            channelId = 7,
            programme = upcoming,
            programmesOnChannel = emptyList(),
            nowMs = NOW_MS,
            padding = padding,
            paddingSupported = true,
        )
        assertEquals("p-future", future?.programmeId)
        assertNull(future?.start)
        assertNull(future?.end)
        assertEquals(2, future?.padStartMinutes)
        assertEquals(10, future?.padEndMinutes)

        val airing = programme("p-airing", NOW_MS - 10 * MINUTE_MS, NOW_MS + HOUR_MS)
        val onAir = recordingRequestFor(
            channelId = 7,
            programme = airing,
            programmesOnChannel = emptyList(),
            nowMs = NOW_MS,
            padding = padding,
            paddingSupported = true,
        )
        assertEquals("on-air uses programmeId when dvr.padding is advertised", "p-airing", onAir?.programmeId)
        assertNull("on-air does not send start = now when dvr.padding is advertised", onAir?.start)
        assertNull(onAir?.end)
        assertEquals("already on air forces padStartMinutes = 0", 0, onAir?.padStartMinutes)
        assertEquals(10, onAir?.padEndMinutes)

        val noIdAiring = programme("   ", NOW_MS - 10 * MINUTE_MS, NOW_MS + HOUR_MS)
        val fallback = recordingRequestFor(
            channelId = 7,
            programme = noIdAiring,
            programmesOnChannel = emptyList(),
            nowMs = NOW_MS,
            padding = padding,
            paddingSupported = true,
        )
        assertNull("no usable id falls back to start/end form", fallback?.programmeId)
        assertEquals(formatGuideInstantUtc(NOW_MS), fallback?.start)
        assertEquals(noIdAiring.end, fallback?.end)
        assertNull("fallback sends no padStartMinutes", fallback?.padStartMinutes)
        assertNull("fallback sends no padEndMinutes", fallback?.padEndMinutes)
    }

    @Test
    fun `a channel with nothing on air now has nothing to record, and ended falls back to airing`() {
        val ended = programme("p-ended", NOW_MS - 2 * HOUR_MS, NOW_MS - MINUTE_MS)
        assertNull(recordingRequestFor(channelId = 7, programme = ended, programmesOnChannel = emptyList(), nowMs = NOW_MS))

        val airing = programme("p-airing", NOW_MS - MINUTE_MS, NOW_MS + HOUR_MS)
        val channelOnly = recordingRequestFor(channelId = 7, programme = null, programmesOnChannel = listOf(airing), nowMs = NOW_MS)
        assertEquals("a channel-only Record titles the programme on air", "Show p-airing", channelOnly?.title)
        assertEquals("…and records from now", formatGuideInstantUtc(NOW_MS), channelOnly?.start)

        val endedFallbackPadded = recordingRequestFor(
            channelId = 7,
            programme = ended,
            programmesOnChannel = listOf(airing),
            nowMs = NOW_MS,
            padding = RecordingPadding(1, 5),
            paddingSupported = true,
        )
        assertEquals("p-airing", endedFallbackPadded?.programmeId)
        assertEquals(0, endedFallbackPadded?.padStartMinutes)
        assertEquals(5, endedFallbackPadded?.padEndMinutes)

        assertNull(recordingRequestFor(channelId = 7, programme = null, programmesOnChannel = listOf(ended), nowMs = NOW_MS))
    }

    @Test
    fun `manualRecordingRequest builds 30, 60 and 120 minute windows without padding`() {
        for (minutes in listOf(30, 60, 120)) {
            val req = manualRecordingRequest(
                channelId = 12,
                channelName = "ESPN",
                durationMinutes = minutes,
                nowMs = NOW_MS,
            )
            assertEquals(12, req?.channelId)
            assertNull(req?.programmeId)
            assertEquals("ESPN", req?.title)
            assertEquals(formatGuideInstantUtc(NOW_MS), req?.start)
            assertEquals(formatGuideInstantUtc(NOW_MS + minutes * MINUTE_MS), req?.end)
            assertNull(req?.padStartMinutes)
            assertNull(req?.padEndMinutes)
        }
        assertNull(manualRecordingRequest(channelId = 12, channelName = "ESPN", durationMinutes = 45, nowMs = NOW_MS))
    }

    @Test
    fun `record button state handles idle, scheduled, running during late-end padding, busy, and another device after refresh`() =
        runTest {
            val progA = programme("p-a", NOW_MS - HOUR_MS, NOW_MS)
            val progB = programme("p-b", NOW_MS, NOW_MS + HOUR_MS)
            val progC = programme("p-c", NOW_MS + HOUR_MS, NOW_MS + 2 * HOUR_MS)

            // Programme A ran 19:00-20:00 with 5m late-end padding (until 20:05). At 20:02, Programme B is on air.
            val runningA = recording(
                id = "rec-a",
                status = STATUS_IN_PROGRESS,
                startMs = NOW_MS - HOUR_MS,
                endMs = NOW_MS,
                recordStart = formatGuideInstantUtc(NOW_MS - HOUR_MS - MINUTE_MS),
                recordEnd = formatGuideInstantUtc(NOW_MS + 5 * MINUTE_MS),
            )
            val scheduledB = recording(
                id = "rec-b",
                status = STATUS_SCHEDULED,
                startMs = NOW_MS,
                endMs = NOW_MS + HOUR_MS,
            )
            val scheduledC = recording(
                id = "rec-c",
                status = STATUS_SCHEDULED,
                startMs = NOW_MS + HOUR_MS,
                endMs = NOW_MS + 2 * HOUR_MS,
            )

            val duringPaddingTail = NOW_MS + 2 * MINUTE_MS
            val stateWithBoth = RecordingsUiState(
                inProgress = listOf(runningA),
                scheduled = listOf(scheduledB, scheduledC),
            )
            assertEquals(
                "running recording wins during late-end padding even when current programme differs and is scheduled",
                RecordButtonState.Recording(runningA),
                recordButtonStateFor(stateWithBoth, channelId = 7, programmeOnNow = progB, nowMs = duringPaddingTail),
            )
            assertEquals(
                "once past recordEnd, falls through to Scheduled for progB",
                RecordButtonState.Scheduled(scheduledB),
                recordButtonStateFor(stateWithBoth, channelId = 7, programmeOnNow = progB, nowMs = NOW_MS + 6 * MINUTE_MS),
            )
            assertEquals(
                "scheduled next programme does not mark current programme as Scheduled",
                RecordButtonState.Idle,
                recordButtonStateFor(
                    RecordingsUiState(scheduled = listOf(scheduledC)),
                    channelId = 7,
                    programmeOnNow = progB,
                    nowMs = NOW_MS + MINUTE_MS,
                ),
            )
            assertEquals(
                "in-flight stop/delete marks the matching recording Busy",
                RecordButtonState.Busy,
                recordButtonStateFor(
                    stateWithBoth.copy(pendingId = "rec-a"),
                    channelId = 7,
                    programmeOnNow = progB,
                    nowMs = duringPaddingTail,
                ),
            )
            assertEquals(
                "another channel is unaffected",
                RecordButtonState.Idle,
                recordButtonStateFor(stateWithBoth, channelId = 99, programmeOnNow = progA, nowMs = duringPaddingTail),
            )

            // Recording started on another device becomes Recording after refresh() via the ViewModel flow.
            val source = FakeRecordingsSource(listed = emptyList())
            val viewModel = viewModel(source)
            val buttonFlow = viewModel.recordButtonState(channelId = 7, programmeOnNow = progB, nowMs = duringPaddingTail)
            assertEquals(RecordButtonState.Idle, buttonFlow.first())

            source.listed = listOf(runningA)
            viewModel.refresh()
            assertEquals(
                RecordButtonState.Recording(runningA),
                buttonFlow.first { it is RecordButtonState.Recording },
            )
        }

    @Test
    fun `capability flags follow gateway features from LiveTvAvailabilityHolder`() =
        runTest {
            val holder = LiveTvAvailabilityHolder()
            val viewModel = viewModel(FakeRecordingsSource(), availabilityHolder = holder)

            assertFalse(viewModel.state.value.canPadRecordings)
            assertFalse(viewModel.state.value.canStopRecordings)
            assertFalse(viewModel.canPadRecordings.first())
            assertFalse(viewModel.canStopRecordings.first())

            holder.update(
                LiveTvAvailability.Enabled(
                    gatewayBaseUrl = "https://gw.example",
                    info = GatewayInfoDto(
                        version = "1.0",
                        features = listOf(GatewayFeatureNames.DVR_PADDING, GatewayFeatureNames.DVR_STOP),
                    ),
                    me = MeDto(enabled = true, backendId = "b1", streamLimit = 2),
                ),
            )

            val enabledState = viewModel.state.first { it.canPadRecordings && it.canStopRecordings }
            assertTrue(enabledState.canPadRecordings)
            assertTrue(enabledState.canStopRecordings)
            assertTrue(viewModel.canPadRecordings.first())
            assertTrue(viewModel.canStopRecordings.first())

            holder.clear()
            val clearedState = viewModel.state.first { !it.canPadRecordings && !it.canStopRecordings }
            assertFalse(clearedState.canPadRecordings)
            assertFalse(clearedState.canStopRecordings)
        }

    @Test
    fun `capturedWindowIfDifferent returns the window only when either edge differs by more than one minute`() {
        val legacy = recording("old", STATUS_SCHEDULED, START_MS)
        assertNull("no recordStart/recordEnd means no note", capturedWindowIfDifferent(legacy))

        val exactOneMinute = recording(
            id = "one-min",
            status = STATUS_SCHEDULED,
            startMs = START_MS,
            recordStart = formatGuideInstantUtc(START_MS - MINUTE_MS),
            recordEnd = formatGuideInstantUtc(START_MS + HOUR_MS),
        )
        assertNull("exactly one minute at both edges is not more than one minute", capturedWindowIfDifferent(exactOneMinute))

        val padded = recording(
            id = "padded",
            status = STATUS_SCHEDULED,
            startMs = START_MS,
            recordStart = formatGuideInstantUtc(START_MS - MINUTE_MS),
            recordEnd = formatGuideInstantUtc(START_MS + HOUR_MS + 5 * MINUTE_MS),
        )
        assertEquals(
            RecordingWindow(
                startMs = START_MS - MINUTE_MS,
                endMs = START_MS + HOUR_MS + 5 * MINUTE_MS,
            ),
            capturedWindowIfDifferent(padded),
        )

        val stoppedEarly = recording(
            id = "stopped",
            status = STATUS_STOPPED,
            startMs = START_MS,
            recordStart = formatGuideInstantUtc(START_MS),
            recordEnd = formatGuideInstantUtc(START_MS + 12 * MINUTE_MS),
        )
        assertEquals(
            RecordingWindow(startMs = START_MS, endMs = START_MS + 12 * MINUTE_MS),
            capturedWindowIfDifferent(stoppedEarly),
        )
    }

    @Test
    fun `playback length uses recordStart and recordEnd when present and falls back to start and end`() {
        val padded = recording(
            id = "padded",
            status = STATUS_COMPLETED,
            startMs = START_MS,
            recordStart = formatGuideInstantUtc(START_MS - MINUTE_MS),
            recordEnd = formatGuideInstantUtc(START_MS + HOUR_MS + 5 * MINUTE_MS),
        )
        assertEquals(66 * MINUTE_MS, recordingCapturedDurationMs(padded))

        val stoppedEarly = recording(
            id = "early",
            status = STATUS_STOPPED,
            startMs = START_MS,
            recordStart = formatGuideInstantUtc(START_MS),
            recordEnd = formatGuideInstantUtc(START_MS + 12 * MINUTE_MS),
        )
        assertEquals(12 * MINUTE_MS, recordingCapturedDurationMs(stoppedEarly))

        val legacy = recording("legacy", STATUS_COMPLETED, START_MS)
        assertEquals(HOUR_MS, recordingCapturedDurationMs(legacy))

        assertEquals(66 * MINUTE_MS, effectiveRecordingDurationMs(C.TIME_UNSET, 66 * MINUTE_MS))
        assertEquals(42 * MINUTE_MS, effectiveRecordingDurationMs(42 * MINUTE_MS, 66 * MINUTE_MS))
    }

    private fun TestScope.viewModel(
        source: RecordingsSource,
        profileGate: LiveTvProfileGate = FakeLiveTvProfileGate(),
        availabilityHolder: LiveTvAvailabilityHolder? = null,
    ): RecordingsViewModel =
        RecordingsViewModel(
            source = source,
            scope = backgroundScope,
            profileGate = profileGate,
            availabilityHolder = availabilityHolder,
        )

    /**
     * Collects the ViewModel's events into a list. Launched with [CoroutineStart.UNDISPATCHED] so the
     * collector is subscribed before the call it waits for: a `SharedFlow` replays nothing.
     */
    private fun TestScope.recordEvents(viewModel: RecordingsViewModel): EventLog {
        val log = EventLog()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            viewModel.events.collect { event -> log.events.update { it + event } }
        }
        return log
    }

    private fun recording(
        id: String,
        status: String,
        startMs: Long,
        endMs: Long = startMs + HOUR_MS,
        channelId: Int = 7,
        recordStart: String? = null,
        recordEnd: String? = null,
        notice: String? = null,
    ): RecordingDto =
        RecordingDto(
            id = id,
            channelId = channelId,
            channelName = "News",
            start = formatGuideInstantUtc(startMs),
            end = formatGuideInstantUtc(endMs),
            status = status,
            title = "Show $id",
            playable = status == STATUS_COMPLETED,
            recordStart = recordStart,
            recordEnd = recordEnd,
            notice = notice,
        )

    private fun programme(id: String, startMs: Long, endMs: Long): GuideProgrammeDto =
        GuideProgrammeDto(
            id = id,
            start = formatGuideInstantUtc(startMs),
            end = formatGuideInstantUtc(endMs),
            title = "Show $id",
        )

    private companion object {
        const val MINUTE_MS: Long = 60_000L
        const val HOUR_MS: Long = 60 * MINUTE_MS
        const val NOW_MS: Long = 1_765_000_000_000L
        const val START_MS: Long = NOW_MS
        const val STATUS_SCHEDULED: String = "scheduled"
        const val STATUS_IN_PROGRESS: String = "in_progress"
        const val STATUS_COMPLETED: String = "completed"
        const val STATUS_STOPPED: String = "stopped"
    }
}

/** The ViewModel's events in emission order, with a way to suspend until one matches. */
private class EventLog {
    val events = MutableStateFlow<List<RecordingsEvent>>(emptyList())

    /** Suspends until an event satisfies [predicate] and returns the first matching one. */
    suspend fun await(predicate: (RecordingsEvent) -> Boolean): RecordingsEvent =
        events.first { recorded -> recorded.any(predicate) }.first(predicate)
}

/** In-memory [RecordingsSource]: the ViewModel's rules are under test, not the HTTP calls. */
private class FakeRecordingsSource(
    var listed: List<RecordingDto> = emptyList(),
    var createResult: GatewayResult<RecordingDto> =
        GatewayResult.Problem(status = 503, code = GatewayProblemCodes.BACKEND_UNAVAILABLE),
    var deleteResult: GatewayResult<Unit> = GatewayResult.Success(Unit),
    var stopResult: GatewayResult<RecordingDto> =
        GatewayResult.Problem(status = 503, code = GatewayProblemCodes.BACKEND_UNAVAILABLE),
    var playResult: GatewayResult<RecordingPlayResponse> =
        GatewayResult.Problem(status = 404, code = GatewayProblemCodes.NOT_FOUND),
    var onCreate: (suspend (CreateRecordingRequest) -> GatewayResult<RecordingDto>)? = null,
    var onStop: (suspend (String) -> GatewayResult<RecordingDto>)? = null,
) : RecordingsSource {
    var listCalls: Int = 0
        private set

    var createCalls: Int = 0
        private set

    var playCalls: Int = 0
        private set

    override suspend fun list(): GatewayResult<RecordingsListResponse> {
        listCalls++
        return GatewayResult.Success(RecordingsListResponse(recordings = listed))
    }

    override suspend fun create(request: CreateRecordingRequest): GatewayResult<RecordingDto> {
        createCalls++
        return onCreate?.invoke(request) ?: createResult
    }

    override suspend fun delete(recordingId: String): GatewayResult<Unit> = deleteResult

    override suspend fun stop(recordingId: String): GatewayResult<RecordingDto> =
        onStop?.invoke(recordingId) ?: stopResult

    override suspend fun play(recordingId: String): GatewayResult<RecordingPlayResponse> {
        playCalls++
        return playResult
    }
}
