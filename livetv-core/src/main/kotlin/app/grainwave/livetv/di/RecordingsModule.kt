// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.recordings.RecordingsRepository
import app.grainwave.livetv.recordings.RecordingsSource
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.repository.ChannelRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_RECORDINGS_SCOPE = named("livetv_recordings_scope")

/**
 * Koin definitions for the DVR layer: the recordings repository, the app-scoped [CoroutineScope] its
 * calls run on, and the recordings ViewModel.
 *
 * The ViewModel is a `single`: the Live TV root and the phone guide both read it, and its state (the
 * last list and the busy row) belongs to the app, not to one composition. Nothing is `createdAtStart`,
 * because `LiveTvCoreModuleTest` starts the graph on the JVM with no Android context.
 */
val recordingsModule: Module =
    module {
        single(LIVETV_RECORDINGS_SCOPE) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default + liveTvScopeFailureHandler("recordings"))
        }

        single<RecordingsSource> { RecordingsRepository(api = get()) }

        single {
            val gatewayRepo: ChannelRepository = get()
            RecordingsViewModel(
                source = get(),
                scope = get(LIVETV_RECORDINGS_SCOPE),
                profileGate = get(),
                identityTransitions = get(),
                hiddenChannels = get(),
                dao = get(),
                gatewayScopeProvider = { gatewayRepo.currentScope() },
                availabilityHolder = get(),
            )
        }
    }
