// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue(result.stats.truncated)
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

    private suspend fun parse(xml: String): Pair<XmltvParseResult, List<ParsedProgramme>> {
        val programmes = mutableListOf<ParsedProgramme>()
        val result = parser.parse(
            ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)),
            gunzip = false,
        ) { programmes.add(it) }
        return result to programmes
    }
}
