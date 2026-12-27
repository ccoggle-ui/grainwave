// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Technical metadata for the active live stream (resolution, frame rate, video codec,
 * non-SDR dynamic range, measured total bitrate, and selected audio track codec/layout).
 *
 * Every field is null when unknown; [dynamicRange] is also null for SDR streams.
 */
data class LiveStreamInfo(
    val width: Int? = null,
    val height: Int? = null,
    val frameRate: Float? = null,
    val videoCodec: String? = null,
    val dynamicRange: String? = null,
    val bitrateBps: Long? = null,
    val audioCodec: String? = null,
    val audioChannels: String? = null,
)

private val STANDARD_FRAME_RATES: FloatArray =
    floatArrayOf(
        24_000f / 1_001f,
        24f,
        25f,
        30_000f / 1_001f,
        30f,
        50f,
        60_000f / 1_001f,
        60f,
    )

/**
 * Snaps [estimatedFps] to the nearest standard broadcast frame rate when within 1.5% of it,
 * returning null for off-standard estimates rather than guessing.
 */
internal fun snapToStandardFrameRate(estimatedFps: Float): Float? {
    if (!estimatedFps.isFinite() || estimatedFps <= 0f) return null
    var nearest = Float.NaN
    var nearestRelativeError = Double.POSITIVE_INFINITY
    for (standard in STANDARD_FRAME_RATES) {
        val relativeError = abs(estimatedFps.toDouble() - standard.toDouble()) / standard.toDouble()
        if (relativeError < nearestRelativeError) {
            nearest = standard
            nearestRelativeError = relativeError
        }
    }
    return if (nearestRelativeError <= 0.015) nearest else null
}

/** Rounds [rawBps] to the nearest 0.1 Mbps (100,000 bps) so the UI flow stays calm. */
internal fun roundBitrateBps(rawBps: Long): Long =
    ((rawBps + BITRATE_ROUND_STEP_BPS / 2L) / BITRATE_ROUND_STEP_BPS) * BITRATE_ROUND_STEP_BPS

private const val BITRATE_ROUND_STEP_BPS: Long = 100_000L

/** Short viewer-facing video codec label from Media3 MIME / RFC 6381 codecs, or null when unknown. */
internal fun videoCodecLabel(
    sampleMimeType: String?,
    codecs: String?,
): String? {
    val mime = sampleMimeType?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    val codec = codecs?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
    return when {
        mime == MimeTypes.VIDEO_H264 || codec?.startsWith("avc") == true -> "H.264"
        mime == MimeTypes.VIDEO_H265 ||
            mime == MimeTypes.VIDEO_MV_HEVC ||
            codec?.startsWith("hvc") == true ||
            codec?.startsWith("hev") == true -> "HEVC"
        mime == "video/mpeg2" || codec?.startsWith("mp2v") == true -> "MPEG-2"
        mime == MimeTypes.VIDEO_AV1 || codec?.startsWith("av01") == true -> "AV1"
        mime == MimeTypes.VIDEO_VP9 || codec?.startsWith("vp09") == true || codec == "vp9" -> "VP9"
        mime == MimeTypes.VIDEO_VP8 || codec?.startsWith("vp08") == true || codec == "vp8" -> "VP8"
        mime == MimeTypes.VIDEO_DOLBY_VISION ->
            when {
                codec?.startsWith("dvav") == true || codec?.startsWith("dva1") == true -> "H.264"
                codec?.startsWith("dav1") == true -> "AV1"
                codec?.startsWith("dvhe") == true || codec?.startsWith("dvh1") == true -> "HEVC"
                else -> "Dolby Vision"
            }
        mime == MimeTypes.VIDEO_MP4V || codec?.startsWith("mp4v") == true -> "MPEG-4"
        mime == "video/mpeg" -> "MPEG"
        mime == MimeTypes.VIDEO_H263 -> "H.263"
        mime == "video/wvc1" -> "VC-1"
        codec != null -> codec.uppercase(Locale.US)
        mime != null -> mime.substringAfter("video/").uppercase(Locale.US)
        else -> null
    }
}

/** Short dynamic range label for HDR video formats, or null for SDR / unknown. */
internal fun videoDynamicRangeLabel(format: Format): String? =
    videoDynamicRangeLabel(
        sampleMimeType = format.sampleMimeType,
        codecs = format.codecs,
        colorTransfer = format.colorInfo?.colorTransfer,
    )

internal fun videoDynamicRangeLabel(
    sampleMimeType: String?,
    codecs: String?,
    colorTransfer: Int?,
): String? {
    val mime = sampleMimeType?.trim()?.lowercase(Locale.US)
    val codec = codecs?.trim()?.lowercase(Locale.US)
    if (mime == MimeTypes.VIDEO_DOLBY_VISION ||
        (codec != null &&
            (codec.startsWith("dvhe") ||
                codec.startsWith("dvh1") ||
                codec.startsWith("dvav") ||
                codec.startsWith("dva1") ||
                codec.startsWith("dav1")))
    ) {
        return "Dolby Vision"
    }
    return when (colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10"
        C.COLOR_TRANSFER_HLG -> "HLG"
        else -> null
    }
}

