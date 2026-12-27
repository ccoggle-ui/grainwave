// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import kotlin.math.abs
import kotlin.math.exp

/**
 * Keeps a group of channels at or under -1 dBFS without delaying them.
 *
 * With no look-ahead the gain has to drop on the very sample that would go over, and it recovers
 * slowly so a loud low note is turned down rather than clipped once per cycle. All channels of the
 * group share the gain.
 */
internal class PeakLimiter {
    private var gain = 1f
    private var release = 0f

    fun configure(sampleRate: Int) {
        release = 1f - exp(-1f / (RELEASE_SECONDS * sampleRate))
    }

    fun reset() {
        gain = 1f
    }

    /** Limits channels [first] to [last] of [samples] in place, leaving [skipped] alone. */
    fun process(samples: FloatArray, frames: Int, channelCount: Int, first: Int, last: Int, skipped: Int) {
        var gain = gain
        var base = 0
        for (frame in 0 until frames) {
            var peak = 0f
            for (channel in first..last) {
                if (channel == skipped) continue
                val level = abs(samples[base + channel])
                if (level > peak) peak = level
            }
            if (peak * gain > CEILING) gain = CEILING / peak
            if (gain < 1f) {
                for (channel in first..last) {
                    if (channel != skipped) samples[base + channel] *= gain
                }
                gain += (1f - gain) * release
                if (gain > RELEASED) gain = 1f
            }
            base += channelCount
        }
        this.gain = gain
    }

    companion object {
        /** -1 dBFS is 0.89125; the rest is room for rounding to 16 bits. */
        const val CEILING = 0.891f

        private const val RELEASE_SECONDS = 0.06f

        /** Close enough to 1 to stop: floats would otherwise creep up on it without arriving. */
        private const val RELEASED = 0.9999f
    }
}
