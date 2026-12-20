// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * Runs the REAL kxml2 pull parser (not a fake).
 *
 * Factory choice: the parser provider constructs `org.kxml2.io.KXmlParser` directly.
 * Under Android unit tests (`isReturnDefaultValues=true`) the mockable android.jar
 * `org.xmlpull.v1.XmlPullParserFactory` can shadow kxml2's factory class, and its
 * static `newInstance()` would return a default (null) instead of a real factory, so
 * the test never goes through `XmlPullParserFactory.newInstance(...)`. Production
 * wiring uses the secondary `XmltvParser(factory)` constructor with the platform
 * factory, which the on-device runtime resolves correctly.
 */
class XmltvParserTest {
    private val parser = XmltvParser { KXmlParser() }

    @Test
    fun `channel and programme extraction`() = runTest {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name><display-name>BBC One HD</display-name></channel>
              <channel id="itv1"><display-name>ITV1</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>News at Twelve</title>
                <sub-title>Headlines</sub-title>
                <desc>A midday bulletin.</desc>
                <category>News</category>
                <category>General</category>
                <icon src="http://img.example/news.png"/>
              </programme>
              <programme start="20261209130000 +0000" stop="20261209140000 +0100" channel="itv1">
                <title>Show</title>
              </programme>
            </tv>
        """.trimIndent()

        val (result, programmes) = parse(xml)

        assertEquals(mapOf("bbc1" to "BBC One", "itv1" to "ITV1"), result.channels)
        assertEquals(2, result.stats.emitted)
        assertEquals(0, result.stats.skippedBadTimestamp)
        assertFalse(result.stats.truncated)
        assertFalse(result.channelsCapped)
        assertFalse(result.stats.xxeRejected)

        val news = programmes[0]
        assertEquals("bbc1", news.channelExternalId)
        assertEquals(Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(), news.startUtcMs)
        assertEquals(Instant.parse("2026-12-09T13:00:00Z").toEpochMilli(), news.endUtcMs)
        assertEquals("News at Twelve: Headlines", news.title)
        assertEquals("A midday bulletin.", news.desc)
        assertEquals(listOf("News", "General"), news.category)
        assertEquals("http://img.example/news.png", news.iconUrl)

        val show = programmes[1]
        assertEquals("itv1", show.channelExternalId)
        assertEquals(Instant.parse("2026-12-09T13:00:00Z").toEpochMilli(), show.startUtcMs)
        // 14:00 at +0100 is 13:00 UTC.
        assertEquals(Instant.parse("2026-12-09T13:00:00Z").toEpochMilli(), show.endUtcMs)
        assertEquals("Show", show.title)
        assertEquals(null, show.desc)
        assertEquals(emptyList<String>(), show.category)
        assertEquals(null, show.iconUrl)
    }

    @Test
    fun `gzip wrapped input is decompressed`() = runTest {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Gzipped Show</title>
              </programme>
            </tv>
        """.trimIndent()
        val compressed = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { gzip ->
                gzip.write(xml.toByteArray(Charsets.UTF_8))
            }
            out.toByteArray()
        }

        val programmes = mutableListOf<ParsedProgramme>()
        val result = parser.parse(ByteArrayInputStream(compressed), gunzip = true) { programmes.add(it) }

