// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.TimestampAdjuster
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayInfoDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.LiveTvJson
import app.grainwave.livetv.api.MeDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Timeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTimeshiftTest {
    private val engine = FakeTimeshiftEngine()
    private val streamSource = FakeTimeshiftStreamSource()
    private val gateway = FakeTimeshiftGateway()
    private val clock = FakeTimeshiftClock()
    private val waits = FakeTimeshiftDelay()
    private val profileGate = FakeLiveTvProfileGate()

    @Before
    fun setUp() {
        LivePerf.markMatcher = { _, _ -> true }
    }

    @After
    fun tearDown() {
        LivePerf.resetForTest()
    }

    // ---------- Unavailable cases ----------

    @Test
    fun `timeshift is unavailable when gateway is null, feature missing, channel local, recording, or not playing`() =
        withController(gateway = null) { noGwController ->
            noGwController.tune(CHANNEL)
            engine.playing()
            assertEquals(LiveTimeshift.Unavailable, noGwController.timeshift.value)
        }

    @Test
    fun `timeshift unavailable cases with gateway present`() =
        withController { controller ->
            // Idle
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)

            // Tuning (not Playing yet)
            controller.tune(CHANNEL)
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)

            // Feature missing
            gateway.isAvailable = false
            engine.playing()
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)

            // Feature enabled -> Live on next playing transition
            gateway.isAvailable = true
            controller.tune(CHANNEL)
            engine.playing()
            assertEquals(LiveTimeshift.Live, controller.timeshift.value)

            // Retrying / Error -> Unavailable
            engine.error(LiveFailure(LiveFailureKind.IO))
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)

            // Local channel (id < 0) -> Unavailable
            controller.tune(LiveChannel(-42))
            engine.playing()
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)

            // Recording mode -> Unavailable
            controller.playRecording("Game", "https://gateway.test/rec/1", hls = true)
            engine.playing()
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)
        }

    // ---------- Happy path & call ordering ----------

    @Test
    fun `pause then resume follows issue-HLS, playlist, pause, swap order and keeps LiveState Playing`() =
        withController { controller ->
            val order = mutableListOf<String>()
            engine.onCall = { order += it }
            gateway.onCall = { order += it }

            controller.tune(CHANNEL)
            engine.playing()
            assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
            assertEquals(LiveTimeshift.Live, controller.timeshift.value)

            // Live .ts is at broadcast PTS = 100s (9_000_000 ticks); HLS first segment starts at 90s (8_100_000 ticks),
            // playlist duration is 14s (so offset 10s <= 14s - 1s is covered immediately).
            clock.now = 5_000L
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            gateway.firstSegmentPts90k = 8_100_000L
            order.clear()

            controller.pauseLive()

            assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
            assertEquals(LiveTimeshift.Switching(resumeRequested = false), controller.timeshift.value)
            assertEquals("tok-1", gateway.lastReplacesToken)
            assertEquals(StreamVariants.SOURCE, gateway.lastIssuedVariant)
            assertEquals(
                listOf("pause", "issueHls", "fetchPlaylist", "pauseSession", "probePts", "swapToTimeshiftHls"),
                order,
            )
            // Must never stop() or clearMediaItems() before swapping onto the same ExoPlayer.
            assertFalse(order.contains("stop"))
            assertFalse(order.contains("clearMediaItems"))
            assertEquals(10_000L, engine.lastSwapStartPositionMs)
            assertEquals(false, engine.lastSwapPlayWhenReady)

            // First HLS load is off by 400 ms (> 250 ms threshold), so refinement seeks.
            clock.now = 6_000L
            engine.snapshot =
                LivePlaybackSnapshot(
                    windowPositionMs = 10_400L,
                    windowDurationMs = 14_000L,
                    windowStartInPeriodMs = 50_000L,
                    rawPts90k = 9_000_000L + 400L * 90L,
                )
            engine.ready()

            assertEquals(listOf(10_000L), engine.seeks)
            assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
            assertEquals(LiveTimeshift.Paused(behindMs = 1_000L, limitMs = LIMIT_MS), controller.timeshift.value)

            // Resume: POST resume (fire-and-forget), play, state -> BehindLive.
            order.clear()
            controller.resumeLive()

            assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
            assertEquals(LiveTimeshift.BehindLive(behindMs = 1_000L, limitMs = LIMIT_MS), controller.timeshift.value)
            assertTrue(order.contains("resumeSession"))
            assertTrue(order.contains("play"))

            // Pausing again from BehindLive only pauses and POSTs pause; no new HLS session.
            order.clear()
            controller.pauseLive()

            assertEquals(LiveTimeshift.Paused(behindMs = 1_000L, limitMs = LIMIT_MS), controller.timeshift.value)
            assertFalse(order.contains("issueHls"))
            assertTrue(order.contains("pause"))
            assertTrue(order.contains("pauseSession"))
        }

    @Test
    fun `streamInfo survives pause, behind live and return to live, and clears on new tune`() =
        withController { controller ->
            assertNull(controller.streamInfo.value)

            controller.tune(CHANNEL)
            engine.playing()
            val measured =
                LiveStreamInfo(
                    width = 1920,
                    height = 1080,
                    frameRate = 60_000f / 1_001f,
                    videoCodec = "H.264",
                    bitrateBps = 8_200_000L,
                    audioCodec = "AC-3",
                    audioChannels = "5.1",
                )
            engine.emitStreamInfo(measured)
            assertEquals(measured, controller.streamInfo.value)
            val clearsAfterTune = engine.streamInfoClears

            // Pause live -> HLS swap -> Paused -> Resume (BehindLive) -> Go live: values stay.
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            gateway.firstSegmentPts90k = 8_100_000L

            controller.pauseLive()
            assertEquals(measured, controller.streamInfo.value)

            engine.snapshot =
                LivePlaybackSnapshot(
                    windowPositionMs = 10_000L,
                    windowDurationMs = 14_000L,
                    windowStartInPeriodMs = 50_000L,
                    rawPts90k = 9_000_000L,
                )
            engine.ready()
            assertEquals(measured, controller.streamInfo.value)

            controller.resumeLive()
            // The paused copy has stereo sound; the details stay the channel's own.
            engine.emitStreamInfo(measured.copy(audioCodec = "AAC", audioChannels = "Stereo"))
            assertEquals(measured, controller.streamInfo.value)

            controller.goLive()
            engine.playing()
            assertEquals(measured, controller.streamInfo.value)
            assertEquals(clearsAfterTune, engine.streamInfoClears)

            // Stepping down the delivered variant clears stale stream info.
            engine.videoOverloaded()
            assertNull(controller.streamInfo.value)
            assertEquals(clearsAfterTune + 1, engine.streamInfoClears)
            waits.releaseAll()
            engine.playing()
            engine.emitStreamInfo(measured)
            assertEquals(measured, controller.streamInfo.value)

            // A new tune clears stream info.
            controller.tune(CHANNEL_B)
            assertNull(controller.streamInfo.value)
            assertEquals(clearsAfterTune + 2, engine.streamInfoClears)

            // Recording mode clears stream info and ignores subsequent updates.
            engine.playing()
            engine.emitStreamInfo(measured)
            controller.playRecording("Game", "https://gateway.test/rec/1", hls = false)
            assertNull(controller.streamInfo.value)
            engine.emitStreamInfo(measured)
            assertNull(controller.streamInfo.value)

            // Stop clears stream info.
            controller.tune(CHANNEL)
            engine.playing()
            engine.emitStreamInfo(measured)
            controller.stop()
            assertNull(controller.streamInfo.value)
        }

    @Test
    fun `refinement does not seek when HLS load is within 250 ms of pause point`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            gateway.firstSegmentPts90k = 8_100_000L

            controller.pauseLive()

            engine.snapshot =
                LivePlaybackSnapshot(
                    windowPositionMs = 10_200L,
                    windowDurationMs = 14_000L,
                    windowStartInPeriodMs = 50_000L,
                    rawPts90k = 9_000_000L + 200L * 90L,
                )
            engine.ready()

            assertTrue(engine.seeks.isEmpty())
            assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
        }

    // ---------- Resume requested during switching ----------

    @Test
    fun `resume requested during switching plays immediately once HLS swap is ready`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()

            // First playlist only covers 8s while pause point is at 10s -> controller polls after 500ms.
            clock.now = 1_000L
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(4, 2.0)))
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(6, 2.0)))
            gateway.firstSegmentPts90k = 8_100_000L

            controller.pauseLive()
            assertEquals(LiveTimeshift.Switching(resumeRequested = false), controller.timeshift.value)
            assertEquals(listOf(LiveTimeshiftController.SWITCH_POLL_INTERVAL_MS), waits.recorded)

            // Viewer taps play/resume while still polling.
            controller.resumeLive()
            assertEquals(LiveTimeshift.Switching(resumeRequested = true), controller.timeshift.value)

            clock.now = 1_500L
            waits.releaseAll()
            assertEquals(1, engine.swaps.size)
            assertEquals(false, engine.lastSwapPlayWhenReady)

            // Once ready, it plays straight away without staying paused.
            engine.snapshot =
                LivePlaybackSnapshot(
                    windowPositionMs = 10_000L,
                    windowDurationMs = 12_000L,
                    windowStartInPeriodMs = 40_000L,
                    rawPts90k = 9_000_000L,
                )
            engine.ready()

            assertEquals(LiveTimeshift.BehindLive(behindMs = 500L, limitMs = LIMIT_MS), controller.timeshift.value)
            assertEquals(1, gateway.resumeCalls)
            assertTrue(engine.calls.last() == "play")
        }

    // ---------- HLS refused (429) keeps live playing ----------

    @Test
    fun `HLS refused with 429 emits PauseFailed and keeps live ts playing`() =
        withController { controller ->
            val events = mutableListOf<LiveTimeshiftEvent>()
            val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.timeshiftEvents.collect { events += it }
            }
            try {
                controller.tune(CHANNEL)
                engine.playing()
                gateway.nextIssueResult = LiveStreamIssue.Rejected(429, "user_limit_reached")
                engine.calls.clear()

                controller.pauseLive()

                assertEquals(listOf(LiveTimeshiftEvent.PauseFailed), events)
                assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
                assertEquals(LiveTimeshift.Live, controller.timeshift.value)
                assertEquals(listOf("pause", "play"), engine.calls)
                assertTrue(gateway.endedUrls.isEmpty())
                assertTrue(engine.swaps.isEmpty())
            } finally {
                collector.cancel()
            }
        }

    // ---------- behindMs through pause, resume, sliding window, and seek ----------

    @Test
    fun `behindMs tracks pause, resume across sliding window, and clamped seeks while staying in HLS`() =
        withController { controller ->
            clock.now = 10_000L
            pauseIntoHls(controller, initialWindowPosMs = 30_000L, windowDurationMs = 60_000L, windowStartInPeriodMs = 100_000L)
            assertEquals(LiveTimeshift.Paused(behindMs = 0L, limitMs = LIMIT_MS), controller.timeshift.value)

            // Stay paused for 5 seconds and fire the 1s ticker.
            clock.now = 15_000L
            waits.releaseAll()
            assertEquals(LiveTimeshift.Paused(behindMs = 5_000L, limitMs = LIMIT_MS), controller.timeshift.value)

            // Resume and play 4s while the HLS sliding window trims 10s from the front:
            // periodPositionMs advances by +4_000 (130_000 -> 134_000) even though windowPositionMs drops by 6_000!
            controller.resumeLive()
            clock.now = 19_000L
            engine.snapshot =
                LivePlaybackSnapshot(
                    windowPositionMs = 24_000L,
                    windowDurationMs = 60_000L,
                    windowStartInPeriodMs = 110_000L,
                )
            waits.releaseAll()
            assertEquals(LiveTimeshift.BehindLive(behindMs = 5_000L, limitMs = LIMIT_MS), controller.timeshift.value)

            // Seek back 10s -> behindMs increases by 10s immediately.
            controller.seekLive(-10_000L)
            assertEquals(14_000L, engine.seeks.last())
            assertEquals(LiveTimeshift.BehindLive(behindMs = 15_000L, limitMs = LIMIT_MS), controller.timeshift.value)

            // Seek back past oldest available -> clamped to 0 (windowStartInPeriodMs = 110_000, period delta = -20_000).
            engine.snapshot = engine.snapshot.copy(windowPositionMs = 14_000L)
            controller.seekLive(-1_000_000L)
            assertEquals(0L, engine.seeks.last())
            assertEquals(LiveTimeshift.BehindLive(behindMs = 29_000L, limitMs = LIMIT_MS), controller.timeshift.value)

            // Seek forward past live edge -> clamped to behindMs = 0 and stays in HLS (no endSession / no new .ts).
            engine.snapshot = engine.snapshot.copy(windowPositionMs = 0L)
            controller.seekLive(1_000_000L)
            // liveEdgePeriodPos = 130_000 + (19_000 - 10_000) = 139_000 -> window pos = 139_000 - 110_000 = 29_000.
            assertEquals(29_000L, engine.seeks.last())
            assertEquals(LiveTimeshift.BehindLive(behindMs = 0L, limitMs = LIMIT_MS), controller.timeshift.value)
            assertTrue(gateway.endedUrls.isEmpty())
            assertEquals(1, streamSource.requested.size)
        }

    // ---------- goLive, tune, stop, release, audio track carry-over ----------

    @Test
    fun `goLive awaits DELETE before requesting new ts stream and carries selected audio and subtitle tracks`() =
        withController { controller ->
            val ac3 = LiveAudioTrack("0:0", "English · 5.1 · AC-3", isSelected = true, language = "eng", mimeType = "audio/ac3", channelCount = 6)
            val aac = LiveAudioTrack("1:0", "English · Stereo · AAC", isSelected = false, language = "eng", mimeType = "audio/mp4a-latm", channelCount = 2)
            val cc = LiveTextTrack("0:0", "English · CC1 · CEA-608", isSelected = true)

            controller.tune(CHANNEL)
            engine.playing()
            engine.emitAudioTracks(listOf(ac3, aac))
            engine.emitTextTracks(listOf(cc))

            // Pause into HLS where Media3 reversed group indices and defaulted to stereo AAC.
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            gateway.firstSegmentPts90k = 8_100_000L
            controller.pauseLive()
            engine.ready()
            val hlsAac = aac.copy(id = "0:0", isSelected = true)
            val hlsAc3 = ac3.copy(id = "1:0", isSelected = false)
            engine.emitAudioTracks(listOf(hlsAac, hlsAc3))
            assertEquals(listOf("1:0"), engine.selectedAudioIds)

            // Mark HLS AC-3 selected before goLive, and gate DELETE so we verify ordering.
            engine.emitAudioTracks(listOf(hlsAac.copy(isSelected = false), hlsAc3.copy(isSelected = true)))
            engine.emitTextTracks(listOf(cc.copy(id = "2:0", isSelected = true)))
            engine.selectedAudioIds.clear()
            engine.selectedTextIds.clear()

            val deleteGate = CompletableDeferred<Unit>()
            gateway.endSessionGate = deleteGate
            val issuesBefore = streamSource.requested.size

            controller.goLive()

            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)
            assertEquals(listOf(HLS_URL), gateway.endedUrls)
            // Must NOT issue the new .ts stream until DELETE completes (or hits the 2s cap).
            assertEquals(issuesBefore, streamSource.requested.size)

            deleteGate.complete(Unit)
            assertEquals(issuesBefore + 1, streamSource.requested.size)

            // When .ts tracks arrive with swapped IDs, AC-3 5.1 and CC1 are re-selected.
            engine.emitAudioTracks(listOf(aac.copy(id = "0:0", isSelected = true), ac3.copy(id = "2:0", isSelected = false)))
            engine.emitTextTracks(listOf(cc.copy(id = "1:0", isSelected = false)))
            assertEquals(listOf("2:0"), engine.selectedAudioIds)
            assertEquals(listOf("1:0"), engine.selectedTextIds)
        }

    @Test
    fun `tune to another channel awaits DELETE before issuing new ts stream`() =
        withController { controller ->
            pauseIntoHls(controller)
            val deleteGate = CompletableDeferred<Unit>()
            gateway.endSessionGate = deleteGate
            val issuesBefore = streamSource.requested.size

            controller.tune(CHANNEL_B)

            assertEquals(listOf(HLS_URL), gateway.endedUrls)
            assertEquals(issuesBefore, streamSource.requested.size)

            deleteGate.complete(Unit)
            assertEquals(listOf(CHANNEL.id, CHANNEL_B.id), streamSource.requested)
        }

    @Test
    fun `stop, release and profile denied end the HLS session on cleanupScope`() =
        runTest {
            val screenJob = Job()
            val cleanupJob = Job()
            val screenScope = CoroutineScope(screenJob + UnconfinedTestDispatcher(testScheduler))
            val cleanupScope = CoroutineScope(cleanupJob + UnconfinedTestDispatcher(testScheduler))
            val controller =
                LivePlayerController(
                    streamSource = streamSource,
                    engine = engine,
                    scope = screenScope,
                    profileGate = profileGate,
                    clock = clock,
                    delay = waits,
                    timeshiftGateway = gateway,
                    cleanupScope = cleanupScope,
                )
            try {
                pauseIntoHls(controller)
                val deleteGate = CompletableDeferred<Unit>()
                gateway.endSessionGate = deleteGate

                controller.stop()
                // Cancelling the screen scope right after stop() must NOT cancel cleanupScope's DELETE.
                screenJob.cancel()
                assertEquals(listOf(HLS_URL), gateway.endedUrls)
                assertFalse(gateway.endSessionCancelled)
                deleteGate.complete(Unit)

                // Profile denied also ends an active HLS session.
                val screenJob2 = Job()
                val controller2 =
                    LivePlayerController(
                        streamSource = streamSource,
                        engine = engine,
                        scope = CoroutineScope(screenJob2 + UnconfinedTestDispatcher(testScheduler)),
                        profileGate = profileGate,
                        clock = clock,
                        delay = waits,
                        timeshiftGateway = gateway,
                        cleanupScope = cleanupScope,
                    )
                gateway.endedUrls.clear()
                gateway.endSessionGate = null
                pauseIntoHls(controller2)

                profileGate.access.value = LiveTvProfileAccess.Blocked
                assertEquals(listOf(HLS_URL), gateway.endedUrls)
                assertEquals(LiveTimeshift.Unavailable, controller2.timeshift.value)
                screenJob2.cancel()
            } finally {
                screenJob.cancel()
                cleanupJob.cancel()
            }
        }

    // ---------- Faults while timeshifted ----------

    @Test
    fun `network error while paused stays paused, retries same HLS URL beyond 5 tries until limitMs`() =
        withController { controller ->
            clock.now = 0L
            pauseIntoHls(controller, initialWindowPosMs = 10_000L)
            val tsIssuesBefore = streamSource.requested.size
            val swapsBefore = engine.swaps.size

            // Simulate 6 consecutive network errors while paused inside limitMs (60s):
            // LiveState stays Playing, timeshift stays Paused, and it retries the same HLS URL & position.
            val expectedDelays = listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L, 8_000L)
            for ((index, expectedDelay) in expectedDelays.withIndex()) {
                waits.recorded.clear()
                engine.error(LiveFailure(LiveFailureKind.IO))
                assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
                assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
                assertTrue("attempt ${index + 1} waited $expectedDelay", waits.recorded.contains(expectedDelay))
                clock.now += expectedDelay
                waits.releaseAll()
            }
            assertEquals(tsIssuesBefore, streamSource.requested.size)
            assertEquals(swapsBefore + expectedDelays.size, engine.swaps.size)
            assertTrue(engine.swaps.all { it.url == HLS_URL && it.startPositionMs == 10_000L && !it.playWhenReady })

            // Once paused past limitMs, a network error transitions to Lost(EXPIRED).
            clock.now = LIMIT_MS + 1_000L
            engine.error(LiveFailure(LiveFailureKind.IO))
            assertEquals(LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED), controller.timeshift.value)
            assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
        }

    @Test
    fun `410 gives Lost EXPIRED, ended gives Lost FAILED, and BEHIND_LIVE_WINDOW skips to oldest`() =
        withController { controller ->
            val events = mutableListOf<LiveTimeshiftEvent>()
            val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.timeshiftEvents.collect { events += it }
            }
            try {
                // 410 -> Lost(EXPIRED)
                pauseIntoHls(controller)
                engine.error(LiveFailure(LiveFailureKind.UNKNOWN, status = 410))
                assertEquals(LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED), controller.timeshift.value)
                assertEquals(LiveState.Playing(CHANNEL), controller.state.value)

                // onEnded -> Lost(FAILED)
                controller.goLive()
                engine.playing()
                pauseIntoHls(controller, alreadyPlaying = true)
                engine.ended()
                assertEquals(LiveTimeshift.Lost(LiveTimeshiftLostReason.FAILED), controller.timeshift.value)
                assertEquals(LiveState.Playing(CHANNEL), controller.state.value)

                // BEHIND_LIVE_WINDOW while BehindLive -> re-prepares near the oldest and emits SkippedForward.
                controller.goLive()
                engine.playing()
                clock.now = 0L
                pauseIntoHls(controller, alreadyPlaying = true, initialWindowPosMs = 10_000L, rawPts90k = 9_000_000L)
                controller.resumeLive()
                clock.now = 75_000L
                engine.error(LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW))
                assertEquals(OLDEST_START_MS, engine.lastSwapStartPositionMs)
                assertEquals(true, engine.lastSwapPlayWhenReady)
                engine.snapshot =
                    LivePlaybackSnapshot(
                        windowPositionMs = 0L,
                        windowDurationMs = 60_000L,
                        windowStartInPeriodMs = 0L,
                        rawPts90k = 9_000_000L + 15_000L * 90L,
                    )
                engine.ready()
                assertEquals(listOf(LiveTimeshiftEvent.SkippedForward(15_000L)), events)
                assertEquals(LiveTimeshift.BehindLive(behindMs = 60_000L, limitMs = LIMIT_MS), controller.timeshift.value)
            } finally {
                collector.cancel()
            }
        }

    @Test
    fun `staying paused past limitMs keeps picture and skips to oldest on resume`() =
        withController { controller ->
            val events = mutableListOf<LiveTimeshiftEvent>()
            val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.timeshiftEvents.collect { events += it }
            }
            try {
                clock.now = 0L
                pauseIntoHls(controller, initialWindowPosMs = 10_000L, windowStartInPeriodMs = 50_000L)
                engine.seeks.clear()

                // Stay paused 20s past limitMs (60s): picture stays untouched, no seek yet.
                clock.now = LIMIT_MS + 20_000L
                waits.releaseAll()
                assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
                assertTrue(engine.seeks.isEmpty())
                assertTrue(events.isEmpty())

                // On resume, jumps to just inside the oldest point and emits SkippedForward.
                controller.resumeLive()
                assertEquals(listOf(OLDEST_START_MS), engine.seeks)
                assertEquals(listOf(LiveTimeshiftEvent.SkippedForward(20_000L + OLDEST_START_MS)), events)
                assertTrue(controller.timeshift.value is LiveTimeshift.BehindLive)
            } finally {
                collector.cancel()
            }
        }

    @Test
    fun `decoder stall re-prepares HLS at same position and variant step-down is off while timeshifted`() =
        withController { controller ->
            pauseIntoHls(controller, initialWindowPosMs = 12_000L)
            controller.resumeLive()
            val tsIssuesBefore = streamSource.requested.size
            val swapsBefore = engine.swaps.size

            engine.videoStalled()
            assertEquals(tsIssuesBefore, streamSource.requested.size)
            assertEquals(swapsBefore + 1, engine.swaps.size)
            assertEquals(12_000L, engine.lastSwapStartPositionMs)
            assertEquals(true, engine.lastSwapPlayWhenReady)

            // Overload while timeshifted must NOT step down variant or re-tune.
            engine.videoOverloaded()
            waits.releaseAll()
            assertEquals(tsIssuesBefore, streamSource.requested.size)
            assertEquals(listOf(StreamVariants.SOURCE), streamSource.requestedVariants)
        }

    @Test
    fun `a decoder put back re-prepares HLS at same position and never ends the session`() =
        withController { controller ->
            pauseIntoHls(controller, initialWindowPosMs = 12_000L)
            controller.resumeLive()
            val swapsBefore = engine.swaps.size

            // The stall budget of the session is spent, so one more stall would end it.
            repeat(3) { engine.videoStalled() }
            engine.videoDecoderPutBack()

            assertEquals(swapsBefore + 4, engine.swaps.size)
            assertEquals(12_000L, engine.lastSwapStartPositionMs)
            assertEquals(true, engine.lastSwapPlayWhenReady)
            assertTrue(controller.timeshift.value is LiveTimeshift.BehindLive)
            assertEquals(1, streamSource.requested.size)
        }

    @Test
    fun `playFullQuality from a paused channel ends the HLS session, requests source, returns live and locks drop-rate step-downs`() =
        withController { controller ->
            val eng = LiveAudioTrack("0:0", "English · Stereo · AAC", isSelected = true, language = "eng", mimeType = "audio/mp4a-latm", channelCount = 2)
            val spa = LiveAudioTrack("1:0", "Spanish · Stereo · AAC", isSelected = false, language = "spa", mimeType = "audio/mp4a-latm", channelCount = 2)
            val cc = LiveTextTrack("0:0", "English · CC1 · CEA-608", isSelected = false)

            engine.preferredVariants[CHANNEL.id] = StreamVariants.P720_60
            controller.tune(CHANNEL)
            engine.playing()
            assertTrue(controller.lighterVersion.value)
            assertEquals(listOf(StreamVariants.P720_60), streamSource.requestedVariants)

            engine.emitAudioTracks(listOf(eng, spa))
            engine.emitTextTracks(listOf(cc))
            controller.selectAudioTrack("1:0")
            engine.emitAudioTracks(listOf(eng.copy(isSelected = false), spa.copy(isSelected = true)))
            controller.selectTextTrack("0:0")
            engine.emitStreamInfo(LiveStreamInfo(width = 1280, height = 720, frameRate = 60f))

            pauseIntoHls(controller, alreadyPlaying = true)
            assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
            assertTrue(controller.lighterVersion.value)
            assertEquals(StreamVariants.P720_60, gateway.lastIssuedVariant)

            // goLive after a step-down still keeps the current variant.
            controller.goLive()
            assertEquals(listOf(StreamVariants.P720_60, StreamVariants.P720_60), streamSource.requestedVariants)
            assertTrue(controller.lighterVersion.value)
            engine.playing()
            engine.emitAudioTracks(listOf(eng.copy(isSelected = false), spa.copy(isSelected = true)))
            engine.emitTextTracks(listOf(cc.copy(isSelected = true)))
            engine.emitStreamInfo(LiveStreamInfo(width = 1280, height = 720, frameRate = 60f))

            // Pause again, gate DELETE, and ask for full quality.
            gateway.endedUrls.clear()
            pauseIntoHls(controller, alreadyPlaying = true)
            engine.selectedAudioIds.clear()
            engine.selectedTextIds.clear()
            val deleteGate = CompletableDeferred<Unit>()
            gateway.endSessionGate = deleteGate
            val issuesBefore = streamSource.requested.size
            val fallbackClearsBefore = engine.fallbackClears
            val streamInfoClearsBefore = engine.streamInfoClears

            controller.playFullQuality()

            assertEquals(listOf(CHANNEL.id), engine.forgotten)
            assertFalse(controller.lighterVersion.value)
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)
            assertNull(controller.streamInfo.value)
            assertEquals(fallbackClearsBefore + 1, engine.fallbackClears)
            assertEquals(streamInfoClearsBefore + 1, engine.streamInfoClears)
            assertEquals(listOf(HLS_URL), gateway.endedUrls)
            assertEquals("must await DELETE before requesting source stream", issuesBefore, streamSource.requested.size)

            deleteGate.complete(Unit)

            assertEquals(issuesBefore + 1, streamSource.requested.size)
            assertEquals(StreamVariants.SOURCE, streamSource.requestedVariants.last())

            // Tracks carry over to the full-quality live stream and timeshift returns to Live.
            val srcAc3 = LiveAudioTrack("0:0", "English · 5.1 · AC-3", isSelected = true, language = "eng", mimeType = "audio/ac3", channelCount = 6)
            engine.emitAudioTracks(listOf(srcAc3, spa.copy(id = "2:0", isSelected = false)))
            engine.emitTextTracks(listOf(cc.copy(id = "1:0", isSelected = false)))
            assertEquals(listOf("2:0"), engine.selectedAudioIds)
            assertEquals(listOf("1:0"), engine.selectedTextIds)

            engine.playing()
            assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
            assertEquals(LiveTimeshift.Live, controller.timeshift.value)

            // Drop-rate overload stays locked; a stalled overload steps down and clears the lock.
            val issuesLive = streamSource.requested.size
            engine.videoOverloaded(stalled = false)
            waits.releaseAll()
            assertEquals(issuesLive, streamSource.requested.size)
            assertFalse(controller.lighterVersion.value)

            engine.videoOverloaded(stalled = true)
            waits.releaseAll()
            assertEquals(issuesLive + 1, streamSource.requested.size)
            assertEquals(StreamVariants.P720_60, streamSource.requestedVariants.last())
            assertTrue(controller.lighterVersion.value)
        }

    @Test
    fun `a video decoder is only at fault when it fails during playback and was not taken back`() {
        val failed = PlaybackException.ERROR_CODE_DECODING_FAILED
        val reclaimed = PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

        assertTrue(isVideoDecoderAtFault(failed, playWhenReady = true))
        assertFalse(isVideoDecoderAtFault(reclaimed, playWhenReady = true))
        assertFalse(isVideoDecoderAtFault(failed, playWhenReady = false))
        assertFalse(isVideoDecoderAtFault(reclaimed, playWhenReady = false))
    }

    // ---------- Seeking during a retry, and what listeners see on resume ----------

    @Test
    fun `seeking or pausing while an error is being retried keeps the saved position`() =
        withController { controller ->
            pauseIntoHls(controller, initialWindowPosMs = 10_000L)
            val healthy = engine.snapshot
            engine.seeks.clear()
            engine.swaps.clear()

            // A failed player reports position 0 until it is prepared again.
            engine.error(LiveFailure(LiveFailureKind.IO))
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 0L)
            val paused = controller.timeshift.value
            controller.seekLive(0L)
            controller.seekLive(-10_000L)

            assertTrue(engine.seeks.isEmpty())
            assertEquals(paused, controller.timeshift.value)
            waits.releaseAll()
            assertEquals(10_000L, engine.lastSwapStartPositionMs)

            engine.snapshot = healthy
            engine.ready()
            controller.resumeLive()
            engine.swaps.clear()
            engine.error(LiveFailure(LiveFailureKind.IO))
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 0L)
            controller.pauseLive()
            waits.releaseAll()
            assertEquals(10_000L, engine.lastSwapStartPositionMs)
        }

    @Test
    fun `sound effects set aside while paused prepare the same HLS stream again at the held position`() =
        withController { controller ->
            pauseIntoHls(controller, initialWindowPosMs = 10_000L)
            val paused = controller.timeshift.value
            val tsIssues = streamSource.requested.size
            engine.swaps.clear()

            engine.soundEffectsSetAside()
            waits.releaseAll()
            engine.ready()

            assertEquals(listOf(HLS_URL), engine.swaps.map { it.url })
            assertEquals(10_000L, engine.lastSwapStartPositionMs)
            assertEquals(paused, controller.timeshift.value)
            assertEquals(tsIssues, streamSource.requested.size)
        }

    @Test
    fun `playback that starts on resume already finds the state BehindLive`() =
        withController { controller ->
            val seenAtStart = mutableListOf<LiveTimeshift>()
            pauseIntoHls(controller, initialWindowPosMs = 10_000L)
            engine.onCall = { call ->
                if (call == "play" || call == "swapToTimeshiftHls") seenAtStart += controller.timeshift.value
            }

            controller.resumeLive()
            assertEquals(1, seenAtStart.size)

            // Resuming in the middle of an error retry prepares the source again.
            controller.pauseLive()
            engine.error(LiveFailure(LiveFailureKind.IO))
            controller.resumeLive()
            assertEquals(2, seenAtStart.size)
            engine.ready()

            // Resuming past the limit jumps to the oldest picture.
            controller.pauseLive()
            clock.now += LIMIT_MS + 20_000L
            controller.resumeLive()
            assertEquals(3, seenAtStart.size)

            assertTrue("saw $seenAtStart", seenAtStart.all { it is LiveTimeshift.BehindLive })
        }

    // ---------- Redrawing a paused frame after a new surface ----------

    @Test
    fun `redrawPausedFrame seeks to the paused position without changing state or pause point`() =
        withController { controller ->
            clock.now = 0L
            pauseIntoHls(
                controller,
                initialWindowPosMs = 10_000L,
                windowDurationMs = 20_000L,
                windowStartInPeriodMs = 50_000L,
            )
            engine.seeks.clear()
            engine.calls.clear()

            // Clock advanced and window slid 4s, still covering pausedPeriodPosMs (60s), while published behindMs is still 0.
            clock.now = 15_000L
            engine.snapshot = engine.snapshot.copy(windowPositionMs = 2_000L, windowStartInPeriodMs = 54_000L)

            controller.redrawPausedFrame()

            assertEquals(listOf(6_000L), engine.seeks)
            assertEquals(LiveTimeshift.Paused(behindMs = 0L, limitMs = LIMIT_MS), controller.timeshift.value)
            assertFalse(engine.calls.contains("play"))

            // Even if READY after the redraw reports a shifted keyframe, pausedPeriodPosMs stays at 60s.
            engine.snapshot = engine.snapshot.copy(windowPositionMs = 8_000L, windowStartInPeriodMs = 54_000L)
            engine.ready()
            assertEquals(LiveTimeshift.Paused(behindMs = 15_000L, limitMs = LIMIT_MS), controller.timeshift.value)
        }

    @Test
    fun `redrawPausedFrame does nothing when window slid past pause point and Play still reports SkippedForward`() =
        withController { controller ->
            collectingEvents(controller) { events ->
                clock.now = 0L
                pauseIntoHls(
                    controller,
                    initialWindowPosMs = 10_000L,
                    windowDurationMs = 20_000L,
                    windowStartInPeriodMs = 50_000L,
                )
                engine.seeks.clear()

                // Fresh behindMs is under the limit, but the sliding window has moved past pausedPeriodPosMs (60s).
                clock.now = 20_000L
                engine.snapshot = engine.snapshot.copy(windowPositionMs = 0L, windowStartInPeriodMs = 75_000L)

                controller.redrawPausedFrame()

                assertTrue(engine.seeks.isEmpty())
                assertTrue(events.isEmpty())
                assertEquals(LiveTimeshift.Paused(behindMs = 0L, limitMs = LIMIT_MS), controller.timeshift.value)

                controller.resumeLive()

                assertEquals(listOf(OLDEST_START_MS), engine.seeks)
                assertEquals(listOf(LiveTimeshiftEvent.SkippedForward(15_000L + OLDEST_START_MS)), events)
                assertTrue(controller.timeshift.value is LiveTimeshift.BehindLive)
            }
        }

    @Test
    fun `redrawPausedFrame does nothing when fresh behind time is near or over the limit though published behindMs is old`() =
        withController { controller ->
            clock.now = 0L
            pauseIntoHls(
                controller,
                initialWindowPosMs = 10_000L,
                windowDurationMs = 60_000L,
                windowStartInPeriodMs = 50_000L,
            )
            engine.seeks.clear()
            val stalePublished = LiveTimeshift.Paused(behindMs = 0L, limitMs = LIMIT_MS)
            assertEquals(stalePublished, controller.timeshift.value)

            // At the edge safety margin below limitMs: leave black rather than risk a 404.
            clock.now = LIMIT_MS - LiveTimeshiftController.REDRAW_LIMIT_MARGIN_MS
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())
            assertEquals(stalePublished, controller.timeshift.value)

            // Well past limitMs while the cached playlist still covers pausedPeriodPosMs and published behindMs is stale.
            clock.now = LIMIT_MS + 10_000L
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())
            assertEquals(stalePublished, controller.timeshift.value)
        }

    @Test
    fun `redrawPausedFrame does nothing during error recovery, after behind window, or when not paused on ready HLS`() =
        withController { controller ->
            // Unavailable (Idle)
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())

            // Live
            controller.tune(CHANNEL)
            engine.playing()
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())

            // Switching (after HLS swap, before READY)
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            gateway.firstSegmentPts90k = 8_100_000L
            controller.pauseLive()
            assertTrue(controller.timeshift.value is LiveTimeshift.Switching)
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())

            // Ready and paused -> BehindLive
            engine.snapshot =
                LivePlaybackSnapshot(
                    windowPositionMs = 10_000L,
                    windowDurationMs = 20_000L,
                    windowStartInPeriodMs = 50_000L,
                    rawPts90k = 9_000_000L,
                )
            engine.ready()
            controller.resumeLive()
            engine.seeks.clear()
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())

            // Paused during IO error recovery
            controller.pauseLive()
            engine.error(LiveFailure(LiveFailureKind.IO))
            assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())

            // Recover, then fall behind live window while paused
            waits.releaseAll()
            engine.ready()
            engine.error(LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW))
            assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())

            // Lost
            engine.error(LiveFailure(LiveFailureKind.UNKNOWN, status = 410))
            assertTrue(controller.timeshift.value is LiveTimeshift.Lost)
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())

            // Paused on held .ts (not swapped to HLS)
            controller.goLive()
            engine.playing()
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            gateway.pauseSucceeds = false
            engine.externalPauseRequested()
            assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
            controller.redrawPausedFrame()
            assertTrue(engine.seeks.isEmpty())
        }

    /** Pauses at 60 s, then redraws after the window slid 4 s, which puts the pause point at 6 s. */
    private fun redrawAfterSlide(controller: LivePlayerController) {
        clock.now = 0L
        pauseIntoHls(
            controller,
            initialWindowPosMs = 10_000L,
            windowDurationMs = 20_000L,
            windowStartInPeriodMs = 50_000L,
        )
        clock.now = 15_000L
        engine.snapshot = engine.snapshot.copy(windowStartInPeriodMs = 54_000L)
        controller.redrawPausedFrame()
        engine.calls.clear()
    }

    @Test
    fun `a missing segment under a redraw keeps the pause and Play starts at the oldest picture`() =
        withController { controller ->
            redrawAfterSlide(controller)

            engine.error(LiveFailure(LiveFailureKind.NOT_FOUND, status = 404))
            assertTrue(controller.timeshift.value is LiveTimeshift.Paused)

            controller.resumeLive()
            assertTrue(engine.calls.contains("swapToTimeshiftHls"))
            assertTrue(controller.timeshift.value is LiveTimeshift.BehindLive)

        }

    @Test
    fun `a dropped segment gets one fresh playlist per playback and a second 404 ends the pause`() =
        withController { controller ->
            pauseIntoHls(controller)
            clock.now += LIMIT_MS + 20_000L
            controller.resumeLive()
            val missing = LiveFailure(LiveFailureKind.NOT_FOUND, status = 404)

            repeat(2) {
                val swapsBefore = engine.swaps.size
                engine.error(missing)
                assertEquals(swapsBefore + 1, engine.swaps.size)
                assertEquals(OLDEST_START_MS, engine.lastSwapStartPositionMs)
                assertEquals(true, engine.lastSwapPlayWhenReady)
                assertTrue(controller.timeshift.value is LiveTimeshift.BehindLive)
                engine.ready()
            }

            engine.error(missing)
            engine.error(missing)
            assertEquals(LiveTimeshift.Lost(LiveTimeshiftLostReason.EXPIRED), controller.timeshift.value)
        }

    @Test
    fun `a network error under a redraw prepares again at the pause point in the moved window`() =
        withController { controller ->
            redrawAfterSlide(controller)

            engine.error(LiveFailure(LiveFailureKind.IO))
            controller.resumeLive()

            assertEquals(6_000L, engine.swaps.last().startPositionMs)
        }

    // ---------- Waiting for an ended pause ----------

    @Test
    fun `awaitTimeshiftEnd returns at once without a DELETE and otherwise when it is done`() =
        withController { controller ->
            pauseIntoHls(controller)
            waits.recorded.clear()
            controller.awaitTimeshiftEnd()
            assertTrue(waits.recorded.isEmpty())

            val endGate = CompletableDeferred<Unit>()
            gateway.endSessionGate = endGate
            controller.stop()
            val waiting = launch(UnconfinedTestDispatcher(testScheduler)) { controller.awaitTimeshiftEnd() }
            assertTrue(waiting.isActive)

            endGate.complete(Unit)
            assertTrue(waiting.isCompleted)
        }

    @Test
    fun `awaitTimeshiftEnd gives up after 2 seconds and lets the DELETE carry on`() =
        withController { controller ->
            pauseIntoHls(controller)
            gateway.endSessionGate = CompletableDeferred()
            controller.stop()
            waits.recorded.clear()

            val waiting = launch(UnconfinedTestDispatcher(testScheduler)) { controller.awaitTimeshiftEnd() }
            assertEquals(listOf(2_000L), waits.recorded)
            assertTrue(waiting.isActive)

            waits.releaseAll()
            assertTrue(waiting.isCompleted)
            assertFalse("the DELETE itself must carry on", gateway.endSessionCancelled)
        }

    // ---------- Becoming noisy / audio focus loss ----------

    @Test
    fun `becoming noisy or permanent audio focus loss pauses when timeshift is Live`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            gateway.firstSegmentPts90k = 8_100_000L

            engine.externalPauseRequested()

            assertTrue(controller.timeshift.value is LiveTimeshift.Switching)
            assertEquals(1, gateway.issueCalls)
        }

    @Test
    fun `a failed hand-over after headphones unplugged stays silent until the viewer resumes`() =
        withController { controller ->
            collectingEvents(controller) { events ->
                controller.tune(CHANNEL)
                engine.playing()
                engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L)
                clock.now = 1_000L
                gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
                gateway.pauseSucceeds = false
                engine.calls.clear()

                engine.externalPauseRequested()

                assertFalse("sound started by itself", engine.calls.contains("play"))
                assertEquals(LiveTimeshift.Paused(behindMs = 0L, limitMs = LIMIT_MS), controller.timeshift.value)
                assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
                assertEquals(listOf("$HLS_URL?return=1"), gateway.endedUrls)
                assertTrue(events.isEmpty())

                clock.now = 4_000L
                waits.releaseAll()
                assertEquals(LiveTimeshift.Paused(behindMs = 3_000L, limitMs = LIMIT_MS), controller.timeshift.value)

                controller.resumeLive()
                assertEquals("play", engine.calls.last())
                assertEquals(LiveTimeshift.Live, controller.timeshift.value)
                assertEquals("the .ts was still open", 1, streamSource.requested.size)

                // The same again, but the .ts dies while it waits: resuming needs a new one.
                gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
                engine.externalPauseRequested()
                engine.error(LiveFailure(LiveFailureKind.IO))
                assertTrue(controller.timeshift.value is LiveTimeshift.Paused)
                assertEquals(1, streamSource.requested.size)
                controller.resumeLive()
                assertEquals(2, streamSource.requested.size)
                assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
            }
        }

    @Test
    fun `pressing play while an unplugged pause is switching lets a failed hand-over play on`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            val issueGate = CompletableDeferred<Unit>()
            gateway.issueGate = issueGate
            gateway.nextIssueResult = LiveStreamIssue.Rejected(429, "user_limit_reached")

            engine.externalPauseRequested()
            controller.resumeLive()
            issueGate.complete(Unit)

            assertEquals(LiveTimeshift.Live, controller.timeshift.value)
            assertEquals("play", engine.calls.last())
        }

    // ---------- Leaving while switching ----------

    @Test
    fun `tune during issueHls goes ahead and ends the ticket that arrives later`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            val issueGate = CompletableDeferred<Unit>()
            gateway.issueGate = issueGate

            controller.pauseLive()
            controller.tune(CHANNEL_B)
            assertEquals(listOf(CHANNEL.id, CHANNEL_B.id), streamSource.requested)
            engine.playing()
            assertTrue(gateway.endedUrls.isEmpty())

            issueGate.complete(Unit)
            assertEquals(listOf(HLS_URL), gateway.endedUrls)
            assertEquals(0, gateway.playlistCalls)
            assertTrue(engine.swaps.isEmpty())
            assertEquals(LiveTimeshift.Live, controller.timeshift.value)
            assertEquals(LiveState.Playing(CHANNEL_B), controller.state.value)
        }

    @Test
    fun `stop during issueHls ends the ticket that arrives later`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            val issueGate = CompletableDeferred<Unit>()
            gateway.issueGate = issueGate

            controller.pauseLive()
            controller.stop()
            issueGate.complete(Unit)

            assertEquals(listOf(HLS_URL), gateway.endedUrls)
            assertEquals(0, gateway.playlistCalls)
            assertEquals(LiveTimeshift.Unavailable, controller.timeshift.value)
            assertEquals(LiveState.Idle, controller.state.value)
        }

    @Test
    fun `leaving during the playlist GET sends DELETE only once that GET is over`() =
        withController { controller ->
            for (leave in listOf<() -> Unit>({ controller.tune(CHANNEL_B) }, { controller.stop() })) {
                controller.tune(CHANNEL)
                engine.playing()
                gateway.endedUrls.clear()
                gateway.playlistGate = CompletableDeferred()
                val teardown = CompletableDeferred<Unit>()
                gateway.playlistTeardown = teardown
                controller.pauseLive()
                val issuesBefore = streamSource.requested.size

                leave()
                assertTrue("DELETE overtook the GET", gateway.endedUrls.isEmpty())
                assertEquals(issuesBefore, streamSource.requested.size)

                teardown.complete(Unit)
                assertEquals(listOf(HLS_URL), gateway.endedUrls)
                assertTrue(engine.swaps.isEmpty())
                gateway.playlistGate = null
            }
            assertEquals(listOf(CHANNEL.id, CHANNEL_B.id, CHANNEL.id), streamSource.requested)
        }

    @Test
    fun `cancelling a playlist fetch cancels its OkHttp call`() =
        runBlocking {
            val client = HttpClient(MockEngine { respond("") })
            try {
                val call = BlockingCall()
                val okHttpGateway =
                    LiveTvTimeshiftGateway(
                        api = LiveTvApi(client, StaticSessionProvider("silo-tok"), baseUrlProvider = { null }),
                        availabilityHolder = LiveTvAvailabilityHolder(),
                        callFactory = { call },
                    )
                val fetch = launch(Dispatchers.Default) { okHttpGateway.fetchPlaylist(HLS_URL) }
                withContext(Dispatchers.IO) { assertTrue(call.executing.await(5, TimeUnit.SECONDS)) }

                withTimeout(2_000L) { fetch.cancelAndJoin() }

                assertTrue(call.isCanceled())
                assertTrue("the job ended before the call did", call.finished)
            } finally {
                client.close()
            }
        }

    // ---------- Failing hand-overs ----------

    @Test
    fun `a pause that fails before the swap gives the slot back with return=1`() =
        withController { controller ->
            collectingEvents(controller) { events ->
                controller.tune(CHANNEL)
                engine.playing()
                gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
                gateway.pauseSucceeds = false
                val returnGate = CompletableDeferred<Unit>()
                gateway.endSessionGate = returnGate

                controller.pauseLive()

                assertEquals(listOf("$HLS_URL?return=1"), gateway.endedUrls)
                assertEquals(listOf(LiveTimeshiftEvent.PauseFailed), events)
                assertEquals(LiveTimeshift.Live, controller.timeshift.value)
                assertEquals("play", engine.calls.last())

                // The .ts can be replaced again only once it has its slot back.
                controller.pauseLive()
                assertEquals(1, gateway.issueCalls)
                returnGate.complete(Unit)
                assertEquals(2, gateway.issueCalls)
            }
            assertEquals("https://g.test/a.m3u8?x=1&return=1#f", withReturnedSlot("https://g.test/a.m3u8?x=1#f"))
        }

    @Test
    fun `a ts stream that dies while switching is replaced only after a plain DELETE`() =
        withController { controller ->
            collectingEvents(controller) { events ->
                val ac3 = LiveAudioTrack("0:0", "AC-3", isSelected = true, language = "eng", mimeType = "audio/ac3", channelCount = 6)
                controller.tune(CHANNEL)
                engine.playing()
                engine.emitAudioTracks(listOf(ac3))
                gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(2, 2.0)))
                gateway.playlists.addLast(LiveTimeshiftPlaylistResult.TerminalError(404))
                controller.pauseLive()

                engine.error(LiveFailure(LiveFailureKind.IO))
                assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
                assertEquals(LiveTimeshift.Switching(resumeRequested = false), controller.timeshift.value)

                val deleteGate = CompletableDeferred<Unit>()
                gateway.endSessionGate = deleteGate
                waits.releaseAll()
                assertEquals(listOf(LiveTimeshiftEvent.PauseFailed), events)
                assertEquals(listOf(HLS_URL), gateway.endedUrls)
                assertEquals("new .ts before the DELETE", 1, streamSource.requested.size)

                deleteGate.complete(Unit)
                assertEquals(2, streamSource.requested.size)
                engine.emitAudioTracks(listOf(ac3.copy(id = "3:0", isSelected = false)))
                assertEquals(listOf("3:0"), engine.selectedAudioIds)
            }
        }

    @Test
    fun `goLive stops waiting for the DELETE after 2 seconds`() =
        withController { controller ->
            pauseIntoHls(controller)
            gateway.endSessionGate = CompletableDeferred()
            waits.recorded.clear()

            controller.goLive()
            assertEquals(1, streamSource.requested.size)
            assertEquals(listOf(2_000L), waits.recorded)

            waits.releaseAll()
            assertEquals(2, streamSource.requested.size)
            assertFalse("the DELETE itself must carry on", gateway.endSessionCancelled)
        }

    // ---------- Telling the server about pause and resume ----------

    @Test
    fun `quick pause and resume presses send one request at a time and end with the server paused`() =
        withController { controller ->
            pauseIntoHls(controller)
            gateway.holdControls = true

            controller.resumeLive()
            controller.pauseLive()
            controller.resumeLive()
            controller.pauseLive()
            assertEquals(1, gateway.openControls.size)

            while (gateway.openControls.isNotEmpty()) gateway.openControls.removeAt(gateway.openControls.lastIndex).complete(Unit)
            assertEquals(true, gateway.serverPaused)
            assertTrue(controller.timeshift.value is LiveTimeshift.Paused)

            controller.resumeLive()
            while (gateway.openControls.isNotEmpty()) gateway.openControls.removeAt(0).complete(Unit)
            assertEquals(false, gateway.serverPaused)
        }

    @Test
    fun `a failed pause call is repeated while paused and stops with the session`() =
        withController { controller ->
            pauseIntoHls(controller)
            controller.resumeLive()
            gateway.pauseSucceeds = false
            val before = gateway.pauseCalls

            controller.pauseLive()
            assertEquals(before + 1, gateway.pauseCalls)
            waits.releaseAll()
            assertEquals(before + 2, gateway.pauseCalls)
            assertEquals(false, gateway.serverPaused)

            gateway.pauseSucceeds = true
            waits.releaseAll()
            assertEquals(true, gateway.serverPaused)
            waits.releaseAll()
            assertEquals(before + 3, gateway.pauseCalls)

            controller.resumeLive()
            gateway.pauseSucceeds = false
            controller.pauseLive()
            controller.stop()
            waits.releaseAll()
            assertEquals(before + 4, gateway.pauseCalls)
        }

    // ---------- Faults between the swap and the first READY ----------

    @Test
    fun `an IO error between the swap and READY does not corrupt behindMs`() =
        faultBeforeFirstReady(expectedRestartMs = 10_000L) {
            // More failures than a viewer who is watching would be given: nobody is waiting here.
            repeat(7) {
                engine.error(LiveFailure(LiveFailureKind.IO))
                waits.releaseAll()
            }
        }

    @Test
    fun `falling behind the window between the swap and READY does not corrupt behindMs`() =
        faultBeforeFirstReady(expectedRestartMs = 0L) { engine.error(LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW)) }

    @Test
    fun `a decoder stall between the swap and READY does not corrupt behindMs`() =
        faultBeforeFirstReady(expectedRestartMs = 10_000L) { engine.videoStalled() }

    private fun faultBeforeFirstReady(
        expectedRestartMs: Long,
        fault: () -> Unit,
    ) = withController { controller ->
        controller.tune(CHANNEL)
        engine.playing()
        engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
        gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
        gateway.firstSegmentPts90k = 8_100_000L
        controller.pauseLive()
        assertEquals(1, engine.swaps.size)

        fault()
        assertEquals(LiveTimeshift.Switching(resumeRequested = false), controller.timeshift.value)
        assertTrue(engine.swaps.size > 1)
        assertEquals(expectedRestartMs, engine.lastSwapStartPositionMs)
        assertTrue(engine.swaps.none { it.playWhenReady })

        engine.snapshot =
            LivePlaybackSnapshot(
                windowPositionMs = 10_000L,
                windowDurationMs = 14_000L,
                windowStartInPeriodMs = 50_000L,
                rawPts90k = 9_000_000L,
            )
        engine.ready()
        assertEquals(LiveTimeshift.Paused(behindMs = 0L, limitMs = LIMIT_MS), controller.timeshift.value)

        // 3 s paused, then 4 s played: 3 s behind, also after a later READY (a rebuffer).
        clock.now = 3_000L
        controller.resumeLive()
        clock.now = 7_000L
        engine.snapshot = engine.snapshot.copy(windowPositionMs = 14_000L, rawPts90k = 9_000_000L + 4_000L * 90L)
        engine.ready()
        assertEquals(LiveTimeshift.BehindLive(behindMs = 3_000L, limitMs = LIMIT_MS), controller.timeshift.value)
    }

    // ---------- After Lost ----------

    @Test
    fun `events after Lost change nothing and goLive then waits for the DELETE`() =
        withController { controller ->
            collectingEvents(controller) { events ->
                pauseIntoHls(controller)
                val deleteGate = CompletableDeferred<Unit>()
                gateway.endSessionGate = deleteGate
                engine.ended()
                val lost = LiveTimeshift.Lost(LiveTimeshiftLostReason.FAILED)
                assertEquals(lost, controller.timeshift.value)
                val callsBefore = engine.calls.toList()
                val pausesBefore = gateway.pauseCalls

                engine.ready()
                engine.playing()
                engine.error(LiveFailure(LiveFailureKind.UNKNOWN, status = 410))
                engine.error(LiveFailure(LiveFailureKind.IO))
                engine.error(LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW))
                engine.ended()
                engine.videoStalled()
                engine.videoOverloaded()
                engine.externalPauseRequested()
                controller.pauseLive()
                controller.resumeLive()
                controller.toggleLive()
                controller.seekLive(-5_000L)
                waits.releaseAll()

                assertEquals(lost, controller.timeshift.value)
                assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
                assertEquals(callsBefore, engine.calls)
                assertEquals(pausesBefore, gateway.pauseCalls)
                assertEquals(1, gateway.issueCalls)
                assertEquals(1, streamSource.requested.size)
                assertEquals(listOf(HLS_URL), gateway.endedUrls)
                assertTrue(events.isEmpty())

                controller.goLive()
                assertEquals("new .ts before the DELETE", 1, streamSource.requested.size)
                deleteGate.complete(Unit)
                assertEquals(2, streamSource.requested.size)
            }
        }

    // ---------- Track carry-over ----------

    @Test
    fun `carry-over ignores the old source and outlasts a partial track list`() =
        withController { controller ->
            val ac3 = LiveAudioTrack("0:0", "English AC-3", isSelected = true, language = "eng", mimeType = "audio/ac3", channelCount = 6)
            val spanish = LiveAudioTrack("1:0", "Spanish", isSelected = false, language = "spa", mimeType = "audio/mp4a-latm", channelCount = 2)
            controller.tune(CHANNEL)
            engine.playing()
            engine.emitAudioTracks(listOf(ac3, spanish))
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.firstSegmentPts90k = 8_100_000L
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(4, 2.0)))
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))

            // Still on the .ts: its events must not use up the wish.
            controller.pauseLive()
            engine.emitAudioTracks(listOf(ac3.copy(isSelected = false), spanish.copy(isSelected = true)))
            assertTrue(engine.selectedAudioIds.isEmpty())

            waits.releaseAll()
            assertEquals(1, engine.swaps.size)
            engine.emitAudioTracks(emptyList())
            engine.emitAudioTracks(listOf(spanish.copy(id = "0:0", isSelected = true)))
            engine.emitAudioTracks(listOf(spanish.copy(id = "0:0", isSelected = true)))
            assertTrue("a missing track must cause no work", engine.selectedAudioIds.isEmpty())

            val full = listOf(spanish.copy(id = "0:0", isSelected = true), ac3.copy(id = "1:0", isSelected = false))
            engine.emitAudioTracks(full)
            engine.emitAudioTracks(full)
            assertEquals(listOf("1:0"), engine.selectedAudioIds)

            // Going live: drop the HLS override at once, and leave late HLS events alone.
            engine.ready()
            engine.emitAudioTracks(listOf(spanish.copy(id = "0:0"), ac3.copy(id = "1:0")))
            engine.selectedAudioIds.clear()
            val autoBefore = engine.autoAudioCalls
            val deleteGate = CompletableDeferred<Unit>()
            gateway.endSessionGate = deleteGate
            controller.goLive()
            assertEquals(autoBefore + 1, engine.autoAudioCalls)
            engine.emitAudioTracks(full)
            assertTrue(engine.selectedAudioIds.isEmpty())
            deleteGate.complete(Unit)
            engine.emitAudioTracks(listOf(ac3.copy(id = "5:0", isSelected = false)))
            assertEquals(listOf("5:0"), engine.selectedAudioIds)
        }

    @Test
    fun `a track picked while switching is carried into the paused stream`() =
        withController { controller ->
            val english = LiveAudioTrack("0:0", "English", isSelected = true, language = "eng", mimeType = "audio/ac3", channelCount = 6)
            val spanish = LiveAudioTrack("1:0", "Spanish", isSelected = false, language = "spa", mimeType = "audio/mp4a-latm", channelCount = 2)
            controller.tune(CHANNEL)
            engine.playing()
            engine.emitAudioTracks(listOf(english, spanish))
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(4, 2.0)))
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(7, 2.0)))
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.firstSegmentPts90k = 8_100_000L
            controller.pauseLive()
            assertTrue(engine.swaps.isEmpty())

            controller.selectAudioTrack("1:0")
            engine.emitAudioTracks(listOf(english.copy(isSelected = false), spanish.copy(isSelected = true)))
            waits.releaseAll()
            assertEquals(1, engine.swaps.size)
            engine.selectedAudioIds.clear()
            engine.emitAudioTracks(listOf(english.copy(id = "2:0"), spanish.copy(id = "3:0")))

            assertEquals(listOf("3:0"), engine.selectedAudioIds)
        }

    // ---------- Finding the pause point in the playlist ----------

    @Test
    fun `with a discontinuity the segment after it is probed and earlier durations are added`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            // The segment after the discontinuity starts 3 s before the pause point.
            gateway.firstSegmentPts90k = 9_000_000L - 3_000L * 90L
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(DISCONTINUITY_PLAYLIST))

            controller.pauseLive()

            assertEquals(listOf("https://gateway.test/hls/hls-tok/seg2.ts"), gateway.probedUrls)
            assertEquals(7_000L, engine.lastSwapStartPositionMs)
        }

    @Test
    fun `an estimated pause point waits until the sliding playlist covers it`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = 9_000_000L)
            gateway.firstSegmentPts90k = null
            // The pause point is the end of this 12 s window, so there is no margin yet.
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(DISCONTINUITY_PLAYLIST))
            controller.pauseLive()
            assertTrue(engine.swaps.isEmpty())

            clock.now = 500L
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(DISCONTINUITY_PLAYLIST))
            waits.releaseAll()
            assertTrue(engine.swaps.isEmpty())

            // One 4 s segment left the front and one came in at the end: the same moment is now at 8 s.
            clock.now = 1_000L
            gateway.playlists.addLast(
                LiveTimeshiftPlaylistResult.Success(
                    """
                    #EXTM3U
                    #EXT-X-MEDIA-SEQUENCE:11
                    #EXTINF:4.0,
                    seg2.ts
                    #EXTINF:4.0,
                    seg3.ts
                    #EXTINF:4.0,
                    seg4.ts
                    """.trimIndent(),
                ),
            )
            waits.releaseAll()
            assertEquals(8_000L, engine.lastSwapStartPositionMs)
        }

    @Test
    fun `an estimated pause point is used as it is once the 10 seconds are over`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = null)
            gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(3, 4.0)))
            controller.pauseLive()

            clock.now = 9_999L
            waits.releaseAll()
            assertTrue(engine.swaps.isEmpty())
            clock.now = 10_000L
            waits.releaseAll()
            assertEquals(12_000L, engine.lastSwapStartPositionMs)
        }

    @Test
    fun `the broadcast clock is unknown once a source has used two different adjusters`() {
        val adjusters = SourceTimestampAdjusters()
        val first = TimestampAdjuster(TimestampAdjuster.MODE_SHARED)
        val second = TimestampAdjuster(TimestampAdjuster.MODE_SHARED)
        val source = adjusters.startSource()
        assertNull(adjusters.single())
        adjusters.record(source, first)
        adjusters.record(source, first)
        assertTrue(adjusters.single() === first)
        adjusters.record(source, second)
        adjusters.record(source, first)
        assertNull(adjusters.single())

        // A late report from the replaced source must not count for the new one.
        val next = adjusters.startSource()
        adjusters.record(source, first)
        assertNull(adjusters.single())
        adjusters.record(next, second)
        assertTrue(adjusters.single() === second)
    }

    // ---------- PTS parsing & 33-bit wrap math ----------

    @Test
    fun `MpegTsPtsParser extracts 33-bit PTS across adaptation fields, junk bytes, and stops early`() {
        val ptsSamples = listOf(0L, 90_000L, 123_456_789L, PTS_MODULO - 1L, PTS_MODULO - 90_000L)
        for (expectedPts in ptsSamples) {
            val stream = ByteArray(10 + 188 * 4 + 64 * 1024)
            // Leading non-sync junk (10 bytes), then a null packet, then a PAT, then a video PES with adaptation field,
            // followed by 64 KB of trailing data that the parser must stop before reading.
            val nullOffset = 10
            stream[nullOffset] = 0x47
            stream[nullOffset + 1] = 0x1F
            stream[nullOffset + 2] = 0xFF.toByte()
            stream[nullOffset + 3] = 0x10

            val patOffset = nullOffset + 188
            stream[patOffset] = 0x47
            stream[patOffset + 1] = 0x40 // PUSI on PID 0 (PAT)
            stream[patOffset + 2] = 0x00
            stream[patOffset + 3] = 0x10

            val videoOffset = patOffset + 188
            writeTsPesPacket(stream, videoOffset, pid = 0x0100, streamId = 0xE0, pts90k = expectedPts, adaptationBytes = 7)

            val trailingOffset = videoOffset + 188
            stream[trailingOffset] = 0x47

            val counting = CountingInputStream(ByteArrayInputStream(stream))
            val parsed = MpegTsPtsParser.findFirstPts90k(counting)
            assertEquals("PTS $expectedPts", expectedPts, parsed)
            assertTrue("stopped before draining trailing segment", counting.bytesRead <= 188 * 32)
        }
    }

    @Test
    fun `MpegTsPtsParser reads audio-only and PTS+DTS packets`() {
        val audio = ByteArray(188)
        writeTsPesPacket(audio, 0, pid = 0x0101, streamId = 0xC0, pts90k = 123_456_789L)
        assertEquals("a single packet is a whole segment", 123_456_789L, MpegTsPtsParser.findFirstPts90k(ByteArrayInputStream(audio)))

        val video = ByteArray(188 * 2)
        writeTsPesPacket(video, 0, pid = 0x0100, streamId = 0xE0, pts90k = PTS_MODULO - 1L, dts90k = 5_000L)
        video[188] = 0x47
        assertEquals(PTS_MODULO - 1L, MpegTsPtsParser.findFirstPts90k(ByteArrayInputStream(video)))
    }

    @Test
    fun `MpegTsPtsParser checks the next sync byte when a read ends on a packet boundary`() {
        // Bytes that look like a packet, then the real alignment 200 bytes in.
        val stream = ByteArray(200 + 188 * 3)
        writeTsPesPacket(stream, 0, pid = 0x0100, streamId = 0xE0, pts90k = 1L)
        writeTsPesPacket(stream, 200, pid = 0x0100, streamId = 0xE0, pts90k = 777_000L)
        stream[200 + 188] = 0x47
        stream[200 + 188 * 2] = 0x47
        for (chunk in listOf(1, 7, 188, 189, stream.size)) {
            val parsed = MpegTsPtsParser.findFirstPts90k(CountingInputStream(ByteArrayInputStream(stream), maxPerRead = chunk))
            assertEquals("reads of $chunk bytes", 777_000L, parsed)
        }
    }

    @Test
    fun `33-bit PTS wrap difference and microsecond conversion stay exact across rollover`() {
        val beforeWrap = PTS_MODULO - 90_000L // 1 s before wrap
        val afterWrap = 180_000L // 2 s after wrap

        assertEquals(270_000L, signedPtsDiff90k(beforeWrap, afterWrap))
        assertEquals(3_000L, pts90kToMs(signedPtsDiff90k(beforeWrap, afterWrap)))
        assertEquals(-270_000L, signedPtsDiff90k(afterWrap, beforeWrap))
        assertEquals(-3_000L, pts90kToMs(signedPtsDiff90k(afterWrap, beforeWrap)))

        // Unwrapped microsecond value 2s past 2^33 wraps cleanly back to 180_000 ticks.
        val moduloUs = (PTS_MODULO * 100L) / 9L
        val wrapped = usToPts90kMod33(moduloUs + 2_000_000L)
        assertTrue(kotlin.math.abs(signedPtsDiff90k(180_000L, wrapped)) <= 1L)
    }

    // ---------- API paths, handover body, and availability holder ----------

    @Test
    fun `API sends replaces body, pauses and resumes at the session base, and holder exposes livePauseSeconds`() =
        runTest {
            assertEquals(
                "https://silo.example/livetv/hls/tok.abc",
                LiveTvApi.hlsSessionBaseUrl("https://silo.example/livetv/hls/tok.abc/index.m3u8?x=1"),
            )
            assertEquals(
                "tok.abc-123",
                LiveTvApi.extractTsStreamToken("https://silo.example/livetv/stream/tok.abc-123.ts?a=1"),
            )
            assertNull(LiveTvApi.extractTsStreamToken("https://silo.example/livetv/hls/tok/index.m3u8"))

            val requests = mutableListOf<Pair<HttpRequestData, String>>()
            val client =
                HttpClient(
                    MockEngine(
                        MockEngineConfig().apply {
                            dispatcher = StandardTestDispatcher(testScheduler)
                            addHandler { req ->
                                val body = (req.body as? TextContent)?.text.orEmpty()
                                requests += req to body
                                when {
                                    req.url.encodedPath == "/livetv/api/v1/streams/101" ->
                                        respond(
                                            """{"url":"https://silo.example/livetv/hls/hlstok/index.m3u8","expiresAt":"2026-12-25T12:00:00Z","variant":"p720_60"}""",
                                            HttpStatusCode.OK,
                                            headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                        )
                                    else -> respond("", HttpStatusCode.NoContent)
                                }
                            }
                        },
                    ),
                ) {
                    install(ContentNegotiation) { json(LiveTvJson) }
                    install(HttpTimeout)
                }

            try {
                val api =
                    LiveTvApi(
                        httpClient = client,
                        sessionProvider = StaticSessionProvider("silo-tok"),
                        baseUrlProvider = { "https://silo.example/livetv" },
                    )

                val issued = api.stream(channelId = 101, variant = "p720_60", hls = true, replaces = "tstok")
                assertTrue(issued is GatewayResult.Success)
                val hlsUrl = (issued as GatewayResult.Success).data.url
                assertTrue(api.pauseHlsSession(hlsUrl) is GatewayResult.Success)
                assertTrue(api.resumeHlsSession(hlsUrl) is GatewayResult.Success)
                api.endHlsSession(hlsUrl)

                assertEquals(4, requests.size)
                assertEquals(HttpMethod.Post, requests[0].first.method)
                assertEquals("hls", requests[0].first.url.parameters["format"])
                assertEquals("p720_60", requests[0].first.url.parameters["variant"])
                assertEquals("""{"replaces":"tstok"}""", requests[0].second)

                assertEquals(HttpMethod.Post, requests[1].first.method)
                assertEquals("/livetv/hls/hlstok/pause", requests[1].first.url.encodedPath)

                assertEquals(HttpMethod.Post, requests[2].first.method)
                assertEquals("/livetv/hls/hlstok/resume", requests[2].first.url.encodedPath)

                assertEquals(HttpMethod.Delete, requests[3].first.method)
                assertEquals("/livetv/hls/hlstok/index.m3u8", requests[3].first.url.encodedPath)
            } finally {
                client.close()
            }

            // LiveTvAvailabilityHolder exposes livePauseSeconds alongside features.
            val holder = LiveTvAvailabilityHolder()
            assertNull(holder.livePauseSeconds.value)
            holder.update(
                LiveTvAvailability.Enabled(
                    gatewayBaseUrl = "https://silo.example/livetv",
                    info = GatewayInfoDto(
                        version = "1.0.0",
                        features = listOf(GatewayFeatureNames.LIVE_PAUSE, GatewayFeatureNames.STREAM_HLS),
                        livePauseSeconds = 1800,
                    ),
                    me = MeDto(
                        enabled = true,
                        backendId = "boxd",
                        streamLimit = 2,
                        features = listOf(GatewayFeatureNames.LIVE_PAUSE),
                        livePauseSeconds = 1800,
                    ),
                ),
            )
            assertEquals(1800, holder.livePauseSeconds.value)
            assertTrue(holder.hasFeature(GatewayFeatureNames.LIVE_PAUSE))
            assertTrue(holder.hasFeature(GatewayFeatureNames.STREAM_HLS))

            holder.clear()
            assertNull(holder.livePauseSeconds.value)
        }

    // ---------- Helpers ----------

    private suspend fun kotlinx.coroutines.test.TestScope.collectingEvents(
        controller: LivePlayerController,
        block: suspend (List<LiveTimeshiftEvent>) -> Unit,
    ) {
        val events = mutableListOf<LiveTimeshiftEvent>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { controller.timeshiftEvents.collect { events += it } }
        try {
            block(events)
        } finally {
            collector.cancel()
        }
    }

    private fun pauseIntoHls(
        controller: LivePlayerController,
        alreadyPlaying: Boolean = false,
        initialWindowPosMs: Long = 10_000L,
        windowDurationMs: Long = 20_000L,
        windowStartInPeriodMs: Long = 50_000L,
        rawPts90k: Long = 9_000_000L,
    ) {
        if (!alreadyPlaying) {
            controller.tune(CHANNEL)
            engine.playing()
        }
        engine.snapshot = LivePlaybackSnapshot(windowPositionMs = 20_000L, rawPts90k = rawPts90k)
        val segCount = (windowDurationMs / 2_000L).toInt().coerceAtLeast(2)
        gateway.playlists.addLast(LiveTimeshiftPlaylistResult.Success(playlistWithSegments(segCount, 2.0)))
        gateway.firstSegmentPts90k = ((rawPts90k - initialWindowPosMs * 90L) % PTS_MODULO + PTS_MODULO) % PTS_MODULO

        controller.pauseLive()
        engine.snapshot =
            LivePlaybackSnapshot(
                windowPositionMs = initialWindowPosMs,
                windowDurationMs = windowDurationMs,
                windowStartInPeriodMs = windowStartInPeriodMs,
                rawPts90k = rawPts90k,
            )
        engine.ready()
    }

    private fun playlistWithSegments(
        count: Int,
        durationSec: Double,
    ): String =
        buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            repeat(count) { i ->
                appendLine("#EXTINF:$durationSec,")
                appendLine("seg$i.ts")
            }
        }

    private fun writeTsPesPacket(
        buf: ByteArray,
        offset: Int,
        pid: Int,
        streamId: Int,
        pts90k: Long,
        adaptationBytes: Int = 0,
        dts90k: Long? = null,
    ) {
        buf[offset] = 0x47
        buf[offset + 1] = (0x40 or ((pid ushr 8) and 0x1F)).toByte()
        buf[offset + 2] = (pid and 0xFF).toByte()
        var pos = offset + 4
        if (adaptationBytes > 0) {
            buf[offset + 3] = 0x30 // adaptation + payload
            buf[pos] = adaptationBytes.toByte()
            pos += 1 + adaptationBytes
        } else {
            buf[offset + 3] = 0x10 // payload only
        }
        buf[pos] = 0x00
        buf[pos + 1] = 0x00
        buf[pos + 2] = 0x01
        buf[pos + 3] = streamId.toByte()
        buf[pos + 4] = 0x00
        buf[pos + 5] = 0x00
        buf[pos + 6] = 0x80.toByte()
        buf[pos + 7] = (if (dts90k == null) 0x80 else 0xC0).toByte() // PTS, or PTS and DTS present
        buf[pos + 8] = if (dts90k == null) 0x05 else 0x0A
        writeTimestamp(buf, pos + 9, prefix = if (dts90k == null) 0x2 else 0x3, ticks = pts90k)
        if (dts90k != null) writeTimestamp(buf, pos + 14, prefix = 0x1, ticks = dts90k)
    }

    private fun writeTimestamp(
        buf: ByteArray,
        at: Int,
        prefix: Int,
        ticks: Long,
    ) {
        buf[at] = ((prefix shl 4) or 0x01 or (((ticks ushr 30) and 0x07).toInt() shl 1)).toByte()
        buf[at + 1] = ((ticks ushr 22) and 0xFF).toByte()
        buf[at + 2] = (0x01 or (((ticks ushr 15) and 0x7F).toInt() shl 1)).toByte()
        buf[at + 3] = ((ticks ushr 7) and 0xFF).toByte()
        buf[at + 4] = (0x01 or ((ticks and 0x7F).toInt() shl 1)).toByte()
    }

    private fun withController(
        gateway: LiveTimeshiftGateway? = this.gateway,
        block: suspend kotlinx.coroutines.test.TestScope.(LivePlayerController) -> Unit,
    ) = runTest {
        val job = Job()
        val scope = CoroutineScope(job + UnconfinedTestDispatcher(testScheduler))
        val controller =
            LivePlayerController(
                streamSource = streamSource,
                engine = engine,
                scope = scope,
                profileGate = profileGate,
                clock = clock,
                delay = waits,
                timeshiftGateway = gateway,
                cleanupScope = scope,
            )
        try {
            block(controller)
        } finally {
            job.cancel()
        }
    }

    private companion object {
        const val LIMIT_MS: Long = 60_000L

        /** A tenth of the limit, which is under the 30 s cap here. */
        const val OLDEST_START_MS: Long = 6_000L
        const val HLS_URL: String = "https://gateway.test/hls/hls-tok/index.m3u8"
        val CHANNEL: LiveChannel = LiveChannel(7001, "ESPN")
        val CHANNEL_B: LiveChannel = LiveChannel(7002, "FOX")
        val DISCONTINUITY_PLAYLIST: String =
            """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:10
            #EXTINF:4.0,
            seg1.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:4.0,
            seg2.ts
            #EXTINF:4.0,
            seg3.ts
            """.trimIndent()
    }

    private class CountingInputStream(
        private val inner: InputStream,
        private val maxPerRead: Int = Int.MAX_VALUE,
    ) : InputStream() {
        var bytesRead: Int = 0
            private set

        override fun read(): Int {
            val b = inner.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = inner.read(b, off, minOf(len, maxPerRead))
            if (n > 0) bytesRead += n
            return n
        }
    }

    /** A request that hangs until it is cancelled, as a blocking OkHttp call does. */
    private class BlockingCall(
        unused: Call = OkHttpClient().newCall(Request.Builder().url(HLS_URL).build()),
    ) : Call by unused {
        val executing = CountDownLatch(1)
        private val cancelled = CountDownLatch(1)

        @Volatile
        var finished: Boolean = false
            private set

        override fun execute(): Response {
            executing.countDown()
            cancelled.await(10, TimeUnit.SECONDS)
            finished = true
            throw IOException("Canceled")
        }

        override fun cancel() = cancelled.countDown()

        override fun isCanceled(): Boolean = cancelled.count == 0L

        override fun isExecuted(): Boolean = executing.count == 0L

        override fun enqueue(responseCallback: Callback) = error("unused")

        override fun timeout(): Timeout = Timeout.NONE

        override fun clone(): Call = BlockingCall()
    }

    private class StaticSessionProvider(
        private val token: String,
    ) : SiloSessionProvider {
        private val urlFlow = MutableStateFlow<String?>("https://silo.example")
        override val activeServerUrl: Flow<String?> = urlFlow
        override val sessionSignals: Flow<String?> = urlFlow
        override fun currentServerUrl(): String? = urlFlow.value
        override suspend fun currentAccessToken(): String = token
        override suspend fun refreshAccessToken(failedToken: String?): String = token
    }

    private data class RecordedSwap(
        val url: String,
        val startPositionMs: Long,
        val playWhenReady: Boolean,
    )

    private class FakeTimeshiftEngine : LivePlayerEngine {
        override val player: Player? = null
        val preferredVariants = mutableMapOf<Int, String>()
        val forgotten = mutableListOf<Int>()
        var snapshot: LivePlaybackSnapshot = LivePlaybackSnapshot(windowPositionMs = 0L)
        val calls = mutableListOf<String>()
        val prepared = mutableListOf<String>()
        val swaps = mutableListOf<RecordedSwap>()
        val seeks = mutableListOf<Long>()
        val selectedAudioIds = mutableListOf<String>()
        val selectedTextIds = mutableListOf<String>()
        var autoAudioCalls: Int = 0
        var fallbackClears: Int = 0
        var streamInfoClears: Int = 0
        var onCall: ((String) -> Unit)? = null

        override fun preferredVariant(channelId: Int): String = preferredVariants[channelId] ?: StreamVariants.SOURCE

        override fun forgetVariant(channelId: Int) {
            forgotten += channelId
            preferredVariants.remove(channelId)
        }

        override fun clearSoundEffectsFallback() {
            fallbackClears++
        }

        val lastSwapStartPositionMs: Long?
            get() = swaps.lastOrNull()?.startPositionMs

        val lastSwapPlayWhenReady: Boolean?
            get() = swaps.lastOrNull()?.playWhenReady

        private var listener: LivePlayerEngine.Listener? = null

        private fun record(name: String) {
            calls += name
            onCall?.invoke(name)
        }

        override fun prepare(url: String) {
            record("prepare")
            prepared += url
        }

        override fun play() {
            record("play")
        }

        override fun pause() {
            record("pause")
        }

        override fun seekTo(positionMs: Long) {
            record("seekTo")
            seeks += positionMs
            val movedTicks = (positionMs - snapshot.windowPositionMs) * 90L
            snapshot =
                snapshot.copy(
                    windowPositionMs = positionMs,
                    rawPts90k = snapshot.rawPts90k?.let { it + movedTicks },
                )
        }

        override fun swapToTimeshiftHls(
            url: String,
            startPositionMs: Long,
            playWhenReady: Boolean,
        ) {
            record("swapToTimeshiftHls")
            swaps += RecordedSwap(url, startPositionMs, playWhenReady)
        }

        override fun playbackSnapshot(): LivePlaybackSnapshot = snapshot

        override fun selectAudioTrack(id: String) {
            selectedAudioIds += id
        }

        override fun selectAutoAudio() {
            autoAudioCalls++
        }

        override fun selectTextTrack(id: String) {
            selectedTextIds += id
        }

        override fun clearStreamInfo() {
            streamInfoClears++
        }

        override fun stop() {
            record("stop")
        }

        override fun clearMediaItems() {
            record("clearMediaItems")
        }

        override fun release() {
            record("release")
        }

        override fun addListener(listener: LivePlayerEngine.Listener) {
            this.listener = listener
        }

        override fun removeListener(listener: LivePlayerEngine.Listener) {
            if (this.listener === listener) this.listener = null
        }

        fun ready() = listener?.onReady()

        fun playing() = listener?.onPlaying()

        fun ended() = listener?.onEnded()

        fun error(failure: LiveFailure) = listener?.onError(failure)

        fun videoStalled() = listener?.onVideoStalled()

        fun videoDecoderPutBack() = listener?.onVideoDecoderPutBack()

        fun soundEffectsSetAside() = listener?.onSoundEffectsSetAside()

        fun videoOverloaded(stalled: Boolean = false) = listener?.onVideoOverloaded(stalled)

        fun externalPauseRequested() = listener?.onExternalPauseRequested()

        fun emitAudioTracks(tracks: List<LiveAudioTrack>) = listener?.onAudioTracksChanged(tracks)

        fun emitTextTracks(tracks: List<LiveTextTrack>) = listener?.onTextTracksChanged(tracks)

        fun emitStreamInfo(info: LiveStreamInfo?) = listener?.onStreamInfoChanged(info)
    }

    private class FakeTimeshiftStreamSource : LiveStreamSource {
        val requested = mutableListOf<Int>()
        val requestedVariants = mutableListOf<String>()

        override suspend fun issue(channelId: Int): LiveStreamIssue {
            requested += channelId
            requestedVariants += StreamVariants.SOURCE
            return LiveStreamIssue.Issued("https://gateway.test/stream/tok-${requested.size}.ts")
        }

        override suspend fun issueVariant(
            channelId: Int,
            variant: String,
        ): LiveStreamIssue {
            requested += channelId
            requestedVariants += variant
            return LiveStreamIssue.Issued("https://gateway.test/stream/tok-${requested.size}.ts", variant = variant)
        }
    }

    private class FakeTimeshiftGateway : LiveTimeshiftGateway {
        override var isAvailable: Boolean = true
        override var limitMs: Long = LIMIT_MS

        var nextIssueResult: LiveStreamIssue? = null
        val playlists = ArrayDeque<LiveTimeshiftPlaylistResult>()
        var firstSegmentPts90k: Long? = 0L
        var pauseSucceeds: Boolean = true
        var issueGate: CompletableDeferred<Unit>? = null
        var playlistGate: CompletableDeferred<Unit>? = null

        /** How long a cancelled playlist GET takes to really end. */
        var playlistTeardown: CompletableDeferred<Unit>? = null
        var endSessionGate: CompletableDeferred<Unit>? = null
        var endSessionCancelled: Boolean = false

        /** While true, each pause and resume call waits in [openControls] for the test to answer it. */
        var holdControls: Boolean = false
        val openControls = mutableListOf<CompletableDeferred<Unit>>()

        /** What the server would believe: the pause or resume it finished handling last. */
        var serverPaused: Boolean? = null

        var issueCalls: Int = 0
        var playlistCalls: Int = 0
        val probedUrls = mutableListOf<String>()
        var pauseCalls: Int = 0
        var resumeCalls: Int = 0
        var lastReplacesToken: String? = null
        var lastIssuedVariant: String? = null
        val endedUrls = mutableListOf<String>()
        var onCall: ((String) -> Unit)? = null

        override suspend fun issueHls(
            channelId: Int,
            variant: String,
            replacesToken: String?,
        ): LiveStreamIssue {
            issueCalls++
            lastReplacesToken = replacesToken
            lastIssuedVariant = variant
            onCall?.invoke("issueHls")
            issueGate?.await()
            return nextIssueResult?.also { nextIssueResult = null }
                ?: LiveStreamIssue.Issued(HLS_URL, variant = variant)
        }

        override suspend fun fetchPlaylist(playlistUrl: String): LiveTimeshiftPlaylistResult {
            playlistCalls++
            onCall?.invoke("fetchPlaylist")
            try {
                playlistGate?.await()
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { playlistTeardown?.await() }
                throw cancelled
            }
            return if (playlists.isNotEmpty()) {
                playlists.removeFirst()
            } else {
                LiveTimeshiftPlaylistResult.TransientError
            }
        }

        override suspend fun probeFirstSegmentPts90k(segmentUrl: String): Long? {
            probedUrls += segmentUrl
            onCall?.invoke("probePts")
            return firstSegmentPts90k
        }

        override suspend fun pauseSession(sessionUrl: String): Boolean {
            pauseCalls++
            onCall?.invoke("pauseSession")
            return control(paused = true, succeeds = pauseSucceeds)
        }

        override suspend fun resumeSession(sessionUrl: String): Boolean {
            resumeCalls++
            onCall?.invoke("resumeSession")
            return control(paused = false, succeeds = true)
        }

        private suspend fun control(
            paused: Boolean,
            succeeds: Boolean,
        ): Boolean {
            if (holdControls) CompletableDeferred<Unit>().also { openControls += it }.await()
            if (succeeds) serverPaused = paused
            return succeeds
        }

        override suspend fun endSession(sessionUrl: String) {
            endedUrls += sessionUrl
            onCall?.invoke("endSession")
            val gate = endSessionGate ?: return
            try {
                gate.await()
            } catch (cancelled: CancellationException) {
                endSessionCancelled = true
                throw cancelled
            }
        }
    }

    private class FakeTimeshiftClock : LiveClock {
        var now: Long = 0L
        override fun elapsedMs(): Long = now
    }

    private class FakeTimeshiftDelay : LiveDelay {
        val recorded = mutableListOf<Long>()
        private val pending = mutableListOf<Continuation<Unit>>()

        override suspend fun await(ms: Long) {
            recorded += ms
            suspendCancellableCoroutine { continuation ->
                pending += continuation
                continuation.invokeOnCancellation { pending.remove(continuation) }
            }
        }

        fun releaseAll() {
            val waiting = pending.toList()
            pending.clear()
            waiting.forEach { it.resume(Unit) }
        }
    }
}
