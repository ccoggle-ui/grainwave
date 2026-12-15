// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.remote

import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [RemoteShortcutResolver] across Pro-active, Pro-ended, and Pro-restored transitions:
 * active Pro resolves assigned actions, inactive Pro falls back to [RemoteAction.DEFAULT] for every
 * button, and saved assignments stay persisted in [LiveTvPreferences] without being cleared.
 */
class RemoteShortcutResolverTest {
    @Test
    fun `Pro resolves assigned actions, non-Pro falls back to DEFAULT, and saved assignments survive when Pro ends`() =
        runTest {
            val store = InMemoryPreferencesDataStore()
            val preferences = LiveTvPreferences(store)
            val entitlements = FakeEntitlements(initialPro = true)
            val resolver = RemoteShortcutResolver(preferences = preferences, entitlements = entitlements)

            // Unassigned buttons start at DEFAULT even with Pro active.
            assertEquals(RemoteAction.DEFAULT, resolver.effectiveAction(RemoteButton.RED))
            assertEquals(RemoteAction.DEFAULT, resolver.effectiveAction(RemoteButton.LONG_0))

            // Pro user assigns shortcuts (including an explicit NONE and a long-press).
            assertTrue(resolver.assign(RemoteButton.RED, RemoteAction.FAVORITES))
            assertTrue(resolver.assign(RemoteButton.BLUE, RemoteAction.MULTI_VIEW))
            assertTrue(resolver.assign(RemoteButton.YELLOW, RemoteAction.NONE))
            assertTrue(resolver.assign(RemoteButton.LONG_0, RemoteAction.LAST_CHANNEL))

            val expectedSaved = mapOf(
                RemoteButton.RED to RemoteAction.FAVORITES,
                RemoteButton.BLUE to RemoteAction.MULTI_VIEW,
                RemoteButton.YELLOW to RemoteAction.NONE,
                RemoteButton.LONG_0 to RemoteAction.LAST_CHANNEL,
            )

            // Collect state so preferences.current reflects the persisted writes.
            val persisted = preferences.remoteShortcuts.first { it == expectedSaved }
            assertEquals(expectedSaved, persisted)

            assertEquals(RemoteAction.FAVORITES, resolver.effectiveAction(RemoteButton.RED))
            assertEquals(RemoteAction.MULTI_VIEW, resolver.effectiveAction(RemoteButton.BLUE))
            assertEquals(RemoteAction.NONE, resolver.effectiveAction(RemoteButton.YELLOW))
            assertEquals(RemoteAction.LAST_CHANNEL, resolver.effectiveAction(RemoteButton.LONG_0))
            assertEquals(RemoteAction.DEFAULT, resolver.effectiveAction(RemoteButton.GREEN))
            assertEquals(expectedSaved, resolver.effectiveAssignments.first())

            // Pro ends: every button returns to DEFAULT, mutations are refused, and saved prefs remain.
            entitlements.setPro(false)

            for (button in RemoteButton.entries) {
                assertEquals(RemoteAction.DEFAULT, resolver.effectiveAction(button))
                assertEquals(RemoteAction.DEFAULT, resolver.effectiveAction(button, persisted))
            }
            assertEquals(emptyMap<RemoteButton, RemoteAction>(), resolver.effectiveAssignments.first())

            assertFalse(resolver.assign(RemoteButton.RED, RemoteAction.SPORTS))
            assertEquals(expectedSaved, resolver.savedAssignments.first())
            assertEquals(expectedSaved, LiveTvPreferences(store).remoteShortcuts.first())

            // Pro resumes: preserved assignments immediately take effect again.
            entitlements.setPro(true)

            assertEquals(RemoteAction.FAVORITES, resolver.effectiveAction(RemoteButton.RED))
            assertEquals(RemoteAction.MULTI_VIEW, resolver.effectiveAction(RemoteButton.BLUE))
            assertEquals(RemoteAction.NONE, resolver.effectiveAction(RemoteButton.YELLOW))
            assertEquals(RemoteAction.LAST_CHANNEL, resolver.effectiveAction(RemoteButton.LONG_0))
            assertEquals(expectedSaved, resolver.effectiveAssignments.first())
        }
}

private class FakeEntitlements(initialPro: Boolean) : Entitlements {
    private val _isPro = MutableStateFlow(initialPro)
    override val isPro: StateFlow<Boolean> = _isPro

    override fun has(feature: ProFeature): Boolean = _isPro.value

    fun setPro(pro: Boolean) {
        _isPro.value = pro
    }
}
