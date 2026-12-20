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
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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

    /** Existing channel rows for [scope], used to migrate legacy channel IDs on re-import. */
    suspend fun getExistingChannels(scope: String): List<LiveChannelEntity> = emptyList()

    /**
     * Rewrites legacy `externalId` references (`livetv_local_ids`, `livetv_hidden`,
     * `livetv_fav_list_items`) using [remapping] (`oldExternalId -> newExternalId`) while
     * preserving each row's `localId` so `livetv_favorites` and `livetv_channel_order`
     * remain valid.
     */
    suspend fun migrateExternalIds(
        sourceId: SourceId,
        remapping: Map<String, String>,
    ) = Unit

    /** Per-source EPG time offset in minutes (0 when unknown). */
    suspend fun getEpgOffsetMinutes(sourceId: SourceId): Int = 0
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
        // A new catalog starts a new staging run: clear both buffered in-memory
        // programmes and any leftover staging rows from an earlier killed/cancelled import.
        stagingMutex.withLock {
            stagedBuffers.remove(sourceId)
            store.clearProgrammeStaging(sourceId)
        }
        val scope = scopeFor(sourceId)
        val existingChannels = store.getExistingChannels(scope)
        val legacyRemapping = computeLegacyExternalIdRemapping(existingChannels, channels)
        val groupIds = assignStableGroupIds(groups + channels.map { it.groupTitle })
        val groupEntities =
            groups.mapIndexed { index, title ->
                LiveGroupEntity(
                    scope = scope,
                    groupId = groupIds.getValue(title),
                    sortIndex = index,
                    name = title,
                )
            }
        var writtenChannelCount = 0
        store.inTransaction {
            if (legacyRemapping.isNotEmpty()) {
                store.migrateExternalIds(sourceId, legacyRemapping)
            }
            val localIds = allocator.allocate(sourceId, channels.map { it.externalId })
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
            store.deleteChannels(scope)
            store.deleteGroups(scope)
            groupEntities.chunked(CHUNK_SIZE).forEach { store.insertGroupsChunk(it) }
            channelEntities.chunked(CHUNK_SIZE).forEach { store.insertChannelsChunk(it) }
            writtenChannelCount = channelEntities.size
        }
        LivePerf.mark(
            "refresh_catalog_replace_done rows=$writtenChannelCount groups=${groupEntities.size} " +
                "migrated=${legacyRemapping.size} ms=${elapsedMs(startedNs)}",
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
            val epgOffsetMinutes = store.getEpgOffsetMinutes(sourceId)
            val offsetMs = clampEpgOffsetMinutes(epgOffsetMinutes).toLong() * MINUTE_MS
            flushStagingBufferLocked(sourceId, epgOffsetMinutes)
            store.deleteStagingOutsideWindow(
                sourceId,
                earliestEndExclusive = nowMs - PRUNE_AGE_MS - offsetMs,
                latestStartExclusive = nowMs + FUTURE_WINDOW_MS - offsetMs,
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
    private suspend fun flushStagingBufferLocked(
        sourceId: SourceId,
        epgOffsetMinutes: Int? = null,
    ) {
        val buffered = stagedBuffers.remove(sourceId)
        if (buffered.isNullOrEmpty()) return
        val offsetMinutes = epgOffsetMinutes ?: store.getEpgOffsetMinutes(sourceId)
        val programmes =
            flow {
                for (programme in buffered) emit(programme)
            }
        val matchedExternalIds = buffered.map { it.channelExternalId }.toSet()
        store.inTransaction {
            swapper.stage(sourceId, programmes, matchedExternalIds, nowMsProvider(), offsetMinutes)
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

        const val MINUTE_MS: Long = 60_000L
        const val FUTURE_WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1000L

        fun scopeFor(sourceId: SourceId): String = "src:${sourceId.value}"
    }
}

private val LEGACY_WHITESPACE_RUN = Regex("\\s+")

private fun normalizeKeyPart(value: String): String =
    value.trim().lowercase(Locale.ROOT).replace(LEGACY_WHITESPACE_RUN, " ")

/**
 * Computes a conservative 1-to-1 `oldExternalId -> newExternalId` transition map
 * so users upgrading from `orderIndex`-hashed M3U IDs keep their favorites,
 * hidden channels, custom order, and custom favorite list memberships.
 *
 * Pass 1 matches unique non-blank `streamRef` values across unmatched old and
 * new channels. Pass 2 matches unique non-blank `(tvgId, normalizedName)` pairs
 * among the remainder. Channels whose `externalId` already matches are never
 * touched, so subsequent imports after migration do zero remapping.
 */
internal fun computeLegacyExternalIdRemapping(
    existingChannels: List<LiveChannelEntity>,
    incomingChannels: List<ParsedChannel>,
): Map<String, String> {
    if (existingChannels.isEmpty() || incomingChannels.isEmpty()) return emptyMap()
    val oldExtIds = existingChannels.mapTo(HashSet(existingChannels.size)) { it.externalId }
    val newExtIds = incomingChannels.mapTo(HashSet(incomingChannels.size)) { it.externalId }
    val unmatchedOld = existingChannels.filter { it.externalId.isNotEmpty() && it.externalId !in newExtIds }
    val unmatchedNew = incomingChannels.filter { it.externalId.isNotEmpty() && it.externalId !in oldExtIds }
    if (unmatchedOld.isEmpty() || unmatchedNew.isEmpty()) return emptyMap()

    val remapping = LinkedHashMap<String, String>()
    val usedOld = HashSet<String>()
    val usedNew = HashSet<String>()

    val oldByUrl = unmatchedOld.filter { !it.streamRef.isNullOrBlank() }.groupBy { it.streamRef!!.trim() }
    val newByUrl = unmatchedNew.filter { it.streamRef.isNotBlank() }.groupBy { it.streamRef.trim() }
    for ((url, oldMatches) in oldByUrl) {
        if (oldMatches.size != 1) continue
        val newMatches = newByUrl[url] ?: continue
        if (newMatches.size != 1) continue
        val oldId = oldMatches[0].externalId
        val newId = newMatches[0].externalId
        if (oldId != newId && usedOld.add(oldId) && usedNew.add(newId)) {
            remapping[oldId] = newId
        }
    }

    val remOld = unmatchedOld.filter { it.externalId !in usedOld }
    val remNew = unmatchedNew.filter { it.externalId !in usedNew }
    if (remOld.isNotEmpty() && remNew.isNotEmpty()) {
        val oldByTvgName =
            remOld.filter { !it.tvgId.isNullOrBlank() }
                .groupBy { normalizeKeyPart(it.tvgId!!) to normalizeKeyPart(it.name) }
        val newByTvgName =
            remNew.filter { !it.tvgId.isNullOrBlank() }
                .groupBy { normalizeKeyPart(it.tvgId!!) to normalizeKeyPart(it.name) }
        for ((key, oldMatches) in oldByTvgName) {
            if (oldMatches.size != 1) continue
            val newMatches = newByTvgName[key] ?: continue
            if (newMatches.size != 1) continue
            val oldId = oldMatches[0].externalId
            val newId = newMatches[0].externalId
            if (oldId != newId && usedOld.add(oldId) && usedNew.add(newId)) {
                remapping[oldId] = newId
            }
        }
    }

    return remapping
}

/**
 * Production [SourceCatalogStore] over [LiveTvDatabase].
 *
 * Catalog writes use the existing [LiveCacheDao] methods (delete/insert by
 * scope) and programme writes use [ProgrammeDao] (`clearStaging`, the default
 * `@Transaction swapStagingIntoProgrammes`, wrapped by [swapProgrammes] with
 * the live programme `(sourceId, endUtcMs, startUtcMs)` index dropped before
 * the bulk copy and recreated after it, inside the same transaction). There is no DAO for
 * `livetv_sources` yet (todo 11 owns DAO additions) and no staging-row
 * query/delete-by-channel method, so those three operations use raw SQL via
 * `openHelper` compiled statements — values are always bound, never
 * interpolated. A metadata update for a source with no `livetv_sources` row
 * yet is a no-op (row creation is the wizard's job, todo 16).
 */
class RoomSourceCatalogStore(
    private val database: LiveTvDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SourceCatalogStore {

    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        withContext(ioDispatcher) {
            database.withTransaction { block() }
        }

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

    override suspend fun getExistingChannels(scope: String): List<LiveChannelEntity> =
        withContext(ioDispatcher) {
            database.liveCacheDao().getChannels(scope)
        }

    override suspend fun getEpgOffsetMinutes(sourceId: SourceId): Int =
        withContext(ioDispatcher) {
            database.liveCacheDao().getSource(sourceId.value)?.epgOffsetMinutes ?: 0
        }

    override suspend fun migrateExternalIds(
        sourceId: SourceId,
        remapping: Map<String, String>,
    ) {
        if (remapping.isEmpty()) return
        withContext(ioDispatcher) {
            val db = database.openHelper.writableDatabase
            val updateLocalId = db.compileStatement(
                "UPDATE OR IGNORE livetv_local_ids SET externalId = ? WHERE sourceId = ? AND externalId = ?",
            )
            val deleteLocalId = db.compileStatement(
                "DELETE FROM livetv_local_ids WHERE sourceId = ? AND externalId = ?",
            )
            val updateHidden = db.compileStatement(
                "UPDATE OR IGNORE livetv_hidden SET `key` = ? WHERE sourceId = ? AND kind = 'CHANNEL' AND `key` = ?",
            )
            val deleteHidden = db.compileStatement(
                "DELETE FROM livetv_hidden WHERE sourceId = ? AND kind = 'CHANNEL' AND `key` = ?",
            )
            val updateFavListItem = db.compileStatement(
                "UPDATE OR IGNORE livetv_fav_list_items SET channelKey = ? WHERE sourceId = ? AND channelKey = ?",
            )
            val deleteFavListItem = db.compileStatement(
                "DELETE FROM livetv_fav_list_items WHERE sourceId = ? AND channelKey = ?",
            )
            try {
                for ((oldId, newId) in remapping) {
                    if (oldId == newId || oldId.isEmpty() || newId.isEmpty()) continue
                    updateLocalId.bindString(1, newId)
                    updateLocalId.bindString(2, sourceId.value)
                    updateLocalId.bindString(3, oldId)
                    updateLocalId.executeUpdateDelete()
                    deleteLocalId.bindString(1, sourceId.value)
                    deleteLocalId.bindString(2, oldId)
                    deleteLocalId.executeUpdateDelete()

                    updateHidden.bindString(1, newId)
                    updateHidden.bindString(2, sourceId.value)
                    updateHidden.bindString(3, oldId)
                    updateHidden.executeUpdateDelete()
                    deleteHidden.bindString(1, sourceId.value)
                    deleteHidden.bindString(2, oldId)
                    deleteHidden.executeUpdateDelete()

                    updateFavListItem.bindString(1, newId)
                    updateFavListItem.bindString(2, sourceId.value)
                    updateFavListItem.bindString(3, oldId)
                    updateFavListItem.executeUpdateDelete()
                    deleteFavListItem.bindString(1, sourceId.value)
                    deleteFavListItem.bindString(2, oldId)
                    deleteFavListItem.executeUpdateDelete()
                }
            } finally {
                updateLocalId.close()
                deleteLocalId.close()
                updateHidden.close()
                deleteHidden.close()
                updateFavListItem.close()
                deleteFavListItem.close()
                database.invalidationTracker.refreshAsync()
            }
        }
    }

    override suspend fun updateSourceMetadata(
        sourceId: SourceId,
        lastRefreshMs: Long?,
        lastRefreshError: String?,
        epgMatchedCount: Int?,
        channelCount: Int?,
    ) {
        withContext(ioDispatcher) {
            val sql =
                "UPDATE livetv_sources SET lastRefreshMs = ?, lastRefreshError = ?, " +
                    "epgMatchedCount = COALESCE(?, epgMatchedCount), " +
                    "channelCount = COALESCE(?, channelCount) WHERE sourceId = ?"
            val updated =
                database.openHelper.writableDatabase.compileStatement(sql).use { statement ->
                    bindNullableLong(statement, 1, lastRefreshMs)
                    bindNullableString(statement, 2, lastRefreshError)
                    bindNullableLong(statement, 3, epgMatchedCount?.toLong())
                    bindNullableLong(statement, 4, channelCount?.toLong())
                    statement.bindString(5, sourceId.value)
                    statement.executeUpdateDelete()
                }
            if (updated > 0) {
                database.invalidationTracker.refreshAsync()
            }
        }
    }

    override suspend fun stagedExternalIds(sourceId: SourceId): Set<String> =
        withContext(ioDispatcher) {
            val sql =
                "SELECT DISTINCT channelExternalId FROM livetv_programmes_staging WHERE sourceId = ?"
            val ids = mutableSetOf<String>()
            database.openHelper.readableDatabase.query(sql, arrayOf<Any?>(sourceId.value)).use { cursor ->
                while (cursor.moveToNext()) {
                    if (!cursor.isNull(0)) ids.add(cursor.getString(0))
                }
            }
            ids
        }

    override suspend fun deleteStagingForChannels(
        sourceId: SourceId,
        externalIds: Set<String>,
    ) {
        withContext(ioDispatcher) {
            val db = database.openHelper.writableDatabase
            var deleted = 0
            for (chunk in externalIds.chunked(CHUNK_SIZE)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val sql =
                    "DELETE FROM livetv_programmes_staging WHERE sourceId = ? " +
                        "AND channelExternalId IN ($placeholders)"
                deleted += db.compileStatement(sql).use { statement ->
                    statement.bindString(1, sourceId.value)
                    chunk.forEachIndexed { index, externalId ->
                        statement.bindString(index + 2, externalId)
                    }
                    statement.executeUpdateDelete()
                }
            }
            if (deleted > 0) {
                database.invalidationTracker.refreshAsync()
            }
        }
    }

    override suspend fun deleteStagingOutsideWindow(
        sourceId: SourceId,
        earliestEndExclusive: Long,
        latestStartExclusive: Long,
    ) {
        withContext(ioDispatcher) {
            val sql =
                "DELETE FROM livetv_programmes_staging WHERE sourceId = ? " +
                    "AND (endUtcMs <= ? OR startUtcMs >= ?)"
            val deleted =
                database.openHelper.writableDatabase.compileStatement(sql).use { statement ->
                    statement.bindString(1, sourceId.value)
                    statement.bindLong(2, earliestEndExclusive)
                    statement.bindLong(3, latestStartExclusive)
                    statement.executeUpdateDelete()
                }
            if (deleted > 0) {
                database.invalidationTracker.refreshAsync()
            }
        }
    }

    override suspend fun clearProgrammeStaging(sourceId: SourceId) {
        withContext(ioDispatcher) {
            database.programmeDao().clearStaging(sourceId.value)
        }
    }

    override suspend fun swapProgrammes(sourceId: SourceId) {
        // Keep the secondary index intact during swap: dropping and recreating a
        // table-wide index rebuilds it across every other source's rows too.
        // `CREATE INDEX IF NOT EXISTS` is a cheap no-op when present and ensures
        // the schema index exists if it was ever missing.
        withContext(ioDispatcher) {
            val dao = database.programmeDao()
            database.withTransaction {
                dao.swapStagingIntoProgrammes(sourceId.value)
                database.openHelper.writableDatabase.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_livetv_programmes_sourceId_endUtcMs_startUtcMs` " +
                        "ON `livetv_programmes` (`sourceId`, `endUtcMs`, `startUtcMs`)",
                )
            }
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
