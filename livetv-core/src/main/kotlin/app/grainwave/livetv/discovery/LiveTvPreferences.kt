// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.reminders.REMINDER_LEAD_MINUTES_DEFAULT
import app.grainwave.livetv.reminders.normalizeReminderLeadMinutes
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * Persisted Live TV preferences: gateway discovery, the playback start buffer, whether sports
 * scores are hidden, and how long before a programme a reminder fires. Never stores credentials or
 * tokens.
 */
data class LiveTvGatewayPrefs(
    val discoveredGatewayUrl: String? = null,
    val manualOverrideUrl: String? = null,
    val preferLan: Boolean = true,
    val startBufferPreset: LiveStartBufferPreset = LiveStartBufferPreset.DEFAULT,
    val hideSportsScores: Boolean = true,
    val reminderLeadMinutes: Int = REMINDER_LEAD_MINUTES_DEFAULT,
)

/**
 * DataStore-backed persistence for the Live TV preferences above.
 *
 * [current] exists because the live player has to know the start-buffer preset while it builds its
 * ExoPlayer, where it cannot suspend: Media3 fixes `bufferForPlaybackMs` at build time and a Koin
 * factory cannot await a flow. The snapshot is refreshed by whoever collects [state], which the
 * discovery layer does at every app start.
 */
class LiveTvPreferences(
    private val dataStore: DataStore<Preferences>,
) {
    /** The preferences most recently emitted on [state]; the defaults until someone collects it. */
    @Volatile
    private var snapshot: LiveTvGatewayPrefs = LiveTvGatewayPrefs()

    /** The preferences in force without suspending; see the class note on how fresh this is. */
    val current: LiveTvGatewayPrefs
        get() = snapshot

    /** Emits persisted gateway, playback, sports and reminder preference updates. */
    val state: Flow<LiveTvGatewayPrefs> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            LiveTvGatewayPrefs(
                discoveredGatewayUrl = prefs[KEY_DISCOVERED_GATEWAY_URL]?.takeIf { it.isNotBlank() },
                manualOverrideUrl = prefs[KEY_MANUAL_OVERRIDE_URL]?.takeIf { it.isNotBlank() },
                preferLan = prefs[KEY_PREFER_LAN] ?: true,
                startBufferPreset = LiveStartBufferPreset.fromWire(prefs[KEY_START_BUFFER_PRESET]),
                hideSportsScores = prefs[KEY_HIDE_SPORTS_SCORES] ?: true,
                reminderLeadMinutes = normalizeReminderLeadMinutes(
                    prefs[KEY_REMINDER_LEAD_MINUTES] ?: REMINDER_LEAD_MINUTES_DEFAULT,
                ),
            )
        }
        .onEach { snapshot = it }

    /** Whether sports scores stay hidden across Live TV; the sports screens follow this. */
    val hideSportsScores: Flow<Boolean> = state.map { it.hideSportsScores }.distinctUntilChanged()

    /** Persists the last resolved gateway base URL. */
    suspend fun setDiscoveredGatewayUrl(url: String?) {
        val normalized = normalizeUrl(url)
        dataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(KEY_DISCOVERED_GATEWAY_URL)
            } else {
                prefs[KEY_DISCOVERED_GATEWAY_URL] = normalized
            }
        }
    }

    /** Persists or clears the user-configured manual gateway URL override. */
    suspend fun setManualOverrideUrl(url: String?) {
        val normalized = normalizeUrl(url)
        dataStore.edit { prefs ->
            if (normalized == null) {
                prefs.remove(KEY_MANUAL_OVERRIDE_URL)
            } else {
                prefs[KEY_MANUAL_OVERRIDE_URL] = normalized
            }
        }
    }

    /** Persists whether discovery should prefer `/info.lanBaseUrl` when reachable. */
    suspend fun setPreferLan(preferLan: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_PREFER_LAN] = preferLan
        }
    }

    /** Persists the start-buffer preset the next player is built with. */
    suspend fun setStartBufferPreset(preset: LiveStartBufferPreset) {
        dataStore.edit { prefs ->
            prefs[KEY_START_BUFFER_PRESET] = preset.wireValue
        }
    }

    /** Persists whether sports scores are hidden. */
    suspend fun setHideSportsScores(hide: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_HIDE_SPORTS_SCORES] = hide
        }
    }

    /**
     * Persists the reminder lead time in minutes.
     *
     * Only 1, 2 and 5 are offered; anything else snaps to the nearest of them (see
     * [normalizeReminderLeadMinutes]) so a stale or hand-edited value still schedules a reminder.
     */
    suspend fun setReminderLeadMinutes(minutes: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_REMINDER_LEAD_MINUTES] = normalizeReminderLeadMinutes(minutes)
        }
    }

    companion object {
        const val DATA_STORE_NAME: String = "livetv_prefs"

        private val KEY_DISCOVERED_GATEWAY_URL = stringPreferencesKey("discovered_gateway_url")
        private val KEY_MANUAL_OVERRIDE_URL = stringPreferencesKey("manual_override_url")
        private val KEY_PREFER_LAN = booleanPreferencesKey("prefer_lan")
        private val KEY_START_BUFFER_PRESET = stringPreferencesKey("start_buffer_preset")
        private val KEY_HIDE_SPORTS_SCORES = booleanPreferencesKey("hide_sports_scores")
        private val KEY_REMINDER_LEAD_MINUTES = intPreferencesKey("reminder_lead_minutes")

        /** Creates the singleton `livetv_prefs` DataStore in [context]. */
        fun createDataStore(context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                produceFile = { context.applicationContext.preferencesDataStoreFile(DATA_STORE_NAME) },
            )

        private fun normalizeUrl(raw: String?): String? =
            raw?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    }
}
