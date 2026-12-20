// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — todo 15 caps this work to four named files; probe, failure mapper and EPG probe stay in this file per spec.
package app.grainwave.livetv.source

import app.grainwave.livetv.security.RedactingUrlFormatter
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.PushbackInputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import kotlin.io.use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParserFactory

/** Why a preflight fetch could not reach the source at all. */
enum class UnreachableKind {
    DNS,
    CONNECT,
    TIMEOUT,
}

/**
 * Typed preflight outcome. Any URL carried by a variant has already passed
 * through [RedactingUrlFormatter] and is safe to show or log.
 */
sealed interface PreflightResult {

    /**
     * Playlist parsed. [isCleartext] is true when the playlist URL, its final
     * (post-redirect) URL, or the EPG URL uses http — a loud non-blocking
     * warning, since RFC1918 cleartext sources are allowed. [epgWarning] is a
     * fixed, URL-free phrase when the optional EPG probe failed; EPG problems
     * never fail the probe.
     */
    data class Ok(
        val channelCount: Int,
        val groupTitles: List<String>,
        val epgWarning: String? = null,
        val isCleartext: Boolean = false,
    ) : PreflightResult

    data class Unreachable(
        val reason: UnreachableKind,
    ) : PreflightResult

    /**
     * TLS validation failed (e.g. self-signed). [fingerprintSha256] is the
     * leaf fingerprint captured from the failure, for an explicit per-source
     * TOFU confirm that stores it as `tlsPinSha256`; never trust-all.
     */
    data class TlsWarning(
        val fingerprintSha256: String,
    ) : PreflightResult

    data class AuthRejected(
        val status: Int,
    ) : PreflightResult

    data object MalformedOrEmpty : PreflightResult

    /** Playlist exceeded a parser limit; [totalBytesHint] is bytesRead so far. */
    data class TooLarge(
        val totalBytesHint: Long,
    ) : PreflightResult

    /** An https -> http downgrade was blocked; both URLs are redacted. */
    data class DowngradeBlocked(
        val fromUrl: String,
        val toUrl: String,
    ) : PreflightResult

    /** The URL scheme is not http/https; [url] is redacted. */
    data class UnsupportedScheme(
        val url: String,
    ) : PreflightResult
}

/**
 * Preflight probe: validates scheme, fetches the playlist through [fetcher],
 * stream-parses it with [M3uParser] counting channels/groups WITHOUT
 * inserting anything, and optionally probes the EPG (headers + first
 * programme only, via [XmltvParser]) as a non-blocking warning.
 *
 * Status mapping: 401/403 -> [PreflightResult.AuthRejected]; other 4xx and
 * unfollowed 3xx -> [PreflightResult.MalformedOrEmpty]; 5xx ->
 * [PreflightResult.Unreachable] CONNECT. Fetcher failures map by cause type
 * (see the failure mapper); a too-many-redirects failure has no dedicated
 * variant and maps to Unreachable CONNECT. Cancellation is never swallowed.
 *
 * The fetch and every body read run on [ioDispatcher] (default
 * [Dispatchers.IO]): reading the response stream does socket I/O (which
 * throws on the main thread once the body outgrows the first buffer), so the
 * probe must be safe to call from a Main-scope coroutine.
 */
object SourcePreflight {

    private const val MAX_EPG_PROBE_BYTES: Long = 2_000_000L

    suspend fun probe(
        config: SourceConfig,
        fetcher: SourceFetcher,
        credentials: Map<String, String> = emptyMap(),
        epgParser: XmltvParser? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): PreflightResult =
        withContext(ioDispatcher) {
            probeInternal(config, fetcher, credentials, epgParser)
        }

