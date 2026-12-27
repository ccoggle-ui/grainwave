// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClearVoicesAudioProcessorTest {
    /** How much a tone in both front channels (or the only one) changes, in dB. */
    private fun toneGain(hz: Double, channels: Int, rate: Int = RATE): Double {
        val tone = sine(hz, -24.0, rate, rate)
        val input = interleave(*Array(channels) { tone })
        val output = ClearVoicesAudioProcessor().started(channels, rate = rate).run(input).channel(0, channels)
        return output.levelDb(rate / 2) - tone.levelDb(rate / 2)
    }

    @Test
    fun `the centre gains 6 dB on every other channel`() {
        val tone = sine(1_000.0, -24.0, ms(200))
        for (channels in listOf(3, 5, 6, 7, 8)) {
            val input = interleave(*Array(channels) { tone })
            val output = ClearVoicesAudioProcessor().started(channels).run(input)
            val gains = List(channels) { output.channel(it, channels).levelDb() - tone.levelDb() }
            assertEquals("$channels channels, centre", 3.0, gains[2], 0.05)
            for (channel in gains.indices - 2) {
                assertEquals("$channels channels, channel $channel", 6.0, gains[2] - gains[channel], 0.1)
            }
        }
    }

    @Test
    fun `speech in both stereo channels is lifted and deep bass trimmed`() {
        for (channels in listOf(1, 2)) {
            assertEquals("1 kHz", 3.6, toneGain(1_000.0, channels), 0.2)
            assertEquals("1.4 kHz", 4.6, toneGain(1_400.0, channels), 0.2)
            assertEquals("2 kHz", 5.0, toneGain(2_000.0, channels), 0.1)
            assertEquals("2.8 kHz", 4.6, toneGain(2_800.0, channels), 0.2)
            assertEquals("4 kHz", 3.6, toneGain(4_000.0, channels), 0.2)
            assertEquals("200 Hz", 0.1, toneGain(200.0, channels), 0.2)
            assertEquals("40 Hz", -2.9, toneGain(40.0, channels), 0.2)
        }
    }

    @Test
    fun `the tone change is the same at other sample rates`() {
        for (rate in listOf(8_000, 44_100, 192_000)) {
            assertEquals("2 kHz at $rate", 5.0, toneGain(2_000.0, 2, rate), 0.1)
            assertEquals("40 Hz at $rate", -2.9, toneGain(40.0, 2, rate), 0.2)
        }
    }

    @Test
    fun `the difference between left and right is left alone`() {
        val random = Random(5)
        val left = FloatArray(ms(500)) { (random.nextFloat() - 0.5f) * 0.4f }

        // Nothing in common: not one bit changes.
        val opposite = interleave(left, FloatArray(left.size) { -left[it] })
        assertArrayEquals(opposite, ClearVoicesAudioProcessor().started(2).run(opposite), 0f)

        val right = FloatArray(left.size) { (random.nextFloat() - 0.5f) * 0.4f }
        val output = ClearVoicesAudioProcessor().started(2).run(interleave(left, right))
        var changed = false
        for (i in left.indices) {
            assertEquals("frame $i", left[i] - right[i], output[2 * i] - output[2 * i + 1], 1e-6f)
            if (output[2 * i] != left[i]) changed = true
        }
        assertTrue(changed)
    }

    @Test
    fun `quad treats the front pair as stereo and leaves the rear pair`() {
        val front = sine(2_000.0, -24.0, ms(500))
        val rear = sine(700.0, -20.0, ms(500))
        val output = ClearVoicesAudioProcessor().started(4).run(interleave(front, front, rear, rear))
        val stereo = ClearVoicesAudioProcessor().started(2).run(interleave(front, front))
        for (side in 0..1) {
            assertArrayEquals(stereo.channel(side, 2), output.channel(side, 4), 0f)
            assertArrayEquals(rear, output.channel(2 + side, 4), 0f)
        }
    }
}
