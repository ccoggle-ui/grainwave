// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.math.BigInteger
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.Principal
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser

class SourcePreflightTest {

    // ---------- preflight taxonomy (fake fetcher) ----------

    @Test
    fun `401 maps to AuthRejected`() = runTest {
        val fetcher = FakeFetcher { _, _ -> FetchResponse(401, stream(""), "https://example.com/list.m3u") }
        val result = SourcePreflight.probe(config(), fetcher)
        assertEquals(PreflightResult.AuthRejected(401), result)
    }

    @Test
    fun `garbage body maps to MalformedOrEmpty`() = runTest {
        val fetcher = FakeFetcher { _, _ -> FetchResponse(200, stream("not a playlist\nhello\n"), "https://example.com/list.m3u") }
        assertEquals(PreflightResult.MalformedOrEmpty, SourcePreflight.probe(config(), fetcher))
    }

    @Test
    fun `stream over 50MB maps to TooLarge with byte hint`() = runTest {
        val total = M3uParser.MAX_PLAYLIST_BYTES + 16_384L
        val fetcher = FakeFetcher { _, _ -> FetchResponse(200, CommentStream(total), "https://example.com/list.m3u") }
        val result = SourcePreflight.probe(config(), fetcher)
        val tooLarge = result as PreflightResult.TooLarge
        assertTrue(tooLarge.totalBytesHint > M3uParser.MAX_PLAYLIST_BYTES)
    }

    @Test
    fun `https to http final URL maps to DowngradeBlocked with redacted urls`() = runTest {
        val playlist = validPlaylist()
        val fetcher =
            FakeFetcher { _, _ ->
                FetchResponse(
                    200,
                    stream(playlist),
                    "http://user:s3cret@127.0.0.1/list.m3u8?token=abc123",
                )
            }
        val result = SourcePreflight.probe(config(playlistUrl = "https://example.com/list.m3u8"), fetcher)
        assertEquals(
            PreflightResult.DowngradeBlocked(
                fromUrl = "https://example.com/list.m3u8",
                toUrl = "http://127.0.0.1/list.m3u8?token=***",
            ),
            result,
        )
        val blocked = result as PreflightResult.DowngradeBlocked
        assertFalse(blocked.toUrl.contains("s3cret"))
        assertFalse(blocked.toUrl.contains("abc123"))
    }

    @Test
    fun `valid 3-channel playlist maps to Ok with groups`() = runTest {
        val fetcher = FakeFetcher { _, _ -> FetchResponse(200, stream(validPlaylist()), "https://example.com/list.m3u") }
        val result = SourcePreflight.probe(config(), fetcher)
        assertEquals(
            PreflightResult.Ok(channelCount = 3, groupTitles = listOf("News", "Sports"), epgWarning = null, isCleartext = false),
            result,
        )
    }

    @Test
    fun `ungrouped channel maps blank group to Uncategorized never empty`() = runTest {
        val playlist =
            """
            #EXTM3U
            #EXTINF:-1 group-title="News",Channel One
            https://stream.example/one.m3u8
            #EXTINF:-1,Channel Two
            https://stream.example/two.m3u8
            """.trimIndent() + "\n"
        val fetcher =
            object : SourceFetcher {
                override suspend fun open(
                    url: String,
                    headers: Map<String, String>,
                ): FetchResponse = FetchResponse(200, stream(playlist), "https://example.com/list.m3u")
            }
        val result = SourcePreflight.probe(config(), fetcher) as PreflightResult.Ok
        assertEquals(2, result.channelCount)
        assertEquals(listOf("News", "Uncategorized"), result.groupTitles)
        assertFalse(result.groupTitles.contains(""))
    }

    @Test
    fun `http playlist maps to Ok with cleartext flag`() = runTest {
        val fetcher = FakeFetcher { _, _ -> FetchResponse(200, stream(validPlaylist()), "http://192.168.1.20/list.m3u") }
        val result =
            SourcePreflight.probe(config(playlistUrl = "http://192.168.1.20/list.m3u"), fetcher) as PreflightResult.Ok
        assertTrue(result.isCleartext)
        assertEquals(3, result.channelCount)
    }

