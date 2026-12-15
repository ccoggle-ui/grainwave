// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoStallDetectorTest {
    private val detector = VideoStallDetector(stallAfterMs = 4_000L, firstFrameAfterMs = 8_000L)

    private fun sample(
        nowMs: Long,
        video: Long,
        audio: Long = nowMs / 20,
        position: Long = nowMs,
        eligible: Boolean = true,
    ) = detector.sample(nowMs, video, audio, position, eligible)

    @Test
    fun `video frozen with audio advancing fires once after the wait`() {
        assertFalse(sample(0, video = 100))
        assertFalse(sample(3_900, video = 100))
        assertTrue(sample(4_000, video = 100))
        assertFalse(sample(4_500, video = 100))
    }

    @Test
    fun `a frame resets the wait`() {
        assertFalse(sample(0, video = 100))
        assertFalse(sample(3_500, video = 101))
        assertFalse(sample(7_000, video = 101))
        assertTrue(sample(7_500, video = 101))
    }

    @Test
    fun `no audio or position progress never fires`() {
        assertFalse(detector.sample(0, 100, 50, 1_000, true))
        assertFalse(detector.sample(10_000, 100, 52, 1_200, true))
    }

    @Test
    fun `an ineligible sample restarts the wait`() {
        assertFalse(sample(0, video = 100))
        assertFalse(sample(3_000, video = 100, eligible = false))
        assertFalse(sample(6_500, video = 100))
        assertTrue(sample(7_000, video = 100))
    }

    @Test
    fun `before the first frame the longer wait applies`() {
        assertFalse(sample(0, video = 0))
        assertFalse(sample(7_900, video = 0))
        assertTrue(sample(8_000, video = 0))
    }

    @Test
    fun `a restarted decoder counter restarts the wait and reset allows a new stall`() {
        assertFalse(sample(0, video = 500))
        assertTrue(sample(4_000, video = 500))
        assertFalse(sample(4_100, video = 12))
        assertTrue(sample(8_100, video = 12))
        detector.reset()
        assertFalse(sample(9_000, video = 12))
        assertTrue(sample(13_000, video = 12))
    }

    @Test
    fun `a saved entry applies only for the same build within the ttl`() {
        val ttl = StalledVideoDecoders.TTL_MS
        val saved = "google/tangorpro/tangorpro:15/BP1A:user/release-keys|1000"
        assertTrue(StalledVideoDecoders.isEntryCurrent(saved, "google/tangorpro/tangorpro:15/BP1A:user/release-keys", 1_000L + ttl))
        assertFalse(StalledVideoDecoders.isEntryCurrent(saved, "google/tangorpro/tangorpro:15/BP2A:user/release-keys", 2_000L))
        assertFalse(StalledVideoDecoders.isEntryCurrent(saved, "google/tangorpro/tangorpro:15/BP1A:user/release-keys", 1_001L + ttl))
        assertFalse(StalledVideoDecoders.isEntryCurrent("garbage", "x", 0L))
        assertFalse(StalledVideoDecoders.isEntryCurrent(null, "x", 0L))
    }

    @Test
    fun `steady video fires once after ten seconds of new frames and a gap restarts the count`() {
        val steady = SteadyVideoDetector(steadyForMs = 10_000L)
        assertFalse(steady.sample(0, 10, eligible = true))
        assertFalse(steady.sample(5_000, 310, eligible = true))
        assertFalse(steady.sample(6_000, 310, eligible = true))
        assertFalse(steady.sample(15_000, 900, eligible = true))
        assertTrue(steady.sample(16_000, 960, eligible = true))
        assertFalse(steady.sample(30_000, 1_800, eligible = true))
        steady.reset()
        assertFalse(steady.sample(31_000, 5, eligible = false))
        assertFalse(steady.sample(31_500, 35, eligible = true))
    }

    @Test
    fun `a decoder dropping most frames over a window fires, one that drops few does not`() {
        val drops = DropRateDetector(windowMs = 6_000L, minFrames = 100L, dropShare = 0.4)
        assertFalse(drops.sample(0, rendered = 0, dropped = 0, eligible = true))
        assertFalse(drops.sample(5_000, rendered = 120, dropped = 100, eligible = true))
        assertTrue(drops.sample(6_000, rendered = 150, dropped = 150, eligible = true))
        assertFalse(drops.sample(12_000, rendered = 300, dropped = 300, eligible = true))

        val healthy = DropRateDetector(windowMs = 6_000L, minFrames = 100L, dropShare = 0.4)
        assertFalse(healthy.sample(0, 0, 0, eligible = true))
        assertFalse(healthy.sample(6_000, rendered = 350, dropped = 10, eligible = true))

        val idle = DropRateDetector(windowMs = 6_000L, minFrames = 100L, dropShare = 0.4)
        assertFalse(idle.sample(0, 0, 0, eligible = true))
        assertFalse(idle.sample(6_000, rendered = 20, dropped = 30, eligible = true))
    }

    @Test
    fun `a remembered version applies only for the same build within the ttl`() {
        val saved = "p720_60|google/tangorpro:15/BP1A|1000"
        assertTrue(StreamVariantMemory.isCurrent(saved, "google/tangorpro:15/BP1A", 1_000L + StreamVariantMemory.TTL_MS))
        assertFalse(StreamVariantMemory.isCurrent(saved, "google/tangorpro:15/BP2A", 2_000L))
        assertFalse(StreamVariantMemory.isCurrent(saved, "google/tangorpro:15/BP1A", 1_001L + StreamVariantMemory.TTL_MS))
        assertFalse(StreamVariantMemory.isCurrent("p720_60", "x", 0L))
    }

    @Test
    fun `stalled decoders are remembered and can be cleared`() {
        StalledVideoDecoders.clearForTest()
        assertTrue(StalledVideoDecoders.add("c2.vendor.h264.decoder"))
        assertFalse(StalledVideoDecoders.add("c2.vendor.h264.decoder"))
        assertTrue(StalledVideoDecoders.contains("c2.vendor.h264.decoder"))
        StalledVideoDecoders.clearForTest()
        assertFalse(StalledVideoDecoders.contains("c2.vendor.h264.decoder"))
    }
}
