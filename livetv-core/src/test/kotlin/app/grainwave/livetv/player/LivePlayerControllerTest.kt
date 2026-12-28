// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The controller's state machine, driven through a fake engine and a fake stream
 * source so it runs on the JVM with no Android, no Media3 player and no real wait.
 *
 * The plan allows Media3's `TestExoPlayerBuilder` when the test-utils artifact is
 * available; it is in the version catalog but not declared by
 * `livetv-core/build.gradle.kts`, and `TestExoPlayerBuilder` also needs Robolectric,
 * which this module does not use. The fake engine therefore stands in for the player
 * and the assertions are on the controller's decisions (state, issued URLs, engine
 * calls, waits), which is where every branch of the policy actually lives.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LivePlayerControllerTest {
    private val engine = FakeLivePlayerEngine()
    private val streamSource = FakeLiveStreamSource()
    private val clock = FakeLiveClock()
    private val waits = FakeLiveDelay()
    private val profileGate = FakeLiveTvProfileGate()
    private val perfMarks = mutableListOf<Pair<String, Int?>>()

    @After
    fun tearDown() {
        LivePerf.resetForTest()
    }

    @Test
    fun `tune issues a url, prepares it and reports tuning then playing`() =
        withController { controller ->
            collectPerfMarks()

            controller.tune(CHANNEL_ONE)

            assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
            assertEquals(listOf(CHANNEL_ONE), streamSource.requested)
            assertEquals(listOf("$URL_PREFIX$CHANNEL_ONE-1.ts"), engine.prepared)

            engine.playing()

            assertEquals(LiveState.Playing(CHANNEL), controller.state.value)
            assertEquals(listOf(LivePerf.TUNE_START, LivePerf.FIRST_FRAME), perfMarks.map { it.first })
            assertEquals(listOf(CHANNEL_ONE, CHANNEL_ONE), perfMarks.map { it.second })
        }

    @Test
    fun `a video stall re-issues the stream after a short pause, at most three times per tune`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            engine.playing()

            repeat(3) {
                engine.videoStalled()
                assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
                waits.releaseAll()
            }
            assertEquals(4, streamSource.requested.size)
            assertEquals(4, engine.prepared.size)

            engine.videoStalled()
            waits.releaseAll()

            assertEquals(4, streamSource.requested.size)
        }

    @Test
    fun `a decoder put back opens the same version again, while step-downs are locked and stall recoveries spent`() =
        withController { controller ->
            engine.preferredVariants[CHANNEL_ONE] = StreamVariants.P720_60
            controller.tune(CHANNEL_ONE)
            controller.playFullQuality()
            waits.releaseAll()
            repeat(3) {
                engine.videoStalled()
                waits.releaseAll()
            }
            engine.playing()
            val issued = streamSource.requested.size

            engine.videoDecoderPutBack()
            assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
            waits.releaseAll()

            assertEquals(issued + 1, streamSource.requested.size)
            assertEquals("source", streamSource.requestedVariants.last())
            assertFalse(controller.lighterVersion.value)

            controller.playRecording("Game", "https://example.invalid/rec.ts", hls = false)
            engine.videoDecoderPutBack()
            waits.releaseAll()
            assertEquals(issued + 1, streamSource.requested.size)
        }

    @Test
    fun `stall, retry, other decoder, put back and step-downs all fit in one tune, which then stops trying`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            repeat(2) {
                engine.videoStalled()
                waits.releaseAll()
            }
            engine.videoDecoderPutBack()
            waits.releaseAll()
            repeat(10) {
                engine.videoOverloaded(stalled = true)
                waits.releaseAll()
            }

            // The last one is the stall recovery that was left, once no lighter version was.
            assertEquals(
                listOf("source", "source", "source", "source", "p720_60", "p720_30", "p720_30"),
                streamSource.requestedVariants,
            )
        }

    @Test
    fun `only a tune by the viewer counts as a new channel, and only full quality gives set-aside decoders another chance`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            engine.videoStalled()
            waits.releaseAll()
            engine.videoOverloaded()
            waits.releaseAll()
            assertEquals(listOf(CHANNEL_ONE), engine.tunedChannels)
            assertEquals(0, engine.setAsideRetries)

            controller.playFullQuality()
            waits.releaseAll()
            assertEquals(1, engine.setAsideRetries)
            assertEquals(listOf(CHANNEL_ONE), engine.tunedChannels)

            controller.tune(CHANNEL_B)
            assertEquals(listOf(CHANNEL_ONE, CHANNEL_TWO), engine.tunedChannels)
            assertEquals(1, engine.setAsideRetries)
        }

    @Test
    fun `an overloaded decoder steps down one version at a time and remembers it only once steady`() =
        withController { controller ->
            assertFalse(controller.lighterVersion.value)
            controller.tune(CHANNEL_ONE)
            engine.playing()
            assertFalse(controller.lighterVersion.value)

            engine.videoOverloaded()
            assertTrue(controller.lighterVersion.value)
            waits.releaseAll()
            assertEquals(listOf("source", "p720_60"), streamSource.requestedVariants)
            assertEquals(emptyList<Pair<Int, String>>(), engine.remembered)

            engine.videoSteady()
            assertEquals(listOf(CHANNEL_ONE to "p720_60"), engine.remembered)

            engine.videoOverloaded()
            waits.releaseAll()
            assertEquals(listOf("source", "p720_60", "p720_30"), streamSource.requestedVariants)
            assertTrue(controller.lighterVersion.value)

            engine.videoOverloaded()
            waits.releaseAll()
            assertEquals(3, streamSource.requestedVariants.size)
        }

    @Test
    fun `a remembered version applies only to its own channel, and an unconfirmed step is not remembered`() =
        withController { controller ->
            engine.preferredVariants[CHANNEL_ONE] = StreamVariants.P720_60

            controller.tune(CHANNEL_ONE)
            assertEquals(listOf("p720_60"), streamSource.requestedVariants)
            assertTrue(controller.lighterVersion.value)

            engine.videoOverloaded()
            waits.releaseAll()
            controller.tune(CHANNEL_B)
            assertFalse(controller.lighterVersion.value)
            assertEquals(listOf("p720_60", "p720_30", "source"), streamSource.requestedVariants)
            engine.videoSteady()

            assertEquals(emptyList<Pair<Int, String>>(), engine.remembered)
        }

    @Test
    fun `steady video gives the stall recoveries back within the same tune`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            engine.playing()
            repeat(6) {
                engine.videoStalled()
                waits.releaseAll()
                engine.playing()
                engine.videoSteady()
            }

            assertEquals(7, streamSource.requested.size)
        }

    @Test
    fun `a stream limit right after the player reopened the channel is waited out, a later one is final`() =
        withController { controller ->
            val limit = LiveFailure(LiveFailureKind.STREAM_LIMIT, reason = "user_limit_reached", status = 429)
            controller.tune(CHANNEL_ONE)
            engine.playing()
            engine.videoStalled()
            waits.releaseAll()

            clock.now = 5_000L
            engine.error(limit)
            assertTrue(controller.state.value is LiveState.Retrying)
            waits.releaseAll()
            assertEquals(3, streamSource.requested.size)

            clock.now = 20_000L
            engine.error(limit)
            assertEquals(
                LiveState.Error(CHANNEL, LiveErrorKind.StreamLimit("user_limit_reached")),
                controller.state.value,
            )
        }

    @Test
    fun `a gateway with no lower-rate version is not asked again`() =
        withController { controller ->
            streamSource.supportsVariants = false
            controller.tune(CHANNEL_ONE)
            engine.playing()

            engine.videoOverloaded()
            waits.releaseAll()
            assertFalse(controller.lighterVersion.value)
            engine.videoOverloaded()
            waits.releaseAll()

            assertEquals(listOf("source", "p720_60"), streamSource.requestedVariants)
            engine.videoSteady()
            assertEquals(emptyList<Pair<Int, String>>(), engine.remembered)
        }

    @Test
    fun `playFullQuality from live forgets saved variant, carries explicit tracks, locks drop-rate step-downs and clears on stall or tune`() =
        withController { controller ->
            // No-op when idle or already on source.
            controller.playFullQuality()
            assertTrue(streamSource.requested.isEmpty())

            controller.tune(CHANNEL_ONE)
            engine.playing()
            controller.playFullQuality()
            assertEquals(1, streamSource.requested.size)
            assertTrue(engine.forgotten.isEmpty())

            // Start on a remembered lighter version.
            engine.preferredVariants[CHANNEL_ONE] = StreamVariants.P720_60
            controller.tune(CHANNEL_ONE)
            engine.playing()
            assertTrue(controller.lighterVersion.value)
            assertEquals("p720_60", streamSource.requestedVariants.last())

            // Exhaust stall budget and set stream info, explicit audio, and subtitles.
            repeat(3) {
                engine.videoStalled()
                waits.releaseAll()
            }
            engine.playing()
            val info = LiveStreamInfo(width = 1280, height = 720, frameRate = 60f)
            engine.emitStreamInfo(info)
            assertEquals(info, controller.streamInfo.value)

            val eng = LiveAudioTrack("0:0", "English · Stereo · AAC", isSelected = true, language = "eng", mimeType = "audio/mp4a-latm", channelCount = 2)
            val spa = LiveAudioTrack("1:0", "Spanish · Stereo · AAC", isSelected = false, language = "spa", mimeType = "audio/mp4a-latm", channelCount = 2)
            val cc = LiveTextTrack("0:0", "English · CC1 · CEA-608", isSelected = false)
            engine.emitAudioTracks(listOf(eng, spa))
            engine.emitTextTracks(listOf(cc))
            controller.selectAudioTrack("1:0")
            engine.emitAudioTracks(listOf(eng.copy(isSelected = false), spa.copy(isSelected = true)))
            controller.selectTextTrack("0:0")
            engine.selectedAudioIds.clear()
            engine.selectedTextIds.clear()
            val fallbackClearsBefore = engine.fallbackClears
            val streamInfoClearsBefore = engine.streamInfoClears

            controller.playFullQuality()

            assertEquals(listOf(CHANNEL_ONE), engine.forgotten)
            assertFalse(controller.lighterVersion.value)
            assertNull(controller.streamInfo.value)
            assertEquals(fallbackClearsBefore + 1, engine.fallbackClears)
            assertEquals(streamInfoClearsBefore + 1, engine.streamInfoClears)
            assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
            // Short pause before issuing the source stream for one-stream accounts.
            assertEquals(750L, waits.recorded.last())
            val requestedBeforeRelease = streamSource.requested.size
            waits.releaseAll()
            assertEquals(requestedBeforeRelease + 1, streamSource.requested.size)
            assertEquals("source", streamSource.requestedVariants.last())

            // Full-quality tracks arrive with different IDs: explicit audio and subtitles carry over.
            val srcAc3 = LiveAudioTrack("0:0", "English · 5.1 · AC-3", isSelected = true, language = "eng", mimeType = "audio/ac3", channelCount = 6)
            val srcSpa = spa.copy(id = "2:0", isSelected = false)
            engine.emitAudioTracks(listOf(srcAc3, srcSpa))
            engine.emitTextTracks(listOf(cc.copy(id = "1:0", isSelected = false)))
            assertEquals(listOf("2:0"), engine.selectedAudioIds)
            assertEquals(listOf("1:0"), engine.selectedTextIds)
            engine.playing()

            // Fresh stall-recovery budget after playFullQuality.
            val reqBeforeStall = streamSource.requested.size
            engine.videoStalled()
            waits.releaseAll()
            assertEquals(reqBeforeStall + 1, streamSource.requested.size)
            engine.playing()

            // Drop-rate overload is ignored while locked.
            val reqBeforeDrop = streamSource.requested.size
            engine.videoOverloaded(stalled = false)
            waits.releaseAll()
            assertEquals(reqBeforeDrop, streamSource.requested.size)
            assertFalse(controller.lighterVersion.value)

            // A stalled (frozen picture) overload still steps down and clears the lock.
            engine.videoOverloaded(stalled = true)
            assertTrue(controller.lighterVersion.value)
            waits.releaseAll()
            assertEquals("p720_60", streamSource.requestedVariants.last())
            engine.playing()

            // With the lock cleared, a later drop-rate overload steps down again.
            engine.videoOverloaded(stalled = false)
            waits.releaseAll()
            assertEquals("p720_30", streamSource.requestedVariants.last())
            assertTrue(controller.lighterVersion.value)

            // playFullQuality re-locks; a new tune clears the lock so drop-rate overload works again.
            controller.playFullQuality()
            waits.releaseAll()
            assertFalse(controller.lighterVersion.value)
            controller.tune(CHANNEL_ONE)
            engine.playing()
            engine.videoOverloaded(stalled = false)
            waits.releaseAll()
            assertEquals("p720_60", streamSource.requestedVariants.last())
            assertTrue(controller.lighterVersion.value)

            // playRecording and stop clear lighterVersion (and playFullQuality is a no-op in recording/released).
            controller.playRecording("Game", "https://example.invalid/rec.ts", hls = false)
            assertFalse(controller.lighterVersion.value)
            val reqInRecording = streamSource.requested.size
            controller.playFullQuality()
            assertEquals(reqInRecording, streamSource.requested.size)

            engine.preferredVariants[CHANNEL_ONE] = StreamVariants.P720_60
            controller.tune(CHANNEL_ONE)
            assertTrue(controller.lighterVersion.value)
            controller.stop()
            assertFalse(controller.lighterVersion.value)

            controller.release()
            controller.playFullQuality()
            assertFalse(controller.lighterVersion.value)
        }

    @Test
    fun `playFullQuality with auto audio lets full quality pick its own default track`() =
        withController { controller ->
            engine.preferredVariants[CHANNEL_ONE] = StreamVariants.P720_60
            controller.tune(CHANNEL_ONE)
            engine.playing()
            val liteAac = LiveAudioTrack("0:0", "English · Stereo · AAC", isSelected = true, language = "eng", mimeType = "audio/mp4a-latm", channelCount = 2)
            engine.emitAudioTracks(listOf(liteAac))

            controller.playFullQuality()
            waits.releaseAll()

            val srcAc3 = LiveAudioTrack("0:0", "English · 5.1 · AC-3", isSelected = true, language = "eng", mimeType = "audio/ac3", channelCount = 6)
            val srcAac = liteAac.copy(id = "1:0", isSelected = false)
            engine.emitAudioTracks(listOf(srcAc3, srcAac))

            assertTrue("auto audio must not pin transcoded stereo track", engine.selectedAudioIds.isEmpty())
            assertTrue(controller.isAutoAudio.value)
        }

    @Test
    fun `a new tune gives the stall recovery budget back and a recording ignores a stall`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            repeat(3) {
                engine.videoStalled()
                waits.releaseAll()
            }

            controller.tune(CHANNEL_ONE)
            engine.videoStalled()
            waits.releaseAll()
            assertEquals(6, streamSource.requested.size)

            controller.playRecording("Game", "https://example.invalid/rec.ts", hls = false)
            engine.videoStalled()
            waits.releaseAll()
            assertEquals(6, streamSource.requested.size)
        }

    @Test
    fun `sound effects set aside open the stream again within the same tune, whatever stalls came before`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            assertEquals(listOf("stop", "clearFallback", "prepare"), engine.fallbackOrder)
            repeat(3) {
                engine.videoStalled()
                waits.releaseAll()
            }
            engine.playing()

            engine.soundEffectsSetAside()
            assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
            waits.releaseAll()

            assertEquals(5, streamSource.requested.size)
            assertEquals(5, engine.prepared.size)
            // Only the tune itself: clearing it here would decode the sound again, and fail again.
            assertEquals(1, engine.fallbackClears)

            engine.fallbackOrder.clear()
            engine.playing()
            engine.videoOverloaded()
            waits.releaseAll()
            assertEquals(listOf("stop", "clearFallback", "prepare"), engine.fallbackOrder)

            engine.fallbackOrder.clear()
            controller.tune(CHANNEL_B)
            assertEquals(listOf("stop", "clearFallback", "prepare"), engine.fallbackOrder)

            engine.fallbackOrder.clear()
            controller.playRecording("Game", "https://example.invalid/rec.ts", hls = false)
            assertEquals(listOf("stop", "clearFallback", "prepareRecording"), engine.fallbackOrder)
            engine.soundEffectsSetAside()
            waits.releaseAll()
            assertEquals(7, streamSource.requested.size)

            engine.fallbackOrder.clear()
            controller.stop()
            assertEquals(listOf("stop", "clearFallback"), engine.fallbackOrder)
        }

    @Test
    fun `io failure re-requests the url with the first backoff`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            val firstUrl = engine.prepared.single()

            engine.error(LiveFailure(LiveFailureKind.IO))

            assertEquals(LiveState.Retrying(CHANNEL, attempt = 1, maxAttempts = 5, delayMs = 0L), controller.state.value)
            assertEquals(listOf(0L), waits.recorded)
            assertTrue(engine.calls.contains("stop"))

            waits.releaseAll()

            assertEquals(2, streamSource.requested.size)
            assertNotEquals(firstUrl, engine.prepared.last())
            // A re-issued URL puts the controller back in Tuning until a frame arrives.
            assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
        }

    @Test
    fun `five io failures use the whole budget and the sixth fails the channel`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)

            repeat(5) {
                engine.error(LiveFailure(LiveFailureKind.IO))
                waits.releaseAll()
            }

            assertEquals(listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L), waits.recorded)
            assertEquals(6, streamSource.requested.size)

            engine.error(LiveFailure(LiveFailureKind.IO))

            assertEquals(LiveState.Error(CHANNEL, LiveErrorKind.UpstreamUnavailable), controller.state.value)
            assertEquals(6, streamSource.requested.size)
        }

    @Test
    fun `end of stream and behind live window retry like io failures`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)

            engine.ended()

            assertEquals(LiveState.Retrying(CHANNEL, 1, 5, 0L), controller.state.value)

            waits.releaseAll()
            clock.now = 500L

            engine.error(LiveFailure(LiveFailureKind.BEHIND_LIVE_WINDOW))

            assertEquals(LiveState.Retrying(CHANNEL, 2, 5, 1_000L), controller.state.value)
        }

    @Test
    fun `resuming playback restores the whole budget`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)

            repeat(3) {
                engine.error(LiveFailure(LiveFailureKind.IO))
                waits.releaseAll()
            }
            val waitsBeforePlayback = waits.recorded.size

            engine.playing()
            engine.error(LiveFailure(LiveFailureKind.IO))

            // Attempt 1 again, not attempt 4.
            assertEquals(LiveState.Retrying(CHANNEL, 1, 5, 0L), controller.state.value)
            assertEquals(waitsBeforePlayback + 1, waits.recorded.size)
        }

    @Test
    fun `401 re-requests the url once and then stops`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)

            engine.error(LiveFailure(LiveFailureKind.UNAUTHORIZED))
            waits.releaseAll()

            assertEquals(2, streamSource.requested.size)

            engine.error(LiveFailure(LiveFailureKind.UNAUTHORIZED))

            assertEquals(LiveState.Error(CHANNEL, LiveErrorKind.StreamUnauthorized), controller.state.value)
            assertEquals(2, streamSource.requested.size)
        }

    @Test
    fun `503 waits the retry after and reuses the same url`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            val url = engine.prepared.single()

            engine.error(LiveFailure(LiveFailureKind.UNAVAILABLE, retryAfterMs = 5_000L, status = 503))

            assertEquals(LiveState.Retrying(CHANNEL, 1, 3, 5_000L), controller.state.value)

            waits.releaseAll()

            assertEquals(1, streamSource.requested.size)
            assertEquals(url, engine.prepared.last())
            assertEquals(LiveState.Tuning(CHANNEL), controller.state.value)
        }

    @Test
    fun `503 without a hint waits three seconds and gives up after three`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)

            repeat(3) {
                engine.error(LiveFailure(LiveFailureKind.UNAVAILABLE, status = 503))
                waits.releaseAll()
            }

            assertEquals(listOf(3_000L, 3_000L, 3_000L), waits.recorded)

            engine.error(LiveFailure(LiveFailureKind.UNAVAILABLE, status = 503))

            assertEquals(LiveState.Error(CHANNEL, LiveErrorKind.UpstreamUnavailable), controller.state.value)
        }

    @Test
    fun `429 stops on the stream limit with the relay reason and no retry`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            val preparedBefore = engine.prepared.size

            engine.error(LiveFailure(LiveFailureKind.STREAM_LIMIT, reason = "user_limit_reached", status = 429))

            assertEquals(
                LiveState.Error(CHANNEL, LiveErrorKind.StreamLimit("user_limit_reached")),
                controller.state.value,
            )
            assertTrue(waits.recorded.isEmpty())
            assertEquals(preparedBefore, engine.prepared.size)
            assertEquals(1, streamSource.requested.size)
        }

    @Test
    fun `issuance rejected as not enabled surfaces the not-enabled error`() =
        withController(issueSequence = listOf(LiveStreamIssue.Rejected(403, "livetv_not_enabled"))) { controller ->
            controller.tune(CHANNEL_ONE)

            assertEquals(LiveState.Error(CHANNEL, LiveErrorKind.NotEnabled), controller.state.value)
            assertTrue(engine.prepared.isEmpty())
            assertTrue(waits.recorded.isEmpty())
        }

    @Test
    fun `issuance transport failure retries the url refresh`() =
        withController(issueSequence = listOf(LiveStreamIssue.TransportFailed)) { controller ->
            controller.tune(CHANNEL_ONE)

            assertEquals(LiveState.Retrying(CHANNEL, 1, 5, 0L), controller.state.value)

            waits.releaseAll()

            assertEquals(2, streamSource.requested.size)
            assertEquals(1, engine.prepared.size)
        }

    @Test
    fun `issuance 503 retries after three seconds`() =
        withController(issueSequence = listOf(LiveStreamIssue.Rejected(503, "catalog_unavailable"))) { controller ->
            controller.tune(CHANNEL_ONE)

            assertEquals(LiveState.Retrying(CHANNEL, 1, 3, 3_000L), controller.state.value)
        }

    @Test
    fun `switching channel stops and clears before the new url`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            val firstUrl = engine.prepared.single()
            engine.calls.clear()

            controller.tune(CHANNEL_B)

            assertEquals(listOf("stop", "clearMediaItems", "prepare", "play"), engine.calls)
            assertEquals(2, engine.prepared.size)
            assertNotEquals(firstUrl, engine.prepared.last())
            assertEquals(listOf(CHANNEL_ONE, CHANNEL_TWO), streamSource.requested)
        }

    @Test
    fun `a stale retry never prepares after a newer tune`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            engine.error(LiveFailure(LiveFailureKind.IO))
            val preparedBeforeSwitch = engine.prepared.size

            controller.tune(CHANNEL_B)

            // The retry for channel one is still parked in the delay; releasing it must
            // not issue or prepare anything for the channel that is no longer tuned.
            waits.releaseAll()

            assertEquals(listOf(CHANNEL_ONE, CHANNEL_TWO), streamSource.requested)
            assertEquals(preparedBeforeSwitch + 1, engine.prepared.size)
            assertEquals(LiveState.Tuning(CHANNEL_B), controller.state.value)
        }

    @Test
    fun `stop cancels the pending retry and clears the player`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)
            engine.error(LiveFailure(LiveFailureKind.IO))
            engine.calls.clear()

            controller.stop()

            assertEquals(LiveState.Idle, controller.state.value)
            assertEquals(listOf("stop", "clearMediaItems"), engine.calls)

            waits.releaseAll()

            assertEquals(1, streamSource.requested.size)
            assertEquals(1, engine.prepared.size)
        }

    @Test
    fun `release releases the engine and drops the player`() =
        withController { controller ->
            controller.tune(CHANNEL_ONE)

            controller.release()

            assertEquals(LiveState.Idle, controller.state.value)
            assertTrue(engine.calls.contains("release"))
            assertTrue(engine.released)
            assertNull(controller.player)

            // A released controller ignores further tunes.
            controller.tune(CHANNEL_TWO)

            assertEquals(LiveState.Idle, controller.state.value)
            assertEquals(listOf(CHANNEL_ONE), streamSource.requested)
        }

    @Test
    fun `rebuffering marks perf only while playing`() =
        withController { controller ->
            collectPerfMarks()
            controller.tune(CHANNEL_ONE)

            engine.rebuffering()
            engine.playing()
            engine.rebuffering()

            assertEquals(1, perfMarks.count { it.first == LivePerf.REBUFFER })
            assertEquals(LivePerf.REBUFFER, perfMarks.last().first)
        }

    @Test
    fun `recordingRefreshDelayMs schedules 60s before expiry or falls back to 240s`() {
        assertEquals(240_000L, recordingRefreshDelayMs(expiresAtMs = null, nowWallMs = 1_000L))
        assertEquals(240_000L, recordingRefreshDelayMs(expiresAtMs = 301_000L, nowWallMs = 1_000L))
        // remaining 61 s: one second of lead left, so the refresh waits exactly that.
        assertEquals(1_000L, recordingRefreshDelayMs(expiresAtMs = 62_000L, nowWallMs = 1_000L))
        // remaining 30 s is inside the 60 s lead: fall back to the 240 s floor, never 0 ms.
        assertEquals(240_000L, recordingRefreshDelayMs(expiresAtMs = 31_000L, nowWallMs = 1_000L))
        assertEquals(240_000L, recordingRefreshDelayMs(expiresAtMs = 46_000L, nowWallMs = 1_000L))
        assertEquals(240_000L, recordingRefreshDelayMs(expiresAtMs = 500L, nowWallMs = 1_000L))
    }

    @Test
    fun `playRecording proactively refreshes signed url 60s before expiry`() =
        withController { controller ->
            clock.now = 1_000L
            var refreshes = 0
            controller.playRecording(
                title = "Game",
                url = "https://gateway.test/rec/1",
                hls = true,
                expiresAtMs = 301_000L,
                refresh = {
                    refreshes++
                    RecordingPlayTarget(
                        url = "https://gateway.test/rec/refreshed-$refreshes",
                        hls = true,
                        expiresAtMs = 601_000L,
                    )
                },
            )

            assertEquals(listOf(240_000L), waits.recorded)
            assertEquals(0, refreshes)

            waits.releaseAll()

            assertEquals(1, refreshes)
            assertEquals(listOf("https://gateway.test/rec/refreshed-1"), engine.replaced)
            assertFalse(controller.recording.value?.failed == true)
            assertEquals(listOf(240_000L, 600_000L - 60_000L), waits.recorded)
        }

    @Test
    fun `playRecording refreshes reactively on 401 and 403 without failing`() =
        withController { controller ->
            var refreshes = 0
            controller.playRecording(
                title = "Game",
                url = "https://gateway.test/rec/1",
                hls = false,
                expiresAtMs = 300_000L,
                refresh = {
                    refreshes++
                    RecordingPlayTarget(
                        url = "https://gateway.test/rec/auth-$refreshes",
                        hls = false,
                        expiresAtMs = 600_000L,
                    )
                },
            )

            engine.error(LiveFailure(LiveFailureKind.UNAUTHORIZED, status = 401))
            assertEquals(listOf("https://gateway.test/rec/auth-1"), engine.replaced)
            assertFalse(controller.recording.value?.failed == true)

            engine.error(LiveFailure(LiveFailureKind.FORBIDDEN, status = 403))
            assertEquals(
                listOf("https://gateway.test/rec/auth-1", "https://gateway.test/rec/auth-2"),
                engine.replaced,
            )
            assertFalse(controller.recording.value?.failed == true)
        }

    @Test
    fun `playRecording surfaces error after 3 consecutive refresh failures`() =
        withController { controller ->
            var attempts = 0
            controller.playRecording(
                title = "Game",
                url = "https://gateway.test/rec/1",
                hls = true,
                expiresAtMs = 300_000L,
                refresh = {
                    attempts++
                    null
                },
            )

            engine.error(LiveFailure(LiveFailureKind.UNAUTHORIZED, status = 401))
            assertEquals(1, attempts)
            assertFalse(controller.recording.value?.failed == true)

            waits.releaseAll()
            assertEquals(2, attempts)
            assertFalse(controller.recording.value?.failed == true)

            waits.releaseAll()
            assertEquals(3, attempts)
            assertTrue(controller.recording.value?.failed == true)
        }

    @Test
    fun `stop cancels pending recording refresh`() =
        withController { controller ->
            var refreshes = 0
            controller.playRecording(
                title = "Game",
                url = "https://gateway.test/rec/1",
                hls = true,
                expiresAtMs = 300_000L,
                refresh = {
                    refreshes++
                    RecordingPlayTarget("https://gateway.test/rec/2", hls = true, expiresAtMs = 600_000L)
                },
            )

            controller.stop()
            waits.releaseAll()

            assertEquals(0, refreshes)
            assertTrue(engine.replaced.isEmpty())
            assertNull(controller.recording.value)
        }

    @Test
    fun `a blocked or unknown profile opens no channel and no recording`() =
        withController { controller ->
            for (access in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
                profileGate.access.value = access

                controller.tune(CHANNEL)
                assertEquals(LiveState.Error(CHANNEL, LiveErrorKind.NotEnabled), controller.state.value)

                controller.playRecording(title = "Game", url = "https://gateway.test/rec/1", hls = true)
                assertEquals(LiveState.Error(null, LiveErrorKind.NotEnabled), controller.state.value)
                assertNull(controller.recording.value)
            }

            assertTrue("no stream url is even requested", streamSource.requested.isEmpty())
            assertTrue(engine.prepared.isEmpty())
        }

    @Test
    fun `becoming blocked closes the playing channel and leaves no retry behind`() =
        withController { controller ->
            controller.tune(CHANNEL)
            engine.playing()
            engine.calls.clear()

            profileGate.access.value = LiveTvProfileAccess.Blocked

            assertEquals(listOf("stop", "clearMediaItems"), engine.calls)
            assertEquals(LiveState.Error(CHANNEL, LiveErrorKind.NotEnabled), controller.state.value)

            engine.error(LiveFailure(LiveFailureKind.IO))
            waits.releaseAll()
            assertEquals(1, engine.prepared.size)
        }

    @Test
    fun `becoming blocked closes the playing recording and its url refresh`() =
        withController { controller ->
            var refreshes = 0
            controller.playRecording(
                title = "Game",
                url = "https://gateway.test/rec/1",
                hls = true,
                expiresAtMs = 300_000L,
                refresh = {
                    refreshes++
                    RecordingPlayTarget("https://gateway.test/rec/2", hls = true, expiresAtMs = 600_000L)
                },
            )
            engine.calls.clear()

            profileGate.access.value = LiveTvProfileAccess.Blocked
            waits.releaseAll()

            assertEquals(listOf("stop", "clearMediaItems"), engine.calls)
            assertNull(controller.recording.value)
            assertEquals(0, refreshes)
        }

    private fun collectPerfMarks() {
        LivePerf.markMatcher = { name, channelId ->
            perfMarks += name to channelId
            true
        }
    }

    private fun withController(
        issueSequence: List<LiveStreamIssue> = emptyList(),
        block: suspend (LivePlayerController) -> Unit,
    ) = runTest {
        streamSource.issues.addAll(issueSequence)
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
            )
        try {
            block(controller)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `deprioritizeGoldfishDecoders moves emulator goldfish codecs behind software decoders`() {
        val ordered =
            deprioritizeGoldfishDecoders(
                listOf("c2.goldfish.h264.decoder", "c2.android.avc.decoder"),
            ) { it }

        assertEquals(listOf("c2.android.avc.decoder", "c2.goldfish.h264.decoder"), ordered)
    }

    @Test
    fun `deprioritizeGoldfishDecoders preserves order on hardware devices without goldfish codecs`() {
        val hardware = listOf("OMX.Nvidia.h264.decode", "c2.android.avc.decoder")

        assertEquals(hardware, deprioritizeGoldfishDecoders(hardware) { it })
    }

    @Test
    fun `deprioritizeGoldfishDecoders keeps goldfish when it is the only decoder`() {
        val onlyGoldfish = listOf("c2.goldfish.h264.decoder")

        assertEquals(onlyGoldfish, deprioritizeGoldfishDecoders(onlyGoldfish) { it })
    }

    @Test
    fun `liveMimeTypeFor selects HLS only when the url path ends in m3u8`() {
        assertEquals(MimeTypes.APPLICATION_M3U8, liveMimeTypeFor("https://host/live/master.m3u8"))
        assertEquals(MimeTypes.APPLICATION_M3U8, liveMimeTypeFor("https://host/live/master.M3U8"))
        assertEquals(MimeTypes.APPLICATION_M3U8, liveMimeTypeFor("https://host/live/master.m3u8?token=x"))
        assertEquals(MimeTypes.APPLICATION_M3U8, liveMimeTypeFor("https://host/live/master.m3u8#frag"))
        assertEquals(MimeTypes.VIDEO_MP2T, liveMimeTypeFor("https://host/live/12/stream.ts"))
        assertEquals(MimeTypes.VIDEO_MP2T, liveMimeTypeFor("http://host/live/12/stream"))
        assertEquals(MimeTypes.VIDEO_MP2T, liveMimeTypeFor("https://host/live/12/stream?format=m3u8"))
    }

    private companion object {
        const val CHANNEL_ONE: Int = 7001
        const val CHANNEL_TWO: Int = 7002
        val CHANNEL: LiveChannel = LiveChannel(CHANNEL_ONE)
        val CHANNEL_B: LiveChannel = LiveChannel(CHANNEL_TWO)
        const val URL_PREFIX: String = "https://gateway.test/stream/"
    }
}

