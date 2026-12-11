// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.concurrent.CancellationException

/**
 * Split-code format/normalization, PBKDF2 + AES-256-GCM round-trips and Hashcash proof-of-work
 * for Device Setup Transfer. Iterations are lowered where the contract allows it so the suite
 * stays fast; one case still exercises the real 250k default.
 */
class ConfigTransferCryptoTest {

    @Test
    fun `generated 14-char code formats as 4-5-5 and parses back`() {
        val code = ConfigTransferCrypto.generateSplitCode(includeM3u = false)

        assertTrue(code.formattedCode.matches(Regex("[0-9A-Z]{4}-[0-9A-Z]{5}-[0-9A-Z]{5}")))
        assertEquals(ConfigTransferCrypto.normalizeSplitCodeInput(code.formattedCode).length, 14)
        assertEquals(6, code.lookupId.length)
        assertEquals(8, code.secret.length)
        assertFalse(code.includesM3u)
        assertTrue(code.lookupId.all { it in ConfigTransferCrypto.CROCKFORD_ALPHABET })
        assertTrue(code.secret.all { it in ConfigTransferCrypto.CROCKFORD_ALPHABET })

        val parsed = ConfigTransferCrypto.parseSplitCode(code.formattedCode)
        assertNotNull(parsed)
        assertEquals(code.lookupId, parsed?.lookupId)
        assertEquals(code.secret, parsed?.secret)
        assertEquals(code.formattedCode, parsed?.formattedCode)
    }

    @Test
    fun `generated 16-char code formats as 4-4-4-4 and parses back`() {
        val code = ConfigTransferCrypto.generateSplitCode(includeM3u = true)

        assertTrue(code.formattedCode.matches(Regex("[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}")))
        assertEquals(ConfigTransferCrypto.normalizeSplitCodeInput(code.formattedCode).length, 16)
        assertEquals(6, code.lookupId.length)
        assertEquals(10, code.secret.length)
        assertTrue(code.includesM3u)

        val parsed = ConfigTransferCrypto.parseSplitCode(code.formattedCode)
        assertNotNull(parsed)
        assertEquals(code.lookupId, parsed?.lookupId)
        assertEquals(code.secret, parsed?.secret)
        assertTrue(parsed?.includesM3u == true)
    }

    @Test
    fun `parse normalizes lowercase hyphens spaces and I-L-O confusions`() {
        // I->1, L->1, O->0, 0->0: lookupId "110012", secret "3456789A".
        val parsed = ConfigTransferCrypto.parseSplitCode("il0o-1234 56789a")

        assertNotNull(parsed)
        assertEquals("110012", parsed?.lookupId)
        assertEquals("3456789A", parsed?.secret)
        assertEquals("1100-12345-6789A", parsed?.formattedCode)
        assertFalse(parsed?.includesM3u == true)
    }

    @Test
    fun `parse rejects wrong lengths and non-Crockford characters`() {
        assertNull(ConfigTransferCrypto.parseSplitCode(""))
        assertNull(ConfigTransferCrypto.parseSplitCode("ABC123")) // too short
        assertNull(ConfigTransferCrypto.parseSplitCode("0123456789ABCU")) // 14 chars but U is not Crockford
        assertNull(ConfigTransferCrypto.parseSplitCode("0123456789ABCDE")) // 15 chars
        assertNull(ConfigTransferCrypto.parseSplitCode("0123456789ABCDEFG")) // 17 chars
        assertNull(ConfigTransferCrypto.parseSplitCode("01234!6789ABCD"))
    }

    @Test
    fun `PBKDF2 derives a deterministic 256-bit key`() {
        val salt = ByteArray(16) { it.toByte() }

        val first = ConfigTransferCrypto.deriveKey("SECRET42", salt, iterations = 1_000)
        val second = ConfigTransferCrypto.deriveKey("SECRET42", salt, iterations = 1_000)
        val otherSalt = ConfigTransferCrypto.deriveKey("SECRET42", ByteArray(16) { (it + 1).toByte() }, 1_000)

        assertArrayEquals(first, second)
        assertEquals(32, first.size)
        assertFalse(first.contentEquals(otherSalt))
    }

