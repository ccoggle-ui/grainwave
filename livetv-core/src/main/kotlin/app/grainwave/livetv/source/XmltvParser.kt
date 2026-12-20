// SPDX-License-Identifier: AGPL-3.0-or-later
// SIZE_OK — single pull-parser state machine; task restricts this parser to this one file.
package app.grainwave.livetv.source

import app.grainwave.livetv.guide.epochDaysFromCivil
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
    val channelsCapped: Boolean = false,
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
 *   continues so programmes still stream, and [XmltvParseResult.channelsCapped]
 *   reports the incomplete map without setting `ParseStats.truncated`.
 *   (Stopping the whole parse would discard every programme after the channels;
 *   dropping only the excess channels keeps the collected map bounded while
 *   preserving the programmes.)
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
 * carry start/stop/channel attributes plus title/sub-title/desc/category/icon and presence
 * flags (`live`, `new`, `premiere`, `previously-shown`); title and
 * sub-title are clamped to 256 chars (a non-blank sub-title is folded into the title as
 * `"<title>: <sub-title>"` because [ParsedProgramme] has no sub-title field), desc to
 * 2048. Programmes with a blank channel count as malformed; programmes whose start or
 * stop timestamp cannot be parsed count as `skippedBadTimestamp`.
 *
 * Timestamps are parsed directly from XMLTV format (`yyyyMMddHHmm[ss]` with optional
 * `+HHMM`/`-HHMM`/`+HH:MM`/`-HH:MM`/`Z` zone; absent zone means UTC); ISO-8601 values fall
 * back to [parseGuideInstantMs].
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
    ): XmltvParseResult = parseInternal(input, gunzip, skipProgrammes = false, onProgramme = onProgramme)

    /**
     * Parses only `<channel>` entries and skips `<programme>` element subtrees immediately
     * without parsing timestamps, capturing programme text, or constructing [ParsedProgramme]
     * values. Respects the same XXE pre-scan, byte cap, and [MAX_CHANNELS] cap as [parse].
     */
    suspend fun parseChannelsOnly(
        input: InputStream,
        gunzip: Boolean,
    ): XmltvParseResult = parseInternal(input, gunzip, skipProgrammes = true) { }

    private suspend fun parseInternal(
        input: InputStream,
        gunzip: Boolean,
        skipProgrammes: Boolean,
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
        var channelsCapped = false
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
        var isLive = false
        var isNew = false
        var isPremiere = false
        var isRepeat = false

        var skipProgrammeDepth = 0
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
                if (skipProgrammeDepth > 0) {
                    when (event) {
                        XmlPullParser.START_TAG -> skipProgrammeDepth++
                        XmlPullParser.END_TAG -> skipProgrammeDepth--
                    }
                    event = parser.next()
                    continue
                }
                when (event) {
                    XmlPullParser.START_TAG -> {
                        if (textElement != null) {
                            textDepth++
                        } else {
                            val name = parser.name
                            when {
                                name == null -> Unit
                                skipProgrammes && name.equals(TAG_PROGRAMME, ignoreCase = true) -> {
                                    skipProgrammeDepth = 1
                                }
                                name.equals(TAG_CHANNEL, ignoreCase = true) -> {
                                    inChannel = true
                                    channelId = parser.getAttributeValue(null, "id")
                                        ?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TITLE_CHARS)
                                    displayName = null
                                }
                                inChannel && name.equals(TAG_DISPLAY_NAME, ignoreCase = true) -> {
                                    textElement = TAG_DISPLAY_NAME
                                    textBuffer.setLength(0)
                                }
                                !skipProgrammes && name.equals(TAG_PROGRAMME, ignoreCase = true) -> {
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
                                    isLive = false
                                    isNew = false
                                    isPremiere = false
                                    isRepeat = false
                                }
                                inProgramme && name.equals(TAG_TITLE, ignoreCase = true) -> {
                                    textElement = TAG_TITLE
                                    textBuffer.setLength(0)
                                }
                                inProgramme && name.equals(TAG_SUB_TITLE, ignoreCase = true) -> {
                                    textElement = TAG_SUB_TITLE
                                    textBuffer.setLength(0)
                                }
                                inProgramme && name.equals(TAG_DESC, ignoreCase = true) -> {
                                    textElement = TAG_DESC
                                    textBuffer.setLength(0)
                                }
                                inProgramme && name.equals(TAG_CATEGORY, ignoreCase = true) -> {
                                    textElement = TAG_CATEGORY
                                    textBuffer.setLength(0)
                                }
                                inProgramme && iconUrl == null && name.equals(TAG_ICON, ignoreCase = true) -> {
                                    iconUrl = parser.getAttributeValue(null, "src")
                                        ?.trim()?.takeIf { it.isNotEmpty() }
                                }
                                inProgramme && name.equals(TAG_LIVE, ignoreCase = true) -> {
                                    isLive = true
                                }
                                inProgramme && name.equals(TAG_NEW, ignoreCase = true) -> {
                                    isNew = true
                                }
                                inProgramme && name.equals(TAG_PREMIERE, ignoreCase = true) -> {
                                    isPremiere = true
                                }
                                inProgramme && name.equals(TAG_PREVIOUSLY_SHOWN, ignoreCase = true) -> {
                                    isRepeat = true
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        val element = textElement
                        if (element != null) {
                            val chunk = parser.text
                            if (!chunk.isNullOrEmpty()) {
                                val limit = if (element == TAG_DESC) MAX_DESC_CHARS else MAX_TITLE_CHARS
                                val remaining = limit - textBuffer.length
                                if (remaining > 0) {
                                    textBuffer.append(chunk, 0, minOf(chunk.length, remaining))
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (textElement != null && textDepth > 0) {
                            textDepth--
                        } else if (textElement != null) {
                            val captured = textBuffer.toString().trim()
                            when (textElement) {
                                TAG_DISPLAY_NAME -> if (displayName == null && captured.isNotEmpty()) {
                                    displayName = captured
                                }
                                TAG_TITLE -> if (title == null && captured.isNotEmpty()) {
                                    title = captured
                                }
                                TAG_SUB_TITLE -> if (subTitle == null && captured.isNotEmpty()) {
                                    subTitle = captured
                                }
                                TAG_DESC -> if (desc == null && captured.isNotEmpty()) {
                                    desc = captured
                                }
                                TAG_CATEGORY -> if (
                                    captured.isNotEmpty() &&
                                    categories.size < MAX_CATEGORIES_PER_PROGRAMME &&
                                    captured !in categories
                                ) {
                                    categories.add(captured)
                                }
                            }
                            textElement = null
                            textBuffer.setLength(0)
                        } else {
                            val name = parser.name
                            when {
                                name == null -> Unit
                                inChannel && name.equals(TAG_CHANNEL, ignoreCase = true) -> {
                                    val id = channelId
                                    if (!id.isNullOrEmpty()) {
                                        when {
                                            id in channels -> Unit
                                            channels.size < MAX_CHANNELS -> channels[id] = displayName ?: id
                                            else -> channelsCapped = true
                                        }
                                    }
                                    inChannel = false
                                    channelId = null
                                    displayName = null
                                }
                                inProgramme && name.equals(TAG_PROGRAMME, ignoreCase = true) -> {
                                    val channel = programmeChannel
                                    val startMs = programmeStart?.let { parseProgrammeInstantMs(it) }
                                    val endMs = programmeStop?.let { parseProgrammeInstantMs(it) }
                                    when {
                                        channel.isNullOrEmpty() -> skippedMalformed++
                                        startMs == null || endMs == null -> skippedBadTimestamp++
                                        else -> {
                                            val baseTitle = title.orEmpty()
                                            val sub = subTitle
                                            val effectiveTitle =
                                                if (sub.isNullOrEmpty()) {
                                                    baseTitle
                                                } else if (baseTitle.isEmpty()) {
                                                    sub
                                                } else {
                                                    "$baseTitle: $sub"
                                                }
                                            emitted++
                                            onProgramme(
                                                ParsedProgramme(
                                                    channelExternalId = channel,
                                                    startUtcMs = startMs,
                                                    endUtcMs = endMs,
                                                    title = effectiveTitle,
                                                    desc = desc,
                                                    category = if (categories.isEmpty()) emptyList() else categories.toList(),
                                                    iconUrl = iconUrl,
                                                    isLive = isLive,
                                                    isNew = isNew,
                                                    isPremiere = isPremiere,
                                                    isRepeat = isRepeat,
                                                ),
                                            )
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
                                    isLive = false
                                    isNew = false
                                    isPremiere = false
                                    isRepeat = false
                                }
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
            channelsCapped = channelsCapped,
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
    internal fun parseProgrammeInstantMs(value: String): Long? {
        if (value.isBlank()) return null
        return parseXmltvInstantMs(value) ?: parseGuideInstantMs(value)
    }

    /**
     * Parses the XMLTV timestamp shape (`yyyyMMddHHmm[ss]`, optional zone `+HHMM`, `-HHMM`,
     * `+HH:MM`, `-HH:MM`, `Z`, or absent = UTC) directly with integer arithmetic and
     * [epochDaysFromCivil], allocating nothing.
     */
    internal fun parseXmltvInstantMs(value: String): Long? {
        var start = 0
        var end = value.length
        while (start < end && value[start].isWhitespace()) start++
        while (end > start && value[end - 1].isWhitespace()) end--
        if (start >= end) return null

        var dateTimeEnd = start
        while (dateTimeEnd < end && value[dateTimeEnd] != ' ' && value[dateTimeEnd] != '\t') {
            dateTimeEnd++
        }
        val dateTimeLen = dateTimeEnd - start
        if (dateTimeLen != 14 && dateTimeLen != 12) return null

        val year = parseDigits4(value, start)
        val month = parseDigits2(value, start + 4)
        val day = parseDigits2(value, start + 6)
        val hour = parseDigits2(value, start + 8)
        val minute = parseDigits2(value, start + 10)
        val second = if (dateTimeLen == 14) parseDigits2(value, start + 12) else 0
        if (year < 0 || month < 0 || day < 0 || hour < 0 || minute < 0 || second < 0) return null
        if (month !in 1..12 || hour > 23 || minute > 59 || second > 60) return null
        if (day < 1 || day > maxDaysInMonth(year, month)) return null

        var zoneStart = dateTimeEnd
        while (zoneStart < end && (value[zoneStart] == ' ' || value[zoneStart] == '\t')) {
            zoneStart++
        }
        val offsetMinutes =
            if (zoneStart == end) {
                0
            } else {
                val zoneLen = end - zoneStart
                val first = value[zoneStart]
                when {
                    zoneLen == 1 && (first == 'Z' || first == 'z') -> 0
                    zoneLen == 5 && (first == '+' || first == '-') -> {
                        val offH = parseDigits2(value, zoneStart + 1)
                        val offM = parseDigits2(value, zoneStart + 3)
                        if (offH < 0 || offM < 0 || offH > 23 || offM > 59) return null
                        val sign = if (first == '-') -1 else 1
                        sign * (offH * 60 + offM)
                    }
                    zoneLen == 6 && (first == '+' || first == '-') && value[zoneStart + 3] == ':' -> {
                        val offH = parseDigits2(value, zoneStart + 1)
                        val offM = parseDigits2(value, zoneStart + 4)
                        if (offH < 0 || offM < 0 || offH > 23 || offM > 59) return null
                        val sign = if (first == '-') -1 else 1
                        sign * (offH * 60 + offM)
                    }
                    else -> return null
                }
            }

        return epochDaysFromCivil(year, month, day) * DAY_MS +
            hour * HOUR_MS +
            minute * MINUTE_MS +
            second * 1_000L -
            offsetMinutes * MINUTE_MS
    }

    private fun parseDigits2(value: String, index: Int): Int {
        val d0 = value[index] - '0'
        val d1 = value[index + 1] - '0'
        if (d0 !in 0..9 || d1 !in 0..9) return -1
        return d0 * 10 + d1
    }

    private fun parseDigits4(value: String, index: Int): Int {
        val hi = parseDigits2(value, index)
        val lo = parseDigits2(value, index + 2)
        if (hi < 0 || lo < 0) return -1
        return hi * 100 + lo
    }

    private fun maxDaysInMonth(year: Int, month: Int): Int =
        when (month) {
            2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

    companion object {
        const val MAX_EPG_UNCOMPRESSED_BYTES: Long = 150_000_000L
        const val MAX_CHANNELS: Int = 25_000
        const val MAX_CATEGORIES_PER_PROGRAMME: Int = 16
        private const val PRESCAN_BYTES: Int = 64 * 1024
        private const val BUFFER_BYTES: Int = 128 * 1024
        private const val MAX_TITLE_CHARS: Int = 256
        private const val MAX_DESC_CHARS: Int = 2048
        private const val HOUR_MS: Long = 3_600_000L
        private const val MINUTE_MS: Long = 60_000L
        private const val DAY_MS: Long = 86_400_000L
        private const val TAG_CHANNEL = "channel"
        private const val TAG_DISPLAY_NAME = "display-name"
        private const val TAG_PROGRAMME = "programme"
        private const val TAG_TITLE = "title"
        private const val TAG_SUB_TITLE = "sub-title"
        private const val TAG_DESC = "desc"
        private const val TAG_CATEGORY = "category"
        private const val TAG_ICON = "icon"
        private const val TAG_LIVE = "live"
        private const val TAG_NEW = "new"
        private const val TAG_PREMIERE = "premiere"
        private const val TAG_PREVIOUSLY_SHOWN = "previously-shown"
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