/** Records the engine calls the controller makes and lets a test fire player events. */
private class FakeLivePlayerEngine : LivePlayerEngine {
    override val player: Player? = null
    val preferredVariants = mutableMapOf<Int, String>()
    val remembered = mutableListOf<Pair<Int, String>>()
    val forgotten = mutableListOf<Int>()

    override fun preferredVariant(channelId: Int): String = preferredVariants[channelId] ?: StreamVariants.SOURCE

    override fun rememberVariant(channelId: Int, variant: String) {
        remembered += channelId to variant
    }

    override fun forgetVariant(channelId: Int) {
        forgotten += channelId
        preferredVariants.remove(channelId)
    }

    val tunedChannels = mutableListOf<Int>()
    var setAsideRetries: Int = 0
        private set

    override fun onChannelTuned(channelId: Int) {
        tunedChannels += channelId
    }

    override fun retrySetAsideDecoders() {
        setAsideRetries++
    }

    val calls = mutableListOf<String>()
    val fallbackOrder = mutableListOf<String>()
    val prepared = mutableListOf<String>()
    val replaced = mutableListOf<String>()
    val selectedAudioIds = mutableListOf<String>()
    val selectedTextIds = mutableListOf<String>()
    var released: Boolean = false
        private set
    var fallbackClears: Int = 0
        private set
    var streamInfoClears: Int = 0
        private set

