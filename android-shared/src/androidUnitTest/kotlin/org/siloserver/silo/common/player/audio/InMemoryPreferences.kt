// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.common.player.audio

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** A preferences store that never touches the disk, for the sound-effect tests. */
internal class InMemoryPreferences : DataStore<Preferences> {
    private val stored = MutableStateFlow(emptyPreferences())

    override val data: Flow<Preferences> = stored

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(stored.value).also { stored.value = it }
}
