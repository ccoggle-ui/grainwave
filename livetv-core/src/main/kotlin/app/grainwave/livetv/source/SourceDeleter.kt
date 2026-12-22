// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.data.LiveTvDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Deletes every local row belonging to one direct source, in bounded chunks.
 *
 * A large local source (20k channels, 300k programmes) cannot be deleted inside one
 * transaction on slow storage: the old single-transaction cascade saturated the disk for
 * minutes. Each chunk here commits in its own short transaction and the coroutine yields
 * between chunks, so the delete stays resumable and cancellable.
 *
 * The `livetv_sources` row is deleted LAST. Until that final delete commits, the source row
 * still exists, so an interrupted or killed delete leaves the source listed in settings and
 * simply re-running [deleteSource] finishes the job — every child-table predicate is
 * idempotent against whatever rows a previous attempt already removed. Only this source's
 * rows are ever matched: scoped tables by `scope = 'src:<sourceId>'`, programme and
 * local-id tables by `sourceId`, and the `__counter` local-id sentinel is explicitly
 * excluded so global local channel ids are never reused.
 *
 * All row values are bound as statement arguments; the only literals in the SQL are the
 * table names and predicates in the constants below. [onProgress] runs on [ioDispatcher]
 * after each committed chunk with the cumulative deleted-row count; a callback that throws
 * aborts the delete between chunks (already-committed chunks stay committed), which a retry
 * resumes from.
 */
