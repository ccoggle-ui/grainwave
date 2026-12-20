// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.repository.EffectiveSourceResolver
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.zap.LastChannelTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * [GuideWindowFetcher] that routes each window request to the gateway or to the local store by
 * channel id sign: local channels carry stable negative ids, gateway channels positive ones.
 * Positive-only requests go to [gatewayFetcher] untouched; negative-only requests go to
 * [localFetcher] for the active source; a mixed request is split per id and merged.
 *
 * Two invalidations keep the shared [GuideWindowCache] and the persisted last channel honest
 * across sources (defense in depth: local ids are globally unique, so a missed clear could
 * never alias another source's programmes, only serve this source's stale ones):
 *
 * - (a) Source switch: every *change* of the effective source id ([EffectiveSourceResolver],
 *   so a gateway-availability flip into or out of the local fallback counts; the first emission
 *   at startup is not a change) drops every cached window and forgets the last channel.
 * - (b) Programme swap: [LocalGuideLoader] stamps each fetched slice; when a slice's stamp
 *   changes, every cached window is dropped and the last channel forgotten *before* the fetch
 *   that detected the change is served, so [GuideWindowLoader] can only cache the fresh rows.
 *   The first sight of a slice only records its stamp.
 */
class CompositeGuideWindowFetcher(
    private val gatewayFetcher: GuideWindowFetcher,
    private val localFetcher: LocalGuideWindowFetcher,
    private val cache: GuideWindowCache,
    private val lastChannelTracker: LastChannelTracker,
    private val preferences: LiveTvPreferences,
    private val effectiveSourceResolver: EffectiveSourceResolver = EffectiveSourceResolver(),
    private val scope: CoroutineScope,
) : GuideWindowFetcher {
    /** One slice whose stamp is tracked: source, window bounds and normalized channel set. */
    private data class StampKey(
        val sourceId: SourceId,
        val startUtcMs: Long,
        val endUtcMs: Long,
        val channelIds: List<Int>,
    )

    private val lastStamps =
        object : LinkedHashMap<StampKey, ProgrammeStamp>(MAX_STAMPS + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<StampKey, ProgrammeStamp>?): Boolean =
                size > MAX_STAMPS
        }

    init {
        scope.launch {
            var previousSourceId: String? = null
            effectiveSourceResolver.effectiveIdFlow(preferences.activeSourceId).collect { activeSourceId ->
                val prior = previousSourceId
                previousSourceId = activeSourceId
                if (prior != null && prior != activeSourceId) {
                    cache.invalidateAll()
                    lastChannelTracker.clear()
                }
            }
        }
    }

    override suspend fun fetch(
        start: String,
        end: String,
        channelIds: List<Int>,
        ifNoneMatch: String?,
    ): GatewayResult<GuideResponse> {
        val localIds = channelIds.filter { it < 0 }
        if (localIds.isEmpty()) {
            return gatewayFetcher.fetch(start, end, channelIds, ifNoneMatch)
        }
        val gatewayIds = channelIds.filter { it >= 0 }
        if (gatewayIds.isEmpty()) {
            val result = localFetcher.fetch(start, end, channelIds, ifNoneMatch)
            invalidateIfProgrammeStampChanged(localIds, start, end)
            return result
        }

        val localResult = localFetcher.fetch(start, end, localIds, ifNoneMatch)
        val cachedBeforeInvalidation =
            parseGuideInstantMs(start)?.let { startUtcMs ->
                cache.peek(GuideWindowCache.Key.of(startUtcMs, channelIds))
            }
        val stampChanged = invalidateIfProgrammeStampChanged(localIds, start, end)
        val gatewayResult =
            gatewayFetcher.fetch(
                start = start,
                end = end,
                channelIds = gatewayIds,
                // A local stamp change invalidated the cached merged window, so avoid a 304
                // that would leave gateway rows missing.
                ifNoneMatch = if (stampChanged) null else ifNoneMatch,
            )
        return when {
            localResult is GatewayResult.Success && gatewayResult is GatewayResult.Success ->
                GatewayResult.Success(
                    data =
                        GuideResponse(
                            programmes =
                                localResult.data.programmes + gatewayResult.data.programmes,
                            stale = localResult.data.stale || gatewayResult.data.stale,
                        ),
                    etag = gatewayResult.etag,
                )

            gatewayResult is GatewayResult.NotModified && !stampChanged ->
                GatewayResult.NotModified

            gatewayResult is GatewayResult.NotModified && stampChanged && localResult is GatewayResult.Success -> {
                if (cachedBeforeInvalidation != null) {
                    val gatewayIdSet = gatewayIds.toSet()
                    val preservedGatewayProgrammes =
                        cachedBeforeInvalidation.programmesByChannelId
                            .filterKeys { it in gatewayIdSet }
                            .mapKeys { (id, _) -> id.toString() }
                    GatewayResult.Success(
                        data =
                            GuideResponse(
                                programmes = localResult.data.programmes + preservedGatewayProgrammes,
                                stale = localResult.data.stale,
                            ),
                        etag = cachedBeforeInvalidation.etag,
                    )
                } else {
                    GatewayResult.NetworkError(
                        IllegalStateException("Gateway returned 304 without a cached window"),
                    )
                }
            }

            gatewayResult is GatewayResult.Problem -> gatewayResult

            gatewayResult is GatewayResult.NetworkError -> gatewayResult

            else -> localResult
        }
    }

    /**
     * Records the stamp [LocalGuideLoader] computed for this fetch and, when it differs from the
     * stamp last seen for the slice, drops the cache and the last channel before the caller
     * serves the fetch. Returns whether the stamp changed.
     */
    private suspend fun invalidateIfProgrammeStampChanged(
        localIds: List<Int>,
        start: String,
        end: String,
    ): Boolean {
        val sourceId =
            SourceId(effectiveSourceResolver.effectiveId(preferences.activeSourceId.first()))
        val stamp = localFetcher.loader.stampFor(sourceId, localIds, start, end) ?: return false
        val startUtcMs = parseGuideInstantMs(start) ?: return false
        val endUtcMs = parseGuideInstantMs(end) ?: return false
        val key = StampKey(sourceId, startUtcMs, endUtcMs, localIds.distinct().sorted())
        val previous = synchronized(lastStamps) { lastStamps.put(key, stamp) }
        if (previous == null || previous == stamp) return false
        cache.invalidateAll()
        lastChannelTracker.clear()
        return true
    }

    internal fun stampCacheSize(): Int = synchronized(lastStamps) { lastStamps.size }

    internal companion object {
        const val MAX_STAMPS: Int = 64
    }
}
