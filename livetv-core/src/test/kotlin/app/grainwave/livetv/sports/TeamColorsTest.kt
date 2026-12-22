// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which team colour is drawn on a card, and how far it is lightened. */
class TeamColorsTest {
    @Test
    fun `a dark colour is lightened only as far as the contrast needs`() {
        val accent = TeamColors.accent("#00143F", null, card = CARD, fallback = FALLBACK)

        val contrast = TeamColors.contrast(accent, CARD)
        assertTrue("reaches 3:1, was $contrast", contrast >= TeamColors.MIN_CONTRAST)
        assertTrue("stops soon after 3:1, was $contrast", contrast < 3.5)
        assertTrue("stays blue", (accent and 0xFF) > ((accent shr 16) and 0xFF))
    }

    @Test
    fun `the lighter colour wins and is kept when its contrast is enough`() {
        assertEquals(GOLD, TeamColors.accent("#203731", "#FFB612", card = CARD, fallback = FALLBACK))
        assertEquals(GOLD, TeamColors.accent("#ffb612", "#203731", card = CARD, fallback = FALLBACK))
    }

    @Test
    fun `a missing or malformed colour leaves the other one, or the fallback`() {
        assertEquals(GOLD, TeamColors.accent(null, "#FFB612", card = CARD, fallback = FALLBACK))
        assertEquals(GOLD, TeamColors.accent("#FFB612", "gold", card = CARD, fallback = FALLBACK))
        for (bad in listOf(null, "", "#FFF", "FFB6120", "#GGGGGG", "#-12345", "#FFB61200")) {
            assertEquals("$bad", FALLBACK, TeamColors.accent(bad, bad, card = CARD, fallback = FALLBACK))
        }
    }

    @Test
    fun `a card too light for the contrast gives the fallback`() {
        assertEquals(FALLBACK, TeamColors.accent("#F0F0F0", null, card = argb(0xFFFFFF), fallback = FALLBACK))
    }

    @Test
    fun `text on a slab is black on light and white on dark`() {
        assertEquals(argb(0x000000), TeamColors.textOn(GOLD))
        assertEquals(argb(0xFFFFFF), TeamColors.textOn(argb(0x00143F)))
    }


    @Test
    fun `the logo for dark backgrounds suits red slabs but not light ones`() {
        assertEquals(true, TeamColors.takesDarkLogo(argb(0xD91244)))
        assertEquals(true, TeamColors.takesDarkLogo(argb(0xE81828)))
        assertEquals(false, TeamColors.takesDarkLogo(GOLD))
        assertEquals(false, TeamColors.takesDarkLogo(argb(0x79A3DC)))
    }

    @Test
    fun `only a logo in its own slab's colour is lost on it`() {
        val base = "https://a.espncdn.com/combiner/i?img=/i/teamlogos"
        for (lost in listOf("nba/500/hou", "nba/500/scoreboard/hou", "nba/500/phi", "mlb/500-dark/pit", "mlb/500/sf", "mlb/500/min")) {
            assertEquals(lost, true, TeamColors.isLogoLostOnSlab("$base/$lost.png&w=64&h=64"))
        }
        for (seen in listOf("nfl/500/sf", "nfl/500/hou", "nhl/500/pit", "nba/500/utah", "nfl/500/phi", "nba/500/min")) {
            assertEquals(seen, false, TeamColors.isLogoLostOnSlab("$base/$seen.png&w=64&h=64"))
        }
        assertEquals(false, TeamColors.isLogoLostOnSlab(null))
    }

    private companion object {
        fun argb(rgb: Int): Int = 0xFF000000.toInt() or rgb

        val CARD = argb(0x16181D)
        val GOLD = argb(0xFFB612)
        val FALLBACK = argb(0x4C8DFF)
    }
}
