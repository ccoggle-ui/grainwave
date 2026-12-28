// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides when a live stream's video has stopped while its audio carries on.
 *
 * Some hardware video decoders stop producing frames without any error: the player stays
 * "playing", the audio clock advances and nothing reports the failure. The only visible
 * sign is that the count of frames the video decoder rendered or dropped stops moving
 * while the audio or the playback position keeps moving.
 *
 * Pure so a fake clock can drive it. The caller passes [sample] the counters every poll
 * and whether a stall is even possible right now (`eligible`: playing live, a video
 * track and a surface, audio on, not a recording). An ineligible sample, a change in
 * the frame count, or a restarted counter all restart the wait.
 *
 * @param stallAfterMs how long video may stand still, with audio advancing, once it has
 *   shown at least one frame.
 * @param firstFrameAfterMs the same wait before the first frame ever shows.
 */
internal class VideoStallDetector(
    private val stallAfterMs: Long = STALL_AFTER_MS,
    private val firstFrameAfterMs: Long = FIRST_FRAME_AFTER_MS,
) {
    private var lastVideoFrames: Long = NONE
    private var baselineAtMs: Long = 0L
    private var baselineAudioFrames: Long = 0L
    private var baselinePositionMs: Long = 0L
    private var fired: Boolean = false

    /** Forgets everything; call when a new stream is prepared. */
    fun reset() {
        lastVideoFrames = NONE
        fired = false
    }

    /**
     * @return true once, the first time the video has been still for the whole wait
     *   while audio or position advanced; false until [reset] or a frame arrives.
     */
    fun sample(
        nowMs: Long,
        videoFrames: Long,
        audioFrames: Long,
        positionMs: Long,
        eligible: Boolean,
    ): Boolean {
        if (!eligible || lastVideoFrames == NONE || videoFrames != lastVideoFrames) {
            lastVideoFrames = videoFrames
            baselineAtMs = nowMs
            baselineAudioFrames = audioFrames
            baselinePositionMs = positionMs
            fired = false
            return false
        }
        if (fired) return false
        val waitMs = if (videoFrames == 0L) firstFrameAfterMs else stallAfterMs
        if (nowMs - baselineAtMs < waitMs) return false
        val audioAdvanced =
            audioFrames - baselineAudioFrames >= MIN_AUDIO_BUFFERS ||
                positionMs - baselinePositionMs >= MIN_POSITION_ADVANCE_MS
        if (!audioAdvanced) return false
        fired = true
        return true
    }

    companion object {
        const val STALL_AFTER_MS: Long = 4_000L
        const val FIRST_FRAME_AFTER_MS: Long = 8_000L
        private const val MIN_AUDIO_BUFFERS: Long = 10L
        private const val MIN_POSITION_ADVANCE_MS: Long = 1_500L
        private const val NONE: Long = -1L
    }
}

/**
 * Fires once after the video has shown new frames at every sample for [steadyForMs]: the
 * proof that a switch (another decoder, a lower-rate stream) actually fixed playback.
 *
 * @param maxDropShare the most frames, as a share of all, that may be dropped in that time; more
 *   restart the wait. The default accepts any number.
 */
internal class SteadyVideoDetector(
    private val steadyForMs: Long = STEADY_FOR_MS,
    private val maxDropShare: Double = 1.0,
) {
    private var lastFrames: Long = NONE
    private var sinceMs: Long = 0L
    private var sinceFrames: Long = 0L
    private var sinceDropped: Long = 0L
    private var fired: Boolean = false

    fun reset() {
        lastFrames = NONE
        fired = false
    }

    fun sample(
        nowMs: Long,
        frames: Long,
        eligible: Boolean,
        dropped: Long = 0L,
    ): Boolean {
        val progressed = frames > 0L && lastFrames != NONE && frames > lastFrames
        lastFrames = frames
        if (!eligible || !progressed) {
            startWait(nowMs, frames, dropped)
            return false
        }
        if (fired || nowMs - sinceMs < steadyForMs) return false
        val droppedSince = dropped - sinceDropped
        if (droppedSince > maxDropShare * (frames - sinceFrames + droppedSince)) {
            startWait(nowMs, frames, dropped)
            return false
        }
        fired = true
        return true
    }

    private fun startWait(
        nowMs: Long,
        frames: Long,
        dropped: Long,
    ) {
        sinceMs = nowMs
        sinceFrames = frames
        sinceDropped = dropped
    }

    companion object {
        const val STEADY_FOR_MS: Long = 10_000L
        private const val NONE: Long = -1L
    }
}

/**
 * Notices a decoder that keeps up with the stream only by dropping most of its frames,
 * which shows as choppy video while the frame count keeps moving, so the stall detector
 * never fires. Requires [badWindows] bad windows in a row so a single catch-up burst does
 * not trigger it, and fires once per [reset].
 */