    @Test
    fun `ftp scheme maps to UnsupportedScheme without fetching`() = runTest {
        val fetcher = FakeFetcher { _, _ -> error("fetcher must not be called") }
        val result =
            SourcePreflight.probe(config(playlistUrl = "ftp://user:pass@example.com/list.m3u"), fetcher)
        assertEquals(PreflightResult.UnsupportedScheme("ftp://example.com/list.m3u"), result)
        assertEquals(0, fetcher.calls)
    }

    @Test
    fun `dns failure maps to Unreachable DNS`() = runTest {
        val fetcher = FakeFetcher { _, _ -> throw UnknownHostException("no such host") }
        assertEquals(
            PreflightResult.Unreachable(UnreachableKind.DNS),
            SourcePreflight.probe(config(), fetcher),
        )
    }

    @Test
    fun `timeout failure maps to Unreachable TIMEOUT`() = runTest {
        val fetcher = FakeFetcher { _, _ -> throw SocketTimeoutException("connect timed out") }
        assertEquals(
            PreflightResult.Unreachable(UnreachableKind.TIMEOUT),
            SourcePreflight.probe(config(), fetcher),
        )
    }

    @Test
    fun `connect failure maps to Unreachable CONNECT`() = runTest {
        val fetcher = FakeFetcher { _, _ -> throw ConnectException("connection refused") }
        assertEquals(
            PreflightResult.Unreachable(UnreachableKind.CONNECT),
            SourcePreflight.probe(config(), fetcher),
        )
    }

    @Test
    fun `tls fingerprint failure maps to TlsWarning`() = runTest {
        val fingerprint = "ab".repeat(32)
        val fetcher =
            FakeFetcher { _, _ ->
                val handshake = SSLHandshakeException("certificate validation failed")
                handshake.initCause(CertificateFingerprintException(fingerprint))
                throw handshake
            }
        assertEquals(
            PreflightResult.TlsWarning(fingerprint),
            SourcePreflight.probe(config(), fetcher),
        )
    }

    @Test
    fun `only whitelisted headers reach the fetcher`() = runTest {
        val fetcher = FakeFetcher { _, _ -> FetchResponse(200, stream(validPlaylist()), "https://example.com/list.m3u") }
        val cfg =
            config(headers = mapOf("User-Agent" to "Grainwave/1.0", "Authorization" to "Bearer secret-token"))
        SourcePreflight.probe(cfg, fetcher, credentials = mapOf("Origin" to "https://origin.example", "Cookie" to "session=abc"))
        assertEquals(
            mapOf("Origin" to "https://origin.example", "User-Agent" to "Grainwave/1.0"),
            fetcher.capturedHeaders,
        )
    }

    @Test
    fun `epg connect failure is a non-blocking warning on Ok`() = runTest {
        val fetcher =
            FakeFetcher { url, _ ->
                if (url.contains("epg")) {
                    throw ConnectException("connection refused")
                }
                FetchResponse(200, stream(validPlaylist()), "https://example.com/list.m3u")
            }
        val cfg = config(epgUrl = "https://example.com/epg.xml")
        val result = SourcePreflight.probe(cfg, fetcher) as PreflightResult.Ok
        assertEquals(3, result.channelCount)
        assertEquals("EPG unreachable (connect)", result.epgWarning)
    }

    @Test
    fun `valid epg probe produces no warning`() = runTest {
        val fetcher =
            FakeFetcher { url, _ ->
                if (url.contains("epg")) {
                    FetchResponse(200, stream(VALID_EPG), url)
                } else {
                    FetchResponse(200, stream(validPlaylist()), "https://example.com/list.m3u")
                }
            }
        val cfg = config(epgUrl = "https://example.com/epg.xml")
        val result =
            SourcePreflight.probe(cfg, fetcher, epgParser = XmltvParser { KXmlParser() }) as PreflightResult.Ok
        assertNull(result.epgWarning)
        assertEquals(3, result.channelCount)
    }

