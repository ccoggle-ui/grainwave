// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.pairing

import app.grainwave.livetv.security.TinkAeadBox
import app.grainwave.livetv.security.VaultException
import com.google.crypto.tink.proto.AesGcmKey
import com.google.crypto.tink.proto.KeyData
import com.google.crypto.tink.proto.KeyStatusType
import com.google.crypto.tink.proto.Keyset
import com.google.crypto.tink.proto.OutputPrefixType
import com.google.crypto.tink.shaded.protobuf.ByteString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Arrays
import java.util.Locale
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Ephemeral LAN pairing protocol (crypto core, socket-agnostic).
 *
 * ### Why commitment binding instead of a PIN
 * Fetching the TV's ephemeral public key over the LAN alone is MITM-swappable (an attacker
 * on the LAN could substitute their own keypair and decrypt the pushed source). To prevent
 * key substitution without relying on a relay server or a short PIN, the TV displays a
 * 10-character RFC 4648 base32 code derived from the first 50 bits of
 * `SHA-256(tvEphemeralPubUncompressed65B || nonce16)`. The phone fetches `tvPub` and `nonce`
 * via `0x10` KEY-REQUEST, recomputes the 50-bit commitment, and requires a constant-time
 * match against the code typed by the user BEFORE constructing or encrypting any payload.
 * A swapped key cannot match the displayed code (50-bit preimage resistance). A bare
 * 6-digit PIN would be offline-brute-forceable against the AEAD and is explicitly rejected.
 *
 * ### AEAD choice
 * Uses [TinkAeadBox] over a one-shot serialized Tink 1.8.0 `Keyset` proto wrapping the
 * 32-byte HKDF-SHA256 derived key as `type.googleapis.com/google.crypto.tink.AesGcmKey`
 * with `OutputPrefixType.RAW` (12-byte random IV prepended by Tink + ciphertext + 16-byte
 * GCM tag). The `0x20` PUSH frame header (`[0x20][0x01][65][phonePub:65B]`) is bound as
 * AEAD associated data so header/version/key tampering fails authentication as `BAD_AUTH`.
 */
object PairingProtocol {
    private const val CURVE_NAME = "secp256r1"
    private const val AES_GCM_KEY_TYPE_URL = "type.googleapis.com/google.crypto.tink.AesGcmKey"
    private const val DERIVED_KEY_BYTES = 32
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private val hkdfInfoPrefixBytes: ByteArray =
        PairingWireConstants.HKDF_INFO_PREFIX.toByteArray(Charsets.UTF_8)

