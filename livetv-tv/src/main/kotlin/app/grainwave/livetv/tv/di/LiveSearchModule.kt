// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.di

import app.grainwave.livetv.repository.LiveSearchRepository
import app.grainwave.livetv.tv.search.LIVE_SEARCH_LIMIT
import app.grainwave.livetv.tv.search.LiveSearchViewModel
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

/**
 * Koin definitions for the TV search screen. Kept apart from [liveTvTvModule] so the integration
 * step decides where it is included.
 */
val liveSearchModule: Module = module {
    viewModel {
        val repository: LiveSearchRepository = get()
        LiveSearchViewModel(search = { query -> repository.search(query, LIVE_SEARCH_LIMIT) })
    }
}
