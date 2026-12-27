// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import kotlin.math.floor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveStreamInfoTest {

    @Test
    fun `startup burst divides bytes by buffered media time, not wall time`() {
        val estimator = LiveStreamInfoEstimator()

        // Server delivers 5 s of an 8 Mbps stream (5 MB) in a single 1 s wall-time burst
        // (40 Mbps wall-clock throughput). Media-time bitrate must still read 8.0 Mbps.
        estimator.sampleBitrate(bufferedPositionMs = 0L, totalBytesReceived = 0L)
        estimator.sampleBitrate(bufferedPositionMs = 5_000L, totalBytesReceived = 5_000_000L)

        assertEquals(8_000_000L, estimator.bitrateBps)

        // Following steady playback keeps the reading at 8.0 Mbps.
        for (sec in 6..12) {
            estimator.sampleBitrate(bufferedPositionMs = sec * 1_000L, totalBytesReceived = sec * 1_000_000L)
        }
        assertEquals(8_000_000L, estimator.bitrateBps)
    }

    @Test
    fun `steady stream emits after 4s, rounds to 0_1 Mbps, and slides over ~10s of media`() {
        val estimator = LiveStreamInfoEstimator()
        // 8.24 Mbps = 1_030_000 bytes/s -> rounds to 8.2 Mbps (8_200_000 bps).
        val bytesPerSec = 1_030_000L

        estimator.sampleBitrate(bufferedPositionMs = 1_000L, totalBytesReceived = bytesPerSec)
        assertNull(estimator.bitrateBps)
        estimator.sampleBitrate(bufferedPositionMs = 2_000L, totalBytesReceived = bytesPerSec * 2)
        assertNull(estimator.bitrateBps)
        estimator.sampleBitrate(bufferedPositionMs = 3_000L, totalBytesReceived = bytesPerSec * 3)
        assertNull(estimator.bitrateBps)
        estimator.sampleBitrate(bufferedPositionMs = 4_000L, totalBytesReceived = bytesPerSec * 4)
        assertNull(estimator.bitrateBps)

        // 4 s of media spanned (1 s -> 5 s): first reading appears, rounded to 0.1 Mbps.
        estimator.sampleBitrate(bufferedPositionMs = 5_000L, totalBytesReceived = bytesPerSec * 5)
        assertEquals(8_200_000L, estimator.bitrateBps)

        // Continue to 11 s at 8.24 Mbps, then drop to 4.0 Mbps (500_000 bytes/s) for 10 s.
        var totalBytes = bytesPerSec * 5
        var bufMs = 5_000L
        repeat(6) {
            bufMs += 1_000L
            totalBytes += bytesPerSec
            estimator.sampleBitrate(bufMs, totalBytes)
        }
        assertEquals(8_200_000L, estimator.bitrateBps)

        repeat(10) {
            bufMs += 1_000L
            totalBytes += 500_000L
            estimator.sampleBitrate(bufMs, totalBytes)
        }
        assertEquals(4_000_000L, estimator.bitrateBps)
    }

    @Test
    fun `seek, timeline jump and discontinuity keep measured values and restart sampling cleanly`() {
        val estimator = LiveStreamInfoEstimator()
        for (sec in 0..5) {
            estimator.sampleBitrate(bufferedPositionMs = sec * 1_000L, totalBytesReceived = sec * 1_000_000L)
            estimator.sampleFrameRate(positionMs = sec * 1_000L, outputFrameCount = sec * 30L)
        }
        assertEquals(8_000_000L, estimator.bitrateBps)
        assertEquals(30f, estimator.frameRate)

        // Backward seek: previously measured values survive, window restarts.
        estimator.sampleBitrate(bufferedPositionMs = 2_000L, totalBytesReceived = 5_500_000L)
        estimator.sampleFrameRate(positionMs = 2_000L, outputFrameCount = 155L)
        assertEquals(8_000_000L, estimator.bitrateBps)
        assertEquals(30f, estimator.frameRate)

        // Forward timeline jump (> 20 s buffered / > 5 s playback): ignored, values stay intact.
        estimator.sampleBitrate(bufferedPositionMs = 60_000L, totalBytesReceived = 6_000_000L)
        estimator.sampleFrameRate(positionMs = 60_000L, outputFrameCount = 160L)
        assertEquals(8_000_000L, estimator.bitrateBps)
        assertEquals(30f, estimator.frameRate)

        // Explicit discontinuity followed by steady playback at a new rate updates cleanly after 4 s.
        estimator.onDiscontinuity()
        assertEquals(8_000_000L, estimator.bitrateBps)
        assertEquals(30f, estimator.frameRate)

        for (sec in 0..4) {
            estimator.sampleBitrate(
                bufferedPositionMs = 100_000L + sec * 1_000L,
                totalBytesReceived = 10_000_000L + sec * 750_000L,
            )
            estimator.sampleFrameRate(
                positionMs = 100_000L + sec * 1_000L,
                outputFrameCount = 500L + sec * 25L,
            )
        }
        assertEquals(6_000_000L, estimator.bitrateBps)
        assertEquals(25f, estimator.frameRate)
    }

    @Test
    fun `source change preserves measured values across swap, while resetAll clears them`() {
        val estimator = LiveStreamInfoEstimator()
        for (sec in 0..5) {
            estimator.sampleBitrate(bufferedPositionMs = sec * 1_000L, totalBytesReceived = sec * 1_000_000L)
            estimator.sampleFrameRate(positionMs = sec * 1_000L, outputFrameCount = sec * 50L)
        }
        assertEquals(8_000_000L, estimator.bitrateBps)
        assertEquals(50f, estimator.frameRate)

        // Same-tune source swap (.ts -> timeshift HLS): byte count and position start over,
        // existing values stay until the new source has enough steady media.
        estimator.onSourceChanged()
        assertEquals(8_000_000L, estimator.bitrateBps)
        assertEquals(50f, estimator.frameRate)

        estimator.sampleBitrate(bufferedPositionMs = 120_000L, totalBytesReceived = 0L)
        estimator.sampleBitrate(bufferedPositionMs = 122_000L, totalBytesReceived = 1_500_000L)
        assertEquals(8_000_000L, estimator.bitrateBps)

        // Once 4 s of media arrive on the new source, the reading updates to 6.0 Mbps.
        estimator.sampleBitrate(bufferedPositionMs = 124_000L, totalBytesReceived = 3_000_000L)
        assertEquals(6_000_000L, estimator.bitrateBps)

        // New tune / variant step-down / stop clears everything.
        estimator.resetAll()
        assertNull(estimator.bitrateBps)
        assertNull(estimator.frameRate)
    }

    @Test
    fun `keyframe-skip counter jump is thrown away both before and after locking`() {
        // Before any frame rate is known: thousands of dropped buffers in one step must not produce a rate.
        val early = LiveStreamInfoEstimator()
        early.sampleFrameRate(positionMs = 1_000L, outputFrameCount = 30L)
        early.sampleFrameRate(positionMs = 2_000L, outputFrameCount = 60L)
        early.sampleFrameRate(positionMs = 3_000L, outputFrameCount = 3_500L)
        assertNull(early.frameRate)

        // Subsequent steady playback recovers and locks onto 30 fps.
        for (sec in 1..4) {
            early.sampleFrameRate(positionMs = 3_000L + sec * 1_000L, outputFrameCount = 3_500L + sec * 30L)
        }
        assertEquals(30f, early.frameRate)

        // After locking: both a large counter jump and a droppedToKeyframeCount bump preserve 30 fps.
        early.sampleFrameRate(positionMs = 8_000L, outputFrameCount = 6_200L)
        assertEquals(30f, early.frameRate)
        early.sampleFrameRate(positionMs = 9_000L, outputFrameCount = 6_290L, droppedToKeyframeCount = 1)
        assertEquals(30f, early.frameRate)
    }

    @Test
    fun `distinguishes 59_94 from 60 fps`() {
        val ntsc = LiveStreamInfoEstimator()
        val integer = LiveStreamInfoEstimator()
        val ntscRate = 60_000.0 / 1_001.0

        for (sec in 0..20) {
            val posMs = sec * 1_000L
            ntsc.sampleFrameRate(positionMs = posMs, outputFrameCount = floor(sec * ntscRate).toLong())
            integer.sampleFrameRate(positionMs = posMs, outputFrameCount = sec * 60L)
        }

        assertEquals(60_000f / 1_001f, ntsc.frameRate)
        assertEquals(60f, integer.frameRate)
        assertNotEquals(ntsc.frameRate, integer.frameRate)
    }

    @Test
    fun `unknown and implausible inputs stay null`() {
        val estimator = LiveStreamInfoEstimator()
        assertNull(estimator.bitrateBps)
        assertNull(estimator.frameRate)

        // Stagnant buffer and zero bytes stay null.
        repeat(6) {
            estimator.sampleBitrate(bufferedPositionMs = 2_000L, totalBytesReceived = 0L)
        }
        assertNull(estimator.bitrateBps)

        // Implausibly high bitrate (> 100 Mbps) is ignored.
        estimator.sampleBitrate(bufferedPositionMs = 2_000L, totalBytesReceived = 0L)
        estimator.sampleBitrate(bufferedPositionMs = 6_000L, totalBytesReceived = 100_000_000L) // 200 Mbps
        assertNull(estimator.bitrateBps)

        // Implausibly low bitrate (< 50 kbps) is ignored.
        estimator.resetAll()
        estimator.sampleBitrate(bufferedPositionMs = 0L, totalBytesReceived = 0L)
        estimator.sampleBitrate(bufferedPositionMs = 5_000L, totalBytesReceived = 5_000L) // 8 kbps
        assertNull(estimator.bitrateBps)

        // Off-standard frame rate (40 fps) stays null.
        for (sec in 0..6) {
            estimator.sampleFrameRate(positionMs = sec * 1_000L, outputFrameCount = sec * 40L)
        }
        assertNull(estimator.frameRate)

        // Zero frames (audio-only) stays null.
        estimator.resetAll()
        for (sec in 0..6) {
            estimator.sampleFrameRate(positionMs = sec * 1_000L, outputFrameCount = 0L)
        }
        assertNull(estimator.frameRate)

        // Invalid snap inputs stay null.
        assertNull(snapToStandardFrameRate(0f))
        assertNull(snapToStandardFrameRate(-1f))
        assertNull(snapToStandardFrameRate(Float.NaN))
        assertNull(snapToStandardFrameRate(40f))
    }

    @Test
    fun `codec, dynamic range, and reused audio labels format expected strings and omit SDR`() {
        assertEquals("H.264", videoCodecLabel(MimeTypes.VIDEO_H264, null))
        assertEquals("HEVC", videoCodecLabel(MimeTypes.VIDEO_H265, null))
        assertEquals("MPEG-2", videoCodecLabel("video/mpeg2", null))
        assertEquals("AV1", videoCodecLabel(MimeTypes.VIDEO_AV1, null))
        assertEquals("HEVC", videoCodecLabel(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.08.06"))
        assertNull(videoCodecLabel(null, null))

        assertEquals("HDR10", videoDynamicRangeLabel(MimeTypes.VIDEO_H265, null, C.COLOR_TRANSFER_ST2084))
        assertEquals("HLG", videoDynamicRangeLabel(MimeTypes.VIDEO_H265, null, C.COLOR_TRANSFER_HLG))
        assertEquals("Dolby Vision", videoDynamicRangeLabel(MimeTypes.VIDEO_DOLBY_VISION, null, C.COLOR_TRANSFER_ST2084))
        assertNull(videoDynamicRangeLabel(MimeTypes.VIDEO_H264, null, C.COLOR_TRANSFER_SDR))
        assertNull(videoDynamicRangeLabel(MimeTypes.VIDEO_H264, null, null))

        assertEquals("AC-3", audioCodecLabel(MimeTypes.AUDIO_AC3, null))
        assertEquals("5.1", channelCountLabel(6))
        assertNull(channelCountLabel(0))
    }
}
