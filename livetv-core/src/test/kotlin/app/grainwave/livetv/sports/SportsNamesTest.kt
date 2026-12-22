// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import org.junit.Assert.assertEquals
import org.junit.Test

class SportsNamesTest {
    @Test
    fun `soccer leagues keep a readable label`() {
        val labels =
            listOf(
                "la-liga" to "La Liga",
                "ligamx" to "Liga MX",
                "ligaportugal" to "Liga Portugal",
                "coupedefrance" to "Coupe de France",
                "premier-league" to "Premier League",
            ).map { (id, name) -> sportsLeagueCode(id, name) }

        assertEquals(listOf("LA LIGA", "LIGA MX", "LIGA PT", "COUPE FR", "PL"), labels)
    }
}