/**
 * Pure estimator for live stream bitrate and frame rate when the container declares neither
 * (typical for live MPEG-TS).
 *
 * Bitrate divides received bytes by the media time those bytes added to the buffer (not wall time,
 * so startup bursts do not inflate the reading) over a ~10 s sliding media window, emitting the
 * first value after ~4 s and rounding to 0.1 Mbps. Frame rate divides video output frames
 * (rendered + dropped + skipped) by the playback position spanned during steady playback, snapped
 * to a standard broadcast rate.
 *
 * Seeks, discontinuities, source changes, keyframe-skip counter jumps and implausible results
 * reset the active sample window while preserving previously measured values until a fresh tune,
 * recording, stop, or variant change calls [resetAll].
 */
internal class LiveStreamInfoEstimator {
    private val bufPosMs = LongArray(BITRATE_RING_CAPACITY)
    private val bufBytes = LongArray(BITRATE_RING_CAPACITY)
    private var ringHead: Int = 0
    private var ringSize: Int = 0

    private var frameAnchorPosMs: Long = UNSET
    private var frameAnchorCount: Long = 0L
    private var lastFramePosMs: Long = UNSET
    private var lastFrameCount: Long = 0L
    private var lastDroppedToKeyframe: Int = -1

    /** Last plausible measured total bitrate (rounded to 0.1 Mbps), or null until enough media arrives. */
    var bitrateBps: Long? = null
        private set

    /** Last plausible measured frame rate snapped to a standard broadcast rate, or null when unknown. */
    var frameRate: Float? = null
        private set

    /** Discards in-flight sample windows after a seek, pause, or discontinuity; keeps measured values. */
    fun onDiscontinuity() {
        clearBitrateWindow()
        clearFrameWindow()
    }

    /** Discards in-flight sample windows after a same-tune source swap (e.g. `.ts` <-> HLS); keeps measured values. */
    fun onSourceChanged() {
        clearBitrateWindow()
        clearFrameWindow()
    }

    /** Clears both sample windows and published measurements (new tune, recording, stop, or variant change). */
    fun resetAll() {
        clearBitrateWindow()
        clearFrameWindow()
        bitrateBps = null
        frameRate = null
    }

    /**
     * Records one `(bufferedPositionMs, totalBytesReceived)` observation for the active source.
     * Both values should be monotonic within a source (period-relative buffered position for HLS).
     */
    fun sampleBitrate(
        bufferedPositionMs: Long,
        totalBytesReceived: Long,
    ) {
        if (bufferedPositionMs < 0L || totalBytesReceived < 0L) return
        if (ringSize == 0) {
            pushBitratePoint(bufferedPositionMs, totalBytesReceived)
            return
        }
        val prevBuf = bufPosAt(ringSize - 1)
        val prevBytes = bufBytesAt(ringSize - 1)
        val deltaBuf = bufferedPositionMs - prevBuf
        val deltaBytes = totalBytesReceived - prevBytes
        if (deltaBytes < 0L || deltaBuf < 0L || deltaBuf > MAX_BUFFERED_STEP_MS) {
            clearBitrateWindow()
            pushBitratePoint(bufferedPositionMs, totalBytesReceived)
            return
        }
        if (deltaBuf == 0L) return

        pushBitratePoint(bufferedPositionMs, totalBytesReceived)
        while (ringSize > 2 && bufferedPositionMs - bufPosAt(1) >= BITRATE_WINDOW_MS) {
            popOldestBitratePoint()
        }

        val spanMs = bufferedPositionMs - bufPosAt(0)
        val windowBytes = totalBytesReceived - bufBytesAt(0)
        if (spanMs < BITRATE_MIN_SPAN_MS || windowBytes <= 0L) return

        val rawBps = (windowBytes.toDouble() * 8_000.0 / spanMs.toDouble()).roundToLong()
        if (rawBps !in MIN_PLAUSIBLE_BITRATE_BPS..MAX_PLAUSIBLE_BITRATE_BPS) return
        bitrateBps = roundBitrateBps(rawBps)
    }

