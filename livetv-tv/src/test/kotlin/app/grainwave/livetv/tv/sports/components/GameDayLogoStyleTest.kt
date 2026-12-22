// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.grainwave.livetv.sports.TeamColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDayLogoStyleTest {
    @Test
    fun `a logo is chosen for the fill it really sits on`() {
        val raptors = gameDayLogoStyle(Color(0xFFD91244), "https://a.espncdn.com/i/teamlogos/nba/500/tor.png")
        assertTrue(raptors.dark)
        assertFalse(raptors.well)

        val jazzTile = gameDayLogoStyle(Color(0xFF79A3DC), "https://a.espncdn.com/i/teamlogos/nba/500/utah.png")
        assertFalse(jazzTile.dark)

        // Yellow takes no dark logo, but the block that replaces it does.
        val pirates = gameDayLogoStyle(Color(0xFFFDB827), "https://a.espncdn.com/i/teamlogos/mlb/500/pit.png")
        assertTrue(pirates.well)
        assertTrue(pirates.dark)
        assertEquals(Color.White, pirates.tint)
    }

    @Test
    fun `white and cream slabs stand out from a focused tile and other colors stay`() {
        for (white in listOf("#FFFFFF", "#EEE1C6")) {
            val colors = gameDayTeamColors(white, null)
            assertTrue(white, TeamColors.contrast(Color.White.toArgb(), colors.slab.toArgb()) >= 1.55)
            assertEquals(white, colors.slab, colors.accent)
        }
        assertEquals(Color(0xFFFFF200), gameDayTeamColors("#FFF200", null).slab)
        assertEquals(Color(0xFFC4CED4), gameDayTeamColors("#C4CED4", null).slab)
    }
}
