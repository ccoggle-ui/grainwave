// SPDX-License-Identifier: AGPL-3.0-or-later
// allow: SIZE_OK — writer plus its production Room store are one unit; the store abstraction is the test seam.
package app.grainwave.livetv.source

import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.LocalChannelIdAllocator
import app.grainwave.livetv.data.PRUNE_AGE_MS
import app.grainwave.livetv.data.ProgrammeDao
import app.grainwave.livetv.data.assignStableGroupIds
import app.grainwave.livetv.player.LivePerf
import androidx.room.withTransaction
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Room writes [RoomSourceWriter] needs, behind a small interface so JVM
 * tests can substitute a recording fake. The production implementation is
 * [RoomSourceCatalogStore]; it is built only from [LiveCacheDao] /
 * [ProgrammeDao] methods plus raw SQL where no DAO method exists yet
 * (`livetv_sources` metadata update, staging-row queries/deletes) — see
 * [RoomSourceCatalogStore].
 */
interface SourceCatalogStore {
    suspend fun <T> inTransaction(block: suspend () -> T): T

    suspend fun deleteChannels(scope: String)

    suspend fun deleteGroups(scope: String)

    suspend fun insertGroupsChunk(groups: List<LiveGroupEntity>)

    suspend fun insertChannelsChunk(channels: List<LiveChannelEntity>)

    /**
     * Applies the non-null fields to the source's `livetv_sources` row;
     * `lastRefreshMs`/`lastRefreshError` are set to the given value (null
     * clears), the counts keep their stored value when null.
     */
    suspend fun updateSourceMetadata(
        sourceId: SourceId,
        lastRefreshMs: Long?,
        lastRefreshError: String?,
        epgMatchedCount: Int?,
        channelCount: Int?,
    )

    /** Distinct channel externalIds present in the source's staging rows. */
    suspend fun stagedExternalIds(sourceId: SourceId): Set<String>

    suspend fun deleteStagingForChannels(
        sourceId: SourceId,
        externalIds: Set<String>,
    )

    /** Deletes staged rows outside `endUtcMs > earliestEndExclusive && startUtcMs < latestStartExclusive`. */
    suspend fun deleteStagingOutsideWindow(
        sourceId: SourceId,
        earliestEndExclusive: Long,
        latestStartExclusive: Long,
    )

    suspend fun clearProgrammeStaging(sourceId: SourceId)

    /** Atomically replaces the source's programmes with its staged rows. */
    suspend fun swapProgrammes(sourceId: SourceId)
}

/**
 * [SourceWriter] over Room for local (direct) sources.
 *
 * [replaceCatalog] is called exactly once per import with the complete
 * filtered list; this writer inserts that ONE list in chunks of at most
 * [CHUNK_SIZE] rows inside a single transaction (chunking is an insert
 * detail only). Local ids are allocated first via [LocalChannelIdAllocator]
 * using its own transaction runner, so a failed catalog insert leaves id
 * gaps but never reused ids. Rows are written under scope
 * `"src:<sourceId>"` with `channelId = localId.toString()` (a negative Int
 * rendered as a string), `externalId` from the parser identity, `streamRef`
 * stored verbatim (never logged), and `groupId` via the frozen stable-hash
 * mapping ([assignStableGroupIds]).
 *
 * Programmes go through todo 8's [ProgrammeSwapper]: [stageProgrammes]
 * accumulates the importer's 1,000-row batches per source and flushes them
 * to the swapper inside one store transaction per
 * [STAGING_TRANSACTION_ROWS] rows (the swapper still inserts in 1,000-row
 * batches inside that transaction), so a 300k-programme EPG commits staging
 * about a dozen times instead of about 300. A kill mid-staging keeps the
 * already-flushed chunks as partial staging — an accepted state, since the
 * live programme table is only touched by the swap. Matching + remapping to
 * channel externalIds already happened in `SourceImporter`; the swapper
 * enforces the now-6h..now+7d window and the category pipe-join at flush
 * time. [commitProgrammeSwap] flushes any remainder, re-checks the window
 * against its `nowMs`, purges staged rows for channels outside
 * `matchedExternalIds`, then swaps atomically.
 */
