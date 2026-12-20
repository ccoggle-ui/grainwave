// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.security.MessageDigest
import java.util.Locale

/**
 * Shared statistics for the streaming parsers (M3U here, XMLTV in a sibling
 * parser). The XMLTV-only fields default to disabled/zero in M3U parsing.
 *
 * [bytesRead] is the number of bytes pulled from the underlying stream by the
 * counting wrapper, which includes the reader's read-ahead buffer.
 */
data class ParseStats(
    val emitted: Int = 0,
    val skippedMalformed: Int = 0,
    val truncated: Boolean = false,
    val bytesRead: Long = 0,
    val xxeRejected: Boolean = false,
    val skippedBadTimestamp: Int = 0,
)

/**
 * Streaming M3U playlist parser with hard byte/channel caps.
 *
 * Reads line-by-line, never buffers the whole input, and emits each channel in
 * file order through the callback. Each line is capped at [MAX_LINE_CHARS]
 * while it is read (never materialised whole first): an over-long line stops
 * the parse with `ParseStats.truncated`, the same typed failure as the byte
 * and channel caps.
 *
 * Identity is a 32-char lowercase hex SHA-256 digest (raw URLs and credentials
 * are never exposed in [ParsedChannel.externalId] or logs). It is derived
 * deterministically from channel identity without using global playlist
 * position: `tvg-id` (case-insensitive), else stream URL, else normalized
 * name+group. Duplicate base identities are disambiguated deterministically
 * using secondary channel fields (name, URL, group) and only fall back to a
 * per-identity counter for exact duplicates across all fields.
 *
 * When [selectedGroups] is non-null, channels outside those groups are skipped
 * before [MAX_CHANNELS] is enforced and before identity tracking, so selected
 * groups appearing late in a large playlist are not truncated.
 *
 * The caller owns [InputStream] and is responsible for closing it.
 */
object M3uParser {
    const val MAX_PLAYLIST_BYTES: Long = 50_000_000L
    const val MAX_CHANNELS: Int = 25_000
    const val MAX_FIELD_CHARS: Int = 256
    const val MAX_LINE_CHARS: Int = 64 * 1024
    const val UNCATEGORIZED_GROUP: String = "Uncategorized"

    private val WHITESPACE_RUN = Regex("\\s+")
    private val ATTR_REGEX = Regex("""([A-Za-z0-9_-]+)=("[^"]*"|\S+)""")
    private const val HEX_DIGITS = "0123456789abcdef"

    private class PendingEntry(
        val name: String,
        val tvgId: String?,
        val groupTitle: String,
        val logoUrl: String?,
        val number: Double? = null,
        val headers: MutableMap<String, String> = mutableMapOf(),
    )

    private class CompletedEntry(
        val entry: PendingEntry,
        val streamRef: String,
    )

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var count: Long = 0
            private set

        override fun read(): Int {
            val result = delegate.read()
            if (result >= 0) count++
            return result
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val result = delegate.read(buffer, offset, length)
            if (result > 0) count += result
            return result
        }

        override fun skip(n: Long): Long {
            val result = delegate.skip(n)
            if (result > 0) count += result
            return result
        }

        override fun available(): Int = delegate.available()

