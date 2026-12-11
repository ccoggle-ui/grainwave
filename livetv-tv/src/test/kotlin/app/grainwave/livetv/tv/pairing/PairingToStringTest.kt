// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.pairing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingToStringTest {

    @Test
    fun `waiting toString masks code and qr payload`() {
        val waiting =
            ListenerState.Waiting(
                qrPayloadJson = """{"v":1,"tvPubB64":"qr-payload-secret"}""",
                code = "waiting-code-secret",
                expiresAtMs = 120_000L,
                attemptsRemaining = 5,
            )

        val text = waiting.toString()

        assertFalse(text.contains("waiting-code-secret"))
        assertFalse(text.contains("qr-payload-secret"))
        assertTrue(text.contains("code=***"))
        assertTrue(text.contains("qrPayloadJson=***"))
        assertTrue(text.contains("attemptsRemaining=5"))
        assertTrue(text.contains("expiresAtMs=120000"))
    }
}
