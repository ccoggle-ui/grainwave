// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.security

import com.google.crypto.tink.Aead
import com.google.crypto.tink.BinaryKeysetReader
import com.google.crypto.tink.BinaryKeysetWriter
import com.google.crypto.tink.CleartextKeysetHandle
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import java.io.ByteArrayOutputStream

/** Typed failure for credential-vault crypto: keyset parse, tamper, or wrong key. Never carries plaintext. */
class VaultException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * JVM-testable Tink AEAD core over a serialized cleartext Tink keyset.
 *
 * The box never accepts a raw key: callers pass keyset bytes (todo 19 builds a one-shot
 * keyset from its HKDF-derived key via the `AesGcmKey` proto). Tink prepends its own
 * nonce to every ciphertext; no second nonce is added here.
 */
class TinkAeadBox(keysetBytes: ByteArray) {
    private val aead: Aead =
        try {
            ensureRegistered()
            CleartextKeysetHandle
                .read(BinaryKeysetReader.withBytes(keysetBytes))
                .getPrimitive(Aead::class.java)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException("failed to parse credential keyset", e)
        }

    fun encrypt(
        plaintext: ByteArray,
        associatedData: ByteArray = ByteArray(0),
    ): ByteArray =
        try {
            aead.encrypt(plaintext, associatedData)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException("credential encryption failed", e)
        }

    fun decrypt(
        ciphertext: ByteArray,
        associatedData: ByteArray = ByteArray(0),
    ): ByteArray =
        try {
            aead.decrypt(ciphertext, associatedData)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException("credential decryption failed", e)
        }

    companion object {
        private val registrationLock = Any()

        @Volatile private var registered = false

        /** Registers the AEAD config exactly once per process; safe to call from every box. */
        internal fun ensureRegistered() {
            if (registered) return
            synchronized(registrationLock) {
                if (!registered) {
                    AeadConfig.register()
                    registered = true
                }
            }
        }

        /** Generates a fresh AES256_GCM keyset and returns its serialized cleartext bytes. */
        fun generateKeysetBytes(): ByteArray {
            ensureRegistered()
            return try {
                val handle = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
                val output = ByteArrayOutputStream()
                CleartextKeysetHandle.write(handle, BinaryKeysetWriter.withOutputStream(output))
                output.toByteArray()
            } catch (e: VaultException) {
                throw e
            } catch (e: Exception) {
                throw VaultException("failed to generate credential keyset", e)
            }
        }
    }
}
