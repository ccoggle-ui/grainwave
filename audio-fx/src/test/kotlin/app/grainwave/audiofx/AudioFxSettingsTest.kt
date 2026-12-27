// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The stores are in memory for the reason `InMemoryPreferencesDataStore` in `:livetv-core` gives: a
 * file-backed DataStore cannot be written twice on Windows.
 */
class AudioFxSettingsTest {
    private open class FakeStore : DataStore<Preferences> {
        protected val stored = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = stored

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(stored.value).also { stored.value = it }
    }

    private class UnreadableStore : FakeStore() {
        override val data: Flow<Preferences> = flow { throw IOException("unreadable") }
    }

    @Test
    fun `both switches are off until the viewer turns one on`() = runTest {
        val settings = AudioFxSettings(FakeStore(), backgroundScope)
        assertEquals(AudioFxState(clearVoices = false, nightSound = false), settings.state.value)
        assertEquals(AudioFxState(clearVoices = false, nightSound = false), settings.awaitLoaded())
        assertFalse(settings.state.value.anyEnabled)
    }

    @Test
    fun `a switch is in the snapshot when the call returns, and survives a restart`() = runTest {
        val store = FakeStore()
        val settings = AudioFxSettings(store, backgroundScope)

        settings.setNightSound(true)
        assertEquals(AudioFxState(nightSound = true), settings.state.value)
        assertTrue(settings.state.value.anyEnabled)
        settings.setClearVoices(true)
        settings.setNightSound(false)
        assertEquals(AudioFxState(clearVoices = true), settings.state.value)

        assertEquals(AudioFxState(clearVoices = true), AudioFxSettings(store, backgroundScope).awaitLoaded())
    }

    @Test
    fun `a change made elsewhere reaches the snapshot`() = runTest {
        val store = FakeStore()
        val films = AudioFxSettings(store, backgroundScope)
        films.awaitLoaded()
        AudioFxSettings(store, backgroundScope).setClearVoices(true)
        assertEquals(AudioFxState(clearVoices = true), films.state.first { it.anyEnabled })
    }

    @Test
    fun `a store that cannot be read leaves the effects off and the switches working`() = runTest {
        val settings = AudioFxSettings(UnreadableStore(), backgroundScope)
        assertEquals(AudioFxState(), settings.awaitLoaded())
        settings.setNightSound(true)
        assertEquals(AudioFxState(nightSound = true), settings.state.value)
    }
}
