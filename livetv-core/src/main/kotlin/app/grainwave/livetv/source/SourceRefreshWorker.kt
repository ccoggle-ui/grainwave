// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import android.content.Context
import android.database.Cursor
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.ProgrammeDao
import app.grainwave.livetv.data.ProgrammeMaintenanceDatabase
import app.grainwave.livetv.data.pruneAndMaybeVacuum
import app.grainwave.livetv.security.RedactingUrlFormatter
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Reads the enabled local (non-gateway) sources a refresh run must import,
 * behind a small interface so JVM tests substitute a fake.
 *
 * There is no DAO for `livetv_sources` yet (todo 11 owns DAO additions to
 * `LiveCacheDao.kt`, which this file must not edit), so the production
 * implementation queries the table with bound-argument raw SQL over
 * `openHelper` — the `RoomSourceCatalogStore` / `RoomLocalStreamLookup`
 * precedent — and decodes the JSON columns the same way they do.
 */
interface EnabledSourcesReader {
    /** Every enabled local source, oldest first; the gateway source is never included. */
    suspend fun enabledLocalSources(): List<SourceConfig>
}

/**
 * Production [EnabledSourcesReader] over Room. Raw-SQL work runs on
 * [Dispatchers.IO]. Rows whose stored `kind` does not parse are skipped, as
 * in `RoomLocalStreamLookup`.
 */
class RoomEnabledSourcesReader(
    private val database: LiveTvDatabase,
) : EnabledSourcesReader {
    override suspend fun enabledLocalSources(): List<SourceConfig> =
        withContext(Dispatchers.IO) {
            val sql =
                "SELECT sourceId, kind, label, playlistUrl, epgUrl, credentialRef, enabled, " +
                    "headersJson, hideAdultGroups, adultKeywordsJson, tlsPinSha256, " +
                    "selectedGroupsJson, lastRefreshMs, lastRefreshError, epgMatchedCount, " +
                    "channelCount, createdAtMs FROM livetv_sources " +
                    "WHERE enabled = ? AND sourceId != ? ORDER BY createdAtMs ASC, sourceId ASC"
            val configs = mutableListOf<SourceConfig>()
            database.openHelper.readableDatabase
                .query(sql, arrayOf<Any?>(1, SourceId.GATEWAY.value))
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        decodeConfig(cursor)?.let { config ->
                            if (config.kind != SourceKind.GATEWAY) configs.add(config)
                        }
                    }
                }
            configs
        }

    private fun decodeConfig(cursor: Cursor): SourceConfig? {
        val kind =
            runCatching {
                SourceKind.valueOf(cursor.getString(1).uppercase(Locale.ROOT))
            }.getOrNull() ?: return null
        return SourceConfig(
            id = SourceId(cursor.getString(0)),
            kind = kind,
            label = cursor.getString(2),
            playlistUrl = cursor.stringAt(3),
            epgUrl = cursor.stringAt(4),
            credentialRef = cursor.stringAt(5),
            enabled = cursor.getInt(6) != 0,
            headers = decodeHeaders(cursor.stringAt(7)),
            hideAdultGroups = cursor.getInt(8) != 0,
            adultKeywords = decodeKeywords(cursor.stringAt(9)),
            tlsPinSha256 = cursor.stringAt(10),
            selectedGroups = cursor.stringAt(11)?.let { decodeKeywords(it) },
            lastRefreshMs = cursor.longAt(12),
            lastRefreshError = cursor.stringAt(13),
            epgMatchedCount = cursor.getInt(14),
            channelCount = cursor.getInt(15),
            createdAtMs = cursor.getLong(16),
        )
    }

    private fun Cursor.stringAt(index: Int): String? =
        if (isNull(index)) null else getString(index)

    private fun Cursor.longAt(index: Int): Long? =
        if (isNull(index)) null else getLong(index)

    private fun decodeHeaders(json: String?): Map<String, String> =
        json?.let { runCatching { sourceJson.decodeFromString(HEADERS_SERIALIZER, it) }.getOrDefault(emptyMap()) }
            ?: emptyMap()

    private fun decodeKeywords(json: String?): List<String> =
        json?.let { runCatching { sourceJson.decodeFromString(KEYWORDS_SERIALIZER, it) }.getOrDefault(emptyList()) }
            ?: emptyList()

    private companion object {
        val HEADERS_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        val KEYWORDS_SERIALIZER = ListSerializer(String.serializer())
        val sourceJson = Json {}
    }
}

