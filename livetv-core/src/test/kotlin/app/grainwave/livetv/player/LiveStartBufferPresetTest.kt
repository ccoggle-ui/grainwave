// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The mapping from the `start_buffer_preset` preference onto Media3's `bufferForPlaybackMs`.
 *
 * The preset is stored by wire value, so these assertions are also the guarantee that what a
 * viewer already chose keeps its meaning when the entries are renamed or reordered.
 */
class LiveStartBufferPresetTest {
    @Test
    fun `each preset carries the start threshold the settings screen promises`() {
        assertEquals(1_000, LiveStartBufferPreset.FAST.bufferForPlaybackMs)
        assertEquals(1_500, LiveStartBufferPreset.BALANCED.bufferForPlaybackMs)
        assertEquals(3_000, LiveStartBufferPreset.STABLE.bufferForPlaybackMs)
    }

    @Test
    fun `balanced is the default and matches the threshold the engine hardcoded`() {
        assertEquals(LiveStartBufferPreset.BALANCED, LiveStartBufferPreset.DEFAULT)
        assertEquals(1_500, LiveStartBufferPreset.DEFAULT_BUFFER_FOR_PLAYBACK_MS)
    }

    @Test
    fun `every preset round trips through its wire value`() {
        for (preset in LiveStartBufferPreset.entries) {
            assertEquals(preset, LiveStartBufferPreset.fromWire(preset.wireValue))
        }
        assertEquals(LiveStartBufferPreset.FAST, LiveStartBufferPreset.fromWire(" FAST "))
    }

    @Test
    fun `an absent or unknown stored preset falls back to the default`() {
        assertEquals(LiveStartBufferPreset.DEFAULT, LiveStartBufferPreset.fromWire(null))
        assertEquals(LiveStartBufferPreset.DEFAULT, LiveStartBufferPreset.fromWire(""))
        assertEquals(LiveStartBufferPreset.DEFAULT, LiveStartBufferPreset.fromWire("turbo"))
    }

    @Test
    fun `cycling walks the menu order and wraps`() {
        assertEquals(LiveStartBufferPreset.BALANCED, LiveStartBufferPreset.next(LiveStartBufferPreset.FAST))
        assertEquals(LiveStartBufferPreset.STABLE, LiveStartBufferPreset.next(LiveStartBufferPreset.BALANCED))
        assertEquals(LiveStartBufferPreset.FAST, LiveStartBufferPreset.next(LiveStartBufferPreset.STABLE))
    }
}
