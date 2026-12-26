// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.createLiveTvHttpClient
import app.grainwave.livetv.discovery.AndroidNetworkChangeMonitor
import app.grainwave.livetv.discovery.GatewayLocator
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.discovery.NetworkChangeMonitor
import app.grainwave.livetv.session.SiloAuthSessionProvider
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.requests.sentRequestCancelsModule
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_HTTP_CLIENT = named("livetv_http_client")
private val LIVETV_DATA_STORE = named("livetv_prefs_datastore")
private val LIVETV_DISCOVERY_SCOPE = named("livetv_discovery_scope")

/**
 * Koin definitions for the Live TV data layer: gateway API, Silo session bridge, and discovery.
 *
 * This is the one Live TV module both apps pass to `startKoin`, so it `includes` the feature
 * modules instead of asking each app for another seam line: [channelDataModule] (channel cache),
 * [guideModule] (guide windows), [playerModule] (live player), [remindersModule] (synced
 * reminders), [sportsModule] (sports hub and game detail), [transferModule] (device setup
 * transfer codes), [profileAccessModule] (restricted-profile gate), [sentRequestCancelsModule]
 * (cancelling requests that were already sent) and [sleepTimerModule] (Live TV sleep timer).
 *
 * Nothing in the resulting graph may be `createdAtStart`: `LiveTvCoreModuleTest` starts this module
 * on the JVM with no Android context, so `createEagerInstances()` has to instantiate nothing.
 */
val liveTvCoreModule: Module = module {
    includes(channelDataModule, guideModule, playerModule, recordingsModule, remindersModule, sportsModule, zapModule, sourceModule, transferModule, pinModule, profileAccessModule, sentRequestCancelsModule, sleepTimerModule)

    single<HttpClient>(LIVETV_HTTP_CLIENT) { createLiveTvHttpClient() }

    single(LIVETV_DATA_STORE) { LiveTvPreferences.createDataStore(androidContext()) }
    single { LiveTvPreferences(get(LIVETV_DATA_STORE)) }

    single<NetworkChangeMonitor> { AndroidNetworkChangeMonitor(androidContext()) }
    single { LiveTvAvailabilityHolder() }

    single<SiloSessionProvider> {
        SiloAuthSessionProvider(
            serverRegistry = get(),
            tokenManager = get(),
            authApi = get(),
        )
    }

    single {
        val holder: LiveTvAvailabilityHolder = get()
        LiveTvApi(
            httpClient = get(LIVETV_HTTP_CLIENT),
            sessionProvider = get(),
            baseUrlProvider = { holder.currentGatewayBaseUrl() },
            onNotEnabled = { holder.markNotEnabled() },
        )
    }

    single(LIVETV_DISCOVERY_SCOPE) {
        // Discovery runs at every launch, so a failed pass leaves availability at its prior state
        // instead of failing the process on an IO thread.
        CoroutineScope(SupervisorJob() + Dispatchers.IO + liveTvScopeFailureHandler("discovery"))
    }

    single {
        GatewayLocator(
            api = get(),
            sessionProvider = get(),
            preferences = get(),
            networkMonitor = get(),
            availabilityHolder = get(),
            scope = get(LIVETV_DISCOVERY_SCOPE),
        )
    }
}
