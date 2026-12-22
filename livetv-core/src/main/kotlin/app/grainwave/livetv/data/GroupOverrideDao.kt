// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Room access for per-device channel group overrides in `livetv_group_overrides`.
 *
 * Every row is keyed by `(scope, groupId)` matching `livetv_groups`. Negative `groupId` values
 * (merged gateway groups) work normally.
 */
@Dao
interface GroupOverrideDao {
    @Query(
        "SELECT * FROM livetv_group_overrides WHERE scope = :scope " +
            "ORDER BY CASE WHEN position IS NULL THEN 1 ELSE 0 END ASC, position ASC, groupId ASC",
    )
    fun observeForScope(scope: String): Flow<List<LiveGroupOverrideEntity>>

    @Query(
        "SELECT * FROM livetv_group_overrides WHERE scope = :scope " +
            "ORDER BY CASE WHEN position IS NULL THEN 1 ELSE 0 END ASC, position ASC, groupId ASC",
    )
    suspend fun getForScope(scope: String): List<LiveGroupOverrideEntity>

    @Query("SELECT * FROM livetv_group_overrides WHERE scope = :scope AND groupId = :groupId")
    suspend fun get(
        scope: String,
        groupId: Int,
    ): LiveGroupOverrideEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: LiveGroupOverrideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<LiveGroupOverrideEntity>)

    @Query("DELETE FROM livetv_group_overrides WHERE scope = :scope AND groupId = :groupId")
    suspend fun delete(
        scope: String,
        groupId: Int,
    )

    @Query("DELETE FROM livetv_group_overrides WHERE scope = :scope")
    suspend fun deleteForScope(scope: String)

    /** Atomically saves [upserts] and removes [deletedGroupIds] for [scope]. */
    @Transaction
    suspend fun applyReconcile(
        scope: String,
        upserts: List<LiveGroupOverrideEntity>,
        deletedGroupIds: List<Int>,
    ) {
        if (upserts.isNotEmpty()) {
            upsertAll(upserts)
        }
        for (groupId in deletedGroupIds) {
            delete(scope, groupId)
        }
    }
}