    private val p256Params: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec(CURVE_NAME))
        }.getParameterSpec(ECParameterSpec::class.java)
    }

    internal val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    /**
     * Computes the 50-bit commitment `SHA-256(tvPub65 || nonce16)[0..49 bits]`,
     * returned as 7 bytes with the trailing 6 bits of byte 6 cleared to zero.
     */
    fun computeCommitment50Bits(tvPub: ByteArray, nonce: ByteArray): ByteArray {
        validateUncompressedP256KeyBytes(tvPub)
        if (nonce.size != PairingWireConstants.NONCE_BYTES) {
            throw PairingException(PairingException.INVALID_FRAME, "invalid nonce length")
        }
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(tvPub)
            update(nonce)
        }.digest()
        val commitment = digest.copyOf(PairingWireConstants.COMMITMENT_BYTES)
        commitment[6] = (commitment[6].toInt() and 0xC0).toByte()
        return commitment
    }

    /**
     * Computes the 10-character uppercase RFC 4648 base32 pairing code (no padding)
     * from the first 50 bits of `SHA-256(tvPub65 || nonce16)`.
     */
    fun computeCode(tvPub: ByteArray, nonce: ByteArray): String =
        encodeCommitmentBase32(computeCommitment50Bits(tvPub, nonce))

    /**
     * Constant-time comparison of a candidate pairing code against the expected 10-char code.
     *
     * Trims surrounding whitespace and uppercases with [Locale.ROOT] before comparing.
     */
    fun constantTimeCodeEquals(expectedCode: String, candidateCode: String): Boolean {
        val expected = expectedCode.trim().uppercase(Locale.ROOT)
        val candidate = candidateCode.trim().uppercase(Locale.ROOT)
        val expectedBytes = expected.toByteArray(Charsets.UTF_8)
        val candidateBytes = candidate.toByteArray(Charsets.UTF_8)
        if (expectedBytes.size != PairingWireConstants.CODE_LENGTH) return false
        return constantTimeEquals(expectedBytes, candidateBytes)
    }

    /** Builds the exact HKDF-SHA256 info byte string: `"grainwave-pairing-v1" || commitment50bits`. */
    fun hkdfInfo(commitment50Bits: ByteArray): ByteArray {
        if (commitment50Bits.size != PairingWireConstants.COMMITMENT_BYTES) {
            throw PairingException(PairingException.CRYPTO_FAILURE, "invalid commitment length")
        }
        val info = ByteArray(hkdfInfoPrefixBytes.size + commitment50Bits.size)
        System.arraycopy(hkdfInfoPrefixBytes, 0, info, 0, hkdfInfoPrefixBytes.size)
        System.arraycopy(commitment50Bits, 0, info, hkdfInfoPrefixBytes.size, commitment50Bits.size)
        return info
    }

    /** RFC 5869 HKDF-SHA256 (Extract + Expand) over `Mac("HmacSHA256")`. */
    internal fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int = DERIVED_KEY_BYTES,
    ): ByteArray {
        val hashLen = 32
        require(length in 1..(255 * hashLen)) { "invalid HKDF output length" }

        val effectiveSalt = if (salt.isEmpty()) ByteArray(hashLen) else salt
        val prk = hmacSha256(key = effectiveSalt, data = ikm)
        val okm = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        try {
            while (offset < length) {
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(prk, "HmacSHA256"))
                mac.update(t)
                mac.update(info)
                mac.update(counter.toByte())
                t = mac.doFinal()
                val toCopy = minOf(t.size, length - offset)
                System.arraycopy(t, 0, okm, offset, toCopy)
                offset += toCopy
                counter++
            }
            return okm
        } finally {
            Arrays.fill(prk, 0.toByte())
            Arrays.fill(t, 0.toByte())
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /**
     * Wraps a raw 32-byte AES-256 key in a one-shot Tink 1.8.0 `Keyset` proto
     * (`OutputPrefixType.RAW`) for [TinkAeadBox].
     */
    internal fun buildOneShotTinkKeyset(rawKey32: ByteArray): ByteArray {
        if (rawKey32.size != DERIVED_KEY_BYTES) {
            throw PairingException(PairingException.CRYPTO_FAILURE, "derived key must be 32 bytes")
        }
        val aesGcmKey = AesGcmKey.newBuilder()
            .setVersion(0)
            .setKeyValue(ByteString.copyFrom(rawKey32))
            .build()
        val keyData = KeyData.newBuilder()
            .setTypeUrl(AES_GCM_KEY_TYPE_URL)
            .setValue(aesGcmKey.toByteString())
            .setKeyMaterialType(KeyData.KeyMaterialType.SYMMETRIC)
            .build()
        val key = Keyset.Key.newBuilder()
            .setKeyData(keyData)
            .setStatus(KeyStatusType.ENABLED)
            .setKeyId(1)
            .setOutputPrefixType(OutputPrefixType.RAW)
            .build()
        val keyset = Keyset.newBuilder()
            .setPrimaryKeyId(1)
            .addKey(key)
            .build()
        return keyset.toByteArray()
    }

    internal fun deriveAeadBox(
        localPrivateKey: PrivateKey,
        peerPublicKey: ECPublicKey,
        tvPub: ByteArray,
        nonce: ByteArray,
    ): TinkAeadBox {
        val sharedSecret = ecdhSharedSecret(localPrivateKey, peerPublicKey)
        val commitment = computeCommitment50Bits(tvPub, nonce)
        val info = hkdfInfo(commitment)
        val aesKey = hkdfSha256(ikm = sharedSecret, salt = nonce, info = info, length = DERIVED_KEY_BYTES)
        val keysetBytes = buildOneShotTinkKeyset(aesKey)
        return try {
            TinkAeadBox(keysetBytes)
        } catch (e: VaultException) {
            throw PairingException(PairingException.CRYPTO_FAILURE, "failed to initialize pairing AEAD", e)
        } finally {
            Arrays.fill(sharedSecret, 0.toByte())
            Arrays.fill(aesKey, 0.toByte())
            Arrays.fill(keysetBytes, 0.toByte())
        }
    }

    internal fun generateEphemeralP256KeyPair(random: SecureRandom): KeyPair {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec(CURVE_NAME), random)
        return generator.generateKeyPair()
    }

    internal fun encodeUncompressedP256PublicKey(publicKey: ECPublicKey): ByteArray {
        val point = publicKey.w
        val x = bigIntToFixedUnsigned32(point.affineX)
        val y = bigIntToFixedUnsigned32(point.affineY)
        val encoded = ByteArray(PairingWireConstants.UNCOMPRESSED_P256_PUBLIC_KEY_BYTES)
        encoded[0] = PairingWireConstants.UNCOMPRESSED_POINT_PREFIX
        System.arraycopy(x, 0, encoded, 1, 32)
        System.arraycopy(y, 0, encoded, 33, 32)
        return encoded
    }

    internal fun decodeUncompressedP256PublicKey(bytes: ByteArray): ECPublicKey {
        validateUncompressedP256KeyBytes(bytes)
        val x = BigInteger(1, bytes.copyOfRange(1, 33))
        val y = BigInteger(1, bytes.copyOfRange(33, 65))
        validatePointOnP256(x, y)
        return try {
            val spec = ECPublicKeySpec(ECPoint(x, y), p256Params)
            KeyFactory.getInstance("EC").generatePublic(spec) as ECPublicKey
        } catch (e: Exception) {
            throw PairingException(PairingException.INVALID_KEY, "invalid EC public key", e)
        }
    }

    private fun validateUncompressedP256KeyBytes(bytes: ByteArray) {
        if (bytes.size != PairingWireConstants.UNCOMPRESSED_P256_PUBLIC_KEY_BYTES ||
            bytes[0] != PairingWireConstants.UNCOMPRESSED_POINT_PREFIX
        ) {
            throw PairingException(PairingException.INVALID_KEY, "expected 65-byte uncompressed P-256 public key")
        }
    }

    private fun validatePointOnP256(x: BigInteger, y: BigInteger) {
        val field = p256Params.curve.field as ECFieldFp
        val p = field.p
        if (x.signum() < 0 || x >= p || y.signum() < 0 || y >= p) {
            throw PairingException(PairingException.INVALID_KEY, "EC public key coordinates out of range")
        }
        val a = p256Params.curve.a
        val b = p256Params.curve.b
        val lhs = y.modPow(BigInteger.valueOf(2), p)
        val rhs = x.modPow(BigInteger.valueOf(3), p)
            .add(a.multiply(x))
            .add(b)
            .mod(p)
        if (lhs != rhs) {
            throw PairingException(PairingException.INVALID_KEY, "EC public key point is not on P-256")
        }
    }

    internal fun ecdhSharedSecret(privateKey: PrivateKey, peerPublicKey: ECPublicKey): ByteArray =
        try {
            val agreement = KeyAgreement.getInstance("ECDH")
            agreement.init(privateKey)
            agreement.doPhase(peerPublicKey, true)
            agreement.generateSecret()
        } catch (e: Exception) {
            throw PairingException(PairingException.CRYPTO_FAILURE, "ECDH key agreement failed", e)
        }

    internal fun buildPushHeader(phonePub: ByteArray): ByteArray {
        validateUncompressedP256KeyBytes(phonePub)
        val header = ByteArray(PairingWireConstants.PUSH_HEADER_BYTES)
        header[0] = PairingWireConstants.CMD_PUSH
        header[1] = PairingWireConstants.PROTOCOL_VERSION
        header[2] = PairingWireConstants.UNCOMPRESSED_P256_PUBLIC_KEY_BYTES.toByte()
        System.arraycopy(phonePub, 0, header, 3, phonePub.size)
        return header
    }

    private fun bigIntToFixedUnsigned32(value: BigInteger): ByteArray {
        require(value.signum() >= 0) { "EC coordinate must be non-negative" }
        val raw = value.toByteArray()
        val start = if (raw.size == 33 && raw[0] == 0.toByte()) 1 else 0
        val len = raw.size - start
        require(len <= 32) { "EC coordinate exceeds 32 bytes" }
        val out = ByteArray(32)
        System.arraycopy(raw, start, out, 32 - len, len)
        return out
    }

    private fun encodeCommitmentBase32(commitment: ByteArray): String {
        val chars = CharArray(PairingWireConstants.CODE_LENGTH)
        for (i in 0 until PairingWireConstants.CODE_LENGTH) {
            val bitIndex = i * 5
            val byteIndex = bitIndex / 8
            val bitOffset = bitIndex % 8
            val high = commitment[byteIndex].toInt() and 0xFF
            val value = if (bitOffset <= 3) {
                (high ushr (3 - bitOffset)) and 0x1F
            } else {
                val low = commitment[byteIndex + 1].toInt() and 0xFF
                val shiftLeft = bitOffset - 3
                val shiftRight = 8 - shiftLeft
                (((high shl shiftLeft) or (low ushr shiftRight)) and 0x1F)
            }
            chars[i] = BASE32_ALPHABET[value]
        }
        return String(chars)
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    /** Pure-Kotlin RFC 4648 standard Base64 encoder (minSdk 24 + JVM safe, no android.*). */
    internal fun encodeBase64(bytes: ByteArray): String {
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
}

/**
 * Length-prefixed wire framing: `[length:4B big-endian][payload]`, max payload 64 KiB.
 *
 * Enforces the 64 KiB cap before allocating or reading the payload so oversized frames
 * are rejected before reaching any cryptographic operation.
 */
object PairingFraming {
    fun encodeFrame(payload: ByteArray): ByteArray {
        validatePayloadLength(payload.size)
        val out = ByteArrayOutputStream(4 + payload.size)
        writeFrame(out, payload)
        return out.toByteArray()
    }

    fun writeFrame(output: OutputStream, payload: ByteArray) {
        validatePayloadLength(payload.size)
        val len = payload.size
        output.write(
            byteArrayOf(
                ((len ushr 24) and 0xFF).toByte(),
                ((len ushr 16) and 0xFF).toByte(),
                ((len ushr 8) and 0xFF).toByte(),
                (len and 0xFF).toByte(),
            ),
        )
        output.write(payload)
        output.flush()
    }

    fun readFrame(input: InputStream): ByteArray {
        val lenBytes = readExact(input, 4)
        val length =
            ((lenBytes[0].toInt() and 0xFF) shl 24) or
                ((lenBytes[1].toInt() and 0xFF) shl 16) or
                ((lenBytes[2].toInt() and 0xFF) shl 8) or
                (lenBytes[3].toInt() and 0xFF)
        if (length <= 0) {
            throw PairingException(PairingException.INVALID_FRAME, "frame length must be positive")
        }
        if (length > PairingWireConstants.MAX_FRAME_PAYLOAD_BYTES) {
            throw PairingException(PairingException.FRAME_TOO_LARGE, "frame exceeds 64KB cap")
        }
        return readExact(input, length)
    }

    fun decodeFrame(frameBytes: ByteArray): ByteArray =
        readFrame(ByteArrayInputStream(frameBytes))

    private fun validatePayloadLength(length: Int) {
        if (length <= 0) {
            throw PairingException(PairingException.INVALID_FRAME, "frame payload must be non-empty")
        }
        if (length > PairingWireConstants.MAX_FRAME_PAYLOAD_BYTES) {
            throw PairingException(PairingException.FRAME_TOO_LARGE, "frame exceeds 64KB cap")
        }
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) {
                throw PairingException(PairingException.INVALID_FRAME, "unexpected EOF while reading frame")
            }
            offset += read
        }
        return buffer
    }
}

