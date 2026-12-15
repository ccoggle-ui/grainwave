// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LiveFrameRateEstimatorTest {

    /**
     * Rendered frames of a stream with [frameDurationUs] per frame, where only every [renderEvery]th
     * output frame is rendered (the rest are dropped to fit a slower display).
     */
    private fun renderedPoints(
        frameDurationUs: Double,
        renderedFrames: Int,
        renderEvery: Int = 1,
        jitterUs: List<Long> = listOf(0L),
    ): List<FrameRateSamplePoint> = List(renderedFrames) { index ->
        val outputFrame = index.toLong() * renderEvery
        FrameRateSamplePoint(
            presentationTimeUs = (outputFrame * frameDurationUs).toLong() + jitterUs[index % jitterUs.size],
            outputFrameCount = outputFrame,
        )
    }

    @Test
    fun estimates29_97() {
        assertEquals(30000f / 1001f, estimateFrameRateFromSample(renderedPoints(1_001_000.0 / 30, 90)))
    }

    @Test
    fun estimates59_94() {
        assertEquals(60000f / 1001f, estimateFrameRateFromSample(renderedPoints(1_001_000.0 / 60, 90)))
    }

    @Test
    fun estimates25() {
        assertEquals(25f, estimateFrameRateFromSample(renderedPoints(40_000.0, 90)))
    }

    @Test
    fun estimates23_976DespiteTimestampJitter() {
        val points = renderedPoints(1_001_000.0 / 24, 90, jitterUs = listOf(-1_200L, 800L, 0L, -400L, 400L))
        assertEquals(24000f / 1001f, estimateFrameRateFromSample(points))
    }

    @Test
    fun countsDroppedFramesSoASlowerDisplayDoesNotHalveTheRate() {
        // A 59.94 stream on a 29.97 Hz display: the renderer drops every other frame. Rendered
        // timestamps alone would read 29.97; counting output frames keeps the stream's 59.94.
        val points = renderedPoints(1_001_000.0 / 60, 90, renderEvery = 2)
        assertEquals(60000f / 1001f, estimateFrameRateFromSample(points))
    }

    @Test
    fun returnsNullWhenTooFewFrames() {
        assertNull(estimateFrameRateFromSample(renderedPoints(40_000.0, 10)))
        assertNull(estimateFrameRateFromSample(emptyList()))
    }

    @Test
    fun returnsNullAcrossADiscontinuityGap() {
        val points = renderedPoints(40_000.0, 90).toMutableList()
        points[45] = points[45].copy(presentationTimeUs = points[45].presentationTimeUs + 5_000_000L)
        assertNull(estimateFrameRateFromSample(points))
    }

    @Test
    fun returnsNullForOffStandardRate() {
        assertNull(estimateFrameRateFromSample(renderedPoints(25_000.0, 90)))
    }

    @Test
    fun samplerSkipsWarmupAndRestartsAfterAGap() {
        val sampler = FrameRateTimestampSampler(maxSamples = 40, warmupFrames = 5)
        var time = 0L
        var count = 0L
        fun next(stepUs: Long = 40_000L): List<FrameRateSamplePoint>? {
            time += stepUs
            count++
            return sampler.offer(time, count)
        }
        repeat(5) { assertNull(next()) } // warmup
        repeat(20) { assertNull(next()) }
        assertNull(next(stepUs = 3_000_000L)) // gap: the sample restarts at this frame
        repeat(38) { assertNull(next()) }
        val sample = next()
        assertNotNull(sample)
        assertEquals(40, sample!!.size)
        assertEquals(25f, estimateFrameRateFromSample(sample))
        assertNull(next()) // completed: ignores further frames until reset
    }

    @Test
    fun snapsNearStandardRatesToExactStandardValuesOnly() {
        assertEquals(30000f / 1001f, snapToStandardFrameRate(29.9f))
        assertEquals(60000f / 1001f, snapToStandardFrameRate(59.8f))
        assertEquals(25f, snapToStandardFrameRate(25.2f))
        assertNull(snapToStandardFrameRate(40f))
        assertNull(snapToStandardFrameRate(0f))
        assertNull(snapToStandardFrameRate(Float.NaN))
    }
}