class RoomSourceWriter(
    private val store: SourceCatalogStore,
    programmeDao: ProgrammeDao,
    private val allocator: LocalChannelIdAllocator,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
) : SourceWriter {

    private val swapper = ProgrammeSwapper(programmeDao)

    /** Serializes staging-buffer access, flushes and the swap; one writer serves every source. */
    private val stagingMutex = Mutex()

    /** Per-source programmes handed to [stageProgrammes] but not yet flushed to staging. */
    private val stagedBuffers = mutableMapOf<SourceId, MutableList<ParsedProgramme>>()

    override suspend fun replaceCatalog(
        sourceId: SourceId,
        channels: List<ParsedChannel>,
        groups: List<String>,
    ) {
        val startedNs = System.nanoTime()
        LivePerf.mark("refresh_catalog_replace_start rows=${channels.size} groups=${groups.size}")
        // A new catalog starts a new staging run: drop anything an abandoned
        // (e.g. cancelled) earlier run left buffered in memory. Rows already
        // flushed to the staging table are the importer's concern, as before.
        stagingMutex.withLock { stagedBuffers.remove(sourceId) }
        val localIds = allocator.allocate(sourceId, channels.map { it.externalId })
        val groupIds = assignStableGroupIds(groups + channels.map { it.groupTitle })
        val scope = scopeFor(sourceId)
        val groupEntities =
            groups.mapIndexed { index, title ->
                LiveGroupEntity(
                    scope = scope,
                    groupId = groupIds.getValue(title),
                    sortIndex = index,
                    name = title,
                )
            }
        val channelEntities =
            channels.mapIndexed { index, channel ->
                LiveChannelEntity(
                    scope = scope,
                    channelId = localIds.getValue(channel.externalId).toString(),
                    sortIndex = index,
                    number = channel.number,
                    name = channel.name,
                    tvgId = channel.tvgId,
                    groupId = groupIds.getValue(channel.groupTitle),
                    logoUrl = channel.logoUrl,
                    externalId = channel.externalId,
                    streamRef = channel.streamRef,
                )
            }
        store.inTransaction {
            store.deleteChannels(scope)
            store.deleteGroups(scope)
            groupEntities.chunked(CHUNK_SIZE).forEach { store.insertGroupsChunk(it) }
            channelEntities.chunked(CHUNK_SIZE).forEach { store.insertChannelsChunk(it) }
        }
        LivePerf.mark(
            "refresh_catalog_replace_done rows=${channelEntities.size} groups=${groupEntities.size} " +
                "ms=${elapsedMs(startedNs)}",
        )
    }

    override suspend fun stageProgrammes(
        sourceId: SourceId,
        batch: List<ParsedProgramme>,
    ) {
        if (batch.isEmpty()) return
        stagingMutex.withLock {
            val buffer = stagedBuffers.getOrPut(sourceId) { mutableListOf() }
            buffer.addAll(batch)
            if (buffer.size >= STAGING_TRANSACTION_ROWS) {
                flushStagingBufferLocked(sourceId)
            }
        }
    }

    override suspend fun commitProgrammeSwap(
        sourceId: SourceId,
        matchedExternalIds: Set<String>,
        nowMs: Long,
    ) {
        stagingMutex.withLock {
            val startedNs = System.nanoTime()
            flushStagingBufferLocked(sourceId)
            store.deleteStagingOutsideWindow(
                sourceId,
                earliestEndExclusive = nowMs - PRUNE_AGE_MS,
                latestStartExclusive = nowMs + FUTURE_WINDOW_MS,
            )
            val unmatched = store.stagedExternalIds(sourceId) - matchedExternalIds
            if (unmatched.isNotEmpty()) {
                store.deleteStagingForChannels(sourceId, unmatched)
            }
            LivePerf.mark("refresh_pre_swap_cleanup_done ms=${elapsedMs(startedNs)}")
            LivePerf.mark("refresh_swap_start")
            val swapStartedNs = System.nanoTime()
            store.swapProgrammes(sourceId)
            LivePerf.mark("refresh_swap_done ms=${elapsedMs(swapStartedNs)}")
        }
    }

    override suspend fun clearProgrammeStaging(sourceId: SourceId) {
        stagingMutex.withLock {
            stagedBuffers.remove(sourceId)
            store.clearProgrammeStaging(sourceId)
        }
    }

    /**
     * Writes the source's buffered programmes to staging in one store
     * transaction. Must hold [stagingMutex]. The buffer is drained before
     * staging runs, so a failed flush leaves nothing buffered (the swapper
     * clears the staging table itself before rethrowing).
     */
    private suspend fun flushStagingBufferLocked(sourceId: SourceId) {
        val buffered = stagedBuffers.remove(sourceId)
        if (buffered.isNullOrEmpty()) return
        val programmes =
            flow {
                for (programme in buffered) emit(programme)
            }
        val matchedExternalIds = buffered.map { it.channelExternalId }.toSet()
        store.inTransaction {
            swapper.stage(sourceId, programmes, matchedExternalIds, nowMsProvider())
        }
    }

    private fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000L

    override suspend fun updateSourceMetadata(
        sourceId: SourceId,
        lastRefreshMs: Long?,
        lastRefreshError: String?,
        epgMatchedCount: Int?,
        channelCount: Int?,
    ) {
        store.updateSourceMetadata(sourceId, lastRefreshMs, lastRefreshError, epgMatchedCount, channelCount)
    }

    companion object {
        const val CHUNK_SIZE: Int = 500

        /** Rows staged per transaction: staging commits about once per this many rows. */
        const val STAGING_TRANSACTION_ROWS: Int = 25_000

        const val FUTURE_WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1000L

        fun scopeFor(sourceId: SourceId): String = "src:${sourceId.value}"
    }
}

