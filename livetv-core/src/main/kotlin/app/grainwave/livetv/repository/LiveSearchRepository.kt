// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterGatewaySearchResponse
import app.grainwave.livetv.hidden.isChannelEntityHidden
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Live TV search over whichever source is active.
 *
 * While the gateway source is active, search delegates unchanged to [gatewaySearch], so its
 * behaviour (including surfacing a Problem when no gateway is configured) is byte-identical.
 * Otherwise the active local source's cached channels are searched in Room: case-insensitive
 * matches on the channel name (and printed channel number), mapped to [ChannelDto]s with their
 * negative local ids preserved. Programme search is not available for a local source yet, so
 * the local result always carries an empty `programmes` list, and a query with no matches is a
 * successful empty result rather than an error. Queries and channel names are never logged.
 *
 * Routing goes through [EffectiveSourceResolver]: while the stored source is the gateway but the
 * gateway is unavailable and an enabled local source exists, search uses that local source
 * instead of the gateway. The stored preference is never rewritten.
 */
class LiveSearchRepository(
    private val gatewaySearch: suspend (query: String, limit: Int) -> GatewayResult<SearchResponse>,
    private val preferences: LiveTvPreferences,
    private val dao: LiveCacheDao,
    private val effectiveSourceResolver: EffectiveSourceResolver = EffectiveSourceResolver(),
    private val hiddenChannels: HiddenChannels? = null,
    private val gatewayScopeProvider: (suspend () -> String)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Searches channels matching [query], returning at most [limit] of them. */
    suspend fun search(query: String, limit: Int = 25): GatewayResult<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return GatewayResult.Success(SearchResponse())
        }
        val activeSourceId = effectiveSourceResolver.effectiveId(preferences.activeSourceId.first())
        if (activeSourceId == SourceId.GATEWAY.value) {
            return filterGatewayResult(gatewaySearch(query, limit))
        }
        if (limit <= 0) {
            return GatewayResult.Success(SearchResponse())
        }
        val hidden = hiddenChannels?.currentSnapshot() ?: HiddenSet.EMPTY
        val scope = RoomSourceWriter.scopeFor(SourceId(activeSourceId))
        val channels =
            withContext(ioDispatcher) {
                dao.getChannels(scope)
                    .asSequence()
                    .filter { channel ->
                        !isChannelEntityHidden(activeSourceId, channel, hidden) &&
                            (channel.name.contains(trimmed, ignoreCase = true) ||
                                channel.displayNumber.contains(trimmed, ignoreCase = true))
                    }
                    .mapNotNull { channel ->
                        val id = channel.channelId.toIntOrNull() ?: return@mapNotNull null
                        ChannelDto(
                            id = id,
                            number = channel.number,
                            name = channel.name,
                            tvgId = channel.tvgId,
                            groupId = channel.groupId,
                            logoUrl = channel.logoUrl,
                        )
                    }
                    .take(limit)
                    .toList()
            }
        return GatewayResult.Success(SearchResponse(channels = channels))
    }

    private suspend fun filterGatewayResult(
        result: GatewayResult<SearchResponse>,
    ): GatewayResult<SearchResponse> {
        val success = result as? GatewayResult.Success ?: return result
        val hiddenSource = hiddenChannels ?: return result
        val hidden = hiddenSource.currentSnapshot()
        val gatewayId = SourceId.GATEWAY.value
        if (hidden.isEmptyForSource(gatewayId)) return result
        val extraGroupIds = resolveExtraProgrammeGroupIds(success.data, hidden)
        val filtered = filterGatewaySearchResponse(success.data, hidden, extraGroupIds)
        if (filtered === success.data) return result
        return success.copy(data = filtered)
    }

    private suspend fun resolveExtraProgrammeGroupIds(
        response: SearchResponse,
        hidden: HiddenSet,
    ): Map<Int, Int> {
        val gatewayId = SourceId.GATEWAY.value
        if (response.programmes.isEmpty() || !hidden.hasHiddenGroupsForSource(gatewayId)) {
            return emptyMap()
        }
        val scopeProvider = gatewayScopeProvider ?: return emptyMap()
        val knownIds = response.channels.mapTo(HashSet()) { it.id }
        val unresolvedIds =
            response.programmes
                .asSequence()
                .map { it.channelId }
                .filter { it !in knownIds && !hidden.isChannelKeyHidden(gatewayId, it.toString()) }
                .distinct()
                .map { it.toString() }
                .toList()
        if (unresolvedIds.isEmpty()) return emptyMap()
        val scope = scopeProvider()
        val rows = withContext(ioDispatcher) { dao.getChannelsByIds(scope, unresolvedIds) }
        if (rows.isEmpty()) return emptyMap()
        val resolved = HashMap<Int, Int>(rows.size)
        for (row in rows) {
            val id = row.channelId.toIntOrNull() ?: continue
            resolved[id] = row.groupId
        }
        return resolved
    }
}