/**
 * Tracks consumed pairing nonces to enforce single-use replay protection.
 *
 * Callers can back this with an in-memory set plus persistence of the last consumed nonce
 * across process restarts.
 */
interface PairingNonceStore {
    fun isConsumed(nonce: ByteArray): Boolean
    fun markConsumed(nonce: ByteArray)
}

/** Default thread-safe [PairingNonceStore] with optional last-nonce persistence hook. */
class InMemoryPairingNonceStore(
    initialLastNonce: ByteArray? = null,
    private val onPersistLastNonce: ((ByteArray) -> Unit)? = null,
) : PairingNonceStore {
    private val consumedKeys = mutableSetOf<String>()

    init {
        if (initialLastNonce != null && initialLastNonce.size == PairingWireConstants.NONCE_BYTES) {
            consumedKeys.add(PairingProtocol.encodeBase64(initialLastNonce))
        }
    }

    @Synchronized
    override fun isConsumed(nonce: ByteArray): Boolean =
        consumedKeys.contains(PairingProtocol.encodeBase64(nonce))

    @Synchronized
    override fun markConsumed(nonce: ByteArray) {
        consumedKeys.add(PairingProtocol.encodeBase64(nonce))
        onPersistLastNonce?.invoke(nonce.copyOf())
    }
}

