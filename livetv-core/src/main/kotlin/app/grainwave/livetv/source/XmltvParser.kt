// SPDX-License-Identifier: AGPL-3.0-or-later
// SIZE_OK — single pull-parser state machine; task restricts this parser to this one file.
package app.grainwave.livetv.source

import app.grainwave.livetv.guide.parseGuideInstantMs
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Result of an XMLTV parse: shared [stats] plus every `<channel>` seen, keyed by XMLTV
 * channel id with its first `<display-name>` (the id itself when a channel has none).
 * This map is the input todo 9's EPG matcher expects (`Map<xmltvId, displayName>`).
 */
data class XmltvParseResult(
    val stats: ParseStats,
    val channels: Map<String, String>,
)

/**
 * Streaming XMLTV (EPG) parser over `XmlPullParser`; it never collects
 * programmes — each is emitted through [parse]'s callback as it is read.
 *
 * Safety bounds, all on post-gunzip bytes:
 * - [MAX_EPG_UNCOMPRESSED_BYTES] cap: past it the parse stops and reports
 *   `ParseStats.truncated`.
 * - [MAX_CHANNELS] cap on the collected channel map (matching the M3U
 *   channel cap): past it no further channels are collected, the parse
 *   continues so programmes still stream, and `ParseStats.truncated` reports
 *   the incomplete map. (Stopping the whole parse would discard every
 *   programme after the channels; dropping only the excess channels keeps
 *   the collected map bounded while preserving the programmes.)
 * - [MAX_CATEGORIES_PER_PROGRAMME] cap: extra `<category>` entries on a
 *   programme are dropped.
 * - XXE pre-scan: the first 64 KiB are peeked (mark/reset, nothing consumed) and
 *   rejected case-insensitively when they contain `<!ENTITY` anywhere, or a
 *   `<!DOCTYPE` with an internal subset (a `[` after `<!DOCTYPE` and before its
 *   closing `>`); the parse then emits nothing and reports
 *   `ParseStats.xxeRejected`. A plain `<!DOCTYPE name SYSTEM "...">` or
 *   `<!DOCTYPE name PUBLIC "..." "...">` with no internal subset — as most real
 *   XMLTV files start with (`<!DOCTYPE tv SYSTEM "xmltv.dtd">`) — is allowed.
 *   `FEATURE_PROCESS_DOCDECL` is additionally switched off on the parser (and
 *   factory) where supported, so the external DTD is never fetched or processed;
 *   the parse loop advances with `next()` (not `nextToken()`) and ignores any
 *   non-tag token, so a `DOCDECL` token is skipped safely.
 *
 * `<channel id><display-name>` records the id → first display-name mapping. Programmes
 * carry start/stop/channel attributes plus title/sub-title/desc/category/icon; title and
 * sub-title are clamped to 256 chars (a non-blank sub-title is folded into the title as
 * `"<title>: <sub-title>"` because [ParsedProgramme] has no sub-title field), desc to
 * 2048. Programmes with a blank channel count as malformed; programmes whose start or
 * stop timestamp cannot be parsed count as `skippedBadTimestamp`.
 *
 * Timestamps are XMLTV format (`20261209120000 +0000`, seconds optional, zone optional).
 * [parseGuideInstantMs] does not understand that format, so the value is converted to
 * ISO-8601 and delegated to it; values already in ISO form fall back to it directly.
 *
 * The caller owns [InputStream] and is responsible for closing it. A malformed document
 * stops the parse at the offending token (already-emitted programmes stand) and is
 * counted in `skippedMalformed`; I/O failures (e.g. corrupt gzip) propagate.
 */
