// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.backup

import app.grainwave.livetv.transfer.ConfigTransferCrypto
import app.grainwave.livetv.transfer.ConfigTransferCryptoException
import app.grainwave.livetv.transfer.ConfigTransferValidator
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Typed outcome of decoding an encrypted backup blob with [BackupCodec.decode]. */
sealed interface BackupDecodeResult {
    data class Ok(val payload: BackupPayload) : BackupDecodeResult

    /** Empty passphrase or AES-GCM authentication mismatch (wrong passphrase or tampered body). */
    data object WrongPassphrase : BackupDecodeResult

    /** Container format version or inner [BackupPayload.backupVersion] is not supported. */
    data class UnsupportedVersion(val version: Int) : BackupDecodeResult

    /** Malformed header, invalid KDF bounds, truncated blob, bad gzip stream, or invalid JSON. */
    data class Corrupt(val reason: String) : BackupDecodeResult
}

/**
 * File-blob codec for full encrypted backups: `JSON → gzip → AES-256-GCM` keyed by a user-chosen
 * passphrase via PBKDF2-HMAC-SHA256 ([ConfigTransferCrypto.deriveKey]).
 *
 * Binary container layout (big-endian, [HEADER_BYTES] = 37 bytes header authenticated as GCM AAD):
 * - bytes `0..3`:   ASCII magic `"GWBK"`
 * - byte  `4`:      container format version (`1`)
 * - bytes `5..8`:   PBKDF2-HMAC-SHA256 iteration count (32-bit big-endian int)
 * - bytes `9..24`:  16-byte random salt ([ConfigTransferCrypto.SALT_BYTES])
 * - bytes `25..36`: 12-byte random AES-GCM nonce ([ConfigTransferCrypto.IV_BYTES])
 * - bytes `37..`:   AES-256-GCM ciphertext + 16-byte authentication tag of gzipped UTF-8 JSON
 *
 * Pure JVM (`java.util.zip`, `javax.crypto`, `java.security`), safe on minSdk 24+ and JVM tests.
 * Callers run [encode] and [decode] on `Dispatchers.Default`.
 */
object BackupCodec {
    /** Four-byte ASCII container magic: `"GWBK"`. */
    const val MAGIC_STRING: String = "GWBK"

    val MAGIC_BYTES: ByteArray = byteArrayOf(
        'G'.code.toByte(),
        'W'.code.toByte(),
        'B'.code.toByte(),
        'K'.code.toByte(),
    )

    const val FORMAT_VERSION: Byte = 1

    const val SALT_BYTES: Int = ConfigTransferCrypto.SALT_BYTES
    const val NONCE_BYTES: Int = ConfigTransferCrypto.IV_BYTES
    const val GCM_TAG_BYTES: Int = ConfigTransferCrypto.GCM_TAG_BITS / 8

    /** Header offsets and total header length (37 bytes). */
    private const val OFFSET_VERSION: Int = 4
    private const val OFFSET_ITERATIONS: Int = 5
    private const val OFFSET_SALT: Int = 9
    private const val OFFSET_NONCE: Int = OFFSET_SALT + SALT_BYTES
    const val HEADER_BYTES: Int = OFFSET_NONCE + NONCE_BYTES

    /**
     * Default PBKDF2-HMAC-SHA256 iteration count for user-chosen passphrases: strictly higher than
     * Device Setup Transfer's [ConfigTransferCrypto.DEFAULT_KDF_ITERATIONS] (250,000) because
     * human passphrases typically carry less entropy than a random split code.
     */
    const val DEFAULT_KDF_ITERATIONS: Int = 300_000

    /** Bounds accepted when decoding untrusted backup blobs to prevent KDF DoS. */
    const val MIN_DECODE_KDF_ITERATIONS: Int = 1_000
    const val MAX_DECODE_KDF_ITERATIONS: Int = 1_000_000

    /** Hard cap on decompressed UTF-8 JSON size to prevent gzip-bomb OOMs. */
    const val MAX_UNCOMPRESSED_BYTES: Int = BackupValidator.MAX_PLAINTEXT_BYTES

    /**
     * Maximum compressed + encrypted blob size that fits through the transfer relay (32 KiB,
     * matching [ConfigTransferValidator.MAX_PLAINTEXT_BYTES]). Larger backups must use file export.
     */
    const val RELAY_MAX_BLOB_BYTES: Int = ConfigTransferValidator.MAX_PLAINTEXT_BYTES

