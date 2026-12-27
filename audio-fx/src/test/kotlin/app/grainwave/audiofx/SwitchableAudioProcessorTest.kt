// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What both effects promise whatever they do to the sound. */
class SwitchableAudioProcessorTest {
    private val encodings =
        listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)

    private fun forEachEffect(check: (name: String, create: () -> SwitchableAudioProcessor) -> Unit) {
        check("clear voices") { ClearVoicesAudioProcessor() }
        check("night sound") { NightSoundAudioProcessor() }
    }

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also { Random(7).nextBytes(it) }

    /** Noise at a level that moves about, so that filters and gains have work to do. */
    private fun noise(samples: Int, peak: Float = 0.9f): FloatArray {
        val random = Random(11)
        return FloatArray(samples) { (random.nextFloat() * 2f - 1f) * peak * ((it / 5_000) % 4 + 1) / 4f }
    }

    @Test
    fun `off is the same bytes for every layout and encoding`() = forEachEffect { name, create ->
        for (encoding in encodings) {
            for (channels in 1..8) {
                // Random bits: every 16-bit value, and floats that are huge, tiny or not a number.
                val input = randomBytes(channels * bytesPerSample(encoding) * 3_000)
                val processor = create().started(channels, on = false, encoding = encoding)
                assertArrayEquals("$name, $channels channels, encoding $encoding", input, processor.run(input))
            }
        }
    }

    @Test
    fun `switched off again it is back to the same bytes after 20 ms`() = forEachEffect { name, create ->
        for (channels in listOf(1, 2, 4, 6)) {
            for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
                val samples = noise(ms(200) * channels)
                val input =
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        bytes(samples)
                    } else {
                        bytes(ShortArray(samples.size) { (samples[it] * 32_767).toInt().toShort() })
                    }
                val processor = create().started(channels, encoding = encoding)
                val label = "$name, $channels channels, encoding $encoding"
                assertFalse("$label: on must change the sound", input.contentEquals(processor.run(input)))

                processor.enabled = false
                val output = processor.run(input)
                val fade = ms(20) * channels * bytesPerSample(encoding)
                assertFalse(
                    "$label: must fade, not cut",
                    input.copyOf(fade / 2).contentEquals(output.copyOf(fade / 2)),
                )
                assertArrayEquals(
                    label,
                    input.copyOfRange(fade, input.size),
                    output.copyOfRange(fade, output.size),
                )
            }
        }
    }

    @Test
    fun `full scale sound stays at or under -1 dBFS`() {
        val limit = amplitude(-1.0).toFloat()
        val random = Random(3)
        for (channels in 1..8) {
            val frames = ms(300)
            val signals = mapOf(
                "square" to FloatArray(frames * channels) { if (it / channels / 240 % 2 == 0) 1f else -1f },
                "noise" to FloatArray(frames * channels) { random.nextFloat() * 2f - 1f },
                // A quiet stretch first, so that night sound has its gain up when the noise hits.
                "burst" to FloatArray(frames * channels) {
                    (random.nextFloat() * 2f - 1f) * (if (it < frames * channels / 2) 0.01f else 1f)
                },
                "over full scale" to FloatArray(frames * channels) { (random.nextFloat() * 2f - 1f) * 2f },
            )
            for ((signal, input) in signals) {
                val clear = ClearVoicesAudioProcessor().started(channels).run(input)
                val night = NightSoundAudioProcessor().started(channels).run(input)
                val both = NightSoundAudioProcessor().started(channels).run(clear)
                for ((name, output) in mapOf("clear voices" to clear, "night sound" to night, "both" to both)) {
                    val peak = output.peak()
                    assertTrue("$name, $signal, $channels channels: $peak", peak <= limit)
                }
            }

            val loud = bytes(ShortArray(frames * channels) { if (it / channels / 240 % 2 == 0) 32_767 else -32_768 })
            forEachEffect { name, create ->
                val output = shorts(create().started(channels, encoding = C.ENCODING_PCM_16BIT).run(loud))
                val peak = output.maxOf { abs(it.toInt()) } / 32_768f
                assertTrue("$name, 16 bit, $channels channels: $peak", peak <= limit)
                assertTrue("$name, 16 bit, $channels channels wrapped", output[channels * 100] > 0)
            }
        }
    }

    @Test
    fun `switching in the middle of the sound does not click`() = forEachEffect { name, create ->
        for (channels in listOf(1, 2, 6)) {
            for (hz in listOf(100.0, 2_000.0)) {
                // -45 dB and -6 dB are where night sound changes the level most.
                for (level in listOf(-45.0, -6.0)) {
                    val tone = sine(hz, level, ms(1_000))
                    val part = interleave(*Array(channels) { tone })
                    val processor = create().started(channels, on = false)
                    processor.run(part)
                    processor.enabled = true
                    val on = processor.run(part)
                    processor.enabled = false
                    val off = processor.run(part)
                    // Whole cycles, so the parts join up and any larger step is the switch itself.
                    for (channel in 0 until channels) {
                        val whole = tone + on.channel(channel, channels) + off.channel(channel, channels)
                        val steady = on.channel(channel, channels).copyOfRange(ms(900), ms(1_000))
                        val own = maxOf(tone.largestStep(), steady.largestStep())
                        val largest = whole.largestStep()
                        assertTrue(
                            "$name, $channels channels, $hz Hz, $level dB: $largest over $own",
                            largest <= own * 1.02f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `buffer sizes make no difference`() = forEachEffect { name, create ->
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            for (channels in listOf(1, 2, 3, 6)) {
                val samples = noise(6_000 * channels)
                val input =
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        bytes(samples)
                    } else {
                        bytes(ShortArray(samples.size) { (samples[it] * 32_767).toInt().toShort() })
                    }
                val frameBytes = channels * bytesPerSample(encoding)
                val whole = create().started(channels, encoding = encoding).run(input)
                for (frames in listOf(1, 7, 333, 1_025)) {
                    val pieces = create().started(channels, encoding = encoding).run(input, frames * frameBytes)
                    assertArrayEquals("$name, $channels channels, $frames frames at a time", whole, pieces)
                }
            }
        }
    }

    @Test
    fun `its own output buffer can come back as input`() = forEachEffect { name, create ->
        for (on in listOf(true, false)) {
            val input = bytes(noise(2 * 4_000))
            // Also when somebody has already read the first frames of it.
            val alreadyRead = 3 * 2 * 4
            val once = create().started(2, on).run(input)
            // The same second pass, from a buffer of its own.
            val expected =
                create().started(2, on).apply { run(input) }.run(once.copyOfRange(alreadyRead, once.size))

            val processor = create().started(2, on)
            val buffer = ByteBuffer.allocateDirect(input.size).order(ByteOrder.nativeOrder())
            buffer.put(input)
            buffer.flip()
            processor.queueInput(buffer)
            val first = processor.output
            first.position(alreadyRead)
            processor.queueInput(first)
            val output = processor.output
            val actual = ByteArray(output.remaining())
            output.get(actual)
            assertArrayEquals("$name, on=$on", expected, actual)
        }
    }

    @Test
    fun `a format it does not know leaves it out of the chain`() = forEachEffect { name, create ->
        val unknown = listOf(
            AudioFormat(RATE, 2, C.ENCODING_PCM_8BIT),
            AudioFormat(RATE, 2, C.ENCODING_PCM_16BIT_BIG_ENDIAN),
            AudioFormat(RATE, 9, C.ENCODING_PCM_16BIT),
            AudioFormat(RATE, 12, C.ENCODING_PCM_FLOAT),
            AudioFormat(4_000, 2, C.ENCODING_PCM_16BIT),
        )
        for (format in unknown) {
            val processor = create().started(2)
            assertTrue("$name, stereo", processor.isActive)
            assertEquals("$name, $format", AudioFormat.NOT_SET, processor.configure(format))
            assertFalse("$name, $format", processor.isActive)
            // The pipeline flushes and resets inactive processors as well.
            processor.flush(StreamMetadata.DEFAULT)
            processor.reset()
        }
    }

    @Test
    fun `the output format is the input format`() = forEachEffect { name, create ->
        for (encoding in encodings) {
            for (channels in 1..8) {
                val format = AudioFormat(44_100, channels, encoding)
                assertEquals(name, format, create().configure(format))
            }
        }
    }

    @Test
    fun `a flush or a new format starts from scratch`() = forEachEffect { name, create ->
        val stereo = noise(2 * 5_000)
        val surround = noise(6 * 5_000)
        val fresh = create().started(6).run(surround)

        val flushed = create().started(6)
        flushed.run(surround)
        flushed.flush(StreamMetadata.DEFAULT)
        assertArrayEquals("$name, flush", fresh, flushed.run(surround), 0f)

        val changed = create().started(2)
        changed.run(stereo)
        assertArrayEquals("$name, new format", fresh, changed.started(6).run(surround), 0f)
    }

    @Test
    fun `the new format waits for the flush`() = forEachEffect { name, create ->
        val stereo = noise(2 * 5_000)
        val expected = create().started(2).run(stereo)
        val processor = create().started(2)
        processor.configure(AudioFormat(RATE, 6, C.ENCODING_PCM_16BIT))
        assertArrayEquals(name, expected, processor.run(stereo), 0f)
    }

    @Test
    fun `24 and 32 bit sound comes out as float sound does`() = forEachEffect { name, create ->
        val samples = noise(2 * 5_000)
        val expected = create().started(2).run(samples)
        for (encoding in listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)) {
            val input = ByteArray(samples.size * bytesPerSample(encoding))
            encodePcm(encoding, samples, input, samples.size)
            val output = create().started(2, encoding = encoding).run(input)
            val actual = FloatArray(samples.size)
            decodePcm(encoding, output, actual, actual.size)
            assertArrayEquals("$name, encoding $encoding", expected, actual, 1e-5f)
        }
    }

    @Test
    fun `broken samples do not spoil what follows`() = forEachEffect { name, create ->
        val good = noise(2 * ms(1_000))
        val broken = good.copyOf()
        broken[100] = Float.NaN
        broken[201] = Float.POSITIVE_INFINITY
        broken[302] = Float.NEGATIVE_INFINITY
        val output = create().started(2).run(broken)
        assertTrue(name, output.all { it.isFinite() })
        // The night sound gain needs a moment to forget the level of an infinite sample.
        val from = 2 * ms(900)
        val expected = create().started(2).run(good).levelDb(from)
        assertEquals(name, expected, output.levelDb(from), 0.3)
    }

    @Test
    fun `part of a frame at the end is passed on`() = forEachEffect { name, create ->
        val input = bytes(noise(2 * 500)).copyOf(3_999)
        val output = create().started(2).run(input)
        assertArrayEquals(name, input.copyOfRange(3_992, 3_999), output.copyOfRange(3_992, 3_999))
    }
}
