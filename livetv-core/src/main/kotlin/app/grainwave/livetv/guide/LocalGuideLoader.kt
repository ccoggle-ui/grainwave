// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveProgrammeEntity
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.data.ProgrammeDao
import app.grainwave.livetv.source.SourceId
import java.util.concurrent.ConcurrentHashMap

/**
 * Stamp of one fetched local guide window slice: how many programme rows the window query
 * returned for [sourceId], and the latest programme end among them (`0` when the slice was
 * empty). A `commitProgrammeSwap` that changes the slice's programmes changes the stamp.
 *
 * There is no DAO query for source-wide programme totals, so the stamp is computed from the
 * rows the window query already fetched and is scoped to the slice (source, window bounds and
 * channel set) that produced it; [CompositeGuideWindowFetcher] keeps the last stamp per slice.
 */
data class ProgrammeStamp(
    val sourceId: SourceId,
    val programmeCount: Int,
    val maxEndUtcMs: Long,
)

/**
 * Room-backed guide window for local sources: the local counterpart of the gateway's
 * `GET /api/v1/guide` window, served from `livetv_local_ids` and `livetv_programmes`.
 *
 * Channel ids are the stable *negative* local ids from `livetv_local_ids`, so the returned map
 * is keyed by the same negative Int the guide rows carry. An id with no row for [SourceId]
 * (never allocated, allocated to another source, or not negative at all) maps to an empty list
 * instead of failing the window.
 */
class LocalGuideLoader(
    private val localIdDao: LocalChannelIdDao,
    private val programmeDao: ProgrammeDao,
) {
    /** One fetched slice: source, window bounds and the normalized channel set of the request. */
    private data class StampKey(
        val sourceId: SourceId,
        val startUtcMs: Long,
        val endUtcMs: Long,
        val channelIds: List<Int>,
    )

    private val stamps = ConcurrentHashMap<StampKey, ProgrammeStamp>()

    /**
     * Programmes overlapping `[startIso, endIso)` for [channelIds] of [sourceId], keyed by the
     * negative local channel id. Unparseable bounds yield an empty list per requested channel.
     *
     * Also refreshes the [ProgrammeStamp] of this slice from the fetched rows; read it back with
     * [stampFor].
     */
    suspend fun window(
        sourceId: SourceId,
        channelIds: List<Int>,
        startIso: String,
        endIso: String,
    ): Map<Int, List<GuideProgrammeDto>> {
        val requestedIds = channelIds.distinct()
        val startUtcMs = parseGuideInstantMs(startIso)
        val endUtcMs = parseGuideInstantMs(endIso)
        if (startUtcMs == null || endUtcMs == null) {
            return requestedIds.associateWith { emptyList() }
        }

        // One batched lookup per chunk: the id table has no index on localId, so resolving
        // each channel separately rescans the whole table once per requested channel.
        val externalIdByLocalId = LinkedHashMap<Int, String>()
        val negativeIds = requestedIds.filter { it < 0 }
        for (chunk in negativeIds.chunked(MAX_IDS_PER_QUERY)) {
            for (row in localIdDao.findByLocalIds(chunk)) {
                if (row.sourceId != sourceId.value) continue
                externalIdByLocalId[row.localId] = row.externalId
            }
        }

        val entities = ArrayList<LiveProgrammeEntity>()
        for (chunk in externalIdByLocalId.values.distinct().chunked(MAX_IDS_PER_QUERY)) {
            entities +=
                programmeDao.getProgrammesInWindow(
                    sourceId = sourceId.value,
                    ids = chunk,
                    windowStart = startUtcMs,
                    windowEnd = endUtcMs,
                )
        }

        stamps[StampKey(sourceId, startUtcMs, endUtcMs, requestedIds.sorted())] =
            ProgrammeStamp(
                sourceId = sourceId,
                programmeCount = entities.size,
                maxEndUtcMs = entities.maxOfOrNull { it.endUtcMs } ?: 0L,
            )

        val byExternalId = entities.groupBy { it.channelExternalId }
        val result = LinkedHashMap<Int, List<GuideProgrammeDto>>(requestedIds.size)
        for (localId in requestedIds) {
            val externalId = externalIdByLocalId[localId]
            result[localId] =
                if (externalId == null) {
                    emptyList()
                } else {
                    byExternalId[externalId].orEmpty().map { entity -> entity.toGuideProgramme() }
                }
        }
        return result
    }

    /** The stamp computed by the latest [window] call for this slice, or `null` if never fetched. */
    fun stampFor(
        sourceId: SourceId,
        channelIds: List<Int>,
        startIso: String,
        endIso: String,
    ): ProgrammeStamp? {
        val startUtcMs = parseGuideInstantMs(startIso) ?: return null
        val endUtcMs = parseGuideInstantMs(endIso) ?: return null
        return stamps[StampKey(sourceId, startUtcMs, endUtcMs, channelIds.distinct().sorted())]
    }

    private fun LiveProgrammeEntity.toGuideProgramme(): GuideProgrammeDto =
        GuideProgrammeDto(
            id = "$channelExternalId@$startUtcMs",
            start = formatGuideInstantUtc(startUtcMs),
            end = formatGuideInstantUtc(endUtcMs),
            title = title,
            desc = desc,
            category =
                if (categoryText.isEmpty()) emptyList() else categoryText.split('|'),
        )

    private companion object {
        /** Ids per `getProgrammesInWindow` call, matching the catalog writer's insert chunk. */
        const val MAX_IDS_PER_QUERY: Int = 500
    }
}
