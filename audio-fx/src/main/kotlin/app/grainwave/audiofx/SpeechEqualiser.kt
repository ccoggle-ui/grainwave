// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The tone change of "Clearer voices" for one signal: a wide lift around 2 kHz, where consonants
 * live, and a slight cut of the deep bass that masks them.
 *
 * Two state-variable filters in series. That form stays accurate in 32-bit floats when the corner
 * is far below the sample rate (100 Hz at 192 kHz), where the usual biquad does not.
 */
internal class SpeechEqualiser {
    private val lift = Filter()
    private val bassCut = Filter()

    fun configure(sampleRate: Int) {
        lift.configureBell(sampleRate, LIFT_HZ, LIFT_DB, LIFT_Q)
        bassCut.configureLowShelf(sampleRate, BASS_CUT_HZ, BASS_CUT_DB, BASS_CUT_Q)
    }

    fun reset() {
        lift.reset()
        bassCut.reset()
    }

    /**
     * Returns what has to be added to [input] to equalise it, rather than the equalised signal:
     * adding it to both stereo channels then changes only what they share.
     */
    fun change(input: Float): Float {
        val lifted = lift.change(input)
        return lifted + bassCut.change(input + lifted)
    }

    /** One trapezoidal state-variable filter; its output is the input plus [change]. */
    private class Filter {
        private var a1 = 0f
        private var a2 = 0f
        private var a3 = 0f
        private var bandMix = 0f
        private var lowMix = 0f
        private var state1 = 0f
        private var state2 = 0f

        fun configureBell(sampleRate: Int, hz: Double, db: Double, q: Double) {
            val a = 10.0.pow(db / 40.0)
            val k = 1.0 / (q * a)
            setCoefficients(g = tan(PI * hz / sampleRate), k = k)
            bandMix = (k * (a * a - 1.0)).toFloat()
            lowMix = 0f
        }

        fun configureLowShelf(sampleRate: Int, hz: Double, db: Double, q: Double) {
            val a = 10.0.pow(db / 40.0)
            val k = 1.0 / q
            setCoefficients(g = tan(PI * hz / sampleRate) / sqrt(a), k = k)
            bandMix = (k * (a - 1.0)).toFloat()
            lowMix = (a * a - 1.0).toFloat()
        }

        private fun setCoefficients(g: Double, k: Double) {
            val first = 1.0 / (1.0 + g * (g + k))
            a1 = first.toFloat()
            a2 = (g * first).toFloat()
            a3 = (g * g * first).toFloat()
        }

        fun reset() {
            state1 = 0f
            state2 = 0f
        }

        fun change(input: Float): Float {
            val high = input - state2
            val band = a1 * state1 + a2 * high
            val low = state2 + a2 * state1 + a3 * high
            state1 = flushTiny(2f * band - state1)
            state2 = flushTiny(2f * low - state2)
            return bandMix * band + lowMix * low
        }

        /** Stops a filter ringing out into denormal floats, which are slow on some old cores. */
        private fun flushTiny(value: Float): Float = if (abs(value) < TINY) 0f else value
    }

    private companion object {
        const val TINY = 1e-20f

        const val LIFT_HZ = 2_000.0
        const val LIFT_DB = 5.0
        const val LIFT_Q = 0.4

        const val BASS_CUT_HZ = 100.0
        const val BASS_CUT_DB = -3.0
        const val BASS_CUT_Q = 0.7
    }
}
