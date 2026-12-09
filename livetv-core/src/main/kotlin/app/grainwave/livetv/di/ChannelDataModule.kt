// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.repository.ChannelRepository
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Koin definitions for the Live TV channel cache.
 *
 * Registered next to [liveTvCoreModule], which supplies the gateway client and the Silo session
 * bridge this module resolves with `get()`.
 */
val channelDataModule: Module = module {
    single { LiveTvDatabase.build(androidContext()) }
    single { get<LiveTvDatabase>().liveCacheDao() }
    single<ChannelRepository> {
        ChannelRepository(
            dao = get(),
            api = get(),
            sessionProvider = get(),
        )
    }
}
