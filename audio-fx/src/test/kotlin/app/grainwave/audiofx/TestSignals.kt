// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal const val RATE = 48_000

/** Frames in [ms] milliseconds at [RATE]. */
internal fun ms(ms: Int): Int = RATE / 1_000 * ms

/** Configures and flushes the processor for a stream, as Media3 does before the first buffer. */
internal fun <P : SwitchableAudioProcessor> P.started(
    channels: Int,
    on: Boolean = true,
    encoding: Int = C.ENCODING_PCM_FLOAT,
    rate: Int = RATE,
): P = apply {
    enabled = on
    configure(AudioFormat(rate, channels, encoding))
    flush(StreamMetadata.DEFAULT)
}

/** Sends [input] through in buffers of [bufferBytes], and returns everything that came out. */
internal fun SwitchableAudioProcessor.run(input: ByteArray, bufferBytes: Int = input.size): ByteArray {
    val result = ByteArray(input.size)
    var at = 0
    while (at < input.size) {
        val length = minOf(bufferBytes, input.size - at)
        val buffer = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder())
        buffer.put(input, at, length)
        buffer.flip()
        queueInput(buffer)
        check(!buffer.hasRemaining()) { "input left over" }
        val output = output
        check(output.remaining() == length) { "got ${output.remaining()} bytes for $length" }
        output.get(result, at, length)
        at += length
    }
    return result
}

/** Sends float samples through a processor started with the float encoding. */
internal fun SwitchableAudioProcessor.run(input: FloatArray, bufferBytes: Int = input.size * 4): FloatArray =
    floats(run(bytes(input), bufferBytes))

internal fun bytes(samples: FloatArray): ByteArray {
    val buffer = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.nativeOrder())
    buffer.asFloatBuffer().put(samples)
    return buffer.array()
}

internal fun floats(bytes: ByteArray): FloatArray {
    val samples = FloatArray(bytes.size / 4)
    ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asFloatBuffer().get(samples)
    return samples
}

internal fun bytes(samples: ShortArray): ByteArray {
    val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.nativeOrder())
    buffer.asShortBuffer().put(samples)
    return buffer.array()
}

internal fun shorts(bytes: ByteArray): ShortArray {
    val samples = ShortArray(bytes.size / 2)
    ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer().get(samples)
    return samples
}

internal fun amplitude(db: Double): Double = 10.0.pow(db / 20.0)

/** A sine of [rmsDb] dBFS RMS; its peaks are 3 dB higher. */
internal fun sine(hz: Double, rmsDb: Double, frames: Int, rate: Int = RATE): FloatArray {
    val peak = amplitude(rmsDb) * sqrt(2.0)
    return FloatArray(frames) { (peak * sin(2 * PI * hz * it / rate)).toFloat() }
}

/** One interleaved signal from one signal per channel; null is a silent channel. */
internal fun interleave(vararg channels: FloatArray?): FloatArray {
    val frames = channels.firstNotNullOf { it }.size
    return FloatArray(frames * channels.size) { channels[it % channels.size]?.get(it / channels.size) ?: 0f }
}

internal fun FloatArray.channel(channel: Int, of: Int): FloatArray =
    FloatArray(size / of) { this[it * of + channel] }

/** RMS level in dBFS of samples [from] until [to]. */
internal fun FloatArray.levelDb(from: Int = 0, to: Int = size): Double {
    var sum = 0.0
    for (i in from until to) sum += this[i].toDouble() * this[i]
    return 10 * log10(sum / (to - from))
}

internal fun FloatArray.peak(): Float = maxOf { abs(it) }

/** The largest step from one sample to the next. */
internal fun FloatArray.largestStep(): Float {
    var largest = 0f
    for (i in 1 until size) largest = maxOf(largest, abs(this[i] - this[i - 1]))
    return largest
}
