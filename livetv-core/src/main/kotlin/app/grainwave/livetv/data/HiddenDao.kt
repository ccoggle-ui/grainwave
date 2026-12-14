// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Room access for per-source hidden channels and groups in `livetv_hidden`. */
@Dao
interface HiddenDao {
    @Query("SELECT * FROM livetv_hidden ORDER BY createdAtMs ASC, sourceId ASC, kind ASC, `key` ASC")
    fun observeAll(): Flow<List<LiveHiddenEntity>>

    @Query("SELECT * FROM livetv_hidden ORDER BY createdAtMs ASC, sourceId ASC, kind ASC, `key` ASC")
    suspend fun getAll(): List<LiveHiddenEntity>

    @Query("SELECT * FROM livetv_hidden WHERE sourceId = :sourceId ORDER BY createdAtMs ASC, kind ASC, `key` ASC")
    suspend fun getForSource(sourceId: String): List<LiveHiddenEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: LiveHiddenEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rows: List<LiveHiddenEntity>)

    @Query("DELETE FROM livetv_hidden WHERE sourceId = :sourceId AND kind = :kind AND `key` = :key")
    suspend fun delete(
        sourceId: String,
        kind: String,
        key: String,
    )

    @Query("DELETE FROM livetv_hidden WHERE sourceId = :sourceId")
    suspend fun deleteForSource(sourceId: String)

    @Query("DELETE FROM livetv_hidden")
    suspend fun deleteAll()

    @Transaction
    suspend fun replaceAll(rows: List<LiveHiddenEntity>) {
        deleteAll()
        if (rows.isNotEmpty()) {
            insertAll(rows)
        }
    }
}
