// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import app.grainwave.livetv.zap.LiveKeyMap
import app.grainwave.livetv.zap.ZapDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePlayerKeysTest {
    @Test
    fun channelKeysZapInTheirDirection() {
        assertEquals(
            LivePlayerKeyOutcome.Zap(ZapDirection.UP),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_CHANNEL_UP, digitsPending = false),
        )
        assertEquals(
            LivePlayerKeyOutcome.Zap(ZapDirection.DOWN),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_CHANNEL_DOWN, digitsPending = false),
        )
    }

    @Test
    fun dpadUpDownZapWhileFullscreen() {
        assertEquals(
            LivePlayerKeyOutcome.Zap(ZapDirection.UP),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_DPAD_UP, digitsPending = false),
        )
    }

    @Test
    fun digitsAndNumpadDigitsFeedTheBuffer() {
        assertEquals(LivePlayerKeyOutcome.Digit(7), livePlayerKeyOutcome(LiveKeyMap.KEYCODE_0 + 7, digitsPending = false))
        assertEquals(
            LivePlayerKeyOutcome.Digit(3),
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_NUMPAD_0 + 3, digitsPending = true),
        )
    }

    @Test
    fun okOpensTheMiniGuideUnlessANumberIsPending() {
        assertEquals(
            LivePlayerKeyOutcome.OpenMiniGuide,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_DPAD_CENTER, digitsPending = false),
        )
        assertEquals(
            LivePlayerKeyOutcome.CommitNumber,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_ENTER, digitsPending = true),
        )
    }

    @Test
    fun backCancelsAPendingNumberBeforeLeavingThePlayer() {
        assertEquals(
            LivePlayerKeyOutcome.CancelNumber,
            livePlayerKeyOutcome(LIVE_PLAYER_KEYCODE_BACK, digitsPending = true),
        )
        assertEquals(
            LivePlayerKeyOutcome.ReturnToGuide,
            livePlayerKeyOutcome(LIVE_PLAYER_KEYCODE_BACK, digitsPending = false),
        )
    }

    @Test
    fun lastChannelInfoAndGuideKeys() {
        assertEquals(
            LivePlayerKeyOutcome.LastChannel,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_LAST_CHANNEL, digitsPending = false),
        )
        assertEquals(LivePlayerKeyOutcome.ShowBanner, livePlayerKeyOutcome(LiveKeyMap.KEYCODE_INFO, digitsPending = false))
        assertEquals(
            LivePlayerKeyOutcome.ReturnToGuide,
            livePlayerKeyOutcome(LiveKeyMap.KEYCODE_GUIDE, digitsPending = false),
        )
    }

    @Test
    fun unrelatedKeysAreLeftToThePlatform() {
        assertEquals(LivePlayerKeyOutcome.Unhandled, livePlayerKeyOutcome(LiveKeyMap.KEYCODE_DPAD_CENTER - 1, digitsPending = false))
    }
}
