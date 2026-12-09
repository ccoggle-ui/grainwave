// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/** Persistence for the channel that was playing before the current one. */
interface LastChannelStore {
    /** The persisted channel id, or `null` when nothing was stored yet. */
    suspend fun load(): String?

    /** Replaces the persisted channel id; `null` clears it. */
    suspend fun save(channelId: String?)
}

/**
 * DataStore-backed [LastChannelStore] in its own `livetv_zap` file.
 *
 * A corrupt or unreadable file reads as "no last channel" instead of failing the tune that is
 * trying to record one.
 */
class PreferencesLastChannelStore(
    private val dataStore: DataStore<Preferences>,
) : LastChannelStore {
    override suspend fun load(): String? =
        dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()[KEY_LAST_CHANNEL]
            ?.takeIf { it.isNotBlank() }

    override suspend fun save(channelId: String?) {
        dataStore.edit { prefs ->
            if (channelId == null) {
                prefs.remove(KEY_LAST_CHANNEL)
            } else {
                prefs[KEY_LAST_CHANNEL] = channelId
            }
        }
    }

    companion object {
        const val DATA_STORE_NAME: String = "livetv_zap"

        private val KEY_LAST_CHANNEL = stringPreferencesKey("last_channel_id")

        /** Creates the singleton `livetv_zap` DataStore in [context]. */
        fun createDataStore(context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                produceFile = { context.applicationContext.preferencesDataStoreFile(DATA_STORE_NAME) },
            )
    }
}

/**
 * Remembers the channel before the current one, so `KEYCODE_LAST_CHANNEL` can flip back.
 *
 * Call [record] on every successful tune: the channel that is being left becomes [previous] and is
 * persisted, so pressing Last Channel twice goes back and forth between the two most recent
 * channels and the pair survives a restart through [restore]. Recording the channel that is
 * already current is a no-op, so a retry or a re-emit of the same tune never loses the previous
 * channel.
 */
class LastChannelTracker(
    private val store: LastChannelStore,
) {
    private val _previous = MutableStateFlow<String?>(null)

    /** The channel id to tune on a Last Channel press, or `null` before a second tune. */
    val previous: StateFlow<String?> = _previous.asStateFlow()

    private var current: String? = null

    /** Loads the persisted previous channel; call once per process, before the first tune. */
    suspend fun restore(): String? {
        val stored = store.load()
        _previous.value = stored
        return stored
    }

    /** Records that [channelId] is now playing; the channel being left becomes [previous]. */
    suspend fun record(channelId: String) {
        val next = channelId.trim()
        if (next.isEmpty() || next == current) return
        val leaving = current
        current = next
        if (leaving == null || leaving == _previous.value) return
        _previous.value = leaving
        store.save(leaving)
    }

    /** Forgets the last channel, e.g. after a Silo account switch. */
    suspend fun clear() {
        current = null
        _previous.value = null
        store.save(null)
    }
}
