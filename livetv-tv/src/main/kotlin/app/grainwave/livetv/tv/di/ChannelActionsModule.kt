// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.di

import app.grainwave.livetv.tv.actions.ChannelActionsViewModel
import app.grainwave.livetv.tv.actions.ChannelFavorites
import app.grainwave.livetv.tv.actions.ChannelRepositoryFavorites
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

/**
 * Koin definitions for the long-press channel menu (`:livetv-tv`, todo 46).
 *
 * [ChannelFavorites] is [ChannelRepositoryFavorites] over the core-registered
 * `ChannelRepository`, so the menu's write is the repository's `PUT /me/favorites` — the one
 * the gateway's `/me/favorites` read at gate 47 sees.
 *
 * Kept beside, not inside, `liveTvTvModule` so two workers never edit the same file. It needs one
 * addition to the module list in `SiloTvApplication` (next to `liveTvTvModule`); until that seam
 * lands, `ChannelActionsDialog` builds its view model from the injected repository directly, so the
 * menu works either way.
 */
val channelActionsModule: Module = module {
    single<ChannelFavorites> { ChannelRepositoryFavorites(channelRepository = get()) }

    viewModel { ChannelActionsViewModel(favorites = get()) }
}