    private suspend fun probeInternal(
        config: SourceConfig,
        fetcher: SourceFetcher,
        credentials: Map<String, String>,
        epgParser: XmltvParser?,
    ): PreflightResult {
        val playlistUrl = config.playlistUrl?.trim().orEmpty()
        if (playlistUrl.isEmpty()) return PreflightResult.MalformedOrEmpty
        val scheme = httpSchemeOf(playlistUrl)
        if (scheme != "http" && scheme != "https") {
            return PreflightResult.UnsupportedScheme(redact(playlistUrl, config.kind))
        }
        // rawAuthority (not host): URI.host is null for registry-based
        // authorities such as underscore hostnames some providers use.
        val authority = runCatching { URI(playlistUrl).rawAuthority }.getOrNull()
        if (authority.isNullOrEmpty()) return PreflightResult.MalformedOrEmpty

        val effectiveHeaders = effectiveHeaders(config, credentials)
        val response =
            try {
                fetcher.open(playlistUrl, effectiveHeaders)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                return mapFailure(failure, playlistUrl, config.kind)
            }

        return try {
            response.body.use { stream ->
                when {
                    response.status == 401 || response.status == 403 ->
                        PreflightResult.AuthRejected(response.status)
                    response.status >= 500 ->
                        PreflightResult.Unreachable(UnreachableKind.CONNECT)
                    response.status !in 200..299 ->
                        PreflightResult.MalformedOrEmpty
                    else -> {
                        val finalScheme = httpSchemeOf(response.finalUrl)
                        when {
                            finalScheme != "http" && finalScheme != "https" ->
                                PreflightResult.UnsupportedScheme(redact(response.finalUrl, config.kind))
                            scheme == "https" && finalScheme == "http" ->
                                PreflightResult.DowngradeBlocked(
                                    fromUrl = redact(playlistUrl, config.kind),
                                    toUrl = redact(response.finalUrl, config.kind),
                                )
                            else -> {
                                var channelCount = 0
                                val groups = LinkedHashSet<String>()
                                val stats = M3uParser.parse(stream) { channel ->
                                    channelCount++
                                    groups.add(channel.groupTitle.ifBlank { SourceImporter.UNCATEGORIZED_GROUP })
                                }
                                when {
                                    stats.truncated ->
                                        PreflightResult.TooLarge(totalBytesHint = stats.bytesRead)
                                    channelCount == 0 ->
                                        PreflightResult.MalformedOrEmpty
                                    else ->
                                        PreflightResult.Ok(
                                            channelCount = channelCount,
                                            groupTitles = groups.toList(),
                                            epgWarning = probeEpg(config, fetcher, effectiveHeaders, epgParser),
                                            isCleartext =
                                                scheme == "http" ||
                                                    finalScheme == "http" ||
                                                    httpSchemeOf(config.epgUrl.orEmpty()) == "http",
                                        )
                                }
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            mapFailure(failure, playlistUrl, config.kind)
        }
    }

    /**
     * EPG probe: fetches the guide URL and parses only until the first
     * programme (which aborts the parse), reporting any problem as a fixed,
     * URL-free warning phrase. Never affects the playlist outcome.
     */
    private suspend fun probeEpg(
        config: SourceConfig,
        fetcher: SourceFetcher,
        headers: Map<String, String>,
        epgParser: XmltvParser?,
    ): String? {
        val epgUrl = config.epgUrl?.trim().orEmpty()
        if (epgUrl.isEmpty()) return null
        val scheme = httpSchemeOf(epgUrl)
        if (scheme != "http" && scheme != "https") {
            return "EPG URL scheme is not http/https"
        }
        val response =
            try {
                fetcher.open(epgUrl, headers)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                return epgWarningFor(failure)
            }
        return try {
            response.body.use { rawBody ->
                when {
                    response.status == 401 || response.status == 403 ->
                        "EPG returned ${response.status} (authentication required)"
                    response.status >= 500 ->
                        "EPG unreachable (HTTP ${response.status})"
                    response.status !in 200..299 ->
                        "EPG returned HTTP ${response.status}"
                    scheme == "https" && httpSchemeOf(response.finalUrl) == "http" ->
                        "EPG redirect downgrade blocked"
                    else -> {
                        val sniffed = sniffGzip(rawBody)
                        val parser =
                            epgParser ?: XmltvParser { XmlPullParserFactory.newInstance().newPullParser() }
                        try {
                            val result =
                                parser.parse(LimitedInputStream(sniffed.stream, MAX_EPG_PROBE_BYTES), sniffed.gunzip) {
                                    throw ProbeEpgComplete
                                }
                            epgStatsWarning(result)
                        } catch (done: ProbeEpgComplete) {
                            null
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            epgWarningFor(failure)
        }
    }

    private fun epgStatsWarning(result: XmltvParseResult): String? {
        val stats = result.stats
        return when {
            stats.xxeRejected -> "EPG rejected by XXE guard"
            result.channels.isEmpty() && stats.emitted == 0 -> "EPG contained no channels or programmes"
            stats.truncated -> "EPG exceeded probe size limit"
            result.channelsCapped -> "EPG channel list exceeded limit"
            stats.skippedMalformed > 0 -> "EPG had malformed entries"
            else -> null
        }
    }

    /** Fixed, URL-free warning phrase for an EPG fetch/parse failure. */
    private fun epgWarningFor(failure: Throwable): String {
        val chain = failureChain(failure)
        return when {
            chain.any { it is DowngradeBlockedException } -> "EPG redirect downgrade blocked"
            chain.any { it is UnknownHostException } -> "EPG unreachable (DNS)"
            chain.any { it is SocketTimeoutException || isTimeoutMessage(it) } -> "EPG unreachable (timeout)"
            chain.any { it is CertificateException } -> "EPG TLS validation failed"
            chain.any { it is UnsupportedRedirectSchemeException } -> "EPG URL scheme is not http/https"
            chain.any { it is IOException } -> "EPG unreachable (connect)"
            else -> "EPG could not be fetched"
        }
    }

    private fun mapFailure(
        failure: Throwable,
        requestUrl: String,
        kind: SourceKind,
    ): PreflightResult {
        val chain = failureChain(failure)
        chain.filterIsInstance<DowngradeBlockedException>().firstOrNull()?.let { blocked ->
            return PreflightResult.DowngradeBlocked(
                fromUrl = redact(blocked.fromUrl, kind),
                toUrl = redact(blocked.toUrl, kind),
            )
        }
        chain.filterIsInstance<CertificateFingerprintException>().firstOrNull()?.let { tls ->
            return PreflightResult.TlsWarning(tls.fingerprintSha256)
        }
        return when {
            chain.any { it is UnknownHostException } ->
                PreflightResult.Unreachable(UnreachableKind.DNS)
            chain.any { it is SocketTimeoutException || isTimeoutMessage(it) } ->
                PreflightResult.Unreachable(UnreachableKind.TIMEOUT)
            chain.any { it is UnsupportedRedirectSchemeException } ->
                PreflightResult.UnsupportedScheme(redact(requestUrl, kind))
            chain.any { it is TooManyRedirectsException } ->
                PreflightResult.Unreachable(UnreachableKind.CONNECT)
            chain.any { it is SSLHandshakeException || it is CertificateException } ->
                // No fingerprint carrier in the chain: without a captured leaf
                // fingerprint there is nothing to offer for TOFU confirmation.
                PreflightResult.Unreachable(UnreachableKind.CONNECT)
            chain.any { it is ConnectException } ->
                PreflightResult.Unreachable(UnreachableKind.CONNECT)
            chain.any { it is IOException } ->
                PreflightResult.Unreachable(UnreachableKind.CONNECT)
            chain.any { it is IllegalArgumentException } -> {
                val scheme = httpSchemeOf(requestUrl)
                if (scheme != "http" && scheme != "https") {
                    PreflightResult.UnsupportedScheme(redact(requestUrl, kind))
                } else {
                    PreflightResult.MalformedOrEmpty
                }
            }
            else -> PreflightResult.MalformedOrEmpty
        }
    }

    private fun isTimeoutMessage(failure: Throwable): Boolean =
        failure is InterruptedIOException &&
            failure.message?.contains("timed out", ignoreCase = true) == true

    private fun failureChain(failure: Throwable): List<Throwable> =
        generateSequence(failure) { it.cause }.take(12).toList()

    private fun effectiveHeaders(
        config: SourceConfig,
        credentials: Map<String, String>,
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        result.putAll(whitelistSourceHeaders(credentials))
        result.putAll(whitelistSourceHeaders(config.headers))
        return result
    }

    private fun redact(
        url: String,
        kind: SourceKind,
    ): String = RedactingUrlFormatter.formatUrl(url, kind)

    private class SniffedStream(
        val stream: InputStream,
        val gunzip: Boolean,
    )

    private fun sniffGzip(body: InputStream): SniffedStream {
        val pushback = PushbackInputStream(body, 2)
        val first = pushback.read()
        val second = if (first >= 0) pushback.read() else -1
        val peeked = mutableListOf<Byte>()
        if (first >= 0) peeked.add(first.toByte())
        if (second >= 0) peeked.add(second.toByte())
        if (peeked.isNotEmpty()) pushback.unread(peeked.toByteArray())
        val gunzip = peeked.size == 2 && peeked[0] == 0x1f.toByte() && peeked[1] == 0x8b.toByte()
        return SniffedStream(pushback, gunzip)
    }

    private object ProbeEpgComplete : Exception()

    /** Stream that stops delivering bytes after [limit] bytes (probe bound). */
    private class LimitedInputStream(
        private val delegate: InputStream,
        private val limit: Long,
    ) : InputStream() {

        private var remaining: Long = limit

        override fun read(): Int {
            if (remaining <= 0) return -1
            val value = delegate.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (remaining <= 0) return -1
            val bounded = minOf(length.toLong(), remaining).toInt()
            val read = delegate.read(buffer, offset, bounded)
            if (read > 0) remaining -= read
            return read
        }

        override fun available(): Int = delegate.available()

        override fun close() = delegate.close()
    }
}

/** Top-level convenience delegating to [SourcePreflight.probe]. */
suspend fun probe(
    config: SourceConfig,
    fetcher: SourceFetcher,
    credentials: Map<String, String> = emptyMap(),
    epgParser: XmltvParser? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): PreflightResult = SourcePreflight.probe(config, fetcher, credentials, epgParser, ioDispatcher)
