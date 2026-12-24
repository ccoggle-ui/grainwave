// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveLocalIdEntity
import app.grainwave.livetv.security.CredentialVault
import app.grainwave.livetv.source.CertificateFingerprintException
import app.grainwave.livetv.source.DowngradeBlockedException
import app.grainwave.livetv.source.PinnedLeafTrustManager
import app.grainwave.livetv.source.RedirectPolicyInterceptor
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceHttpClients
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.IOException
import java.math.BigInteger
import java.security.MessageDigest
import java.security.Principal
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Date
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Todo 13 acceptance: composite routing (positive → gateway, negative →
 * vault-resolved local URL, unknown negative ids never fall through), local
 * issuance retry bounded at 3 while the gateway policy default stays 5,
 * header whitelist and redirect/pin enforcement through the per-source
 * player client, and issued URLs never reaching a log line unredacted.
 *
 * F2-B1: a local issue carries the per-source factory built for its resolved
 * config and credentials, and the controller hands that factory to the engine
 * (re-applying it on URL-reuse retries, resetting to the generic client for
 * gateway issues and recordings).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourcePlayerWiringTest {

    // ---------- composite routing ----------

    @Test
    fun `positive and zero ids route to the gateway only`() = runTest {
        val gateway = FakeGatewaySource()
        val lookup = FakeLocalStreamLookup()
        val vault = FakeVault()
        val logs = mutableListOf<String>()
        val composite = composite(gateway, lookup, vault, logs)

        gateway.results += LiveStreamIssue.Issued("https://gateway.test/stream/7.ts")
        gateway.results += LiveStreamIssue.Rejected(429, "user_limit_reached")
        gateway.results += LiveStreamIssue.TransportFailed

        assertEquals(LiveStreamIssue.Issued("https://gateway.test/stream/7.ts"), composite.issue(7))
        assertEquals(
            LiveStreamIssue.Rejected(429, "user_limit_reached"),
            composite.issue(7),
        )
        assertEquals(LiveStreamIssue.TransportFailed, composite.issue(0))

        assertEquals(listOf(7, 7, 0), gateway.requested)
        assertEquals(0, lookup.totalCalls())
        assertEquals(0, vault.getCalls)
        assertTrue(logs.isEmpty())
    }

    @Test
    fun `negative m3u id issues the stored streamRef verbatim without the vault`() = runTest {
        val gateway = FakeGatewaySource()
        val lookup = FakeLocalStreamLookup()
        val vault = FakeVault()
        val logs = mutableListOf<String>()
        val composite = composite(gateway, lookup, vault, logs)

        val issue = composite.issue(-42)

        val issued = issue as LiveStreamIssue.Issued
        assertEquals(M3U_STREAM_REF, issued.url)
        assertNotNull(issued.dataSourceFactory)
        assertTrue(gateway.requested.isEmpty())
        assertEquals("src:src1", lookup.lastScope)
        assertEquals("-42", lookup.lastChannelId)
        // An absolute streamRef needs no credentials, so the vault is untouched.
        assertEquals(0, vault.getCalls)
        // The issued URL is a credential: the log line carries only its redacted form.
        val joinedLogs = logs.joinToString("\n")
        assertFalse(joinedLogs.contains("s3cret"))
        assertFalse(joinedLogs.contains("abc123"))
        assertTrue(joinedLogs.contains("token=***"))
    }

    @Test
    fun `unknown negative id is rejected and never falls through to the gateway`() = runTest {
        val gateway = FakeGatewaySource()
        val lookup = FakeLocalStreamLookup().apply { mappingResult = null }
        val delay = FakeDelay()
        val composite = composite(gateway, lookup, FakeVault(), mutableListOf(), delay)

        val issue = composite.issue(-999)

        assertEquals(
            LiveStreamIssue.Rejected(404, CompositeLiveStreamSource.LOCAL_CHANNEL_NOT_FOUND),
            issue,
        )
        assertEquals(1, lookup.findByLocalIdCalls)
        assertEquals(0, lookup.findChannelCalls)
        assertTrue(delay.recorded.isEmpty())
        assertTrue(gateway.requested.isEmpty())
    }

    @Test
    fun `negative id while the gateway source is active is rejected without a lookup`() = runTest {
        val gateway = FakeGatewaySource()
        val lookup = FakeLocalStreamLookup().apply { activeSourceIdValue = "gateway" }
        val composite = composite(gateway, lookup, FakeVault(), mutableListOf())

        val issue = composite.issue(-42)

        assertEquals(
            LiveStreamIssue.Rejected(404, CompositeLiveStreamSource.LOCAL_CHANNEL_NOT_FOUND),
            issue,
        )
        assertEquals(0, lookup.findByLocalIdCalls)
        assertTrue(gateway.requested.isEmpty())
    }

    @Test
    fun `a local id belonging to another source is unknown for the active source`() = runTest {
        val gateway = FakeGatewaySource()
        val lookup =
            FakeLocalStreamLookup().apply {
                mappingResult = LiveLocalIdEntity(sourceId = "other-source", externalId = "ext-9", localId = -42)
            }
        val composite = composite(gateway, lookup, FakeVault(), mutableListOf())

        val issue = composite.issue(-42)

        assertEquals(
            LiveStreamIssue.Rejected(404, CompositeLiveStreamSource.LOCAL_CHANNEL_NOT_FOUND),
            issue,
        )
        assertEquals(0, lookup.findChannelCalls)
        assertTrue(gateway.requested.isEmpty())
    }

    @Test
    fun `missing channel row, missing source config, disabled source and blank streamRef are typed rejections`() =
        runTest {
            val gateway = FakeGatewaySource()

            val missingChannel =
                FakeLocalStreamLookup().apply { channelResult = null }
            assertEquals(
                LiveStreamIssue.Rejected(404, CompositeLiveStreamSource.LOCAL_CHANNEL_NOT_FOUND),
                composite(gateway, missingChannel, FakeVault(), mutableListOf()).issue(-42),
            )

            val missingConfig = FakeLocalStreamLookup().apply { configResult = null }
            assertEquals(
                LiveStreamIssue.Rejected(404, CompositeLiveStreamSource.LOCAL_SOURCE_NOT_FOUND),
                composite(gateway, missingConfig, FakeVault(), mutableListOf()).issue(-42),
            )

            val disabled =
                FakeLocalStreamLookup().apply { configResult = config(enabled = false) }
            assertEquals(
                LiveStreamIssue.Rejected(403, CompositeLiveStreamSource.LOCAL_SOURCE_DISABLED),
                composite(gateway, disabled, FakeVault(), mutableListOf()).issue(-42),
            )

            val blankRef =
                FakeLocalStreamLookup().apply { channelResult = channel(streamRef = "  ", externalId = "ext-1") }
            assertEquals(
                LiveStreamIssue.Rejected(422, CompositeLiveStreamSource.LOCAL_STREAM_REF_INVALID),
                composite(gateway, blankRef, FakeVault(), mutableListOf()).issue(-42),
            )

            assertTrue(gateway.requested.isEmpty())
        }

    // ---------- retry bounds ----------

    @Test
    fun `transient local failures retry with backoff and then succeed`() = runTest {
        val gateway = FakeGatewaySource()
        val lookup = FakeLocalStreamLookup().apply { failuresRemaining = 2 }
        val delay = FakeDelay()
        val composite = composite(gateway, lookup, FakeVault(), mutableListOf(), delay)

        val issue = composite.issue(-42)

        val issued = issue as LiveStreamIssue.Issued
        assertEquals(M3U_STREAM_REF, issued.url)
        assertNotNull(issued.dataSourceFactory)
        assertEquals(3, lookup.findByLocalIdCalls)
        assertEquals(CompositeLiveStreamSource.LOCAL_RETRY_BACKOFF_MS, delay.recorded)
        assertTrue(gateway.requested.isEmpty())
    }

    @Test
    fun `local issuance stops at three attempts while the gateway policy default stays five`() = runTest {
        val gateway = FakeGatewaySource()
        val lookup = FakeLocalStreamLookup().apply { failuresRemaining = Int.MAX_VALUE }
        val delay = FakeDelay()
        val logs = mutableListOf<String>()
        val composite = composite(gateway, lookup, FakeVault(), logs, delay)

        assertEquals(LiveStreamIssue.TransportFailed, composite.issue(-42))
        // Failure logs carry only the exception's simple name, never its URL-bearing message.
        assertFalse(logs.joinToString("\n").contains("s3cret"))

        assertEquals(CompositeLiveStreamSource.MAX_LOCAL_ATTEMPTS, lookup.findByLocalIdCalls)
        assertEquals(3, CompositeLiveStreamSource.MAX_LOCAL_ATTEMPTS)
        assertEquals(listOf(250L, 500L), delay.recorded)
        assertTrue(gateway.requested.isEmpty())
        // The gateway path keeps LiveRetryPolicy's default budget, untouched.
        assertEquals(5, LiveRetryPolicy().maxUrlRefreshes)
    }

    @Test
    fun `a gateway transport failure passes through in exactly one call`() = runTest {
        val gateway = FakeGatewaySource(LiveStreamIssue.TransportFailed)
        val lookup = FakeLocalStreamLookup()
        val delay = FakeDelay()
        val composite = composite(gateway, lookup, FakeVault(), mutableListOf(), delay)

        assertEquals(LiveStreamIssue.TransportFailed, composite.issue(11))

        assertEquals(listOf(11), gateway.requested)
        assertEquals(0, lookup.totalCalls())
        assertTrue(delay.recorded.isEmpty())
    }

    // ---------- per-source player client (factory path) ----------

    @Test
    fun `player client sends only whitelisted headers and drops authorization and cookie`() {
        val transport = FakeTransport { request, _ -> fakeResponse(request, 200) }
        val cfg =
            config(
                id = "wiring-whitelist",
                headers =
                    mapOf(
                        "user-agent" to "config-agent/2.0",
                        "ORIGIN" to "https://config.example",
                        "X-Drop-Me" to "dropped",
                        "Cookie" to "config-cookie",
                    ),
            )
        val credentials =
            mapOf(
                "authorization" to "Bearer credential-secret",
                "USER-AGENT" to "credential-agent/1.0",
                "referer" to "https://referrer.example/",
                "Origin" to "https://credential.example",
                "cookie" to "session=credential-secret",
            )
        val client = transportBackedPlayerClient(cfg, credentials, transport)
        val request =
            Request.Builder()
                .url("https://stream.example/live/channel.ts")
                .header("Authorization", "Bearer request-secret")
                .header("Cookie", "request-cookie")
                .header("Range", "bytes=0-1023")
                .build()

        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
        }

        val forwarded = transport.captured.single()
        assertNull(forwarded.header("Authorization"))
        assertNull(forwarded.header("Cookie"))
        assertNull(forwarded.header("X-Drop-Me"))
        // Config headers win over credential headers per canonical name.
        assertEquals("config-agent/2.0", forwarded.header("User-Agent"))
        assertEquals("https://referrer.example/", forwarded.header("Referer"))
        assertEquals("https://config.example", forwarded.header("Origin"))
        // Media3's own transport header survives: the whitelist adds, it does not strip.
        assertEquals("bytes=0-1023", forwarded.header("Range"))
    }

    @Test
    fun `https to http downgrade is rejected through the factory client path`() {
        val transport =
            FakeTransport { request, _ ->
                fakeResponse(request, 302, location = "http://user:s3cret@stream.example/next?token=abc123")
            }
        val cfg = config(id = "wiring-downgrade")
        val client = transportBackedPlayerClient(cfg, emptyMap(), transport)
        val request = Request.Builder().url("https://stream.example/start.ts").build()

        val failure =
            assertThrows(DowngradeBlockedException::class.java) {
                client.newCall(request).execute()
            }

        assertEquals("https://stream.example/start.ts", failure.fromUrl)
        assertEquals("http://stream.example/next?token=***", failure.toUrl)
        assertFalse(failure.message.orEmpty().contains("s3cret"))
        assertFalse(failure.message.orEmpty().contains("abc123"))
        // The downgrade target was never requested.
        assertEquals(1, transport.captured.size)
    }

    @Test
    fun `https redirect is followed once through the factory client path`() {
        val transport =
            FakeTransport { request, index ->
                if (index == 1) {
                    fakeResponse(request, 302, location = "https://stream.example/final.ts")
                } else {
                    fakeResponse(request, 200)
                }
            }
        val cfg = config(id = "wiring-redirect")
        val client = transportBackedPlayerClient(cfg, emptyMap(), transport)
        val request =
            Request.Builder()
                .url("https://stream.example/start.ts")
                .header("Authorization", "Bearer request-secret")
                .build()

        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
        }

        assertEquals(2, transport.captured.size)
        assertEquals("https://stream.example/final.ts", transport.captured[1].url.toString())
        assertNull(transport.captured[1].header("Authorization"))
    }

    @Test
    fun `player client carries the shared pinned client settings and factory type`() {
        val pin = "aa".repeat(32)
        val cfg = config(id = "wiring-pin", tlsPinSha256 = pin)
        val client =
            SourceDataSourceFactory.playerClientFor(cfg, emptyMap(), SourceHttpClients.clientFor(cfg))

        assertEquals(5_000, client.connectTimeoutMillis)
        assertEquals(15_000, client.readTimeoutMillis)
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertTrue(client.interceptors.any { it is RedirectPolicyInterceptor })
        assertTrue(client.interceptors.any { it is SourceHeaderWhitelistInterceptor })
        // Derived from the fetcher's client: the same pinned trust manager instance
        // is shared (public x509TrustManager accessor; no reflection on OkHttp fields).
        assertSame(SourceHttpClients.clientFor(cfg).x509TrustManager, client.x509TrustManager)
        assertTrue(client.x509TrustManager is PinnedLeafTrustManager)
        assertNotNull(SourceDataSourceFactory.factoryFor(cfg, emptyMap()))
        assertTrue(SourceDataSourceFactory.factoryFor(cfg, emptyMap()) is HttpDataSource.Factory)
        assertTrue(SourceDataSourceFactory.factoryFor(cfg, emptyMap()) is OkHttpDataSource.Factory)

        // The pin that client enforces rejects a non-matching leaf.
        val encoded = "presented-leaf-der".toByteArray(Charsets.UTF_8)
        val trustManager = PinnedLeafTrustManager(PinnedLeafTrustManager.normalizePin(pin))
        val failure =
            assertThrows(CertificateFingerprintException::class.java) {
                trustManager.checkServerTrusted(arrayOf(FakeCertificate(encoded)), "RSA")
            }
        assertEquals(sha256Hex(encoded), failure.fingerprintSha256)
    }

    // ---------- issued factory handed to the engine (F2-B1 wiring) ----------

    @Test
    fun `local issue is tagged with the factory built for its source config and credentials`() = runTest {
        val pin = "aa".repeat(32)
        val credentials = mapOf("User-Agent" to "vault-agent/1.0", "password" to "s3cret-pass")
        val vault = FakeVault(mapOf("src1-creds" to credentials))
        val lookup =
            FakeLocalStreamLookup().apply {
                configResult = config(id = "src1", credentialRef = "src1-creds", tlsPinSha256 = pin)
            }
        val built = mutableListOf<Pair<SourceConfig, Map<String, String>>>()
        val composite =
            composite(
                FakeGatewaySource(),
                lookup,
                vault,
                mutableListOf(),
                factoryBuilder = { cfg, creds ->
                    built += cfg to creds
                    SENTINEL_FACTORY
                },
            )

        val issued = composite.issue(-42) as LiveStreamIssue.Issued

        assertEquals(M3U_STREAM_REF, issued.url)
        assertSame(SENTINEL_FACTORY, issued.dataSourceFactory)
        assertEquals(1, built.size)
        assertEquals("src1", built.single().first.id.value)
        assertEquals(pin, built.single().first.tlsPinSha256)
        assertEquals(credentials, built.single().second)
        assertEquals(1, vault.getCalls)
    }

    @Test
    fun `controller hands the local factory to the engine, reuses it on retry and resets for gateway and recordings`() =
        runTest {
            val gateway = FakeGatewaySource()
            val lookup = FakeLocalStreamLookup()
            val builds = mutableListOf<SourceConfig>()
            val composite =
                composite(
                    gateway,
                    lookup,
                    FakeVault(),
                    mutableListOf(),
                    factoryBuilder = { cfg, _ ->
                        builds += cfg
                        SENTINEL_FACTORY
                    },
                )
            val engine = WiringRecordingEngine()
            val delay = FakeDelay()
            val job = Job()
            val scope = CoroutineScope(job + UnconfinedTestDispatcher(testScheduler))
            val controller =
                LivePlayerController(
                    streamSource = composite,
                    engine = engine,
                    scope = scope,
                    profileGate = FakeLiveTvProfileGate(),
                    clock = object : LiveClock {
                        override fun elapsedMs(): Long = 0L
                    },
                    delay = delay,
                )
            try {
                controller.tune(LiveChannel(-42))

                assertEquals(listOf(M3U_STREAM_REF), engine.prepared)
                assertEquals(listOf<HttpDataSource.Factory?>(SENTINEL_FACTORY), engine.factoryAtPrepare)
                assertEquals(1, builds.size)

                // A 503 retry reuses the URL without re-issuing: the same
                // per-source factory must be re-applied before re-preparing.
                engine.error(LiveFailure(LiveFailureKind.UNAVAILABLE, retryAfterMs = 0L))

                assertEquals(listOf(0L), delay.recorded)
                assertEquals(2, engine.prepared.size)
                assertEquals(
                    listOf<HttpDataSource.Factory?>(SENTINEL_FACTORY, SENTINEL_FACTORY),
                    engine.factoryAtPrepare,
                )
                assertEquals(1, lookup.findByLocalIdCalls)

                // Zapping to a gateway channel in the same controller restores
                // the generic client (null factory) and builds no per-source one.
                controller.tune(LiveChannel(7))

                assertEquals("https://gateway.test/stream/7.ts", engine.prepared.last())
                assertNull(engine.factoryAtPrepare.last())
                assertEquals(listOf(7), gateway.requested)
                assertEquals(1, builds.size)

                // Recordings are gateway relay URLs: generic client again.
                controller.playRecording(title = "Rec", url = "https://gateway.test/rec/1", hls = true)

                assertNull(engine.factoryAtPrepare.last())
            } finally {
                job.cancel()
            }
        }

    // ---------- fixtures ----------

    private fun composite(
        gateway: FakeGatewaySource,
        lookup: FakeLocalStreamLookup,
        vault: FakeVault,
        logs: MutableList<String>,
        delay: FakeDelay = FakeDelay(),
        factoryBuilder: (SourceConfig, Map<String, String>) -> HttpDataSource.Factory =
            { config, credentials -> SourceDataSourceFactory.factoryFor(config, credentials) },
    ): CompositeLiveStreamSource =
        CompositeLiveStreamSource(
            gateway = gateway,
            lookup = lookup,
            credentialVault = vault,
            delay = delay,
            logger = { logs += it },
            dataSourceFactoryBuilder = factoryBuilder,
        )

    private fun transportBackedPlayerClient(
        cfg: SourceConfig,
        credentials: Map<String, String>,
        transport: FakeTransport,
    ): OkHttpClient {
        // The fake goes LAST among the application interceptors, after the real
        // RedirectPolicyInterceptor and SourceHeaderWhitelistInterceptor: it answers
        // without calling chain.proceed(), so no DNS/connect ever happens (a network
        // interceptor would run only after connect, i.e. after real DNS).
        val playerClient =
            SourceDataSourceFactory.playerClientFor(cfg, credentials, SourceHttpClients.clientFor(cfg))
        return playerClient.newBuilder().addInterceptor(transport).build()
    }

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

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun config(
        id: String = "src1",
        kind: SourceKind = SourceKind.M3U,
        playlistUrl: String? = "https://example.com/list.m3u",
        credentialRef: String? = null,
        enabled: Boolean = true,
        tlsPinSha256: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): SourceConfig =
        SourceConfig(
            id = SourceId(id),
            kind = kind,
            label = "Test source",
            playlistUrl = playlistUrl,
            epgUrl = null,
            credentialRef = credentialRef,
            enabled = enabled,
            headers = headers,
            hideAdultGroups = false,
            tlsPinSha256 = tlsPinSha256,
            lastRefreshMs = null,
            channelCount = 1,
            createdAtMs = 0L,
        )

    private fun channel(
        streamRef: String?,
        externalId: String,
    ): LiveChannelEntity =
        LiveChannelEntity(
            scope = "src:src1",
            channelId = "-42",
            sortIndex = 0,
            number = null,
            name = "Local One",
            tvgId = null,
            groupId = 1,
            logoUrl = null,
            externalId = externalId,
            streamRef = streamRef,
        )

    private class FakeGatewaySource(
        vararg initialResults: LiveStreamIssue,
    ) : LiveStreamSource {
        val requested = mutableListOf<Int>()
        val results = ArrayDeque<LiveStreamIssue>().apply { addAll(initialResults.toList()) }

        override suspend fun issue(channelId: Int): LiveStreamIssue {
            requested += channelId
            return if (results.isEmpty()) {
                LiveStreamIssue.Issued("https://gateway.test/stream/$channelId.ts")
            } else {
                results.removeFirst()
            }
        }
    }

    private class FakeLocalStreamLookup : LocalStreamLookup {
        var activeSourceIdValue: String = "src1"
        var mappingResult: LiveLocalIdEntity? =
            LiveLocalIdEntity(sourceId = "src1", externalId = "ext-1", localId = -42)
        var channelResult: LiveChannelEntity? =
            LiveChannelEntity(
                scope = "src:src1",
                channelId = "-42",
                sortIndex = 0,
                number = null,
                name = "Local One",
                tvgId = null,
                groupId = 1,
                logoUrl = null,
                externalId = "ext-1",
                streamRef = M3U_STREAM_REF,
            )
        var configResult: SourceConfig? =
            SourceConfig(
                id = SourceId("src1"),
                kind = SourceKind.M3U,
                label = "Test source",
                playlistUrl = "https://example.com/list.m3u",
                epgUrl = null,
                credentialRef = null,
                enabled = true,
                headers = emptyMap(),
                hideAdultGroups = false,
                lastRefreshMs = null,
                channelCount = 1,
                createdAtMs = 0L,
            )

        /** Number of `findByLocalId` calls that throw before succeeding. */
        var failuresRemaining: Int = 0

        var activeCalls: Int = 0
        var findByLocalIdCalls: Int = 0
        var findChannelCalls: Int = 0
        var findSourceConfigCalls: Int = 0
        var lastScope: String? = null
        var lastChannelId: String? = null

        fun totalCalls(): Int = activeCalls + findByLocalIdCalls + findChannelCalls + findSourceConfigCalls

        override suspend fun activeSourceId(): String {
            activeCalls++
            return activeSourceIdValue
        }

        override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? {
            findByLocalIdCalls++
            if (failuresRemaining > 0) {
                failuresRemaining--
                // Deliberately URL-bearing: composite must never log exception messages.
                throw IllegalStateException("database unavailable for https://user:s3cret@db.example/list")
            }
            return mappingResult
        }

        override suspend fun findChannel(
            scope: String,
            channelId: String,
        ): LiveChannelEntity? {
            findChannelCalls++
            lastScope = scope
            lastChannelId = channelId
            return channelResult
        }

        override suspend fun findSourceConfig(sourceId: String): SourceConfig? {
            findSourceConfigCalls++
            return configResult
        }
    }

    private class FakeVault(
        private val entries: Map<String, Map<String, String>> = emptyMap(),
    ) : CredentialVault {
        var getCalls: Int = 0
        val requestedRefs = mutableListOf<String>()

        override suspend fun put(
            ref: String,
            values: Map<String, String>,
        ): Unit = Unit

        override suspend fun get(ref: String): Map<String, String>? {
            getCalls++
            requestedRefs += ref
            return entries[ref]
        }

        override suspend fun delete(ref: String): Unit = Unit
    }

    /** Records the factory in force at each prepare, so wiring tests can assert it. */
    private class WiringRecordingEngine : LivePlayerEngine {
        override val player: Player? = null

        val prepared = mutableListOf<String>()
        val factoryAtPrepare = mutableListOf<HttpDataSource.Factory?>()

        private var currentFactory: HttpDataSource.Factory? = null
        private var listener: LivePlayerEngine.Listener? = null

        override fun setDataSourceFactory(factory: HttpDataSource.Factory?) {
            currentFactory = factory
        }

        override fun prepare(url: String) {
            prepared += url
            factoryAtPrepare += currentFactory
        }

        override fun prepareRecording(
            url: String,
            hls: Boolean,
        ) {
            prepared += url
            factoryAtPrepare += currentFactory
        }

        override fun play() = Unit

        override fun stop() = Unit

        override fun clearMediaItems() = Unit

        override fun release() = Unit

        override fun addListener(listener: LivePlayerEngine.Listener) {
            this.listener = listener
        }

        override fun removeListener(listener: LivePlayerEngine.Listener) {
            if (this.listener === listener) this.listener = null
        }

        fun error(failure: LiveFailure) {
            listener?.onError(failure)
        }
    }

    /** Records waits without ever sleeping; retries under test stay instant. */
    private class FakeDelay : LiveDelay {
        val recorded = mutableListOf<Long>()

        override suspend fun await(ms: Long) {
            recorded += ms
        }
    }

    /**
     * Terminal application interceptor in test: captures each request and answers from
     * [responder] without proceeding, so the chain ends before any network/DNS.
     */
    private class FakeTransport(
        private val responder: (Request, Int) -> Response,
    ) : Interceptor {
        val captured = mutableListOf<Request>()

        override fun intercept(chain: Interceptor.Chain): Response {
            captured += chain.request()
            return responder(chain.request(), captured.size)
        }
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

        override fun getPublicKey(): PublicKey = throw IOException("fake certificate has no key")

        override fun toString(): String = "FakeCertificate"
    }

    private companion object {
        const val M3U_STREAM_REF: String = "https://user:s3cret@stream.example/live/one.m3u8?token=abc123"

        /** Identity marker for the factory a test's builder returns; never asked for a data source. */
        val SENTINEL_FACTORY: HttpDataSource.Factory =
            object : HttpDataSource.Factory {
                override fun createDataSource(): HttpDataSource = error("sentinel factory creates nothing")

                override fun setDefaultRequestProperties(
                    defaultRequestProperties: Map<String, String>,
                ): HttpDataSource.Factory = this
            }
    }
}
