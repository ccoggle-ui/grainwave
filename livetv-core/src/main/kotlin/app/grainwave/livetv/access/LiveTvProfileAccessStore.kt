// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.access

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/**
 * The server, saved account and profile an answer belongs to.
 *
 * [handoffId] names one profile loan from a phone (a cast); it is null for the device's own sign-in.
 */
data class LiveTvProfileIdentity(
    val serverId: String,
    val accountId: String?,
    val profileId: String,
    val handoffId: String? = null,
) {
    /** A borrowed profile has no saved account to file an answer under, so it is never persisted. */
    val isSaved: Boolean
        get() = handoffId == null && accountId != null
}

/** The last known answer per saved identity, for offline starts and the background reminder worker. */
interface LiveTvProfileAccessStore {
    /** The last answer saved for exactly [identity], or null when there is none. */
    suspend fun load(identity: LiveTvProfileIdentity): LiveTvProfileAccess?

    /** Replaces the answer for [identity]; [LiveTvProfileAccess.Unknown] forgets it. */
    suspend fun save(
        identity: LiveTvProfileIdentity,
        access: LiveTvProfileAccess,
    )
}

/**
 * DataStore-backed [LiveTvProfileAccessStore] in its own `livetv_profile_access` file.
 *
 * An unreadable file reads as "no answer", which leaves Live TV closed until the server replies.
 */
class PreferencesLiveTvProfileAccessStore(
    private val dataStore: DataStore<Preferences>,
) : LiveTvProfileAccessStore {
    override suspend fun load(identity: LiveTvProfileIdentity): LiveTvProfileAccess? =
        when (
            dataStore.data
                .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
                .first()[key(identity)]
        ) {
            true -> LiveTvProfileAccess.Allowed
            false -> LiveTvProfileAccess.Blocked
            null -> null
        }

    override suspend fun save(
        identity: LiveTvProfileIdentity,
        access: LiveTvProfileAccess,
    ) {
        dataStore.edit { prefs ->
            when (access) {
                LiveTvProfileAccess.Allowed -> prefs[key(identity)] = true
                LiveTvProfileAccess.Blocked -> prefs[key(identity)] = false
                LiveTvProfileAccess.Unknown -> prefs.remove(key(identity))
            }
        }
    }

    companion object {
        const val DATA_STORE_NAME: String = "livetv_profile_access"

        // Server ids are base64url and account ids are UUIDs, so neither can contain the separator.
        private fun key(identity: LiveTvProfileIdentity) =
            booleanPreferencesKey("${identity.serverId}|${identity.accountId}|${identity.profileId}")

        /** Creates the singleton `livetv_profile_access` DataStore in [context]. */
        fun createDataStore(context: Context): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                produceFile = { context.applicationContext.preferencesDataStoreFile(DATA_STORE_NAME) },
            )
    }
}
