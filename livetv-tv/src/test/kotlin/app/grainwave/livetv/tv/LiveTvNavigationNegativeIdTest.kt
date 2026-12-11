// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveTvNavigationNegativeIdTest {

    @Test
    fun negativeLocalChannelIdIsAccepted() {
        assertEquals(-5, liveTvTuneChannelId("grainwave://livetv/tune/-5"))
    }

    @Test
    fun positiveChannelIdIsStillAccepted() {
        assertEquals(42, liveTvTuneChannelId("grainwave://livetv/tune/42"))
    }

    @Test
    fun zeroChannelIdIsRejected() {
        assertNull(liveTvTuneChannelId("grainwave://livetv/tune/0"))
    }

    @Test
    fun nonNumericChannelIdIsRejected() {
        assertNull(liveTvTuneChannelId("grainwave://livetv/tune/abc"))
    }
}