    private var listener: LivePlayerEngine.Listener? = null

    override fun clearSoundEffectsFallback() {
        fallbackClears++
        fallbackOrder += "clearFallback"
    }

    override fun clearStreamInfo() {
        streamInfoClears++
    }

    override fun selectAudioTrack(id: String) {
        selectedAudioIds += id
    }

    override fun selectTextTrack(id: String) {
        selectedTextIds += id
    }

    override fun prepare(url: String) {
        calls += "prepare"
        fallbackOrder += "prepare"
        prepared += url
    }

    override fun prepareRecording(url: String, hls: Boolean) {
        calls += "prepareRecording"
        fallbackOrder += "prepareRecording"
        prepared += url
    }

    override fun replaceRecording(
        url: String,
        hls: Boolean,
        positionMs: Long,
        playWhenReady: Boolean,
    ) {
        calls += "replaceRecording"
        replaced += url
    }

    override fun play() {
        calls += "play"
    }

    override fun stop() {
        calls += "stop"
        fallbackOrder += "stop"
    }

    override fun clearMediaItems() {
        calls += "clearMediaItems"
    }

    override fun release() {
        calls += "release"
        released = true
    }

    override fun addListener(listener: LivePlayerEngine.Listener) {
        this.listener = listener
    }

    override fun removeListener(listener: LivePlayerEngine.Listener) {
        if (this.listener === listener) this.listener = null
    }

