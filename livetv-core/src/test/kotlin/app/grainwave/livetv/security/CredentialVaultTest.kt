// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.security

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Credential vault (todo 4b): Tink box round-trip, tamper and wrong-key failures,
 * and the JVM-testable file store used by `KeystoreTinkCredentialVault`.
 */
class CredentialVaultTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("credential-vault-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `box round-trips plaintext`() {
        val box = TinkAeadBox(TinkAeadBox.generateKeysetBytes())
        val plaintext = "vault round-trip".toByteArray(Charsets.UTF_8)

        val ciphertext = box.encrypt(plaintext)

        assertArrayEquals(plaintext, box.decrypt(ciphertext))
    }

    @Test
    fun `box round-trips with associated data`() {
        val box = TinkAeadBox(TinkAeadBox.generateKeysetBytes())
        val associatedData = "source-1".toByteArray(Charsets.UTF_8)
        val plaintext = "bound plaintext".toByteArray(Charsets.UTF_8)

        val ciphertext = box.encrypt(plaintext, associatedData)

        assertArrayEquals(plaintext, box.decrypt(ciphertext, associatedData))
        assertThrows(VaultException::class.java) {
            box.decrypt(ciphertext, "other-source".toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun `tampered ciphertext throws VaultException`() {
        val box = TinkAeadBox(TinkAeadBox.generateKeysetBytes())
        val ciphertext = box.encrypt("tamper target".toByteArray(Charsets.UTF_8))
        val tampered = ciphertext.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 1).toByte()

        assertThrows(VaultException::class.java) {
            box.decrypt(tampered)
        }
    }

    @Test
    fun `wrong keyset throws VaultException`() {
        val box = TinkAeadBox(TinkAeadBox.generateKeysetBytes())
        val wrongBox = TinkAeadBox(TinkAeadBox.generateKeysetBytes())
        val ciphertext = box.encrypt("wrong key target".toByteArray(Charsets.UTF_8))

        assertThrows(VaultException::class.java) {
            wrongBox.decrypt(ciphertext)
        }
    }

    @Test
    fun `ciphertext does not contain plaintext`() {
        val box = TinkAeadBox(TinkAeadBox.generateKeysetBytes())
        val secret = "super-secret-value-12345"
        val ciphertext = box.encrypt(secret.toByteArray(Charsets.UTF_8))

        assertFalse(String(ciphertext, Charsets.ISO_8859_1).contains(secret))
    }

    @Test
    fun `garbage keyset bytes throw VaultException`() {
        assertThrows(VaultException::class.java) {
            TinkAeadBox(byteArrayOf(1, 2, 3, 4))
        }
    }

    @Test
    fun `file store round-trips, hides plaintext, and delete removes the entry`() =
        runBlocking {
            val store = FileCredentialStore(tempDir, TinkAeadBox(TinkAeadBox.generateKeysetBytes()))
            val values = mapOf("username" to "alice", "password" to "super-secret-value-12345")

            assertNull(store.get("source-1"))

            store.put("source-1", values)

            assertEquals(values, store.get("source-1"))
            val storedBytes = File(tempDir, "source-1.bin").readBytes()
            assertFalse(String(storedBytes, Charsets.ISO_8859_1).contains("super-secret-value-12345"))

            store.delete("source-1")

            assertNull(store.get("source-1"))
            assertFalse(File(tempDir, "source-1.bin").exists())
        }

    @Test
    fun `file store rejects refs with path traversal`() {
        val store = FileCredentialStore(tempDir, TinkAeadBox(TinkAeadBox.generateKeysetBytes()))

        assertThrows(VaultException::class.java) {
            runBlocking { store.put("../evil", mapOf("k" to "v")) }
        }
        assertThrows(VaultException::class.java) {
            runBlocking { store.get("a/b") }
        }
        assertThrows(VaultException::class.java) {
            runBlocking { store.delete("..") }
        }
    }
}