/**
 * Production [ProgrammeMaintenanceDatabase] over the Room database's
 * `SupportSQLiteDatabase`: the freelist/page counts are `PRAGMA` queries and
 * `VACUUM` runs via `execSQL`. `VACUUM` is only legal outside any transaction,
 * so [vacuum] must never be called from inside a Room transaction block;
 * [SourceRefreshRunner] calls `pruneAndMaybeVacuum` after its writes, outside
 * one.
 */
class RoomProgrammeMaintenanceDatabase(
    private val database: LiveTvDatabase,
) : ProgrammeMaintenanceDatabase {
    override suspend fun freelistPages(): Long = pragmaLong("PRAGMA freelist_count")

    override suspend fun pageCount(): Long = pragmaLong("PRAGMA page_count")

    override suspend fun vacuum() {
        database.openHelper.writableDatabase.execSQL("VACUUM")
    }

    private fun pragmaLong(sql: String): Long =
        database.openHelper.readableDatabase.query(sql, arrayOf<Any?>()).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
        }
}

/**
 * The per-source refresh loop, injectable so JVM tests drive it with fakes
 * and no WorkManager.
 *
 * For every enabled local source (see [EnabledSourcesReader]) the loop runs
 * the importer for that source with the source row's stored
 * `selectedGroups` (`null` = all groups), then prunes and maybe vacuums once
 * for the whole run (`pruneAndMaybeVacuum`, refresh path only).
 *
 * Failure keeps prior data: the importer only replaces the catalog after a
 * successful stream, and this runner never writes the catalog itself. A
 * failed source records `lastRefreshError` redacted via
 * [RedactingUrlFormatter.redactText] (the source's URLs and header values are
 * the secrets) while preserving its stored `lastRefreshMs` and counts, and
 * the loop continues with the next source. On success the runner records
 * `lastRefreshMs`/`epgMatchedCount`/`channelCount` through
 * [SourceWriter.updateSourceMetadata] itself (the concrete importer also
 * writes metadata; the second write carries the same outcome values and
 * guarantees the record even for other [LiveSourceProvider]s), clearing a
 * prior error unless the import reports an EPG warning. A failure while
 * recording an error is swallowed so one broken source cannot stop the rest;
 * a failure of the reader or of the final prune propagates to the caller.
 */
