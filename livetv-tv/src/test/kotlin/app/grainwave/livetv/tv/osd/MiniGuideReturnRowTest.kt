// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.osd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniGuideReturnRowTest {
    @Test
    fun returnsRequestedRowWhenStillAvailable() {
        val available = setOf(
            MiniGuideReturnRow.Audio,
            MiniGuideReturnRow.Subtitles,
            MiniGuideReturnRow.Picture,
        )
        assertEquals(
            MiniGuideReturnRow.Subtitles,
            resolveMiniGuideReturnRow(MiniGuideReturnRow.Subtitles, available),
        )
    }

    @Test
    fun fallsBackToNextRowBelowWhenRequestedDisappeared() {
        val available = setOf(
            MiniGuideReturnRow.Record,
            MiniGuideReturnRow.Audio,
            MiniGuideReturnRow.Picture,
            MiniGuideReturnRow.SleepTimer,
        )
        assertEquals(
            MiniGuideReturnRow.Picture,
            resolveMiniGuideReturnRow(MiniGuideReturnRow.Subtitles, available),
        )
    }

    @Test
    fun fallsBackToNearestRowAboveWhenNothingBelowIsAvailable() {
        val available = setOf(
            MiniGuideReturnRow.Record,
            MiniGuideReturnRow.Audio,
        )
        assertEquals(
            MiniGuideReturnRow.Audio,
            resolveMiniGuideReturnRow(MiniGuideReturnRow.AddToList, available),
        )
    }

    @Test
    fun returnsNullWhenNoActionRowRemains() {
        assertNull(resolveMiniGuideReturnRow(MiniGuideReturnRow.Audio, emptySet()))
    }
}
