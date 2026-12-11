// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

/** Programmes ending more than this long ago are pruned: `endUtcMs < now - PRUNE_AGE_MS` is deleted, the exact boundary is kept. */
const val PRUNE_AGE_MS: Long = 6L * 60L * 60L * 1000L

/**
 * Minimal database surface [pruneAndMaybeVacuum] needs beyond [ProgrammeDao].
 *
 * The production implementation wraps the Room database's `SupportSQLiteDatabase`:
 * `PRAGMA freelist_count` / `PRAGMA page_count` queries plus a `VACUUM` statement.
 * `VACUUM` must run outside any transaction (SQLite forbids it inside one), so the
 * implementation must not call [vacuum] from within a Room transaction block.
 */
interface ProgrammeMaintenanceDatabase {
    /** `PRAGMA freelist_count`: pages currently on the freelist. */
    suspend fun freelistPages(): Long

    /** `PRAGMA page_count`: total pages in the database file. */
    suspend fun pageCount(): Long

    /** `VACUUM`: rebuilds the database file, returning freelist pages to the OS. */
    suspend fun vacuum()
}

/**
 * True only when the freelist is strictly more than 20% of the total pages
 * (exactly 20% does not vacuum). Integer cross-multiplication keeps the boundary exact.
 */
fun shouldVacuum(
    freelistPages: Long,
    pageCount: Long,
): Boolean = freelistPages * 5L > pageCount

/**
 * Deletes programmes that ended more than [PRUNE_AGE_MS] ago (`endUtcMs < nowMs - PRUNE_AGE_MS`;
 * a programme ending exactly at the cutoff is kept), then vacuums only when [shouldVacuum]
 * says the freelist freed by pruning has grown past 20% of the file.
 *
 * Call ONLY from refresh paths (todo 14), never from database build or cold start:
 * `VACUUM` rewrites the whole file, so it belongs on the refresh path where the prune
 * just freed the pages, not on app/database startup.
 */
suspend fun pruneAndMaybeVacuum(
    dao: ProgrammeDao,
    db: ProgrammeMaintenanceDatabase,
    nowMs: Long,
) {
    dao.deleteEndedBefore(nowMs - PRUNE_AGE_MS)
    if (shouldVacuum(db.freelistPages(), db.pageCount())) {
        db.vacuum()
    }
}