/**
 * TV-side ephemeral pairing session.
 *
 * Generates a fresh EC P-256 keypair, 128-bit random nonce, 2-minute TTL, and 10-character
 * base32 commitment code. Enforces single-use nonce replay rejection, TTL expiry, and a
 * shared 5-attempt lockout (destroying the session's ephemeral private key on lockout).
 */
class TvPairingSession(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val nonceStore: PairingNonceStore = InMemoryPairingNonceStore(),
    random: SecureRandom = SecureRandom(),
) {
    private var privateKey: PrivateKey?
    private val tvPubInternal: ByteArray
    private val nonceInternal: ByteArray

    val createdAtMs: Long = clockMs()
    val expiresAtMs: Long = createdAtMs + PairingWireConstants.SESSION_TTL_MS
    val code: String

    private var failedAttempts: Int = 0
    private var locked: Boolean = false

    init {
        val keyPair = PairingProtocol.generateEphemeralP256KeyPair(random)
        privateKey = keyPair.private
        tvPubInternal = PairingProtocol.encodeUncompressedP256PublicKey(keyPair.public as ECPublicKey)
        nonceInternal = ByteArray(PairingWireConstants.NONCE_BYTES).also { random.nextBytes(it) }
        code = PairingProtocol.computeCode(tvPubInternal, nonceInternal)
    }

    val tvPub: ByteArray
        get() = tvPubInternal.copyOf()

    val nonce: ByteArray
        get() = nonceInternal.copyOf()

    val isLocked: Boolean
        @Synchronized get() = locked

    val attemptsRemaining: Int
        @Synchronized get() = (PairingWireConstants.MAX_FAILED_ATTEMPTS - failedAttempts).coerceAtLeast(0)

    fun isExpired(): Boolean = clockMs() > expiresAtMs

    /** Builds the public QR payload object (contains no PIN, code, or secret). */
    fun qrPayload(ip: String, port: Int): PairingQrPayload =
        PairingQrPayload(
            v = PairingWireConstants.QR_SCHEMA_VERSION,
            ip = ip,
            port = port,
            tvPubB64 = PairingProtocol.encodeBase64(tvPubInternal),
            nonceB64 = PairingProtocol.encodeBase64(nonceInternal),
            expiresAtMs = expiresAtMs,
        )

    /** Serializes the public QR payload to JSON (contains no PIN, code, or secret). */
    fun qrPayloadJson(ip: String, port: Int): String =
        PairingProtocol.json.encodeToString(PairingQrPayload.serializer(), qrPayload(ip, port))

    /**
     * Builds the `0x10` KEY-REQUEST reply payload:
     * `[0x10][tvPub:65B][nonce:16B][expiresAtMs:8B BE]`.
     */
    @Synchronized
    fun buildKeyResponsePayload(): ByteArray {
        if (locked) {
            throw PairingException(PairingException.LOCKED, "pairing session is locked")
        }
        val out = ByteArray(PairingWireConstants.KEY_RESPONSE_BYTES)
        out[0] = PairingWireConstants.CMD_KEY_REQUEST
        System.arraycopy(tvPubInternal, 0, out, 1, tvPubInternal.size)
        System.arraycopy(nonceInternal, 0, out, 1 + tvPubInternal.size, nonceInternal.size)
        writeLongBe(out, 1 + tvPubInternal.size + nonceInternal.size, expiresAtMs)
        return out
    }

    /**
     * Handles a framed command payload (`0x10` KEY-REQUEST or `0x20` PUSH) and returns
     * the wire response payload plus any decrypted [PairingPayload].
     */
    @Synchronized
    fun handleFramePayload(framePayload: ByteArray): TvFrameResult {
        if (framePayload.isEmpty()) {
            throw PairingException(PairingException.INVALID_FRAME, "empty pairing frame")
        }
        return when (framePayload[0]) {
            PairingWireConstants.CMD_KEY_REQUEST -> {
                if (locked) {
                    TvFrameResult(
                        responsePayload = byteArrayOf(PairingStatus.LOCKED.wireByte),
                        status = PairingStatus.LOCKED,
                    )
                } else if (framePayload.size != 1) {
                    throw PairingException(PairingException.INVALID_FRAME, "KEY-REQUEST must have no body")
                } else {
                    TvFrameResult(responsePayload = buildKeyResponsePayload())
                }
            }

            PairingWireConstants.CMD_PUSH -> {
                val result = handlePushPayload(framePayload)
                TvFrameResult(
                    responsePayload = byteArrayOf(result.status.wireByte),
                    acceptedPayload = (result as? PushHandlingResult.Accepted)?.payload,
                    status = result.status,
                )
            }

            else -> throw PairingException(PairingException.INVALID_FRAME, "unknown pairing command")
        }
    }

    /**
     * Decrypts and validates a `0x20` PUSH frame payload.
     *
     * Status precedence: `LOCKED` -> `REPLAY` -> `EXPIRED` -> authenticate/decrypt (`OK` / `BAD_AUTH` / `LOCKED`).
     */
    @Synchronized
    fun handlePushPayload(pushPayload: ByteArray): PushHandlingResult {
        if (locked) {
            return PushHandlingResult.Rejected(PairingStatus.LOCKED)
        }
        if (nonceStore.isConsumed(nonceInternal)) {
            return PushHandlingResult.Rejected(PairingStatus.REPLAY)
        }
        if (isExpired()) {
            return PushHandlingResult.Rejected(PairingStatus.EXPIRED)
        }

        val currentPrivateKey = privateKey
            ?: return PushHandlingResult.Rejected(PairingStatus.LOCKED)

        val decrypted = try {
            if (pushPayload.size <= PairingWireConstants.PUSH_HEADER_BYTES ||
                pushPayload[0] != PairingWireConstants.CMD_PUSH ||
                pushPayload[1] != PairingWireConstants.PROTOCOL_VERSION ||
                (pushPayload[2].toInt() and 0xFF) != PairingWireConstants.UNCOMPRESSED_P256_PUBLIC_KEY_BYTES
            ) {
                return recordFailure()
            }

            val header = pushPayload.copyOfRange(0, PairingWireConstants.PUSH_HEADER_BYTES)
            val phonePubBytes = pushPayload.copyOfRange(3, PairingWireConstants.PUSH_HEADER_BYTES)
            val ciphertext = pushPayload.copyOfRange(PairingWireConstants.PUSH_HEADER_BYTES, pushPayload.size)

            val phonePubKey = PairingProtocol.decodeUncompressedP256PublicKey(phonePubBytes)
            val box = PairingProtocol.deriveAeadBox(
                localPrivateKey = currentPrivateKey,
                peerPublicKey = phonePubKey,
                tvPub = tvPubInternal,
                nonce = nonceInternal,
            )
            val plaintextBytes = box.decrypt(ciphertext, associatedData = header)
            try {
                PairingProtocol.json.decodeFromString(
                    PairingPayload.serializer(),
                    plaintextBytes.toString(Charsets.UTF_8),
                )
            } finally {
                Arrays.fill(plaintextBytes, 0.toByte())
            }
        } catch (_: Exception) {
            return recordFailure()
        }

        nonceStore.markConsumed(nonceInternal)
        return PushHandlingResult.Accepted(decrypted)
    }

    /**
     * Verifies a manually submitted 10-character code (for the web-form fallback in todo 20)
     * in constant time against this session's commitment code, sharing the 5-attempt lockout
     * and TTL/replay checks.
     */
    @Synchronized
    fun verifyManualCodeAttempt(candidateCode: String, consumeNonce: Boolean = true): PairingStatus {
        if (locked) return PairingStatus.LOCKED
        if (nonceStore.isConsumed(nonceInternal)) return PairingStatus.REPLAY
        if (isExpired()) return PairingStatus.EXPIRED

        if (!PairingProtocol.constantTimeCodeEquals(code, candidateCode)) {
            return recordFailure().status
        }
        if (consumeNonce) {
            nonceStore.markConsumed(nonceInternal)
        }
        return PairingStatus.OK
    }

    /** Destroys the session's ephemeral private key and marks the session locked. */
    @Synchronized
    fun destroy() {
        privateKey = null
        locked = true
    }

    private fun recordFailure(): PushHandlingResult.Rejected {
        failedAttempts++
        return if (failedAttempts >= PairingWireConstants.MAX_FAILED_ATTEMPTS) {
            destroy()
            PushHandlingResult.Rejected(PairingStatus.LOCKED)
        } else {
            PushHandlingResult.Rejected(PairingStatus.BAD_AUTH)
        }
    }

    override fun toString(): String =
        "TvPairingSession(expiresAtMs=$expiresAtMs, isLocked=$isLocked, attemptsRemaining=$attemptsRemaining)"
}