        // bytesRead counts post-gunzip bytes, so it tracks the XML size, not the gzip blob.
        assertEquals(xml.toByteArray(Charsets.UTF_8).size.toLong(), result.stats.bytesRead)
        assertEquals(1, result.stats.emitted)
        assertEquals(mapOf("bbc1" to "BBC One"), result.channels)
        assertEquals("Gzipped Show", programmes.single().title)
    }

    @Test
    fun `XXE document is rejected emitting nothing`() = runTest {
        val xml = """
            <?xml version="1.0"?>
            <!DOCTYPE tv [ <!DOCTYPE xxe [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]> ]>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Should Not Appear</title>
              </programme>
            </tv>
        """.trimIndent()

        val (result, programmes) = parse(xml)

        assertTrue(result.stats.xxeRejected)
        assertEquals(0, result.stats.emitted)
        assertTrue(programmes.isEmpty())
        assertTrue(result.channels.isEmpty())
    }

    @Test
    fun `plain DOCTYPE SYSTEM file parses programmes normally`() = runTest {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE tv SYSTEM "xmltv.dtd">
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Plain Doctype Show</title>
              </programme>
            </tv>
        """.trimIndent()

        val (result, programmes) = parse(xml)

        assertFalse(result.stats.xxeRejected)
        assertEquals(1, result.stats.emitted)
        assertEquals(mapOf("bbc1" to "BBC One"), result.channels)
        assertEquals(listOf("Plain Doctype Show"), programmes.map { it.title })
    }

    @Test
    fun `DOCTYPE with internal subset is rejected`() = runTest {
        val xml = """
            <?xml version="1.0"?>
            <!DOCTYPE tv [ <!ELEMENT tv ANY> ]>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Should Not Appear</title>
              </programme>
            </tv>
        """.trimIndent()

        val (result, programmes) = parse(xml)

        assertTrue(result.stats.xxeRejected)
        assertEquals(0, result.stats.emitted)
        assertTrue(programmes.isEmpty())
        assertTrue(result.channels.isEmpty())
    }

    @Test
    fun `ENTITY declaration is rejected`() = runTest {
        val xml = """
            <?xml version="1.0"?>
            <!DOCTYPE tv SYSTEM "xmltv.dtd">
            <!entity xxe SYSTEM "file:///etc/passwd">
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Should Not Appear</title>
              </programme>
            </tv>
        """.trimIndent()

        val (result, programmes) = parse(xml)

        assertTrue(result.stats.xxeRejected)
        assertEquals(0, result.stats.emitted)
        assertTrue(programmes.isEmpty())
        assertTrue(result.channels.isEmpty())
    }

    @Test
    fun `desc is clamped to 2048 chars`() = runTest {
        val longDesc = "D".repeat(3000)
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Long Desc</title>
                <desc>$longDesc</desc>
              </programme>
            </tv>
        """.trimIndent()

        val (_, programmes) = parse(xml)

        val programme = programmes.single()
        assertEquals(2048, programme.desc?.length)
        assertEquals("D".repeat(2048), programme.desc)
    }

    @Test
    fun `bad timestamps are skipped and counted`() = runTest {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="not-a-time" stop="20261209130000 +0000" channel="bbc1">
                <title>Broken</title>
              </programme>
              <programme start="20261209130000 +0000" stop="20261209140000 +0000" channel="bbc1">
                <title>Good</title>
              </programme>
            </tv>
        """.trimIndent()

        val (result, programmes) = parse(xml)

        assertEquals(1, result.stats.emitted)
        assertEquals(1, result.stats.skippedBadTimestamp)
        assertEquals(listOf("Good"), programmes.map { it.title })
    }

    @Test
    fun `channel map stops collecting at the cap but programmes still parse`() = runTest {
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><tv>")
            for (index in 0 until XmltvParser.MAX_CHANNELS + 5) {
                append("<channel id=\"ch$index\"><display-name>Channel $index</display-name></channel>")
            }
            append(
                "<programme start=\"20261209120000 +0000\" stop=\"20261209130000 +0000\" channel=\"ch0\">" +
                    "<title>After Cap</title></programme></tv>",
            )
        }

        val (result, programmes) = parse(xml)

        assertEquals(XmltvParser.MAX_CHANNELS, result.channels.size)
        assertFalse(result.stats.truncated)
        assertTrue(result.channelsCapped)
        assertEquals("Channel 0", result.channels["ch0"])
        assertEquals("Channel ${XmltvParser.MAX_CHANNELS - 1}", result.channels["ch${XmltvParser.MAX_CHANNELS - 1}"])
        assertEquals(null, result.channels["ch${XmltvParser.MAX_CHANNELS}"])
        assertEquals(listOf("After Cap"), programmes.map { it.title })
    }

    @Test
    fun `categories beyond the cap are dropped`() = runTest {
        val categoryXml = (0 until XmltvParser.MAX_CATEGORIES_PER_PROGRAMME + 4)
            .joinToString("") { "<category>Cat$it</category>" }
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Many Categories</title>
                $categoryXml
              </programme>
            </tv>
        """.trimIndent()

        val (_, programmes) = parse(xml)

        assertEquals(
            (0 until XmltvParser.MAX_CATEGORIES_PER_PROGRAMME).map { "Cat$it" },
            programmes.single().category,
        )
    }

    @Test
    fun `parseChannelsOnly matches parse channels while skipping interleaved and self-closing programmes`() = runTest {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <TV>
              <CHANNEL id="ch1"><DISPLAY-NAME>One</DISPLAY-NAME><display-name>One Alt</display-name></CHANNEL>
              <PROGRAMME start="not-a-timestamp" stop="bad" channel="ch1">
                <TITLE>Nested <B>HTML</B></TITLE>
                <desc>Ignored description</desc>
                <category>News</category>
              </PROGRAMME>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="ch2"/>
              <channel id="ch2"><display-name>Two</display-name></channel>
              <programme start="20261209140000 +0000" stop="20261209150000 +0000" channel="ch2">
                <title>Later</title>
              </programme>
              <channel id="ch3"/>
            </TV>
        """.trimIndent()

        val (fullResult, _) = parse(xml)
        val channelsOnlyResult = parser.parseChannelsOnly(
            ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)),
            gunzip = false,
        )

        assertEquals(fullResult.channels, channelsOnlyResult.channels)
        assertEquals(mapOf("ch1" to "One", "ch2" to "Two", "ch3" to "ch3"), channelsOnlyResult.channels)
        assertEquals(0, channelsOnlyResult.stats.emitted)
        assertEquals(0, channelsOnlyResult.stats.skippedBadTimestamp)
        assertFalse(channelsOnlyResult.stats.xxeRejected)
        assertFalse(channelsOnlyResult.stats.truncated)
        assertFalse(channelsOnlyResult.channelsCapped)
    }

    @Test
    fun `parseChannelsOnly enforces channel cap and XXE guard`() = runTest {
        val overCapXml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><tv>")
            for (index in 0 until XmltvParser.MAX_CHANNELS + 3) {
                append("<channel id=\"ch$index\"><display-name>Channel $index</display-name></channel>")
            }
            append("<programme start=\"20261209120000 +0000\" stop=\"20261209130000 +0000\" channel=\"ch0\"><title>Show</title></programme></tv>")
        }

        val capped = parser.parseChannelsOnly(
            ByteArrayInputStream(overCapXml.toByteArray(Charsets.UTF_8)),
            gunzip = false,
        )
        assertEquals(XmltvParser.MAX_CHANNELS, capped.channels.size)
        assertFalse(capped.stats.truncated)
        assertTrue(capped.channelsCapped)
        assertEquals(0, capped.stats.emitted)
        assertNull(capped.channels["ch${XmltvParser.MAX_CHANNELS}"])

        val xxeXml = """
            <?xml version="1.0"?>
            <!DOCTYPE tv [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <tv><channel id="bbc1"><display-name>BBC One</display-name></channel></tv>
        """.trimIndent()
        val rejected = parser.parseChannelsOnly(
            ByteArrayInputStream(xxeXml.toByteArray(Charsets.UTF_8)),
            gunzip = false,
        )
        assertTrue(rejected.stats.xxeRejected)
        assertTrue(rejected.channels.isEmpty())
    }

    @Test
    fun `parseXmltvInstantMs parses UTC offsets missing seconds leap years and boundaries`() {
        assertEquals(
            Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 +0000"),
        )
        assertEquals(
            Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 +00:00"),
        )
        assertEquals(
            Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 Z"),
        )
        assertEquals(
            Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 z"),
        )
        assertEquals(
            Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000"),
        )
        assertEquals(
            Instant.parse("2026-12-09T06:30:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 +0530"),
        )
        assertEquals(
            Instant.parse("2026-12-09T17:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 -0500"),
        )
        assertEquals(
            Instant.parse("2026-12-09T10:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 +02:00"),
        )
        assertEquals(
            Instant.parse("2026-12-09T15:30:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20261209120000 -03:30"),
        )
        // Missing seconds (yyyyMMddHHmm)
        assertEquals(
            Instant.parse("2026-12-09T12:34:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("202612091234 +0000"),
        )
        assertEquals(
            Instant.parse("2026-12-09T12:34:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("202612091234"),
        )
        // Leap-year Feb 29
        assertEquals(
            Instant.parse("2024-02-29T23:59:59Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20240229235959 +0000"),
        )
        assertEquals(
            Instant.parse("2000-02-29T00:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20000229000000 Z"),
        )
        // Year boundaries across offsets
        assertEquals(
            Instant.parse("2026-01-01T00:59:59Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20251231235959 -0100"),
        )
        assertEquals(
            Instant.parse("2025-12-31T23:00:00Z").toEpochMilli(),
            parser.parseXmltvInstantMs("20260101000000 +0100"),
        )
    }

    @Test
    fun `parseXmltvInstantMs rejects invalid dates and offsets and ISO-8601 fallback works`() = runTest {
        assertNull(parser.parseXmltvInstantMs(""))
        assertNull(parser.parseXmltvInstantMs("20261301120000 +0000")) // month 13
        assertNull(parser.parseXmltvInstantMs("20260001120000 +0000")) // month 00
        assertNull(parser.parseXmltvInstantMs("20260132120000 +0000")) // day 32
        assertNull(parser.parseXmltvInstantMs("20260100120000 +0000")) // day 00
        assertNull(parser.parseXmltvInstantMs("20250229120000 +0000")) // non-leap Feb 29
        assertNull(parser.parseXmltvInstantMs("19000229120000 +0000")) // non-leap century Feb 29
        assertNull(parser.parseXmltvInstantMs("20260230120000 +0000")) // Feb 30
        assertNull(parser.parseXmltvInstantMs("20260431120000 +0000")) // Apr 31
        assertNull(parser.parseXmltvInstantMs("20261209240000 +0000")) // hour 24
        assertNull(parser.parseXmltvInstantMs("20261209126000 +0000")) // minute 60
        assertNull(parser.parseXmltvInstantMs("20261209120000 +2500")) // offset hour 25
        assertNull(parser.parseXmltvInstantMs("20261209120000 +0060")) // offset min 60
        assertNull(parser.parseXmltvInstantMs("20261209120000 +abcd")) // non-digit offset
        assertNull(parser.parseXmltvInstantMs("20261209120000 UTC")) // unsupported zone name
        assertNull(parser.parseXmltvInstantMs("2026-12-09T12:00:00Z")) // ISO is handled by fallback

        // ISO-8601 fallback through parseProgrammeInstantMs and full XML parse
        assertEquals(
            Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(),
            parser.parseProgrammeInstantMs("2026-12-09T12:00:00Z"),
        )
        val isoXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="2026-12-09T12:00:00+00:00" stop="2026-12-09T13:00:00Z" channel="bbc1">
                <title>ISO Show</title>
              </programme>
            </tv>
        """.trimIndent()
        val (result, programmes) = parse(isoXml)
        assertEquals(1, result.stats.emitted)
        assertEquals(Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(), programmes.single().startUtcMs)
        assertEquals(Instant.parse("2026-12-09T13:00:00Z").toEpochMilli(), programmes.single().endUtcMs)
    }

    @Test
    fun `programme live new premiere and repeat flags are extracted`() = runTest {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="bbc1"><display-name>BBC One</display-name></channel>
              <programme start="20261209120000 +0000" stop="20261209130000 +0000" channel="bbc1">
                <title>Live Match</title>
                <live/>
                <new/>
              </programme>
              <programme start="20261209130000 +0000" stop="20261209140000 +0000" channel="bbc1">
                <title>Series Debut</title>
                <premiere>Season Premiere</premiere>
              </programme>
              <programme start="20261209140000 +0000" stop="20261209150000 +0000" channel="bbc1">
                <title>Classic Episode</title>
                <previously-shown start="20200101000000 +0000" channel="bbc1"/>
              </programme>
              <programme start="20261209150000 +0000" stop="20261209160000 +0000" channel="bbc1">
                <title>Plain Show</title>
              </programme>
            </tv>
        """.trimIndent()

        val (_, programmes) = parse(xml)

        assertEquals(4, programmes.size)

        val liveAndNew = programmes[0]
        assertTrue(liveAndNew.isLive)
        assertTrue(liveAndNew.isNew)
        assertFalse(liveAndNew.isPremiere)
        assertFalse(liveAndNew.isRepeat)

        val premiere = programmes[1]
        assertFalse(premiere.isLive)
        assertFalse(premiere.isNew)
        assertTrue(premiere.isPremiere)
        assertFalse(premiere.isRepeat)

        val repeat = programmes[2]
        assertFalse(repeat.isLive)
        assertFalse(repeat.isNew)
        assertFalse(repeat.isPremiere)
        assertTrue(repeat.isRepeat)

        val plain = programmes[3]
        assertFalse(plain.isLive)
        assertFalse(plain.isNew)
        assertFalse(plain.isPremiere)
        assertFalse(plain.isRepeat)
    }

    private suspend fun parse(xml: String): Pair<XmltvParseResult, List<ParsedProgramme>> {
        val programmes = mutableListOf<ParsedProgramme>()
        val result = parser.parse(
            ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)),
            gunzip = false,
        ) { programmes.add(it) }
        return result to programmes
    }
}