    fun playing() {
        listener?.onPlaying()
    }

    fun rebuffering() {
        listener?.onRebuffering()
    }

    fun ended() {
        listener?.onEnded()
    }

    fun videoStalled() {
        listener?.onVideoStalled()
    }

    fun videoDecoderPutBack() {
        listener?.onVideoDecoderPutBack()
    }

    fun soundEffectsSetAside() {
        listener?.onSoundEffectsSetAside()
    }

    fun videoOverloaded(stalled: Boolean = false) {
        listener?.onVideoOverloaded(stalled)
    }

    fun videoSteady() {
        listener?.onVideoSteady()
    }

    fun emitAudioTracks(tracks: List<LiveAudioTrack>) {
        listener?.onAudioTracksChanged(tracks)
    }

    fun emitTextTracks(tracks: List<LiveTextTrack>) {
        listener?.onTextTracksChanged(tracks)
    }

    fun emitStreamInfo(info: LiveStreamInfo?) {
        listener?.onStreamInfoChanged(info)
    }

    fun error(failure: LiveFailure) {
        listener?.onError(failure)
    }
}

/**
 * Serves [issues] in order and then signs a fresh, unique URL per request, so a test
 * can prove the URL changed without ever looking at a real credential.
 */
private class FakeLiveStreamSource : LiveStreamSource {
    val requested = mutableListOf<Int>()
    val issues = mutableListOf<LiveStreamIssue>()
    val requestedVariants = mutableListOf<String>()
    var supportsVariants: Boolean = true

