// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.pairing

import app.grainwave.livetv.pairing.PairingFraming
import app.grainwave.livetv.pairing.PairingPayload
import app.grainwave.livetv.pairing.TvPairingSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/** Observable state of a TV pairing listener (todo 20). */
sealed interface ListenerState {
    data class Waiting(
        val qrPayloadJson: String,
        val code: String,
        val expiresAtMs: Long,
        val attemptsRemaining: Int,
    ) : ListenerState {
        override fun toString(): String =
            "Waiting(qrPayloadJson=***, code=***, expiresAtMs=$expiresAtMs, " +
                "attemptsRemaining=$attemptsRemaining)"
    }

    data class Received(val draft: PairingPayload) : ListenerState

    data class Confirmed(val draft: PairingPayload) : ListenerState

    object Rejected : ListenerState

    object Expired : ListenerState

    object Locked : ListenerState

    data class Failed(val code: String) : ListenerState
}

/**
 * Sequential LAN pairing listener over todo 19's frozen frame protocol.
 *
 * Binds [bindAddress] on an ephemeral port, accepts one connection at a time, and
 * dispatches each length-prefixed frame through [TvPairingSession.handleFramePayload]
 * (`0x10` key reply, `0x20` push status byte). An accepted push moves to
 * [ListenerState.Received] and awaits [confirm]/[reject]; further pushes on the same
 * session still get protocol replies (the consumed nonce makes them `REPLAY`) without
 * overwriting the first draft. Terminal states close the listening socket. A
 * [ListenerState.Received] draft survives the session TTL: confirming after the nominal
 * expiry still yields the already-delivered draft. No Android types; the clock and the
 * server-socket factory are injected so JVM loopback tests drive every path, and no
 * draft content is ever logged.
 */
