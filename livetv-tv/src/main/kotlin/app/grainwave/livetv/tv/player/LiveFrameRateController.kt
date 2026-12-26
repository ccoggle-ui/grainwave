// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.tv.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Window
import androidx.annotation.MainThread
import androidx.media3.common.C
import androidx.media3.common.Tracks
import kotlin.math.abs
import kotlin.math.roundToInt

/** Maximum refresh-rate deviation (in Hz) from an integer multiple of the stream frame rate. */
internal const val FRAME_RATE_TOLERANCE_HZ: Float = 0.01f

/** Logcat tag for live frame-rate matching decisions. */
internal const val LIVE_FRAME_RATE_LOG_TAG: String = "LiveFrameRate"

/** Delay a channel must play steadily before switching display modes, to avoid flicker during rapid zapping. */
internal const val FRAME_RATE_MATCH_DEBOUNCE_MS: Long = 1_500L

/** Rendered frames sampled per channel when measuring an undeclared stream frame rate. */
internal const val FRAME_RATE_MEASUREMENT_SAMPLE_FRAMES: Int = 90

/** Rendered frames ignored after each (re)start, while startup catch-up drops and stalls settle. */
internal const val FRAME_RATE_MEASUREMENT_WARMUP_FRAMES: Int = 15

/** Minimum output frames a sample must span before a measured frame rate is trusted. */
internal const val FRAME_RATE_MEASUREMENT_MIN_FRAMES: Int = 30

/** Largest consecutive timestamp delta (µs) treated as a frame interval rather than a discontinuity gap. */
internal const val FRAME_RATE_MEASUREMENT_MAX_VALID_DELTA_US: Long = 200_000L

/** Pure representation of a [Display.Mode] for JVM-testable refresh-rate mode selection. */
internal data class DisplayModeCandidate(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshRateHz: Float,
)

/**
 * Picks the best display mode at [currentWidth]x[currentHeight] whose refresh rate is an integer
 * multiple of [frameRateHz] within [toleranceHz], preferring the lowest exact multiple (and the
 * smallest Hz error on a tie). Returns null when [frameRateHz] is unknown/non-positive or no
 * same-resolution integer-multiple mode exists.
 */
internal fun pickMatchingDisplayMode(
    modes: List<DisplayModeCandidate>,
    currentWidth: Int,
    currentHeight: Int,
    frameRateHz: Float,
    toleranceHz: Float = FRAME_RATE_TOLERANCE_HZ,
): DisplayModeCandidate? {
    if (!frameRateHz.isFinite() || frameRateHz <= 0f) return null
    if (currentWidth <= 0 || currentHeight <= 0 || modes.isEmpty()) return null

    val tolerance = toleranceHz.toDouble().coerceAtLeast(0.0)
    val fps = frameRateHz.toDouble()

    var bestMode: DisplayModeCandidate? = null
    var bestMultiple = Int.MAX_VALUE
    var bestErrorHz = Double.POSITIVE_INFINITY

    for (mode in modes) {
        if (mode.width != currentWidth || mode.height != currentHeight) continue
        if (!mode.refreshRateHz.isFinite() || mode.refreshRateHz <= 0f) continue

        val refresh = mode.refreshRateHz.toDouble()
        val multiple = (refresh / fps).roundToInt()
        if (multiple < 1) continue

        val errorHz = abs(refresh - multiple * fps)
        if (errorHz > tolerance) continue

        val isBetter =
            multiple < bestMultiple ||
                (multiple == bestMultiple && errorHz < bestErrorHz) ||
                (multiple == bestMultiple && errorHz == bestErrorHz && (bestMode == null || mode.modeId < bestMode.modeId))
        if (isBetter) {
            bestMode = mode
            bestMultiple = multiple
            bestErrorHz = errorHz
        }
    }
    return bestMode
}

/**
 * Snaps [estimatedFps] to the nearest standard broadcast frame rate when within 1.5% of it,
 * returning the exact standard value (e.g. 29.97003 for 30000/1001) so display-mode matching keeps
 * its tight tolerance. Returns null for off-standard estimates rather than guessing.
 */
