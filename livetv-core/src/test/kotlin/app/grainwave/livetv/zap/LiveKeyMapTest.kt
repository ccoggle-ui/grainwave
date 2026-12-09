// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The key map is the contract between the remote control and the zapping engine, so every key the
 * plan names is pinned here, plus the values themselves: they are `android.view.KeyEvent`'s, copied
 * as plain `Int`s so this test can run on the JVM.
 */
class LiveKeyMapTest {
    @Test
    fun `channel keys always zap`() {
        assertEquals(
            LiveKeyAction.Zap(ZapDirection.UP),
            LiveKeyMap.resolve(LiveKeyMap.KEYCODE_CHANNEL_UP, fullscreen = true),
        )
        assertEquals(
            LiveKeyAction.Zap(ZapDirection.DOWN),
            LiveKeyMap.resolve(LiveKeyMap.KEYCODE_CHANNEL_DOWN, fullscreen = true),
        )
        assertEquals(
            LiveKeyAction.Zap(ZapDirection.UP),
            LiveKeyMap.resolve(LiveKeyMap.KEYCODE_CHANNEL_UP, fullscreen = false),
        )
    }

    @Test
    fun `dpad up and down zap only in fullscreen`() {
        assertEquals(
            LiveKeyAction.Zap(ZapDirection.UP),
            LiveKeyMap.resolve(LiveKeyMap.KEYCODE_DPAD_UP, fullscreen = true),
        )
        assertEquals(
            LiveKeyAction.Zap(ZapDirection.DOWN),
            LiveKeyMap.resolve(LiveKeyMap.KEYCODE_DPAD_DOWN),
        )
        assertNull(LiveKeyMap.resolve(LiveKeyMap.KEYCODE_DPAD_UP, fullscreen = false))
        assertNull(LiveKeyMap.resolve(LiveKeyMap.KEYCODE_DPAD_DOWN, fullscreen = false))
    }

    @Test
    fun `the number row and the numpad both enter digits`() {
        (0..9).forEach { digit ->
            assertEquals(LiveKeyAction.Digit(digit), LiveKeyMap.resolve(LiveKeyMap.KEYCODE_0 + digit))
            assertEquals(
                LiveKeyAction.Digit(digit),
                LiveKeyMap.resolve(LiveKeyMap.KEYCODE_NUMPAD_0 + digit),
            )
        }
    }

    @Test
    fun `last channel comes from both the dedicated and the media key`() {
        assertEquals(LiveKeyAction.LastChannel, LiveKeyMap.resolve(LiveKeyMap.KEYCODE_LAST_CHANNEL))
        assertEquals(LiveKeyAction.LastChannel, LiveKeyMap.resolve(LiveKeyMap.KEYCODE_MEDIA_PREVIOUS))
    }

    @Test
    fun `center, enter, guide and info are resolved`() {
        assertEquals(LiveKeyAction.ToggleOsd, LiveKeyMap.resolve(LiveKeyMap.KEYCODE_DPAD_CENTER))
        assertEquals(LiveKeyAction.ToggleOsd, LiveKeyMap.resolve(LiveKeyMap.KEYCODE_ENTER))
        assertEquals(LiveKeyAction.OpenGuide, LiveKeyMap.resolve(LiveKeyMap.KEYCODE_GUIDE))
        assertEquals(LiveKeyAction.ShowBanner, LiveKeyMap.resolve(LiveKeyMap.KEYCODE_INFO))
    }

    @Test
    fun `keys Live TV does not own are left alone`() {
        assertNull("D-pad left belongs to the OSD", LiveKeyMap.resolve(21))
        assertNull("play/pause belongs to the player", LiveKeyMap.resolve(85))
        assertNull(LiveKeyMap.resolve(0))
        assertNull(LiveKeyMap.resolve(4))
    }

    @Test
    fun `the keycodes are the android KeyEvent values`() {
        assertEquals(7, LiveKeyMap.KEYCODE_0)
        assertEquals(16, LiveKeyMap.KEYCODE_9)
        assertEquals(19, LiveKeyMap.KEYCODE_DPAD_UP)
        assertEquals(20, LiveKeyMap.KEYCODE_DPAD_DOWN)
        assertEquals(23, LiveKeyMap.KEYCODE_DPAD_CENTER)
        assertEquals(66, LiveKeyMap.KEYCODE_ENTER)
        assertEquals(88, LiveKeyMap.KEYCODE_MEDIA_PREVIOUS)
        assertEquals(144, LiveKeyMap.KEYCODE_NUMPAD_0)
        assertEquals(153, LiveKeyMap.KEYCODE_NUMPAD_9)
        assertEquals(165, LiveKeyMap.KEYCODE_INFO)
        assertEquals(166, LiveKeyMap.KEYCODE_CHANNEL_UP)
        assertEquals(167, LiveKeyMap.KEYCODE_CHANNEL_DOWN)
        assertEquals(172, LiveKeyMap.KEYCODE_GUIDE)
        assertEquals(229, LiveKeyMap.KEYCODE_LAST_CHANNEL)
    }
}