/**
 * Phone-side ephemeral pairing client (socket-agnostic).
 *
 * Manual entry flow:
 * 1. Send [buildKeyRequestPayload] framed via [PairingFraming].
 * 2. Parse the TV's reply with [parseKeyResponsePayload].
 * 3. Call [buildPushPayload] — which verifies the 50-bit commitment against the user-typed
 *    code in constant time and throws [PairingException] with [PairingException.CODE_MISMATCH]
 *    BEFORE invoking the payload provider or encrypting anything.
 * 4. Parse the TV's single-byte reply with [parseStatusPayload].
 */
object PhonePairingClient {
    fun buildKeyRequestPayload(): ByteArray =
        byteArrayOf(PairingWireConstants.CMD_KEY_REQUEST)

    fun parseKeyResponsePayload(payload: ByteArray): PairingKeyResponse {
        if (payload.size == 1) {
            val status = PairingStatus.fromWireByte(payload[0])
            if (status == PairingStatus.LOCKED) {
                throw PairingException(PairingException.LOCKED, "TV pairing session is locked")
            }
            if (status == PairingStatus.EXPIRED) {
                throw PairingException(PairingException.EXPIRED, "TV pairing session is expired")
            }
        }
        if (payload.size != PairingWireConstants.KEY_RESPONSE_BYTES ||
            payload[0] != PairingWireConstants.CMD_KEY_REQUEST
        ) {
            throw PairingException(PairingException.INVALID_FRAME, "malformed KEY-REQUEST response")
        }
        val tvPub = payload.copyOfRange(1, 1 + PairingWireConstants.UNCOMPRESSED_P256_PUBLIC_KEY_BYTES)
        val nonceStart = 1 + PairingWireConstants.UNCOMPRESSED_P256_PUBLIC_KEY_BYTES
        val nonce = payload.copyOfRange(nonceStart, nonceStart + PairingWireConstants.NONCE_BYTES)
        val expiresAtMs = readLongBe(payload, nonceStart + PairingWireConstants.NONCE_BYTES)
        // Validate the public key point eagerly.
        PairingProtocol.decodeUncompressedP256PublicKey(tvPub)
        return PairingKeyResponse(tvPub = tvPub, nonce = nonce, expiresAtMs = expiresAtMs)
    }

