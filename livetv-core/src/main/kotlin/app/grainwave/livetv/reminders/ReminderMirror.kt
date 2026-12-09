// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.reminders

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import app.grainwave.livetv.api.LiveTvJson
import app.grainwave.livetv.api.RemindersResponse
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/**
 * Local mirror of the gateway's `/me/reminders` list.
 *
 * The gateway stays the source of truth: the mirror only exists so the app can show reminder state
 * before the first sync of a launch, so a background [ReminderNotificationWorker] can tell whether
 * a reminder is still current, and so scheduling survives a process death without a network round
 * trip.
 */
interface ReminderMirror {
    /** Reads the mirrored reminders; empty when nothing was mirrored yet. */
    suspend fun load(): List<Reminder>

    /** Replaces the mirrored reminders. */
    suspend fun save(reminders: List<Reminder>)

    /** Drops every mirrored reminder, e.g. after a Silo account switch. */
    suspend fun clear() {
        save(emptyList())
    }
}

/**
 * DataStore-backed [ReminderMirror] in its own `livetv_reminders` file, persisting the gateway's
 * own [RemindersResponse] shape so the stored JSON and the wire JSON cannot drift apart.
 *
 * A corrupt or truncated file reads as "no reminders" rather than failing a sync.
 */
class PreferencesReminderMirror(
    private val dataStore: DataStore<Preferences>,
) : ReminderMirror {
    override suspend fun load(): List<Reminder> {
        val raw = dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()[KEY_REMINDERS]
            ?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        return runCatching {
            LiveTvJson.decodeFromString(RemindersResponse.serializer(), raw)
                .reminders
                .mapNotNull { it.toReminder() }
        }.getOrDefault(emptyList())
    }

    override suspend fun save(reminders: List<Reminder>) {
        val payload = RemindersResponse(
            etag = MIRROR_ETAG,
            reminders = reminders.map { it.toUserReminderDto() },
        )
        val encoded = LiveTvJson.encodeToString(RemindersResponse.serializer(), payload)
        dataStore.edit { prefs -> prefs[KEY_REMINDERS] = encoded }
    }

    companion object {
        const val DATA_STORE_NAME: String = "livetv_reminders"

        private const val MIRROR_ETAG: String = "local-mirror"

        private val KEY_REMINDERS = stringPreferencesKey("reminders_json")

        /** Creates the singleton `livetv_reminders` DataStore in [context]. */
        fun createDataStore(context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                produceFile = { context.applicationContext.preferencesDataStoreFile(DATA_STORE_NAME) },
            )
    }
}
