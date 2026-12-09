// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideCellKeyTest {

    private fun programme(id: String, start: String = "2026-12-04T09:00:00Z", end: String = "2026-12-04T10:00:00Z") =
        GuideProgrammeDto(id = id, start = start, end = end, title = id)

    @Test
    fun identicalAirtimesWithDifferentIdsGetDistinctKeys() {
        val keys = guideCellKeys("101", listOf(programme("a"), programme("b")))

        assertEquals(2, keys.toSet().size)
        assertFalse(keys.any { it.contains('#') })
    }

    @Test
    fun repeatedIdenticalTupleGetsOrdinalSuffix() {
        val keys = guideCellKeys("101", listOf(programme("a"), programme("a"), programme("a")))

        assertEquals(3, keys.toSet().size)
        assertEquals("101|2026-12-04T09:00:00Z|2026-12-04T10:00:00Z|a", keys[0])
        assertTrue(keys[1].endsWith("#2"))
        assertTrue(keys[2].endsWith("#3"))
    }

    @Test
    fun nonDuplicateKeyHasNoSuffixAndCarriesChannelAirtimeAndId() {
        val keys = guideCellKeys(
            "7",
            listOf(programme("x", start = "2026-12-04T08:00:00Z", end = "2026-12-04T09:00:00Z")),
        )

        assertEquals("7|2026-12-04T08:00:00Z|2026-12-04T09:00:00Z|x", keys.single())
    }

    @Test
    fun keyOfAProgrammeIsStableWhenAnEarlierProgrammeIsMergedInFront() {
        val early = programme("early", start = "2026-12-04T08:00:00Z", end = "2026-12-04T09:00:00Z")
        val airing = programme("airing")

        val before = guideCellKeys("101", listOf(airing))
        val after = guideCellKeys("101", listOf(early, airing))

        assertEquals(before.single(), after[1])
    }

    @Test
    fun ordinalOfARepeatedTupleIsStableWhenAnEarlierProgrammeIsMergedInFront() {
        val early = programme("early", start = "2026-12-04T08:00:00Z", end = "2026-12-04T09:00:00Z")
        val dup = programme("a")

        val before = guideCellKeys("101", listOf(dup, dup))
        val after = guideCellKeys("101", listOf(early, dup, dup))

        assertEquals(before[0], after[1])
        assertEquals(before[1], after[2])
    }

    @Test
    fun placeholderKeyDoesNotCollideWithProgrammeKeys() {
        val keys = guideCellKeys("101", listOf(programme("a")))

        assertNotEquals(guidePlaceholderKey("101"), keys.single())
    }
}
