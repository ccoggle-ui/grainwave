// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.di

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.GuideWindowFetcher
import app.grainwave.livetv.guide.GuideWindowLoader
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Koin definitions for the guide window layer: the TTL'd window cache and its loader.
 *
 * The loader is the only place that knows the `/api/v1/guide` request shape
 * ([GuideWindowFetcher]); the TV and phone guide ViewModels depend on [GuideWindowCache] and
 * [GuideWindowLoader] only. Both are `single`: the cache is the whole point (12 windows shared by
 * prefetch, focus and the grid), and the loader holds the per-window load mutexes.
 */
val guideModule: Module =
    module {
        single { GuideWindowCache() }

        single {
            GuideWindowLoader(
                cache = get(),
                fetcher = LiveTvGuideWindowFetcher(api = get()),
            )
        }
    }

/** [GuideWindowFetcher] over [LiveTvApi.guide], the only gateway call the guide cache makes. */
private class LiveTvGuideWindowFetcher(
    private val api: LiveTvApi,
) : GuideWindowFetcher {
    override suspend fun fetch(
        start: String,
        end: String,
        channelIds: List<Int>,
        ifNoneMatch: String?,
    ): GatewayResult<GuideResponse> =
        api.guide(
            start = start,
            end = end,
            channelIds = channelIds,
            ifNoneMatch = ifNoneMatch,
        )
}
