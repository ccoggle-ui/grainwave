// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sources

import app.grainwave.livetv.tv.pairing.ListenerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePushLayoutSpecTest {

    @Test
    fun waitingStatePlacesRegenerateInHeaderRowAndScrollsToTopOnFocus() {
        val waiting = ListenerState.Waiting(
            qrPayloadJson = "{\"v\":1}",
            code = "ABCD123456",
            expiresAtMs = 120_000L,
            attemptsRemaining = 5,
        )

        val spec = phonePushLayoutSpec(waiting)

        assertEquals(PhonePushRegeneratePlacement.HEADER_ROW, spec.regeneratePlacement)
        assertTrue(spec.scrollToTopOnInitialFocus)
        assertTrue(spec.qrSizeDp <= 148)
        assertTrue(shouldScrollToTopOnFocus(isFocused = true, layoutSpec = spec))
        assertFalse(shouldScrollToTopOnFocus(isFocused = false, layoutSpec = spec))
    }

    @Test
    fun failedAndNullStatesKeepRegenerateBelowContentAndScrollToTopOnFocus() {
        val failedSpec = phonePushLayoutSpec(ListenerState.Failed("BIND_FAILED"))
        val nullSpec = phonePushLayoutSpec(null)

        assertEquals(PhonePushRegeneratePlacement.BELOW_CONTENT, failedSpec.regeneratePlacement)
        assertEquals(PhonePushRegeneratePlacement.BELOW_CONTENT, nullSpec.regeneratePlacement)
        assertTrue(failedSpec.scrollToTopOnInitialFocus)
        assertTrue(nullSpec.scrollToTopOnInitialFocus)
    }
}
