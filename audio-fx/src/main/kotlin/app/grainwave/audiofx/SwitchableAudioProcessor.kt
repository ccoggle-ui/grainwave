// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * A Media3 audio processor that can be switched on and off while sound is playing.
 *
 * The output always has the input's format and length. Off is a plain copy, byte for byte. Media3
 * picks the active processors only at a flush, so this one stays active for every format it knows,
 * on or off, and a change of [enabled] fades in or out over 20 ms without one. For a format it does
 * not know it is inactive, and Media3 then leaves it out of the chain.
 *
 * While on, the result is kept at or under -1 dBFS. The bass channel has its own limiter, so a deep
 * rumble cannot push the voices down.
 */
@UnstableApi
abstract class SwitchableAudioProcessor internal constructor() : BaseAudioProcessor() {
    /** Whether the effect is on. May be set from any thread; playback follows at its next buffer. */
    @Volatile
    var enabled: Boolean = false

    // Sized for any format, so nothing is allocated here while playing.
    private val bytes = ByteArray(CHUNK_BYTES)
    private val dry = FloatArray(CHUNK_BYTES / MIN_BYTES_PER_SAMPLE)
    private val samples = FloatArray(CHUNK_BYTES / MIN_BYTES_PER_SAMPLE)

    private val limiter = PeakLimiter()
    private val bassLimiter = PeakLimiter()

    private var encoding = 0
    private var channelCount = 0
    private var bassChannel = ChannelLayout.NONE
    private var frameBytes = 1

    /** Frames handled at a time; 0 until the first flush, which leaves only the plain copy. */
    private var chunkFrames = 0

    /** How far the effect is faded in: 0 is off, [fadeFrames] is fully on. */
    private var fadeFrame = 0
    private var fadeFrames = 1

    /** Prepares the effect for a stream; always followed by [resetEffect]. */
    internal abstract fun configureEffect(sampleRate: Int, layout: ChannelLayout)

    /** Forgets everything heard so far. */
    internal abstract fun resetEffect()

    /** Applies the effect to [frames] interleaved frames in place. May exceed full scale. */
    internal abstract fun applyEffect(samples: FloatArray, frames: Int)

    final override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val known = bytesPerSample(inputAudioFormat.encoding) > 0 &&
            ChannelLayout.forChannelCount(inputAudioFormat.channelCount) != null &&
            inputAudioFormat.sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE
        return if (known) inputAudioFormat else AudioFormat.NOT_SET
    }

    final override fun onFlush(streamMetadata: StreamMetadata) {
        // The pipeline flushes inactive processors too.
        if (outputAudioFormat == AudioFormat.NOT_SET) return
        val layout = ChannelLayout.forChannelCount(inputAudioFormat.channelCount) ?: return
        val sampleRate = inputAudioFormat.sampleRate
        encoding = inputAudioFormat.encoding
        channelCount = layout.channelCount
        bassChannel = layout.bass
        frameBytes = channelCount * bytesPerSample(encoding)
        chunkFrames = CHUNK_BYTES / frameBytes
        fadeFrames = (sampleRate * FADE_SECONDS).toInt()
        limiter.configure(sampleRate)
        bassLimiter.configure(sampleRate)
        configureEffect(sampleRate, layout)
        resetAll()
        // Nothing has been heard yet, so there is nothing to fade from.
        fadeFrame = if (enabled) fadeFrames else 0
    }

    final override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val start = inputBuffer.position()
        val end = inputBuffer.limit()
        // Media3 can pass our previous output buffer back as input. This then clears the input's
        // position and limit but not its bytes, and writing never gets ahead of reading.
        val output = replaceOutputBuffer(size)
        val on = enabled
        if (on && fadeFrame == 0) resetAll()

        var done = 0
        while (done < size) {
            var frames = minOf((size - done) / frameBytes, chunkFrames)
            // Fading out ends on an exact frame, and the rest of the buffer is copied.
            if (!on) frames = minOf(frames, fadeFrame)
            // A trailing part of a frame should not happen; passing it on beats stalling playback.
            val length = if (frames > 0) frames * frameBytes else minOf(size - done, CHUNK_BYTES)
            inputBuffer.position(start + done)
            inputBuffer.get(bytes, 0, length)
            if (frames > 0) processChunk(frames, on)
            output.position(done)
            output.put(bytes, 0, length)
            done += length
        }
        if (inputBuffer !== output) inputBuffer.position(end)
        output.flip()
    }

    private fun processChunk(frames: Int, on: Boolean) {
        val count = frames * channelCount
        decodePcm(encoding, bytes, samples, count)
        val fading = !on || fadeFrame < fadeFrames
        if (fading) samples.copyInto(dry, 0, 0, count)
        applyEffect(samples, frames)
        limiter.process(samples, frames, channelCount, first = 0, last = channelCount - 1, skipped = bassChannel)
        if (bassChannel != ChannelLayout.NONE) {
            bassLimiter.process(
                samples,
                frames,
                channelCount,
                first = bassChannel,
                last = bassChannel,
                skipped = ChannelLayout.NONE,
            )
        }
        if (fading) fade(frames, on)
        encodePcm(encoding, samples, bytes, count)
    }

    private fun fade(frames: Int, on: Boolean) {
        val step = 1f / fadeFrames
        var i = 0
        for (frame in 0 until frames) {
            if (!on) fadeFrame-- else if (fadeFrame < fadeFrames) fadeFrame++
            val wet = fadeFrame * step
            for (channel in 0 until channelCount) {
                samples[i] = dry[i] + (samples[i] - dry[i]) * wet
                i++
            }
        }
    }

    private fun resetAll() {
        limiter.reset()
        bassLimiter.reset()
        resetEffect()
    }

    private companion object {
        const val CHUNK_BYTES = 4_096
        const val MIN_BYTES_PER_SAMPLE = 2
        const val FADE_SECONDS = 0.02f

        /** Below this the speech band does not fit. */
        const val MIN_SAMPLE_RATE = 8_000
        const val MAX_SAMPLE_RATE = 768_000
    }
}
