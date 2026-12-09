// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.parseGuideInstantMs

/** Reports the device's total RAM. Injected so [GuidePreviewPolicy] stays a pure function. */
fun interface DeviceMemory {
    fun totalMemBytes(): Long
}

/**
 * The guide's live-preview rule. A preview starts only when the device has enough RAM for a
 * second decoder, the viewer has dwelt on the channel long enough to mean it, and the focused
 * programme is on air. Every other case shows the channel logo instead.
 */
object GuidePreviewPolicy {
    /** A device below this total RAM never previews. */
    const val MIN_TOTAL_MEM_BYTES: Long = 2L * 1024L * 1024L * 1024L

    /** Focus must rest on a channel this long before a preview may start. */
    const val DWELL_MS: Long = 800L

    /** True when all three conditions hold: RAM at least 2 GiB, dwell at least 800 ms, channel airing. */
    fun isEnabled(
        totalMemBytes: Long,
        dwellMs: Long,
        channelAiring: Boolean,
    ): Boolean = totalMemBytes >= MIN_TOTAL_MEM_BYTES && dwellMs >= DWELL_MS && channelAiring

    /** True when [nowUtcMs] is inside the programme: start inclusive, end exclusive. */
    fun isAiring(
        programme: GuideProgrammeDto,
        nowUtcMs: Long,
    ): Boolean {
        val start = parseGuideInstantMs(programme.start) ?: return false
        val end = parseGuideInstantMs(programme.end) ?: return false
        return nowUtcMs >= start && nowUtcMs < end
    }
}
