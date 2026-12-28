// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import androidx.media3.common.Format
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Keeps the picture moving when a live stream's clock jumps back.
 *
 * A provider that reconnects can send the last seconds again with their old timestamps. The player
 * takes its position from the audio (see [LiveMediaCodecAudioRenderer.getPositionUs]), and sound and
 * picture never reach the jump at the same moment. If the sound is first, the last frames from
 * before the jump are many seconds early, and Media3 holds the picture still until the position
 * reaches them again. If the picture is first, its frames look late instead and are thrown away.
 *
 * So a frame is timed with the clock it was sent with: each jump, of the position or of the frames,
 * moves [shiftUs] by its size, and the two cancel out once both have passed it. A jump that only one
 * of them makes is given up after [GIVE_UP_AFTER_MS].
 *
 * Pure so it is testable; called on the playback thread only.
 */
internal class StreamClockJump {
    private var lastPositionUs: Long = UNSET
    private var lastFrameUs: Long = UNSET
    private var shiftUs: Long = 0L
    private var shiftedAtMs: Long = 0L

    /** Forgets everything; call after a seek or for a new stream. */
    fun reset() {
        lastPositionUs = UNSET
        lastFrameUs = UNSET
        shiftUs = 0L
    }

    /** The position to time the frame at [frameUs] with, while the player is at [positionUs]. */
    fun positionFor(
        frameUs: Long,
        positionUs: Long,
        nowMs: Long,
    ): Long {
        var movedUs = 0L
        if (lastPositionUs != UNSET && positionUs < lastPositionUs - MIN_JUMP_US) movedUs += lastPositionUs - positionUs
        if (lastFrameUs != UNSET && frameUs < lastFrameUs - MIN_JUMP_US) movedUs -= lastFrameUs - frameUs
        lastPositionUs = positionUs
        lastFrameUs = frameUs
        if (movedUs != 0L) {
            shiftUs += movedUs
            shiftedAtMs = nowMs
            // The two jumps are never measured to the exact microsecond.
            if (abs(shiftUs) < MIN_JUMP_US / 2) shiftUs = 0L
        }
        if (shiftUs != 0L && nowMs - shiftedAtMs >= GIVE_UP_AFTER_MS) shiftUs = 0L
        return positionUs + shiftUs
    }

    companion object {
        const val MIN_JUMP_US: Long = 1_000_000L
        const val GIVE_UP_AFTER_MS: Long = 5_000L
        private const val UNSET: Long = Long.MIN_VALUE
    }
}

/** Media3's video renderer, with frames around a jump of the stream's clock timed by [StreamClockJump]. */
internal class LiveMediaCodecVideoRenderer(
    builder: Builder,
) : MediaCodecVideoRenderer(builder) {
    private val clockJump = StreamClockJump()

    override fun onPositionReset(
        positionUs: Long,
        joining: Boolean,
        sampleStreamIsResetToKeyFrame: Boolean,
    ) {
        clockJump.reset()
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun onProcessedStreamChange() {
        clockJump.reset()
        super.onProcessedStreamChange()
    }

    override fun processOutputBuffer(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        codec: MediaCodecAdapter?,
        buffer: ByteBuffer?,
        bufferIndex: Int,
        bufferFlags: Int,
        sampleCount: Int,
        bufferPresentationTimeUs: Long,
        isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean,
        format: Format,
    ): Boolean =
        super.processOutputBuffer(
            clockJump.positionFor(bufferPresentationTimeUs, positionUs, elapsedRealtimeUs / 1_000L),
            elapsedRealtimeUs,
            codec,
            buffer,
            bufferIndex,
            bufferFlags,
            sampleCount,
            bufferPresentationTimeUs,
            isDecodeOnlyBuffer,
            isLastBuffer,
            format,
        )
}
