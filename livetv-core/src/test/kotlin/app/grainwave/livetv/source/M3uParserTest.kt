// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {
    @Test
    fun `BOM and quoted commas in attributes and name`() = runTest {
        val playlist = "\uFEFF#EXTM3U\n" +
            "#EXTINF:-1 tvg-id=\"news1\" tvg-logo=\"http://img.example/logo.png\" " +
            "group-title=\"News\",BBC News, HD\n" +
            "http://user:pass@stream.example/news1.m3u8\n"

        val (channels, stats) = parse(playlist)

        assertEquals(1, stats.emitted)
        assertEquals(0, stats.skippedMalformed)
        assertFalse(stats.truncated)
        val channel = channels.single()
        assertEquals("BBC News, HD", channel.name)
        assertEquals("news1", channel.tvgId)
        assertEquals("News", channel.groupTitle)
        assertEquals("http://img.example/logo.png", channel.logoUrl)
        assertEquals("http://user:pass@stream.example/news1.m3u8", channel.streamRef)
        assertEquals(expectedExternalId("tvg:news1"), channel.externalId)
    }

    @Test
    fun `EXTVLCOPT keeps only user-agent and referrer`() = runTest {
        val playlist = """
            #EXTM3U
            #EXTINF:-1,Header Channel
            #EXTVLCOPT:http-user-agent=UA/1.0
            #EXTVLCOPT:http-referrer=http://ref.example/
            #EXTVLCOPT:Authorization=Bearer secret-token
            #EXTVLCOPT:Cookie=session=abc
            http://stream.example/header.m3u8
            #EXTINF:-1,Trailing Channel
            http://stream.example/trailing.m3u8
            #EXTVLCOPT:http-user-agent=TrailingUA/2.0
        """.trimIndent() + "\n"

        val (channels, stats) = parse(playlist)

        assertEquals(2, stats.emitted)
        assertEquals(
            mapOf("User-Agent" to "UA/1.0", "Referer" to "http://ref.example/"),
            channels[0].headers,
        )
        assertFalse(channels[0].headers.values.any { "secret-token" in it || "abc" in it })
        assertEquals(mapOf("User-Agent" to "TrailingUA/2.0"), channels[1].headers)
    }

    @Test
    fun `EXTGRP is fallback group and group-title attribute wins`() = runTest {
        val playlist = """
            #EXTM3U
            #EXTGRP:Movies
            #EXTINF:-1,First
            http://stream.example/first
            #EXTINF:-1 group-title="Sports",Second
            http://stream.example/second
            #EXTGRP:News
            #EXTINF:-1,Third
            http://stream.example/third
        """.trimIndent() + "\n"

        val (channels, stats) = parse(playlist)

        assertEquals(3, stats.emitted)
        assertEquals(listOf("Movies", "Sports", "News"), channels.map { it.groupTitle })
    }

    @Test
    fun `malformed lines are skipped and counted`() = runTest {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 without-a-comma
            #EXTINF:-1,Good
            http://stream.example/good
            #SOMETHINGUNKNOWN:foo
            #EXTINF
            http://orphan.example/no-pending-entry
            #EXTINF:-1,Good Two
            http://stream.example/good-two
            #EXTINF:-1,No URL At EOF
        """.trimIndent() + "\n"

        val (channels, stats) = parse(playlist)

        assertEquals(2, stats.emitted)
        assertEquals(listOf("Good", "Good Two"), channels.map { it.name })
        // No-comma EXTINF, unknown directive, bare #EXTINF, orphan URL, EXTINF with no URL at EOF.
        assertEquals(5, stats.skippedMalformed)
        assertFalse(stats.truncated)
    }

    @Test
    fun `name tvg-id and group are clamped to 256 chars`() = runTest {
        val longName = "A".repeat(300)
        val longTvgId = "t".repeat(300)
        val longGroup = "G".repeat(300)
        val playlist = "#EXTM3U\n" +
            "#EXTINF:-1 tvg-id=\"$longTvgId\" group-title=\"$longGroup\",$longName\n" +
            "http://stream.example/long\n"

        val (channels, stats) = parse(playlist)

        assertEquals(1, stats.emitted)
        val channel = channels.single()
        assertEquals(256, channel.name.length)
        assertEquals("A".repeat(256), channel.name)
        assertEquals(256, channel.tvgId?.length)
        assertEquals(256, channel.groupTitle.length)
    }

    @Test
    fun `emission stops at the channel cap without consuming a 100k-line stream`() = runTest {
        val totalEntries = 50_000 // 100,000 entry lines, generated on demand.
        var headerPending = true
        var nextEntry = 0
        val generating = GeneratingInputStream {
            when {
                headerPending -> {
                    headerPending = false
                    "#EXTM3U\n"
                }
                nextEntry < totalEntries -> {
                    val index = nextEntry++
                    "#EXTINF:-1,Channel $index\nhttp://stream.example/$index\n"
                }
                else -> null
            }
        }
        val channels = mutableListOf<ParsedChannel>()

        val stats = M3uParser.parse(generating) { channels.add(it) }

        assertEquals(M3uParser.MAX_CHANNELS, stats.emitted)
        assertTrue(stats.truncated)
        assertEquals(25_000, channels.size)
        assertEquals("Channel 0", channels.first().name)
        assertEquals("Channel 24999", channels.last().name)
        assertTrue("generated ${generating.chunksGenerated} of $totalEntries entries", generating.chunksGenerated < totalEntries)
        assertTrue(stats.bytesRead < 64L * totalEntries)
    }

    @Test
    fun `byte cap truncates a counting generating stream`() = runTest {
        val paddingLine = "#" + "p".repeat(4095) + "\n"
        val paddingBytes = paddingLine.toByteArray(Charsets.UTF_8).size.toLong()
        var generatedBytes = 0L
        val totalBytes = 60_000_000L
        val generating = GeneratingInputStream {
            if (generatedBytes >= totalBytes) {
                null
            } else {
                generatedBytes += paddingBytes
                paddingLine
            }
        }
        val channels = mutableListOf<ParsedChannel>()

        val stats = M3uParser.parse(generating) { channels.add(it) }

        assertTrue(stats.truncated)
        assertEquals(0, stats.emitted)
        assertTrue(channels.isEmpty())
        assertTrue("bytesRead=${stats.bytesRead}", stats.bytesRead >= M3uParser.MAX_PLAYLIST_BYTES)
        assertTrue("bytesRead=${stats.bytesRead}", stats.bytesRead < totalBytes)
        assertTrue(generating.bytesProduced < totalBytes)
    }

    @Test
    fun `endless line stops truncated without consuming the stream`() = runTest {
        val endless = EndlessCharInputStream('a')
        val channels = mutableListOf<ParsedChannel>()

        val stats = M3uParser.parse(endless) { channels.add(it) }

        assertTrue(stats.truncated)
        assertEquals(0, stats.emitted)
        assertTrue(channels.isEmpty())
        // The per-line cap stops the read long before the endless input is drained.
        assertTrue(
            "bytesProduced=${endless.bytesProduced}",
            endless.bytesProduced < 1_000_000L,
        )
        assertTrue("bytesRead=${stats.bytesRead}", stats.bytesRead < 1_000_000L)
    }

    @Test
    fun `duplicate tvg-id entries get distinct URL-free external ids`() = runTest {
        val urls = listOf(
            "http://user:pass@stream.example/dup-hd",
            "http://user:pass@stream.example/dup-sd",
            "http://user:pass@stream.example/dup-backup",
        )
        val playlist = """
            #EXTM3U
            #EXTINF:-1 tvg-id="dup1",Channel HD
            ${urls[0]}
            #EXTINF:-1 tvg-id="dup1",Channel SD
            ${urls[1]}
            #EXTINF:-1 tvg-id="dup1",Channel Backup
            ${urls[2]}
        """.trimIndent() + "\n"

        val (channels, stats) = parse(playlist)

        assertEquals(3, stats.emitted)
        val externalIds = channels.map { it.externalId }
        assertEquals(3, externalIds.toSet().size)
        assertEquals(
            listOf(
                expectedExternalId("tvg:dup1"),
                expectedExternalId("tvg:dup1\nchannel sd"),
                expectedExternalId("tvg:dup1\nchannel backup"),
            ),
            externalIds,
        )
        externalIds.forEachIndexed { index, externalId ->
            assertEquals(32, externalId.length)
            assertTrue(externalId.matches(Regex("[0-9a-f]{32}")))
            assertFalse(externalId.contains(urls[index]))
            assertFalse(externalId == urls[index])
            assertFalse(urls.any { it in externalId })
        }
        assertEquals(urls, channels.map { it.streamRef })
    }

    @Test
    fun `inserting or removing an earlier channel does not shift later external ids`() = runTest {
        val original = """
            #EXTM3U
            #EXTINF:-1 tvg-id="tvg-a",Alpha
            http://stream.example/alpha
            #EXTINF:-1,URL Only
            http://stream.example/url-only
        """.trimIndent() + "\n"
        val withPrepended = """
            #EXTM3U
            #EXTINF:-1 tvg-id="new-0",Inserted First
            http://stream.example/inserted
            #EXTINF:-1 tvg-id="tvg-a",Alpha
            http://stream.example/alpha
            #EXTINF:-1,URL Only
            http://stream.example/url-only
        """.trimIndent() + "\n"

        val (origChannels, _) = parse(original)
        val (shiftedChannels, _) = parse(withPrepended)

        assertEquals(2, origChannels.size)
        assertEquals(3, shiftedChannels.size)
        assertEquals(origChannels[0].externalId, shiftedChannels[1].externalId)
        assertEquals(origChannels[1].externalId, shiftedChannels[2].externalId)
        assertEquals(expectedExternalId("tvg:tvg-a"), origChannels[0].externalId)
        assertEquals(expectedExternalId("url:http://stream.example/url-only"), origChannels[1].externalId)
    }

    @Test
    fun `selectedGroups filters before the 25k channel cap so late groups are preserved`() = runTest {
        val earlyCount = M3uParser.MAX_CHANNELS + 500
        val lateCount = 5
        var headerPending = true
        var nextIndex = 0
        val generating = GeneratingInputStream {
            when {
                headerPending -> {
                    headerPending = false
                    "#EXTM3U\n"
                }
                nextIndex < earlyCount -> {
                    val index = nextIndex++
                    "#EXTINF:-1 group-title=\"Early\",Early $index\nhttp://stream.example/e/$index\n"
                }
                nextIndex < earlyCount + lateCount -> {
                    val index = nextIndex++ - earlyCount
                    "#EXTINF:-1 group-title=\"Late\",Late $index\nhttp://stream.example/l/$index\n"
                }
                else -> null
            }
        }
        val channels = mutableListOf<ParsedChannel>()
        val groupsSeen = LinkedHashSet<String>()

        val stats =
            M3uParser.parse(
                input = generating,
                selectedGroups = setOf("Late"),
                onGroupSeen = { groupsSeen.add(it) },
            ) { channels.add(it) }

        assertFalse(stats.truncated)
        assertEquals(lateCount, stats.emitted)
        assertEquals(listOf("Late 0", "Late 1", "Late 2", "Late 3", "Late 4"), channels.map { it.name })
        assertEquals(setOf("Early", "Late"), groupsSeen)
    }

    private suspend fun parse(playlist: String): Pair<List<ParsedChannel>, ParseStats> {
        val channels = mutableListOf<ParsedChannel>()
        val stats = M3uParser.parse(ByteArrayInputStream(playlist.toByteArray(Charsets.UTF_8))) {
            channels.add(it)
        }
        return channels to stats
    }

    private fun expectedExternalId(payload: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }.substring(0, 32)
    }
}

/** Never-ending stream of one repeated byte; tracks how much was actually pulled. */
private class EndlessCharInputStream(char: Char) : InputStream() {
    private val byte = char.code.toByte()

    var bytesProduced: Long = 0
        private set

    override fun read(): Int {
        bytesProduced++
        return byte.toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        buffer.fill(byte, offset, offset + length)
        bytesProduced += length
        return length
    }
}

/** Generates one small chunk at a time; the whole input is never materialised. */
private class GeneratingInputStream(
    private val nextChunk: () -> String?,
) : InputStream() {
    private var buffer: ByteArray = ByteArray(0)
    private var position = 0

    var chunksGenerated: Int = 0
        private set
    var bytesProduced: Long = 0
        private set

    override fun read(): Int {
        val single = ByteArray(1)
        val result = read(single, 0, 1)
        return if (result < 0) -1 else single[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (position >= this.buffer.size) {
            val chunk = nextChunk() ?: return -1
            if (chunk.isEmpty()) continue
            this.buffer = chunk.toByteArray(Charsets.UTF_8)
            position = 0
            chunksGenerated++
        }
        val count = minOf(length, this.buffer.size - position)
        this.buffer.copyInto(buffer, offset, position, position + count)
        position += count
        bytesProduced += count
        return count
    }
}
