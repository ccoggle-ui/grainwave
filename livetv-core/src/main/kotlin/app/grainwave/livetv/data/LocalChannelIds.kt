// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import app.grainwave.livetv.source.SourceId

/**
 * Runs a block atomically against the local-id table.
 *
 * The default runner in [LocalChannelIdAllocator] just executes the block, which is what JVM
 * tests with a fake DAO want. Production callers pass a runner delegating to
 * `RoomDatabase.withTransaction` (room-ktx) so the counter update and the row inserts commit or
 * roll back together.
 */
interface LocalIdTransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T
}

/** Direct-call runner used when no transaction is available (tests, fake DAOs). */
private object DirectLocalIdTransactionRunner : LocalIdTransactionRunner {
    override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()
}

/**
 * Allocates the stable negative `Int` channel ids local (direct) sources are known by.
 *
 * Ids come from ONE global counter shared by every source — the `('__counter', '')` row in
 * `livetv_local_ids`, seeded at `-1` by the v2 migration — never a per-source counter. Allocation
 * decrements: the first id ever handed out is `-2`, then `-3`, and so on. The counter only ever
 * moves down, and deleting a source's rows never touches the `__counter` row, so an id is never
 * reused even after its source is deleted and new sources are added later.
 *
 * `-1` is reserved forever: the phone player uses it as its `NO_CHANNEL_ID` sentinel. `0` is
 * never allocated either. Negative by construction, local ids can never collide with gateway ids
 * (positive). Todos 10/11 store the allocated id rendered as a string in
 * `LiveChannelEntity.channelId` under scope `src:<sourceId>`.
 */
class LocalChannelIdAllocator(
    private val dao: LocalChannelIdDao,
    private val transactionRunner: LocalIdTransactionRunner = DirectLocalIdTransactionRunner,
) {
    /**
     * Returns the local id for every external id in [externalIds] under [sourceId], allocating
     * (and persisting) ids for the ones not seen before. Already-known ids are reused unchanged,
     * so re-imports are stable and removing a channel from [externalIds] never renumbers the
     * survivors. Duplicate entries in [externalIds] collapse to one id.
     */
    suspend fun allocate(sourceId: SourceId, externalIds: List<String>): Map<String, Int> {
        val distinctExternalIds = externalIds.distinct()
        if (distinctExternalIds.isEmpty()) return emptyMap()
        return transactionRunner.runInTransaction {
            val result = mutableMapOf<String, Int>()
            // SQLite < 3.32 (Android <= 10) caps bind variables at 999 per statement;
            // reserve room for sourceId and chunk externalIds to <= 900.
            for (chunk in distinctExternalIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
                for (row in dao.findByExternalIds(sourceId.value, chunk)) {
                    result[row.externalId] = row.localId
                }
            }
            val missing = distinctExternalIds.filter { it !in result }
            if (missing.isNotEmpty()) {
                val counterRow = dao.getCounterRow()
                val counter = counterRow?.localId ?: dao.minLocalIdAcrossAllSources() ?: COUNTER_SEED
                // Floor at -2: the seed (-1) is the reserved NO_CHANNEL_ID sentinel, never handed out.
                var next = (counter - 1).coerceAtMost(FIRST_ALLOCATED_ID)
                val newRows = missing.map { externalId ->
                    LiveLocalIdEntity(sourceId.value, externalId, next).also { next-- }
                }
                val lastAllocatedId = newRows.last().localId
                if (counterRow != null) {
                    dao.updateCounter(lastAllocatedId)
                } else {
                    // Fresh installs create the table from the v2 schema without running the
                    // migration that seeds the counter; create the row at the allocated floor.
                    dao.insert(LiveLocalIdEntity(COUNTER_SOURCE_ID, COUNTER_EXTERNAL_ID, lastAllocatedId))
                }
                dao.insertAll(newRows)
                for (row in newRows) {
                    result[row.externalId] = row.localId
                }
            }
            result
        }
    }

    private companion object {
        const val COUNTER_SOURCE_ID: String = "__counter"
        const val COUNTER_EXTERNAL_ID: String = ""

        /** The v2 migration seed for the counter row; `-1` itself is never allocated. */
        const val COUNTER_SEED: Int = -1

        /** The first (largest) id allocation can ever produce. */
        const val FIRST_ALLOCATED_ID: Int = -2

        /** Chunk size for `IN (:externalIds)` queries (SQLite < 3.32 limit is 999 vars). */
        const val SQLITE_IN_CHUNK_SIZE: Int = 900
    }
}