internal class DropRateDetector(
    private val windowMs: Long = WINDOW_MS,
    private val minFrames: Long = MIN_FRAMES,
    private val dropShare: Double = DROP_SHARE,
    private val badWindows: Int = BAD_WINDOWS,
) {
    private var windowStartMs: Long = NONE
    private var startRendered: Long = 0L
    private var startDropped: Long = 0L
    private var consecutiveBadWindows: Int = 0
    private var fired: Boolean = false

    fun reset() {
        windowStartMs = NONE
        consecutiveBadWindows = 0
        fired = false
    }

    fun sample(
        nowMs: Long,
        rendered: Long,
        dropped: Long,
        eligible: Boolean,
    ): Boolean {
        if (!eligible || windowStartMs == NONE || rendered < startRendered || dropped < startDropped) {
            windowStartMs = if (eligible) nowMs else NONE
            startRendered = rendered
            startDropped = dropped
            consecutiveBadWindows = 0
            return false
        }
        if (nowMs - windowStartMs < windowMs) return false
        val deltaRendered = rendered - startRendered
        val deltaDropped = dropped - startDropped
        windowStartMs = nowMs
        startRendered = rendered
        startDropped = dropped
        if (fired) return false
        val total = deltaRendered + deltaDropped
        if (total < minFrames || deltaDropped.toDouble() / total < dropShare) {
            consecutiveBadWindows = 0
            return false
        }
        consecutiveBadWindows++
        if (consecutiveBadWindows < badWindows) return false
        fired = true
        return true
    }

    companion object {
        const val WINDOW_MS: Long = 4_000L
        const val MIN_FRAMES: Long = 60L
        const val DROP_SHARE: Double = 0.4
        const val BAD_WINDOWS: Int = 3
        private const val NONE: Long = -1L
    }
}

/**
 * Video decoders set aside after repeated stalls or an error, so the next prepare skips them.
 *
 * [add] sets one aside for this process only. A stall on a stream that is itself broken
 * would look the same as a stalled decoder, so [StalledDecoderPolicy] calls [persist] only
 * after the next decoder has played well for a while, and [revoke] if that one stalls too or
 * cannot keep up. A persisted entry is remembered across launches, and dropped when the
 * device's build fingerprint changes (a system update can fix a codec) or after [TTL_MS],
 * which gives the hardware decoder another chance now and then.
 */
internal object StalledVideoDecoders : SetAsideDecoders {
    const val TTL_MS: Long = 14L * 24 * 60 * 60 * 1000

    private val names: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val slowReplacements: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var store: SharedPreferences? = null

    @Volatile
    private var fingerprint: String = ""

    /** Loads the persisted entries that still apply and forgets the rest. Safe to call again. */
    fun attach(
        preferences: SharedPreferences,
        buildFingerprint: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (store === preferences && fingerprint == buildFingerprint) return
        store = preferences
        fingerprint = buildFingerprint
        val editor = preferences.edit()
        for ((name, value) in preferences.all) {
            if (isEntryCurrent(value as? String, buildFingerprint, nowMs)) names.add(name) else editor.remove(name)
        }
        editor.apply()
    }

    override fun add(name: String): Boolean = names.add(name)

    /** [add] for a decoder that failed with an error. */
    fun addFailed(name: String): Boolean {
        failed.add(name)
        return names.add(name)
    }

    /** Remembers [name] across launches; after a stall, only once another decoder has proved the stream plays. */
    override fun persist(name: String) {
        names.add(name)
        store?.edit()?.putString(name, "$fingerprint$SEPARATOR${System.currentTimeMillis()}")?.apply()
    }

    /** Puts [name] back: the stall was the stream's fault, or the replacement is worse. */
    override fun revoke(name: String) {
        names.remove(name)
        store?.edit()?.remove(name)?.apply()
    }

    override fun clear() {
        store?.edit()?.let { editor ->
            names.forEach { editor.remove(it) }
            editor.apply()
        }
        names.clear()
        failed.clear()
    }

    override fun contains(name: String): Boolean = name in names

    override fun hasFailed(name: String): Boolean = name in failed

    override fun noteSlowReplacement(name: String) {
        slowReplacements.add(name)
    }

    override fun hasSlowReplacement(name: String): Boolean = name in slowReplacements

    fun snapshot(): Set<String> = names.toSet()

    internal fun isEntryCurrent(
        value: String?,
        buildFingerprint: String,
        nowMs: Long,
    ): Boolean {
        if (value == null) return false
        val split = value.lastIndexOf(SEPARATOR)
        if (split < 0) return false
        val savedAtMs = value.substring(split + 1).toLongOrNull() ?: return false
        return value.substring(0, split) == buildFingerprint && nowMs - savedAtMs in 0..TTL_MS
    }

    private const val SEPARATOR: Char = '|'

    /** Tests only. */
    fun clearForTest() {
        names.clear()
        failed.clear()
        slowReplacements.clear()
        store = null
        fingerprint = ""
    }
}