    @Test
    fun `pure-Kotlin PBKDF2 fallback matches SecretKeyFactory byte-for-byte`() {
        // Standard PBKDF2-HMAC-SHA256 vectors (password / salt / iterations), including the
        // iterations=1 edge (no XOR iterations) and a multi-thousand-iteration case.
        val vectors = listOf(
            Triple("password", "salt", 1),
            Triple("password", "salt", 2),
            Triple("password", "salt", 4096),
            Triple("SECRET42", "0123456789abcdef", 1_000),
        )
        for ((password, saltText, iterations) in vectors) {
            val salt = saltText.toByteArray(Charsets.UTF_8)
            assertArrayEquals(
                ConfigTransferCrypto.deriveKey(password, salt, iterations),
                ConfigTransferCrypto.pbkdf2HmacSha256Fallback(
                    password = password.toByteArray(Charsets.UTF_8),
                    salt = salt,
                    iterations = iterations,
                    keyLengthBytes = ConfigTransferCrypto.KEY_BITS / 8,
                ),
            )
        }

        // Random salts, as minted per blob by encrypt().
        val random = SecureRandom()
        repeat(5) {
            val salt = ByteArray(ConfigTransferCrypto.SALT_BYTES).also(random::nextBytes)
            assertArrayEquals(
                ConfigTransferCrypto.deriveKey("SECRET42", salt, iterations = 1_000),
                ConfigTransferCrypto.pbkdf2HmacSha256Fallback(
                    password = "SECRET42".toByteArray(Charsets.UTF_8),
                    salt = salt,
                    iterations = 1_000,
                    keyLengthBytes = ConfigTransferCrypto.KEY_BITS / 8,
                ),
            )
        }
    }

    @Test
    fun `AES-GCM round trip with the default 250k iterations`() {
        val plaintext = "{\"hello\":\"world\"}".toByteArray(Charsets.UTF_8)
        val code = ConfigTransferCrypto.generateSplitCode(includeM3u = true)

        val blob = ConfigTransferCrypto.encrypt(plaintext, code.lookupId, code.secret)
        val decrypted = ConfigTransferCrypto.decrypt(
            salt = blob.salt,
            ciphertext = blob.ciphertext,
            lookupId = code.lookupId,
            secret = code.secret,
            iterations = ConfigTransferCrypto.DEFAULT_KDF_ITERATIONS,
        )

        assertEquals(16, blob.salt.size)
        // 12-byte IV prefix + plaintext + 16-byte GCM tag.
        assertEquals(12 + plaintext.size + 16, blob.ciphertext.size)
        assertArrayEquals(plaintext, decrypted)
    }

    @Test
    fun `wrong secret fails authentication`() {
        val blob = ConfigTransferCrypto.encrypt(
            plaintext = "payload".toByteArray(Charsets.UTF_8),
            lookupId = "ABC123",
            secret = "RIGHTSECRET",
            iterations = 1_000,
        )

        assertThrows(ConfigTransferCryptoException::class.java) {
            ConfigTransferCrypto.decrypt(blob.salt, blob.ciphertext, "ABC123", "WRONGSECRET", 1_000)
        }
    }

    @Test
    fun `wrong lookupId fails because the AAD binds the ciphertext`() {
        val blob = ConfigTransferCrypto.encrypt(
            plaintext = "payload".toByteArray(Charsets.UTF_8),
            lookupId = "ABC123",
            secret = "SECRET",
            iterations = 1_000,
        )

        assertThrows(ConfigTransferCryptoException::class.java) {
            ConfigTransferCrypto.decrypt(blob.salt, blob.ciphertext, "XYZ789", "SECRET", 1_000)
        }
    }

