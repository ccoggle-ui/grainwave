// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

/**
 * Programmes ending more than this long ago are pruned at the end of a source
 * refresh: `endUtcMs < now - PRUNE_AGE_MS` is deleted, the exact boundary is kept.
 *
 * There is deliberately no `VACUUM` step any more: it rewrote the whole database
 * file under an exclusive lock after every refresh, which stalled large local
 * sources on slow storage. The pages freed by pruning (and by the programme swap)
 * stay on the freelist and are reused by the next import instead.
 */
const val PRUNE_AGE_MS: Long = 6L * 60L * 60L * 1000L
