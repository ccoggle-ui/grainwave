// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.media3.common.util.UnstableApi
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * "Night sound": brings loud parts down and quiet parts up, around speech that stays put.
 *
 * All channels share one gain, so the sound stage does not move. The level is measured over short
 * blocks and the gain worked out once per block, then drawn as a straight line across the next one.
 * That costs no delay in the sound, only up to 1.4 ms in the reaction to it.
 */
@UnstableApi
class NightSoundAudioProcessor : SwitchableAudioProcessor() {
    private var channelCount = 0
    private var bass = ChannelLayout.NONE
    private var blockFrames = 1

    /** What each channel adds to the measured level. */
    private var weights = FloatArray(0)

    private var levelRate = 0f
    private var attackRate = 0f
    private var releaseRate = 0f
    private var settlingBlocks = 0

    private var blockFrame = 0
    private var blockPower = 0f
    private var blocksHeard = 0
    private var power = 0f
    private var gainDb = 0f
    private var gain = 1f
    private var gainStep = 0f
    private var blockEndGain = 1f

    /** The most gain recent peaks leave room for. */
    private var peakGain = MAX_GAIN
    private var peakGainRecovery = 1f

    override fun configureEffect(sampleRate: Int, layout: ChannelLayout) {
        channelCount = layout.channelCount
        bass = layout.bass
        blockFrames = (sampleRate * BLOCK_SECONDS).roundToInt()
        // Without a centre channel speech sits in both front channels, and counts once.
        val channelWeight = if (channelCount == 2 || channelCount == 4) 0.5f else 1f
        if (weights.size != channelCount) weights = FloatArray(channelCount)
        for (channel in weights.indices) {
            weights[channel] = (if (channel == bass) BASS_WEIGHT else channelWeight) / blockFrames
        }
        val blockSeconds = blockFrames.toFloat() / sampleRate
        levelRate = 1f - exp(-blockSeconds / LEVEL_SECONDS)
        attackRate = 1f - exp(-blockSeconds / ATTACK_SECONDS)
        releaseRate = 1f - exp(-blockSeconds / RELEASE_SECONDS)
        settlingBlocks = (SETTLING_SECONDS / blockSeconds).roundToInt()
        peakGainRecovery = dbToGain(PEAK_RECOVERY_DB_PER_SECOND / sampleRate)
    }

    override fun resetEffect() {
        blockFrame = 0
        blockPower = 0f
        blocksHeard = 0
        power = 0f
        // The first block plays turned down, as nothing is known about it yet. A stream that starts
        // loud, or goes on loud after a flush, then has no burst.
        gainDb = START_DB
        gain = dbToGain(START_DB)
        blockEndGain = gain
        gainStep = 0f
        peakGain = MAX_GAIN
    }

    /**
     * Applies the gain, or less where a peak would go over the limit. Taking the lower of the two,
     * instead of leaving peaks to the limiter that follows, keeps a sudden loud sound from being
     * turned down twice while the gain is still on its way down.
     */
    override fun applyEffect(samples: FloatArray, frames: Int) {
        val channelCount = channelCount
        val bass = bass
        val weights = weights
        var peakGain = peakGain
        var base = 0
        var framesLeft = frames
        while (framesLeft > 0) {
            val run = minOf(framesLeft, blockFrames - blockFrame)
            val step = gainStep
            var gain = gain
            var sum = blockPower
            for (frame in 0 until run) {
                var peak = 0f
                for (channel in 0 until channelCount) {
                    val sample = samples[base + channel]
                    sum += sample * sample * weights[channel]
                    val level = abs(sample)
                    if (level > peak && channel != bass) peak = level
                }
                gain += step
                if (peak * peakGain > PeakLimiter.CEILING) peakGain = PeakLimiter.CEILING / peak
                val applied = minOf(gain, peakGain)
                for (channel in 0 until channelCount) samples[base + channel] *= applied
                peakGain = minOf(peakGain * peakGainRecovery, MAX_GAIN)
                base += channelCount
            }
            this.gain = gain
            blockPower = sum
            blockFrame += run
            framesLeft -= run
            if (blockFrame == blockFrames) finishBlock()
        }
        this.peakGain = peakGain
    }

    /** Moves the gain towards what the block just heard asks for. */
    private fun finishBlock() {
        val settling = blocksHeard < settlingBlocks
        // A plain average at first, so the level is right from the first block on.
        val rate = if (settling) maxOf(levelRate, 1f / (blocksHeard + 1)) else levelRate
        power += (blockPower - power) * rate
        if (power < SILENCE_POWER) power = 0f

        val levelDb = if (power > 0f) DB_PER_LN * ln(power) else SILENCE_DB
        val target = targetGainDb(levelDb)
        // The gain also drops when the sound fades into silence, and that must not be abrupt.
        val louder = target < gainDb && levelDb > BOOST_FULL_DB
        gainDb = when {
            blocksHeard == 0 -> minOf(target, 0f)
            louder && settling -> target
            louder -> gainDb + (target - gainDb) * attackRate
            else -> gainDb + (target - gainDb) * releaseRate
        }
        if (settling) blocksHeard++

        gain = blockEndGain
        blockEndGain = dbToGain(gainDb)
        gainStep = (blockEndGain - gain) / blockFrames
        blockFrame = 0
        blockPower = 0f
    }

    /** The gain in dB for a steady sound at [levelDb] dBFS RMS. */
    private fun targetGainDb(levelDb: Float): Float {
        val levelled = SPEECH_GAIN_DB + (levelDb - SPEECH_DB) * LEVELLING_SLOPE
        val audible = ((levelDb - SILENCE_DB) / (BOOST_FULL_DB - SILENCE_DB)).coerceIn(0f, 1f)
        return minOf(levelled, BOOST_DB * audible)
    }

    private fun dbToGain(db: Float): Float = exp(db * LN_PER_DB)

    private companion object {
        /** Up to here nothing is raised, so hiss stays where it is. */
        const val SILENCE_DB = -60f

        /** From here up quiet sound gets all of [BOOST_DB], until [LEVELLING_SLOPE] asks for less. */
        const val BOOST_FULL_DB = -50f
        const val BOOST_DB = 8f

        /** A steady sound at speech level gains 2 dB; the peaks of real speech bring that to 0. */
        const val SPEECH_DB = -24f
        const val SPEECH_GAIN_DB = 2f

        /** Each dB louder comes out as 0.44 dB louder. */
        const val LEVELLING_SLOPE = -0.56f

        const val START_DB = -9f

        const val BLOCK_SECONDS = 1f / 1_500f
        const val LEVEL_SECONDS = 0.005f
        const val ATTACK_SECONDS = 0.003f
        const val RELEASE_SECONDS = 0.35f
        const val SETTLING_SECONDS = 0.01f

        /** Above any gain asked for, so no limit at all. */
        const val MAX_GAIN = 4f
        const val PEAK_RECOVERY_DB_PER_SECOND = 40f

        /** -24 dB: a rumble on its own can take the boost away, but hardly turns voices down. */
        const val BASS_WEIGHT = 0.004f

        const val SILENCE_POWER = 1e-7f
        const val DB_PER_LN = 4.342945f // 10 / ln(10)
        const val LN_PER_DB = 0.1151293f // ln(10) / 20
    }
}
