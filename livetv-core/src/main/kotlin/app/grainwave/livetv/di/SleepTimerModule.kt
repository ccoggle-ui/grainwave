// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.player.SystemLiveClock
import app.grainwave.livetv.player.SystemLiveDelay
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.sleep.LiveSleepTimer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_SLEEP_TIMER_SCOPE = named("livetv_sleep_timer_scope")

/**
 * Koin definitions for the process-wide Live TV sleep timer.
 *
 * Nothing is `createdAtStart`: `LiveTvCoreModuleTest` starts `liveTvCoreModule` on the JVM with
 * no Android context.
 */
val sleepTimerModule: Module =
    module {
        single(LIVETV_SLEEP_TIMER_SCOPE) {
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + liveTvScopeFailureHandler("sleep timer"))
        }

        single {
            LiveSleepTimer(
                scope = get(LIVETV_SLEEP_TIMER_SCOPE),
                clock = SystemLiveClock,
                delay = SystemLiveDelay,
                profileAccess = get<LiveTvProfileGate>().access,
                sessionSignals = get<SiloSessionProvider>().sessionSignals,
            ).also(::recheckOnForeground)
        }
    }

/** Rechecks the timer deadline whenever the process returns from background or a screensaver freeze. */
private fun recheckOnForeground(timer: LiveSleepTimer) {
    val mainLooper = Looper.getMainLooper() ?: return
    val observer =
        object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                timer.recheck()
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