    /**
     * Records one steady-playback observation of `(positionMs, outputFrameCount)` where
     * `outputFrameCount = rendered + dropped + skipped`.
     */
    fun sampleFrameRate(
        positionMs: Long,
        outputFrameCount: Long,
        droppedToKeyframeCount: Int = 0,
    ) {
        if (positionMs < 0L || outputFrameCount < 0L) return
        if (frameAnchorPosMs == UNSET) {
            startFrameWindow(positionMs, outputFrameCount, droppedToKeyframeCount)
            return
        }
        val deltaPosMs = positionMs - lastFramePosMs
        val deltaFrames = outputFrameCount - lastFrameCount
        val keyframeSkipped = lastDroppedToKeyframe >= 0 && droppedToKeyframeCount != lastDroppedToKeyframe
        if (keyframeSkipped ||
            deltaPosMs < 0L ||
            deltaPosMs > MAX_FRAME_STEP_MS ||
            deltaFrames < 0L ||
            (deltaPosMs == 0L && deltaFrames > 0L) ||
            (deltaPosMs >= MIN_STALL_RESET_MS && deltaFrames == 0L)
        ) {
            startFrameWindow(positionMs, outputFrameCount, droppedToKeyframeCount)
            return
        }
        if (deltaPosMs == 0L) return

        val stepFps = deltaFrames.toDouble() * 1_000.0 / deltaPosMs.toDouble()
        if (stepFps > MAX_PLAUSIBLE_STEP_FPS) {
            startFrameWindow(positionMs, outputFrameCount, droppedToKeyframeCount)
            return
        }

        lastFramePosMs = positionMs
        lastFrameCount = outputFrameCount
        lastDroppedToKeyframe = droppedToKeyframeCount

        val spanMs = positionMs - frameAnchorPosMs
        val totalFrames = outputFrameCount - frameAnchorCount
        if (spanMs < FRAME_RATE_MIN_SPAN_MS || totalFrames < FRAME_RATE_MIN_FRAMES) return

        val estimatedFps = (totalFrames.toDouble() * 1_000.0 / spanMs.toDouble()).toFloat()
        snapToStandardFrameRate(estimatedFps)?.let { frameRate = it }
    }

    private fun clearBitrateWindow() {
        ringHead = 0
        ringSize = 0
    }

    private fun clearFrameWindow() {
        frameAnchorPosMs = UNSET
        frameAnchorCount = 0L
        lastFramePosMs = UNSET
        lastFrameCount = 0L
        lastDroppedToKeyframe = -1
    }

    private fun startFrameWindow(
        positionMs: Long,
        outputFrameCount: Long,
        droppedToKeyframeCount: Int,
    ) {
        frameAnchorPosMs = positionMs
        frameAnchorCount = outputFrameCount
        lastFramePosMs = positionMs
        lastFrameCount = outputFrameCount
        lastDroppedToKeyframe = droppedToKeyframeCount
    }

    private fun pushBitratePoint(
        bufferedPositionMs: Long,
        bytes: Long,
    ) {
        if (ringSize == BITRATE_RING_CAPACITY) {
            popOldestBitratePoint()
        }
        val slot = (ringHead + ringSize) % BITRATE_RING_CAPACITY
        bufPosMs[slot] = bufferedPositionMs
        bufBytes[slot] = bytes
        ringSize++
    }

    private fun popOldestBitratePoint() {
        if (ringSize == 0) return
        ringHead = (ringHead + 1) % BITRATE_RING_CAPACITY
        ringSize--
    }

    private fun bufPosAt(offset: Int): Long = bufPosMs[(ringHead + offset) % BITRATE_RING_CAPACITY]

    private fun bufBytesAt(offset: Int): Long = bufBytes[(ringHead + offset) % BITRATE_RING_CAPACITY]

    internal companion object {
        const val BITRATE_WINDOW_MS: Long = 10_000L
        const val BITRATE_MIN_SPAN_MS: Long = 4_000L
        const val MAX_BUFFERED_STEP_MS: Long = 20_000L
        const val MIN_PLAUSIBLE_BITRATE_BPS: Long = 50_000L
        const val MAX_PLAUSIBLE_BITRATE_BPS: Long = 100_000_000L

        const val FRAME_RATE_MIN_SPAN_MS: Long = 4_000L
        const val FRAME_RATE_MIN_FRAMES: Long = 30L
        const val MAX_FRAME_STEP_MS: Long = 5_000L
        const val MIN_STALL_RESET_MS: Long = 500L
        const val MAX_PLAUSIBLE_STEP_FPS: Double = 150.0

        private const val BITRATE_RING_CAPACITY: Int = 32
        private const val UNSET: Long = -1L
    }
}

/**
 * Thread-safe byte counter attached to every [HttpDataSource] created by
 * `DelegatingHttpDataSourceFactory`. Each [startSource] allocates a fresh counter bucket so late
 * callbacks from a closing loader thread can never pollute the next source's count.
 */
internal class SourceTransferByteCounter {
    private class Bucket {
        val bytes = AtomicLong(0L)
    }

    @Volatile
    private var active: Bucket = Bucket()

    /** Set false on multi-view tiles to avoid counting bytes when stream info is not observed. */
    @Volatile
    var enabled: Boolean = true

    fun startSource() {
        active = Bucket()
    }

    fun bytesReceived(): Long = active.bytes.get()

    fun attachTo(dataSource: HttpDataSource) {
        val bucket = active
        dataSource.addTransferListener(
            object : TransferListener {
                override fun onTransferInitializing(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) = Unit

                override fun onTransferStart(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) = Unit

                override fun onBytesTransferred(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                    bytesTransferred: Int,
                ) {
                    if (enabled && bytesTransferred > 0) {
                        bucket.bytes.addAndGet(bytesTransferred.toLong())
                    }
                }

                override fun onTransferEnd(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) = Unit
            },
        )
    }
}