    // ---------- RedirectPolicy ----------

    @Test
    fun `redirect policy table`() {
        assertEquals(RedirectDecision.ALLOW, RedirectPolicy.decide("http://a.example/x", "http://b.example/y", 1))
        assertEquals(RedirectDecision.ALLOW, RedirectPolicy.decide("https://a.example/x", "https://b.example/y", 5))
        assertEquals(
            RedirectDecision.BLOCK_DOWNGRADE,
            RedirectPolicy.decide("https://a.example/x", "http://b.example/y", 1),
        )
        assertEquals(
            RedirectDecision.BLOCK_TOO_MANY_HOPS,
            RedirectPolicy.decide("https://a.example/x", "https://b.example/y", 6),
        )
        assertEquals(
            RedirectDecision.BLOCK_UNSUPPORTED_SCHEME,
            RedirectPolicy.decide("https://a.example/x", "ftp://b.example/y", 1),
        )
    }

    // ---------- redirect interceptor (fake chain) ----------

    @Test
    fun `interceptor enforces the 5 hop cap`() {
        val chain =
            FakeChain(Request.Builder().url("https://example.com/start").build()) { request, _ ->
                fakeResponse(request, 302, location = "https://example.com/hop")
            }
        assertThrows(TooManyRedirectsException::class.java) {
            RedirectPolicyInterceptor().intercept(chain)
        }
        // initial request + 5 followed redirects; the 6th redirect is blocked
        assertEquals(6, chain.capturedRequests.size)
    }

    @Test
    fun `interceptor blocks downgrade with redacted exception`() {
        val chain =
            FakeChain(Request.Builder().url("https://example.com/start").build()) { request, _ ->
                fakeResponse(request, 302, location = "http://user:s3cret@example.com/next?token=abc123")
            }
        val failure =
            assertThrows(DowngradeBlockedException::class.java) {
                RedirectPolicyInterceptor().intercept(chain)
            }
        assertEquals("https://example.com/start", failure.fromUrl)
        assertEquals("http://example.com/next?token=***", failure.toUrl)
        assertFalse(failure.message.orEmpty().contains("s3cret"))
        assertFalse(failure.message.orEmpty().contains("abc123"))
    }

    @Test
    fun `interceptor rewrite keeps only whitelisted headers`() {
        val initial =
            Request.Builder()
                .url("https://example.com/start")
                .header("Authorization", "Bearer secret-token")
                .header("Cookie", "session=abc")
                .header("User-Agent", "Grainwave/1.0")
                .header("Referer", "https://ref.example/")
                .build()
        val chain =
            FakeChain(initial) { request, index ->
                if (index == 1) {
                    fakeResponse(request, 302, location = "https://example.com/final")
                } else {
                    fakeResponse(request, 200)
                }
            }
        val response = RedirectPolicyInterceptor().intercept(chain)
        assertEquals(200, response.code)
        val followed = chain.capturedRequests[1]
        assertEquals("https://example.com/final", followed.url.toString())
        assertNull(followed.header("Authorization"))
        assertNull(followed.header("Cookie"))
        assertEquals("Grainwave/1.0", followed.header("User-Agent"))
        assertEquals("https://ref.example/", followed.header("Referer"))
        response.close()
    }

    // ---------- pinned TLS ----------

    @Test
    fun `fingerprint helper matches independent sha256 hex`() {
        val encoded = "fake-der-bytes".toByteArray(Charsets.UTF_8)
        assertEquals(hexOf(encoded), PinnedLeafTrustManager.sha256Fingerprint(FakeCertificate(encoded)))
        assertEquals(hexOf(encoded), PinnedLeafTrustManager.sha256Fingerprint(encoded))
    }

