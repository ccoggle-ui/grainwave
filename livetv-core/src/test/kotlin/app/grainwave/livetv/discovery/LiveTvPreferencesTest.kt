// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.discovery

import app.grainwave.livetv.player.LiveStartBufferPreset
import app.grainwave.livetv.reminders.REMINDER_LEAD_MINUTES_DEFAULT
import app.grainwave.livetv.reminders.REMINDER_LEAD_TIME_MS
import app.grainwave.livetv.reminders.reminderLeadMs
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `livetv_prefs` additions of task 46b: defaults, round trips and the snapshot the player reads.
 *
 * The store is [InMemoryPreferencesDataStore] because a file-backed DataStore cannot be written
 * twice on Windows (`File.renameTo` refuses to replace an existing file), and every wait is an
 * explicit `first { … }` — no `advanceUntilIdle()` and no sleeps.
 */
class LiveTvPreferencesTest {
    @Test
    fun `defaults are the values the app behaved with before the preferences existed`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())

        val state = preferences.state.first()

        assertNull(state.discoveredGatewayUrl)
        assertNull(state.manualOverrideUrl)
        assertTrue(state.preferLan)
        assertEquals(LiveStartBufferPreset.BALANCED, state.startBufferPreset)
        assertEquals(1_500, state.startBufferPreset.bufferForPlaybackMs)
        assertTrue(state.hideSportsScores)
        assertEquals(REMINDER_LEAD_MINUTES_DEFAULT, state.reminderLeadMinutes)
        assertEquals(2, state.reminderLeadMinutes)
        assertEquals(REMINDER_LEAD_TIME_MS, reminderLeadMs(state.reminderLeadMinutes))
    }

    @Test
    fun `the three new preferences round trip through the store`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val preferences = LiveTvPreferences(store)

        preferences.setStartBufferPreset(LiveStartBufferPreset.STABLE)
        preferences.setHideSportsScores(false)
        preferences.setReminderLeadMinutes(5)

        val written = preferences.state.first { state ->
            state.startBufferPreset == LiveStartBufferPreset.STABLE &&
                !state.hideSportsScores &&
                state.reminderLeadMinutes == 5
        }
        assertEquals(LiveStartBufferPreset.STABLE, written.startBufferPreset)
        assertFalse(written.hideSportsScores)
        assertEquals(5, written.reminderLeadMinutes)

        // A second wrapper over the same store reads the same values: nothing is kept in memory.
        val reopened = LiveTvPreferences(store).state.first()
        assertEquals(LiveStartBufferPreset.STABLE, reopened.startBufferPreset)
        assertFalse(reopened.hideSportsScores)
        assertEquals(5, reopened.reminderLeadMinutes)
    }

    @Test
    fun `a lead time that is not offered snaps to the nearest one`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())

        preferences.setReminderLeadMinutes(3)
        assertEquals(2, preferences.state.first().reminderLeadMinutes)

        preferences.setReminderLeadMinutes(4)
        assertEquals(5, preferences.state.first { it.reminderLeadMinutes == 5 }.reminderLeadMinutes)

        preferences.setReminderLeadMinutes(1)
        assertEquals(1, preferences.state.first { it.reminderLeadMinutes == 1 }.reminderLeadMinutes)
    }

    @Test
    fun `current exposes the last emitted state for the player that cannot suspend`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())

        // Nothing collected yet: the defaults, i.e. exactly what the engine hardcoded before.
        assertEquals(LiveStartBufferPreset.BALANCED, preferences.current.startBufferPreset)
        assertEquals(1_500, preferences.current.startBufferPreset.bufferForPlaybackMs)

        preferences.setStartBufferPreset(LiveStartBufferPreset.FAST)
        preferences.state.first { it.startBufferPreset == LiveStartBufferPreset.FAST }

        assertEquals(LiveStartBufferPreset.FAST, preferences.current.startBufferPreset)
        assertEquals(1_000, preferences.current.startBufferPreset.bufferForPlaybackMs)
    }

    @Test
    fun `hide sports scores is also readable on its own`() = runTest {
        val preferences = LiveTvPreferences(InMemoryPreferencesDataStore())
        assertTrue(preferences.hideSportsScores.first())

        preferences.setHideSportsScores(false)

        assertFalse(preferences.hideSportsScores.first { hidden -> !hidden })
    }
}
