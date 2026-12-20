// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale
import kotlin.io.use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * M3U import engine: bounded fetch, group pre-selection, staged programme
 * import.
 *
 * The playlist is streamed line-by-line through [M3uParser]. When
 * [selectedGroups] is non-null, channels whose group (group-title, then
 * `#EXTGRP`, else `"Uncategorized"`) is not selected are dropped BEFORE
 * collection, so the collected list stays within the accepted bound
 * ([M3uParser.MAX_CHANNELS]); the raw input is never buffered. When
 * [selectedGroups] is null and the stream exceeds the channel/byte caps,
 * the import aborts with [ImportOutcome.TooManyChannels] having called NO
 * writer methods. Only after the stream ends successfully is
 * [SourceWriter.replaceCatalog] called — exactly once, with the complete
 * filtered list. Any mid-stream failure likewise leaves the writer untouched
 * (the prior catalog stays intact) and returns [ImportOutcome.Failed].
 *
 * The optional EPG phase then runs [XmltvParser] + [EpgMatcher]. The matcher
 * needs the EPG channel map before any programme can be remapped to a
 * channel `externalId`, and the parser only returns that map at the end, so
 * the EPG stream is opened twice (the [openEpg] supplier must hand out a
 * fresh stream per call): pass 1 collects channels and matches, pass 2
 * streams programmes remapped to channel externalIds into
 * [SourceWriter.stageProgrammes] in batches of at most 1,000, followed by
 * [SourceWriter.commitProgrammeSwap]. An EPG failure of any kind clears
 * staging only and the catalog import still succeeds with a warning.
 *
 * Failure phrases are fixed strings: no URL, exception message or other
 * secret-bearing text ever reaches [ImportOutcome] (URLs are never logged).
 *
 * The fetcher-held entry point is [import]; the SAF local-file entry point is
 * [importFromStream] (same core code path). [LiveSourceProvider] wiring via
 * [importInto] uses the constructor [fetcher]; a fetcher-less importer used
 * through [importInto] returns [ImportOutcome.Failed]. Callers own streams
 * handed to [importFromStream] and must not close the ones handed out by an
 * EPG input provider (this importer closes those).
 *
 * The fetch, playlist/EPG body reads and writer calls run on [ioDispatcher]
 * (default [Dispatchers.IO]): reading a fetched stream does socket I/O, so
 * imports are safe to call from a Main-scope coroutine (wizard, Refresh now).
 */
