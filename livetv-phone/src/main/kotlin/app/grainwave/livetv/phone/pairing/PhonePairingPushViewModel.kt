// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.pairing

import app.grainwave.livetv.pairing.PairingException
import app.grainwave.livetv.pairing.PairingFraming
import app.grainwave.livetv.pairing.PairingPayload
import app.grainwave.livetv.pairing.PairingStatus
import app.grainwave.livetv.pairing.PairingWireConstants
import app.grainwave.livetv.pairing.PhonePairingClient
import app.grainwave.livetv.phone.sources.SourceDraft
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.SourceKind
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Framed bidirectional connection to a TV pairing listener. */
interface PairingConnection : Closeable {
    fun writeFrame(payload: ByteArray)
    fun readFrame(): ByteArray
}

/** Opens a [PairingConnection] to a TV IP and port with a bounded connect timeout. */
fun interface PairingSocketConnector {
    suspend fun connect(ip: String, port: Int, connectTimeoutMs: Int): PairingConnection
}

/** Production [PairingSocketConnector] backed by `java.net.Socket` and [PairingFraming]. */
class SocketPairingConnector(
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PairingSocketConnector {
    override suspend fun connect(ip: String, port: Int, connectTimeoutMs: Int): PairingConnection =
        withContext(ioDispatcher) {
            val address = InetAddress.getByName(ip)
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, port), connectTimeoutMs)
                socket.soTimeout = readTimeoutMs
                socket.tcpNoDelay = true
                val input = socket.getInputStream()
                val output = socket.getOutputStream()
                object : PairingConnection {
                    override fun writeFrame(payload: ByteArray) {
                        PairingFraming.writeFrame(output, payload)
                    }

                    override fun readFrame(): ByteArray =
                        PairingFraming.readFrame(input)

                    override fun close() {
                        socket.close()
                    }
                }
            } catch (e: Exception) {
                try {
                    socket.close()
                } catch (_: IOException) {
                }
                throw e
            }
        }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 5_000
        const val DEFAULT_READ_TIMEOUT_MS: Int = 10_000
    }
}

enum class ConnectionErrorKind {
    TIMEOUT,
    NETWORK_ERROR,
    PROTOCOL_ERROR,
}

enum class DraftMissingReason {
    NO_DRAFT,
    LOCAL_FILE_UNSUPPORTED,
}

data class PushValidationError(
    val invalidIp: Boolean = false,
    val invalidPort: Boolean = false,
    val invalidCode: Boolean = false,
) {
    val hasAny: Boolean get() = invalidIp || invalidPort || invalidCode
}

sealed interface PushStep {
    data object SignInRequired : PushStep

    data class DraftRequired(val reason: DraftMissingReason) : PushStep

    data class Ready(val validationError: PushValidationError = PushValidationError()) : PushStep

    data object Sending : PushStep

    data object CodeMismatch : PushStep

    data class Succeeded(val label: String) : PushStep

    data object Expired : PushStep

    data object BadAuth : PushStep

    data object Replay : PushStep

    data object Locked : PushStep

    data class ConnectionFailed(val kind: ConnectionErrorKind) : PushStep
}

data class PhonePairingPushUiState(
    val step: PushStep = PushStep.Ready(),
    val tvIp: String = "",
    val portText: String = "",
    val code: String = "",
    val draft: SourceDraft? = null,
) {
    // SourceDraft masks its own secrets in its toString, so printing it is safe.
    override fun toString(): String =
        "PhonePairingPushUiState(step=$step, tvIp=$tvIp, portText=$portText, code=***, draft=$draft)"
}

/**
 * Pure JVM-testable ViewModel for manual phone-to-TV source push over todo 19's pairing protocol.
 *
 * Enforces the Silo session gate ([SiloSessionProvider]), validates manual TV IP/port/10-char
 * code entry, fetches the TV's ephemeral public key via `0x10` KEY-REQUEST, verifies the 50-bit
 * commitment BEFORE encrypting the [SourceDraft] as a [PairingPayload], sends the `0x20` PUSH
 * frame, and maps every TV status byte to a typed [PushStep]. Never logs payload plaintext.
 */
