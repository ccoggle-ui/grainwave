// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.security.RedactingUrlFormatter
import java.io.IOException
import java.net.URI
import java.util.Locale

/** Outcome of evaluating one redirect hop; consumers match exhaustively. */
enum class RedirectDecision {
    ALLOW,
    BLOCK_DOWNGRADE,
    BLOCK_TOO_MANY_HOPS,
    BLOCK_UNSUPPORTED_SCHEME,
}

/**
 * Lower-cased scheme of [url] (the part before `://`, falling back to [URI]),
 * or null when the value carries no recognisable scheme.
 */
internal fun httpSchemeOf(url: String): String? {
    val uriScheme = runCatching { URI(url).scheme }.getOrNull()
    if (!uriScheme.isNullOrBlank()) {
        return uriScheme.lowercase(Locale.ROOT)
    }
    val separator = url.indexOf("://")
    if (separator <= 0) return null
    return url.substring(0, separator).trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
}

/**
 * Redirect gate shared by the preflight fetcher and per-source playback.
 *
 * [hop] is the 1-based ordinal of the redirect being considered (1 = first
 * redirect). At most [MAX_HOPS] redirects are followed; https -> http
 * downgrades and non-http(s) targets are always blocked.
 */
object RedirectPolicy {
    const val MAX_HOPS: Int = 5

    private val SUPPORTED_SCHEMES = setOf("http", "https")

    fun decide(
        from: String,
        to: String,
        hop: Int,
    ): RedirectDecision {
        val fromScheme = httpSchemeOf(from)
        val toScheme = httpSchemeOf(to)
        return when {
            fromScheme !in SUPPORTED_SCHEMES || toScheme !in SUPPORTED_SCHEMES ->
                RedirectDecision.BLOCK_UNSUPPORTED_SCHEME
            fromScheme == "https" && toScheme == "http" ->
                RedirectDecision.BLOCK_DOWNGRADE
            hop > MAX_HOPS -> RedirectDecision.BLOCK_TOO_MANY_HOPS
            else -> RedirectDecision.ALLOW
        }
    }
}

/** Thrown when a redirect would downgrade https to http. URLs are stored redacted. */
class DowngradeBlockedException(
    fromUrl: String,
    toUrl: String,
) : IOException(
    "Blocked https->http downgrade from ${RedactingUrlFormatter.formatUrl(fromUrl)} " +
        "to ${RedactingUrlFormatter.formatUrl(toUrl)}",
) {
    val fromUrl: String = RedactingUrlFormatter.formatUrl(fromUrl)
    val toUrl: String = RedactingUrlFormatter.formatUrl(toUrl)
}

/** Thrown when a redirect chain exceeds [RedirectPolicy.MAX_HOPS]. URLs are stored redacted. */
class TooManyRedirectsException(
    fromUrl: String,
    toUrl: String,
) : IOException(
    "Too many redirects (>${RedirectPolicy.MAX_HOPS}) from ${RedactingUrlFormatter.formatUrl(fromUrl)} " +
        "to ${RedactingUrlFormatter.formatUrl(toUrl)}",
) {
    val fromUrl: String = RedactingUrlFormatter.formatUrl(fromUrl)
    val toUrl: String = RedactingUrlFormatter.formatUrl(toUrl)
}

/** Thrown when a redirect target uses a scheme other than http/https. URLs are stored redacted. */
class UnsupportedRedirectSchemeException(
    fromUrl: String,
    toUrl: String,
) : IOException(
    "Blocked redirect to unsupported scheme from ${RedactingUrlFormatter.formatUrl(fromUrl)} " +
        "to ${RedactingUrlFormatter.formatUrl(toUrl)}",
) {
    val fromUrl: String = RedactingUrlFormatter.formatUrl(fromUrl)
    val toUrl: String = RedactingUrlFormatter.formatUrl(toUrl)
}
