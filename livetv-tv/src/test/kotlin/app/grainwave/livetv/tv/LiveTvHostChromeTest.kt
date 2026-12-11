// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvHostChromeTest {

    @Test
    fun hidesHostTopBarForFullscreenPlayerAndMultiViewOnly() {
        assertTrue(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.Player))
        assertTrue(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.MultiView))

        assertFalse(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.Guide))
        assertFalse(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.Search))
        assertFalse(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.Settings))
        assertFalse(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.Sports))
        assertFalse(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.SportsGame))
        assertFalse(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.SportsCalendar))
        assertFalse(shouldHideHostTopBarForLiveTvScreen(LiveTvScreen.Recordings))
    }
}
