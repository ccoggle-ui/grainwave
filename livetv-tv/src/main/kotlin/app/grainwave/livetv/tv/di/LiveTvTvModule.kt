// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.di

import app.grainwave.livetv.tv.LiveTvTvViewModel
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

/**
 * Koin definitions for the 10-foot Live TV UI module (`:livetv-tv`).
 *
 * Registered alongside `liveTvCoreModule` in `SiloTvApplication` so every TV Live TV screen
 * resolves [LiveTvTvViewModel] through `koinViewModel()`. The search and channel-actions modules
 * ride along through `includes`, so the app seam stays one line.
 */
val liveTvTvModule: Module = module {
    includes(liveSearchModule, channelActionsModule)

    viewModel {
        LiveTvTvViewModel(
            channelRepository = get(),
            guideChannelSource = get(),
            guideWindowCache = get(),
            guideWindowLoader = get(),
        )
    }
}
