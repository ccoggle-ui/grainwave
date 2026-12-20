// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — todo 15 caps this work to four named files; client cache, trust managers, redirect interceptor and production fetcher are one enforcement unit in this file.
package app.grainwave.livetv.source

import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * One fetched body. The caller owns [body] and must close it (closing it
 * releases the underlying HTTP response). [finalUrl] is the URL after all
 * followed redirects; it may contain secrets and must never be logged raw.
 */
data class FetchResponse(
    val status: Int,
    val body: InputStream,
    val finalUrl: String,
) {
    override fun toString(): String =
        "FetchResponse(status=$status, body=${body::class.simpleName ?: "InputStream"}, finalUrl=***)"
}

/** Opens [url] with [headers]; tests substitute a fake implementation. */
interface SourceFetcher {
    suspend fun open(
        url: String,
        headers: Map<String, String>,
    ): FetchResponse
}

/**
 * A certificate-validation failure that carries the leaf SHA-256 fingerprint
 * (lower-case hex of the DER encoding) so a wizard can offer TOFU confirmation.
 * The fingerprint is not a secret; messages and URLs never accompany it.
 */
class CertificateFingerprintException(
    val fingerprintSha256: String,
    cause: Throwable? = null,
) : CertificateException("Leaf certificate rejected (sha256=$fingerprintSha256)", cause)

/**
 * Trust manager that accepts ONLY a leaf certificate whose SHA-256
 * fingerprint equals the configured pin (per-source TOFU, todo 15). No chain
 * or CA validation happens beyond the pin match; OkHttp's standard hostname
 * verifier still runs on top of this trust manager in the client builder.
 */
class PinnedLeafTrustManager(
    expectedPinSha256: String,
) : X509TrustManager {

    private val expectedPin: String = normalizePin(expectedPinSha256)

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>,
        authType: String,
    ) {
        throw CertificateException("Client certificates are not accepted")
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>,
        authType: String,
    ) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("No server certificate presented")
        val fingerprint = sha256Fingerprint(leaf)
        if (fingerprint != expectedPin) {
            throw CertificateFingerprintException(fingerprint)
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        /** Canonical pin form: trimmed, colons/spaces removed, lower-case. */
        fun normalizePin(pin: String): String =
            pin.trim().replace(":", "").replace(" ", "").lowercase(Locale.ROOT)

        fun sha256Fingerprint(certificate: X509Certificate): String = sha256Fingerprint(certificate.encoded)

        fun sha256Fingerprint(encoded: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(encoded)
            val hex = StringBuilder(digest.size * 2)
            for (byte in digest) {
                val unsigned = byte.toInt() and 0xff
                hex.append("0123456789abcdef"[unsigned ushr 4])
                hex.append("0123456789abcdef"[unsigned and 0x0f])
            }
            return hex.toString()
        }
    }
}

/**
 * Wraps the platform trust manager for unpinned sources: validation behaviour
 * is unchanged, but a rejection is rethrown as [CertificateFingerprintException]
 * carrying the leaf fingerprint (for the preflight TOFU offer).
 */
class CapturingLeafTrustManager(
    private val delegate: X509TrustManager,
) : X509TrustManager {

    @Volatile
    var lastLeafFingerprintSha256: String? = null
        private set

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>,
        authType: String,
    ) = delegate.checkClientTrusted(chain, authType)

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>,
        authType: String,
    ) {
        val fingerprint = chain.firstOrNull()?.let { PinnedLeafTrustManager.sha256Fingerprint(it) }
        lastLeafFingerprintSha256 = fingerprint
        try {
            delegate.checkServerTrusted(chain, authType)
        } catch (failure: CertificateException) {
            if (fingerprint != null) {
                throw CertificateFingerprintException(fingerprint, failure)
            }
            throw failure
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
}

/** True when [url] uses the SAF `content://` scheme (case-insensitive, trimmed). */
internal fun isContentUri(url: String): Boolean =
    url.trim().startsWith("content://", ignoreCase = true)

/** Canonical header name for a whitelisted source header, or null to drop it. */
internal fun canonicalSourceHeader(name: String): String? =
    when (name.trim().lowercase(Locale.ROOT)) {
        "user-agent" -> "User-Agent"
        "referer" -> "Referer"
        "origin" -> "Origin"
        else -> null
    }

/** Headers reduced to the User-Agent/Referer/Origin whitelist, canonically named. */
internal fun whitelistSourceHeaders(headers: Map<String, String>): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for ((name, value) in headers) {
        val canonical = canonicalSourceHeader(name) ?: continue
        result[canonical] = value
    }
    return result
}

