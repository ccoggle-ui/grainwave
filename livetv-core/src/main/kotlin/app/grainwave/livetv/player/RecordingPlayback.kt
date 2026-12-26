// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import androidx.media3.common.C
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.recordings.capturedEndMs
import app.grainwave.livetv.recordings.capturedStartMs

/**
 * A DVR recording on the shared player, exposed by [LivePlayerController.recording] while the
 * controller is in recording mode (`null` in live mode).
 *
 * Recording mode keeps [LivePlayerController.state] at [LiveState.Idle]: no channel is on air, so
 * the live banner, retry overlays and zap bookkeeping never see a recording. Play/pause, position and
 * duration are read from the Media3 player the UI already binds; this value carries only what the
 * player cannot tell the UI on its own, plus [capturedDurationMs] as a fallback when the player
 * reports no duration.
 */
data class RecordingPlayback(
    val title: String,
    /** The player reached the end of the recording. */
    val ended: Boolean = false,
    /** The player could not play the recording; no retry runs in recording mode. */
    val failed: Boolean = false,
    /**
     * Captured recording length in milliseconds derived from `recordStart`/`recordEnd` (or
     * `start`/`end` on an older gateway), used when Media3 reports [C.TIME_UNSET].
     */
    val capturedDurationMs: Long? = null,
)

/**
 * Captured length of [recording] in milliseconds, using `recordStart`/`recordEnd` when present and
 * falling back to `start`/`end` for older gateways. Returns null when either edge is unparseable or
 * the span is not positive.
 */
fun recordingCapturedDurationMs(recording: RecordingDto): Long? {
    val startMs = recording.capturedStartMs() ?: return null
    val endMs = recording.capturedEndMs() ?: return null
    return (endMs - startMs).takeIf { it > 0L }
}

/**
 * Effective playback duration for recording progress bars and seek clamping: uses
 * [playerDurationMs] when Media3 reports a known positive duration, and falls back to
 * [capturedDurationMs] otherwise. Returns null when neither is positive.
 */
fun effectiveRecordingDurationMs(
    playerDurationMs: Long,
    capturedDurationMs: Long?,
): Long? =
    playerDurationMs.takeIf { it != C.TIME_UNSET && it > 0L }
        ?: capturedDurationMs?.takeIf { it > 0L }

/**
 * A signed recording playback target returned by a refresh provider.
 *
 * @param url signed gateway playback URL.
 * @param hls true when the URL serves an HLS playlist rather than a progressive file.
 * @param expiresAtMs UTC epoch millis when the signed token expires, or null if unknown.
 */
data class RecordingPlayTarget(
    val url: String,
    val hls: Boolean,
    val expiresAtMs: Long? = null,
)

internal const val PROACTIVE_REFRESH_LEAD_MS: Long = 60_000L
internal const val DEFAULT_RECORDING_REFRESH_MS: Long = 240_000L
internal const val MAX_RECORDING_REFRESH_FAILURES: Int = 3
internal const val RECORDING_REFRESH_RETRY_DELAY_MS: Long = 5_000L

/**
 * Delay before proactively refreshing a signed recording URL: 60 s before [expiresAtMs].
 *
 * The result is never shorter than [DEFAULT_RECORDING_REFRESH_MS], which covers [expiresAtMs]
 * being missing, already in the past, or closer than [PROACTIVE_REFRESH_LEAD_MS] relative to
 * [nowWallMs]. A shorter-but-positive delay there would let a device clock ahead of the server
 * re-refresh immediately: the server keeps issuing tokens with less lead than the clock skew, and
 * [LivePlayerController] would reschedule a 0 ms refresh in a tight loop. Waiting the same 240 s
 * fallback instead refreshes reactively on the 401/403 the expired token produces.
 */
internal fun recordingRefreshDelayMs(
    expiresAtMs: Long?,
    nowWallMs: Long,
): Long {
    if (expiresAtMs == null) return DEFAULT_RECORDING_REFRESH_MS
    val remainingMs = expiresAtMs - nowWallMs
    if (remainingMs <= 0L) return DEFAULT_RECORDING_REFRESH_MS
    val leadMs = remainingMs - PROACTIVE_REFRESH_LEAD_MS
    if (leadMs <= 0L) return DEFAULT_RECORDING_REFRESH_MS
    return leadMs
}