    private val secureRandom = SecureRandom()

    /**
     * True when [blob] is non-empty and its compressed + encrypted byte length fits within the
     * transfer relay's 32 KiB cap ([RELAY_MAX_BLOB_BYTES]), so phone/TV UIs may offer the relay
     * path in addition to file export.
     */
    fun fitsRelay(blob: ByteArray): Boolean = blob.isNotEmpty() && blob.size <= RELAY_MAX_BLOB_BYTES

    /** Serializes [payload] to JSON, gzips it, and encrypts it into a `GWBK` v1 file blob. */
    fun encode(
        payload: BackupPayload,
        passphrase: String,
        kdfIterations: Int = DEFAULT_KDF_ITERATIONS,
    ): ByteArray {
        val jsonBytes = BackupJson.encodeToString(BackupPayload.serializer(), payload)
            .toByteArray(Charsets.UTF_8)
        return encodeJsonBytes(jsonBytes, passphrase, kdfIterations)
    }

    /** Compresses and encrypts raw UTF-8 JSON bytes into a `GWBK` v1 blob. */
    internal fun encodeJsonBytes(
        jsonBytes: ByteArray,
        passphrase: String,
        kdfIterations: Int = DEFAULT_KDF_ITERATIONS,
    ): ByteArray {
        require(passphrase.isNotEmpty()) { "passphrase must not be empty" }
        require(kdfIterations in MIN_DECODE_KDF_ITERATIONS..MAX_DECODE_KDF_ITERATIONS) {
            "kdfIterations must be in $MIN_DECODE_KDF_ITERATIONS..$MAX_DECODE_KDF_ITERATIONS, was $kdfIterations"
        }
        val compressed = gzip(jsonBytes)
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(secureRandom::nextBytes)
        val header = buildHeader(
            version = FORMAT_VERSION,
            iterations = kdfIterations,
            salt = salt,
            nonce = nonce,
        )
        val derivedKey = ConfigTransferCrypto.deriveKey(
            secret = passphrase,
            salt = salt,
            iterations = kdfIterations,
        )
        val ciphertextWithTag = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(derivedKey, "AES"),
                GCMParameterSpec(ConfigTransferCrypto.GCM_TAG_BITS, nonce),
            )
            cipher.updateAAD(header)
            cipher.doFinal(compressed)
        } finally {
            derivedKey.fill(0)
        }
        val out = ByteArray(header.size + ciphertextWithTag.size)
        header.copyInto(out, destinationOffset = 0)
        ciphertextWithTag.copyInto(out, destinationOffset = header.size)
        return out
    }

    /** Decrypts, gunzips, and parses a `GWBK` backup [blob] using [passphrase]. */
    fun decode(
        blob: ByteArray,
        passphrase: String,
    ): BackupDecodeResult {
        val rawResult = decodeRawJson(blob, passphrase)
        val jsonBytes = when (rawResult) {
            is RawDecodeResult.Ok -> rawResult.jsonBytes
            is RawDecodeResult.WrongPassphrase -> return BackupDecodeResult.WrongPassphrase
            is RawDecodeResult.UnsupportedVersion -> return BackupDecodeResult.UnsupportedVersion(rawResult.version)
            is RawDecodeResult.Corrupt -> return BackupDecodeResult.Corrupt(rawResult.reason)
        }
        val payload = try {
            BackupJson.decodeFromString(BackupPayload.serializer(), jsonBytes.decodeToString())
        } catch (_: Exception) {
            return BackupDecodeResult.Corrupt("backup payload is not valid JSON")
        }
        if (payload.backupVersion != BackupPayload.CURRENT_BACKUP_VERSION) {
            return BackupDecodeResult.UnsupportedVersion(payload.backupVersion)
        }
        return BackupDecodeResult.Ok(payload)
    }

    internal sealed interface RawDecodeResult {
        data class Ok(val jsonBytes: ByteArray) : RawDecodeResult {
            override fun equals(other: Any?): Boolean =
                other is Ok && jsonBytes.contentEquals(other.jsonBytes)

            override fun hashCode(): Int = jsonBytes.contentHashCode()
        }

        data object WrongPassphrase : RawDecodeResult

        data class UnsupportedVersion(val version: Int) : RawDecodeResult

        data class Corrupt(val reason: String) : RawDecodeResult
    }

    /** Decrypts and gunzips a `GWBK` blob down to raw UTF-8 JSON bytes (for validation & tests). */
    internal fun decodeRawJson(
        blob: ByteArray,
        passphrase: String,
    ): RawDecodeResult {
        if (blob.size > MAX_UNCOMPRESSED_BYTES + HEADER_BYTES + GCM_TAG_BYTES + 65_536) {
            return RawDecodeResult.Corrupt("backup blob is too large (${blob.size} bytes)")
        }
        if (blob.size < HEADER_BYTES + GCM_TAG_BYTES) {
            return RawDecodeResult.Corrupt("backup blob is too short (${blob.size} bytes)")
        }
        for (i in MAGIC_BYTES.indices) {
            if (blob[i] != MAGIC_BYTES[i]) {
                return RawDecodeResult.Corrupt("invalid backup magic header")
            }
        }
        val version = blob[OFFSET_VERSION].toInt() and 0xFF
        if (version != FORMAT_VERSION.toInt()) {
            return RawDecodeResult.UnsupportedVersion(version)
        }
        val iterations = readIntBigEndian(blob, OFFSET_ITERATIONS)
        if (iterations !in MIN_DECODE_KDF_ITERATIONS..MAX_DECODE_KDF_ITERATIONS) {
            return RawDecodeResult.Corrupt("KDF iteration count $iterations is out of allowed bounds")
        }
        if (passphrase.isEmpty()) {
            return RawDecodeResult.WrongPassphrase
        }
        val header = blob.copyOfRange(0, HEADER_BYTES)
        val salt = blob.copyOfRange(OFFSET_SALT, OFFSET_SALT + SALT_BYTES)
        val nonce = blob.copyOfRange(OFFSET_NONCE, OFFSET_NONCE + NONCE_BYTES)
        val ciphertextWithTag = blob.copyOfRange(HEADER_BYTES, blob.size)

        val derivedKey = try {
            ConfigTransferCrypto.deriveKey(
                secret = passphrase,
                salt = salt,
                iterations = iterations,
            )
        } catch (_: ConfigTransferCryptoException) {
            return RawDecodeResult.Corrupt("key derivation failed")
        } catch (_: IllegalArgumentException) {
            return RawDecodeResult.Corrupt("invalid key derivation parameters")
        }

        val compressed = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(derivedKey, "AES"),
                GCMParameterSpec(ConfigTransferCrypto.GCM_TAG_BITS, nonce),
            )
            cipher.updateAAD(header)
            cipher.doFinal(ciphertextWithTag)
        } catch (_: GeneralSecurityException) {
            return RawDecodeResult.WrongPassphrase
        } finally {
            derivedKey.fill(0)
        }

        val jsonBytes = gunzipBounded(compressed, MAX_UNCOMPRESSED_BYTES)
            ?: return RawDecodeResult.Corrupt("backup payload is not valid gzip or exceeds size limit")
        return RawDecodeResult.Ok(jsonBytes)
    }

    private fun buildHeader(
        version: Byte,
        iterations: Int,
        salt: ByteArray,
        nonce: ByteArray,
    ): ByteArray {
        val header = ByteArray(HEADER_BYTES)
        MAGIC_BYTES.copyInto(header, destinationOffset = 0)
        header[OFFSET_VERSION] = version
        writeIntBigEndian(header, OFFSET_ITERATIONS, iterations)
        salt.copyInto(header, destinationOffset = OFFSET_SALT)
        nonce.copyInto(header, destinationOffset = OFFSET_NONCE)
        return header
    }

    private fun writeIntBigEndian(
        dest: ByteArray,
        offset: Int,
        value: Int,
    ) {
        dest[offset] = (value ushr 24).toByte()
        dest[offset + 1] = (value ushr 16).toByte()
        dest[offset + 2] = (value ushr 8).toByte()
        dest[offset + 3] = value.toByte()
    }

    private fun readIntBigEndian(
        src: ByteArray,
        offset: Int,
    ): Int =
        ((src[offset].toInt() and 0xFF) shl 24) or
            ((src[offset + 1].toInt() and 0xFF) shl 16) or
            ((src[offset + 2].toInt() and 0xFF) shl 8) or
            (src[offset + 3].toInt() and 0xFF)

    private fun gzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(maxOf(64, input.size / 2))
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }

    private fun gunzipBounded(
        compressed: ByteArray,
        maxBytes: Int,
    ): ByteArray? =
        try {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = gzip.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: IOException) {
            null
        }
}
