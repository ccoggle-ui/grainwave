// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import org.junit.Assert.assertEquals
import org.junit.Test

class RemapFocusColumnTest {

    private val extra = programme("extra")
    private val perfect = programme("perfect")
    private val comics = programme("comics")

    @Test
    fun `an earlier programme merged in front keeps focus on the same programme`() {
        val previous = listOf(extra, perfect, comics)
        val merged = listOf(programme("early"), extra, perfect, comics)

        assertEquals(2, remapFocusColumn(previous = previous, column = 1, merged = merged))
    }

    @Test
    fun `an unchanged list keeps the column`() {
        val list = listOf(extra, perfect, comics)

        assertEquals(1, remapFocusColumn(previous = list, column = 1, merged = list))
    }

    @Test
    fun `a focused programme that is no longer merged keeps the stored column`() {
        val previous = listOf(extra, perfect)
        val merged = listOf(programme("early"), comics)

        assertEquals(1, remapFocusColumn(previous = previous, column = 1, merged = merged))
    }

    @Test
    fun `no programme under the column keeps the column`() {
        assertEquals(0, remapFocusColumn(previous = emptyList(), column = 0, merged = listOf(extra)))
    }

    private fun programme(id: String) = GuideProgrammeDto(id = id, start = "2026-12-04T09:00:00Z", end = "2026-12-04T10:00:00Z", title = id)
}