/**
 * Production [SourceCatalogStore] over [LiveTvDatabase].
 *
 * Catalog writes use the existing [LiveCacheDao] methods (delete/insert by
 * scope) and programme writes use [ProgrammeDao] (`clearStaging`, the default
 * `@Transaction swapStagingIntoProgrammes`, wrapped by [swapProgrammes] with
 * the live programme indices dropped before the bulk copy and recreated
 * after it, inside the same transaction). There is no DAO for
 * `livetv_sources` yet (todo 11 owns DAO additions) and no staging-row
 * query/delete-by-channel method, so those three operations use raw SQL via
 * `openHelper` compiled statements — values are always bound, never
 * interpolated. A metadata update for a source with no `livetv_sources` row
 * yet is a no-op (row creation is the wizard's job, todo 16).
 */
class RoomSourceCatalogStore(
    private val database: LiveTvDatabase,
) : SourceCatalogStore {

    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        database.withTransaction { block() }

    override suspend fun deleteChannels(scope: String) {
        database.liveCacheDao().deleteChannels(scope)
    }

    override suspend fun deleteGroups(scope: String) {
        database.liveCacheDao().deleteGroups(scope)
    }

    override suspend fun insertGroupsChunk(groups: List<LiveGroupEntity>) {
        database.liveCacheDao().insertGroups(groups)
    }

    override suspend fun insertChannelsChunk(channels: List<LiveChannelEntity>) {
        database.liveCacheDao().insertChannels(channels)
    }

    override suspend fun updateSourceMetadata(
        sourceId: SourceId,
        lastRefreshMs: Long?,
        lastRefreshError: String?,
        epgMatchedCount: Int?,
        channelCount: Int?,
    ) {
        val sql =
            "UPDATE livetv_sources SET lastRefreshMs = ?, lastRefreshError = ?, " +
                "epgMatchedCount = COALESCE(?, epgMatchedCount), " +
                "channelCount = COALESCE(?, channelCount) WHERE sourceId = ?"
        database.openHelper.writableDatabase.compileStatement(sql).use { statement ->
            bindNullableLong(statement, 1, lastRefreshMs)
            bindNullableString(statement, 2, lastRefreshError)
            bindNullableLong(statement, 3, epgMatchedCount?.toLong())
            bindNullableLong(statement, 4, channelCount?.toLong())
            statement.bindString(5, sourceId.value)
            statement.executeUpdateDelete()
        }
    }

    override suspend fun stagedExternalIds(sourceId: SourceId): Set<String> {
        val sql =
            "SELECT DISTINCT channelExternalId FROM livetv_programmes_staging WHERE sourceId = ?"
        val ids = mutableSetOf<String>()
        database.openHelper.readableDatabase.query(sql, arrayOf<Any?>(sourceId.value)).use { cursor ->
            while (cursor.moveToNext()) {
                if (!cursor.isNull(0)) ids.add(cursor.getString(0))
            }
        }
        return ids
    }

    override suspend fun deleteStagingForChannels(
        sourceId: SourceId,
        externalIds: Set<String>,
    ) {
        val db = database.openHelper.writableDatabase
        for (chunk in externalIds.chunked(CHUNK_SIZE)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val sql =
                "DELETE FROM livetv_programmes_staging WHERE sourceId = ? " +
                    "AND channelExternalId IN ($placeholders)"
            db.compileStatement(sql).use { statement ->
                statement.bindString(1, sourceId.value)
                chunk.forEachIndexed { index, externalId ->
                    statement.bindString(index + 2, externalId)
                }
                statement.executeUpdateDelete()
            }
        }
    }

    override suspend fun deleteStagingOutsideWindow(
        sourceId: SourceId,
        earliestEndExclusive: Long,
        latestStartExclusive: Long,
    ) {
        val sql =
            "DELETE FROM livetv_programmes_staging WHERE sourceId = ? " +
                "AND (endUtcMs <= ? OR startUtcMs >= ?)"
        database.openHelper.writableDatabase.compileStatement(sql).use { statement ->
            statement.bindString(1, sourceId.value)
            statement.bindLong(2, earliestEndExclusive)
            statement.bindLong(3, latestStartExclusive)
            statement.executeUpdateDelete()
        }
    }

    override suspend fun clearProgrammeStaging(sourceId: SourceId) {
        database.programmeDao().clearStaging(sourceId.value)
    }

    override suspend fun swapProgrammes(sourceId: SourceId) {
        // One transaction: drop the two secondary indices on the live table,
        // run the bulk delete + INSERT..SELECT + staging clear, then recreate
        // the indices with the exact names/columns Room generated (schema v3).
        // SQLite DDL is transactional, so a kill mid-swap rolls back to the
        // intact prior table with its indices; the primary key is untouched.
        val dao = database.programmeDao()
        database.withTransaction {
            val db = database.openHelper.writableDatabase
            db.execSQL("DROP INDEX IF EXISTS `index_livetv_programmes_sourceId_channelExternalId_startUtcMs`")
            db.execSQL("DROP INDEX IF EXISTS `index_livetv_programmes_sourceId_endUtcMs_startUtcMs`")
            dao.swapStagingIntoProgrammes(sourceId.value)
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_livetv_programmes_sourceId_channelExternalId_startUtcMs` " +
                    "ON `livetv_programmes` (`sourceId`, `channelExternalId`, `startUtcMs`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_livetv_programmes_sourceId_endUtcMs_startUtcMs` " +
                    "ON `livetv_programmes` (`sourceId`, `endUtcMs`, `startUtcMs`)",
            )
        }
    }

    private fun bindNullableLong(
        statement: androidx.sqlite.db.SupportSQLiteProgram,
        index: Int,
        value: Long?,
    ) {
        if (value == null) statement.bindNull(index) else statement.bindLong(index, value)
    }

    private fun bindNullableString(
        statement: androidx.sqlite.db.SupportSQLiteProgram,
        index: Int,
        value: String?,
    ) {
        if (value == null) statement.bindNull(index) else statement.bindString(index, value)
    }

    private companion object {
        const val CHUNK_SIZE: Int = 500
    }
}
