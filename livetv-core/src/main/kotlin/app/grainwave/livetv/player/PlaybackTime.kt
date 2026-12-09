// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

/** `m:ss`, or `h:mm:ss` from an hour, for a recording's position or length in milliseconds. */
fun formatPlaybackTime(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
