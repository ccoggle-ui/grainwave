// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.di

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideResponse
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.guide.CompositeGuideWindowFetcher
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.GuideWindowFetcher
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.guide.LocalGuideLoader
import app.grainwave.livetv.guide.LocalGuideWindowFetcher
import app.grainwave.livetv.guide.custom.GuideCustomizationResolver
import app.grainwave.livetv.guide.epgOffsetMinutesFrom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_GUIDE_SCOPE = named("livetv_guide_scope")

/**
 * Koin definitions for the guide window layer: the TTL'd window cache and its loader.
 *
 * The loader is the only place that knows the `/api/v1/guide` request shape
 * ([GuideWindowFetcher]); the TV and phone guide ViewModels depend on [GuideWindowCache] and
 * [GuideWindowLoader] only. Both are `single`: the cache is the whole point (12 windows shared by
 * prefetch, focus and the grid), and the loader holds the per-window load mutexes.
 *
 * The loader's fetcher is the composite: positive channel ids keep going to the gateway
 * ([LiveTvGuideWindowFetcher], unchanged), negative local ids are served from Room for the
 * active source, and the composite drops the cache and the last channel when the active source
 * or a programme stamp changes.
 */
val guideModule: Module =
    module {
        single { GuideWindowCache() }

        single(LIVETV_GUIDE_SCOPE) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO + liveTvScopeFailureHandler("guide"))
        }

        single {
            LocalGuideLoader(
                localIdDao = get<LiveTvDatabase>().localChannelIdDao(),
                programmeDao = get<LiveTvDatabase>().programmeDao(),
                offsetMinutesProvider = epgOffsetMinutesFrom(get<LiveTvDatabase>().liveCacheDao()),
            )
        }

        single {
            LocalGuideWindowFetcher(
                loader = get(),
                preferences = get(),
                effectiveSourceResolver = get(),
            )
        }

        single {
            GuideWindowLoader(
                cache = get(),
                fetcher =
                    CompositeGuideWindowFetcher(
                        gatewayFetcher = LiveTvGuideWindowFetcher(api = get()),
                        localFetcher = get(),
                        cache = get(),
                        lastChannelTracker = get(),
                        preferences = get(),
                        effectiveSourceResolver = get(),
                        scope = get(LIVETV_GUIDE_SCOPE),
                    ),
            )
        }

        single { GuideCustomizationResolver(preferences = get(), entitlements = get()) }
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
