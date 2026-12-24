// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.api.RecordingsListResponse
import app.grainwave.livetv.guide.formatGuideInstantUtc
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The recordings ViewModel: sections, delete, schedule and play outcomes, and the Record action's
 * request. Every wait is an explicit state or event (`first { ... }`), never a drained scheduler, so the
 * test is deterministic without a sleep.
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
    fun `a successful schedule joins the scheduled section`() =
        runTest {
            val created = recording("new", STATUS_SCHEDULED, START_MS + HOUR_MS)
            val source = FakeRecordingsSource(createResult = GatewayResult.Success(created))
            val viewModel = viewModel(source)
            val log = recordEvents(viewModel)

            viewModel.schedule(CreateRecordingRequest(channelId = 7, programmeId = "p-1"))

            log.await { it is RecordingsEvent.Scheduled }
            val state = viewModel.state.first { it.scheduled.isNotEmpty() }
            assertEquals(listOf("new"), state.scheduled.map { it.id })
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
    fun `a future programme is recorded by id and an airing one from now to its end`() {
        val upcoming = programme("p-future", NOW_MS + MINUTE_MS, NOW_MS + HOUR_MS)
        val future = recordingRequestFor(channelId = 7, programme = upcoming, programmesOnChannel = emptyList(), nowMs = NOW_MS)
        assertEquals("p-future", future?.programmeId)
        assertNull("a future programme sends no explicit window", future?.start)

        val airing = programme("p-airing", NOW_MS - MINUTE_MS, NOW_MS + HOUR_MS)
        val remainder = recordingRequestFor(channelId = 7, programme = airing, programmesOnChannel = emptyList(), nowMs = NOW_MS)
        assertEquals("an airing programme records from now", formatGuideInstantUtc(NOW_MS), remainder?.start)
        assertEquals("…to the programme's end", airing.end, remainder?.end)
        assertNull("an airing programme sends no programme id", remainder?.programmeId)
    }

    @Test
    fun `a channel with nothing on air now has nothing to record`() {
        val ended = programme("p-ended", NOW_MS - 2 * HOUR_MS, NOW_MS - MINUTE_MS)
        assertNull(recordingRequestFor(channelId = 7, programme = ended, programmesOnChannel = emptyList(), nowMs = NOW_MS))

        val airing = programme("p-airing", NOW_MS - MINUTE_MS, NOW_MS + HOUR_MS)
        val channelOnly = recordingRequestFor(channelId = 7, programme = null, programmesOnChannel = listOf(airing), nowMs = NOW_MS)
        assertEquals("a channel-only Record titles the programme on air", "Show p-airing", channelOnly?.title)
        assertEquals("…and records from now", formatGuideInstantUtc(NOW_MS), channelOnly?.start)

        assertNull(recordingRequestFor(channelId = 7, programme = null, programmesOnChannel = listOf(ended), nowMs = NOW_MS))
    }

    private fun TestScope.viewModel(
        source: RecordingsSource,
        profileGate: LiveTvProfileGate = FakeLiveTvProfileGate(),
    ): RecordingsViewModel =
        RecordingsViewModel(source = source, scope = backgroundScope, profileGate = profileGate)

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

    private fun recording(id: String, status: String, startMs: Long): RecordingDto =
        RecordingDto(
            id = id,
            channelId = 7,
            channelName = "News",
            start = formatGuideInstantUtc(startMs),
            end = formatGuideInstantUtc(startMs + HOUR_MS),
            status = status,
            title = "Show $id",
            playable = status == STATUS_COMPLETED,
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
    private val listed: List<RecordingDto> = emptyList(),
    private val createResult: GatewayResult<RecordingDto> =
        GatewayResult.Problem(status = 503, code = GatewayProblemCodes.BACKEND_UNAVAILABLE),
    private val deleteResult: GatewayResult<Unit> = GatewayResult.Success(Unit),
    private val playResult: GatewayResult<RecordingPlayResponse> =
        GatewayResult.Problem(status = 404, code = GatewayProblemCodes.NOT_FOUND),
) : RecordingsSource {
    override suspend fun list(): GatewayResult<RecordingsListResponse> =
        GatewayResult.Success(RecordingsListResponse(recordings = listed))

    override suspend fun create(request: CreateRecordingRequest): GatewayResult<RecordingDto> = createResult

    override suspend fun delete(recordingId: String): GatewayResult<Unit> = deleteResult

    var playCalls: Int = 0
        private set

    override suspend fun play(recordingId: String): GatewayResult<RecordingPlayResponse> {
        playCalls++
        return playResult
    }
}
