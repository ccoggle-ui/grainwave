// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvImeFormKitTest {

    @Test
    fun effectiveDialogImeBottomIsZeroWhenKeyboardClosedAndUnrequested() {
        assertEquals(
            0f,
            effectiveTvDialogImeBottomDp(
                imeBottomDp = 0f,
                imeVisible = false,
                imeRequested = false,
                viewportHeightDp = 540f,
            ),
            0.01f,
        )
    }

    @Test
    fun floatingTvKeyboardWithZeroInsetGetsFallbackClearanceAt1080p() {
        assertEquals(
            TV_FLOATING_IME_CLEARANCE_DP,
            effectiveTvDialogImeBottomDp(
                imeBottomDp = 0f,
                imeVisible = true,
                imeRequested = false,
                viewportHeightDp = 540f,
            ),
            0.01f,
        )
    }

    @Test
    fun requestedKeyboardReservesClearanceBeforePlatformInsetArrives() {
        assertEquals(
            TV_FLOATING_IME_CLEARANCE_DP,
            effectiveTvDialogImeBottomDp(
                imeBottomDp = 0f,
                imeVisible = false,
                imeRequested = true,
                viewportHeightDp = 540f,
            ),
            0.01f,
        )
    }

    @Test
    fun largerPlatformInsetOverridesFallbackClearance() {
        assertEquals(
            275f,
            effectiveTvDialogImeBottomDp(
                imeBottomDp = 275f,
                imeVisible = true,
                imeRequested = true,
                viewportHeightDp = 540f,
            ),
            0.01f,
        )
    }

    @Test
    fun fallbackClearanceCapsToViewportFractionOnShortViewports() {
        assertEquals(
            360f * TV_FLOATING_IME_MAX_FRACTION,
            effectiveTvDialogImeBottomDp(
                imeBottomDp = 0f,
                imeVisible = true,
                imeRequested = true,
                viewportHeightDp = 360f,
            ),
            0.01f,
        )
    }

    @Test
    fun imeGateClosesOnlyWhenImeTransitionsFromVisibleToHidden() {
        assertTrue(shouldCloseImeGateOnImeHidden(previousImeVisible = true, currentImeVisible = false))
        assertFalse(shouldCloseImeGateOnImeHidden(previousImeVisible = false, currentImeVisible = false))
        assertFalse(shouldCloseImeGateOnImeHidden(previousImeVisible = false, currentImeVisible = true))
        assertFalse(shouldCloseImeGateOnImeHidden(previousImeVisible = true, currentImeVisible = true))
    }

    @Test
    fun selectToShowGatePreservesParkedHandoffAndIsolatesTokenOwnership() {
        val gate = LiveTvSelectToShowImeGate()
        val labelToken = Any()
        val playlistToken = Any()

        assertFalse(gate.isOpen)

        gate.open(labelToken)
        assertTrue(gate.isOpen)

        // IME Next parks the outgoing token so the arriving field keeps the session alive.
        gate.park(labelToken)
        assertTrue(gate.isOpen)

        // Incoming field adopts the gate; a delayed close from the outgoing field must not drop it.
        gate.open(playlistToken)
        gate.close(labelToken)
        assertTrue(gate.isOpen)

        // Closing the active owner or calling closeAll() drops permission.
        gate.close(playlistToken)
        assertFalse(gate.isOpen)

        gate.open(labelToken)
        gate.park(labelToken)
        gate.closeAll()
        assertFalse(gate.isOpen)
    }
}
