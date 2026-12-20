// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/** Room access for local-source guide programmes, including the staging swap. */
@Dao
interface ProgrammeDao {
    @Query("SELECT * FROM livetv_programmes WHERE sourceId = :sourceId AND channelExternalId IN (:ids) AND endUtcMs > :windowStart AND startUtcMs < :windowEnd ORDER BY channelExternalId ASC, startUtcMs ASC")
    suspend fun getProgrammesInWindow(
        sourceId: String,
        ids: List<String>,
        windowStart: Long,
        windowEnd: Long,
    ): List<LiveProgrammeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStaging(programmes: List<LiveProgrammeStagingEntity>)

    @Query("DELETE FROM livetv_programmes WHERE endUtcMs < :cutoffMs")
    suspend fun deleteEndedBefore(cutoffMs: Long)

    /**
     * Every source id that actually has programmes, via the `(sourceId, ...)`
     * index prefix / primary key. The full-run prune uses this instead of the
     * enabled-source list so disabled and orphaned sources' ended programmes
     * are pruned too, without a full-table scan.
     */
    @Query("SELECT DISTINCT sourceId FROM livetv_programmes")
    suspend fun distinctSourceIds(): List<String>

    /**
     * Indexed per-source prune using `(sourceId, endUtcMs, startUtcMs)` so the
     * refresh loop avoids scanning the entire `livetv_programmes` table.
     */
    @Query("DELETE FROM livetv_programmes WHERE sourceId = :sourceId AND endUtcMs < :cutoffMs")
    suspend fun deleteEndedBeforeForSource(
        sourceId: String,
        cutoffMs: Long,
    )

    @Query("DELETE FROM livetv_programmes_staging WHERE sourceId = :sourceId")
    suspend fun clearStaging(sourceId: String)

    @Query("DELETE FROM livetv_programmes WHERE sourceId = :sourceId")
    suspend fun deleteProgrammesForSource(sourceId: String)

    @Query("INSERT INTO livetv_programmes SELECT * FROM livetv_programmes_staging WHERE sourceId = :sourceId")
    suspend fun insertStagedIntoProgrammes(sourceId: String)

    /**
     * Atomically replaces one source's programmes with its staged rows; other sources are untouched.
     * The production refresh path (RoomSourceCatalogStore.swapProgrammes) wraps this call in one
     * transaction that drops the `(sourceId, endUtcMs, startUtcMs)` secondary index on
     * `livetv_programmes` before it and recreates it after it, so the bulk copy runs without
     * maintaining it. (Schema v4 has no other secondary index on the table: the former
     * `(sourceId, channelExternalId, startUtcMs)` index duplicated a primary-key prefix.)
     */
    @Transaction
    suspend fun swapStagingIntoProgrammes(sourceId: String) {
        deleteProgrammesForSource(sourceId)
        insertStagedIntoProgrammes(sourceId)
        clearStaging(sourceId)
    }
}

/** Room access for stable negative local channel ids, including the global `__counter` row. */
@Dao
interface LocalChannelIdDao {
    @Query("SELECT MIN(localId) FROM livetv_local_ids")
    suspend fun minLocalIdAcrossAllSources(): Int?

    @Query("SELECT * FROM livetv_local_ids WHERE sourceId = '__counter' AND externalId = ''")
    suspend fun getCounterRow(): LiveLocalIdEntity?

    @Query("UPDATE livetv_local_ids SET localId = :localId WHERE sourceId = '__counter' AND externalId = ''")
    suspend fun updateCounter(localId: Int)

    @Query("SELECT * FROM livetv_local_ids WHERE sourceId = :sourceId AND externalId = :externalId")
    suspend fun find(sourceId: String, externalId: String): LiveLocalIdEntity?

    /**
     * Callers must chunk [externalIds] to <= 900 entries (SQLite < 3.32 limits total bind
     * variables per statement to 999 on Android <= 10).
     */
    @Query("SELECT * FROM livetv_local_ids WHERE sourceId = :sourceId AND externalId IN (:externalIds)")
    suspend fun findByExternalIds(sourceId: String, externalIds: List<String>): List<LiveLocalIdEntity>

    // The '__counter' sentinel shares the newest channel's localId, so by-localId lookups must
    // exclude it or they can return the sentinel instead of the channel row.
    @Query("SELECT * FROM livetv_local_ids WHERE localId = :localId AND sourceId != '__counter'")
    suspend fun findByLocalId(localId: Int): LiveLocalIdEntity?

    /**
     * The id rows whose `localId` is in [localIds], in no particular order, never the
     * `'__counter'` sentinel row. Backed by the index on `localId` (schema v9).
     * Callers must chunk [localIds] to <= 900 entries for SQLite < 3.32 compatibility.
     */
    @Query("SELECT * FROM livetv_local_ids WHERE localId IN (:localIds) AND sourceId != '__counter'")
    suspend fun findByLocalIds(localIds: List<Int>): List<LiveLocalIdEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: LiveLocalIdEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<LiveLocalIdEntity>)

    /** Deletes only this source's id rows; the `__counter` row (sourceId `__counter`) is never matched. */
    @Query("DELETE FROM livetv_local_ids WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: String)
}
