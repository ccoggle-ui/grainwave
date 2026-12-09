// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.player.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideChannelHistoryTest {
    @Test
    fun `channelBefore returns previous channel when target matches last`() {
        val history = GuideChannelHistory()
        val ch1 = LiveChannel(1, "One")
        val ch2 = LiveChannel(2, "Two")

        history.record(ch1)
        history.record(ch2)

        assertEquals(ch1, history.channelBefore(targetId = 2, current = ch2))
        assertEquals(ch2, history.channelBefore(targetId = 3, current = null))
    }

    @Test
    fun `clear drops remembered guide history so stale channels do not leak`() {
        val history = GuideChannelHistory()
        val ch1 = LiveChannel(1, "One")
        val ch2 = LiveChannel(2, "Two")

        history.record(ch1)
        history.record(ch2)
        history.clear()

        assertNull(history.channelBefore(targetId = 3, current = null))
        assertEquals(ch1, history.channelBefore(targetId = 3, current = ch1))
    }
}
