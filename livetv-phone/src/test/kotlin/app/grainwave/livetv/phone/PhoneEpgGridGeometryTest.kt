// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneEpgGridGeometryTest {

    @Test
    fun hidesNowLineInsideDefaultEmptyLabelClearanceBand() {
        assertTrue(shouldHideNowLineOverEmptyLabel(nowXDp = 0f))
        assertTrue(shouldHideNowLineOverEmptyLabel(nowXDp = 40f))
        assertTrue(shouldHideNowLineOverEmptyLabel(nowXDp = EPG_NO_DATA_DEFAULT_CLEARANCE_DP - 0.1f))
    }

    @Test
    fun showsNowLineAtAndPastDefaultEmptyLabelClearanceBand() {
        assertFalse(shouldHideNowLineOverEmptyLabel(nowXDp = EPG_NO_DATA_DEFAULT_CLEARANCE_DP))
        assertFalse(shouldHideNowLineOverEmptyLabel(nowXDp = 150f))
    }

    @Test
    fun ignoresNowLineBeforeWindowStart() {
        assertFalse(shouldHideNowLineOverEmptyLabel(nowXDp = -(EPG_NOW_LINE_WIDTH_DP + 1f)))
        assertFalse(shouldHideNowLineOverEmptyLabel(nowXDp = -EPG_NOW_LINE_WIDTH_DP))
        assertTrue(shouldHideNowLineOverEmptyLabel(nowXDp = -1.9f))
    }

    @Test
    fun respectsExpandedLabelClearanceForScaledFontsOrLongerLocales() {
        val expandedClearance = 128f
        assertTrue(shouldHideNowLineOverEmptyLabel(nowXDp = 110f, labelEndDp = expandedClearance))
        assertFalse(shouldHideNowLineOverEmptyLabel(nowXDp = expandedClearance, labelEndDp = expandedClearance))
    }

    @Test
    fun effectiveNowLineOffsetNudgesPastCellBorderOnlyWhenAvoidingOverlap() {
        val spans = listOf(EpgSpan(xDp = 90f, widthDp = 90f))
        // Phone: avoidBorderOverlap = false leaves raw offset intact.
        assertEquals(91.5f, effectiveNowLineOffsetDp(91.5f, spans, avoidBorderOverlap = false), 0.001f)
        // Tablet: nudges past 2dp horizontal padding + 1dp border = 3dp.
        assertEquals(93f, effectiveNowLineOffsetDp(91.5f, spans, avoidBorderOverlap = true), 0.001f)
        // Tablet outside border band leaves raw offset intact.
        assertEquals(120f, effectiveNowLineOffsetDp(120f, spans, avoidBorderOverlap = true), 0.001f)
    }
}
