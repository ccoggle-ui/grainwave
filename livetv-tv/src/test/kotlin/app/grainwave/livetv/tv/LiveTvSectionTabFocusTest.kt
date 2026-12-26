// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveTvSectionTabFocusTest {
    @Test
    fun `switching from guide to a non-guide section via tab focuses that tab`() {
        assertEquals(
            LiveTvSection.Recordings,
            tabToFocusAfterSectionSwitch(LiveTvScreen.Guide, LiveTvScreen.Recordings, viaTab = true),
        )
        assertEquals(
            LiveTvSection.Reminders,
            tabToFocusAfterSectionSwitch(LiveTvScreen.Guide, LiveTvScreen.Reminders, viaTab = true),
        )
        assertEquals(
            LiveTvSection.Sports,
            tabToFocusAfterSectionSwitch(LiveTvScreen.Guide, LiveTvScreen.Sports, viaTab = true),
        )
    }

    @Test
    fun `non-tab entries never request tab focus`() {
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Guide, LiveTvScreen.Recordings, viaTab = false))
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Guide, LiveTvScreen.Sports, viaTab = false))
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Player, LiveTvScreen.Recordings, viaTab = false))
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Player, LiveTvScreen.Sports, viaTab = false))
    }

    @Test
    fun `switching between non-guide tabs or returning to guide does not request tab focus`() {
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Sports, LiveTvScreen.Recordings, viaTab = true))
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Recordings, LiveTvScreen.Reminders, viaTab = true))
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Recordings, LiveTvScreen.Recordings, viaTab = true))
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Recordings, LiveTvScreen.Guide, viaTab = true))
        assertNull(tabToFocusAfterSectionSwitch(LiveTvScreen.Guide, LiveTvScreen.Guide, viaTab = true))
    }
}
