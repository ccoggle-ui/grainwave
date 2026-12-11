package app.grainwave.livetv.tv.sources

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class QrRendererTest {

    // Todo 20 `Waiting` QR payload shape: {v, ip, port, tvPubB64, nonceB64, expiresAtMs}.
    private val payloadJson =
        """{"v":1,"ip":"192.168.1.50","port":49152,"tvPubB64":"BO29kZ2FpbndhdmUtbGl2ZXR2LXBhaXJpbmc=","nonceB64":"MTIzNDU2Nzg5MGFiY2RlZg==","expiresAtMs":1767225600000}"""

    @Test
    fun `matrix is square with at least 21x21 modules`() {
        val matrix = qrMatrix(payloadJson)

        assertTrue("height was ${matrix.size}", matrix.size >= 21)
        matrix.forEachIndexed { y, row ->
            assertEquals("row $y width", matrix.size, row.size)
        }
    }

    @Test
    fun `finder patterns are present at the three corners past the quiet zone`() {
        val matrix = qrMatrix(payloadJson)
        val size = matrix.size
        val q = QR_QUIET_ZONE_MODULES

        // Quiet zone itself is light.
        for (i in 0 until q) {
            assertTrue("top quiet-zone row $i is light", matrix[i].all { !it })
            assertTrue("left quiet-zone column $i is light", matrix.all { !it[i] })
        }

        assertFinderPattern(matrix, originX = q, originY = q) // top-left
        assertFinderPattern(matrix, originX = size - q - 7, originY = q) // top-right
        assertFinderPattern(matrix, originX = q, originY = size - q - 7) // bottom-left
    }

    /** 7x7 finder: dark border, light ring, dark 3x3 centre. */
    private fun assertFinderPattern(matrix: Array<BooleanArray>, originX: Int, originY: Int) {
        for (dy in 0 until 7) {
            for (dx in 0 until 7) {
                val onBorder = dx == 0 || dx == 6 || dy == 0 || dy == 6
                val inCentre = dx in 2..4 && dy in 2..4
                val expectedDark = onBorder || inCentre
                assertEquals(
                    "module (${originX + dx}, ${originY + dy})",
                    expectedDark,
                    matrix[originY + dy][originX + dx],
                )
            }
        }
    }

    @Test
    fun `blank payload throws QrEncodeException`() {
        try {
            qrMatrix("   ")
            fail("expected QrEncodeException for a blank payload")
        } catch (e: QrEncodeException) {
            // expected
        }
    }

    @Test
    fun `payload JSON contains the expected keys and no pin or code key`() {
        val keys = Regex("\"([^\"]+)\"\\s*:").findAll(payloadJson).map { it.groupValues[1] }.toList()

        assertEquals(
            setOf("v", "ip", "port", "tvPubB64", "nonceB64", "expiresAtMs"),
            keys.toSet(),
        )
        assertTrue(
            "payload must not carry a pin/code key, was $keys",
            keys.none { it.equals("pin", ignoreCase = true) || it.equals("code", ignoreCase = true) },
        )

        // And the exact payload string still encodes.
        assertTrue(qrMatrix(payloadJson).isNotEmpty())
    }
}