class PhonePairingPushViewModel(
    private val sessionProvider: SiloSessionProvider,
    initialDraft: SourceDraft? = null,
    private val socketConnector: PairingSocketConnector = SocketPairingConnector(),
    private val connectTimeoutMs: Int = SocketPairingConnector.DEFAULT_CONNECT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val random: SecureRandom = SecureRandom(),
) {
    private val _state = MutableStateFlow(
        PhonePairingPushUiState(
            step = stepForDraft(initialDraft),
            draft = initialDraft,
        ),
    )
    val state: StateFlow<PhonePairingPushUiState> = _state.asStateFlow()

    /** Checks the Silo session gate (IS-1). Without an active token, transitions to [PushStep.SignInRequired]. */
    suspend fun checkSession(): Boolean {
        val hasToken = !sessionProvider.currentAccessToken().isNullOrBlank()
        _state.update { current ->
            when {
                !hasToken -> current.copy(step = PushStep.SignInRequired)
                current.step is PushStep.SignInRequired -> current.copy(step = stepForDraft(current.draft))
                else -> current
            }
        }
        return hasToken
    }

    fun setDraft(draft: SourceDraft?) {
        _state.update { current ->
            val nextStep = if (current.step is PushStep.SignInRequired) {
                PushStep.SignInRequired
            } else {
                stepForDraft(draft)
            }
            current.copy(draft = draft, step = nextStep)
        }
    }

    fun setTvIp(tvIp: String) {
        _state.update { current ->
            val nextStep = clearFieldError(current.step) { it.copy(invalidIp = false) }
            current.copy(tvIp = tvIp, step = nextStep)
        }
    }

    fun setPortText(portText: String) {
        _state.update { current ->
            val nextStep = clearFieldError(current.step) { it.copy(invalidPort = false) }
            current.copy(portText = portText, step = nextStep)
        }
    }

    fun setCode(code: String) {
        _state.update { current ->
            val nextStep = clearFieldError(current.step) { it.copy(invalidCode = false) }
            current.copy(code = code, step = nextStep)
        }
    }

    fun retry() {
        _state.update { current ->
            if (current.step is PushStep.SignInRequired) {
                current
            } else {
                current.copy(step = stepForDraft(current.draft))
            }
        }
    }

    suspend fun push() {
        if (!checkSession()) return

        val snapshot = _state.value
        val draftStep = stepForDraft(snapshot.draft)
        if (draftStep is PushStep.DraftRequired) {
            _state.update { it.copy(step = draftStep) }
            return
        }
        val draft = snapshot.draft ?: return

        val normalizedIp = normalizeIpInput(snapshot.tvIp)
        val parsedPort = snapshot.portText.trim().toIntOrNull()
        val normalizedCode = snapshot.code.trim().uppercase(Locale.ROOT)

        val validationError = PushValidationError(
            invalidIp = !isValidIpLiteral(snapshot.tvIp),
            invalidPort = parsedPort == null || parsedPort !in 1..65535,
            invalidCode = normalizedCode.length != PairingWireConstants.CODE_LENGTH,
        )
        if (validationError.hasAny) {
            _state.update { it.copy(step = PushStep.Ready(validationError)) }
            return
        }

        val port = parsedPort ?: return
        _state.update { it.copy(step = PushStep.Sending) }

        val nextStep = try {
            withContext(ioDispatcher) {
                socketConnector.connect(normalizedIp, port, connectTimeoutMs).use { connection ->
                    connection.writeFrame(PhonePairingClient.buildKeyRequestPayload())
                    val keyResponse = PhonePairingClient.parseKeyResponsePayload(connection.readFrame())
                    PhonePairingClient.verifyCommitment(keyResponse, normalizedCode)

                    val payload = draft.toPairingPayload()
                    val pushFramePayload = PhonePairingClient.buildPushPayload(
                        keyResponse = keyResponse,
                        typedCode = normalizedCode,
                        payloadProvider = { payload },
                        random = random,
                    )
                    connection.writeFrame(pushFramePayload)
                    val status = PhonePairingClient.parseStatusPayload(connection.readFrame())
                    mapStatusToStep(status, payload.label)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PairingException) {
            mapPairingExceptionToStep(e)
        } catch (_: SocketTimeoutException) {
            PushStep.ConnectionFailed(ConnectionErrorKind.TIMEOUT)
        } catch (_: IOException) {
            PushStep.ConnectionFailed(ConnectionErrorKind.NETWORK_ERROR)
        }

        _state.update { it.copy(step = nextStep) }
    }

    private fun clearFieldError(
        step: PushStep,
        transform: (PushValidationError) -> PushValidationError,
    ): PushStep = when (step) {
        is PushStep.Ready -> PushStep.Ready(transform(step.validationError))
        is PushStep.CodeMismatch,
        is PushStep.Expired,
        is PushStep.BadAuth,
        is PushStep.Replay,
        is PushStep.Locked,
        is PushStep.ConnectionFailed,
        -> PushStep.Ready()

        else -> step
    }

    private fun mapStatusToStep(status: PairingStatus, label: String): PushStep = when (status) {
        PairingStatus.OK -> PushStep.Succeeded(label)
        PairingStatus.EXPIRED -> PushStep.Expired
        PairingStatus.BAD_AUTH -> PushStep.BadAuth
        PairingStatus.REPLAY -> PushStep.Replay
        PairingStatus.LOCKED -> PushStep.Locked
    }

    private fun mapPairingExceptionToStep(exception: PairingException): PushStep = when (exception.code) {
        PairingException.Code.CODE_MISMATCH -> PushStep.CodeMismatch
        PairingException.Code.EXPIRED -> PushStep.Expired
        PairingException.Code.BAD_AUTH -> PushStep.BadAuth
        PairingException.Code.REPLAY -> PushStep.Replay
        PairingException.Code.LOCKED -> PushStep.Locked
        PairingException.Code.FRAME_TOO_LARGE,
        PairingException.Code.INVALID_FRAME,
        PairingException.Code.INVALID_KEY,
        PairingException.Code.CRYPTO_FAILURE,
        -> PushStep.ConnectionFailed(ConnectionErrorKind.PROTOCOL_ERROR)
    }

    companion object {
        private fun stepForDraft(draft: SourceDraft?): PushStep = when {
            draft == null -> PushStep.DraftRequired(DraftMissingReason.NO_DRAFT)
            draft.useLocalFile -> PushStep.DraftRequired(DraftMissingReason.LOCAL_FILE_UNSUPPORTED)
            draft.label.isBlank() || draft.playlistUrl.isBlank() ->
                PushStep.DraftRequired(DraftMissingReason.NO_DRAFT)
            else -> PushStep.Ready()
        }

        internal fun normalizeIpInput(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
                trimmed.substring(1, trimmed.length - 1)
            } else {
                trimmed
            }
        }

        internal fun isValidIpLiteral(raw: String): Boolean {
            val candidate = normalizeIpInput(raw)
            if (candidate.isEmpty()) return false
            if (candidate.contains('.')) {
                val parts = candidate.split('.')
                if (parts.size != 4) return false
                return parts.all { part ->
                    part.length in 1..3 &&
                        part.all { it in '0'..'9' } &&
                        (part.toIntOrNull() ?: -1) in 0..255
                }
            }
            if (candidate.contains(':')) {
                val doubleColonIndex = candidate.indexOf("::")
                if (doubleColonIndex >= 0) {
                    if (candidate.indexOf("::", doubleColonIndex + 2) >= 0) return false
                    val left = candidate.substring(0, doubleColonIndex)
                    val right = candidate.substring(doubleColonIndex + 2)
                    val leftParts = if (left.isEmpty()) emptyList() else left.split(':')
                    val rightParts = if (right.isEmpty()) emptyList() else right.split(':')
                    if (leftParts.size + rightParts.size > 7) return false
                    return leftParts.all(::isValidHextet) && rightParts.all(::isValidHextet)
                }
                val parts = candidate.split(':')
                return parts.size == 8 && parts.all(::isValidHextet)
            }
            return false
        }

        private fun isValidHextet(part: String): Boolean =
            part.length in 1..4 && part.all {
                it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
            }

        internal fun SourceDraft.toPairingPayload(): PairingPayload = PairingPayload(
            kind = SourceKind.M3U,
            label = label.trim(),
            playlistUrl = playlistUrl.trim().takeIf { it.isNotEmpty() },
            epgUrl = epgUrl.trim().takeIf { it.isNotEmpty() },
            headers = headers,
            hideAdultGroups = hideAdultGroups,
            adultKeywords = adultKeywords,
            tlsPinSha256 = tlsPinSha256,
            selectedGroups = selectedGroups.takeIf { it.isNotEmpty() }?.toList(),
        )
    }
}
