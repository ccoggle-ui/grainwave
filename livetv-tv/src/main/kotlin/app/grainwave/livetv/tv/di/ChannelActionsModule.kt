// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.di

import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.tv.actions.ChannelActionsViewModel
import app.grainwave.livetv.tv.actions.ChannelFavorites
import app.grainwave.livetv.tv.actions.GuideSourceFavorites
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

/**
 * Koin definitions for the long-press channel menu (`:livetv-tv`, todo 46).
 *
 * [ChannelFavorites] is [GuideSourceFavorites] over the core-registered [GuideChannelSource]
 * (the composite routing to the active local or gateway source), so the menu's favorites read
 * from and write to the active source: the gateway's `PUT /me/favorites` while the gateway is
 * active, the local source's Room rows otherwise. The view model binds the adapter to its
 * `viewModelScope` on init. Never bind the concrete gateway `ChannelRepository` here: that
 * bypasses the routing and fails outright on a local source.
 *
 * Kept beside, not inside, `liveTvTvModule` so two workers never edit the same file. It needs one
 * addition to the module list in `SiloTvApplication` (next to `liveTvTvModule`); until that seam
 * lands, `ChannelActionsDialog` builds its view model from the injected guide source directly, so
 * the menu works either way.
 */
val channelActionsModule: Module = module {
    single<ChannelFavorites> { GuideSourceFavorites(guideChannelSource = get()) }

    viewModel { ChannelActionsViewModel(favorites = get()) }
}
