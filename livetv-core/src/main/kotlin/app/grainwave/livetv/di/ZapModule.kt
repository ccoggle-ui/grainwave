// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.remote.RemoteShortcutResolver
import app.grainwave.livetv.zap.LastChannelStore
import app.grainwave.livetv.zap.LastChannelTracker
import app.grainwave.livetv.zap.PreferencesLastChannelStore
import app.grainwave.livetv.zap.SystemZapScheduler
import app.grainwave.livetv.zap.ZapScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_ZAP_DATA_STORE = named("livetv_zap_datastore")
private val LIVETV_ZAP_SCOPE = named("livetv_zap_scope")

/**
 * Koin definitions for the zapping engine.
 *
 * [LastChannelTracker] is a `single`: the pair of most recent channels must outlive a player screen
 * so Last Channel still flips after the guide was opened and closed. The scheduler is a `single`
 * too, so tests and screens share one seam.
 *
 * `ChannelNavigator`, `ChannelZapDebouncer` and `NumberEntryBuffer` are deliberately not bound
 * here: each carries the player screen's own `CoroutineScope` and its tune callback, which a Koin
 * definition cannot supply without parameters. Todo 43 builds them from `get<ZapScheduler>()` and
 * `get<LastChannelTracker>()`.
 */
val zapModule: Module =
    module {
        single(LIVETV_ZAP_DATA_STORE) { PreferencesLastChannelStore.createDataStore(androidContext()) }
        single(LIVETV_ZAP_SCOPE) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO + liveTvScopeFailureHandler("zap"))
        }
        single<LastChannelStore> { PreferencesLastChannelStore(get(LIVETV_ZAP_DATA_STORE)) }
        single {
            LastChannelTracker(
                store = get(),
                profileGate = get(),
                hiddenGate = get(),
                hiddenChannels = get(),
                scope = get(LIVETV_ZAP_SCOPE),
            )
        }
        single<ZapScheduler> { SystemZapScheduler }
        single { RemoteShortcutResolver(preferences = get(), entitlements = get()) }
    }
