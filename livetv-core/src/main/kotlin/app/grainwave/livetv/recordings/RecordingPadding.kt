// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.recordings

import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import kotlin.math.abs

/** The padding choices offered in settings, in minutes: 0, 1, 2, 5, 10, 15, 30 or 60. */
val RECORDING_PADDING_MINUTE_OPTIONS: List<Int> = listOf(0, 1, 2, 5, 10, 15, 30, 60)

/** Lowest padding value accepted by the gateway and stored preferences, in minutes. */
const val RECORDING_PADDING_MIN_MINUTES: Int = 0

/** Highest padding value accepted by the gateway and stored preferences, in minutes. */
const val RECORDING_PADDING_MAX_MINUTES: Int = 60

/** Default early-start padding in minutes before the viewer picks another value. */
const val RECORDING_PAD_START_MINUTES_DEFAULT: Int = 1

/** Default late-end padding in minutes before the viewer picks another value. */
const val RECORDING_PAD_END_MINUTES_DEFAULT: Int = 5

/** Offered durations for manual recordings when a channel has no guide data, in minutes. */
val MANUAL_RECORDING_DURATION_OPTIONS_MINUTES: List<Int> = listOf(30, 60, 120)

/** Clamps a stored or supplied recording padding figure to `0..60` minutes. */
fun clampRecordingPaddingMinutes(minutes: Int): Int =
    minutes.coerceIn(RECORDING_PADDING_MIN_MINUTES, RECORDING_PADDING_MAX_MINUTES)

/**
 * Per-device recording padding preferences: how many minutes early to start and late to end.
 */
data class RecordingPadding(
    val startMinutes: Int = RECORDING_PAD_START_MINUTES_DEFAULT,
    val endMinutes: Int = RECORDING_PAD_END_MINUTES_DEFAULT,
) {
    companion object {
        val DEFAULT: RecordingPadding = RecordingPadding()
        val NONE: RecordingPadding = RecordingPadding(startMinutes = 0, endMinutes = 0)
    }
}

/**
 * Gateway notice returned on a create response when padding or the start time gave way to a
 * neighbour. Unknown wire values decode to null.
 */
sealed interface RecordingNotice {
    /**
     * Another recording is still running, so this one starts after its programme does.
     * [recordStart] is the gateway's ISO-8601 UTC `recordStart` timestamp when present.
     */
    data class StartsLate(val recordStart: String?) : RecordingNotice {
        /** Parsed UTC epoch millis of [recordStart], or null when absent or unparseable. */
        val recordStartMs: Long?
            get() = recordStart?.let(::parseGuideInstantMs)
    }

    /** This recording received less padding than requested because of a neighbouring recording. */
    data object PaddingShortened : RecordingNotice
}

/** Parses [RecordingDto.notice] into a typed [RecordingNotice], ignoring null or unknown values. */
fun recordingNoticeOf(recording: RecordingDto): RecordingNotice? =
    when (recording.notice?.trim()?.lowercase()) {
        RECORDING_NOTICE_STARTS_LATE -> RecordingNotice.StartsLate(recording.recordStart)
        RECORDING_NOTICE_PADDING_SHORTENED -> RecordingNotice.PaddingShortened
        else -> null
    }

/** Captured start and end timestamps (UTC epoch millis) of a recording. */
data class RecordingWindow(
    val startMs: Long,
    val endMs: Long,
)

/** Parsed UTC start of what is captured (`recordStart` when present, else `start`). */
fun RecordingDto.capturedStartMs(): Long? =
    recordStart?.let(::parseGuideInstantMs) ?: parseGuideInstantMs(start)

/** Parsed UTC end of what is captured (`recordEnd` when present, else `end`). */
fun RecordingDto.capturedEndMs(): Long? =
    recordEnd?.let(::parseGuideInstantMs) ?: parseGuideInstantMs(end)

/**
 * Returns the captured [RecordingWindow] when `recordStart`/`recordEnd` is present and differs
 * from the programme window (`start`/`end`) by more than one minute (`> 60_000 ms`) at either edge,
 * for drawing a "Records HH:mm - HH:mm" note on a recording row.
 *
 * Returns null on older gateways (neither `recordStart` nor `recordEnd` present), when timestamps
 * cannot be parsed, or when both edges are within one minute of the programme window.
 */
fun capturedWindowIfDifferent(recording: RecordingDto): RecordingWindow? {
    if (recording.recordStart == null && recording.recordEnd == null) return null
    val programmeStartMs = parseGuideInstantMs(recording.start) ?: return null
    val programmeEndMs = parseGuideInstantMs(recording.end) ?: return null
    val capturedStartMs = recording.recordStart?.let(::parseGuideInstantMs) ?: programmeStartMs
    val capturedEndMs = recording.recordEnd?.let(::parseGuideInstantMs) ?: programmeEndMs
    val startDiffers = abs(capturedStartMs - programmeStartMs) > CAPTURED_WINDOW_DIFF_THRESHOLD_MS
    val endDiffers = abs(capturedEndMs - programmeEndMs) > CAPTURED_WINDOW_DIFF_THRESHOLD_MS
    return if (startDiffers || endDiffers) {
        RecordingWindow(startMs = capturedStartMs, endMs = capturedEndMs)
    } else {
        null
    }
}

private const val RECORDING_NOTICE_STARTS_LATE: String = "starts_late"
private const val RECORDING_NOTICE_PADDING_SHORTENED: String = "padding_shortened"
private const val CAPTURED_WINDOW_DIFF_THRESHOLD_MS: Long = 60_000L
