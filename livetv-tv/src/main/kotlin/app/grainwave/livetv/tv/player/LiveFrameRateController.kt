// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(UnstableApi::class)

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
import androidx.media3.common.util.UnstableApi
import kotlin.math.abs
import kotlin.math.roundToInt

/** Maximum refresh-rate deviation (in Hz) from an integer multiple of the stream frame rate. */
internal const val FRAME_RATE_TOLERANCE_HZ: Float = 0.01f

/** Delay a channel must play steadily before switching display modes, to avoid flicker during rapid zapping. */
internal const val FRAME_RATE_MATCH_DEBOUNCE_MS: Long = 1_500L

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
        originalModeId = currentDisplay(w)?.mode?.modeId ?: 0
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
        ) ?: return

        val params = w.attributes
        val currentPreferred = params.preferredDisplayModeId
        if (best.modeId == lastAppliedModeId && currentPreferred == best.modeId) return
        if (currentPreferred == best.modeId || (currentPreferred == 0 && activeMode.modeId == best.modeId)) {
            lastAppliedModeId = best.modeId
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
        const val TAG = "LiveFrameRate"
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