class SourceRefreshRunner(
    private val reader: EnabledSourcesReader,
    private val importerFactory: (SourceConfig) -> LiveSourceProvider,
    private val writer: SourceWriter,
    private val programmeDao: ProgrammeDao,
    private val maintenanceDatabase: ProgrammeMaintenanceDatabase,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun refreshEnabledSources() {
        val sources = reader.enabledLocalSources()
        for (config in sources) {
            refreshOne(config)
        }
        pruneAndMaybeVacuum(programmeDao, maintenanceDatabase, nowMsProvider())
    }

    /**
     * Refreshes only [sourceId], with the same per-source isolation and
     * redacted `lastRefreshError` recording as [refreshEnabledSources], then
     * the same end-of-run prune. A missing, disabled, or gateway source is a
     * no-op: no importer is constructed and no prune runs.
     */
    suspend fun refreshSource(sourceId: SourceId) {
        val config =
            reader.enabledLocalSources().firstOrNull { candidate ->
                candidate.id == sourceId && candidate.enabled && candidate.kind != SourceKind.GATEWAY
            } ?: return
        refreshOne(config)
        pruneAndMaybeVacuum(programmeDao, maintenanceDatabase, nowMsProvider())
    }

    private suspend fun refreshOne(config: SourceConfig) {
        try {
            val outcome =
                importerFactory(config).importInto(
                    config,
                    config.selectedGroups?.toSet(),
                    writer,
                ) { }
            when (outcome) {
                is ImportOutcome.Success -> recordSuccess(config, outcome)
                is ImportOutcome.Failed -> recordFailure(config, outcome.preflightReason)
                is ImportOutcome.TooManyChannels -> recordFailure(config, TOO_MANY_CHANNELS_MESSAGE)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            recordFailure(config, failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName)
        }
    }

    private suspend fun recordSuccess(
        config: SourceConfig,
        outcome: ImportOutcome.Success,
    ) {
        try {
            writer.updateSourceMetadata(
                config.id,
                nowMsProvider(),
                outcome.epgWarning?.let { redact(it, config) },
                outcome.epgMatched,
                outcome.channelCount,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            recordFailure(config, failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName)
        }
    }

    private suspend fun recordFailure(
        config: SourceConfig,
        message: String,
    ) {
        try {
            // Preserve lastRefreshMs: the Room store sets this column to the
            // given value (null clears), and a failure must not make a fresh
            // source look never-refreshed. Null counts keep stored counts.
            writer.updateSourceMetadata(
                config.id,
                config.lastRefreshMs,
                redact(message, config),
                null,
                null,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            // Best-effort: one source's metadata failure must not stop the loop.
        }
    }

    private fun redact(
        text: String,
        config: SourceConfig,
    ): String = RedactingUrlFormatter.redactText(text, secretsOf(config))

    private fun secretsOf(config: SourceConfig): List<String> =
        listOfNotNull(config.playlistUrl, config.epgUrl) + config.headers.values

    companion object {
        const val TOO_MANY_CHANNELS_MESSAGE: String =
            "Playlist contains too many channels; select fewer groups and try again"
    }
}

/**
 * Periodic background worker that refreshes every enabled local source.
 *
 * Mirrors `ReminderNotificationWorker`: WorkManager instantiates the worker
 * by class name (no `koin-androidx-workmanager` dependency in this module),
 * so the collaborators arrive through the process-wide [SourceRefreshDeps]
 * access point instead of the constructor. [SourceModule] installs them when
 * the runner is resolved; until then — and in plain JVM tests — the worker
 * exits successfully without refreshing.
 *
 * Per-source failures are recorded on the source rows by [SourceRefreshRunner]
 * and do not retry the run; only a failure of the run as a whole (the runner
 * throws before recording per-source errors, e.g. the reader or the final
 * prune) returns [Result.retry].
 */
class SourceRefreshWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result {
        val deps = SourceRefreshDeps.snapshot() ?: return Result.success()
        return try {
            deps.runner.refreshEnabledSources()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.retry()
        }
    }
}

/** The collaborators a source-refresh worker run needs. */
data class SourceRefreshDependencySet(
    val runner: SourceRefreshRunner,
)

/**
 * Process-wide access point for the collaborators a WorkManager-instantiated
 * [SourceRefreshWorker] cannot receive through its constructor, mirroring
 * `ReminderWorkerDeps`. `SourceModule` installs them when it builds
 * [SourceRefreshRunner]; until then [snapshot] returns null and the worker
 * exits without refreshing.
 */
object SourceRefreshDeps {
    @Volatile
    private var dependencies: SourceRefreshDependencySet? = null

    /** Installs the collaborators the worker uses; called from `SourceModule`. */
    fun install(runner: SourceRefreshRunner) {
        dependencies = SourceRefreshDependencySet(runner = runner)
    }

    /** The installed collaborators, or null when nothing installed them. */
    fun snapshot(): SourceRefreshDependencySet? = dependencies
}