        override fun close() = delegate.close()
    }

    private sealed interface BoundedLine {
        data class Text(val value: String) : BoundedLine
        object EndOfStream : BoundedLine
        object TooLong : BoundedLine
    }

    /**
     * Line reader that stops accumulating at [maxChars] instead of
     * materialising a whole (possibly endless) line like `readLine()` would.
     * Line terminators match `readLine()`: `\n`, `\r`, and `\r\n`.
     */
    private class BoundedLineReader(
        private val reader: Reader,
        private val maxChars: Int,
    ) {
        private var pendingChar = NO_PENDING_CHAR

        fun readLine(): BoundedLine {
            val builder = StringBuilder(minOf(maxChars, INITIAL_CAPACITY))
            while (true) {
                val next = nextChar()
                if (next < 0) {
                    return if (builder.isEmpty()) BoundedLine.EndOfStream else BoundedLine.Text(builder.toString())
                }
                when (next.toChar()) {
                    '\n' -> return BoundedLine.Text(builder.toString())
                    '\r' -> {
                        val following = nextChar()
                        if (following != '\n'.code) pendingChar = following
                        return BoundedLine.Text(builder.toString())
                    }
                    else -> {
                        if (builder.length >= maxChars) return BoundedLine.TooLong
                        builder.append(next.toChar())
                    }
                }
            }
        }

        private fun nextChar(): Int {
            val pending = pendingChar
            if (pending != NO_PENDING_CHAR) {
                pendingChar = NO_PENDING_CHAR
                return pending
            }
            return reader.read()
        }

        private companion object {
            const val NO_PENDING_CHAR = -2
            const val INITIAL_CAPACITY = 8192
        }
    }

    suspend fun parse(
        input: InputStream,
        selectedGroups: Set<String>? = null,
        onGroupSeen: ((String) -> Unit)? = null,
        onChannel: suspend (ParsedChannel) -> Unit,
    ): ParseStats {
        val counting = CountingInputStream(input)
        val reader = BoundedLineReader(
            BufferedReader(InputStreamReader(counting, Charsets.UTF_8)),
            MAX_LINE_CHARS,
        )

        var emitted = 0
        var skippedMalformed = 0
        var truncated = false
        var pending: PendingEntry? = null
        var completed: CompletedEntry? = null
        var fallbackGroup: String? = null
        val sha256 = MessageDigest.getInstance("SHA-256")
        val usedExternalIds = HashSet<String>()

        // Emission is deferred by one entry so an #EXTVLCOPT line placed after
        // the URL line still attaches to that entry (the usual placement,
        // between #EXTINF and the URL, attaches to the pending entry).
        suspend fun flushCompleted(): Boolean {
            val done = completed ?: return true
            completed = null
            val effectiveGroup = done.entry.groupTitle.ifBlank { UNCATEGORIZED_GROUP }
            onGroupSeen?.invoke(effectiveGroup)
            if (selectedGroups != null && effectiveGroup !in selectedGroups) {
                return true
            }
            if (emitted >= MAX_CHANNELS) {
                truncated = true
                return false
            }
            val channel = ParsedChannel(
                externalId = computeExternalId(sha256, done.entry, done.streamRef, usedExternalIds),
                name = done.entry.name,
                tvgId = done.entry.tvgId,
                groupTitle = done.entry.groupTitle,
                logoUrl = done.entry.logoUrl,
                streamRef = done.streamRef,
                number = done.entry.number ?: (emitted + 1).toDouble(),
                headers = done.entry.headers.toMap(),
            )
            emitted++
            onChannel(channel)
            return true
        }

        var firstLine = true
        var reachedEof = false
        while (true) {
            val boundedLine = reader.readLine()
            if (boundedLine == BoundedLine.EndOfStream) {
                reachedEof = true
                break
            }
            if (boundedLine == BoundedLine.TooLong) {
                truncated = true
                break
            }
            val rawLine = (boundedLine as BoundedLine.Text).value
            if (counting.count > MAX_PLAYLIST_BYTES) {
                truncated = true
                break
            }
            val line = if (firstLine) {
                firstLine = false
                rawLine.removePrefix("\uFEFF")
            } else {
                rawLine
            }
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            if (!trimmed.startsWith("#")) {
                val pendingEntry = pending
                if (pendingEntry == null) {
                    skippedMalformed++
                } else {
                    completed = CompletedEntry(pendingEntry, trimmed)
                    pending = null
                }
                continue
            }

            when {
                trimmed.startsWith("#EXTM3U") -> Unit
                trimmed.startsWith("#EXTINF:") -> {
                    if (!flushCompleted()) break
                    if (pending != null) {
                        skippedMalformed++
                        pending = null
                    }
                    val parsed = parseExtinf(trimmed, fallbackGroup)
                    if (parsed == null) {
                        skippedMalformed++
                    } else {
                        pending = parsed
                    }
                }
                trimmed.startsWith("#EXTINF") -> skippedMalformed++
                trimmed.startsWith("#EXTGRP:") -> {
                    val title = trimmed.substringAfter(':').trim()
                    val clampedTitle = title.take(MAX_FIELD_CHARS)
                    fallbackGroup = if (clampedTitle.isEmpty()) null else clampedTitle
                }
                trimmed.startsWith("#EXTGRP") -> skippedMalformed++
                trimmed.startsWith("#EXTVLCOPT:") -> {
                    applyVlcOption(trimmed, pending?.headers ?: completed?.entry?.headers)
                }
                trimmed.startsWith("#EXTVLCOPT") -> Unit
                else -> skippedMalformed++
            }
        }

        if (reachedEof && !truncated && pending != null) {
            skippedMalformed++
            pending = null
        }
        flushCompleted()

        return ParseStats(
            emitted = emitted,
            skippedMalformed = skippedMalformed,
            truncated = truncated,
            bytesRead = counting.count,
        )
    }

    private fun parseExtinf(line: String, fallbackGroup: String?): PendingEntry? {
        val rest = line.substringAfter("#EXTINF:")
        var inQuotes = false
        var commaIndex = -1
        for (index in rest.indices) {
            val char = rest[index]
            if (char == '"') {
                inQuotes = !inQuotes
            } else if (char == ',' && !inQuotes) {
                commaIndex = index
                break
            }
        }
        if (commaIndex < 0) return null

        val attrs = mutableMapOf<String, String>()
        for (match in ATTR_REGEX.findAll(rest.substring(0, commaIndex))) {
            val key = match.groupValues[1].lowercase(Locale.ROOT)
            val rawValue = match.groupValues[2]
            val value = if (rawValue.length >= 2 && rawValue.first() == '"' && rawValue.last() == '"') {
                rawValue.substring(1, rawValue.length - 1)
            } else {
                rawValue
            }
            attrs[key] = value
        }

        val displayName = rest.substring(commaIndex + 1).trim()
        val nameSource = displayName.ifEmpty { attrs["tvg-name"]?.trim().orEmpty() }
        if (nameSource.isEmpty()) return null

        return PendingEntry(
            name = nameSource.take(MAX_FIELD_CHARS),
            tvgId = clampedOrNull(attrs["tvg-id"]),
            groupTitle = clampedOrNull(attrs["group-title"]) ?: fallbackGroup.orEmpty(),
            logoUrl = attrs["tvg-logo"]?.trim()?.takeIf { it.isNotEmpty() },
            number = parseChannelNumber(attrs["tvg-chno"]),
        )
    }

    private fun parseChannelNumber(value: String?): Double? {
        val trimmed = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun clampedOrNull(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        return if (trimmed.isEmpty()) null else trimmed.take(MAX_FIELD_CHARS)
    }

    private fun applyVlcOption(line: String, headers: MutableMap<String, String>?) {
        if (headers == null) return
        val rest = line.substringAfter("#EXTVLCOPT:")
        val equalsIndex = rest.indexOf('=')
        if (equalsIndex <= 0) return
        val key = rest.substring(0, equalsIndex).trim().lowercase(Locale.ROOT)
        val value = rest.substring(equalsIndex + 1).trim()
        if (value.isEmpty()) return
        val mapped = when (key) {
            "http-user-agent" -> "User-Agent"
            "http-referrer" -> "Referer"
            else -> return
        }
        headers[mapped] = value
    }

    private fun computeExternalId(
        sha256: MessageDigest,
        entry: PendingEntry,
        streamRef: String,
        usedIds: MutableSet<String>,
    ): String {
        val tvgId = entry.tvgId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val trimmedUrl = streamRef.trim().takeIf { it.isNotEmpty() }
        val normalizedName = entry.name.trim().lowercase(Locale.ROOT).replace(WHITESPACE_RUN, " ")
        val normalizedGroup = entry.groupTitle.trim().lowercase(Locale.ROOT).replace(WHITESPACE_RUN, " ")

        val basePayload = when {
            tvgId != null -> "tvg:$tvgId"
            trimmedUrl != null -> "url:$trimmedUrl"
            else -> "name:$normalizedName\ngroup:$normalizedGroup"
        }

        val primary = sha256Hex32(sha256, basePayload)
        if (usedIds.add(primary)) return primary

        // Disambiguate duplicate base identities deterministically using secondary
        // channel fields (never global playlist position).
        val candidates = buildList {
            if (tvgId != null) {
                add("$basePayload\n$normalizedName")
                if (trimmedUrl != null) {
                    add("$basePayload\n$normalizedName\n$trimmedUrl")
                    add("$basePayload\n$trimmedUrl")
                }
            } else if (trimmedUrl != null) {
                add("$basePayload\n$normalizedName")
                if (normalizedGroup.isNotEmpty()) {
                    add("$basePayload\n$normalizedName\n$normalizedGroup")
                }
            }
        }
        for (candidate in candidates) {
            val id = sha256Hex32(sha256, candidate)
            if (usedIds.add(id)) return id
        }

        // Exact duplicate across all identity fields: deterministic per-identity counter.
        var suffix = 2
        while (true) {
            val id = sha256Hex32(sha256, "$basePayload\n$normalizedName\n#$suffix")
            if (usedIds.add(id)) return id
            suffix++
        }
    }

    private fun sha256Hex32(sha256: MessageDigest, payload: String): String {
        val digest = sha256.digest(payload.toByteArray(Charsets.UTF_8))
        val hex = CharArray(EXTERNAL_ID_HEX_LENGTH)
        for (index in 0 until EXTERNAL_ID_BYTES) {
            val unsigned = digest[index].toInt() and 0xff
            hex[index * 2] = HEX_DIGITS[unsigned ushr 4]
            hex[index * 2 + 1] = HEX_DIGITS[unsigned and 0x0f]
        }
        return String(hex)
    }

    private const val EXTERNAL_ID_BYTES = 16
    private const val EXTERNAL_ID_HEX_LENGTH = 32
}
