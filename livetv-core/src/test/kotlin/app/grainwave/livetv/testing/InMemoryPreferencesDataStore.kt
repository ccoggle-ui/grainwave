// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory [DataStore] of [Preferences], for tests that only care what is written, not where.
 *
 * `PreferenceDataStoreFactory` cannot be used for a multi-write test on this project's build box:
 * datastore's `FileStorage` streams the new value into `<file>.tmp` and then renames it onto
 * `<file>`, and `java.io.File.renameTo` refuses to replace an existing file on Windows, so the
 * second write fails with an `IOException` thrown from `FileStorage.kt`. This store keeps the
 * `DataStore` contract a caller sees — a hot `data` flow and serialized `updateData` — without a
 * file, and two wrappers over one instance still see each other's writes.
 */
class InMemoryPreferencesDataStore(
    initial: Preferences = emptyPreferences(),
) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    private val writeMutex = Mutex()

    override val data: Flow<Preferences> = state.asStateFlow()

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        writeMutex.withLock {
            val updated = transform(state.value)
            state.value = updated
            updated
        }
}
