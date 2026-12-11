// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.security

import app.grainwave.livetv.source.SourceKind
import java.util.Locale

/**
 * The only approved way to put a source URL into a log, toast, or diagnostic.
 *
 * Pure string handling (no `android.net.Uri`) so JVM tests need no Robolectric.
 * [formatUrl] strips userinfo, masks values of sensitive query keys, and masks the two
 * credential segments after `/live/`; a URL with nothing to hide passes through byte-identical.
 */
object RedactingUrlFormatter {

    private const val MASK = "***"
    private const val MIN_SECRET_LENGTH = 3
    private const val LIVE_PREFIX = "/live/"

    private val SENSITIVE_QUERY_KEYS =
        setOf(
            "token",
            "access_token",
            "auth",
            "password",
            "pass",
            "passwd",
            "key",
            "api_key",
            "session",
            "expires",
            "signature",
            "sig",
        )

    private val URL_IN_TEXT_REGEX = Regex("(?i)https?://[^\\s\"'<>]+")

    private val TRAILING_URL_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}')

    /**
     * Returns [url] safe to log: userinfo (`user:pass@`) removed, sensitive query values masked,
     * and the two segments after `/live/` masked (only when at least two segments are present).
     */
    fun formatUrl(
        url: String,
        kind: SourceKind? = null,
    ): String {
        val withoutUserinfo = stripUserinfo(url)
        val withoutLiveCredentials = redactLiveSegments(withoutUserinfo)
        return redactSensitiveQueryValues(withoutLiveCredentials)
    }

    /**
     * Returns [text] safe to log: http(s) URLs embedded in it are redacted as in [formatUrl], and
     * every literal occurrence of each secret (non-blank, at least [MIN_SECRET_LENGTH] chars,
     * longest first so overlapping secrets mask fully) is replaced with `***`.
     */
    fun redactText(
        text: String,
        secrets: Collection<String> = emptyList(),
    ): String {
        var result =
            URL_IN_TEXT_REGEX.replace(text) { match ->
                val raw = match.value
                var end = raw.length
                while (end > 0 && raw[end - 1] in TRAILING_URL_PUNCTUATION) {
                    end--
                }
                formatUrl(raw.substring(0, end)) + raw.substring(end)
            }
        val effectiveSecrets =
            secrets
                .filter { it.isNotBlank() && it.length >= MIN_SECRET_LENGTH }
                .sortedByDescending { it.length }
        for (secret in effectiveSecrets) {
            result = result.replace(secret, MASK)
        }
        return result
    }

    private fun stripUserinfo(url: String): String {
        val authStart = authorityStartIndex(url) ?: return url
        val authEnd = authorityEndIndex(url, authStart)
        val at = url.substring(authStart, authEnd).lastIndexOf('@')
        if (at < 0) {
            return url
        }
        val userinfoEnd = authStart + at
        return url.substring(0, authStart) + url.substring(userinfoEnd + 1)
    }

    private fun authorityStartIndex(url: String): Int? {
        val firstDelimiter = url.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val schemeEnd = url.indexOf("://")
        if (schemeEnd >= 0 && (firstDelimiter < 0 || schemeEnd < firstDelimiter)) {
            return schemeEnd + 3
        }
        if (url.startsWith("//")) {
            return 2
        }
        return null
    }

    private fun authorityEndIndex(
        url: String,
        authStart: Int,
    ): Int {
        var end = url.length
        for (delimiter in charArrayOf('/', '?', '#')) {
            val index = url.indexOf(delimiter, authStart)
            if (index >= 0 && index < end) {
                end = index
            }
        }
        return end
    }

    private fun pathStartIndex(url: String): Int {
        val authStart = authorityStartIndex(url) ?: return 0
        return authorityEndIndex(url, authStart)
    }

    private fun pathEndIndex(
        url: String,
        pathFrom: Int,
    ): Int {
        val query = url.indexOf('?', pathFrom)
        val fragment = url.indexOf('#', pathFrom)
        val candidates = listOf(query, fragment).filter { it >= 0 }
        return candidates.minOrNull() ?: url.length
    }

    private fun redactLiveSegments(url: String): String {
        val pathBegin = pathStartIndex(url)
        val pathEnd = pathEndIndex(url, pathBegin)
        val liveIndex = url.indexOf(LIVE_PREFIX, pathBegin, ignoreCase = true)
        if (liveIndex < 0 || liveIndex + LIVE_PREFIX.length > pathEnd) {
            return url
        }
        val segmentsStart = liveIndex + LIVE_PREFIX.length
        val ranges = mutableListOf<Pair<Int, Int>>()
        var rangeStart = segmentsStart
        while (true) {
            val slash = url.indexOf('/', rangeStart)
            val rangeEnd = if (slash < 0 || slash > pathEnd) pathEnd else slash
            ranges.add(rangeStart to rangeEnd)
            if (rangeEnd == pathEnd) {
                break
            }
            rangeStart = rangeEnd + 1
        }
        fun nonEmpty(index: Int): Boolean = index < ranges.size && ranges[index].second > ranges[index].first

        val bothPresent = nonEmpty(0) && nonEmpty(1)
        val redactFirstTwo = bothPresent
        if (!redactFirstTwo || (!nonEmpty(0) && !nonEmpty(1))) {
            return url
        }
        val builder = StringBuilder(url.length)
        builder.append(url, 0, segmentsStart)
        for (index in ranges.indices) {
            if (index > 0) {
                builder.append('/')
            }
            if (index < 2 && nonEmpty(index)) {
                builder.append(MASK)
            } else {
                builder.append(url, ranges[index].first, ranges[index].second)
            }
        }
        builder.append(url, pathEnd, url.length)
        return builder.toString()
    }

    private fun redactSensitiveQueryValues(url: String): String {
        val fragmentStart = url.indexOf('#')
        val effectiveEnd = if (fragmentStart >= 0) fragmentStart else url.length
        val queryStart = url.indexOf('?')
        if (queryStart < 0 || queryStart >= effectiveEnd) {
            return url
        }
        val builder = StringBuilder(url.length)
        builder.append(url, 0, queryStart + 1)
        var paramStart = queryStart + 1
        while (true) {
            val amp = url.indexOf('&', paramStart)
            val paramEnd = if (amp < 0 || amp > effectiveEnd) effectiveEnd else amp
            builder.append(redactQueryParam(url.substring(paramStart, paramEnd)))
            if (paramEnd == effectiveEnd) {
                break
            }
            builder.append('&')
            paramStart = paramEnd + 1
        }
        builder.append(url, effectiveEnd, url.length)
        return builder.toString()
    }

    private fun redactQueryParam(param: String): String {
        val eq = param.indexOf('=')
        if (eq < 0) {
            return param
        }
        val key = param.substring(0, eq)
        return if (isSensitiveKey(key)) key + "=" + MASK else param
    }

    private fun isSensitiveKey(key: String): Boolean =
        percentDecode(key).lowercase(Locale.ROOT) in SENSITIVE_QUERY_KEYS

    private fun percentDecode(value: String): String {
        if (value.indexOf('%') < 0) {
            return value
        }
        val builder = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            val code =
                if (ch == '%' && index + 2 < value.length) {
                    value.substring(index + 1, index + 3).toIntOrNull(16)
                } else {
                    null
                }
            if (code != null) {
                builder.append(code.toChar())
                index += 3
            } else {
                builder.append(ch)
                index++
            }
        }
        return builder.toString()
    }
}
