// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.grainwave.livetv.pin.LiveTvPin
import app.grainwave.livetv.pin.LiveTvPinSession
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Koin definitions for the app-wide Live TV PIN and its in-memory unlock session.
 *
 * Nothing is `createdAtStart`: [LiveTvCoreModuleTest] starts this module on the JVM with no
 * Android context. When [LiveTvPinSession] is instantiated on Android, a process-lifecycle
 * observer locks the session whenever the app moves to the background (`ON_STOP`).
 */
val pinModule: Module =
    module {
        single { LiveTvPinSession().also(::attachProcessLifecycleLock) }
        single {
            LiveTvPin(
                credentialVault = get(),
                session = get(),
            )
        }
    }

private fun attachProcessLifecycleLock(session: LiveTvPinSession) {
    val mainLooper = Looper.getMainLooper() ?: return
    val observer =
        object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                session.lock()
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