/**
 * Manual redirect handling for clients built with followRedirects disabled:
 * every hop is gated by [RedirectPolicy], blocked hops throw the typed
 * redirect exceptions from RedirectPolicy.kt, and followed hops rewrite the
 * request keeping ONLY whitelisted headers (User-Agent/Referer/Origin).
 * The initial request is passed through untouched (playback needs its own
 * transport headers such as Range).
 */
class RedirectPolicyInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        var redirects = 0
        while (true) {
            val response = chain.proceed(request)
            if (response.code !in REDIRECT_CODES) return response
            val location = response.header("Location")
            if (location.isNullOrBlank()) return response
            val target = request.url.resolve(location) ?: return response
            val fromUrl = request.url.toString()
            val toUrl = target.toString()
            when (RedirectPolicy.decide(fromUrl, toUrl, redirects + 1)) {
                RedirectDecision.ALLOW -> Unit
                RedirectDecision.BLOCK_DOWNGRADE -> {
                    response.close()
                    throw DowngradeBlockedException(fromUrl, toUrl)
                }
                RedirectDecision.BLOCK_TOO_MANY_HOPS -> {
                    response.close()
                    throw TooManyRedirectsException(fromUrl, toUrl)
                }
                RedirectDecision.BLOCK_UNSUPPORTED_SCHEME -> {
                    response.close()
                    throw UnsupportedRedirectSchemeException(fromUrl, toUrl)
                }
            }
            redirects++
            val nextRequest = rewrite(request, target, response.code)
            response.close()
            request = nextRequest
        }
    }

    private fun rewrite(
        request: Request,
        target: okhttp3.HttpUrl,
        code: Int,
    ): Request {
        val builder = request.newBuilder().url(target)
        for (name in request.headers.names()) {
            if (canonicalSourceHeader(name) == null) {
                builder.removeHeader(name)
            }
        }
        val becomesGet =
            code == 303 || ((code == 301 || code == 302) && request.method == "POST")
        if (becomesGet) {
            builder.method("GET", null)
            builder.removeHeader("Content-Length")
            builder.removeHeader("Content-Type")
            builder.removeHeader("Transfer-Encoding")
        }
        return builder.build()
    }

    private companion object {
        val REDIRECT_CODES: Set<Int> = setOf(301, 302, 303, 307, 308)
    }
}

/**
 * Per-source OkHttp clients: the single enforcement point for redirect policy
 * and pinned-leaf TLS, shared by the preflight fetcher and playback (todo 13).
 * Clients are cached by sourceId + normalized pin; [credentials] never enter
 * the cached client (whitelisted headers from credentials are applied per
 * request by [OkHttpSourceFetcher]) so the cache key stays secret-free.
 * When no pin is configured the platform trust manager is wrapped by
 * [CapturingLeafTrustManager]; there is no trust-all path anywhere.
 */
object SourceHttpClients {

    internal const val FETCH_CALL_TIMEOUT_SECONDS: Long = 120L

