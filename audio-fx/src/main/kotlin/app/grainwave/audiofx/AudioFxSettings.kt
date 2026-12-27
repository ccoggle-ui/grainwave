// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** Which sound effects the viewer has switched on. */
data class AudioFxState(
    val clearVoices: Boolean = false,
    val nightSound: Boolean = false,
) {
    /** Whether any effect is on, and the player therefore has to decode the sound itself. */
    val anyEnabled: Boolean
        get() = clearVoices || nightSound
}

/**
 * The two sound switches, kept on this device only and shared by films and Live TV.
 *
 * [state] can be read without suspending while a player is being built. It holds the defaults, both
 * off, until the stored values have been read, which starts when this object is created: resolve it
 * at app start, or use [awaitLoaded] where suspending is possible.
 */
class AudioFxSettings(
    private val dataStore: DataStore<Preferences>,
    scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(AudioFxState())
    private val loaded = CompletableDeferred<Unit>()

    /** The switches in force. */
    val state: StateFlow<AudioFxState> = mutableState.asStateFlow()

    init {
        scope.launch {
            dataStore.data
                .catch { error ->
                    if (error is IOException) emit(emptyPreferences()) else throw error
                }
                .collect { preferences ->
                    mutableState.value = preferences.toState()
                    loaded.complete(Unit)
                }
        }
    }

    /** Waits until the stored switches have been read, then returns them. */
    suspend fun awaitLoaded(): AudioFxState {
        loaded.await()
        return state.value
    }

    /** Switches "Clearer voices" on or off; [state] has the new value when this returns. */
    suspend fun setClearVoices(enabled: Boolean) = write(KEY_CLEAR_VOICES, enabled)

    /** Switches "Night sound" on or off; [state] has the new value when this returns. */
    suspend fun setNightSound(enabled: Boolean) = write(KEY_NIGHT_SOUND, enabled)

    private suspend fun write(key: Preferences.Key<Boolean>, enabled: Boolean) {
        // Set here too: after a failed first read nothing collects the store any more.
        mutableState.value = dataStore.edit { it[key] = enabled }.toState()
    }

    private fun Preferences.toState(): AudioFxState =
        AudioFxState(
            clearVoices = this[KEY_CLEAR_VOICES] ?: false,
            nightSound = this[KEY_NIGHT_SOUND] ?: false,
        )

    companion object {
        const val DATA_STORE_NAME: String = "audio_fx_prefs"

        private val KEY_CLEAR_VOICES = booleanPreferencesKey("clear_voices")
        private val KEY_NIGHT_SOUND = booleanPreferencesKey("night_sound")

        /** Creates the `audio_fx_prefs` DataStore in [context]; a process may have only one. */
        fun createDataStore(context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { context.applicationContext.preferencesDataStoreFile(DATA_STORE_NAME) },
            )
    }
}
