// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.transfer

import app.grainwave.livetv.data.HiddenKind
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.reminders.normalizeReminderLeadMinutes
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.source.SourceId
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Outcome of validating a transfer payload: hard [errors] plus non-fatal [warnings]. */
data class ValidationResult(
    val errors: List<String>,
    val warnings: List<String>,
    /** The payload with URLs trimmed, header names canonicalized and prefs snapped to offered values. */
    val normalizedPayload: ConfigTransferPayload,
) {
    /** True when the payload may be encrypted/exported or applied after import. */
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Security bounds for Device Setup Transfer payloads, applied on both export (before anything
 * is encrypted) and import (before anything is applied). The bounds exist because the payload
 * travels through an untrusted relay: size caps keep decryption cheap, the URL scheme/host rules
 * keep a hostile payload from pointing the receiving device at `file://` or loopback services,
 * and the header allowlist keeps provider credentials (`Authorization`, `Cookie`, …) out of a
 * format that must never carry secrets.
 *
 * Error and warning strings never embed a full URL — playlist URLs can carry per-user tokens in
 * their path — only field names and display origins (`scheme://host[:port]`).
 */
object ConfigTransferValidator {
    const val MAX_PLAINTEXT_BYTES: Int = 32_768
    const val MAX_SOURCES: Int = 10
    const val MAX_URL_CHARS: Int = 2048
    const val MAX_LABEL_CHARS: Int = 120
    const val MAX_DISPLAY_NAME_CHARS: Int = 256
    const val MAX_HEADER_VALUE_BYTES: Int = 512
    const val MAX_SELECTED_GROUPS: Int = 500
    const val MAX_SELECTED_GROUP_CHARS: Int = 128
    const val MAX_ADULT_KEYWORDS: Int = 50
    const val MAX_ADULT_KEYWORD_CHARS: Int = 64
    const val MAX_HIDDEN_KEY_CHARS: Int = 256

    const val SCHEMA_VERSION: Int = 1

    /** The only per-source headers a transfer may carry, in canonical display case. */
    val ALLOWED_HEADERS: Set<String> = setOf("User-Agent", "Referer", "Origin")

    private val ALLOWED_HEADER_BY_LOWERCASE: Map<String, String> =
        ALLOWED_HEADERS.associateBy { it.lowercase(Locale.ROOT) }

    private val ACTIVE_SOURCE_MODES: Set<String> = setOf("gateway", "local")

    private val SCHEME_PREFIX_REGEX = Regex("""^([A-Za-z][A-Za-z0-9+.-]*):""")

    /**
     * Validates [payload] against every bound. [plaintextBytes], when given (the import path
     * knows the exact decrypted size), replaces the re-serialized size estimate.
     */
    fun validate(
        payload: ConfigTransferPayload,
        plaintextBytes: ByteArray? = null,
    ): ValidationResult =
        validateWithBounds(
            payload = payload,
            plaintextBytes = plaintextBytes,
            maxPlaintextBytes = MAX_PLAINTEXT_BYTES,
            maxSources = MAX_SOURCES,
        )

    /**
     * Validates [payload] against every security bound using caller-supplied [maxPlaintextBytes]
     * and [maxSources] caps. Used by full Backup & Restore so it inherits all URL, loopback,
     * header-allowlist, and control-character rules without the relay's 32 KiB / 10-source cap.
     */
    fun validateWithBounds(
        payload: ConfigTransferPayload,
        plaintextBytes: ByteArray? = null,
        maxPlaintextBytes: Int = MAX_PLAINTEXT_BYTES,
        maxSources: Int = MAX_SOURCES,
    ): ValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (payload.schemaVersion != SCHEMA_VERSION) {
            errors += "schemaVersion ${payload.schemaVersion} is not supported (expected $SCHEMA_VERSION)"
        }
        val plaintextSize = plaintextBytes?.size
            ?: runCatching {
                ConfigTransferJson.encodeToString(ConfigTransferPayload.serializer(), payload)
                    .toByteArray(Charsets.UTF_8).size
            }
                .getOrDefault(0)
        if (plaintextSize > maxPlaintextBytes) {
            val suffix = if (maxPlaintextBytes == MAX_PLAINTEXT_BYTES) " (32 KiB)" else ""
            errors += "plaintext is $plaintextSize bytes, over the $maxPlaintextBytes byte$suffix limit"
        }
        if (payload.m3uSources.size > maxSources) {
            errors += "m3uSources has ${payload.m3uSources.size} entries, over the $maxSources limit"
        }

        val server = payload.siloServer
        val serverHost: String? = server?.let { candidate ->
            validateUrl(candidate.serverUrl, "siloServer.serverUrl", errors, warnings, required = true)
            if (hasUserInfo(candidate.serverUrl)) {
                errors += "siloServer.serverUrl contains userInfo (user info) and cannot be transferred"
            }
            candidate.displayName?.let { name ->
                if (name.length > MAX_DISPLAY_NAME_CHARS) {
                    errors += "siloServer.displayName exceeds $MAX_DISPLAY_NAME_CHARS chars"
                }
                if (hasControlChars(name)) {
                    errors += "siloServer.displayName contains control characters"
                }
            }
            hostOf(candidate.serverUrl.trim()).also { host ->
                if (host != null && isLoopbackLinkLocalOrUnspecified(host)) {
                    errors += "siloServer.serverUrl host is loopback/link-local and cannot be transferred"
                }
            }
        }

        val prefs = payload.liveTvPrefs
        val normalizedPrefs = prefs?.let { candidate ->
            var manualHost: String? = null
            if (candidate.activeSourceMode !in ACTIVE_SOURCE_MODES) {
                errors += "liveTvPrefs.activeSourceMode '${candidate.activeSourceMode}' is not one of $ACTIVE_SOURCE_MODES"
            }
            candidate.manualOverrideUrl?.takeIf { it.isNotBlank() }?.let { manual ->
                validateUrl(manual, "liveTvPrefs.manualOverrideUrl", errors, warnings)
                if (hasUserInfo(manual)) {
                    errors += "liveTvPrefs.manualOverrideUrl contains userInfo (user info) and cannot be transferred"
                }
                val host = hostOf(manual.trim())
                manualHost = host
                if (host != null && isLoopbackLinkLocalOrUnspecified(host)) {
                    errors += "liveTvPrefs.manualOverrideUrl host is loopback/link-local and cannot be transferred"
                }
            }
            if (serverHost != null && manualHost != null && serverHost != manualHost) {
                warnings += "liveTvPrefs.manualOverrideUrl host (${extractDisplayOrigin(candidate.manualOverrideUrl.orEmpty())}) " +
                    "differs from siloServer host (${extractDisplayOrigin(server?.serverUrl.orEmpty())})"
            }
            val preset = startBufferPresetOrNull(candidate.startBufferPreset)
            if (preset == null) {
                errors += "liveTvPrefs.startBufferPreset '${candidate.startBufferPreset}' is not a known preset"
            }
            val normalizedLead = normalizeReminderLeadMinutes(candidate.reminderLeadMinutes)
            if (normalizedLead != candidate.reminderLeadMinutes) {
                warnings += "liveTvPrefs.reminderLeadMinutes ${candidate.reminderLeadMinutes} normalized to $normalizedLead"
            }
            TransferredLiveTvPrefs(
                activeSourceMode = candidate.activeSourceMode,
                manualOverrideUrl = candidate.manualOverrideUrl?.trim()?.takeIf { it.isNotEmpty() },
                preferLan = candidate.preferLan,
                startBufferPreset = preset?.name ?: candidate.startBufferPreset.trim(),
                hideSportsScores = candidate.hideSportsScores,
                reminderLeadMinutes = normalizedLead,
            )
        }

        val normalizedSources = payload.m3uSources.mapIndexed { index, source ->
            validateSource(source, index, errors, warnings)
        }

        val normalizedHidden = payload.hidden
            ?.mapIndexed { index, entry ->
                validateHidden(entry, index, normalizedSources.size, errors)
            }
            ?.takeIf { it.isNotEmpty() }

        val normalized = ConfigTransferPayload(
            schemaVersion = payload.schemaVersion,
            createdAtEpochMs = payload.createdAtEpochMs,
            siloServer = server?.let { candidate ->
                TransferredSiloServer(
                    serverUrl = candidate.serverUrl.trim(),
                    displayName = candidate.displayName?.trim()?.takeIf { it.isNotEmpty() },
                )
            },
            liveTvPrefs = normalizedPrefs,
            m3uSources = normalizedSources,
            hidden = normalizedHidden,
        )
        return ValidationResult(errors = errors, warnings = warnings, normalizedPayload = normalized)
    }

    /**
     * Canonical `scheme://host[:port]` for display: scheme and host lowercased, default ports
     * (`80`/`443`) dropped, userinfo and path/query stripped by construction. A server name must
     * never hide the real host behind a friendly `displayName`, so import previews show this.
     * Unparseable input is returned trimmed, unchanged.
     */
    fun extractDisplayOrigin(url: String): String {
        val trimmed = url.trim()
        val uri = parseUri(trimmed) ?: return trimmed
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return trimmed
        val host = uri.host?.lowercase(Locale.ROOT) ?: return trimmed
        return buildString {
            append(scheme)
            append("://")
            if (host.contains(':') && !host.startsWith('[')) append('[').append(host).append(']') else append(host)
            val port = uri.port
            if (port != -1 && !isDefaultPort(scheme, port)) append(':').append(port)
        }
    }

    /**
     * Normalized comparison form for duplicate detection: trimmed, scheme/host lowercased,
     * default port and fragment dropped, empty/root path unified. Query and path case (which can
     * carry tokens) are preserved.
     */
    fun normalizeUrl(url: String): String {
        val trimmed = url.trim()
        val uri = parseUri(trimmed) ?: return trimmed
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return trimmed
        val host = uri.host?.lowercase(Locale.ROOT) ?: return trimmed
        return buildString {
            append(scheme)
            append("://")
            uri.userInfo?.let { append(it).append('@') }
            if (host.contains(':') && !host.startsWith('[')) append('[').append(host).append(']') else append(host)
            val port = uri.port
            if (port != -1 && !isDefaultPort(scheme, port)) append(':').append(port)
            val path = uri.rawPath.orEmpty().trimEnd('/')
            append(path)
            uri.rawQuery?.let { append('?').append(it) }
        }
    }

    private fun validateSource(
        source: TransferredM3uSource,
        index: Int,
        errors: MutableList<String>,
        warnings: MutableList<String>,
    ): TransferredM3uSource {
        val field = "m3uSources[$index]"
        val label = source.label.trim()
        if (label.isEmpty()) errors += "$field.label is blank"
        if (label.length > MAX_LABEL_CHARS) errors += "$field.label exceeds $MAX_LABEL_CHARS chars"
        if (hasControlChars(source.label)) errors += "$field.label contains control characters"

        validateUrl(source.playlistUrl, "$field.playlistUrl", errors, warnings, required = true)
        val playlistHost = hostOf(source.playlistUrl.trim())
        if (playlistHost != null && isLoopbackLinkLocalOrUnspecified(playlistHost)) {
            errors += "$field.playlistUrl host is loopback/link-local and cannot be transferred"
        }
        source.epgUrl?.takeIf { it.isNotBlank() }?.let {
            validateUrl(it, "$field.epgUrl", errors, warnings)
            val epgHost = hostOf(it.trim())
            if (epgHost != null && isLoopbackLinkLocalOrUnspecified(epgHost)) {
                errors += "$field.epgUrl host is loopback/link-local and cannot be transferred"
            }
        }

        val normalizedHeaders = LinkedHashMap<String, String>()
        for ((name, value) in source.headers) {
            if (hasControlChars(name) || hasControlChars(value)) {
                errors += "$field header '${sanitizeForMessage(name)}' contains control characters (CR/LF injection)"
                continue
            }
            val canonical = ALLOWED_HEADER_BY_LOWERCASE[name.trim().lowercase(Locale.ROOT)]
            if (canonical == null) {
                errors += "$field header '${sanitizeForMessage(name)}' is not allowed (only User-Agent, Referer, Origin may transfer)"
                continue
            }
            val trimmedValue = value.trim()
            if (trimmedValue.toByteArray(Charsets.UTF_8).size > MAX_HEADER_VALUE_BYTES) {
                errors += "$field header '$canonical' value exceeds $MAX_HEADER_VALUE_BYTES bytes"
                continue
            }
            normalizedHeaders[canonical] = trimmedValue
        }

        val normalizedGroups = source.selectedGroups?.let { groups ->
            if (groups.size > MAX_SELECTED_GROUPS) {
                errors += "$field.selectedGroups has ${groups.size} entries, over the $MAX_SELECTED_GROUPS limit"
            }
            groups.map { group ->
                val trimmed = group.trim()
                if (trimmed.isEmpty()) errors += "$field.selectedGroups contains a blank entry"
                if (trimmed.length > MAX_SELECTED_GROUP_CHARS) {
                    errors += "$field.selectedGroups entry exceeds $MAX_SELECTED_GROUP_CHARS chars"
                }
                if (hasControlChars(group)) errors += "$field.selectedGroups entry contains control characters"
                trimmed
            }
        }

        val normalizedKeywords = source.adultKeywords.map { keyword ->
            val trimmed = keyword.trim()
            if (trimmed.isEmpty()) errors += "$field.adultKeywords contains a blank entry"
            if (trimmed.length > MAX_ADULT_KEYWORD_CHARS) {
                errors += "$field.adultKeywords entry exceeds $MAX_ADULT_KEYWORD_CHARS chars"
            }
            if (hasControlChars(keyword)) errors += "$field.adultKeywords entry contains control characters"
            trimmed
        }
        if (source.adultKeywords.size > MAX_ADULT_KEYWORDS) {
            errors += "$field.adultKeywords has ${source.adultKeywords.size} entries, over the $MAX_ADULT_KEYWORDS limit"
        }

        return TransferredM3uSource(
            label = label,
            playlistUrl = source.playlistUrl.trim(),
            epgUrl = source.epgUrl?.trim()?.takeIf { it.isNotEmpty() },
            headers = normalizedHeaders,
            selectedGroups = normalizedGroups,
            hideAdultGroups = source.hideAdultGroups,
            adultKeywords = normalizedKeywords,
        )
    }

    private fun validateHidden(
        entry: TransferredHidden,
        index: Int,
        sourceCount: Int,
        errors: MutableList<String>,
    ): TransferredHidden {
        val field = "hidden[$index]"
        val sourceRef = entry.sourceRef.trim()
        if (hasControlChars(entry.sourceRef)) {
            errors += "$field.sourceRef contains control characters"
        } else if (sourceRef != SourceId.GATEWAY.value) {
            val sourceIndex = sourceRef.toIntOrNull()
            if (sourceIndex == null || sourceIndex.toString() != sourceRef || sourceIndex !in 0 until sourceCount) {
                errors += "$field.sourceRef '$sourceRef' does not reference gateway or a valid M3U source"
            }
        }

        val kind = entry.kind.trim()
        if (hasControlChars(entry.kind)) {
            errors += "$field.kind contains control characters"
        } else if (kind != HiddenKind.CHANNEL.name && kind != HiddenKind.GROUP.name) {
            errors += "$field.kind '$kind' must be CHANNEL or GROUP"
        }

        val trimmedKey = entry.key.trim()
        val key = if (sourceRef == SourceId.GATEWAY.value && kind == HiddenKind.CHANNEL.name) {
            ChannelRepository.normalizeChannelId(trimmedKey)
        } else {
            trimmedKey
        }
        if (key.isEmpty()) {
            errors += "$field.key is blank"
        }
        if (key.length > MAX_HIDDEN_KEY_CHARS) {
            errors += "$field.key exceeds $MAX_HIDDEN_KEY_CHARS chars"
        }
        if (hasControlChars(entry.key)) {
            errors += "$field.key contains control characters"
        }

        return TransferredHidden(
            sourceRef = sourceRef,
            kind = kind,
            key = key,
        )
    }

    /**
     * Validates one URL field and emits the public-cleartext warning when applicable. Returns
     * nothing; every problem is appended to [errors]/[warnings] under the [field] name.
     */
    private fun validateUrl(
        raw: String,
        field: String,
        errors: MutableList<String>,
        warnings: MutableList<String>,
        required: Boolean = false,
    ) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            if (required) errors += "$field is blank"
            return
        }
        if (trimmed.length > MAX_URL_CHARS) {
            errors += "$field exceeds $MAX_URL_CHARS chars"
            return
        }
        if (hasControlChars(trimmed) || trimmed.any { it.isWhitespace() }) {
            errors += "$field contains whitespace or control characters"
            return
        }
        val schemeMatch = SCHEME_PREFIX_REGEX.find(trimmed)
        if (schemeMatch != null) {
            val detectedScheme = schemeMatch.groupValues[1].lowercase(Locale.ROOT)
            if (detectedScheme != "http" && detectedScheme != "https") {
                errors += "$field scheme '$detectedScheme' is not allowed (must use http or https scheme)"
                return
            }
        }
        val uri = parseUri(trimmed)
        if (uri == null) {
            errors += "$field is not a parseable URL"
            return
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            errors += "$field scheme '${scheme ?: "(none)"}' is not allowed (only http/https)"
            return
        }
        val host = (uri.host ?: authorityHostOf(trimmed))?.trim()?.trimEnd('.')
        if (host.isNullOrEmpty()) {
            errors += "$field has no host"
            return
        }
        val port = uri.port
        if (port != -1 && port !in 1..65535) {
            errors += "$field port $port is out of range"
            return
        }
        if (scheme == "http" && !isPrivateOrLanHost(host)) {
            warnings += "$field uses public cleartext http (${extractDisplayOrigin(trimmed)})"
        }
    }

    private fun startBufferPresetOrNull(raw: String): LiveStartBufferPreset? {
        val value = raw.trim().lowercase(Locale.ROOT)
        if (value.isEmpty()) return null
        return LiveStartBufferPreset.entries.firstOrNull { preset ->
            preset.wireValue == value || preset.name.lowercase(Locale.ROOT) == value
        }
    }

    private fun parseUri(trimmed: String): URI? = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        null
    }

    /** Lowercased host (IPv6 without brackets, trailing dot dropped), or null when unparseable. */
    private fun hostOf(trimmedUrl: String): String? {
        val uri = parseUri(trimmedUrl)
        val host = uri?.host ?: authorityHostOf(trimmedUrl)
        return host?.lowercase(Locale.ROOT)?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
    }

    private fun hasUserInfo(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        parseUri(trimmed)?.userInfo?.let { return true }
        // Fall back to the raw authority for forms URI rejects a host for (shorthand IPs):
        // any '@' before the first path/query delimiter means an authority userinfo part.
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd < 0) return false
        val authority = trimmed.substring(schemeEnd + 3).substringBefore('/').substringBefore('?').substringBefore('#')
        return '@' in authority
    }

    /**
     * Host extracted straight from the authority component, for shorthand/integer IPv4 and
     * zone-suffixed IPv6 forms that [URI.getHost] returns null for. No DNS is involved:
     * this is purely lexical, so hostile spellings surface here and the literal-host
     * checks below can classify them.
     */
    private fun authorityHostOf(trimmedUrl: String): String? {
        val schemeEnd = trimmedUrl.indexOf("://")
        if (schemeEnd < 0) return null
        var authority = trimmedUrl.substring(schemeEnd + 3)
        val authorityEnd = authority.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (authorityEnd >= 0) authority = authority.substring(0, authorityEnd)
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.startsWith('[')) {
            val closing = hostPort.indexOf(']')
            if (closing < 0) return null
            return hostPort.substring(1, closing).lowercase(Locale.ROOT).trim().takeIf { it.isNotEmpty() }
        }
        return hostPort.substringBefore(':').lowercase(Locale.ROOT).trim().trimEnd('.').takeIf { it.isNotEmpty() }
    }

    private fun isDefaultPort(scheme: String, port: Int): Boolean =
        (scheme == "http" && port == 80) || (scheme == "https" && port == 443)

    private fun hasControlChars(value: String): Boolean =
        value.any { it.code < 0x20 || it.code == 0x7F }

    private fun sanitizeForMessage(name: String): String =
        name.filter { it.code >= 0x20 && it.code != 0x7F }.take(64)

    /**
     * Loopback, link-local or unspecified literal hosts (and `localhost` names): a transferred
     * manual override pointing here would aim the receiving device at itself.
     *
     * Purely lexical (no DNS): canonical and shorthand/integer IPv4 spellings, plus IPv6
     * loopback/link-local/unspecified forms including expanded `0:…:1`, zone-suffixed
     * `::1%25lo`, and IPv4-mapped/compatible `::ffff:127.0.0.1` spellings whose embedded
     * IPv4 is loopback, link-local or unspecified.
     */
    private fun isLoopbackLinkLocalOrUnspecified(host: String): Boolean {
        val normalized = stripZoneId(
            host.lowercase(Locale.ROOT).trim().trimEnd('.').removeSurrounding("[", "]"),
        )
        if (normalized == "localhost" || normalized.endsWith(".localhost")) return true
        parseLooseIpv4(normalized)?.let { ipv4 ->
            return isLoopbackLinkLocalOrUnspecifiedIpv4(ipv4)
        }
        val groups = parseIpv6Groups(normalized) ?: return false
        if (groups.all { it == 0 }) return true // :: unspecified
        if (groups[7] == 1 && groups.subList(0, 7).all { it == 0 }) return true // ::1 loopback
        if (groups[0] in 0xFE80..0xFEBF) return true // fe80::/10 link-local
        // IPv4-mapped (::ffff:a.b.c.d), IPv4-compatible (::a.b.c.d), NAT64 well-known and
        // local-use (64:ff9b::/96, 64:ff9b:1::/48), and 6to4 (2002:<ipv4>::/16) embeddings.
        val embeddedIpv4: IntArray? = when {
            groups.subList(0, 5).all { it == 0 } && groups[5] == 0xFFFF ->
                ipv4FromGroups(groups[6], groups[7])
            groups.subList(0, 6).all { it == 0 } ->
                ipv4FromGroups(groups[6], groups[7])
            groups[0] == 0x0064 && groups[1] == 0xFF9B -> ipv4FromGroups(groups[6], groups[7])
            groups[0] == 0x2002 -> ipv4FromGroups(groups[1], groups[2])
            else -> null
        }
        embeddedIpv4?.let { return isLoopbackLinkLocalOrUnspecifiedIpv4(it) }
        return false
    }

    private fun isLoopbackLinkLocalOrUnspecifiedIpv4(ipv4: IntArray): Boolean =
        ipv4[0] == 127 || ipv4[0] == 0 || (ipv4[0] == 169 && ipv4[1] == 254)

    private fun ipv4FromGroups(high: Int, low: Int): IntArray =
        intArrayOf((high ushr 8) and 0xFF, high and 0xFF, (low ushr 8) and 0xFF, low and 0xFF)

    private fun stripZoneId(host: String): String = host.substringBefore('%')

    /** RFC1918, loopback, link-local, CGNAT, `.local` and single-label intranet hosts. */
    private fun isPrivateOrLanHost(host: String): Boolean {
        val normalized = stripZoneId(
            host.lowercase(Locale.ROOT).trim().trimEnd('.').removeSurrounding("[", "]"),
        )
        if (normalized == "localhost" || normalized.endsWith(".localhost") || normalized.endsWith(".local")) return true
        parseLooseIpv4(normalized)?.let { ipv4 ->
            val first = ipv4[0]
            val second = ipv4[1]
            return first == 10 ||
                first == 127 ||
                first == 0 ||
                (first == 172 && second in 16..31) ||
                (first == 192 && second == 168) ||
                (first == 169 && second == 254) ||
                (first == 100 && second in 64..127)
        }
        if (':' in normalized) {
            if (isLoopbackLinkLocalOrUnspecified(normalized)) return true
            val groups = parseIpv6Groups(normalized) ?: return false
            return groups[0] in 0xFC00..0xFDFF || groups[0] in 0xFE80..0xFEBF
        }
        // A single-label hostname (no dot) only resolves inside a LAN/VPN DNS suffix space.
        return '.' !in normalized
    }

    /**
     * `inet_aton`-style IPv4 parsing without DNS: 1–4 numeric parts, each decimal, octal
     * (leading `0`) or hex (`0x…`), so `127.1`, `127.0.1`, `2130706433` and `0x7f000001`
     * all resolve to their dotted-quad octets. Returns null for anything non-numeric or
     * out of range (ordinary hostnames included).
     */
    private fun parseLooseIpv4(host: String): IntArray? {
        if (host.isEmpty() || ':' in host) return null
        val parts = host.split('.')
        if (parts.size > 4) return null
        val values = LongArray(parts.size)
        for ((index, part) in parts.withIndex()) {
            values[index] = parseInetAtonNumber(part) ?: return null
        }
        return when (parts.size) {
            1 -> {
                val value = values[0]
                if (value !in 0..0xFFFF_FFFFL) return null
                intArrayOf(
                    ((value ushr 24) and 0xFF).toInt(),
                    ((value ushr 16) and 0xFF).toInt(),
                    ((value ushr 8) and 0xFF).toInt(),
                    (value and 0xFF).toInt(),
                )
            }
            2 -> {
                if (values[0] > 0xFF || values[1] > 0xFF_FFFFL) return null
                intArrayOf(
                    values[0].toInt(),
                    ((values[1] ushr 16) and 0xFF).toInt(),
                    ((values[1] ushr 8) and 0xFF).toInt(),
                    (values[1] and 0xFF).toInt(),
                )
            }
            3 -> {
                if (values[0] > 0xFF || values[1] > 0xFF || values[2] > 0xFFFFL) return null
                intArrayOf(
                    values[0].toInt(),
                    values[1].toInt(),
                    ((values[2] ushr 8) and 0xFF).toInt(),
                    (values[2] and 0xFF).toInt(),
                )
            }
            else -> {
                if (values.any { it > 0xFF }) return null
                intArrayOf(values[0].toInt(), values[1].toInt(), values[2].toInt(), values[3].toInt())
            }
        }
    }

    private fun parseInetAtonNumber(part: String): Long? {
        if (part.isEmpty()) return null
        val lower = part.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("0x") -> {
                val digits = lower.substring(2)
                if (digits.isEmpty() || digits.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
                digits.toLongOrNull(16)
            }
            lower.length > 1 && lower.startsWith('0') -> {
                if (lower.any { it !in '0'..'7' }) return null
                lower.toLongOrNull(8)
            }
            else -> {
                if (lower.any { !it.isDigit() }) return null
                lower.toLongOrNull(10)
            }
        }
    }

    /**
     * Parses an IPv6 literal (zone id stripped, `::` compression and an embedded dotted
     * IPv4 tail allowed, e.g. `::ffff:127.0.0.1`) into its eight 16-bit groups, or null
     * when the text is not a well-formed literal. Purely lexical.
     */
    private fun parseIpv6Groups(host: String): List<Int>? {
        val withoutZone = stripZoneId(host)
        if (withoutZone.isEmpty()) return null
        val ipv6Text = if ('.' in withoutZone) {
            val lastColon = withoutZone.lastIndexOf(':')
            if (lastColon < 0) return null
            val ipv4 = parseLooseIpv4(withoutZone.substring(lastColon + 1)) ?: return null
            val head = withoutZone.substring(0, lastColon + 1)
            val high = (ipv4[0] shl 8) or ipv4[1]
            val low = (ipv4[2] shl 8) or ipv4[3]
            head + high.toString(16) + ":" + low.toString(16)
        } else {
            withoutZone
        }
        val compression = ipv6Text.indexOf("::")
        if (compression >= 0 && ipv6Text.indexOf("::", compression + 2) >= 0) return null
        fun parseHextets(text: String): List<Int>? {
            if (text.isEmpty()) return emptyList()
            val groups = mutableListOf<Int>()
            for (hextet in text.split(':')) {
                if (hextet.isEmpty() || hextet.length > 4) return null
                val value = hextet.toIntOrNull(16) ?: return null
                if (value !in 0..0xFFFF) return null
                groups += value
            }
            return groups
        }
        if (compression < 0) {
            if (ipv6Text.startsWith(':') || ipv6Text.endsWith(':')) return null
            val groups = parseHextets(ipv6Text) ?: return null
            return if (groups.size == 8) groups else null
        }
        val left = parseHextets(ipv6Text.substring(0, compression)) ?: return null
        val right = parseHextets(ipv6Text.substring(compression + 2)) ?: return null
        if (left.size + right.size > 7) return null
        return left + List(8 - left.size - right.size) { 0 } + right
    }
}