class XmltvParser(
    private val parserProvider: () -> XmlPullParser,
) {
    /** Wires [factory] (production: the platform `XmlPullParserFactory.newInstance()`). */
    constructor(factory: XmlPullParserFactory) : this(
        {
            try {
                factory.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            } catch (ignored: Exception) {
                // Feature unsupported on this factory; the pre-scan still guards XXE.
            }
            factory.newPullParser()
        },
    )

    suspend fun parse(
        input: InputStream,
        gunzip: Boolean,
        onProgramme: suspend (ParsedProgramme) -> Unit,
    ): XmltvParseResult {
        val decompressed: InputStream = if (gunzip) GZIPInputStream(input) else input
        val counting = XmltvCountingInputStream(decompressed)
        val buffered = BufferedInputStream(counting, BUFFER_BYTES)

        if (containsXxeDeclaration(buffered)) {
            return XmltvParseResult(
                stats = ParseStats(xxeRejected = true, bytesRead = counting.count),
                channels = emptyMap(),
            )
        }

        val parser = parserProvider()
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (ignored: Exception) {
            // Feature unsupported on this parser; the pre-scan still guards XXE.
        }
        parser.setInput(buffered, null)

        var emitted = 0
        var skippedMalformed = 0
        var skippedBadTimestamp = 0
        var truncated = false
        val channels = LinkedHashMap<String, String>()

        var inChannel = false
        var channelId: String? = null
        var displayName: String? = null

        var inProgramme = false
        var programmeChannel: String? = null
        var programmeStart: String? = null
        var programmeStop: String? = null
        var title: String? = null
        var subTitle: String? = null
        var desc: String? = null
        val categories = mutableListOf<String>()
        var iconUrl: String? = null

        var textElement: String? = null
        var textDepth = 0
        val textBuffer = StringBuilder()

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (counting.count > MAX_EPG_UNCOMPRESSED_BYTES) {
                    truncated = true
                    break
                }
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name?.lowercase(Locale.ROOT).orEmpty()
                        if (textElement != null) {
                            textDepth++
                        } else {
                            when (name) {
                                "channel" -> {
                                    inChannel = true
                                    channelId = parser.getAttributeValue(null, "id")
                                        ?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TITLE_CHARS)
                                    displayName = null
                                }
                                "display-name" -> if (inChannel) {
                                    textElement = name
                                    textBuffer.setLength(0)
                                }
                                "programme" -> {
                                    inProgramme = true
                                    programmeChannel = parser.getAttributeValue(null, "channel")
                                        ?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TITLE_CHARS)
                                    programmeStart = parser.getAttributeValue(null, "start")
                                    programmeStop = parser.getAttributeValue(null, "stop")
                                    title = null
                                    subTitle = null
                                    desc = null
                                    categories.clear()
                                    iconUrl = null
                                }
                                "title", "sub-title", "desc", "category" -> if (inProgramme) {
                                    textElement = name
                                    textBuffer.setLength(0)
                                }
                                "icon" -> if (inProgramme && iconUrl == null) {
                                    iconUrl = parser.getAttributeValue(null, "src")
                                        ?.trim()?.takeIf { it.isNotEmpty() }
                                }
                                else -> Unit
                            }
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        val element = textElement
                        if (element != null) {
                            val chunk = parser.text.orEmpty()
                            val limit = if (element == "desc") MAX_DESC_CHARS else MAX_TITLE_CHARS
                            if (textBuffer.length < limit && chunk.isNotEmpty()) {
                                textBuffer.append(chunk.take(limit - textBuffer.length))
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name?.lowercase(Locale.ROOT).orEmpty()
                        if (textElement != null && textDepth > 0) {
                            textDepth--
                        } else if (textElement != null) {
                            val captured = textBuffer.toString().trim()
                            when (textElement) {
                                "display-name" -> if (displayName == null && captured.isNotEmpty()) {
                                    displayName = captured
                                }
                                "title" -> if (title == null && captured.isNotEmpty()) {
                                    title = captured
                                }
                                "sub-title" -> if (subTitle == null && captured.isNotEmpty()) {
                                    subTitle = captured
                                }
                                "desc" -> if (desc == null && captured.isNotEmpty()) {
                                    desc = captured
                                }
                                "category" -> if (
                                    captured.isNotEmpty() &&
                                    categories.size < MAX_CATEGORIES_PER_PROGRAMME &&
                                    captured !in categories
                                ) {
                                    categories.add(captured)
                                }
                                else -> Unit
                            }
                            textElement = null
                            textBuffer.setLength(0)
                        } else {
                            when (name) {
                                "channel" -> {
                                    val id = channelId
                                    if (inChannel && !id.isNullOrEmpty()) {
                                        when {
                                            id in channels -> Unit
                                            channels.size < MAX_CHANNELS -> channels[id] = displayName ?: id
                                            else -> truncated = true
                                        }
                                    }
                                    inChannel = false
                                    channelId = null
                                    displayName = null
                                }
                                "programme" -> {
                                    if (inProgramme) {
                                        val channel = programmeChannel
                                        val startMs = programmeStart?.let { parseProgrammeInstantMs(it) }
                                        val endMs = programmeStop?.let { parseProgrammeInstantMs(it) }
                                        when {
                                            channel.isNullOrEmpty() -> skippedMalformed++
                                            startMs == null || endMs == null -> skippedBadTimestamp++
                                            else -> {
                                                val effectiveTitle = buildString {
                                                    append(title.orEmpty())
                                                    val sub = subTitle.orEmpty()
                                                    if (sub.isNotEmpty()) {
                                                        if (isNotEmpty()) append(": ")
                                                        append(sub)
                                                    }
                                                }
                                                emitted++
                                                onProgramme(
                                                    ParsedProgramme(
                                                        channelExternalId = channel,
                                                        startUtcMs = startMs,
                                                        endUtcMs = endMs,
                                                        title = effectiveTitle,
                                                        desc = desc,
                                                        category = categories.toList(),
                                                        iconUrl = iconUrl,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                    inProgramme = false
                                    programmeChannel = null
                                    programmeStart = null
                                    programmeStop = null
                                    title = null
                                    subTitle = null
                                    desc = null
                                    categories.clear()
                                    iconUrl = null
                                }
                                else -> Unit
                            }
                        }
                    }
                    else -> Unit
                }
                event = parser.next()
            }
        } catch (ignored: XmlPullParserException) {
            skippedMalformed++
        }

        return XmltvParseResult(
            stats = ParseStats(
                emitted = emitted,
                skippedMalformed = skippedMalformed,
                truncated = truncated,
                bytesRead = counting.count,
                skippedBadTimestamp = skippedBadTimestamp,
            ),
            channels = channels.toMap(),
        )
    }

    /**
     * Peeks at the first [PRESCAN_BYTES] without consuming them (mark/reset). The
     * caller wraps the stream in a buffer larger than the peek window so the mark
     * stays valid for the whole scan.
     *
     * Rejects (returns true) when the peeked prefix contains, case-insensitively:
     * - `<!ENTITY` anywhere, or
     * - a `<!DOCTYPE` with an internal subset: a `[` between `<!DOCTYPE` and its
     *   closing `>` (quoted literals are skipped while scanning, so a `[` inside
     *   a SYSTEM/PUBLIC identifier does not count).
     *
     * A plain `<!DOCTYPE name SYSTEM "...">` / `PUBLIC "..." "...">` with no
     * internal subset is allowed; `FEATURE_PROCESS_DOCDECL` stays off so the
     * external DTD is never fetched.
     */
    private fun containsXxeDeclaration(buffered: BufferedInputStream): Boolean {
        buffered.mark(BUFFER_BYTES)
        val peek = ByteArray(PRESCAN_BYTES)
        var readTotal = 0
        while (readTotal < peek.size) {
            val read = buffered.read(peek, readTotal, peek.size - readTotal)
            if (read < 0) break
            readTotal += read
        }
        buffered.reset()
        if (readTotal == 0) return false
        val head = String(peek, 0, readTotal, Charsets.ISO_8859_1).lowercase(Locale.ROOT)
        if ("<!entity" in head) return true
        val doctype = "<!doctype"
        var searchFrom = 0
        while (true) {
            val start = head.indexOf(doctype, searchFrom)
            if (start < 0) return false
            var quote: Char? = null
            var index = start + doctype.length
            var closed = false
            while (index < head.length) {
                val char = head[index]
                if (quote != null) {
                    if (char == quote) quote = null
                } else when (char) {
                    '"', '\'' -> quote = char
                    '[' -> return true
                    '>' -> {
                        closed = true
                        break
                    }
                }
                index++
            }
            if (!closed) return false
            searchFrom = index + 1
        }
    }

    /** XMLTV timestamps first, ISO-8601 (the gateway format) as a fallback. */
    private fun parseProgrammeInstantMs(value: String): Long? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        return parseXmltvInstantMs(trimmed) ?: parseGuideInstantMs(trimmed)
    }

    /**
     * Parses the XMLTV timestamp shape (`yyyyMMddHHmmss`, seconds optional) with an
     * optional zone (`+0000`, `+00:00`, or `Z`; absent zone means UTC) by converting
     * it to the ISO-8601 shape [parseGuideInstantMs] understands.
     */
    private fun parseXmltvInstantMs(value: String): Long? {
        val split = value.indexOfFirst { it == ' ' || it == '\t' }
        val dateTime = if (split >= 0) value.substring(0, split) else value
        val zone = if (split >= 0) value.substring(split).trim() else ""
        if ((dateTime.length != 14 && dateTime.length != 12) || !dateTime.all { it.isDigit() }) {
            return null
        }
        val isoZone = when {
            zone.isEmpty() -> ""
            zone == "Z" || zone == "z" -> "Z"
            zone.length == 5 && (zone[0] == '+' || zone[0] == '-') &&
                zone.substring(1).all { it.isDigit() } ->
                zone.substring(0, 3) + ":" + zone.substring(3)
            zone.length == 6 && (zone[0] == '+' || zone[0] == '-') && zone[3] == ':' &&
                zone.substring(1, 3).all { it.isDigit() } && zone.substring(4).all { it.isDigit() } ->
                zone
            else -> return null
        }
        val seconds = if (dateTime.length == 14) dateTime.substring(12, 14) else "00"
        val iso = buildString(25) {
            append(dateTime, 0, 4)
            append('-')
            append(dateTime, 4, 6)
            append('-')
            append(dateTime, 6, 8)
            append('T')
            append(dateTime, 8, 10)
            append(':')
            append(dateTime, 10, 12)
            append(':')
            append(seconds)
            append(isoZone)
        }
        return parseGuideInstantMs(iso)
    }

    companion object {
        const val MAX_EPG_UNCOMPRESSED_BYTES: Long = 150_000_000L
        const val MAX_CHANNELS: Int = 25_000
        const val MAX_CATEGORIES_PER_PROGRAMME: Int = 16
        private const val PRESCAN_BYTES: Int = 64 * 1024
        private const val BUFFER_BYTES: Int = 128 * 1024
        private const val MAX_TITLE_CHARS: Int = 256
        private const val MAX_DESC_CHARS: Int = 2048
    }
}

/** Post-gunzip byte counter (mirrors the M3U parser's counting wrapper). */
private class XmltvCountingInputStream(private val delegate: InputStream) : InputStream() {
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