class SourceCascadeDeleter(
    private val database: LiveTvDatabase,
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    init {
        require(chunkSize > 0) { "chunkSize must be positive" }
    }

    suspend fun deleteSource(
        sourceId: String,
        onProgress: (deletedRows: Long) -> Unit = {},
    ) {
        require(
            sourceId.isNotBlank() &&
                sourceId != SourceId.GATEWAY.value &&
                sourceId != LOCAL_ID_COUNTER_SOURCE_ID,
        ) {
            "Refusing to delete reserved sourceId"
        }
        val scope = RoomSourceWriter.scopeFor(SourceId(sourceId))
        withContext(ioDispatcher) {
            try {
                var deletedRows = 0L

                suspend fun deleteChunked(
                    sql: String,
                    args: List<String>,
                ) {
                    while (true) {
                        yield()
                        val deleted = executeDelete(sql, args, chunkSize.toLong())
                        if (deleted == 0) break
                        deletedRows += deleted
                        onProgress(deletedRows)
                        if (deleted < chunkSize) break
                    }
                }

                // Largest tables first. Row order across tables does not affect resumability:
                // the source row (deleted last, below) is the only marker that matters.
                deleteChunked(SQL_DELETE_PROGRAMMES_CHUNK, listOf(sourceId))
                deleteChunked(SQL_DELETE_PROGRAMMES_STAGING_CHUNK, listOf(sourceId))
                deleteChunked(SQL_DELETE_CHANNELS_CHUNK, listOf(scope))
                deleteChunked(SQL_DELETE_GROUPS_CHUNK, listOf(scope))
                deleteChunked(SQL_DELETE_CHANNEL_ORDER_CHUNK, listOf(scope))
                deleteChunked(SQL_DELETE_FAVORITES_CHUNK, listOf(scope))
                deleteChunked(SQL_DELETE_GROUP_OVERRIDES_CHUNK, listOf(scope))
                deleteChunked(SQL_DELETE_FAV_LIST_ITEMS_CHUNK, listOf(sourceId))
                deleteChunked(SQL_DELETE_HIDDEN_CHUNK, listOf(sourceId))
                deleteChunked(
                    SQL_DELETE_LOCAL_IDS_CHUNK,
                    listOf(sourceId, LOCAL_ID_COUNTER_SOURCE_ID),
                )

                // Source row last, in its own short transaction without a chunk limit.
                val sourceDeleted = executeDelete(SQL_DELETE_SOURCE, listOf(sourceId), limit = null)
                if (sourceDeleted > 0) {
                    deletedRows += sourceDeleted
                    onProgress(deletedRows)
                }
            } finally {
                // Raw openHelper deletes bypass Room's generated DAO hooks; notify
                // observers even when interrupted mid-delete after committing chunks.
                database.invalidationTracker.refreshAsync()
            }
        }
    }

    /** Runs one bound-arg DELETE in its own transaction; returns the affected row count. */
    private fun executeDelete(
        sql: String,
        args: List<String>,
        limit: Long?,
    ): Int {
        val db = database.openHelper.writableDatabase
        db.beginTransaction()
        try {
            val deleted =
                db.compileStatement(sql).use { statement ->
                    args.forEachIndexed { index, arg ->
                        statement.bindString(index + 1, arg)
                    }
                    if (limit != null) {
                        statement.bindLong(args.size + 1, limit)
                    }
                    statement.executeUpdateDelete()
                }
            db.setTransactionSuccessful()
            return deleted
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE: Int = 25_000

        /**
         * The global local-id counter row in `livetv_local_ids`; cascade deletes must never
         * match it (see `LocalChannelIdAllocator`).
         */
        internal const val LOCAL_ID_COUNTER_SOURCE_ID: String = "__counter"

        // Chunk predicates lead with the primary-key prefix (`sourceId` on the programme
        // tables, `scope` on the scoped tables) so SQLite walks the index instead of
        // scanning; the `rowid IN (SELECT ... LIMIT ?)` shape caps each transaction at
        // chunkSize rows. The LIMIT is bound, never concatenated.
        internal const val SQL_DELETE_PROGRAMMES_CHUNK =
            "DELETE FROM livetv_programmes WHERE rowid IN " +
                "(SELECT rowid FROM livetv_programmes WHERE sourceId = ? LIMIT ?)"
        internal const val SQL_DELETE_PROGRAMMES_STAGING_CHUNK =
            "DELETE FROM livetv_programmes_staging WHERE rowid IN " +
                "(SELECT rowid FROM livetv_programmes_staging WHERE sourceId = ? LIMIT ?)"
        internal const val SQL_DELETE_CHANNELS_CHUNK =
            "DELETE FROM livetv_channels WHERE rowid IN " +
                "(SELECT rowid FROM livetv_channels WHERE scope = ? LIMIT ?)"
        internal const val SQL_DELETE_GROUPS_CHUNK =
            "DELETE FROM livetv_groups WHERE rowid IN " +
                "(SELECT rowid FROM livetv_groups WHERE scope = ? LIMIT ?)"
        internal const val SQL_DELETE_CHANNEL_ORDER_CHUNK =
            "DELETE FROM livetv_channel_order WHERE rowid IN " +
                "(SELECT rowid FROM livetv_channel_order WHERE scope = ? LIMIT ?)"
        internal const val SQL_DELETE_FAVORITES_CHUNK =
            "DELETE FROM livetv_favorites WHERE rowid IN " +
                "(SELECT rowid FROM livetv_favorites WHERE scope = ? LIMIT ?)"
        internal const val SQL_DELETE_GROUP_OVERRIDES_CHUNK =
            "DELETE FROM livetv_group_overrides WHERE rowid IN " +
                "(SELECT rowid FROM livetv_group_overrides WHERE scope = ? LIMIT ?)"
        internal const val SQL_DELETE_FAV_LIST_ITEMS_CHUNK =
            "DELETE FROM livetv_fav_list_items WHERE rowid IN " +
                "(SELECT rowid FROM livetv_fav_list_items WHERE sourceId = ? LIMIT ?)"
        internal const val SQL_DELETE_HIDDEN_CHUNK =
            "DELETE FROM livetv_hidden WHERE rowid IN " +
                "(SELECT rowid FROM livetv_hidden WHERE sourceId = ? LIMIT ?)"
        internal const val SQL_DELETE_LOCAL_IDS_CHUNK =
            "DELETE FROM livetv_local_ids WHERE rowid IN " +
                "(SELECT rowid FROM livetv_local_ids WHERE sourceId = ? AND sourceId != ? LIMIT ?)"
        internal const val SQL_DELETE_SOURCE = "DELETE FROM livetv_sources WHERE sourceId = ?"
    }
}
