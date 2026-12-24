// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import androidx.work.WorkManager
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.reminders.AndroidReminderNotifications
import app.grainwave.livetv.reminders.GatewayReminderSource
import app.grainwave.livetv.reminders.PreferencesReminderMirror
import app.grainwave.livetv.reminders.ReminderMirror
import app.grainwave.livetv.reminders.ReminderNotifications
import app.grainwave.livetv.reminders.ReminderScheduler
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.reminders.ReminderSource
import app.grainwave.livetv.reminders.ReminderWorkerDeps
import app.grainwave.livetv.reminders.WorkManagerReminderScheduler
import app.grainwave.livetv.reminders.reminderLeadMs
import app.grainwave.livetv.session.SiloSessionProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_REMINDERS_DATA_STORE = named("livetv_reminders_datastore")
private val LIVETV_REMINDERS_SCOPE = named("livetv_reminders_scope")

/**
 * Koin definitions for synced reminders: the local mirror, the gateway source, the WorkManager
 * scheduler, the notification surface, and the app-scoped [ReminderService].
 *
 * The service is not created eagerly: `LiveTvCoreModuleTest` resolves this module on the JVM with
 * no Android context, and a `createdAtStart` single would instantiate the `Context`, Room and
 * WorkManager classes there and fail that test. "Reconcile on app start" is an explicit call instead
 * — todo 37 has the Android layer resolve the service once at app start (the `Application` seam
 * next to `startKoin`, or the Live TV root) and call [ReminderService.start], which is idempotent.
 * Resolving the service also installs the [ReminderWorkerDeps] a WorkManager-created worker cannot
 * receive through its constructor, because `koin-androidx-workmanager` is not a `:livetv-core`
 * dependency.
 */
val remindersModule: Module = module {
    single(LIVETV_REMINDERS_DATA_STORE) {
        PreferencesReminderMirror.createDataStore(androidContext())
    }
    single<ReminderMirror> { PreferencesReminderMirror(get(LIVETV_REMINDERS_DATA_STORE)) }
    single<ReminderNotifications> { AndroidReminderNotifications(androidContext()) }
    single<ReminderSource> { GatewayReminderSource(api = get()) }
    single<ReminderScheduler> {
        WorkManagerReminderScheduler(WorkManager.getInstance(androidContext()))
    }
    single(LIVETV_REMINDERS_SCOPE) {
        // Reconcile starts at app start; a failed pass leaves the mirror and schedule as they were.
        CoroutineScope(SupervisorJob() + Dispatchers.Default + liveTvScopeFailureHandler("reminders"))
    }

    single {
        val mirror: ReminderMirror = get()
        val notifications: ReminderNotifications = get()
        val preferences: LiveTvPreferences = get()
        val hiddenGate: HiddenChannelGate = get()
        val profileGate: LiveTvProfileGate = get()
        ReminderWorkerDeps.install(
            mirror = mirror,
            notifications = notifications,
            profileGate = profileGate,
            hiddenGate = hiddenGate,
        )
        ReminderService(
            source = get(),
            mirror = mirror,
            scheduler = get(),
            notifications = notifications,
            scope = get(LIVETV_REMINDERS_SCOPE),
            profileGate = profileGate,
            sessionSignals = get<SiloSessionProvider>().sessionSignals,
            clockMs = System::currentTimeMillis,
            // Read on every reconcile pass, so a lead time picked in Settings applies to the next
            // reminder without a restart; work already enqueued keeps the delay it was given.
            leadTimeMsProvider = { reminderLeadMs(preferences.state.first().reminderLeadMinutes) },
            hiddenGate = hiddenGate,
        )
    }
}
