// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

/**
 * Where the channels the effects care about sit in one interleaved PCM frame.
 *
 * Media3 hands a processor a channel count and no mask, so this follows the mask its `Util`
 * assigns to each count when it opens the AudioTrack: front left, front right, centre, bass (LFE),
 * then the surrounds. [centre] and [bass] are [NONE] when the layout has no such channel.
 */
internal class ChannelLayout private constructor(
    val channelCount: Int,
    val centre: Int,
    val bass: Int,
) {
    companion object {
        const val NONE: Int = -1

        /** The layout for [channelCount], or null when it is not one the effects know. */
        fun forChannelCount(channelCount: Int): ChannelLayout? =
            when (channelCount) {
                1, 2, 4 -> ChannelLayout(channelCount, centre = NONE, bass = NONE)
                3, 5 -> ChannelLayout(channelCount, centre = 2, bass = NONE)
                6, 7, 8 -> ChannelLayout(channelCount, centre = 2, bass = 3)
                else -> null
            }
    }
}