    @Test
    fun `tampered ciphertext fails authentication`() {
        val blob = ConfigTransferCrypto.encrypt(
            plaintext = "payload".toByteArray(Charsets.UTF_8),
            lookupId = "ABC123",
            secret = "SECRET",
            iterations = 1_000,
        )
        val tampered = blob.ciphertext.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0x01).toByte()

        assertThrows(ConfigTransferCryptoException::class.java) {
            ConfigTransferCrypto.decrypt(blob.salt, tampered, "ABC123", "SECRET", 1_000)
        }
    }

    @Test
    fun `each encryption mints a fresh salt and IV`() {
        val plaintext = "same".toByteArray(Charsets.UTF_8)
        val first = ConfigTransferCrypto.encrypt(plaintext, "ABC123", "SECRET", iterations = 1_000)
        val second = ConfigTransferCrypto.encrypt(plaintext, "ABC123", "SECRET", iterations = 1_000)

        assertFalse(first.salt.contentEquals(second.salt))
        assertFalse(first.ciphertext.contentEquals(second.ciphertext))
        assertNotEquals(first, second)
    }

    @Test
    fun `hashcash solution verifies and a failing nonce does not`() {
        val challenge = "transfer-challenge-0123456789"
        val nonce = ConfigTransferCrypto.solveHashcash(challenge, difficultyBits = 16)

        assertTrue(ConfigTransferCrypto.verifyHashcash(challenge, nonce, difficultyBits = 16))
        assertTrue(ConfigTransferCrypto.verifyHashcash(challenge, nonce, difficultyBits = 8))

        var failingNonce = 0
        while (ConfigTransferCrypto.verifyHashcash(challenge, failingNonce.toString(), difficultyBits = 16)) {
            failingNonce++
        }
        assertFalse(ConfigTransferCrypto.verifyHashcash(challenge, failingNonce.toString(), difficultyBits = 16))
        assertNotEquals(nonce, failingNonce.toString())
        assertTrue(ConfigTransferCrypto.verifyHashcash(challenge, "anything", difficultyBits = 0))
    }

    @Test
    fun `solveHashcash is cancellable and rejects difficulty over 24`() {
        assertThrows(CancellationException::class.java) {
            ConfigTransferCrypto.solveHashcash("challenge", difficultyBits = 24, isCancelled = { true })
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConfigTransferCrypto.solveHashcash("challenge", difficultyBits = 25)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConfigTransferCrypto.solveHashcash("challenge", difficultyBits = -1)
        }
        // The default isCancelled keeps existing two-argument callers working.
        val nonce = ConfigTransferCrypto.solveHashcash("challenge", difficultyBits = 4)
        assertTrue(ConfigTransferCrypto.verifyHashcash("challenge", nonce, difficultyBits = 4))
    }

    @Test
    fun `SplitCode toString is redacted`() {
        val code = SplitCode(
            lookupId = "LOOKUP",
            secret = "SUPERSECRET",
            formattedCode = "LOOK-SUPERSECRET",
            includesM3u = false,
        )

        val text = code.toString()
        assertTrue(text.contains("[REDACTED]"))
        assertFalse(text.contains("SUPERSECRET"))
        assertFalse(text.contains("LOOKUP"))
    }

    @Test
    fun `base64 round trip and malformed input rejection`() {
        val bytes = ByteArray(64) { (it * 7).toByte() }

        assertArrayEquals(bytes, ConfigTransferCrypto.decodeBase64(ConfigTransferCrypto.encodeBase64(bytes)))
        assertArrayEquals(ByteArray(0), ConfigTransferCrypto.decodeBase64(""))
        assertThrows(ConfigTransferCryptoException::class.java) {
            ConfigTransferCrypto.decodeBase64("not*base64!")
        }
        assertThrows(ConfigTransferCryptoException::class.java) {
            ConfigTransferCrypto.decodeBase64("A") // single sextet cannot encode a byte
        }
    }
}
