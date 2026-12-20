// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.player.LivePerf
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.io.use
import kotlinx.coroutines.CancellationException
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Shared XMLTV guide phase for direct-source imports, extracted from
 * `SourceImporter` (todo 10) so every direct-source importer runs
 * byte-identical EPG behaviour: [XmltvParser] + [EpgMatcher] + staged
 * programme swap.
 *
 * The EPG stream is opened and parsed ONCE: parsed programmes are spooled to
 * a compact temporary binary file while [XmltvParser.parse] collects the
 * `<channel>` map. After parsing completes, truncated/partial downloads,
 * zero-match downloads, and zero-programme downloads clear staging and keep
 * the existing stored guide intact instead of wiping it. Otherwise the spooled
 * programmes are remapped to channel externalIds and passed to
 * [SourceWriter.stageProgrammes] in batches of at most [EPG_BATCH_SIZE],
 * followed by [SourceWriter.commitProgrammeSwap].
 */
internal class SourceEpgImporter(
    private val epgParser: XmltvParser? = null,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val tempDir: File? = null,
) {

    internal data class Result(
        val matched: Int,
        val warning: String?,
    )

    /**
     * Runs the EPG phase when [openEpg] is non-null. A null supplier means no
     * guide was configured: no writer programme calls, matched 0, no warning.
     * Any non-cancellation failure becomes [EPG_WARNING] (and staging is
     * cleared) instead of escaping, so the catalog import never fails on EPG.
     */
    suspend fun import(
        config: SourceConfig,
        channels: List<ParsedChannel>,
        writer: SourceWriter,
        openEpg: (suspend () -> InputStream)?,
    ): Result {
        if (openEpg == null) return Result(matched = 0, warning = null)
        return try {
            importEpg(config, channels, writer, openEpg)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            try {
                writer.clearProgrammeStaging(config.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (clearFailure: Throwable) {
                failure.addSuppressed(clearFailure)
            }
            Result(matched = 0, warning = EPG_WARNING)
        }
    }

    /**
     * Single-pass EPG download and XML parse (see class KDoc).
     */
    private suspend fun importEpg(
        config: SourceConfig,
        channels: List<ParsedChannel>,
        writer: SourceWriter,
        openEpg: suspend () -> InputStream,
    ): Result {
        val parser =
            epgParser ?: XmltvParser { XmlPullParserFactory.newInstance().newPullParser() }
        val spoolFile = File.createTempFile("grainwave-epg-", ".bin", tempDir)
        try {
            val parseStartedNs = System.nanoTime()
            LivePerf.mark("refresh_epg_parse_start")
            var spooledCount = 0
            val tailStreamHolder = arrayOfNulls<TailCapturingInputStream>(1)
            val result =
                openEpg().use { raw ->
                    val sniffed = raw.sniffGzip()
                    val decoded = if (sniffed.gunzipped) GZIPInputStream(sniffed.stream) else sniffed.stream
                    val tailStream = TailCapturingInputStream(decoded, TAIL_BUFFER_BYTES)
                    tailStreamHolder[0] = tailStream
                    decoded.use {
                        DataOutputStream(BufferedOutputStream(spoolFile.outputStream())).use { out ->
                            parser.parse(tailStream, gunzip = false) { programme ->
                                writeProgramme(out, programme)
                                spooledCount++
                            }
                        }
                    }
                }
            if (result.stats.xxeRejected) throw IOException(EPG_XXE_REJECTED)
            val tailStream = tailStreamHolder[0]
            val incompleteXml =
                result.stats.truncated ||
                    (result.stats.bytesRead > 0 && tailStream != null && !tailStream.containsClosingTvTag())
            if (incompleteXml) {
                LivePerf.mark(
                    "refresh_epg_truncated truncated=${result.stats.truncated} " +
                        "bytes=${result.stats.bytesRead} ms=${elapsedMs(parseStartedNs)}",
                )
                writer.clearProgrammeStaging(config.id)
                return Result(matched = 0, warning = EPG_TRUNCATED_WARNING)
            }
            val match = EpgMatcher.match(channels, result.channels)
            LivePerf.mark(
                "refresh_epg_parse_done channels=${result.channels.size} matched=${match.mapping.size} " +
                    "spooled=$spooledCount channelsCapped=${result.channelsCapped} ms=${elapsedMs(parseStartedNs)}",
            )
            if (match.mapping.isEmpty()) {
                // Keep the existing stored guide intact when nothing matched.
                writer.clearProgrammeStaging(config.id)
                return Result(matched = 0, warning = EPG_NO_MATCH_WARNING)
            }
            if (spooledCount == 0) {
                writer.clearProgrammeStaging(config.id)
                return Result(matched = 0, warning = EPG_EMPTY_WARNING)
            }

            val stageStartedNs = System.nanoTime()
            LivePerf.mark("refresh_epg_stage_start")
            var stagedRows = 0L
            var nextProgressAt = EPG_PROGRESS_INTERVAL_ROWS
            val externalIdsByXmltvId = match.mapping.entries.groupBy({ it.value }, { it.key })
            val batch = mutableListOf<ParsedProgramme>()
            DataInputStream(BufferedInputStream(spoolFile.inputStream())).use { input ->
                repeat(spooledCount) {
                    val programme = readProgramme(input)
                    val externalIds = externalIdsByXmltvId[programme.channelExternalId]
                    if (externalIds != null) {
                        for (externalId in externalIds) {
                            batch.add(programme.copy(channelExternalId = externalId))
                            if (batch.size == EPG_BATCH_SIZE) {
                                writer.stageProgrammes(config.id, batch.toList())
                                stagedRows += batch.size
                                batch.clear()
                                if (stagedRows >= nextProgressAt) {
                                    LivePerf.mark(
                                        "refresh_epg_stage_progress staged=$stagedRows " +
                                            "ms=${elapsedMs(stageStartedNs)}",
                                    )
                                    nextProgressAt += EPG_PROGRESS_INTERVAL_ROWS
                                }
                            }
                        }
                    }
                }
            }
            if (batch.isNotEmpty()) {
                writer.stageProgrammes(config.id, batch.toList())
                stagedRows += batch.size
            }
            if (stagedRows == 0L) {
                writer.clearProgrammeStaging(config.id)
                return Result(matched = 0, warning = EPG_EMPTY_WARNING)
            }
            LivePerf.mark(
                "refresh_epg_stage_done staged=$stagedRows ms=${elapsedMs(stageStartedNs)}",
            )
            writer.commitProgrammeSwap(config.id, match.mapping.keys, nowMsProvider())
            val warning = if (result.channelsCapped) EPG_CHANNELS_CAPPED_WARNING else null
            return Result(matched = match.mapping.size, warning = warning)
        } finally {
            spoolFile.delete()
        }
    }

    private fun writeProgramme(out: DataOutputStream, programme: ParsedProgramme) {
        writeString(out, programme.channelExternalId)
        out.writeLong(programme.startUtcMs)
        out.writeLong(programme.endUtcMs)
        writeString(out, programme.title)
        writeNullableString(out, programme.desc)
        out.writeInt(programme.category.size)
        for (cat in programme.category) {
            writeString(out, cat)
        }
        writeNullableString(out, programme.iconUrl)
        var flags = 0
        if (programme.isLive) flags = flags or FLAG_LIVE
        if (programme.isNew) flags = flags or FLAG_NEW
        if (programme.isPremiere) flags = flags or FLAG_PREMIERE
        if (programme.isRepeat) flags = flags or FLAG_REPEAT
        out.writeByte(flags)
    }

    private fun readProgramme(input: DataInputStream): ParsedProgramme {
        val channelExternalId = readString(input)
        val startUtcMs = input.readLong()
        val endUtcMs = input.readLong()
        val title = readString(input)
        val desc = readNullableString(input)
        val categoryCount = input.readInt()
        val categories =
            if (categoryCount == 0) {
                emptyList()
            } else {
                List(categoryCount) { readString(input) }
            }
        val iconUrl = readNullableString(input)
        val flags = input.readByte().toInt()
        return ParsedProgramme(
            channelExternalId = channelExternalId,
            startUtcMs = startUtcMs,
            endUtcMs = endUtcMs,
            title = title,
            desc = desc,
            category = categories,
            iconUrl = iconUrl,
            isLive = (flags and FLAG_LIVE) != 0,
            isNew = (flags and FLAG_NEW) != 0,
            isPremiere = (flags and FLAG_PREMIERE) != 0,
            isRepeat = (flags and FLAG_REPEAT) != 0,
        )
    }

    private fun writeString(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size)
        if (bytes.isNotEmpty()) out.write(bytes)
    }

    private fun readString(input: DataInputStream): String {
        val length = input.readInt()
        if (length == 0) return ""
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun writeNullableString(out: DataOutputStream, value: String?) {
        if (value == null) {
            out.writeBoolean(false)
        } else {
            out.writeBoolean(true)
            writeString(out, value)
        }
    }

    private fun readNullableString(input: DataInputStream): String? =
        if (input.readBoolean()) readString(input) else null

    private fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000L

    /** Keeps the trailing [capacity] bytes read so truncated XMLTV documents (missing `</tv>`) are detected. */
    private class TailCapturingInputStream(
        private val delegate: InputStream,
        private val capacity: Int,
    ) : InputStream() {
        private val ring = ByteArray(capacity)
        private var writePos = 0
        private var filled = 0

        override fun read(): Int {
            val result = delegate.read()
            if (result >= 0) appendByte(result.toByte())
            return result
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = delegate.read(buffer, offset, length)
            if (count > 0) appendRange(buffer, offset, count)
            return count
        }

        override fun skip(n: Long): Long = delegate.skip(n)

        override fun available(): Int = delegate.available()

        override fun close() = delegate.close()

        fun containsClosingTvTag(): Boolean {
            if (filled == 0) return false
            val bytes = ByteArray(filled)
            if (filled < capacity) {
                System.arraycopy(ring, 0, bytes, 0, filled)
            } else {
                val tailLen = capacity - writePos
                System.arraycopy(ring, writePos, bytes, 0, tailLen)
                System.arraycopy(ring, 0, bytes, tailLen, writePos)
            }
            return CLOSING_TV_REGEX.containsMatchIn(String(bytes, Charsets.ISO_8859_1))
        }

        private fun appendByte(byte: Byte) {
            ring[writePos] = byte
            writePos = (writePos + 1) % capacity
            if (filled < capacity) filled++
        }

        private fun appendRange(buffer: ByteArray, offset: Int, count: Int) {
            if (count >= capacity) {
                System.arraycopy(buffer, offset + count - capacity, ring, 0, capacity)
                writePos = 0
                filled = capacity
                return
            }
            val firstPart = minOf(count, capacity - writePos)
            System.arraycopy(buffer, offset, ring, writePos, firstPart)
            val remaining = count - firstPart
            if (remaining > 0) {
                System.arraycopy(buffer, offset + firstPart, ring, 0, remaining)
            }
            writePos = (writePos + count) % capacity
            filled = minOf(filled + count, capacity)
        }
    }

    companion object {
        const val EPG_BATCH_SIZE: Int = 1000

        /** A staging progress marker is emitted each time this many more rows reach the writer. */
        const val EPG_PROGRESS_INTERVAL_ROWS: Long = 50_000L

        const val EPG_WARNING: String = "EPG could not be imported; guide may be incomplete"
        const val EPG_NO_MATCH_WARNING: String = "EPG matched no channels; keeping previous guide"
        const val EPG_TRUNCATED_WARNING: String = "EPG download was incomplete; keeping previous guide"
        const val EPG_CHANNELS_CAPPED_WARNING: String = "EPG channel list exceeded limit; some channels may be missing guide data"
        const val EPG_EMPTY_WARNING: String = "EPG contained no matching programmes; keeping previous guide"

        private const val EPG_XXE_REJECTED = "EPG rejected by XXE guard"
        private const val TAIL_BUFFER_BYTES: Int = 2048
        private const val FLAG_LIVE: Int = 1
        private const val FLAG_NEW: Int = 2
        private const val FLAG_PREMIERE: Int = 4
        private const val FLAG_REPEAT: Int = 8
        private val CLOSING_TV_REGEX = Regex("</\\s*tv\\s*>", RegexOption.IGNORE_CASE)

        /**
         * Builds the EPG opener from a [SourceFetcher], or null when
         * `config.epgUrl` is blank. Non-2xx responses close their body and
         * throw (the failure surfaces only as [EPG_WARNING]).
         */
        fun openEpgFromFetcher(
            config: SourceConfig,
            fetcher: SourceFetcher,
        ): (suspend () -> InputStream)? {
            val epgUrl = config.epgUrl?.trim().orEmpty()
            if (epgUrl.isEmpty()) return null
            return {
                val epgResponse = fetcher.open(epgUrl, config.headers)
                if (epgResponse.status !in 200..299) {
                    epgResponse.body.close()
                    throw IOException("EPG returned HTTP ${epgResponse.status}")
                }
                epgResponse.body
            }
        }
    }
}
