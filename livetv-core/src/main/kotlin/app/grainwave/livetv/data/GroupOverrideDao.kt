// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.grainwave.livetv.repository.GroupOverrideReconcileResult
import app.grainwave.livetv.repository.MAX_MISSED_REFRESHES_BEFORE_DELETE
import app.grainwave.livetv.repository.reconcileGroupOverrides
import kotlinx.coroutines.flow.Flow

/** Chunk size for `IN (:groupIds)` queries (SQLite < 3.32 limit is 999 bind variables). */
private const val SQLITE_IN_CHUNK_SIZE: Int = 900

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

    @Query(
        "UPDATE livetv_group_overrides SET missedRefreshes = :missedRefreshes " +
            "WHERE scope = :scope AND groupId IN (:groupIds)",
    )
    suspend fun updateMissedRefreshes(
        scope: String,
        groupIds: List<Int>,
        missedRefreshes: Int,
    )

    @Query("DELETE FROM livetv_group_overrides WHERE scope = :scope AND groupId = :groupId")
    suspend fun delete(
        scope: String,
        groupId: Int,
    )

    @Query(
        "DELETE FROM livetv_group_overrides " +
            "WHERE scope = :scope AND groupId IN (:groupIds) AND missedRefreshes >= :minMissedRefreshes",
    )
    suspend fun deleteOrphaned(
        scope: String,
        groupIds: List<Int>,
        minMissedRefreshes: Int,
    )

    @Query("DELETE FROM livetv_group_overrides WHERE scope = :scope")
    suspend fun deleteForScope(scope: String)

    /** Sets [position] for ([scope], [groupId]); deletes the row when neither override remains. */
    @Transaction
    suspend fun setPosition(
        scope: String,
        groupId: Int,
        position: Int?,
    ) {
        val existing = get(scope, groupId)
        val displayName = existing?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        if (position == null && displayName == null) {
            delete(scope, groupId)
        } else {
            upsert(
                LiveGroupOverrideEntity(
                    scope = scope,
                    groupId = groupId,
                    position = position,
                    displayName = displayName,
                    missedRefreshes = existing?.missedRefreshes ?: 0,
                ),
            )
        }
    }

    /** Assigns ascending positions to [orderedGroupIds], preserving other rows' stored positions. */
    @Transaction
    suspend fun setOrder(
        scope: String,
        orderedGroupIds: List<Int>,
    ) {
        val distinctIds = orderedGroupIds.distinct()
        if (distinctIds.isEmpty()) return
        val existingById = getForScope(scope).associateBy { it.groupId }
        val heldPositions = (existingById - distinctIds.toSet()).values.mapNotNullTo(HashSet()) { it.position }
        val freePositions = generateSequence(0) { it + 1 }.filterNot { it in heldPositions }
        val upserts =
            distinctIds.asSequence().zip(freePositions) { groupId, position ->
                val existing = existingById[groupId]
                LiveGroupOverrideEntity(
                    scope = scope,
                    groupId = groupId,
                    position = position,
                    displayName = existing?.displayName?.trim()?.takeIf { it.isNotEmpty() },
                    missedRefreshes = existing?.missedRefreshes ?: 0,
                )
            }.toList()
        upsertAll(upserts)
    }

    /** Sets [name] for ([scope], [groupId]); deletes the row when neither override remains. */
    @Transaction
    suspend fun rename(
        scope: String,
        groupId: Int,
        name: String?,
    ) {
        val normalized = name?.trim()?.takeIf { it.isNotEmpty() }
        val existing = get(scope, groupId)
        if (normalized == null && existing?.position == null) {
            delete(scope, groupId)
        } else {
            upsert(
                LiveGroupOverrideEntity(
                    scope = scope,
                    groupId = groupId,
                    position = existing?.position,
                    displayName = normalized,
                    missedRefreshes = existing?.missedRefreshes ?: 0,
                ),
            )
        }
    }

    /**
     * Reconciles stored overrides for [scope] against [presentGroupIds] in one transaction,
     * updating only `missedRefreshes` and deleting rows at the orphan threshold.
     */
    @Transaction
    suspend fun reconcile(
        scope: String,
        presentGroupIds: Set<Int>,
    ): GroupOverrideReconcileResult {
        val existing = getForScope(scope)
        if (existing.isEmpty()) {
            return GroupOverrideReconcileResult(emptyList(), emptyList())
        }
        val result =
            reconcileGroupOverrides(
                existing = existing,
                presentGroupIds = presentGroupIds,
                isRefreshCountable = true,
            )
        if (result.upserts.isNotEmpty()) {
            result.upserts
                .groupBy({ it.missedRefreshes }, { it.groupId })
                .forEach { (missedRefreshes, groupIds) ->
                    for (chunk in groupIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
                        updateMissedRefreshes(
                            scope = scope,
                            groupIds = chunk,
                            missedRefreshes = missedRefreshes,
                        )
                    }
                }
        }
        if (result.deletedGroupIds.isNotEmpty()) {
            val minMissedRefreshes = MAX_MISSED_REFRESHES_BEFORE_DELETE - 1
            for (chunk in result.deletedGroupIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
                deleteOrphaned(
                    scope = scope,
                    groupIds = chunk,
                    minMissedRefreshes = minMissedRefreshes,
                )
            }
        }
        return result
    }
}
