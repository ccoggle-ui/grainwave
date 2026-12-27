// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.media3.common.util.UnstableApi

/**
 * "Clearer voices": makes speech stand out from music and effects.
 *
 * With a centre channel, where films put the dialogue, that channel goes up 3 dB and every other
 * one down 3 dB. Without one, speech is what left and right have in common, so [SpeechEqualiser]
 * works on that alone and the difference between them, the width of the music, is untouched. Quad
 * treats its front pair this way and leaves the rear pair as it is.
 */
@UnstableApi
class ClearVoicesAudioProcessor : SwitchableAudioProcessor() {
    private val equaliser = SpeechEqualiser()
    private var channelCount = 0
    private var centre = ChannelLayout.NONE

    override fun configureEffect(sampleRate: Int, layout: ChannelLayout) {
        channelCount = layout.channelCount
        centre = layout.centre
        equaliser.configure(sampleRate)
    }

    override fun resetEffect() {
        equaliser.reset()
    }

    override fun applyEffect(samples: FloatArray, frames: Int) {
        when {
            centre != ChannelLayout.NONE -> raiseCentre(samples, frames)
            channelCount == 1 -> equaliseMono(samples, frames)
            else -> equaliseFrontPair(samples, frames)
        }
    }

    private fun raiseCentre(samples: FloatArray, frames: Int) {
        var i = 0
        for (frame in 0 until frames) {
            for (channel in 0 until channelCount) {
                samples[i] *= if (channel == centre) CENTRE_GAIN else OTHERS_GAIN
                i++
            }
        }
    }

    private fun equaliseMono(samples: FloatArray, frames: Int) {
        for (i in 0 until frames) samples[i] += equaliser.change(samples[i])
    }

    private fun equaliseFrontPair(samples: FloatArray, frames: Int) {
        var i = 0
        for (frame in 0 until frames) {
            val change = equaliser.change(0.5f * (samples[i] + samples[i + 1]))
            samples[i] += change
            samples[i + 1] += change
            i += channelCount
        }
    }

    private companion object {
        const val CENTRE_GAIN = 1.4125f // +3 dB
        const val OTHERS_GAIN = 0.7079f // -3 dB
    }
}
