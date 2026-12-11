// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.repository.EffectiveSourceResolver
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.flow.first

/**
 * [GuideWindowFetcher] over [LocalGuideLoader] for the active local source.
 *
 * The loader's map is keyed by negative local Int ids; the wire-shaped [GuideResponse] keys the
 * same ids as strings (`"-2"`). [GuideWindowLoader] parses those keys back with `toIntOrNull()`,
 * which handles negatives unchanged, so the cache and state machine need no local-source branch.
 * There is no ETag to revalidate against a Room query, so the result always carries `etag = null`
 * and the loader's forced/expiry refresh simply re-reads the store.
 *
 * The source is the effective one ([EffectiveSourceResolver]): while the stored source is the
 * gateway but the gateway is unavailable and an enabled local source exists, windows come from
 * that local source, matching the catalog the guide composite routed to.
 */
class LocalGuideWindowFetcher(
    val loader: LocalGuideLoader,
    private val preferences: LiveTvPreferences,
    private val effectiveSourceResolver: EffectiveSourceResolver = EffectiveSourceResolver(),
) : GuideWindowFetcher {
    override suspend fun fetch(
        start: String,
        end: String,
        channelIds: List<Int>,
        ifNoneMatch: String?,
    ): GatewayResult<GuideResponse> {
        val sourceId =
            SourceId(effectiveSourceResolver.effectiveId(preferences.activeSourceId.first()))
        val programmes = loader.window(sourceId, channelIds, start, end)
        return GatewayResult.Success(
            data =
                GuideResponse(
                    programmes = programmes.mapKeys { (channelId, _) -> channelId.toString() },
                    stale = false,
                ),
            etag = null,
        )
    }
}
