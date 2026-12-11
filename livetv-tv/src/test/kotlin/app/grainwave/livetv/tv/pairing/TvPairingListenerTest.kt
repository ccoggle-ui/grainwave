// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — todo 20 mandates one test class covering every loopback acceptance case
package app.grainwave.livetv.tv.pairing

import app.grainwave.livetv.pairing.PairingFraming
import app.grainwave.livetv.pairing.PairingKeyResponse
import app.grainwave.livetv.pairing.PairingPayload
import app.grainwave.livetv.pairing.PairingStatus
import app.grainwave.livetv.pairing.PairingWireConstants
import app.grainwave.livetv.pairing.PhonePairingClient
import app.grainwave.livetv.source.SourceKind
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder

/**
 * Loopback-socket tests for the TV pairing listener and web fallback (todo 20):
 * KEY-REQUEST reply, PUSH -> Received -> confirm, replay, expiry while waiting,
 * five-failure lockout, idle-connection timeout, bind failure, and the web form
 * (plaintext warning, no credential fields, wrong/right code, unsupported-kind rejection,
 * oversized body, lockout shared between web attempts and pushes).
 */
class TvPairingListenerTest {
    private var nowMs: Long = 1_700_000_000_000L
    private val loopback: InetAddress = InetAddress.getByName("127.0.0.1")
    private var listener: TvPairingListener? = null
    private var webFallback: PairingWebFallback? = null

    @After
    fun tearDown() {
        webFallback?.close()
        listener?.close()
        webFallback = null
        listener = null
    }

    private fun startedListener(readTimeoutMs: Int = 10_000): TvPairingListener {
        val started = TvPairingListener(
            bindAddress = loopback,
            clockMs = { nowMs },
            readTimeoutMs = readTimeoutMs,
        )
        listener = started
        started.start()
        return started
    }

    private fun startedWeb(pairingListener: TvPairingListener): PairingWebFallback {
        val started = PairingWebFallback(pairingListener, loopback)
        webFallback = started
        started.start()
        return started
    }

    private fun samplePayload(): PairingPayload = PairingPayload(
        kind = SourceKind.M3U,
        label = "Living Room IPTV",
        playlistUrl = "https://example.invalid/secret-token-998877/playlist.m3u8",
        epgUrl = "https://example.invalid/epg/guide.xml.gz",
    )

    private fun connectTo(port: Int): Socket {
        val socket = Socket()
        socket.soTimeout = CLIENT_TIMEOUT_MS
        socket.connect(InetSocketAddress(loopback, port), CLIENT_TIMEOUT_MS)
        return socket
    }

    private fun exchangeFrame(port: Int, payload: ByteArray): ByteArray = connectTo(port).use { socket ->
        PairingFraming.writeFrame(socket.getOutputStream(), payload)
        PairingFraming.readFrame(socket.getInputStream())
    }

    private fun keyResponse(port: Int): PairingKeyResponse =
        PhonePairingClient.parseKeyResponsePayload(
            exchangeFrame(port, PhonePairingClient.buildKeyRequestPayload()),
        )

    private fun pushStatus(port: Int, pushPayload: ByteArray): PairingStatus =
        PhonePairingClient.parseStatusPayload(exchangeFrame(port, pushPayload))

    private fun tamperedPush(keyResp: PairingKeyResponse, code: String): ByteArray {
        val push = PhonePairingClient.buildPushPayload(keyResp, code, samplePayload())
        push[push.lastIndex] = (push[push.lastIndex].toInt() xor 0x01).toByte()
        return push
    }

    private fun wrongCodeFor(code: String): String =
        if (code.startsWith('A')) "B" + code.substring(1) else "A" + code.substring(1)

    private fun waitingOf(pairingListener: TvPairingListener): ListenerState.Waiting {
        val current = pairingListener.state.value
        assertTrue("expected Waiting but was $current", current is ListenerState.Waiting)
        return current as ListenerState.Waiting
    }

    private fun assertConnectRefused(port: Int) {
        assertThrows(IOException::class.java) {
            connectTo(port).use { }
        }
    }