    /**
     * Shared base client so every per-source client (and derived playback/fetch
     * client) shares one ConnectionPool and Dispatcher. Deliberately omits
     * `callTimeout` because [clientFor] is also inherited by Media3 live
     * playback streams; [OkHttpSourceFetcher] applies [FETCH_CALL_TIMEOUT_SECONDS]
     * to playlist/EPG/preflight fetches.
     */
    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(RedirectPolicyInterceptor())
            .build()
    }

    private val cache = ConcurrentHashMap<String, OkHttpClient>()

    @Volatile
    private var contentOpener: (suspend (String) -> InputStream?)? = null

    /**
     * Installs the process-wide opener used by [OkHttpSourceFetcher] for
     * `content://` SAF URIs. Passing `null` clears it.
     */
    fun installContentStreamOpener(opener: (suspend (String) -> InputStream?)?) {
        contentOpener = opener
    }

    internal fun contentStreamOpener(): (suspend (String) -> InputStream?)? = contentOpener

    @Suppress("UNUSED_PARAMETER")
    fun clientFor(
        config: SourceConfig,
        credentials: Map<String, String> = emptyMap(),
    ): OkHttpClient {
        val pin = config.tlsPinSha256?.takeIf { it.isNotBlank() }?.let { PinnedLeafTrustManager.normalizePin(it) }
        val key = "${config.id.value}|${pin.orEmpty()}"
        cache[key]?.let { return it }
        val built = buildClient(pin)
        return cache.putIfAbsent(key, built) ?: built
    }

    /** Production [SourceFetcher] backed by [clientFor]. */
    fun fetcherFor(
        config: SourceConfig,
        credentials: Map<String, String> = emptyMap(),
    ): SourceFetcher = OkHttpSourceFetcher(config, credentials)

    private fun buildClient(normalizedPin: String?): OkHttpClient {
        val trustManager: X509TrustManager =
            if (normalizedPin != null) {
                PinnedLeafTrustManager(normalizedPin)
            } else {
                CapturingLeafTrustManager(defaultX509TrustManager())
            }
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<X509TrustManager>(trustManager), SecureRandom())
        return baseClient.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .build()
    }

    private fun defaultX509TrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as java.security.KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}

/**
 * Production [SourceFetcher]. Per-request effective headers are the
 * whitelisted subset of credentials, then config headers, then call headers
 * (later sources win per canonical name); everything else is dropped.
 */
class OkHttpSourceFetcher(
    private val config: SourceConfig,
    credentials: Map<String, String> = emptyMap(),
    client: OkHttpClient = SourceHttpClients.clientFor(config, credentials),
    private val contentOpener: (suspend (String) -> InputStream?)? = null,
) : SourceFetcher {

    private val client: OkHttpClient =
        client.newBuilder()
            .callTimeout(SourceHttpClients.FETCH_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()

    private val credentialHeaders: Map<String, String> = whitelistSourceHeaders(credentials)

    override suspend fun open(
        url: String,
        headers: Map<String, String>,
    ): FetchResponse {
        val trimmedUrl = url.trim()
        if (isContentUri(trimmedUrl)) {
            val opener =
                contentOpener ?: SourceHttpClients.contentStreamOpener()
                    ?: throw IOException("Local file access is unavailable")
            val stream =
                withContext(Dispatchers.IO) {
                    opener(trimmedUrl)
                } ?: throw FileNotFoundException("Local file could not be opened")
            return FetchResponse(200, stream, trimmedUrl)
        }
        val effective = LinkedHashMap<String, String>()
        effective.putAll(credentialHeaders)
        effective.putAll(whitelistSourceHeaders(config.headers))
        effective.putAll(whitelistSourceHeaders(headers))
        val requestBuilder = Request.Builder().url(url)
        for ((name, value) in effective) {
            requestBuilder.header(name, value)
        }
        val call = client.newCall(requestBuilder.build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.failure(e))
                        }
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        if (!continuation.isActive) {
                            response.close()
                            return
                        }
                        val body = response.body?.byteStream()
                        if (body == null) {
                            response.close()
                            continuation.resumeWith(
                                Result.success(
                                    FetchResponse(response.code, ByteArrayInputStream(ByteArray(0)), response.request.url.toString()),
                                ),
                            )
                        } else {
                            continuation.resumeWith(
                                Result.success(FetchResponse(response.code, body, response.request.url.toString())),
                            )
                        }
                    }
                },
            )
        }
    }
}
