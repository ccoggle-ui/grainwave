// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Per-source credential storage. Values are secrets: implementations must never
 * persist them outside encrypted per-ref files and must never log them.
 */
interface CredentialVault {
    suspend fun put(
        ref: String,
        values: Map<String, String>,
    )

    suspend fun get(ref: String): Map<String, String>?

    suspend fun delete(ref: String)
}

private val credentialJson = Json {}
private val credentialValuesSerializer = MapSerializer(String.serializer(), String.serializer())

/**
 * Refs become file names, so only a conservative alphabet is accepted (no separators, no dots).
 * Internal so the source startup reconciler parses vault file names with the same alphabet.
 */
internal val validRef = Regex("[A-Za-z0-9_-]+")

private fun requireValidRef(ref: String) {
    if (!validRef.matches(ref)) {
        throw VaultException("invalid credential ref")
    }
}

private fun writeBytesAtomically(
    target: File,
    bytes: ByteArray,
) {
    val parent = target.absoluteFile.parentFile
    parent?.mkdirs()
    val temp = File(parent, target.name + ".tmp")
    try {
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) {
            target.writeBytes(bytes)
            temp.delete()
        }
    } catch (e: IOException) {
        throw VaultException("failed to write encrypted credential", e)
    }
}

/**
 * File-backed [CredentialVault] over a [TinkAeadBox]: the JVM-testable layer.
 *
 * Each ref is one ciphertext file, `<directory>/<ref>.bin`, with the ref itself bound
 * as AEAD associated data so ciphertexts cannot be swapped between refs. All file IO
 * runs on [Dispatchers.IO]. A tampered or wrong-key file throws [VaultException]
 * instead of returning partial or null values.
 */
internal class FileCredentialStore(
    private val directory: File,
    private val box: TinkAeadBox,
) : CredentialVault {
    override suspend fun put(
        ref: String,
        values: Map<String, String>,
    ) {
        requireValidRef(ref)
        val plaintext =
            try {
                credentialJson.encodeToString(credentialValuesSerializer, values).toByteArray(Charsets.UTF_8)
            } catch (e: Exception) {
                throw VaultException("failed to serialize credential values", e)
            }
        val ciphertext = box.encrypt(plaintext, ref.toByteArray(Charsets.UTF_8))
        withContext(Dispatchers.IO) {
            writeBytesAtomically(fileFor(ref), ciphertext)
        }
    }

    override suspend fun get(ref: String): Map<String, String>? {
        requireValidRef(ref)
        val ciphertext =
            withContext(Dispatchers.IO) {
                val file = fileFor(ref)
                if (!file.exists()) {
                    null
                } else {
                    try {
                        file.readBytes()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        throw VaultException("failed to read encrypted credential", e)
                    }
                }
            } ?: return null
        val plaintext = box.decrypt(ciphertext, ref.toByteArray(Charsets.UTF_8))
        return try {
            credentialJson.decodeFromString(credentialValuesSerializer, String(plaintext, Charsets.UTF_8))
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException("stored credential is corrupt", e)
        }
    }

    override suspend fun delete(ref: String) {
        requireValidRef(ref)
        withContext(Dispatchers.IO) {
            val file = fileFor(ref)
            try {
                if (file.exists() && !file.delete()) {
                    throw VaultException("failed to delete encrypted credential")
                }
            } catch (e: VaultException) {
                throw e
            } catch (e: IOException) {
                throw VaultException("failed to delete encrypted credential", e)
            }
        }
    }

    private fun fileFor(ref: String): File = File(directory, "$ref.bin")
}

/**
 * Production [CredentialVault]: an AES-256-GCM AndroidKeyStore master key (alias
 * `grainwave_credential_master`) wraps a Tink AEAD keyset stored at `filesDir/credentials/.keyset.bin`
 * (that name can never collide with a `<ref>.bin` credential file). Per-ref ciphertexts
 * live in `filesDir/credentials/<ref>.bin` via [FileCredentialStore]. No AndroidKeyStore
 * code runs outside this class; JVM tests use [FileCredentialStore] with a plain
 * [TinkAeadBox] instead.
 */
class KeystoreTinkCredentialVault(context: Context) : CredentialVault {
    private val appContext: Context = context.applicationContext
    private val credentialsDir: File = File(appContext.filesDir, CREDENTIALS_DIR)

    @Volatile private var cachedStore: FileCredentialStore? = null

    override suspend fun put(
        ref: String,
        values: Map<String, String>,
    ) {
        fileStore().put(ref, values)
    }

    override suspend fun get(ref: String): Map<String, String>? = fileStore().get(ref)

    override suspend fun delete(ref: String) {
        fileStore().delete(ref)
    }

    private suspend fun fileStore(): FileCredentialStore {
        cachedStore?.let { return it }
        return withContext(Dispatchers.IO) {
            cachedStore ?: synchronized(LOCK) {
                cachedStore ?: FileCredentialStore(credentialsDir, loadOrCreateBox()).also { cachedStore = it }
            }
        }
    }

    private fun loadOrCreateBox(): TinkAeadBox =
        synchronized(LOCK) {
            try {
                credentialsDir.mkdirs()
                val wrappedKeysetFile = File(credentialsDir, WRAPPED_KEYSET_FILE)
                val masterKey = loadOrGenerateMasterKey()
                if (wrappedKeysetFile.exists()) {
                    val unwrapped = unwrapKeyset(masterKey, wrappedKeysetFile.readBytes())
                    TinkAeadBox(unwrapped)
                } else {
                    val keysetBytes = TinkAeadBox.generateKeysetBytes()
                    writeBytesAtomically(wrappedKeysetFile, wrapKeyset(masterKey, keysetBytes))
                    TinkAeadBox(keysetBytes)
                }
            } catch (e: VaultException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw VaultException("failed to load credential keyset", e)
            }
        }

    private fun loadOrGenerateMasterKey(): SecretKey {
        val keyStore =
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
            }
        val existing = keyStore.getEntry(MASTER_KEY_ALIAS, null)
        if (existing is KeyStore.SecretKeyEntry) {
            return existing.secretKey
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec =
            KeyGenParameterSpec
                .Builder(
                    MASTER_KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        generator.init(spec)
        return generator.generateKey()
    }

    /** Wrapped format: 1-byte IV length, then the IV, then AES-GCM(keyset bytes). */
    private fun wrapKeyset(
        masterKey: SecretKey,
        keysetBytes: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(keysetBytes)
    }

    private fun unwrapKeyset(
        masterKey: SecretKey,
        wrapped: ByteArray,
    ): ByteArray {
        if (wrapped.isEmpty()) {
            throw VaultException("wrapped credential keyset is corrupt")
        }
        val ivLength = wrapped[0].toInt() and 0xFF
        if (ivLength !in 1..64 || wrapped.size <= 1 + ivLength + GCM_TAG_BYTES) {
            throw VaultException("wrapped credential keyset is corrupt")
        }
        val iv = wrapped.copyOfRange(1, 1 + ivLength)
        val ciphertext = wrapped.copyOfRange(1 + ivLength, wrapped.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    companion object {
        private const val MASTER_KEY_ALIAS = "grainwave_credential_master"
        internal const val CREDENTIALS_DIR = "credentials"
        private const val WRAPPED_KEYSET_FILE = ".keyset.bin"
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8

        private val LOCK = Any()
    }
}
