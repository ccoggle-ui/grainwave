// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — todo 20 mandates exactly this one file for the raw-socket HTTP server
package app.grainwave.livetv.tv.pairing

import app.grainwave.livetv.pairing.PairingPayload
import app.grainwave.livetv.pairing.PairingStatus
import app.grainwave.livetv.source.SourceKind
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder

/** Typed rejection from the web-form fallback; [code] carries the HTTP status and wire token. */
class PairingWebException(val code: Code) : Exception(code.name) {
    enum class Code(val httpStatus: Int, val token: String, val phrase: String) {
        UNSUPPORTED_KIND(400, "unsupported_kind", "Only M3U playlist sources can be added here."),
        EMPTY_LABEL(400, "empty_label", "A label is required."),
        EMPTY_PLAYLIST_URL(400, "empty_playlist_url", "A playlist URL is required."),
        EMPTY_CODE(400, "empty_code", "The TV pairing code is required."),
        MALFORMED_FORM(400, "malformed_form", "The submitted form could not be read."),
        MALFORMED_REQUEST(400, "malformed_request", "The request could not be read."),
        BODY_TOO_LARGE(413, "body_too_large", "The submitted form is too large."),
        HEADER_TOO_LARGE(431, "header_too_large", "The request headers are too large."),
        ;
    }
}

/**
 * Minimal raw-socket HTTP fallback used when LAN push fails (AP isolation).
 *
 * `GET /` serves a self-contained form (label, playlist URL, optional EPG URL, TV code)
 * with a visible unencrypted/plaintext warning; there are deliberately no credential
 * fields, and any non-M3U `kind` is rejected before the code is checked.
 * `POST /add` (body at most 16 KB) verifies the code constant-time against the
 * shared [TvPairingListener.session] via `verifyManualCodeAttempt`, so wrong codes count
 * against the same 5-attempt lockout as pushes, then delivers the draft through the
 * listener's `Received` path. Runs sequentially on its own ephemeral port, binds only
 * the injected address, stops on [close] or when the listener reaches a terminal state,
 * and never logs draft contents (error bodies are fixed phrases).
 */
