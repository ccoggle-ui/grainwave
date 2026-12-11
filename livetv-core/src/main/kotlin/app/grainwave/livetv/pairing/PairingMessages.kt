// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.pairing

import app.grainwave.livetv.source.SourceKind
import kotlinx.serialization.Serializable

/**
 * Frozen wire-protocol constants for ephemeral LAN pairing (v1).
 *
 * Frame layout (both directions): `[length:4B big-endian][payload]`, max payload 64 KiB.
 * - `0x10` KEY-REQUEST (phone -> TV, 1 byte, no body) ->
 *   TV replies `[0x10][tvPub:65B][nonce:16B][expiresAtMs:8B BE]` (90 bytes).
 * - `0x20` PUSH (phone -> TV) ->
 *   `[0x20][version:1B=0x01][phonePubLen:1B=65][phonePub:65B][ciphertext...]` ->
 *   TV replies with a single-byte [PairingStatus] frame.
 */
object PairingWireConstants {
    const val MAX_FRAME_PAYLOAD_BYTES: Int = 65_536
    const val CMD_KEY_REQUEST: Byte = 0x10
    const val CMD_PUSH: Byte = 0x20
    const val PROTOCOL_VERSION: Byte = 0x01

    const val UNCOMPRESSED_P256_PUBLIC_KEY_BYTES: Int = 65
    const val UNCOMPRESSED_POINT_PREFIX: Byte = 0x04
    const val NONCE_BYTES: Int = 16
    const val KEY_RESPONSE_BYTES: Int = 1 + UNCOMPRESSED_P256_PUBLIC_KEY_BYTES + NONCE_BYTES + 8

    /** Push frame header: command(1) + version(1) + phonePubLen(1) + phonePub(65) = 68 bytes. */
    const val PUSH_HEADER_BYTES: Int = 1 + 1 + 1 + UNCOMPRESSED_P256_PUBLIC_KEY_BYTES

    const val COMMITMENT_BITS: Int = 50
    const val COMMITMENT_BYTES: Int = 7
    const val CODE_LENGTH: Int = 10

    const val SESSION_TTL_MS: Long = 120_000L
    const val MAX_FAILED_ATTEMPTS: Int = 5

    /** Exact HKDF-SHA256 info prefix concatenated with the 50-bit commitment bytes. */
    const val HKDF_INFO_PREFIX: String = "grainwave-pairing-v1"

    const val QR_SCHEMA_VERSION: Int = 1
}

/** Single-byte wire status returned by the TV after handling a `0x20` PUSH frame. */
enum class PairingStatus(val wireByte: Byte) {
    OK(0x00),
    EXPIRED(0x01),
    BAD_AUTH(0x02),
    REPLAY(0x03),
    LOCKED(0x04),
    ;

    companion object {
        fun fromWireByte(byte: Byte): PairingStatus? =
            entries.firstOrNull { it.wireByte == byte }
    }
}

/**
 * Typed failure for ephemeral LAN pairing.
 *
 * Exception messages are strictly static/generic and never include plaintext URLs,
 * credentials, pairing codes, or key material.
 */
class PairingException(
    val code: Code,
    message: String = code.name,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Code {
        CODE_MISMATCH,
        EXPIRED,
        BAD_AUTH,
        REPLAY,
        LOCKED,
        FRAME_TOO_LARGE,
        INVALID_FRAME,
        INVALID_KEY,
        CRYPTO_FAILURE,
    }

    companion object {
        val CODE_MISMATCH: Code = Code.CODE_MISMATCH
        val EXPIRED: Code = Code.EXPIRED
        val BAD_AUTH: Code = Code.BAD_AUTH
        val REPLAY: Code = Code.REPLAY
        val LOCKED: Code = Code.LOCKED
        val FRAME_TOO_LARGE: Code = Code.FRAME_TOO_LARGE
        val INVALID_FRAME: Code = Code.INVALID_FRAME
        val INVALID_KEY: Code = Code.INVALID_KEY
        val CRYPTO_FAILURE: Code = Code.CRYPTO_FAILURE
    }
}

/**
 * Public QR payload displayed on TV: carries only public connection/session parameters.
 *
 * Deliberately excludes any PIN, pairing code, or secret material.
 */
@Serializable
data class PairingQrPayload(
    val v: Int = PairingWireConstants.QR_SCHEMA_VERSION,
    val ip: String,
    val port: Int,
    val tvPubB64: String,
    val nonceB64: String,
    val expiresAtMs: Long,
)

/**
 * Source configuration draft transferred from phone to TV inside the AEAD ciphertext.
 *
 * Mirrors the fields of `SourceConfig` relevant for adding a new source, with plain
 * credential strings (`username`, `password`) existing only inside the AEAD ciphertext
 * and in TV memory after explicit user confirmation.
 */
@Serializable
data class PairingPayload(
    val kind: SourceKind,
    val label: String,
    val playlistUrl: String? = null,
    val epgUrl: String? = null,
    val host: String? = null,
    val username: String? = null,
    val password: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val hideAdultGroups: Boolean = false,
    val adultKeywords: List<String>? = null,
    val tlsPinSha256: String? = null,
    val selectedGroups: List<String>? = null,
) {
    /** Redacted representation: never exposes URLs, host, credentials, or headers. */
    override fun toString(): String =
        "PairingPayload(kind=$kind, label=$label, hasPlaylistUrl=${playlistUrl != null}, " +
            "hasEpgUrl=${epgUrl != null}, hasHost=${host != null}, " +
            "hasCredentials=${username != null || password != null}, " +
            "headerCount=${headers.size}, hideAdultGroups=$hideAdultGroups)"
}

/** Parsed response to a `0x10` KEY-REQUEST frame (public values only). */
data class PairingKeyResponse(
    val tvPub: ByteArray,
    val nonce: ByteArray,
    val expiresAtMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PairingKeyResponse) return false
        return tvPub.contentEquals(other.tvPub) &&
            nonce.contentEquals(other.nonce) &&
            expiresAtMs == other.expiresAtMs
    }

    override fun hashCode(): Int {
        var result = tvPub.contentHashCode()
        result = 31 * result + nonce.contentHashCode()
        result = 31 * result + expiresAtMs.hashCode()
        return result
    }

    override fun toString(): String =
        "PairingKeyResponse(tvPubBytes=${tvPub.size}, nonceBytes=${nonce.size}, expiresAtMs=$expiresAtMs)"
}

/** Result of handling a `0x20` PUSH frame on the TV side. */
sealed interface PushHandlingResult {
    val status: PairingStatus

    data class Accepted(val payload: PairingPayload) : PushHandlingResult {
        override val status: PairingStatus = PairingStatus.OK
    }

    data class Rejected(override val status: PairingStatus) : PushHandlingResult
}

/** Result of dispatching any framed pairing command (`0x10` or `0x20`) on the TV side. */
data class TvFrameResult(
    val responsePayload: ByteArray,
    val acceptedPayload: PairingPayload? = null,
    val status: PairingStatus? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TvFrameResult) return false
        return responsePayload.contentEquals(other.responsePayload) &&
            acceptedPayload == other.acceptedPayload &&
            status == other.status
    }

    override fun hashCode(): Int {
        var result = responsePayload.contentHashCode()
        result = 31 * result + (acceptedPayload?.hashCode() ?: 0)
        result = 31 * result + (status?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "TvFrameResult(responseBytes=${responsePayload.size}, hasAcceptedPayload=${acceptedPayload != null}, status=$status)"
}