    @Test
    fun `pin match accepts the leaf`() {
        val encoded = "pinned-der".toByteArray(Charsets.UTF_8)
        val colonPin = hexOf(encoded).chunked(2).joinToString(":").uppercase()
        val trustManager = PinnedLeafTrustManager(colonPin)
        trustManager.checkServerTrusted(arrayOf(FakeCertificate(encoded)), "RSA")
    }

    @Test
    fun `pin mismatch rejects the leaf and carries its fingerprint`() {
        val encoded = "pinned-der".toByteArray(Charsets.UTF_8)
        val otherPin = hexOf("other-der".toByteArray(Charsets.UTF_8))
        val trustManager = PinnedLeafTrustManager(otherPin)
        val failure =
            assertThrows(CertificateFingerprintException::class.java) {
                trustManager.checkServerTrusted(arrayOf(FakeCertificate(encoded)), "RSA")
            }
        assertEquals(hexOf(encoded), failure.fingerprintSha256)
    }

    // ---------- client cache / settings ----------

    @Test
    fun `clientFor caches by source and pin and disables auto redirects`() {
        val cfg = config(id = "cache-a", tlsPinSha256 = "aa".repeat(32))
        val first = SourceHttpClients.clientFor(cfg)
        val second = SourceHttpClients.clientFor(cfg)
        assertSame(first, second)
        assertFalse(first.followRedirects)
        assertFalse(first.followSslRedirects)
        assertEquals(5_000, first.connectTimeoutMillis)
        assertEquals(10_000, first.readTimeoutMillis)

        val otherPin = SourceHttpClients.clientFor(config(id = "cache-a", tlsPinSha256 = "bb".repeat(32)))
        assertNotSame(first, otherPin)
        val otherSource = SourceHttpClients.clientFor(config(id = "cache-b", tlsPinSha256 = "aa".repeat(32)))
        assertNotSame(first, otherSource)
    }

    // ---------- fixtures ----------

    private fun config(
        id: String = "probe-source",
        playlistUrl: String? = "https://example.com/list.m3u",
        epgUrl: String? = null,
        tlsPinSha256: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): SourceConfig =
        SourceConfig(
            id = SourceId(id),
            kind = SourceKind.M3U,
            label = "Test source",
            playlistUrl = playlistUrl,
            epgUrl = epgUrl,
            credentialRef = null,
            enabled = true,
            headers = headers,
            hideAdultGroups = false,
            tlsPinSha256 = tlsPinSha256,
            lastRefreshMs = null,
            channelCount = 0,
            createdAtMs = 0L,
        )

    private fun validPlaylist(): String =
        """
        #EXTM3U
        #EXTINF:-1 group-title="News",Channel One
        https://stream.example/one.m3u8
        #EXTINF:-1 group-title="Sports",Channel Two
        https://stream.example/two.m3u8
        #EXTINF:-1 group-title="News",Channel Three
        https://stream.example/three.m3u8
        """.trimIndent() + "\n"