internal fun snapToStandardFrameRate(estimatedFps: Float): Float? {
    if (!estimatedFps.isFinite() || estimatedFps <= 0f) return null
    val standardRates = listOf(
        24000f / 1001f, 24f, 25f, 30000f / 1001f, 30f, 50f, 60000f / 1001f, 60f,
    )
    var nearest: Float? = null
    var nearestRelativeError = Double.POSITIVE_INFINITY
    for (standard in standardRates) {
        val relativeError = abs(estimatedFps.toDouble() - standard.toDouble()) / standard.toDouble()
        if (relativeError < nearestRelativeError) {
            nearest = standard
            nearestRelativeError = relativeError
        }
    }
    return nearest?.takeIf { nearestRelativeError <= 0.015 }
}

/**
 * One rendered frame seen while measuring: its presentation time and the decoder's running count
 * of output frames (rendered, skipped and dropped) when it was about to be rendered.
 */
internal data class FrameRateSamplePoint(
    val presentationTimeUs: Long,
    val outputFrameCount: Long,
)

/**
 * Estimates a stream's frame rate for streams (typically live MPEG-TS) that declare none, as the
 * output frames counted between the first and last [points] over the media time between them.
 * Counting every output frame, not only rendered ones, matters: when the display already runs
 * slower than the stream, the renderer drops frames, and rendered timestamps alone would measure
 * the display instead of the stream. Returns the snapped standard rate, or null when the sample
 * is too short, contains a gap (a discontinuity), or is off-standard.
 */
internal fun estimateFrameRateFromSample(points: List<FrameRateSamplePoint>): Float? {
    if (points.size < 2) return null
    val gap = points.zipWithNext().any { (a, b) ->
        b.presentationTimeUs - a.presentationTimeUs !in 1..FRAME_RATE_MEASUREMENT_MAX_VALID_DELTA_US
    }
    if (gap) return null
    val spanUs = points.last().presentationTimeUs - points.first().presentationTimeUs
    val frames = points.last().outputFrameCount - points.first().outputFrameCount
    if (spanUs <= 0L || frames < FRAME_RATE_MEASUREMENT_MIN_FRAMES) return null
    return snapToStandardFrameRate((frames * 1_000_000.0 / spanUs).toFloat())
}

/**
 * Thread-safe buffer of [FrameRateSamplePoint]s fed to [estimateFrameRateFromSample]. The video
 * frame metadata listener runs on ExoPlayer's playback thread while resets arrive on the main
 * thread, so every access is synchronized. The first [warmupFrames] after a reset are ignored, and
 * a timestamp gap (a discontinuity) restarts the sample. [offer] returns the completed sample
 * exactly once (when [maxSamples] is reached) and ignores further frames until [reset].
 */
internal class FrameRateTimestampSampler(
    private val maxSamples: Int = FRAME_RATE_MEASUREMENT_SAMPLE_FRAMES,
    private val warmupFrames: Int = FRAME_RATE_MEASUREMENT_WARMUP_FRAMES,
) {
    private val points = mutableListOf<FrameRateSamplePoint>()
    private var skipped = 0
    private var completed = false

    @Synchronized
    fun reset() {
        points.clear()
        skipped = 0
        completed = false
    }

    /** Adds one rendered frame; returns a snapshot of the sample when it completes, otherwise null. */
    @Synchronized
    fun offer(presentationTimeUs: Long, outputFrameCount: Long): List<FrameRateSamplePoint>? {
        if (completed) return null
        if (skipped < warmupFrames) {
            skipped++
            return null
        }
        val previous = points.lastOrNull()
        if (previous != null &&
            presentationTimeUs - previous.presentationTimeUs !in 1..FRAME_RATE_MEASUREMENT_MAX_VALID_DELTA_US
        ) {
            points.clear()
        }
        points.add(FrameRateSamplePoint(presentationTimeUs, outputFrameCount))
        if (points.size < maxSamples) return null
        completed = true
        return points.toList()
    }
}

