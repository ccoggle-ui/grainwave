// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import java.util.concurrent.CancellationException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Authentication failure while decrypting (wrong secret, wrong lookupId AAD or tampered data). */
class ConfigTransferCryptoException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * One split setup code: a public 6-character `lookupId` the server stores the blob under, plus a
 * secret half that never leaves the user's hands (it keys the encryption). Formatted for display
 * as `XXXX-XXXXX-XXXXX` (14 chars, no M3U sources) or `XXXX-XXXX-XXXX-XXXX` (16 chars, with M3U
 * sources — the longer secret buys a wider safety margin for the playlist URLs inside).
 */
data class SplitCode(
    val lookupId: String,
    val secret: String,
    val formattedCode: String,
    val includesM3u: Boolean,
) {
    override fun toString(): String = "SplitCode([REDACTED])"
}

/** The parsed form of a user-entered code; see [SplitCode]. */
typealias ParsedSplitCode = SplitCode

/** An encrypted payload: the PBKDF2 [salt] and `iv (12B) + AES-GCM ciphertext with tag`. */
data class EncryptedBlob(
    val salt: ByteArray,
    val ciphertext: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is EncryptedBlob && salt.contentEquals(other.salt) && ciphertext.contentEquals(other.ciphertext)

    override fun hashCode(): Int = 31 * salt.contentHashCode() + ciphertext.contentHashCode()

    override fun toString(): String =
        "EncryptedBlob(salt=***, ciphertext=***(${ciphertext.size} bytes))"
}

/**
 * Cryptography for Device Setup Transfer: Crockford Base32 split codes, PBKDF2-HMAC-SHA256 key
 * derivation from the code secret, AES-256-GCM authenticated encryption bound to the lookupId
 * as associated data, and Hashcash proof-of-work for the upload endpoint.
 *
 * Everything here is pure JVM (`javax.crypto`, `java.security`) so it runs in unit tests as well
 * as on device; callers run the expensive operations (`deriveKey`, `encrypt`, `decrypt`,
 * `solveHashcash`) on `Dispatchers.Default`.
 */
object ConfigTransferCrypto {
    /** Crockford Base32 alphabet (no `I`, `L`, `O`, `U`); see [normalizeSplitCodeInput]. */
    const val CROCKFORD_ALPHABET: String = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    const val LOOKUP_ID_LENGTH: Int = 6
    const val SECRET_LENGTH_WITHOUT_M3U: Int = 8
    const val SECRET_LENGTH_WITH_M3U: Int = 10
    const val CODE_LENGTH_WITHOUT_M3U: Int = 14
    const val CODE_LENGTH_WITH_M3U: Int = 16

    const val SALT_BYTES: Int = 16
    const val IV_BYTES: Int = 12
    const val KEY_BITS: Int = 256
    const val GCM_TAG_BITS: Int = 128

    /** PBKDF2 iteration count the transfer service is built around. */
    const val DEFAULT_KDF_ITERATIONS: Int = 250_000

    /** Hard cap on server-supplied Hashcash difficulty the client will grind. */
    const val MAX_HASHCASH_DIFFICULTY_BITS: Int = 24

    private const val HASHCASH_CANCELLATION_CHECK_INTERVAL: Int = 256

    /** Associated-data prefix binding a ciphertext to its lookupId: `grainwave-config-v1|<id>`. */
    const val AAD_PREFIX: String = "grainwave-config-v1"

    private val secureRandom = SecureRandom()

    /** Generates a fresh split code; 14 chars without M3U sources, 16 chars with. */
    fun generateSplitCode(includeM3u: Boolean): SplitCode {
        val secretLength = if (includeM3u) SECRET_LENGTH_WITH_M3U else SECRET_LENGTH_WITHOUT_M3U
        val lookupId = randomCrockfordChars(LOOKUP_ID_LENGTH)
        val secret = randomCrockfordChars(secretLength)
        val normalized = lookupId + secret
        return SplitCode(
            lookupId = lookupId,
            secret = secret,
            formattedCode = formatSplitCode(normalized),
            includesM3u = includeM3u,
        )
    }