    /**
     * Verifies the 50-bit commitment of [keyResponse] against [typedCode] in constant time.
     *
     * Throws [PairingException] with [PairingException.CODE_MISMATCH] on mismatch.
     */
    fun verifyCommitment(keyResponse: PairingKeyResponse, typedCode: String) {
        val expectedCode = PairingProtocol.computeCode(keyResponse.tvPub, keyResponse.nonce)
        if (!PairingProtocol.constantTimeCodeEquals(expectedCode, typedCode)) {
            throw PairingException(
                PairingException.CODE_MISMATCH,
                "pairing code does not match TV key commitment",
            )
        }
    }

    /**
     * Verifies the commitment against [typedCode] BEFORE invoking [payloadProvider], then
     * derives the ephemeral ECDH+HKDF key, encrypts the payload with Tink AEAD, and builds
     * the `0x20` PUSH frame payload.
     */
    fun buildPushPayload(
        keyResponse: PairingKeyResponse,
        typedCode: String,
        payloadProvider: () -> PairingPayload,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        verifyCommitment(keyResponse, typedCode)
        val payload = payloadProvider()
        return encryptPushPayload(
            tvPub = keyResponse.tvPub,
            nonce = keyResponse.nonce,
            payload = payload,
            random = random,
        )
    }

    fun buildPushPayload(
        keyResponse: PairingKeyResponse,
        typedCode: String,
        payload: PairingPayload,
        random: SecureRandom = SecureRandom(),
    ): ByteArray =
        buildPushPayload(
            keyResponse = keyResponse,
            typedCode = typedCode,
            payloadProvider = { payload },
            random = random,
        )