    private fun stream(text: String): ByteArrayInputStream = ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))

    private fun fakeResponse(
        request: Request,
        code: Int,
        location: String? = null,
    ): Response {
        val builder =
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Found")
                .body("".toResponseBody(null))
        if (location != null) builder.header("Location", location)
        return builder.build()
    }

    private fun hexOf(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeFetcher(
        private val handler: suspend (String, Map<String, String>) -> FetchResponse,
    ) : SourceFetcher {
        var calls: Int = 0
            private set
        var capturedHeaders: Map<String, String>? = null
            private set

        override suspend fun open(
            url: String,
            headers: Map<String, String>,
        ): FetchResponse {
            calls++
            capturedHeaders = headers
            return handler(url, headers)
        }
    }

    /** Endless `#`-comment lines, generated on the fly (no big allocation). */
    private class CommentStream(
        private val totalBytes: Long,
    ) : InputStream() {
        private var delivered: Long = 0
        private val chunk: ByteArray = ByteArray(8_192) { index -> if (index == 8_191) '\n'.code.toByte() else '#'.code.toByte() }
        private var offsetInChunk: Int = 0

        override fun read(): Int {
            if (delivered >= totalBytes) return -1
            val value = chunk[offsetInChunk].toInt() and 0xff
            offsetInChunk = (offsetInChunk + 1) % chunk.size
            delivered++
            return value
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (delivered >= totalBytes || length == 0) return if (delivered >= totalBytes) -1 else 0
            val count = minOf(length.toLong(), (chunk.size - offsetInChunk).toLong(), totalBytes - delivered).toInt()
            System.arraycopy(chunk, offsetInChunk, buffer, offset, count)
            offsetInChunk = (offsetInChunk + count) % chunk.size
            delivered += count
            return count
        }
    }

    private class FakeChain(
        private val initialRequest: Request,
        private val responder: (Request, Int) -> Response,
    ) : Interceptor.Chain {
        val capturedRequests: MutableList<Request> = mutableListOf()

        override fun request(): Request = initialRequest

        override fun proceed(request: Request): Response {
            capturedRequests.add(request)
            return responder(request, capturedRequests.size)
        }

        override fun connection(): Connection? = null

        override fun call(): Call = throw UnsupportedOperationException()

        override fun connectTimeoutMillis(): Int = 0

        override fun readTimeoutMillis(): Int = 0

        override fun writeTimeoutMillis(): Int = 0

        override fun withConnectTimeout(
            timeout: Int,
            unit: java.util.concurrent.TimeUnit,
        ): Interceptor.Chain = this

        override fun withReadTimeout(
            timeout: Int,
            unit: java.util.concurrent.TimeUnit,
        ): Interceptor.Chain = this

        override fun withWriteTimeout(
            timeout: Int,
            unit: java.util.concurrent.TimeUnit,
        ): Interceptor.Chain = this
    }

    @Suppress("OVERRIDE_DEPRECATION")
    private class FakeCertificate(
        private val encoded: ByteArray,
    ) : X509Certificate() {
        override fun getEncoded(): ByteArray = encoded.copyOf()

        override fun checkValidity() = Unit

        override fun checkValidity(date: Date) = Unit

        override fun getVersion(): Int = 3

        override fun getSerialNumber(): BigInteger = BigInteger.ONE

        override fun getIssuerDN(): Principal = Principal { "CN=fake" }

        override fun getSubjectDN(): Principal = Principal { "CN=fake" }

        override fun getNotBefore(): Date = Date(0)

        override fun getNotAfter(): Date = Date(Long.MAX_VALUE)

        override fun getTBSCertificate(): ByteArray = encoded.copyOf()

        override fun getSignature(): ByteArray = ByteArray(0)

        override fun getSigAlgName(): String = "SHA256withRSA"

        override fun getSigAlgOID(): String = "1.2.840.113549.1.1.11"

        override fun getSigAlgParams(): ByteArray? = null

        override fun getIssuerUniqueID(): BooleanArray? = null

        override fun getSubjectUniqueID(): BooleanArray? = null

        override fun getKeyUsage(): BooleanArray? = null

        override fun getBasicConstraints(): Int = -1

        override fun hasUnsupportedCriticalExtension(): Boolean = false

        override fun getCriticalExtensionOIDs(): MutableSet<String>? = null

        override fun getNonCriticalExtensionOIDs(): MutableSet<String>? = null

        override fun getExtensionValue(oid: String): ByteArray? = null

        override fun getSubjectAlternativeNames(): MutableCollection<MutableList<*>>? = null

        override fun getIssuerAlternativeNames(): MutableCollection<MutableList<*>>? = null

        override fun verify(key: PublicKey) = Unit

        override fun verify(
            key: PublicKey,
            sigProvider: String,
        ) = Unit

        override fun getPublicKey(): PublicKey = throw UnsupportedOperationException()

        override fun toString(): String = "FakeCertificate"
    }

    private companion object {
        val VALID_EPG: String =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="one"><display-name>Channel One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="one">
                <title>News</title>
              </programme>
            </tv>
            """.trimIndent()
    }
}
