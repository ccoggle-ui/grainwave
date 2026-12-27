// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Live TV sound-effect rules: sink format/offload answers, renderer
 * reselection decisions, once-per-tune decode fallback, and video-health detector resets across
 * an audio-path switch.
 */
class LiveAudioFxTest {
    private val ac3: Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AC3)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .build()

    private val ac4: Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AC4)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .build()

    private val aac: Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(48_000)
            .build()

    private val pcm: Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(6)
            .setSampleRate(48_000)
            .build()

    // ---------- sink answers: off / on / undecodable ----------

    @Test
    fun `sink with effects off delegates format and offload support verbatim`() {
        val delegate =
            FakeAudioSink(
                supportedFormats = mapOf(
                    MimeTypes.AUDIO_AC3 to AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
                    MimeTypes.AUDIO_AC4 to AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING,
                    MimeTypes.AUDIO_RAW to AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
                ),
                offloadFormats = setOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_AC4),
            )
        var probeCalled = false
        val sink =
            LiveAudioFxSink(
                delegate = delegate,
                effectsWanted = { false },
                canDecodeLocally = {
                    probeCalled = true
                    true
                },
            )

        assertTrue(sink.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(ac3))
        assertTrue(sink.getFormatOffloadSupport(ac3).isFormatSupported)

        assertTrue(sink.supportsFormat(ac4))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(ac4))
        assertTrue(sink.getFormatOffloadSupport(ac4).isFormatSupported)

        assertFalse(sink.supportsFormat(aac))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(aac))
        assertFalse(sink.getFormatOffloadSupport(aac).isFormatSupported)

        assertTrue(sink.supportsFormat(pcm))
        assertFalse(probeCalled)
        assertTrue(sink.wasPassthroughObserved(ac3))
        assertFalse(sink.wasPassthroughSuppressed(ac3))
    }

    @Test
    fun `sink with effects on hides decodable bitstreams and offload while keeping PCM and undecodable passthrough`() {
        val delegate =
            FakeAudioSink(
                supportedFormats = mapOf(
                    MimeTypes.AUDIO_AC3 to AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
                    MimeTypes.AUDIO_AC4 to AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
                    MimeTypes.AUDIO_RAW to AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY,
                ),
                offloadFormats = setOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_AC4),
            )
        var wanted = true
        val sink =
            LiveAudioFxSink(
                delegate = delegate,
                effectsWanted = { wanted },
                canDecodeLocally = { it.sampleMimeType == MimeTypes.AUDIO_AC3 || it.sampleMimeType == MimeTypes.AUDIO_AAC },
            )

        // Decodable AC-3: passthrough and offload are hidden, and suppression is recorded.
        assertFalse(sink.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(ac3))
        assertEquals(AudioOffloadSupport.DEFAULT_UNSUPPORTED, sink.getFormatOffloadSupport(ac3))
        assertTrue(sink.wasPassthroughSuppressed(ac3))

        // Decodable AAC without sink passthrough: hidden, but NOT recorded as passthrough-suppressed.
        assertFalse(sink.supportsFormat(aac))
        assertFalse(sink.wasPassthroughSuppressed(aac))

        // Undecodable AC-4: keeps its passthrough and offload support.
        assertTrue(sink.supportsFormat(ac4))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(ac4))
        assertTrue(sink.getFormatOffloadSupport(ac4).isFormatSupported)
        assertFalse(sink.wasPassthroughSuppressed(ac4))

        // PCM stays untouched.
        assertTrue(sink.supportsFormat(pcm))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(pcm))

        // Turning effects off restores passthrough and offload immediately.
        wanted = false
        assertTrue(sink.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(ac3))
        assertTrue(sink.getFormatOffloadSupport(ac3).isFormatSupported)
    }

    // ---------- when a switch needs a new selection ----------

    @Test
    fun `switch needs new selection only when decoded-here changes for an active enabled audio track`() {
        // Effects off -> on while playing passthrough AC-3 that can be decoded locally: needs switch.
        assertTrue(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = false,
                newEffectsWanted = true,
                audioEnabled = true,
                hasActiveStream = true,
                inputFormat = ac3,
                outputIsPcm = false,
                passthroughObserved = true,
                passthroughSuppressed = false,
                canDecodeLocally = true,
                switchInFlight = false,
            ),
        )

        // Effects off -> on while already playing PCM (AAC or decoded AC-3): no switch, processors fade in.
        assertFalse(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = false,
                newEffectsWanted = true,
                audioEnabled = true,
                hasActiveStream = true,
                inputFormat = aac,
                outputIsPcm = true,
                passthroughObserved = false,
                passthroughSuppressed = false,
                canDecodeLocally = true,
                switchInFlight = false,
            ),
        )

        // Effects off -> on on an undecodable bitstream: no switch, passthrough stays.
        assertFalse(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = false,
                newEffectsWanted = true,
                audioEnabled = true,
                hasActiveStream = true,
                inputFormat = ac4,
                outputIsPcm = false,
                passthroughObserved = true,
                passthroughSuppressed = false,
                canDecodeLocally = false,
                switchInFlight = false,
            ),
        )

        // Effects on -> off while decoded only for an effect: needs switch back to passthrough.
        assertTrue(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = true,
                newEffectsWanted = false,
                audioEnabled = true,
                hasActiveStream = true,
                inputFormat = ac3,
                outputIsPcm = true,
                passthroughObserved = true,
                passthroughSuppressed = true,
                canDecodeLocally = true,
                switchInFlight = false,
            ),
        )

        // Effects on -> off while track is PCM either way (no passthrough suppressed): no switch.
        assertFalse(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = true,
                newEffectsWanted = false,
                audioEnabled = true,
                hasActiveStream = true,
                inputFormat = aac,
                outputIsPcm = true,
                passthroughObserved = false,
                passthroughSuppressed = false,
                canDecodeLocally = true,
                switchInFlight = false,
            ),
        )

        // Toggling second effect while effectsWanted stays true: no switch.
        assertFalse(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = true,
                newEffectsWanted = true,
                audioEnabled = true,
                hasActiveStream = true,
                inputFormat = ac3,
                outputIsPcm = true,
                passthroughObserved = true,
                passthroughSuppressed = true,
                canDecodeLocally = true,
                switchInFlight = false,
            ),
        )

        // Unfocused multi-view tile (audio disabled) or idle player: skipped.
        assertFalse(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = false,
                newEffectsWanted = true,
                audioEnabled = false,
                hasActiveStream = true,
                inputFormat = ac3,
                outputIsPcm = false,
                passthroughObserved = true,
                passthroughSuppressed = false,
                canDecodeLocally = true,
                switchInFlight = false,
            ),
        )
        assertFalse(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = false,
                newEffectsWanted = true,
                audioEnabled = true,
                hasActiveStream = false,
                inputFormat = ac3,
                outputIsPcm = false,
                passthroughObserved = true,
                passthroughSuppressed = false,
                canDecodeLocally = true,
                switchInFlight = false,
            ),
        )

        // Rapid off -> on -> off before onAudioTrackInitialized settles: still switches back.
        assertTrue(
            LiveAudioFxPolicy.needsRendererSwitch(
                previousEffectsWanted = true,
                newEffectsWanted = false,
                audioEnabled = true,
                hasActiveStream = true,
                inputFormat = ac3,
                outputIsPcm = null,
                passthroughObserved = true,
                passthroughSuppressed = false,
                canDecodeLocally = true,
                switchInFlight = true,
            ),
        )
    }

    // ---------- once-per-tune fallback ----------

    @Test
    fun `audio decode fallback recovers at most once per tune and clears on new tune`() {
        val fallback = LiveAudioFxFallback()

        // Decoder failure on a track decoded only for an effect recovers once.
        assertTrue(
            fallback.tryRecover(
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                rendererFormat = ac3,
                currentInput = ac3,
                outputIsPcm = null,
                effectsWanted = true,
                wasDecodedOnlyForEffect = { it.sampleMimeType == MimeTypes.AUDIO_AC3 },
            ),
        )
        assertTrue(fallback.quarantinedForTune)

        // Second failure on the same tune does not recover again.
        assertFalse(
            fallback.tryRecover(
                errorCode = PlaybackException.ERROR_CODE_DECODING_FAILED,
                rendererFormat = ac3,
                currentInput = ac3,
                outputIsPcm = null,
                effectsWanted = true,
                wasDecodedOnlyForEffect = { true },
            ),
        )

        // A new tune clears the quarantine.
        fallback.resetForNewTune()
        assertFalse(fallback.quarantinedForTune)
        assertTrue(
            fallback.tryRecover(
                errorCode = PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                rendererFormat = pcm,
                currentInput = ac3,
                outputIsPcm = true,
                effectsWanted = true,
                wasDecodedOnlyForEffect = { it.sampleMimeType == MimeTypes.AUDIO_AC3 },
            ),
        )
    }

    @Test
    fun `fallback ignores errors not caused by effect decoding`() {
        val fallback = LiveAudioFxFallback()

        // Track not decoded only for an effect (e.g. AAC without passthrough).
        assertFalse(
            fallback.tryRecover(
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                rendererFormat = aac,
                currentInput = aac,
                outputIsPcm = true,
                effectsWanted = true,
                wasDecodedOnlyForEffect = { false },
            ),
        )

        // Effects were off.
        assertFalse(
            fallback.tryRecover(
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                rendererFormat = ac3,
                currentInput = ac3,
                outputIsPcm = null,
                effectsWanted = false,
                wasDecodedOnlyForEffect = { true },
            ),
        )

        // AudioTrack failure while carrying a bitstream (not PCM) is unrelated to effects.
        assertFalse(
            fallback.tryRecover(
                errorCode = PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                rendererFormat = ac3,
                currentInput = ac3,
                outputIsPcm = false,
                effectsWanted = true,
                wasDecodedOnlyForEffect = { true },
            ),
        )

        // Unrelated network/IO error code.
        assertNull(
            LiveAudioFxPolicy.failedTrackFormat(
                errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                rendererFormat = ac3,
                currentInput = ac3,
            ),
        )
        assertFalse(fallback.quarantinedForTune)
    }

    // ---------- detectors reset across an audio-path switch ----------

    @Test
    fun `resetting video health detectors keeps an audio switch from triggering stall, drop, or steady`() {
        val stall = VideoStallDetector(stallAfterMs = 4_000L, firstFrameAfterMs = 8_000L)
        val drops = DropRateDetector(windowMs = 6_000L, minFrames = 100L, dropShare = 0.4)
        val steady = SteadyVideoDetector(steadyForMs = 10_000L)

        // Approach every detector's threshold before the switch.
        assertFalse(stall.sample(nowMs = 0L, videoFrames = 100L, audioFrames = 0L, positionMs = 0L, eligible = true))
        assertFalse(stall.sample(nowMs = 3_500L, videoFrames = 100L, audioFrames = 175L, positionMs = 3_500L, eligible = true))
        assertFalse(drops.sample(nowMs = 0L, rendered = 0L, dropped = 0L, eligible = true))
        assertFalse(drops.sample(nowMs = 5_500L, rendered = 80L, dropped = 90L, eligible = true))
        assertFalse(steady.sample(nowMs = 0L, frames = 10L, eligible = true))
        assertFalse(steady.sample(nowMs = 9_500L, frames = 300L, eligible = true))

        // Audio switch initiates: detectors reset and grace window makes polls ineligible while
        // audio counters restart from zero and a few frames drop during A/V resync.
        stall.reset()
        drops.reset()
        steady.reset()

        assertFalse(stall.sample(nowMs = 4_000L, videoFrames = 100L, audioFrames = 0L, positionMs = 4_000L, eligible = false))
        assertFalse(drops.sample(nowMs = 6_000L, rendered = 80L, dropped = 120L, eligible = false))
        assertFalse(steady.sample(nowMs = 10_000L, frames = 305L, eligible = false))

        // AudioTrack initializes on the new path: detectors reset once more and resume cleanly.
        stall.reset()
        drops.reset()
        steady.reset()

        assertFalse(stall.sample(nowMs = 4_500L, videoFrames = 105L, audioFrames = 10L, positionMs = 4_500L, eligible = true))
        assertFalse(stall.sample(nowMs = 8_000L, videoFrames = 105L, audioFrames = 185L, positionMs = 8_000L, eligible = true))
        assertFalse(drops.sample(nowMs = 6_500L, rendered = 105L, dropped = 120L, eligible = true))
        assertFalse(drops.sample(nowMs = 12_500L, rendered = 285L, dropped = 125L, eligible = true))
        assertFalse(steady.sample(nowMs = 10_500L, frames = 310L, eligible = true))
        assertFalse(steady.sample(nowMs = 19_500L, frames = 580L, eligible = true))
    }

    private class FakeAudioSink(
        private val supportedFormats: Map<String, Int>,
        private val offloadFormats: Set<String> = emptySet(),
    ) : AudioSink {
        private var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
        private var audioAttributes: AudioAttributes? = null
        private var skipSilence: Boolean = false

        override fun setListener(listener: AudioSink.Listener) = Unit

        override fun supportsFormat(format: Format): Boolean =
            getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format): Int =
            supportedFormats[format.sampleMimeType] ?: AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            if (format.sampleMimeType in offloadFormats) {
                AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
            } else {
                AudioOffloadSupport.DEFAULT_UNSUPPORTED
            }

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = AudioSink.CURRENT_POSITION_NOT_SET

        override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) = Unit

        override fun play() = Unit

        override fun handleDiscontinuity() = Unit

        override fun handleBuffer(
            buffer: ByteBuffer,
            presentationTimeUs: Long,
            encodedAccessUnitCount: Int,
        ): Boolean = true

        override fun playToEndOfStream() = Unit

        override fun isEnded(): Boolean = false

        override fun hasPendingData(): Boolean = false

        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
            this.playbackParameters = playbackParameters
        }

        override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
            skipSilence = skipSilenceEnabled
        }

        override fun getSkipSilenceEnabled(): Boolean = skipSilence

        override fun setAudioAttributes(audioAttributes: AudioAttributes) {
            this.audioAttributes = audioAttributes
        }

        override fun getAudioAttributes(): AudioAttributes? = audioAttributes

        override fun setAudioSessionId(audioSessionId: Int) = Unit

        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit

        override fun getAudioTrackBufferSizeUs(): Long = C.TIME_UNSET

        override fun enableTunnelingV21() = Unit

        override fun disableTunneling() = Unit

        override fun setVolume(volume: Float) = Unit

        override fun pause() = Unit

        override fun flush() = Unit

        override fun reset() = Unit
    }
}
