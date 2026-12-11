// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.repository

import app.grainwave.livetv.api.ChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.SearchResponse
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.flow.first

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
) {
    /** Searches channels matching [query], returning at most [limit] of them. */
    suspend fun search(query: String, limit: Int = 25): GatewayResult<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return GatewayResult.Success(SearchResponse())
        }
        val activeSourceId = effectiveSourceResolver.effectiveId(preferences.activeSourceId.first())
        if (activeSourceId == SourceId.GATEWAY.value) {
            return gatewaySearch(query, limit)
        }
        if (limit <= 0) {
            return GatewayResult.Success(SearchResponse())
        }
        val scope = RoomSourceWriter.scopeFor(SourceId(activeSourceId))
        val channels =
            dao.getChannels(scope)
                .filter { channel ->
                    channel.name.contains(trimmed, ignoreCase = true) ||
                        channel.displayNumber.contains(trimmed, ignoreCase = true)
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
        return GatewayResult.Success(SearchResponse(channels = channels))
    }
}
