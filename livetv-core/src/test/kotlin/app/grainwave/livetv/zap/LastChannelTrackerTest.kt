// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Last Channel is a toggle between two channels, so what matters is that recording a tune keeps
 * the channel being left — and that the pair is still there after the process restarts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LastChannelTrackerTest {
    private val store = FakeLastChannelStore()

    @Test
    fun `the first tune has no previous channel`() =
        runTest {
            val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())

            tracker.record("1")

            assertNull(tracker.previous.value)
            assertNull(store.stored)
        }

    @Test
    fun `recording a tune remembers the channel being left`() =
        runTest {
            val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())

            tracker.record("1")
            tracker.record("2")

            assertEquals("1", tracker.previous.value)
            assertEquals("1", store.stored)
        }

    @Test
    fun `last channel toggles between the two most recent channels`() =
        runTest {
            val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())

            tracker.record("1")
            tracker.record("2")
            assertEquals("1", tracker.previous.value)

            // The screen tunes what Last Channel pointed at, which records that tune in turn.
            val target = tracker.previous.value
            tracker.record(checkNotNull(target))
            assertEquals("2", tracker.previous.value)

            val back = tracker.previous.value
            tracker.record(checkNotNull(back))
            assertEquals("1", tracker.previous.value)
        }

    @Test
    fun `recording the channel that is already playing keeps the previous one`() =
        runTest {
            val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())

            tracker.record("1")
            tracker.record("2")
            tracker.record("2")

            assertEquals("1", tracker.previous.value)
            assertEquals(1, store.saves)
        }

    @Test
    fun `the previous channel survives a restart`() =
        runTest {
            LastChannelTracker(store, FakeLiveTvProfileGate()).apply {
                record("1")
                record("2")
            }

            val restarted = LastChannelTracker(store, FakeLiveTvProfileGate())
            assertEquals("1", restarted.restore())
            assertEquals("1", restarted.previous.value)
            // After a restart the first tune only re-establishes the current channel.
            restarted.record("3")
            assertEquals("1", restarted.previous.value)
            restarted.record("4")
            assertEquals("3", restarted.previous.value)
        }

    @Test
    fun `clear forgets the last channel`() =
        runTest {
            val tracker = LastChannelTracker(store, FakeLiveTvProfileGate())
            tracker.record("1")
            tracker.record("2")

            tracker.clear()

            assertNull(tracker.previous.value)
            assertNull(store.stored)
            assertNull(LastChannelTracker(store, FakeLiveTvProfileGate()).restore())
        }

    @Test
    fun `a blocked profile neither uses nor changes the saved pair`() =
        runTest {
            val gate = FakeLiveTvProfileGate()
            val tracker = LastChannelTracker(store, gate)
            tracker.record("1")
            tracker.record("2")

            gate.access.value = LiveTvProfileAccess.Blocked
            tracker.record("3")
            assertNull(tracker.previousAllowed())
            assertNull(tracker.restore())
            assertEquals("1", store.stored)

            gate.access.value = LiveTvProfileAccess.Allowed
            assertEquals("1", tracker.previousAllowed())
        }

    @Test
    fun `the previous channel persists in DataStore`() =
        runTest {
            // In memory: the file-backed store cannot take a second write on this project's build
            // box (see InMemoryPreferencesDataStore), and the keys are what this test pins.
            val dataStore = InMemoryPreferencesDataStore()
            val preferences = PreferencesLastChannelStore(dataStore)

            assertNull(preferences.load())

            preferences.save("42")
            assertEquals("42", preferences.load())

            // A second reader over the same store is what a restarted process sees.
            assertEquals("42", PreferencesLastChannelStore(dataStore).load())

            preferences.save(null)
            assertNull(preferences.load())
        }
}

/** In-memory [LastChannelStore] that stands in for the DataStore across a fake restart. */
private class FakeLastChannelStore : LastChannelStore {
    var stored: String? = null

    var saves: Int = 0
        private set

    override suspend fun load(): String? = stored

    override suspend fun save(channelId: String?) {
        stored = channelId
        saves++
    }
}