class TvPairingListener(
    private val bindAddress: InetAddress,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val serverSocketFactory: (InetAddress, Int) -> ServerSocket = DEFAULT_SOCKET_FACTORY,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val acceptPollMs: Int = DEFAULT_ACCEPT_POLL_MS,
) {
    /** The ephemeral pairing session shared with the web fallback (one lockout counter). */
    val session: TvPairingSession = TvPairingSession(clockMs = clockMs)

    private val stateLock = Any()

    @Volatile
    var boundPort: Int = 0
        private set

    private val mutableState = MutableStateFlow<ListenerState>(waitingState())

    /** Current listener state; starts as [ListenerState.Waiting] with port 0 until [start]. */
    val state: StateFlow<ListenerState> = mutableState.asStateFlow()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var closed: Boolean = false

    private var started: Boolean = false

    /** Binds the listening socket and starts the accept thread. Idempotent. */
    fun start() {
        synchronized(stateLock) {
            if (started || closed) return
            started = true
        }
        val socket = try {
            serverSocketFactory(bindAddress, 0).apply { soTimeout = acceptPollMs }
        } catch (e: IOException) {
            synchronized(stateLock) {
                stopLocked()
                if (!mutableState.value.isTerminalState()) {
                    mutableState.value = ListenerState.Failed(FAILED_BIND)
                }
            }
            return
        }
        if (closed) {
            socket.close()
            return
        }
        serverSocket = socket
        boundPort = socket.localPort
        synchronized(stateLock) {
            if (mutableState.value is ListenerState.Waiting) {
                mutableState.value = waitingState()
            }
        }
        val thread = Thread({ acceptLoop(socket) }, THREAD_NAME)
        thread.isDaemon = true
        thread.start()
    }

    /**
     * Confirms the received draft: moves to [ListenerState.Confirmed], closes the
     * listener, and returns the draft. Returns null when nothing is awaiting confirmation.
     */
    fun confirm(): PairingPayload? {
        val draft = synchronized(stateLock) {
            val current = mutableState.value
            if (current is ListenerState.Received) {
                stopLocked()
                mutableState.value = ListenerState.Confirmed(current.draft)
                current.draft
            } else {
                null
            }
        }
        return draft
    }

    /** Rejects the received draft, closes the listener. Returns false when nothing awaits. */
    fun reject(): Boolean = synchronized(stateLock) {
        if (mutableState.value is ListenerState.Received) {
            stopLocked()
            mutableState.value = ListenerState.Rejected
            true
        } else {
            false
        }
    }

    /** Stops the listener. A non-terminal state becomes [ListenerState.Failed] (`CLOSED`). */
    fun close() {
        synchronized(stateLock) {
            stopLocked()
            if (!mutableState.value.isTerminalState()) {
                mutableState.value = ListenerState.Failed(FAILED_CLOSED)
            }
        }
    }

    /** Records a draft submitted out-of-band (web fallback). First draft wins. */
    internal fun onExternalDraft(draft: PairingPayload): Boolean = synchronized(stateLock) {
        if (mutableState.value is ListenerState.Waiting) {
            mutableState.value = ListenerState.Received(draft)
            true
        } else {
            false
        }
    }

    /** Re-reads attemptsRemaining/expiry/lockout from the session after a manual code attempt. */
    internal fun onExternalAttemptChanged() {
        synchronized(stateLock) { syncWaitingLocked() }
    }

    internal fun isInTerminalState(): Boolean = mutableState.value.isTerminalState()

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed) {
            synchronized(stateLock) { syncWaitingLocked() }
            if (mutableState.value.isTerminalState()) break
            val client = try {
                socket.accept()
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                break
            }
            handleConnection(client)
        }
        synchronized(stateLock) { stopLocked() }
    }

    private fun handleConnection(client: java.net.Socket) {
        client.use {
            client.soTimeout = readTimeoutMs
            client.tcpNoDelay = true
            val input = client.getInputStream()
            val output = client.getOutputStream()
            while (!closed && !mutableState.value.isTerminalState()) {
                val frame = try {
                    PairingFraming.readFrame(input)
                } catch (e: Exception) {
                    break
                }
                if (closed) break
                val result = try {
                    session.handleFramePayload(frame)
                } catch (e: Exception) {
                    break
                }
                val accepted = result.acceptedPayload
                if (accepted != null) {
                    synchronized(stateLock) {
                        if (mutableState.value is ListenerState.Waiting) {
                            mutableState.value = ListenerState.Received(accepted)
                        }
                    }
                } else {
                    // BAD_AUTH / LOCKED / EXPIRED / REPLAY / key reply: refresh the
                    // session-derived fields before writing, so a client that sees the
                    // reply can immediately observe the state it caused.
                    onExternalAttemptChanged()
                }
                try {
                    PairingFraming.writeFrame(output, result.responsePayload)
                } catch (e: Exception) {
                    break
                }
                if (mutableState.value.isTerminalState()) break
            }
        }
    }

    private fun waitingState(): ListenerState.Waiting = ListenerState.Waiting(
        qrPayloadJson = session.qrPayloadJson(bindAddress.hostAddress ?: "", boundPort),
        code = session.code,
        expiresAtMs = session.expiresAtMs,
        attemptsRemaining = session.attemptsRemaining,
    )

    private fun syncWaitingLocked() {
        if (mutableState.value !is ListenerState.Waiting) return
        when {
            session.isLocked -> {
                stopLocked()
                mutableState.value = ListenerState.Locked
            }
            session.isExpired() -> {
                stopLocked()
                mutableState.value = ListenerState.Expired
            }
            else -> mutableState.value = waitingState()
        }
    }

    private fun stopLocked() {
        closed = true
        try {
            serverSocket?.close()
        } catch (e: IOException) {
            // Already closed; closing is idempotent and there is nothing to recover.
        }
    }

    private fun ListenerState.isTerminalState(): Boolean =
        this is ListenerState.Confirmed || this is ListenerState.Rejected ||
            this is ListenerState.Expired || this is ListenerState.Locked ||
            this is ListenerState.Failed

    companion object {
        const val DEFAULT_READ_TIMEOUT_MS: Int = 10_000
        const val DEFAULT_ACCEPT_POLL_MS: Int = 200
        const val FAILED_BIND: String = "BIND_FAILED"
        const val FAILED_CLOSED: String = "CLOSED"

        private const val BACKLOG: Int = 50
        private const val THREAD_NAME: String = "tv-pairing-listener"

        private val DEFAULT_SOCKET_FACTORY: (InetAddress, Int) -> ServerSocket =
            { address, port -> ServerSocket(port, BACKLOG, address) }
    }
}