/** Reads `Format.frameRate` from the currently selected video track in [tracks], or null if unknown/non-positive. */
internal fun selectedVideoFrameRate(tracks: Tracks): Float? {
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_VIDEO || !group.isSelected) continue
        for (i in 0 until group.length) {
            if (group.isTrackSelected(i)) {
                val fps = group.getTrackFormat(i).frameRate
                if (fps.isFinite() && fps > 0f) return fps
            }
        }
        if (group.length > 0) {
            val fps = group.getTrackFormat(0).frameRate
            if (fps.isFinite() && fps > 0f) return fps
        }
    }
    return null
}

/**
 * Matches the TV Activity window's display refresh rate to live video playback via
 * [android.view.WindowManager.LayoutParams.preferredDisplayModeId], following the same window-mode
 * approach as upstream's `HdrDisplayController` / `RefreshRateMatcher` so non-seamless HDMI mode
 * switching works consistently across Android TV API levels (24+) without depending on
 * `:android-shared`.
 *
 * Keeps the active display resolution unchanged so live overlays and channel zapping never trigger
 * resolution/configuration changes. Never mutates window attributes unless a mode change is needed,
 * and restores the original display mode on [restore].
 */
internal class LiveFrameRateController {
    private var window: Window? = null
    private var originalModeId: Int = 0
    private var hasSwitched: Boolean = false
    private var lastAppliedModeId: Int = 0

    @MainThread
    fun attach(context: Context) {
        val activity = context.findActivity() ?: return
        val w = activity.window ?: return
        window = w
        // Keep the window's prior preference (0 = let the system choose) instead of pinning the active mode.
        originalModeId = w.attributes.preferredDisplayModeId
        hasSwitched = false
        lastAppliedModeId = 0
    }

    @MainThread
    fun applyForFrameRate(frameRateHz: Float) {
        val w = window ?: return
        if (!frameRateHz.isFinite() || frameRateHz <= 0f) return

        val display = currentDisplay(w) ?: return
        val supported = display.supportedModes
        if (supported.size <= 1) return

        val activeMode = display.mode
        val candidates = supported.map { mode ->
            DisplayModeCandidate(
                modeId = mode.modeId,
                width = mode.physicalWidth,
                height = mode.physicalHeight,
                refreshRateHz = mode.refreshRate,
            )
        }
        val best = pickMatchingDisplayMode(
            modes = candidates,
            currentWidth = activeMode.physicalWidth,
            currentHeight = activeMode.physicalHeight,
            frameRateHz = frameRateHz,
        ) ?: run {
            Log.i(TAG, "No ${activeMode.physicalWidth}x${activeMode.physicalHeight} display mode matches $frameRateHz fps")
            restore()
            return
        }

        val params = w.attributes
        val currentPreferred = params.preferredDisplayModeId
        if (best.modeId == lastAppliedModeId && currentPreferred == best.modeId) return
        if (currentPreferred == best.modeId || (currentPreferred == 0 && activeMode.modeId == best.modeId)) {
            lastAppliedModeId = best.modeId
            Log.i(TAG, "Display mode ${best.modeId} already matches $frameRateHz fps")
            return
        }

        params.preferredDisplayModeId = best.modeId
        w.attributes = params
        hasSwitched = true
        lastAppliedModeId = best.modeId
        Log.i(
            TAG,
            "Applied live display mode ${best.modeId} (${best.width}x${best.height}@${best.refreshRateHz} Hz) for $frameRateHz fps",
        )
    }

    @MainThread
    fun restore() {
        val w = window ?: return
        if (!hasSwitched) return
        val params = w.attributes
        if (params.preferredDisplayModeId != originalModeId) {
            params.preferredDisplayModeId = originalModeId
            w.attributes = params
            Log.i(TAG, "Restored live display mode $originalModeId")
        }
        hasSwitched = false
        lastAppliedModeId = 0
    }

    private fun currentDisplay(window: Window): Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { window.context.display }.getOrNull()
        } else {
            @Suppress("DEPRECATION")
            window.windowManager?.defaultDisplay
        }

    private companion object {
        const val TAG = LIVE_FRAME_RATE_LOG_TAG
    }
}

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
