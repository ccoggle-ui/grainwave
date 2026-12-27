// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NightSoundAudioProcessorTest {
    /** The gain in dB once a steady tone of [rmsDb] in the given channels has settled. */
    private fun settledGain(rmsDb: Double, channels: Int, inChannels: List<Int>): Double {
        val tone = sine(1_000.0, rmsDb, ms(3_000))
        val input = interleave(*Array(channels) { if (it in inChannels) tone else null })
        val output = NightSoundAudioProcessor().started(channels).run(input).channel(inChannels[0], channels)
        return output.levelDb(ms(2_500)) - tone.levelDb(ms(2_500))
    }

    @Test
    fun `loud comes down, quiet comes up, speech and silence stay`() {
        val layouts = mapOf(
            "mono" to { level: Double -> settledGain(level, 1, listOf(0)) },
            "stereo" to { level: Double -> settledGain(level, 2, listOf(0, 1)) },
            "5.1 centre" to { level: Double -> settledGain(level, 6, listOf(2)) },
        )
        val curve = mapOf(
            -70.0 to 0.0,
            -61.0 to 0.0,
            -45.0 to 8.0,
            -35.0 to 8.0,
            -24.0 to 2.0,
            -15.0 to -3.0,
            -6.0 to -8.1,
        )
        for ((layout, gain) in layouts) {
            for ((level, expected) in curve) {
                assertEquals("$layout at $level dB", expected, gain(level), 0.25)
            }
            assertTrue("$layout: loud against speech", gain(-24.0) - gain(-6.0) >= 9.0)
        }
    }

    @Test
    fun `a sudden loud sound is caught within ten milliseconds and only once`() {
        val quiet = sine(1_000.0, -45.0, ms(1_000))
        val loud = sine(1_000.0, -6.0, ms(1_000))
        val output = NightSoundAudioProcessor().started(1).run(quiet + loud)
        fun gainAt(time: Int) = output.levelDb(ms(time), ms(time + 1)) - loud.levelDb(0, ms(1))

        val settled = gainAt(1_900)
        assertEquals(-8.1, settled, 0.25)
        // No clipping while the gain is still up, and it takes a few milliseconds, not one sample.
        assertTrue(output.peak() <= amplitude(-1.0).toFloat())
        assertTrue("after 3 ms: ${gainAt(1_003)}", gainAt(1_003) > settled + 4.0)
        assertEquals("after 10 ms", settled, gainAt(1_010), 1.5)
        assertEquals("after 20 ms", settled, gainAt(1_020), 0.3)
        // Turned down too far and then up again would be heard as a jolt.
        for (time in 1_000 until 2_000) assertTrue("at $time ms: ${gainAt(time)}", gainAt(time) > settled - 0.2)
    }

    @Test
    fun `after a loud sound the gain takes a few hundred milliseconds to recover`() {
        val loud = sine(1_000.0, -6.0, ms(1_000))
        val speech = sine(1_000.0, -24.0, ms(3_000))
        val output = NightSoundAudioProcessor().started(1).run(loud + speech)
        fun gainAt(time: Int) =
            output.levelDb(ms(1_000 + time), ms(1_001 + time)) - speech.levelDb(0, ms(1))

        assertEquals("after 50 ms", -7.1, gainAt(50), 0.4)
        assertEquals("after 300 ms", -2.4, gainAt(300), 0.4)
        assertEquals("after 1 s", 1.4, gainAt(1_000), 0.3)
        assertEquals("after 2.5 s", 2.0, gainAt(2_500), 0.2)
    }

    @Test
    fun `every channel gets the same gain`() {
        val tones = Array(6) { sine(200.0 * (it + 1), -10.0 - 5 * it, ms(500)) }
        val input = interleave(*tones)
        val output = NightSoundAudioProcessor().started(6).run(input)
        for (frame in 0 until ms(500)) {
            val at = frame * 6
            // The gain as seen by the loudest sample of the frame, then every other channel's.
            val loudest = (at until at + 6).maxBy { abs(input[it]) }
            if (abs(input[loudest]) < 0.01f) continue
            val gain = output[loudest] / input[loudest]
            for (i in at until at + 6) assertEquals("frame $frame", input[i] * gain, output[i], 1e-5f)
        }
    }

    @Test
    fun `the bass channel does not pump the voices`() {
        val voice = sine(1_000.0, -24.0, ms(3_000))
        val rumble = sine(40.0, -6.0, ms(3_000))
        // Half a second on, half a second off.
        for (i in rumble.indices) if (i / ms(500) % 2 == 0) rumble[i] = 0f
        val alone = NightSoundAudioProcessor().started(6).run(interleave(null, null, voice, null, null, null))
        val mixed = NightSoundAudioProcessor().started(6).run(interleave(null, null, voice, rumble, null, null))
        for (time in 0 until 3_000 step 10) {
            val expected = alone.channel(2, 6).levelDb(ms(time), ms(time + 10))
            val actual = mixed.channel(2, 6).levelDb(ms(time), ms(time + 10))
            assertEquals("at $time ms", expected, actual, 1.0)
        }
    }

    @Test
    fun `sound that starts loud or goes on after a flush has no burst`() {
        val loud = sine(1_000.0, -6.0, ms(500))
        val processor = NightSoundAudioProcessor().started(1)
        repeat(2) { pass ->
            val output = processor.run(loud)
            val steady = output.copyOfRange(ms(400), ms(500)).peak()
            assertTrue("pass $pass: ${output.peak()} over $steady", output.peak() <= steady * 1.12f)
            processor.flush(StreamMetadata.DEFAULT)
        }
    }

    @Test
    fun `speech after silence is not held back`() {
        val silence = FloatArray(ms(1_000))
        val speech = sine(1_000.0, -24.0, ms(1_000))
        val output = NightSoundAudioProcessor().started(1).run(silence + speech)
        assertTrue(output.copyOf(ms(1_000)).all { it == 0f })
        val gain = output.levelDb(ms(1_000), ms(1_100)) - speech.levelDb(0, ms(100))
        assertEquals(0.2, gain, 0.5)
    }
}