class SourceImporter(
    private val fetcher: SourceFetcher? = null,
    private val epgParser: XmltvParser? = null,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LiveSourceProvider {

    override val kind: SourceKind = SourceKind.M3U

    override suspend fun importInto(
        config: SourceConfig,
        selectedGroups: Set<String>?,
        writer: SourceWriter,
        progress: (Int) -> Unit,
    ): ImportOutcome {
        val sourceFetcher = fetcher ?: return ImportOutcome.Failed(FAILED_NO_FETCHER)
        return import(config, sourceFetcher, selectedGroups, writer, progress)
    }

    suspend fun import(
        config: SourceConfig,
        fetcher: SourceFetcher,
        selectedGroups: Set<String>?,
        writer: SourceWriter,
        onProgress: (Int) -> Unit,
    ): ImportOutcome =
        withContext(ioDispatcher) {
            importInternal(config, fetcher, selectedGroups, writer, onProgress)
        }

    private suspend fun importInternal(
        config: SourceConfig,
        fetcher: SourceFetcher,
        selectedGroups: Set<String>?,
        writer: SourceWriter,
        onProgress: (Int) -> Unit,
    ): ImportOutcome {
        val playlistUrl = config.playlistUrl?.trim().orEmpty()
        if (playlistUrl.isEmpty()) return ImportOutcome.Failed(FAILED_NO_PLAYLIST_URL)
        val isContent = isContentUri(playlistUrl)
        val scheme = playlistUrl.substringBefore(':', "").lowercase(Locale.ROOT)
        if (!isContent && scheme != "http" && scheme != "https") return ImportOutcome.Failed(FAILED_BAD_SCHEME)
        val response =
            try {
                fetcher.open(playlistUrl, config.headers)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                return ImportOutcome.Failed(if (isContent) FAILED_LOCAL_PERMISSION else FAILED_FETCH)
            } catch (_: FileNotFoundException) {
                return ImportOutcome.Failed(if (isContent) FAILED_LOCAL_NOT_FOUND else FAILED_FETCH)
            } catch (failure: Throwable) {
                return ImportOutcome.Failed(if (isContent) FAILED_LOCAL_OPEN else FAILED_FETCH)
            }
        if (response.status !in 200..299) {
            response.body.close()
            return ImportOutcome.Failed("Playlist returned HTTP ${response.status}")
        }
        val openEpg = SourceEpgImporter.openEpgFromFetcher(config, fetcher)
        return response.body.use { stream ->
            importPlaylist(config, stream, selectedGroups, writer, onProgress, openEpg)
        }
    }

    /**
     * SAF overload: imports from a caller-owned playlist [InputStream] (the
     * caller closes it). [epgInputProvider], when non-null, supplies a fresh
     * EPG stream per pass — a SAF caller reopens the picked document for each
     * call; streams it returns are closed by this importer.
     */
    suspend fun importFromStream(
        config: SourceConfig,
        playlist: InputStream,
        selectedGroups: Set<String>?,
        writer: SourceWriter,
        onProgress: (Int) -> Unit = {},
        epgInputProvider: (suspend () -> InputStream)? = null,
    ): ImportOutcome =
        withContext(ioDispatcher) {
            importPlaylist(config, playlist, selectedGroups, writer, onProgress, epgInputProvider)
        }

    private suspend fun importPlaylist(
        config: SourceConfig,
        playlistStream: InputStream,
        selectedGroups: Set<String>?,
        writer: SourceWriter,
        onProgress: (Int) -> Unit,
        openEpg: (suspend () -> InputStream)?,
    ): ImportOutcome {
        val collected = mutableListOf<ParsedChannel>()
        val groupsSeen = LinkedHashSet<String>()
        val counting = CountingInputStream(playlistStream)
        val stats =
            try {
                M3uParser.parse(
                    input = counting,
                    selectedGroups = selectedGroups,
                    onGroupSeen = { groupsSeen.add(it) },
                ) { raw ->
                    val group = raw.groupTitle.ifBlank { UNCATEGORIZED_GROUP }
                    collected.add(if (group == raw.groupTitle) raw else raw.copy(groupTitle = group))
                    onProgress(collected.size)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                return ImportOutcome.Failed(FAILED_READ)
            }
        val overLimit =
            stats.truncated || counting.bytesRead > M3uParser.MAX_PLAYLIST_BYTES
        if (selectedGroups == null && overLimit) {
            return ImportOutcome.TooManyChannels(groupsSeen.toList())
        }
        if (collected.isEmpty()) {
            return ImportOutcome.Failed(
                if (selectedGroups != null) FAILED_NO_MATCHED_CHANNELS else FAILED_NO_CHANNELS,
            )
        }

        val groups = collected.map { it.groupTitle }.distinct()
        try {
            writer.replaceCatalog(config.id, collected.toList(), groups)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            return ImportOutcome.Failed(FAILED_STORE)
        }

        val epgResult = SourceEpgImporter(epgParser, nowMsProvider).import(config, collected, writer, openEpg)

        try {
            writer.updateSourceMetadata(config.id, nowMsProvider(), epgResult.warning, epgResult.matched, collected.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            // The catalog above is already committed; keep it and report a
            // fixed, URL-free failure instead of letting the throw escape.
            return ImportOutcome.Failed(FAILED_METADATA)
        }
        return ImportOutcome.Success(collected.size, groups.size, epgResult.matched, epgResult.warning)
    }

    companion object {
        const val UNCATEGORIZED_GROUP: String = "Uncategorized"
        const val EPG_BATCH_SIZE: Int = SourceEpgImporter.EPG_BATCH_SIZE

        private const val FAILED_NO_FETCHER = "No fetcher configured for this source"
        private const val FAILED_NO_PLAYLIST_URL = "Playlist URL is missing"
        private const val FAILED_BAD_SCHEME = "Playlist URL scheme is not http, https, or content"
        private const val FAILED_FETCH = "Playlist could not be fetched"
        private const val FAILED_LOCAL_PERMISSION = "Permission to read the selected local file was revoked"
        private const val FAILED_LOCAL_NOT_FOUND = "Selected local file could not be found"
        private const val FAILED_LOCAL_OPEN = "Selected local file could not be opened"
        private const val FAILED_READ = "Playlist could not be read"
        private const val FAILED_STORE = "Catalog could not be stored"
        private const val FAILED_METADATA = "Source details could not be saved"
        private const val FAILED_NO_CHANNELS = "Playlist contained no channels"
        private const val FAILED_NO_MATCHED_CHANNELS = "No channels matched the selected groups"
    }
}
