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
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.hidden.FakeHiddenDao
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.player.effectiveRecordingDurationMs
import app.grainwave.livetv.player.recordingCapturedDurationMs
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import java.lang.reflect.Proxy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind
import org.siloserver.silo.network.IdentityTransitionTarget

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
            assertFalse("a successful list is not a failed list", state.listFailed)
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
            assertEquals("the busy row clears once the delete lands", emptySet<String>(), state.pendingIds)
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
            val state = viewModel.state.first { it.pendingIds.isEmpty() }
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
            viewModel.state.first { it.pendingIds == setOf("live") }

            gate.complete(GatewayResult.Success(stopped))

            val event = log.await { it is RecordingsEvent.Stopped } as RecordingsEvent.Stopped
            assertEquals(stopped, event.recording)
            val state = viewModel.state.first { it.pendingIds.isEmpty() && it.inProgress.isEmpty() }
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
            assertEquals(emptySet<String>(), refreshed.pendingIds)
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
            val state = viewModel.state.first { it.pendingIds.isEmpty() }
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
                    stateWithBoth.copy(pendingIds = setOf("rec-a")),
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

    // --- One account's recordings never reach the next ---

    @Test
    fun `a change of account, server or loaned profile clears the list before it takes effect`() =
        runTest {
            val changes = IdentityTransitionKind.entries - IdentityTransitionKind.PROFILE_SWITCH
            for (kind in changes) {
                val identity = DefaultIdentityTransitionBarrier()
                val viewModel = viewModel(FakeRecordingsSource(listed = listOf(RUNNING, DONE)), identity = identity)
                viewModel.refresh()
                runCurrent()
                assertEquals(listOf("live"), viewModel.state.value.inProgress.map { it.id })

                identity.changing(kind) {
                    val during = viewModel.state.value
                    assertTrue("$kind leaves no rows", during.isEmpty)
                    assertEquals("$kind leaves no guide badges", emptySet<String>(), scheduledRecordingKeysOf(during))
                    assertEquals(
                        "$kind leaves no button state",
                        RecordButtonState.Idle,
                        recordButtonStateFor(during, channelId = 7, programmeOnNow = null, nowMs = NOW_MS),
                    )
                }
            }
        }

    @Test
    fun `removing another server keeps the list`() =
        runTest {
            val identity = DefaultIdentityTransitionBarrier()
            val viewModel = viewModel(FakeRecordingsSource(listed = listOf(DONE)), identity = identity)
            viewModel.refresh()
            runCurrent()

            identity.changing(
                kind = IdentityTransitionKind.SERVER_REMOVE,
                target = { IdentityTransitionTarget(serverId = "other", affectsCurrentIdentity = false) },
            ) {}
            runCurrent()

            assertEquals(listOf("done"), viewModel.state.value.completed.map { it.id })
        }

    @Test
    fun `answers of the old session that arrive after a switch change nothing`() =
        runTest {
            // NonCancellable stands for an answer that is already past the point where a cancel stops it.
            val release = CompletableDeferred<Unit>()
            suspend fun <T> late(answer: T): T = withContext(NonCancellable) {
                release.await()
                answer
            }
            val source = FakeRecordingsSource(listed = listOf(RUNNING, DONE, OTHER))
            val identity = DefaultIdentityTransitionBarrier()
            val viewModel = viewModel(source, identity = identity)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            runCurrent()

            source.onList = { late(GatewayResult.Success(RecordingsListResponse(listOf(RUNNING, DONE, OTHER)))) }
            source.onCreate = { late(GatewayResult.Success(recording("created", STATUS_SCHEDULED, START_MS))) }
            source.onStop = { late(GatewayResult.Success(RUNNING.copy(status = STATUS_STOPPED))) }
            source.onDelete = { late(GatewayResult.Success(Unit)) }
            source.onPlay = { late(GatewayResult.Success(PLAYBACK)) }
            viewModel.refresh()
            viewModel.schedule(CreateRecordingRequest(channelId = 7))
            viewModel.stop("live")
            viewModel.delete("done")
            viewModel.play("other")
            runCurrent()
            assertEquals(setOf("live", "done", "other"), viewModel.state.value.pendingIds)
            assertEquals(setOf(7), viewModel.state.value.pendingCreateChannelIds)

            identity.changing(IdentityTransitionKind.ACCOUNT_REPLACE) {}
            assertEquals("the next account starts with nothing busy", RecordingsUiState(), viewModel.state.value)

            // The next account has a recording under an id the old one was deleting.
            source.onList = null
            source.listed = listOf(DONE)
            viewModel.refresh()
            runCurrent()
            val next = viewModel.state.value
            assertEquals(listOf("done"), next.completed.map { it.id })

            release.complete(Unit)
            runCurrent()
            assertEquals(next, viewModel.state.value)
            assertEquals(emptyList<RecordingsEvent>(), log.events.value)
        }

    @Test
    fun `a call still waiting for the profile is not sent for the next account`() =
        runTest {
            val answer = CompletableDeferred<LiveTvProfileAccess>()
            val gate = object : LiveTvProfileGate {
                override val access = MutableStateFlow(LiveTvProfileAccess.Allowed)
                override suspend fun check() = withContext(NonCancellable) { answer.await() }
                override suspend fun awaitDenied() = awaitCancellation()
            }
            val source = FakeRecordingsSource()
            val identity = DefaultIdentityTransitionBarrier()
            val viewModel = viewModel(source, profileGate = gate, identity = identity)
            val log = recordEvents(viewModel)

            viewModel.schedule(CreateRecordingRequest(channelId = 7))
            viewModel.delete("done")
            runCurrent()
            identity.changing(IdentityTransitionKind.SERVER_SWITCH) {}
            answer.complete(LiveTvProfileAccess.Allowed)
            runCurrent()

            assertEquals(0, source.createCalls)
            assertEquals(0, source.deleteCalls)
            assertEquals(emptyList<RecordingsEvent>(), log.events.value)
        }

    @Test
    fun `the list is read again when a loaned profile starts and when it is handed back`() =
        runTest {
            val source = FakeRecordingsSource(listed = listOf(DONE))
            val identity = DefaultIdentityTransitionBarrier()
            val viewModel = viewModel(source, identity = identity)
            identity.changing(IdentityTransitionKind.TEMPORARY_SCOPE_BEGIN) {}
            runCurrent()
            assertEquals("a list nobody asked for is not read", 0, source.listCalls)

            viewModel.refresh()
            runCurrent()
            identity.changing(IdentityTransitionKind.TEMPORARY_SCOPE_END) { source.listed = listOf(OTHER) }
            runCurrent()

            assertEquals(listOf("other"), viewModel.state.value.completed.map { it.id })
            assertEquals(2, source.listCalls)
        }

    @Test
    fun `a profile switch within the account hides the list until the new profile is allowed`() =
        runTest {
            val source = FakeRecordingsSource(listed = listOf(DONE))
            val gate = FakeLiveTvProfileGate()
            val identity = DefaultIdentityTransitionBarrier()
            val viewModel = viewModel(source, profileGate = gate, identity = identity)
            viewModel.refresh()
            runCurrent()

            gate.access.value = LiveTvProfileAccess.Unknown
            runCurrent()
            assertTrue("hidden while the answer is missing", viewModel.state.value.isEmpty)
            gate.access.value = LiveTvProfileAccess.Allowed
            runCurrent()
            assertEquals(listOf("done"), viewModel.state.value.completed.map { it.id })

            // Allowed again before any collector of the gate got to run.
            gate.access.value = LiveTvProfileAccess.Unknown
            identity.changing(IdentityTransitionKind.PROFILE_SWITCH) {
                assertTrue("hidden before the next profile is in effect", viewModel.state.value.isEmpty)
            }
            gate.access.value = LiveTvProfileAccess.Allowed
            runCurrent()
            assertEquals("the owner did not change", listOf("done"), viewModel.state.value.completed.map { it.id })
            assertEquals(1, source.listCalls)

            gate.access.value = LiveTvProfileAccess.Blocked
            runCurrent()
            assertTrue(viewModel.state.value.isEmpty)
            gate.access.value = LiveTvProfileAccess.Allowed
            runCurrent()
            assertTrue("a blocked profile makes it forget the list", viewModel.state.value.isEmpty)
        }

    @Test
    fun `losing live tv clears the list, a lost connection or a new lookup does not`() =
        runTest {
            for (gone in listOf(LiveTvAvailability.NotEnabled, LiveTvAvailability.NoGateway)) {
                val source = FakeRecordingsSource(listed = listOf(DONE))
                val holder = LiveTvAvailabilityHolder()
                holder.update(ENABLED)
                val viewModel = viewModel(source, availabilityHolder = holder)
                viewModel.refresh()
                runCurrent()

                source.onList = { GatewayResult.NetworkError(IllegalStateException("offline")) }
                viewModel.refresh()
                runCurrent()
                assertFalse("a failed refresh over a loaded list does not show the error view", viewModel.state.value.listFailed)
                assertEquals(listOf("done"), viewModel.state.value.completed.map { it.id })
                holder.update(LiveTvAvailability.Unknown)
                runCurrent()
                holder.update(ENABLED)
                runCurrent()
                assertEquals(listOf("done"), viewModel.state.value.completed.map { it.id })

                holder.update(gone)
                runCurrent()
                assertEquals("$gone", RecordingsUiState(), viewModel.state.value)
            }
        }

    @Test
    fun `nothing reaches the gateway for a profile that is not allowed`() =
        runTest {
            for (access in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
                val source = FakeRecordingsSource(listed = listOf(DONE))
                val viewModel = viewModel(source, FakeLiveTvProfileGate(access))
                val log = recordEvents(viewModel)
                runCurrent()

                viewModel.refresh()
                viewModel.schedule(CreateRecordingRequest(channelId = 7))
                viewModel.stop("a")
                viewModel.delete("b")
                viewModel.play("c")
                runCurrent()

                assertEquals("$access", 0, source.allCalls)
                assertEquals(RecordingsUiState(), viewModel.state.value)
                assertEquals(ALL_FAILED, log.events.value.toSet())
            }
        }

    // --- Nothing stays busy ---

    @Test
    fun `an unexpected exception ends each call as failed and clears its busy mark`() =
        runTest {
            val source = FakeRecordingsSource(listed = listOf(DONE)).apply { failAll { IllegalStateException("bug") } }
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)

            viewModel.refresh()
            viewModel.schedule(CreateRecordingRequest(channelId = 7))
            viewModel.stop("a")
            viewModel.delete("b")
            viewModel.play("c")
            assertEquals(setOf("a", "b", "c"), viewModel.state.value.pendingIds)
            runCurrent()

            assertEquals(RecordingsUiState(listFailed = true), viewModel.state.value)
            assertEquals(ALL_FAILED, log.events.value.toSet())
        }

    @Test
    fun `a call cancelled from within clears its busy mark and reports nothing`() =
        runTest {
            val source = FakeRecordingsSource().apply { failAll { CancellationException("cancelled") } }
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)

            viewModel.refresh()
            viewModel.schedule(CreateRecordingRequest(channelId = 7))
            viewModel.stop("a")
            viewModel.delete("b")
            viewModel.play("c")
            runCurrent()

            assertEquals(5, source.allCalls)
            assertEquals(RecordingsUiState(), viewModel.state.value)
            assertEquals(emptyList<RecordingsEvent>(), log.events.value)
        }

    @Test
    fun `cancelling the scope clears the busy marks of running and of not yet started calls`() =
        runTest {
            for (started in listOf(true, false)) {
                val source = FakeRecordingsSource().apply {
                    onList = { awaitCancellation() }
                    onCreate = { awaitCancellation() }
                    onStop = { awaitCancellation() }
                    onDelete = { awaitCancellation() }
                    onPlay = { awaitCancellation() }
                }
                val scope = CoroutineScope(backgroundScope.coroutineContext + Job())
                val viewModel = viewModel(source, scope = scope)
                val log = recordEvents(viewModel)

                viewModel.refresh()
                viewModel.schedule(CreateRecordingRequest(channelId = 7))
                viewModel.stop("a")
                viewModel.delete("b")
                viewModel.play("c")
                if (started) runCurrent()
                assertEquals(if (started) 5 else 0, source.allCalls)
                assertTrue(viewModel.state.value.loading)
                assertEquals(setOf("a", "b", "c"), viewModel.state.value.pendingIds)
                assertEquals(setOf(7), viewModel.state.value.pendingCreateChannelIds)

                scope.cancel()
                runCurrent()
                assertEquals(RecordingsUiState(), viewModel.state.value)
                assertEquals(emptyList<RecordingsEvent>(), log.events.value)
            }
        }

    // --- One operation per recording ---

    @Test
    fun `a recording runs one stop, delete or play at a time, the others are dropped`() =
        runTest {
            val stopAnswer = CompletableDeferred<GatewayResult<RecordingDto>>()
            val source = FakeRecordingsSource(listed = listOf(RUNNING), onStop = { stopAnswer.await() })
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            runCurrent()

            viewModel.stop("live")
            viewModel.delete("live")
            viewModel.play("live")
            viewModel.stop("live")
            runCurrent()
            assertEquals("only the first is sent", listOf(1, 0, 0), listOf(source.stopCalls, source.deleteCalls, source.playCalls))

            stopAnswer.complete(GatewayResult.Success(RUNNING.copy(status = STATUS_STOPPED)))
            runCurrent()
            assertEquals(1, log.events.value.size)
            assertEquals(listOf("live"), viewModel.state.value.completed.map { it.id })

            viewModel.delete("live")
            runCurrent()
            assertEquals("the next one goes through again", 1, source.deleteCalls)
            assertTrue(viewModel.state.value.isEmpty)
        }

    @Test
    fun `two recordings can be busy at once and finish on their own`() =
        runTest {
            val stopAnswer = CompletableDeferred<GatewayResult<RecordingDto>>()
            val deleteAnswer = CompletableDeferred<GatewayResult<Unit>>()
            val source = FakeRecordingsSource(
                listed = listOf(RUNNING, DONE),
                onStop = { stopAnswer.await() },
                onDelete = { deleteAnswer.await() },
            )
            val viewModel = viewModel(source)
            viewModel.refresh()
            runCurrent()

            viewModel.delete("done")
            viewModel.stop("live")
            runCurrent()
            assertEquals(setOf("done", "live"), viewModel.state.value.pendingIds)
            assertEquals(
                "the second busy recording counts too",
                RecordButtonState.Busy,
                recordButtonStateFor(viewModel.state.value, channelId = 7, programmeOnNow = null, nowMs = NOW_MS),
            )

            deleteAnswer.complete(GatewayResult.Success(Unit))
            runCurrent()
            assertEquals(setOf("live"), viewModel.state.value.pendingIds)
            stopAnswer.complete(GatewayResult.Problem(status = 503, code = GatewayProblemCodes.BACKEND_UNAVAILABLE))
            runCurrent()
            assertEquals(emptySet<String>(), viewModel.state.value.pendingIds)
        }

    // --- Hidden channels ---

    @Test
    fun `recordings on hidden channels and in hidden groups stay out as the hidden set changes`() =
        runTest {
            val hidden = HiddenChannels(dao = FakeHiddenDao(), scope = backgroundScope)
            hidden.hideGroup(SourceId.GATEWAY.value, "20")
            val source = FakeRecordingsSource(
                listed = listOf(
                    recording("a", STATUS_COMPLETED, START_MS, channelId = 1),
                    recording("b", STATUS_COMPLETED, START_MS - HOUR_MS, channelId = 2),
                    recording("c", STATUS_COMPLETED, START_MS - 2 * HOUR_MS, channelId = 3),
                ),
                createResult = GatewayResult.Success(recording("new", STATUS_SCHEDULED, START_MS, channelId = 4)),
            )
            val viewModel = RecordingsViewModel(
                source = source,
                scope = backgroundScope,
                profileGate = FakeLiveTvProfileGate(),
                identityTransitions = DefaultIdentityTransitionBarrier(),
                hiddenChannels = hidden,
                dao = groupDao(mapOf("1" to 10, "2" to 20, "3" to 30, "4" to 20)),
                gatewayScopeProvider = { "scope" },
            )
            val log = recordEvents(viewModel)

            viewModel.refresh()
            val listed = viewModel.state.first { !it.loading && !it.isEmpty }
            assertEquals(listOf("a", "c"), listed.completed.map { it.id })

            viewModel.schedule(CreateRecordingRequest(channelId = 4))
            log.await { it is RecordingsEvent.Scheduled }
            assertEquals("a new one in a hidden group is not shown", emptyList<RecordingDto>(), viewModel.state.value.scheduled)

            hidden.hideChannel(SourceId.GATEWAY.value, "1")
            hidden.hideGroup(SourceId.GATEWAY.value, "30")
            viewModel.state.first { it.isEmpty }
            hidden.unhideGroup(SourceId.GATEWAY.value, "20")
            val shown = viewModel.state.first { it.completed.isNotEmpty() }
            assertEquals(listOf("b"), shown.completed.map { it.id })
            assertEquals(listOf("new"), shown.scheduled.map { it.id })
        }

    // --- Clocks that disagree ---

    private fun buttonAt(state: RecordingsUiState, nowMs: Long, programmeOnNow: GuideProgrammeDto? = null) =
        recordButtonStateFor(state, channelId = 7, programmeOnNow = programmeOnNow, nowMs = nowMs)

    @Test
    fun `a recording the server calls running is running whatever this device's clock says about its start`() {
        val state = RecordingsUiState(inProgress = listOf(RUNNING))
        val before = programme("before", START_MS - HOUR_MS, START_MS)

        assertEquals(RecordButtonState.Recording(RUNNING), buttonAt(state, START_MS - 5_000L))
        assertEquals(RecordButtonState.Recording(RUNNING), buttonAt(state, START_MS - 5_000L, before))
        assertEquals(RecordButtonState.Recording(RUNNING), buttonAt(state, START_MS + MINUTE_MS))
        val endMs = START_MS + HOUR_MS
        assertEquals(RecordButtonState.Recording(RUNNING), buttonAt(state, endMs + RECORDING_CLOCK_SLACK_MS - 1))
        assertEquals("over is over", RecordButtonState.Idle, buttonAt(state, endMs + RECORDING_CLOCK_SLACK_MS))
        assertEquals(
            RecordButtonState.Busy,
            buttonAt(state.copy(pendingIds = setOf("live")), START_MS - 5_000L),
        )
    }

    @Test
    fun `a recording that has just taken over wins from the one that ended within the slack`() {
        val ended = recording("ended", STATUS_IN_PROGRESS, START_MS - HOUR_MS)
        val state = RecordingsUiState(inProgress = listOf(ended, RUNNING))
        assertEquals(RecordButtonState.Recording(RUNNING), buttonAt(state, START_MS + 5_000L))
    }

    @Test
    fun `a scheduled recording that starts now counts without a programme, a later one does not`() {
        val manual = recording("manual", STATUS_SCHEDULED, START_MS)
        val state = RecordingsUiState(scheduled = listOf(manual))

        assertEquals(RecordButtonState.Scheduled(manual), buttonAt(state, START_MS - RECORDING_CLOCK_SLACK_MS))
        assertEquals(RecordButtonState.Scheduled(manual), buttonAt(state, START_MS + 5_000L))
        val other = programme("other", START_MS - 10 * MINUTE_MS, START_MS + 10 * MINUTE_MS)
        assertEquals(RecordButtonState.Scheduled(manual), buttonAt(state, START_MS + 5_000L, other))
        assertEquals(RecordButtonState.Busy, buttonAt(state.copy(pendingIds = setOf("manual")), START_MS))

        assertEquals(RecordButtonState.Idle, buttonAt(state, START_MS - RECORDING_CLOCK_SLACK_MS - 1))
        val before = programme("before", START_MS - HOUR_MS, START_MS)
        assertEquals("the next programme", RecordButtonState.Idle, buttonAt(state, START_MS - 10 * MINUTE_MS, before))
        assertEquals("never ran", RecordButtonState.Idle, buttonAt(state, START_MS + HOUR_MS))
        assertEquals(
            RecordButtonState.Idle,
            recordButtonStateFor(state, channelId = 8, programmeOnNow = null, nowMs = START_MS),
        )
    }

    @Test
    fun `without the fallback a programme that ended records nothing`() {
        val shown = programme("shown", NOW_MS - HOUR_MS, NOW_MS)
        val next = programme("next", NOW_MS, NOW_MS + HOUR_MS)
        fun request(programme: GuideProgrammeDto?, nowMs: Long, fallback: Boolean) = recordingRequestFor(
            channelId = 7,
            programme = programme,
            programmesOnChannel = listOf(shown, next),
            nowMs = nowMs,
            paddingSupported = true,
            fallbackToOnNow = fallback,
        )?.programmeId

        assertEquals("shown", request(shown, NOW_MS - 1, fallback = false))
        assertNull(request(shown, NOW_MS, fallback = false))
        assertEquals("next", request(shown, NOW_MS, fallback = true))
        assertEquals("a channel alone still records what is on", "next", request(null, NOW_MS, fallback = false))
    }

    // --- Overlapping reads, mutations and profile switches ---

    @Test
    fun `first load overlapping schedule keeps the new recording and runs one fresh read`() =
        runTest {
            val firstReadGate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val secondReadGate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val created = recording("new", STATUS_SCHEDULED, START_MS + HOUR_MS)
            val source = FakeRecordingsSource(createResult = GatewayResult.Success(created))
            source.onList = {
                when (source.listCalls) {
                    1 -> firstReadGate.await()
                    2 -> secondReadGate.await()
                    else -> throw AssertionError("unexpected extra read #${source.listCalls}")
                }
            }
            val viewModel = viewModel(source)

            // First load begins before the create runs.
            viewModel.refresh()
            runCurrent()
            assertTrue(viewModel.state.value.loading)

            viewModel.schedule(CreateRecordingRequest(channelId = 7, programmeId = "p-new"))
            runCurrent()
            assertEquals(listOf("new"), viewModel.state.value.scheduled.map { it.id })

            // Stale first read finishes without the new recording: must be discarded and followed by a fresh read.
            firstReadGate.complete(GatewayResult.Success(RecordingsListResponse(listOf(DONE))))
            runCurrent()
            assertEquals("stale read did not drop the newly scheduled recording", listOf("new"), viewModel.state.value.scheduled.map { it.id })
            assertTrue("follow-up read is still running", viewModel.state.value.loading)
            assertEquals(2, source.listCalls)

            // Fresh read brings both existing and newly created recordings and clears loading.
            secondReadGate.complete(GatewayResult.Success(RecordingsListResponse(listOf(DONE, created))))
            runCurrent()
            assertFalse(viewModel.state.value.loading)
            assertEquals(listOf("new"), viewModel.state.value.scheduled.map { it.id })
            assertEquals(listOf("done"), viewModel.state.value.completed.map { it.id })
            assertEquals(2, source.listCalls)
        }

    @Test
    fun `read overlapping stop or delete neither reverts state nor piles up follow-up reads`() =
        runTest {
            val stopped = RUNNING.copy(status = STATUS_STOPPED, playable = true)
            val read1Gate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val read2Gate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val followUpAfterStopGate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val deleteReadGate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val followUpAfterDeleteGate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val source = FakeRecordingsSource(
                listed = listOf(RUNNING, DONE),
                stopResult = GatewayResult.Success(stopped),
                deleteResult = GatewayResult.Success(Unit),
            )
            val viewModel = viewModel(source)
            viewModel.refresh()
            runCurrent()

            // Two reads overlap a stop; only one follow-up read may be launched after both stale reads finish.
            source.onList = {
                when (source.listCalls) {
                    2 -> read1Gate.await()
                    3 -> read2Gate.await()
                    4 -> followUpAfterStopGate.await()
                    5 -> deleteReadGate.await()
                    6 -> followUpAfterDeleteGate.await()
                    else -> throw AssertionError("unexpected read #${source.listCalls}")
                }
            }
            viewModel.refresh()
            viewModel.refresh()
            runCurrent()
            viewModel.stop("live")
            runCurrent()
            assertEquals(emptyList<String>(), viewModel.state.value.inProgress.map { it.id })
            assertEquals(setOf("live", "done"), viewModel.state.value.completed.map { it.id }.toSet())

            read1Gate.complete(GatewayResult.Success(RecordingsListResponse(listOf(RUNNING, DONE))))
            runCurrent()
            read2Gate.complete(GatewayResult.Success(RecordingsListResponse(listOf(RUNNING, DONE))))
            runCurrent()
            assertEquals("stale reads did not revert stopped recording to running", emptyList<String>(), viewModel.state.value.inProgress.map { it.id })
            assertEquals("coalesced to a single follow-up read", 4, source.listCalls)
            assertTrue(viewModel.state.value.loading)

            followUpAfterStopGate.complete(GatewayResult.Success(RecordingsListResponse(listOf(stopped, DONE))))
            runCurrent()
            assertFalse(viewModel.state.value.loading)

            // Read overlapping delete: stale read must not bring back deleted row.
            viewModel.refresh()
            runCurrent()
            viewModel.delete("done")
            runCurrent()
            assertEquals(listOf("live"), viewModel.state.value.completed.map { it.id })

            deleteReadGate.complete(GatewayResult.Success(RecordingsListResponse(listOf(stopped, DONE))))
            runCurrent()
            assertEquals("stale read did not restore deleted row", listOf("live"), viewModel.state.value.completed.map { it.id })
            assertEquals(6, source.listCalls)

            followUpAfterDeleteGate.complete(GatewayResult.Success(RecordingsListResponse(listOf(stopped))))
            runCurrent()
            assertFalse(viewModel.state.value.loading)
            assertEquals(listOf("live"), viewModel.state.value.completed.map { it.id })
        }

    @Test
    fun `two reads finishing out of order apply only the newest and ignore older failures`() =
        runTest {
            val read1Gate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val read2Gate = CompletableDeferred<GatewayResult<RecordingsListResponse>>()
            val source = FakeRecordingsSource()
            source.onList = {
                when (source.listCalls) {
                    1 -> read1Gate.await()
                    2 -> read2Gate.await()
                    else -> throw AssertionError("unexpected read #${source.listCalls}")
                }
            }
            val viewModel = viewModel(source)

            viewModel.refresh()
            viewModel.refresh()
            runCurrent()

            // Newer read finishes first with the fresh list.
            read2Gate.complete(GatewayResult.Success(RecordingsListResponse(listOf(OTHER))))
            runCurrent()
            assertEquals(listOf("other"), viewModel.state.value.completed.map { it.id })
            assertFalse(viewModel.state.value.listFailed)

            // Older read finishes later with a failure (or older list): must not overwrite or set listFailed.
            read1Gate.complete(GatewayResult.NetworkError(IllegalStateException("late failure")))
            runCurrent()
            assertFalse(viewModel.state.value.loading)
            assertFalse(viewModel.state.value.listFailed)
            assertEquals(listOf("other"), viewModel.state.value.completed.map { it.id })
        }

    @Test
    fun `a failed refresh does not replace an already loaded list with the error view`() =
        runTest {
            val source = FakeRecordingsSource(listed = listOf(DONE))
            val viewModel = viewModel(source)
            viewModel.refresh()
            runCurrent()
            assertEquals(listOf("done"), viewModel.state.value.completed.map { it.id })
            assertFalse(viewModel.state.value.listFailed)

            source.onList = { GatewayResult.Problem(status = 503, code = GatewayProblemCodes.BACKEND_UNAVAILABLE) }
            viewModel.refresh()
            runCurrent()
            assertFalse(viewModel.state.value.loading)
            assertFalse("loaded list is kept without error view", viewModel.state.value.listFailed)
            assertEquals(listOf("done"), viewModel.state.value.completed.map { it.id })

            // An already-loaded empty list is also not replaced with listFailed on a failed refresh.
            source.onList = null
            source.listed = emptyList()
            viewModel.refresh()
            runCurrent()
            assertTrue(viewModel.state.value.isEmpty)
            assertFalse(viewModel.state.value.listFailed)

            source.onList = { GatewayResult.NetworkError(IllegalStateException("offline")) }
            viewModel.refresh()
            runCurrent()
            assertFalse(viewModel.state.value.listFailed)
        }

    @Test
    fun `in-flight actions emit no event after a profile switch and still clear busy marks`() =
        runTest {
            val createGate = CompletableDeferred<GatewayResult<RecordingDto>>()
            val stopGate = CompletableDeferred<GatewayResult<RecordingDto>>()
            val deleteGate = CompletableDeferred<GatewayResult<Unit>>()
            val playGate = CompletableDeferred<GatewayResult<RecordingPlayResponse>>()
            val source = FakeRecordingsSource(
                listed = listOf(RUNNING, DONE, OTHER),
                onCreate = { createGate.await() },
                onStop = { stopGate.await() },
                onDelete = { deleteGate.await() },
                onPlay = { playGate.await() },
            )
            val identity = DefaultIdentityTransitionBarrier()
            val viewModel = viewModel(source, identity = identity)
            val log = recordEvents(viewModel)
            viewModel.refresh()
            runCurrent()

            val initialGen = viewModel.identityGeneration.value
            viewModel.schedule(CreateRecordingRequest(channelId = 7))
            viewModel.stop("live")
            viewModel.delete("done")
            viewModel.play("other")
            runCurrent()
            assertEquals(setOf("live", "done", "other"), viewModel.state.value.pendingIds)
            assertEquals(setOf(7), viewModel.state.value.pendingCreateChannelIds)

            identity.changing(IdentityTransitionKind.PROFILE_SWITCH) {}
            assertTrue("profile switch bumps identity generation", viewModel.identityGeneration.value > initialGen)

            createGate.complete(GatewayResult.Success(recording("created", STATUS_SCHEDULED, START_MS + HOUR_MS)))
            stopGate.complete(GatewayResult.Success(RUNNING.copy(status = STATUS_STOPPED)))
            deleteGate.complete(GatewayResult.Success(Unit))
            playGate.complete(GatewayResult.Success(PLAYBACK))
            runCurrent()

            assertEquals("no event leaks to the next profile", emptyList<RecordingsEvent>(), log.events.value)
            assertEquals(emptySet<String>(), viewModel.state.value.pendingIds)
            assertEquals(emptySet<Int>(), viewModel.state.value.pendingCreateChannelIds)
        }

    private fun TestScope.viewModel(
        source: RecordingsSource,
        profileGate: LiveTvProfileGate = FakeLiveTvProfileGate(),
        availabilityHolder: LiveTvAvailabilityHolder? = null,
        identity: IdentityTransitionBarrier = DefaultIdentityTransitionBarrier(),
        scope: CoroutineScope = backgroundScope,
    ): RecordingsViewModel =
        RecordingsViewModel(
            source = source,
            scope = scope,
            profileGate = profileGate,
            identityTransitions = identity,
            availabilityHolder = availabilityHolder,
        )

    /** A [LiveCacheDao] that knows only the group of each channel. */
    private fun groupDao(groups: Map<String, Int>): LiveCacheDao =
        Proxy.newProxyInstance(LiveCacheDao::class.java.classLoader, arrayOf(LiveCacheDao::class.java)) { _, method, args ->
            check(method.name == "getChannelsByIds") { "unexpected ${method.name}" }
            @Suppress("UNCHECKED_CAST")
            val channelIds = args[1] as List<String>
            channelIds.mapNotNull { id ->
                groups[id]?.let { group ->
                    LiveChannelEntity(scope = "scope", channelId = id, sortIndex = 0, number = null, name = id, groupId = group)
                }
            }
        } as LiveCacheDao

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

        val RUNNING: RecordingDto = recording("live", STATUS_IN_PROGRESS, START_MS)
        val DONE: RecordingDto = recording("done", STATUS_COMPLETED, START_MS - 2 * HOUR_MS)
        val OTHER: RecordingDto = recording("other", STATUS_COMPLETED, START_MS - 3 * HOUR_MS)
        val PLAYBACK = RecordingPlayResponse(
            url = "https://silo.example/livetv/rec/tok",
            token = "tok",
            kind = RecordingPlaybackKind.FILE,
            expiresAt = formatGuideInstantUtc(START_MS + HOUR_MS),
        )
        val ENABLED = LiveTvAvailability.Enabled(
            gatewayBaseUrl = "https://gw.example",
            info = GatewayInfoDto(version = "1.0"),
            me = MeDto(enabled = true, backendId = "b1", streamLimit = 2),
        )

        /** What a create, a stop of `a`, a delete of `b` and a play of `c` report when all of them fail. */
        val ALL_FAILED: Set<RecordingsEvent> = setOf(
            RecordingsEvent.ScheduleFailed(RecordingFailure.Unavailable),
            RecordingsEvent.StopFailed("a"),
            RecordingsEvent.DeleteFailed("b"),
            RecordingsEvent.PlayFailed("c"),
        )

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
    var onList: (suspend () -> GatewayResult<RecordingsListResponse>)? = null,
    var onCreate: (suspend (CreateRecordingRequest) -> GatewayResult<RecordingDto>)? = null,
    var onDelete: (suspend (String) -> GatewayResult<Unit>)? = null,
    var onStop: (suspend (String) -> GatewayResult<RecordingDto>)? = null,
    var onPlay: (suspend (String) -> GatewayResult<RecordingPlayResponse>)? = null,
) : RecordingsSource {
    var listCalls: Int = 0
        private set

    var createCalls: Int = 0
        private set

    var deleteCalls: Int = 0
        private set

    var stopCalls: Int = 0
        private set

    var playCalls: Int = 0
        private set

    val allCalls: Int
        get() = listCalls + createCalls + deleteCalls + stopCalls + playCalls

    /** Makes every call throw what [failure] creates. */
    fun failAll(failure: () -> Throwable) {
        onList = { throw failure() }
        onCreate = { throw failure() }
        onDelete = { throw failure() }
        onStop = { throw failure() }
        onPlay = { throw failure() }
    }

    override suspend fun list(): GatewayResult<RecordingsListResponse> {
        listCalls++
        return onList?.invoke() ?: GatewayResult.Success(RecordingsListResponse(recordings = listed))
    }

    override suspend fun create(request: CreateRecordingRequest): GatewayResult<RecordingDto> {
        createCalls++
        return onCreate?.invoke(request) ?: createResult
    }

    override suspend fun delete(recordingId: String): GatewayResult<Unit> {
        deleteCalls++
        return onDelete?.invoke(recordingId) ?: deleteResult
    }

    override suspend fun stop(recordingId: String): GatewayResult<RecordingDto> {
        stopCalls++
        return onStop?.invoke(recordingId) ?: stopResult
    }

    override suspend fun play(recordingId: String): GatewayResult<RecordingPlayResponse> {
        playCalls++
        return onPlay?.invoke(recordingId) ?: playResult
    }
}
