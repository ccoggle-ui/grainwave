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
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import app.grainwave.audiofx.AudioFxState
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live TV's sound effects without a player: [LiveAudioFxRules] and [LiveAudioFxSink] wired to each
 * other as in [LiveAudioFxBridge], over a stand-in for the device's sink, decoders and clock.
 */
class LiveAudioFxTest {
    private val ac3: Format = audio(MimeTypes.AUDIO_AC3)
    private val ac4: Format = audio(MimeTypes.AUDIO_AC4)
    private val aac: Format = audio(MimeTypes.AUDIO_AAC, channelCount = 2)
    private val pcm: Format =
        audio(MimeTypes.AUDIO_RAW).buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build()

    private val on = AudioFxState(clearVoices = true)
    private val off = AudioFxState()

    private var nowMs: Long = 10_000L
    private var currentPeriod: Any = "first channel"
    private val askedDecoders = mutableListOf<Format>()
    private val wantedWhenLinedUp = mutableListOf<Boolean>()
    private val unavailableReports = mutableListOf<Boolean>()
    private var applied: AudioFxState? = null

    /** Takes Dolby and PCM as they are, like a receiver. */
    private var deviceSink: AudioSink =
        FakeAudioSink(
            support = { format ->
                when (format.sampleMimeType) {
                    MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_RAW -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                    MimeTypes.AUDIO_AC4 -> AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING
                    else -> AudioSink.SINK_FORMAT_UNSUPPORTED
                }
            },
        )

    private val rules: LiveAudioFxRules =
        LiveAudioFxRules(
            initial = off,
            elapsedRealtimeMs = { nowMs },
            isCurrentPeriod = { it == currentPeriod },
            isDecodedForEffects = ::isDecodedForEffects,
            applySwitches = { applied = it },
            onWantedChanged = ::lineUp,
            onUnavailableChanged = { unavailableReports += it },
        )

    /** This device decodes everything but AC-4. */
    private val sink: LiveAudioFxSink by lazy {
        LiveAudioFxSink(
            delegate = deviceSink,
            effectsWanted = { rules.effectsWanted },
            canDecode = {
                askedDecoders += it
                it.sampleMimeType != MimeTypes.AUDIO_AC4
            },
            onConfigured = rules::onSinkConfigured,
        )
    }

    // ---------- what the sink answers ----------