class PairingWebFallback(
    private val listener: TvPairingListener,
    private val bindAddress: InetAddress,
    private val serverSocketFactory: (InetAddress, Int) -> ServerSocket = DEFAULT_SOCKET_FACTORY,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val acceptPollMs: Int = DEFAULT_ACCEPT_POLL_MS,
) {
    private val session = listener.session

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var closed: Boolean = false

    private var started: Boolean = false

    /** Binds the listening socket and starts the accept thread. Idempotent; bind errors throw. */
    fun start() {
        synchronized(this) {
            if (started || closed) return
            started = true
        }
        val socket = serverSocketFactory(bindAddress, 0).apply { soTimeout = acceptPollMs }
        if (closed) {
            closeQuietly(socket)
            return
        }
        serverSocket = socket
        boundPort = socket.localPort
        val thread = Thread({ acceptLoop(socket) }, THREAD_NAME)
        thread.isDaemon = true
        thread.start()
    }

    /** Stops the web server. Idempotent. */
    fun close() {
        closed = true
        serverSocket?.let { closeQuietly(it) }
    }

    private fun closeQuietly(socket: ServerSocket) {
        try {
            socket.close()
        } catch (e: IOException) {
            // Already closed; closing is idempotent and there is nothing to recover.
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed && !listener.isInTerminalState()) {
            val client = try {
                socket.accept()
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                break
            }
            try {
                handleClient(client)
            } catch (e: Exception) {
                // A dropped or timed-out connection must never stop the accept loop.
            }
        }
        closeQuietly(socket)
    }

    private fun handleClient(client: java.net.Socket) {
        client.use {
            client.soTimeout = readTimeoutMs
            val input = client.getInputStream()
            val output = client.getOutputStream()
            try {
                val headerBytes = readHeaderBlock(input) ?: return@use
                val headers = parseHeaders(headerBytes.toString(Charsets.UTF_8))
                val path = headers.path
                when {
                    headers.method == "GET" && path == "/" -> respond(output, 200, CONTENT_TYPE_HTML, FORM_HTML)
                    headers.method == "POST" && path == "/add" -> handleAdd(output, input, headers)
                    else -> respond(output, 404, CONTENT_TYPE_TEXT, BODY_NOT_FOUND)
                }
            } catch (e: PairingWebException) {
                respond(output, e.code.httpStatus, CONTENT_TYPE_TEXT, errorBody(e.code.token, e.code.phrase))
            } catch (e: Exception) {
                // Timeout or IO failure on this connection only; no content is logged.
            }
        }
    }

    private fun handleAdd(output: OutputStream, input: InputStream, headers: ParsedHeaders) {
        val contentLength = headers.contentLength
            ?: throw PairingWebException(PairingWebException.Code.MALFORMED_REQUEST)
        if (contentLength > MAX_BODY_BYTES) {
            throw PairingWebException(PairingWebException.Code.BODY_TOO_LARGE)
        }
        val body = readExact(input, contentLength).toString(Charsets.UTF_8)
        val params = parseForm(body)
        // Field and kind validation runs before the code check, so a rejected kind
        // neither consumes the nonce nor counts against the shared lockout.
        val kind = params["kind"]?.trim()
        if (kind != null && !kind.equals(SourceKind.M3U.name, ignoreCase = true)) {
            throw PairingWebException(PairingWebException.Code.UNSUPPORTED_KIND)
        }
        val label = params["label"]?.trim().orEmpty()
        if (label.isEmpty()) throw PairingWebException(PairingWebException.Code.EMPTY_LABEL)
        val playlistUrl = params["playlistUrl"]?.trim().orEmpty()
        if (playlistUrl.isEmpty()) {
            throw PairingWebException(PairingWebException.Code.EMPTY_PLAYLIST_URL)
        }
        val epgUrl = params["epgUrl"]?.trim()?.takeIf { it.isNotEmpty() }
        val code = params["code"]?.trim().orEmpty()
        if (code.isEmpty()) throw PairingWebException(PairingWebException.Code.EMPTY_CODE)

        val status = session.verifyManualCodeAttempt(code)
        // Publish the attempt outcome (attempts remaining, lockout, expiry) to the
        // listener state before answering, so observers see it once the reply lands.
        listener.onExternalAttemptChanged()
        when (status) {
            PairingStatus.OK -> {
                val draft = PairingPayload(
                    kind = SourceKind.M3U,
                    label = label,
                    playlistUrl = playlistUrl,
                    epgUrl = epgUrl,
                )
                if (listener.onExternalDraft(draft)) {
                    respond(output, 200, CONTENT_TYPE_TEXT, BODY_RECEIVED)
                } else {
                    respond(output, 409, CONTENT_TYPE_TEXT, BODY_ALREADY_RECEIVED)
                }
            }
            PairingStatus.BAD_AUTH -> respond(output, 401, CONTENT_TYPE_TEXT, errorBody("invalid_code", "The code did not match."))
            PairingStatus.EXPIRED -> respond(output, 410, CONTENT_TYPE_TEXT, errorBody("code_expired", "The pairing code has expired."))
            PairingStatus.REPLAY -> respond(output, 409, CONTENT_TYPE_TEXT, errorBody("code_already_used", "This pairing code was already used."))
            PairingStatus.LOCKED -> respond(output, 429, CONTENT_TYPE_TEXT, errorBody("locked", "Too many incorrect attempts. Start again on the TV."))
        }
    }

    private data class ParsedHeaders(val method: String, val path: String, val contentLength: Int?)

    private fun parseHeaders(text: String): ParsedHeaders {
        val lines = text.lines().filter { it.isNotEmpty() }
        val requestLine = lines.firstOrNull()?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
        if (requestLine.size < 2) {
            throw PairingWebException(PairingWebException.Code.MALFORMED_REQUEST)
        }
        var contentLength: Int? = null
        for (line in lines.drop(1)) {
            val separator = line.indexOf(':')
            if (separator <= 0) continue
            if (line.substring(0, separator).equals("Content-Length", ignoreCase = true)) {
                contentLength = line.substring(separator + 1).trim().toIntOrNull()
                    ?: throw PairingWebException(PairingWebException.Code.MALFORMED_REQUEST)
            }
        }
        return ParsedHeaders(
            method = requestLine[0],
            path = requestLine[1].substringBefore('?'),
            contentLength = contentLength,
        )
    }

    private fun readHeaderBlock(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream(1024)
        var window = 0
        while (true) {
            val byte = input.read()
            if (byte < 0) return null
            buffer.write(byte)
            window = (window shl 8) or byte
            if (buffer.size() > MAX_HEADER_BYTES) {
                throw PairingWebException(PairingWebException.Code.HEADER_TOO_LARGE)
            }
            val crlfTerminated = buffer.size() >= 4 && window == HEADER_TERMINATOR_CRLF
            val lfTerminated = buffer.size() >= 2 && (window and 0xFFFF) == HEADER_TERMINATOR_LF
            if (crlfTerminated || lfTerminated) return buffer.toByteArray()
        }
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw PairingWebException(PairingWebException.Code.MALFORMED_FORM)
            offset += read
        }
        return buffer
    }

    private fun parseForm(body: String): Map<String, String> {
        val params = LinkedHashMap<String, String>()
        if (body.isEmpty()) return params
        for (pair in body.split('&')) {
            if (pair.isEmpty()) continue
            val separator = pair.indexOf('=')
            val rawKey = if (separator < 0) pair else pair.substring(0, separator)
            val rawValue = if (separator < 0) "" else pair.substring(separator + 1)
            params[decodeField(rawKey)] = decodeField(rawValue)
        }
        return params
    }

    @Suppress("DEPRECATION")
    private fun decodeField(raw: String): String = try {
        URLDecoder.decode(raw, "UTF-8")
    } catch (e: IllegalArgumentException) {
        throw PairingWebException(PairingWebException.Code.MALFORMED_FORM)
    }

    private fun respond(output: OutputStream, status: Int, contentType: String, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status ${REASON_PHRASES[status] ?: "OK"}\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
    }

    private fun errorBody(token: String, phrase: String): String = "error=$token: $phrase"

    companion object {
        const val MAX_BODY_BYTES: Int = 16 * 1024
        const val MAX_HEADER_BYTES: Int = 16 * 1024
        const val DEFAULT_READ_TIMEOUT_MS: Int = 10_000
        const val DEFAULT_ACCEPT_POLL_MS: Int = 200

        private const val BACKLOG: Int = 50
        private const val THREAD_NAME: String = "tv-pairing-web-fallback"
        private const val CONTENT_TYPE_HTML: String = "text/html; charset=utf-8"
        private const val CONTENT_TYPE_TEXT: String = "text/plain; charset=utf-8"
        private const val BODY_NOT_FOUND: String = "Not found."
        private const val BODY_RECEIVED: String =
            "Source received on the TV. Confirm it there to finish adding it."
        private const val BODY_ALREADY_RECEIVED: String =
            "error=already_received: A source is already waiting for confirmation on the TV."

        private const val HEADER_TERMINATOR_CRLF: Int = 0x0D0A0D0A
        private const val HEADER_TERMINATOR_LF: Int = 0x0A0A

        private val REASON_PHRASES: Map<Int, String> = mapOf(
            200 to "OK", 400 to "Bad Request", 401 to "Unauthorized", 404 to "Not Found",
            409 to "Conflict", 410 to "Gone", 413 to "Content Too Large",
            429 to "Too Many Requests", 431 to "Request Header Fields Too Large",
        )

        private val DEFAULT_SOCKET_FACTORY: (InetAddress, Int) -> ServerSocket =
            { address, port -> ServerSocket(port, BACKLOG, address) }

        // Self-contained page. It deliberately has no credential fields: credentials
        // travel only inside the encrypted push, never over this plaintext form.
        private const val FORM_HTML: String = """
<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Add a source</title>
<style>body{font-family:sans-serif;margin:2rem;max-width:36rem}label{display:block;margin-top:1rem}input{width:100%;padding:.5rem;margin-top:.25rem}button{margin-top:1.5rem;padding:.6rem 1.2rem}.warning{background:#ffe9a8;padding:1rem}</style></head>
<body><h1>Add a source</h1>
<p class="warning">Warning: this form is sent over your local network unencrypted (plaintext HTTP). Anyone on that network can read what you enter, including the playlist URL. Only use it on a network you trust, and only for M3U playlist URLs.</p>
<form method="post" action="/add">
<input type="hidden" name="kind" value="M3U">
<label>Label <input name="label" required></label>
<label>Playlist URL <input name="playlistUrl" type="url" required></label>
<label>EPG URL (optional) <input name="epgUrl" type="url"></label>
<label>TV pairing code <input name="code" required autocomplete="off"></label>
<button type="submit">Add source</button>
</form></body></html>
"""
    }
}