    /**
     * Parses a user-typed code (any case, hyphens/spaces optional, `I`/`L` read as `1` and `O`
     * as `0`) into its lookupId and secret halves, or null when the input is not a 14- or
     * 16-character Crockford Base32 code.
     */
    fun parseSplitCode(input: String): ParsedSplitCode? {
        val normalized = normalizeSplitCodeInput(input)
        if (normalized.length != CODE_LENGTH_WITHOUT_M3U && normalized.length != CODE_LENGTH_WITH_M3U) {
            return null
        }
        if (normalized.any { it !in CROCKFORD_ALPHABET }) return null
        return SplitCode(
            lookupId = normalized.substring(0, LOOKUP_ID_LENGTH),
            secret = normalized.substring(LOOKUP_ID_LENGTH),
            formattedCode = formatSplitCode(normalized),
            includesM3u = normalized.length == CODE_LENGTH_WITH_M3U,
        )
    }

    /**
     * Normalizes typed code input: strips hyphens and whitespace, uppercases, and maps the
     * commonly confused `I`/`L` to `1` and `O` to `0`. Does not validate length or alphabet.
     */
    fun normalizeSplitCodeInput(input: String): String {
        val out = StringBuilder(input.length)
        for (raw in input) {
            if (raw == '-' || raw.isWhitespace()) continue
            val upper = raw.uppercaseChar()
            out.append(
                when (upper) {
                    'I', 'L' -> '1'
                    'O' -> '0'
                    else -> upper
                },
            )
        }
        return out.toString()
    }

    /** Groups a normalized 14- or 16-char code as `XXXX-XXXXX-XXXXX` / `XXXX-XXXX-XXXX-XXXX`. */
    fun formatSplitCode(normalized: String): String =
        when (normalized.length) {
            CODE_LENGTH_WITHOUT_M3U ->
                "${normalized.substring(0, 4)}-${normalized.substring(4, 9)}-${normalized.substring(9, 14)}"

            CODE_LENGTH_WITH_M3U ->
                "${normalized.substring(0, 4)}-${normalized.substring(4, 8)}-" +
                    "${normalized.substring(8, 12)}-${normalized.substring(12, 16)}"

            else -> throw IllegalArgumentException(
                "split code must be $CODE_LENGTH_WITHOUT_M3U or $CODE_LENGTH_WITH_M3U chars, was ${normalized.length}",
            )
        }