    /**
     * Low-level helper used internally (and by tests simulating a wrong key / bypassed check)
     * to encrypt a [PairingPayload] against arbitrary `(tvPub, nonce)` values.
     */
    internal fun encryptPushPayload(
        tvPub: ByteArray,
        nonce: ByteArray,
        payload: PairingPayload,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        val tvPubKey = PairingProtocol.decodeUncompressedP256PublicKey(tvPub)
        val phoneKeyPair = PairingProtocol.generateEphemeralP256KeyPair(random)
        val phonePubBytes = PairingProtocol.encodeUncompressedP256PublicKey(phoneKeyPair.public as ECPublicKey)
        val header = PairingProtocol.buildPushHeader(phonePubBytes)
        val box = PairingProtocol.deriveAeadBox(
            localPrivateKey = phoneKeyPair.private,
            peerPublicKey = tvPubKey,
            tvPub = tvPub,
            nonce = nonce,
        )
        val plaintext = PairingProtocol.json
            .encodeToString(PairingPayload.serializer(), payload)
            .toByteArray(Charsets.UTF_8)
        val ciphertext = try {
            box.encrypt(plaintext, associatedData = header)
        } catch (e: VaultException) {
            throw PairingException(PairingException.CRYPTO_FAILURE, "failed to encrypt pairing payload", e)
        } finally {
            Arrays.fill(plaintext, 0.toByte())
        }
        val totalLen = header.size + ciphertext.size
        if (totalLen > PairingWireConstants.MAX_FRAME_PAYLOAD_BYTES) {
            throw PairingException(PairingException.FRAME_TOO_LARGE, "encrypted push payload exceeds 64KB cap")
        }
        val pushPayload = ByteArray(totalLen)
        System.arraycopy(header, 0, pushPayload, 0, header.size)
        System.arraycopy(ciphertext, 0, pushPayload, header.size, ciphertext.size)
        return pushPayload
    }