    private fun httpRequest(port: Int, rawRequest: String): Pair<Int, String> =
        connectTo(port).use { socket ->
            socket.getOutputStream().write(rawRequest.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            val response = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val statusLine = response.substringBefore("\r\n")
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw AssertionError("no numeric status in response: $statusLine")
            val body = response.substringAfter("\r\n\r\n", "")
            status to body
        }

    private fun get(port: Int, path: String): Pair<Int, String> =
        httpRequest(port, "GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")

    private fun postForm(port: Int, params: Map<String, String>): Pair<Int, String> {
        val body = params.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, Charsets.UTF_8)}=${URLEncoder.encode(value, Charsets.UTF_8)}"
        }
        return httpRequest(
            port,
            "POST /add HTTP/1.1\r\nHost: 127.0.0.1\r\n" +
                "Content-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n" +
                "Connection: close\r\n\r\n$body",
        )
    }

    @Test
    fun `key request returns tv public key nonce and expiry and waiting hides code from qr`() {
        val pairingListener = startedListener()
        assertTrue("ephemeral port must be bound", pairingListener.boundPort > 0)

        val waiting = waitingOf(pairingListener)
        assertEquals(pairingListener.session.code, waiting.code)
        assertEquals(pairingListener.session.expiresAtMs, waiting.expiresAtMs)
        assertEquals(PairingWireConstants.MAX_FAILED_ATTEMPTS, waiting.attemptsRemaining)
        assertTrue(waiting.qrPayloadJson.contains("\"ip\":\"127.0.0.1\""))
        assertTrue(waiting.qrPayloadJson.contains("\"port\":${pairingListener.boundPort}"))
        assertFalse(waiting.qrPayloadJson.contains(pairingListener.session.code))

        val keyResp = keyResponse(pairingListener.boundPort)
        assertTrue(pairingListener.session.tvPub.contentEquals(keyResp.tvPub))
        assertTrue(pairingListener.session.nonce.contentEquals(keyResp.nonce))
        assertEquals(pairingListener.session.expiresAtMs, keyResp.expiresAtMs)
    }

    @Test
    fun `valid push moves to received and confirm returns the draft and closes the listener`() {
        val pairingListener = startedListener()
        val expected = samplePayload()
        val keyResp = keyResponse(pairingListener.boundPort)
        val push = PhonePairingClient.buildPushPayload(keyResp, pairingListener.session.code, expected)

        assertEquals(PairingStatus.OK, pushStatus(pairingListener.boundPort, push))

        val received = pairingListener.state.value
        assertTrue("expected Received but was $received", received is ListenerState.Received)
        assertEquals(expected, (received as ListenerState.Received).draft)

        assertEquals(expected, pairingListener.confirm())
        val confirmed = pairingListener.state.value
        assertTrue(confirmed is ListenerState.Confirmed)
        assertEquals(expected, (confirmed as ListenerState.Confirmed).draft)
        assertConnectRefused(pairingListener.boundPort)
    }

    @Test
    fun `second push with the same nonce returns replay and keeps the first draft`() {
        val pairingListener = startedListener()
        val expected = samplePayload()
        val keyResp = keyResponse(pairingListener.boundPort)
        val push = PhonePairingClient.buildPushPayload(keyResp, pairingListener.session.code, expected)

        assertEquals(PairingStatus.OK, pushStatus(pairingListener.boundPort, push))
        assertEquals(PairingStatus.REPLAY, pushStatus(pairingListener.boundPort, push))

        val received = pairingListener.state.value
        assertTrue("expected Received but was $received", received is ListenerState.Received)
        assertEquals(expected, (received as ListenerState.Received).draft)
    }

    @Test
    fun `expiry while waiting transitions to expired and closes the listener`() {
        val pairingListener = startedListener()
        runBlocking {
            val expired = async {
                withTimeout(STATE_TIMEOUT_MS) {
                    pairingListener.state.first { it is ListenerState.Expired }
                }
            }
            nowMs += PairingWireConstants.SESSION_TTL_MS + 1
            expired.await()
        }
        assertEquals(ListenerState.Expired, pairingListener.state.value)
        assertConnectRefused(pairingListener.boundPort)
    }

    @Test
    fun `five bad pushes decrement attempts then lock and close the listener`() {
        val pairingListener = startedListener()
        val keyResp = keyResponse(pairingListener.boundPort)

        for (attempt in 1..PairingWireConstants.MAX_FAILED_ATTEMPTS) {
            val status = pushStatus(
                pairingListener.boundPort,
                tamperedPush(keyResp, pairingListener.session.code),
            )
            if (attempt < PairingWireConstants.MAX_FAILED_ATTEMPTS) {
                assertEquals("attempt $attempt", PairingStatus.BAD_AUTH, status)
                assertEquals(
                    PairingWireConstants.MAX_FAILED_ATTEMPTS - attempt,
                    waitingOf(pairingListener).attemptsRemaining,
                )
            } else {
                assertEquals(PairingStatus.LOCKED, status)
            }
        }

        assertEquals(ListenerState.Locked, pairingListener.state.value)
        assertConnectRefused(pairingListener.boundPort)
    }

    @Test
    fun `reject drops the received draft and closes the listener`() {
        val pairingListener = startedListener()
        val keyResp = keyResponse(pairingListener.boundPort)
        val push = PhonePairingClient.buildPushPayload(
            keyResp,
            pairingListener.session.code,
            samplePayload(),
        )
        assertEquals(PairingStatus.OK, pushStatus(pairingListener.boundPort, push))

        assertTrue(pairingListener.reject())
        assertEquals(ListenerState.Rejected, pairingListener.state.value)
        assertNull(pairingListener.confirm())
        assertConnectRefused(pairingListener.boundPort)
    }

    @Test
    fun `idle connection times out and a later valid push still succeeds`() {
        val pairingListener = startedListener(readTimeoutMs = SHORT_READ_TIMEOUT_MS)
        val keyResp = keyResponse(pairingListener.boundPort)
        val push = PhonePairingClient.buildPushPayload(
            keyResp,
            pairingListener.session.code,
            samplePayload(),
        )

        connectTo(pairingListener.boundPort).use { idle ->
            assertEquals(PairingStatus.OK, pushStatus(pairingListener.boundPort, push))
            assertTrue(pairingListener.state.value is ListenerState.Received)
        }
    }

    @Test
    fun `bind failure transitions to failed`() {
        val pairingListener = TvPairingListener(
            bindAddress = loopback,
            clockMs = { nowMs },
            serverSocketFactory = { _, _ -> throw BindException("address in use") },
        )
        listener = pairingListener
        pairingListener.start()

        val failed = pairingListener.state.value
        assertTrue("expected Failed but was $failed", failed is ListenerState.Failed)
        assertEquals(TvPairingListener.FAILED_BIND, (failed as ListenerState.Failed).code)
    }

    @Test
    fun `web form warns about plaintext, has the m3u fields, and has no credential fields`() {
        val pairingListener = startedListener()
        val web = startedWeb(pairingListener)

        val (status, body) = get(web.boundPort, "/")
        assertEquals(200, status)
        val lower = body.lowercase()
        assertTrue(lower.contains("warning"))
        assertTrue(lower.contains("unencrypted"))
        assertTrue(lower.contains("plaintext"))
        assertTrue(body.contains("action=\"/add\""))
        assertTrue(body.contains("name=\"label\""))
        assertTrue(body.contains("name=\"playlistUrl\""))
        assertTrue(body.contains("name=\"epgUrl\""))
        assertTrue(body.contains("name=\"code\""))
        assertFalse(lower.contains("password"))
        assertFalse(lower.contains("username"))
    }

    @Test
    fun `web post with wrong code is rejected and counts against the shared attempts`() {
        val pairingListener = startedListener()
        val web = startedWeb(pairingListener)

        val (status, _) = postForm(
            web.boundPort,
            mapOf(
                "kind" to "M3U",
                "label" to "Web Source",
                "playlistUrl" to "https://example.invalid/web.m3u8",
                "code" to wrongCodeFor(pairingListener.session.code),
            ),
        )

        assertEquals(401, status)
        assertEquals(
            PairingWireConstants.MAX_FAILED_ATTEMPTS - 1,
            waitingOf(pairingListener).attemptsRemaining,
        )
    }

    @Test
    fun `web post with the right code yields a received m3u draft that confirm returns`() {
        val pairingListener = startedListener()
        val web = startedWeb(pairingListener)
        val expected = PairingPayload(
            kind = SourceKind.M3U,
            label = "Web Source",
            playlistUrl = "https://example.invalid/web.m3u8",
            epgUrl = "https://example.invalid/web.xml.gz",
        )

        val (status, body) = postForm(
            web.boundPort,
            mapOf(
                "kind" to "M3U",
                "label" to expected.label,
                "playlistUrl" to expected.playlistUrl!!,
                "epgUrl" to expected.epgUrl!!,
                "code" to pairingListener.session.code,
            ),
        )

        assertEquals(200, status)
        assertTrue(body.lowercase().contains("received"))
        val received = pairingListener.state.value
        assertTrue("expected Received but was $received", received is ListenerState.Received)
        assertEquals(expected, (received as ListenerState.Received).draft)
        assertEquals(expected, pairingListener.confirm())
    }

    @Test
    fun `web post with an unsupported kind is rejected before the code is consumed`() {
        val pairingListener = startedListener()
        val web = startedWeb(pairingListener)

        val (status, body) = postForm(
            web.boundPort,
            mapOf(
                "kind" to "GATEWAY",
                "label" to "Web Source",
                "playlistUrl" to "https://example.invalid/web.m3u8",
                "code" to pairingListener.session.code,
            ),
        )

        assertEquals(400, status)
        assertTrue(body.contains("unsupported_kind"))
        assertEquals(
            PairingWireConstants.MAX_FAILED_ATTEMPTS,
            waitingOf(pairingListener).attemptsRemaining,
        )

        val (retryStatus, _) = postForm(
            web.boundPort,
            mapOf(
                "kind" to "M3U",
                "label" to "Web Source",
                "playlistUrl" to "https://example.invalid/web.m3u8",
                "code" to pairingListener.session.code,
            ),
        )
        assertEquals(200, retryStatus)
        assertTrue(pairingListener.state.value is ListenerState.Received)
    }

    @Test
    fun `web post declaring an oversized body is rejected without consuming an attempt`() {
        val pairingListener = startedListener()
        val web = startedWeb(pairingListener)
        val declared = PairingWebFallback.MAX_BODY_BYTES + 1_000

        val (status, body) = httpRequest(
            web.boundPort,
            "POST /add HTTP/1.1\r\nHost: 127.0.0.1\r\n" +
                "Content-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: $declared\r\nConnection: close\r\n\r\n",
        )

        assertEquals(413, status)
        assertTrue(body.contains("body_too_large"))
        assertEquals(
            PairingWireConstants.MAX_FAILED_ATTEMPTS,
            waitingOf(pairingListener).attemptsRemaining,
        )
    }

    @Test
    fun `web wrong codes and bad pushes share one lockout counter`() {
        val pairingListener = startedListener()
        val web = startedWeb(pairingListener)
        val keyResp = keyResponse(pairingListener.boundPort)
        val wrong = wrongCodeFor(pairingListener.session.code)

        repeat(PairingWireConstants.MAX_FAILED_ATTEMPTS - 1) {
            val (status, _) = postForm(
                web.boundPort,
                mapOf(
                    "label" to "Web Source",
                    "playlistUrl" to "https://example.invalid/web.m3u8",
                    "code" to wrong,
                ),
            )
            assertEquals(401, status)
        }
        assertEquals(1, waitingOf(pairingListener).attemptsRemaining)

        val status = pushStatus(
            pairingListener.boundPort,
            tamperedPush(keyResp, pairingListener.session.code),
        )
        assertEquals(PairingStatus.LOCKED, status)
        assertEquals(ListenerState.Locked, pairingListener.state.value)
    }

    companion object {
        private const val CLIENT_TIMEOUT_MS: Int = 5_000
        private const val STATE_TIMEOUT_MS: Long = 5_000L
        private const val SHORT_READ_TIMEOUT_MS: Int = 300
    }
}