    override suspend fun issue(channelId: Int): LiveStreamIssue {
        requested += channelId
        requestedVariants += StreamVariants.SOURCE
        if (issues.isNotEmpty()) return issues.removeAt(0)
        return LiveStreamIssue.Issued("https://gateway.test/stream/$channelId-${requested.size}.ts")
    }

    override suspend fun issueVariant(
        channelId: Int,
        variant: String,
    ): LiveStreamIssue {
        requested += channelId
        requestedVariants += variant
        val served = if (supportsVariants) variant else StreamVariants.SOURCE
        return LiveStreamIssue.Issued("https://gateway.test/stream/$channelId-${requested.size}.ts", variant = served)
    }
}

private class FakeLiveClock : LiveClock {
    var now: Long = 0L

    override fun elapsedMs(): Long = now
}

/** A wait that only ends when the test says so: no test ever sleeps. */
private class FakeLiveDelay : LiveDelay {
    val recorded = mutableListOf<Long>()
    private val pending = mutableListOf<Continuation<Unit>>()

    override suspend fun await(ms: Long) {
        recorded += ms
        suspendCancellableCoroutine { continuation -> pending += continuation }
    }

    fun releaseAll() {
        val waiting = pending.toList()
        pending.clear()
        waiting.forEach { it.resume(Unit) }
    }
}
