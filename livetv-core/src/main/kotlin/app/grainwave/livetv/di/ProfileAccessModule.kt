// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.grainwave.livetv.access.LiveTvProfileAccessStore
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.PreferencesLiveTvProfileAccessStore
import app.grainwave.livetv.access.SiloLiveTvProfileGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.siloserver.silo.model.profile.ActiveProfileStore
import org.siloserver.silo.repository.ProfileRepository

private val LIVETV_PROFILE_ACCESS_DATA_STORE = named("livetv_profile_access_datastore")
private val LIVETV_PROFILE_ACCESS_SCOPE = named("livetv_profile_access_scope")

/**
 * Koin definitions for the restricted-profile gate.
 *
 * The gate starts itself when it is first resolved. Both apps resolve `ReminderService`, which needs
 * it, in `Application.onCreate`, so it is running before any screen and in a process that
 * WorkManager started for a reminder. Nothing is `createdAtStart`: `LiveTvCoreModuleTest` starts this
 * module on the JVM with no Android context.
 */
val profileAccessModule: Module =
    module {
        single(LIVETV_PROFILE_ACCESS_DATA_STORE) {
            PreferencesLiveTvProfileAccessStore.createDataStore(androidContext())
        }
        single<LiveTvProfileAccessStore> {
            PreferencesLiveTvProfileAccessStore(get(LIVETV_PROFILE_ACCESS_DATA_STORE))
        }
        single(LIVETV_PROFILE_ACCESS_SCOPE) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default + liveTvScopeFailureHandler("profile access"))
        }
        single<LiveTvProfileGate> {
            val profiles: ProfileRepository = get()
            SiloLiveTvProfileGate(
                tokenManager = get(),
                identityTransitions = get(),
                store = get(),
                scope = get(LIVETV_PROFILE_ACCESS_SCOPE),
                elapsedMs = SystemClock::elapsedRealtime,
                // The value it holds now needs no re-read: the gate loads the profile when it starts.
                refreshSignals = get<ActiveProfileStore>().activeProfile.drop(1),
                listProfiles = { profiles.listProfiles() },
            ).also(::refreshOnForeground)
        }
    }

/** Re-reads the profile whenever the app returns to the foreground. */
private fun refreshOnForeground(gate: SiloLiveTvProfileGate) {
    val mainLooper = Looper.getMainLooper() ?: return
    val observer =
        object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                gate.refresh()
            }
        }
    runCatching {
        if (Looper.myLooper() == mainLooper) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
        } else {
            Handler(mainLooper).post {
                runCatching { ProcessLifecycleOwner.get().lifecycle.addObserver(observer) }
            }
        }
    }
}
