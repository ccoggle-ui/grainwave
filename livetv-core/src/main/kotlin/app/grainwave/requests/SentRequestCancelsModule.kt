// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.requests

import app.grainwave.livetv.di.liveTvScopeFailureHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.siloserver.silo.network.createSiloClient
import org.siloserver.silo.repository.ProfileRepository

private val SENT_CANCEL_SCOPE = named("sent_cancel_scope")

/** Koin definitions for cancelling requests that were already sent. */
val sentRequestCancelsModule: Module =
    module {
        single(SENT_CANCEL_SCOPE) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default + liveTvScopeFailureHandler("sent cancel"))
        }
        single {
            val profiles: ProfileRepository = get()
            SentRequestCancels(
                api =
                    HttpSentCancelApi(
                        // A cancel must never be resent by the engine.
                        createSiloClient(
                            tokenManager = get(),
                            deviceMetadataProvider = getOrNull(),
                            diagnosticsObserver = getOrNull(),
                            cleartextOriginConsent = getOrNull(),
                            retryOnConnectionFailure = false,
                        ),
                    ),
                tokenManager = get(),
                identityTransitions = get(),
                scope = get(SENT_CANCEL_SCOPE),
                listProfiles = { profiles.listProfiles() },
            )
        }
    }