    @Test
    fun `with both switches off every answer is the device's own`() {
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(ac3))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(ac4))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(aac))
        assertTrue(sink.supportsFormat(ac3))
        assertFalse(sink.supportsFormat(aac))
        assertTrue(sink.supportsFormat(pcm))
        assertTrue("no decoder search without an effect", askedDecoders.isEmpty())
    }

    @Test
    fun `an effect hides the bitstream of what can be decoded, and nothing else`() {
        rules.onSwitches(on)

        assertFalse(sink.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(ac3))
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(ac4))
        assertTrue(sink.supportsFormat(ac4))
        assertTrue(sink.supportsFormat(pcm))

        rules.onSwitches(off)

        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(ac3))
    }

    @Test
    fun `a format the device only offloads is hidden, not counted as decoded for effects`() {
        deviceSink = FakeAudioSink(offload = { it.sampleMimeType == MimeTypes.AUDIO_AAC })
        assertTrue(sink.getFormatOffloadSupport(aac).isFormatSupported)

        rules.onSwitches(on)

        assertFalse(sink.getFormatOffloadSupport(aac).isFormatSupported)
        assertFalse(sink.isDecodedForEffects(aac))
        assertFalse(rules.setAsideAfterError(DECODER_INIT_FAILED, aac, aac))
    }

    @Test
    fun `a track whose channel count is known only later is judged by what is known now`() {
        deviceSink =
            FakeAudioSink(
                support = { if (it.channelCount == 6) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED },
            )
        rules.onSwitches(on)
        val unknown = audio(MimeTypes.AUDIO_AC3, channelCount = Format.NO_VALUE)

        assertFalse(sink.isDecodedForEffects(unknown))
        assertFalse(rules.setAsideAfterError(DECODER_INIT_FAILED, unknown, unknown))
        assertTrue(rules.setAsideAfterError(DECODER_INIT_FAILED, ac3, unknown))
    }

    // ---------- lining up with the switches ----------

    @Test
    fun `the player lines up when effects become wanted or unwanted, after the new wish is out`() {
        rules.onSwitches(on)
        rules.onSwitches(AudioFxState(clearVoices = true, nightSound = true))
        rules.onSwitches(off)

        assertEquals(listOf(true, false), wantedWhenLinedUp)
        assertEquals(off, applied)
    }

    // ---------- falling back ----------

    @Test
    fun `a failure of sound decoded for an effect sets the effects aside once, until a new tune`() {
        rules.onSwitches(on)

        assertTrue(rules.setAsideAfterError(DECODER_INIT_FAILED, ac3, ac3))
        assertFalse(rules.effectsWanted)
        assertTrue(rules.unavailable)
        assertEquals(off, applied)
        assertTrue(sink.supportsFormat(ac3))
        assertFalse(rules.setAsideAfterError(DECODER_INIT_FAILED, ac3, ac3))

        // Preparing the same tune again keeps them aside, and so does touching a switch.
        rules.onSourceStarting()
        rules.onSwitches(AudioFxState(nightSound = true))
        assertFalse(rules.effectsWanted)

        rules.onNewTune()
        assertTrue(rules.effectsWanted)
        assertFalse(rules.unavailable)
        assertEquals(AudioFxState(nightSound = true), applied)
        assertEquals(listOf(true, false, true), wantedWhenLinedUp)
        // An AudioTrack for decoded sound fails with the PCM format; the selected track tells.
        assertTrue(rules.setAsideAfterError(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, pcm, ac3))
    }

    @Test
    fun `failures the effects did not cause stay where they were`() {
        assertFalse("effects off", rules.setAsideAfterError(DECODER_INIT_FAILED, ac3, ac3))
        rules.onSwitches(on)

        assertFalse("decoded anyway", rules.setAsideAfterError(DECODER_INIT_FAILED, aac, aac))
        assertFalse("passed through anyway", rules.setAsideAfterError(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED, ac4, ac4))
        assertFalse("PCM track", rules.setAsideAfterError(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, pcm, pcm))
        assertFalse("network", rules.setAsideAfterError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, ac3, ac3))
        assertTrue(rules.effectsWanted)
        assertFalse(rules.unavailable)
    }

    // ---------- what the sink was set up with ----------

    @Test
    fun `only sound of the current source decides whether the effects are available`() {
        configureSink(ac4, "first channel")
        assertTrue(rules.unavailable)

        // The next channel is on the player, and then the old one's last news arrives.
        rules.onSourceStarting()
        currentPeriod = "second channel"
        assertFalse(rules.unavailable)
        configureSink(ac4, "first channel")
        assertFalse(rules.unavailable)

        configureSink(ac4, "second channel")
        assertTrue(rules.unavailable)
        configureSink(ac3, "first channel")
        assertTrue(rules.unavailable)

        // Another track of the same channel, decoded or passed through although it could be decoded.
        configureSink(pcm, "second channel")
        assertFalse(rules.unavailable)
        configureSink(ac3, "second channel")
        assertFalse(rules.unavailable)
        assertEquals(listOf(true, false, true, false), unavailableReports)
    }

    // ---------- looking away while the renderers change ----------

    @Test
    fun `the grace counts from the last change and ends by itself`() {
        assertEquals(0L, rules.graceRemainingMs)

        rules.onSwitches(on)
        assertEquals(2_000L, rules.graceRemainingMs)
        nowMs += 1_500L
        rules.onSwitches(off)
        // The first change arrives only now, and must not end the wait for the second.
        configureSink(pcm, "first channel")
        assertEquals(2_000L, rules.graceRemainingMs)

        // The second switch alone changes no renderer.
        rules.onSwitches(on)
        nowMs += 1_000L
        rules.onSwitches(AudioFxState(clearVoices = true, nightSound = true))
        assertEquals(1_000L, rules.graceRemainingMs)

        nowMs += 1_000L
        assertEquals(0L, rules.graceRemainingMs)

        rules.onSwitches(off)
        rules.onSourceStarting()
        assertEquals(0L, rules.graceRemainingMs)
    }

    @Test
    fun `a switch does not look like a stall, and a stall that outlasts it is still found`() {
        val detector = VideoStallDetector(stallAfterMs = 4_000L, firstFrameAfterMs = 8_000L)

        fun frozenVideo(): Boolean =
            detector.sample(
                nowMs = nowMs,
                videoFrames = 100L,
                audioFrames = 0L,
                positionMs = nowMs,
                eligible = rules.graceRemainingMs == 0L,
            )

        frozenVideo()
        nowMs += 3_500L
        assertFalse(frozenVideo())
        rules.onSwitches(on)
        val switchedAtMs = nowMs

        while (!frozenVideo() && nowMs < switchedAtMs + 60_000L) nowMs += 500L

        assertEquals(switchedAtMs + 1_500L + 4_000L, nowMs)
    }

    private fun lineUp() {
        wantedWhenLinedUp += rules.effectsWanted
    }

    private fun isDecodedForEffects(format: Format): Boolean = sink.isDecodedForEffects(format)

    private fun configureSink(
        format: Format,
        periodUid: Any,
    ) {
        sink.configure(AudioSink.AudioSinkConfig.Builder(format).setMediaPeriodId(MediaPeriodId(periodUid)).build())
    }

    private fun audio(
        mimeType: String,
        channelCount: Int = 6,
    ): Format = Format.Builder().setSampleMimeType(mimeType).setChannelCount(channelCount).setSampleRate(48_000).build()

    private companion object {
        const val DECODER_INIT_FAILED: Int = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
    }

    /** The real sink: it takes what [support] says as it is, and [offload] through offload only. */
    private class FakeAudioSink(
        private val support: (Format) -> Int = { AudioSink.SINK_FORMAT_UNSUPPORTED },
        private val offload: (Format) -> Boolean = { false },
    ) : AudioSink {
        private var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
        private var audioAttributes: AudioAttributes? = null
        private var skipSilence: Boolean = false

        override fun setListener(listener: AudioSink.Listener) = Unit

        override fun supportsFormat(format: Format): Boolean =
            getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format): Int = support(format)

        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            if (offload(format)) {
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
