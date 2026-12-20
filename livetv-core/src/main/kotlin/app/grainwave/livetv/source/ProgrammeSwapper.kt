// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.data.LiveProgrammeStagingEntity
import app.grainwave.livetv.data.PRUNE_AGE_MS
import app.grainwave.livetv.data.ProgrammeDao
import kotlinx.coroutines.flow.Flow

/**
 * Stages parsed programmes for one source in bounded batches, then atomically swaps them
 * into `livetv_programmes` via [ProgrammeDao.swapStagingIntoProgrammes].
 *
 * Only programmes for a matched channel inside the guide window (shifted by
 * [epgOffsetMinutes] to match display time in `LocalGuideLoader`) are staged:
 * `channelExternalId` in the matched set, `endUtcMs + offsetMs > nowMs -` [PRUNE_AGE_MS]
 * and `startUtcMs + offsetMs < nowMs +` 7 days. The flow is consumed streaming — never
 * collected into a list — so memory stays bounded by one batch regardless of EPG size. On
 * any failure during [stage] (flow throw or insert throw) only this source's staging rows
 * are cleared and the failure rethrown; previously committed programmes are untouched.
 */
class ProgrammeSwapper(
    private val dao: ProgrammeDao,
) {
    suspend fun stage(
        sourceId: SourceId,
        programmes: Flow<ParsedProgramme>,
        matchedExternalIds: Set<String>,
        nowMs: Long,
        epgOffsetMinutes: Int = 0,
    ) {
        val offsetMs = clampEpgOffsetMinutes(epgOffsetMinutes).toLong() * MINUTE_MS
        val earliestEndExclusive = nowMs - PRUNE_AGE_MS - offsetMs
        val latestStartExclusive = nowMs + FUTURE_WINDOW_MS - offsetMs
        var batch = ArrayList<LiveProgrammeStagingEntity>(BATCH_SIZE)
        try {
            programmes.collect { programme ->
                if (
                    programme.channelExternalId in matchedExternalIds &&
                    programme.endUtcMs > earliestEndExclusive &&
                    programme.startUtcMs < latestStartExclusive
                ) {
                    batch.add(programme.toStagingEntity(sourceId.value))
                    if (batch.size == BATCH_SIZE) {
                        dao.insertStaging(batch)
                        batch = ArrayList(BATCH_SIZE)
                    }
                }
            }
            if (batch.isNotEmpty()) {
                dao.insertStaging(batch)
            }
        } catch (failure: Throwable) {
            try {
                dao.clearStaging(sourceId.value)
            } catch (clearFailure: Throwable) {
                failure.addSuppressed(clearFailure)
            }
            throw failure
        }
    }

    /** Atomically replaces [sourceId]'s programmes with its staged rows; other sources are untouched. */
    suspend fun commit(sourceId: SourceId) {
        dao.swapStagingIntoProgrammes(sourceId.value)
    }

    private fun ParsedProgramme.toStagingEntity(sourceId: String): LiveProgrammeStagingEntity =
        LiveProgrammeStagingEntity(
            sourceId = sourceId,
            channelExternalId = channelExternalId,
            startUtcMs = startUtcMs,
            endUtcMs = endUtcMs,
            title = title,
            desc = desc,
            // categoryText is pipe-joined; strip '|' from items so the join stays unambiguous.
            categoryText = category.joinToString("|") { it.replace("|", "") },
            iconUrl = iconUrl,
            isLive = isLive,
            isNew = isNew,
            isPremiere = isPremiere,
            isRepeat = isRepeat,
        )

    private companion object {
        const val BATCH_SIZE: Int = 1000
        const val MINUTE_MS: Long = 60_000L
        const val FUTURE_WINDOW_MS: Long = 7L * 24L * 60L * 60L * 1000L
    }
}
