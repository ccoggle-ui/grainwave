// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module

private const val AUDIO_FX_TAG = "GrainwaveAudioFx"

/**
 * Koin definition of the sound switches. The film player's and Live TV's modules can both `includes`
 * this one; Koin loads it once, so they share one [AudioFxSettings] and its single DataStore.
 *
 * Nothing is `createdAtStart`: `LiveTvCoreModuleTest` starts its graph on the JVM without a Context.
 */
val audioFxModule: Module =
    module {
        single {
            AudioFxSettings(
                dataStore = AudioFxSettings.createDataStore(androidContext()),
                // An unreadable store costs the effects, never the app.
                scope = CoroutineScope(
                    SupervisorJob() + Dispatchers.IO +
                        CoroutineExceptionHandler { _, failure ->
                            Log.w(AUDIO_FX_TAG, "settings scope failed: ${failure::class.simpleName}")
                        },
                ),
            )
        }
    }