    fun parseStatusPayload(payload: ByteArray): PairingStatus {
        if (payload.size != 1) {
            throw PairingException(PairingException.INVALID_FRAME, "expected single-byte status frame")
        }
        return PairingStatus.fromWireByte(payload[0])
            ?: throw PairingException(PairingException.INVALID_FRAME, "unknown pairing status byte")
    }
}

private fun writeLongBe(target: ByteArray, offset: Int, value: Long) {
    target[offset] = ((value ushr 56) and 0xFF).toByte()
    target[offset + 1] = ((value ushr 48) and 0xFF).toByte()
    target[offset + 2] = ((value ushr 40) and 0xFF).toByte()
    target[offset + 3] = ((value ushr 32) and 0xFF).toByte()
    target[offset + 4] = ((value ushr 24) and 0xFF).toByte()
    target[offset + 5] = ((value ushr 16) and 0xFF).toByte()
    target[offset + 6] = ((value ushr 8) and 0xFF).toByte()
    target[offset + 7] = (value and 0xFF).toByte()
}

private fun readLongBe(source: ByteArray, offset: Int): Long =
    ((source[offset].toLong() and 0xFF) shl 56) or
        ((source[offset + 1].toLong() and 0xFF) shl 48) or
        ((source[offset + 2].toLong() and 0xFF) shl 40) or
        ((source[offset + 3].toLong() and 0xFF) shl 32) or
        ((source[offset + 4].toLong() and 0xFF) shl 24) or
        ((source[offset + 5].toLong() and 0xFF) shl 16) or
        ((source[offset + 6].toLong() and 0xFF) shl 8) or
        (source[offset + 7].toLong() and 0xFF)
