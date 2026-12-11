// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.player.LivePerf
import java.io.IOException
import java.io.InputStream
import kotlin.io.use
import kotlinx.coroutines.CancellationException
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Shared XMLTV guide phase for direct-source imports, extracted from
 * `SourceImporter` (todo 10) so every direct-source importer runs
 * byte-identical EPG behaviour: [XmltvParser] + [EpgMatcher] + staged
 * programme swap.
 *
 * The matcher needs the EPG channel map before any programme can be remapped
 * to a channel `externalId`, and the parser only returns that map at the end,
 * so the EPG stream is opened twice (the `openEpg` supplier must hand out a
 * fresh stream per call): pass 1 collects channels and matches, pass 2
 * streams programmes remapped to channel externalIds into
 * [SourceWriter.stageProgrammes] in batches of at most
 * [EPG_BATCH_SIZE], followed by
 * [SourceWriter.commitProgrammeSwap]. An EPG failure of any kind clears
 * staging only; the caller still succeeds with [Result.warning] set.
 */
internal class SourceEpgImporter(
    private val epgParser: XmltvParser? = null,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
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
            Result(matched = importEpg(config, channels, writer, openEpg), warning = null)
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
     * Two EPG passes (see class KDoc). Returns the number of matched channels
     * ([MatchResult.mapping] size). Programmes reach the writer already
     * remapped to channel externalIds, in batches of at most
     * [EPG_BATCH_SIZE]; the now-6h..now+7d window is enforced at
     * staging by the writer (todo 8's swapper in `RoomSourceWriter`).
     */
    private suspend fun importEpg(
        config: SourceConfig,
        channels: List<ParsedChannel>,
        writer: SourceWriter,
        openEpg: suspend () -> InputStream,
    ): Int {
        val parser =
            epgParser ?: XmltvParser { XmlPullParserFactory.newInstance().newPullParser() }
        val pass1StartedNs = System.nanoTime()
        LivePerf.mark("refresh_epg_pass1_start")
        val epgChannels =
            openEpg().use { raw ->
                val sniffed = raw.sniffGzip()
                val result = parser.parseChannelsOnly(sniffed.stream, sniffed.gunzipped)
                if (result.stats.xxeRejected) throw IOException(EPG_XXE_REJECTED)
                result.channels
            }
        val match = EpgMatcher.match(channels, epgChannels)
        LivePerf.mark(
            "refresh_epg_pass1_done channels=${epgChannels.size} matched=${match.mapping.size} " +
                "ms=${elapsedMs(pass1StartedNs)}",
        )
        if (match.mapping.isEmpty()) {
            writer.commitProgrammeSwap(config.id, match.mapping.keys, nowMsProvider())
            return 0
        }
        val pass2StartedNs = System.nanoTime()
        LivePerf.mark("refresh_epg_pass2_start")
        var stagedRows = 0L
        var nextProgressAt = EPG_PROGRESS_INTERVAL_ROWS
        val externalIdsByXmltvId = match.mapping.entries.groupBy({ it.value }, { it.key })
        val batch = mutableListOf<ParsedProgramme>()
        openEpg().use { raw ->
            val sniffed = raw.sniffGzip()
            val result =
                parser.parse(sniffed.stream, sniffed.gunzipped) { programme ->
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
                                        "refresh_epg_pass2_progress staged=$stagedRows " +
                                            "ms=${elapsedMs(pass2StartedNs)}",
                                    )
                                    nextProgressAt += EPG_PROGRESS_INTERVAL_ROWS
                                }
                            }
                        }
                    }
                }
            if (result.stats.xxeRejected) throw IOException(EPG_XXE_REJECTED)
        }
        if (batch.isNotEmpty()) {
            writer.stageProgrammes(config.id, batch.toList())
            stagedRows += batch.size
        }
        LivePerf.mark(
            "refresh_epg_pass2_done staged=$stagedRows ms=${elapsedMs(pass2StartedNs)}",
        )
        writer.commitProgrammeSwap(config.id, match.mapping.keys, nowMsProvider())
        return match.mapping.size
    }

    private fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000L

    companion object {
        const val EPG_BATCH_SIZE: Int = 1000

        /** A pass-2 progress marker is emitted each time this many more rows reach the writer. */
        const val EPG_PROGRESS_INTERVAL_ROWS: Long = 50_000L

        const val EPG_WARNING: String = "EPG could not be imported; guide may be incomplete"

        private const val EPG_XXE_REJECTED = "EPG rejected by XXE guard"

        /**
         * Builds the fresh-stream-per-pass EPG opener from a [SourceFetcher],
         * or null when `config.epgUrl` is blank. Non-2xx responses close their
         * body and throw (the failure surfaces only as [EPG_WARNING]).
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
