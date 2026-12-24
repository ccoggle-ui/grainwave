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
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.player.LiveChannel
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
 *
 * While the active profile may not use Live TV nothing is recorded or handed out. The saved channel
 * is kept, because it belongs to the device's other profiles too.
 */
class LastChannelTracker(
    private val store: LastChannelStore,
    private val profileGate: LiveTvProfileGate,
    private val hiddenGate: HiddenChannelGate? = null,
    hiddenChannels: HiddenChannels? = null,
    scope: CoroutineScope? = null,
) {
    private val _previous = MutableStateFlow<String?>(null)

    /** The channel id to tune on a Last Channel press, or `null` before a second tune. */
    val previous: StateFlow<String?> = _previous.asStateFlow()

    private val mutex = Mutex()
    private var current: String? = null

    init {
        if (hiddenChannels != null && scope != null) {
            scope.launch {
                hiddenChannels.snapshot.collect { snapshot ->
                    if (!snapshot.isEmpty || current != null || _previous.value != null) {
                        pruneHidden()
                    }
                }
            }
        }
    }

    /** Loads the persisted previous channel; call once per process, before the first tune. */
    suspend fun restore(): String? {
        if (!profileGate.allows()) return null
        return mutex.withLock {
            val stored = store.load()
            if (stored != null && !isAllowed(stored)) {
                _previous.value = null
                store.save(null)
                return@withLock null
            }
            _previous.value = stored
            stored
        }
    }

    /** Returns [previous] only when it is not hidden, scrubbing it otherwise. */
    suspend fun previousAllowed(): String? {
        if (!profileGate.allows()) return null
        return mutex.withLock {
            val prev = _previous.value ?: return@withLock null
            if (!isAllowed(prev)) {
                _previous.value = null
                store.save(null)
                return@withLock null
            }
            prev
        }
    }

    /** Records that [channelId] is now playing; the channel being left becomes [previous]. */
    suspend fun record(channelId: String) {
        val next = channelId.trim()
        if (next.isEmpty() || !profileGate.allows()) return
        mutex.withLock {
            if (!isAllowed(next)) {
                if (current == next) current = null
                scrubHiddenPreviousLocked()
                return@withLock
            }
            if (next == current) return@withLock
            val leaving = current
            current = next
            if (leaving == null || leaving == _previous.value) return@withLock
            if (!isAllowed(leaving)) {
                scrubHiddenPreviousLocked()
                return@withLock
            }
            _previous.value = leaving
            store.save(leaving)
        }
    }

    /** Forgets the last channel, e.g. after a Silo account switch. */
    suspend fun clear() {
        mutex.withLock {
            current = null
            _previous.value = null
            store.save(null)
        }
    }

    private suspend fun pruneHidden() {
        mutex.withLock {
            val cur = current
            if (cur != null && !isAllowed(cur)) {
                current = null
            }
            scrubHiddenPreviousLocked()
        }
    }

    private suspend fun scrubHiddenPreviousLocked() {
        val prev = _previous.value
        if (prev != null && !isAllowed(prev)) {
            _previous.value = null
            store.save(null)
        }
    }

    private suspend fun isAllowed(channelId: String): Boolean {
        val gate = hiddenGate ?: return true
        val id = channelId.toIntOrNull() ?: return true
        return gate.allows(LiveChannel(id = id))
    }
}
