// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveFrameRateModePickerTest {

    private val fullTvModes = listOf(
        DisplayModeCandidate(modeId = 1, width = 1920, height = 1080, refreshRateHz = 23.976f),
        DisplayModeCandidate(modeId = 2, width = 1920, height = 1080, refreshRateHz = 50f),
        DisplayModeCandidate(modeId = 3, width = 3840, height = 2160, refreshRateHz = 23.976f),
        DisplayModeCandidate(modeId = 4, width = 3840, height = 2160, refreshRateHz = 24f),
        DisplayModeCandidate(modeId = 5, width = 3840, height = 2160, refreshRateHz = 47.952f),
        DisplayModeCandidate(modeId = 6, width = 3840, height = 2160, refreshRateHz = 50f),
        DisplayModeCandidate(modeId = 7, width = 3840, height = 2160, refreshRateHz = 59.94f),
        DisplayModeCandidate(modeId = 8, width = 3840, height = 2160, refreshRateHz = 60f),
        DisplayModeCandidate(modeId = 9, width = 3840, height = 2160, refreshRateHz = 100f),
        DisplayModeCandidate(modeId = 10, width = 3840, height = 2160, refreshRateHz = 119.88f),
    )

    @Test
    fun picksLowestExactIntegerMultipleAtCurrentResolution() {
        // 23.976 prefers 1x (23.976) over 2x (47.952) and 5x (119.88)
        assertEquals(
            3,
            pickMatchingDisplayMode(fullTvModes, 3840, 2160, 23.976f)?.modeId,
        )
        // Without 23.976, falls back to 2x (47.952) over 5x (119.88)
        assertEquals(
            5,
            pickMatchingDisplayMode(fullTvModes.filter { it.modeId != 3 }, 3840, 2160, 23.976f)?.modeId,
        )
        // Without 23.976 or 47.952, uses 5x (119.88)
        assertEquals(
            10,
            pickMatchingDisplayMode(fullTvModes.filter { it.modeId != 3 && it.modeId != 5 }, 3840, 2160, 23.976f)?.modeId,
        )
        // 25 -> 50 (2x over 4x 100 Hz); 29.97 -> 59.94; 50 -> 50; 59.94 -> 59.94
        assertEquals(6, pickMatchingDisplayMode(fullTvModes, 3840, 2160, 25f)?.modeId)
        assertEquals(7, pickMatchingDisplayMode(fullTvModes, 3840, 2160, 29.97f)?.modeId)
        assertEquals(6, pickMatchingDisplayMode(fullTvModes, 3840, 2160, 50f)?.modeId)
        assertEquals(7, pickMatchingDisplayMode(fullTvModes, 3840, 2160, 59.94f)?.modeId)
    }

    @Test
    fun respectsToleranceAndRejectsNearMissBroadcastRates() {
        val exactBroadcast = listOf(
            DisplayModeCandidate(modeId = 1, width = 3840, height = 2160, refreshRateHz = 24f),
            DisplayModeCandidate(modeId = 2, width = 3840, height = 2160, refreshRateHz = 60f),
        )
        // 24.000 Hz is 0.024 Hz off from 23.976 (> 0.01 Hz tolerance); 60.000 Hz is 0.06 Hz off from 59.94 / 2x 29.97
        assertNull(pickMatchingDisplayMode(exactBroadcast, 3840, 2160, 23.976f))
        assertNull(pickMatchingDisplayMode(exactBroadcast, 3840, 2160, 29.97f))
        assertNull(pickMatchingDisplayMode(exactBroadcast, 3840, 2160, 59.94f))

        // Slight EDID / VUI rounding (e.g. 24000/1001 vs 23.976 or 119.88012) stays within 0.01 Hz
        val slightlyRounded = listOf(
            DisplayModeCandidate(modeId = 11, width = 3840, height = 2160, refreshRateHz = 119.88012f),
            DisplayModeCandidate(modeId = 12, width = 3840, height = 2160, refreshRateHz = 59.94048f),
        )
        assertEquals(11, pickMatchingDisplayMode(slightlyRounded, 3840, 2160, 24000f / 1001f)?.modeId)
        assertEquals(12, pickMatchingDisplayMode(slightlyRounded, 3840, 2160, 30000f / 1001f)?.modeId)

        // Boundary check: 0.009 Hz inside tolerance matches; 0.015 Hz outside does not
        val boundary = listOf(
            DisplayModeCandidate(modeId = 20, width = 3840, height = 2160, refreshRateHz = 50.009f),
            DisplayModeCandidate(modeId = 21, width = 3840, height = 2160, refreshRateHz = 50.015f),
        )
        assertEquals(20, pickMatchingDisplayMode(boundary, 3840, 2160, 50f)?.modeId)
        assertNull(pickMatchingDisplayMode(listOf(boundary[1]), 3840, 2160, 50f))
    }

    @Test
    fun returnsNullOnNoMatchDifferentResolutionOrUnknownFrameRate() {
        // 25 fps on a 59.94/60-only 4K TV: even though 1080p@50 exists, resolution must stay 4K
        val usTvWith1080p50 = listOf(
            DisplayModeCandidate(modeId = 1, width = 1920, height = 1080, refreshRateHz = 50f),
            DisplayModeCandidate(modeId = 2, width = 3840, height = 2160, refreshRateHz = 59.94f),
            DisplayModeCandidate(modeId = 3, width = 3840, height = 2160, refreshRateHz = 60f),
        )
        assertNull(pickMatchingDisplayMode(usTvWith1080p50, 3840, 2160, 25f))
        assertNull(pickMatchingDisplayMode(usTvWith1080p50, 3840, 2160, 23.976f))

        // Unknown / non-positive / non-finite frame rates always return null
        assertNull(pickMatchingDisplayMode(fullTvModes, 3840, 2160, -1f))
        assertNull(pickMatchingDisplayMode(fullTvModes, 3840, 2160, 0f))
        assertNull(pickMatchingDisplayMode(fullTvModes, 3840, 2160, Float.NaN))
        assertNull(pickMatchingDisplayMode(fullTvModes, 3840, 2160, Float.POSITIVE_INFINITY))
        assertNull(pickMatchingDisplayMode(emptyList(), 3840, 2160, 59.94f))
    }
}