    /** Derives the 256-bit AES key from the code [secret] and per-blob [salt] via PBKDF2. */
    fun deriveKey(
        secret: String,
        salt: ByteArray,
        iterations: Int = DEFAULT_KDF_ITERATIONS,
    ): ByteArray {
        require(secret.isNotEmpty()) { "secret must not be empty" }
        require(salt.isNotEmpty()) { "salt must not be empty" }
        require(iterations > 0) { "iterations must be positive" }
        val spec = PBEKeySpec(secret.toCharArray(), salt, iterations, KEY_BITS)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return factory.generateSecret(spec).encoded
                ?: throw ConfigTransferCryptoException("PBKDF2 produced no key")
        } catch (error: NoSuchAlgorithmException) {
            // `PBKDF2WithHmacSHA256` was added in Android API 26, so it is absent on API 24-25.
            // Fall back to the RFC 2898 implementation below (HmacSHA256 exists since API 1),
            // which derives the exact same key. Split-code secrets are ASCII, for which
            // PBEKeySpec's char-to-byte conversion and UTF-8 encoding agree.
            return pbkdf2HmacSha256Fallback(
                password = secret.toByteArray(Charsets.UTF_8),
                salt = salt,
                iterations = iterations,
                keyLengthBytes = KEY_BITS / 8,
            )
        } catch (error: GeneralSecurityException) {
            throw ConfigTransferCryptoException("key derivation failed", error)
        } finally {
            spec.clearPassword()
        }
    }

    /**
     * Pure-Kotlin RFC 2898 §5.2 PBKDF2 with HMAC-SHA256 as PRF, for platforms without
     * `PBKDF2WithHmacSHA256` (Android API 24-25). Each block is
     * `U1 xor U2 xor ... xor U(iterations)` with `U1 = PRF(password, salt || INT_32_BE(i))`
     * and `Uj = PRF(password, U(j-1))`; blocks are concatenated and truncated to
     * [keyLengthBytes]. Produces byte-for-byte the key `SecretKeyFactory` derives.
     */
    internal fun pbkdf2HmacSha256Fallback(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int,
    ): ByteArray {
        require(password.isNotEmpty()) { "password must not be empty" }
        require(salt.isNotEmpty()) { "salt must not be empty" }
        require(iterations > 0) { "iterations must be positive" }
        require(keyLengthBytes > 0) { "keyLengthBytes must be positive" }
        val mac = try {
            Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(password, "HmacSHA256"))
            }
        } catch (error: GeneralSecurityException) {
            throw ConfigTransferCryptoException("key derivation failed", error)
        }
        val hashLength = mac.macLength
        val blockCount = (keyLengthBytes + hashLength - 1) / hashLength
        val derived = ByteArray(keyLengthBytes)
        var offset = 0
        for (block in 1..blockCount) {
            val blockIndex = byteArrayOf(
                (block ushr 24).toByte(),
                (block ushr 16).toByte(),
                (block ushr 8).toByte(),
                block.toByte(),
            )
            mac.update(salt)
            var u = mac.doFinal(blockIndex)
            val t = u.copyOf()
            repeat(iterations - 1) {
                u = mac.doFinal(u)
                for (index in t.indices) {
                    t[index] = (t[index].toInt() xor u[index].toInt()).toByte()
                }
            }
            val copyLength = minOf(hashLength, keyLengthBytes - offset)
            t.copyInto(derived, destinationOffset = offset, startIndex = 0, endIndex = copyLength)
            offset += copyLength
        }
        return derived
    }

    /**
     * Encrypts [plaintext] under a key derived from [secret]: fresh random salt and IV, AES/GCM
     * with a 128-bit tag, and `grainwave-config-v1|<lookupId>` as associated data so a ciphertext
     * cannot be transplanted under a different lookupId.
     */
    fun encrypt(
        plaintext: ByteArray,
        lookupId: String,
        secret: String,
        iterations: Int = DEFAULT_KDF_ITERATIONS,
    ): EncryptedBlob {
        require(lookupId.isNotEmpty()) { "lookupId must not be empty" }
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val key = SecretKeySpec(deriveKey(secret, salt, iterations), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aadFor(lookupId))
        val ciphertextWithTag = cipher.doFinal(plaintext)
        return EncryptedBlob(salt = salt, ciphertext = iv + ciphertextWithTag)
    }

    /**
     * Decrypts a blob produced by [encrypt]. Throws [ConfigTransferCryptoException] on a tag
     * mismatch — wrong secret, wrong [lookupId] (AAD), or any tampered byte.
     */
    fun decrypt(
        salt: ByteArray,
        ciphertext: ByteArray,
        lookupId: String,
        secret: String,
        iterations: Int,
    ): ByteArray {
        require(lookupId.isNotEmpty()) { "lookupId must not be empty" }
        require(iterations > 0) { "iterations must be positive" }
        val minimum = IV_BYTES + GCM_TAG_BITS / 8
        if (ciphertext.size < minimum) {
            throw ConfigTransferCryptoException("ciphertext too short: ${ciphertext.size} bytes")
        }
        val iv = ciphertext.copyOfRange(0, IV_BYTES)
        val body = ciphertext.copyOfRange(IV_BYTES, ciphertext.size)
        val key = SecretKeySpec(deriveKey(secret, salt, iterations), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aadFor(lookupId))
        return try {
            cipher.doFinal(body)
        } catch (error: GeneralSecurityException) {
            // Never surface *why* beyond authentication failure: the message must not leak
            // key material, and callers map every such failure to one user-facing error.
            throw ConfigTransferCryptoException("decryption failed (authentication)", error)
        }
    }

    /**
     * Finds the decimal nonce whose `SHA-256("$challenge:$nonce")` has at least
     * [difficultyBits] leading zero bits. Blocking and CPU-bound: callers run this on
     * `Dispatchers.Default`. [difficultyBits] is capped at 24 so a hostile relay cannot
     * make the device grind effectively forever; [isCancelled] is polled every 256
     * iterations and aborts with [CancellationException] when it reports cancellation.
     */
    fun solveHashcash(
        challenge: String,
        difficultyBits: Int,
        isCancelled: () -> Boolean = { false },
    ): String {
        require(difficultyBits in 0..MAX_HASHCASH_DIFFICULTY_BITS) {
            "difficultyBits must be in 0..$MAX_HASHCASH_DIFFICULTY_BITS, was $difficultyBits"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var nonce = 0L
        var iterations = 0
        while (true) {
            if (iterations % HASHCASH_CANCELLATION_CHECK_INTERVAL == 0 && isCancelled()) {
                throw CancellationException("hashcash proof-of-work cancelled")
            }
            val candidate = nonce.toString()
            val hash = digest.digest("$challenge:$candidate".toByteArray(Charsets.UTF_8))
            if (leadingZeroBits(hash) >= difficultyBits) return candidate
            nonce++
            iterations++
        }
    }

    /** True when `SHA-256(challenge:nonce)` has at least [difficultyBits] leading zero bits. */
    fun verifyHashcash(
        challenge: String,
        nonce: String,
        difficultyBits: Int,
    ): Boolean {
        require(difficultyBits in 0..256) { "difficultyBits must be in 0..256, was $difficultyBits" }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("$challenge:$nonce".toByteArray(Charsets.UTF_8))
        return leadingZeroBits(hash) >= difficultyBits
    }

    /** Pure-Kotlin RFC 4648 standard Base64 (minSdk 24 + JVM safe, no `java.util.Base64`). */
    fun encodeBase64(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
            out.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
            out.append(if (hasB1) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            out.append(if (hasB2) BASE64_ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }

    /**
     * Strict-ish standard Base64 decode (whitespace tolerated, padding required or inferable).
     * Throws [ConfigTransferCryptoException] on any malformed input rather than guessing.
     */
    fun decodeBase64(text: String): ByteArray {
        val cleaned = text.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return ByteArray(0)
        val padding = when {
            cleaned.endsWith("==") -> 2
            cleaned.endsWith("=") -> 1
            else -> 0
        }
        val body = if (padding > 0) cleaned.dropLast(padding) else cleaned
        if (body.any { it == '=' }) throw ConfigTransferCryptoException("invalid base64 padding")
        val values = IntArray(body.length)
        for ((index, char) in body.withIndex()) {
            if (char.code >= BASE64_DECODE_TABLE.size) {
                throw ConfigTransferCryptoException("invalid base64 character")
            }
            val value = BASE64_DECODE_TABLE[char.code]
            if (value < 0) throw ConfigTransferCryptoException("invalid base64 character")
            values[index] = value
        }
        val remainder = values.size % 4
        if (remainder == 1) throw ConfigTransferCryptoException("invalid base64 length")
        val expectedPadding = when (remainder) {
            0 -> 0
            2 -> 2
            3 -> 1
            else -> 0
        }
        if (padding != 0 && padding != expectedPadding) {
            throw ConfigTransferCryptoException("invalid base64 padding")
        }
        val out = ByteArray((values.size * 6) / 8)
        decodeValues(values, out)
        return out
    }

    private fun decodeValues(values: IntArray, out: ByteArray) {
        var buffer = 0
        var bits = 0
        var outIndex = 0
        for (value in values) {
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outIndex++] = (buffer ushr bits).toByte()
            }
        }
    }

    private fun aadFor(lookupId: String): ByteArray = "$AAD_PREFIX|$lookupId".toByteArray(Charsets.UTF_8)

    private fun randomCrockfordChars(count: Int): String {
        val chars = CharArray(count)
        repeat(count) { index ->
            chars[index] = CROCKFORD_ALPHABET[secureRandom.nextInt(CROCKFORD_ALPHABET.length)]
        }
        return String(chars)
    }

    private fun leadingZeroBits(hash: ByteArray): Int {
        var count = 0
        for (byte in hash) {
            val value = byte.toInt() and 0xFF
            if (value == 0) {
                count += 8
            } else {
                return count + (value.countLeadingZeroBits() - 24)
            }
        }
        return count
    }

    private const val BASE64_ALPHABET: String =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private val BASE64_DECODE_TABLE: IntArray = IntArray(128) { -1 }.apply {
        BASE64_ALPHABET.forEachIndexed { index, char -> this[char.code] = index }
    }
}
