// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import app.grainwave.livetv.data.LiveChannelEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that PiP RemoteAction intent strings map to the expected [ChannelNavigator] zap
 * directions and close callback without sleeps or Android framework dependencies.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PipActionsTest {
    private val channels = listOf(
        channel("1", 1.0, "News One"),
        channel("2", 2.0, "Sports Two"),
        channel("3", 3.0, "Movie Three"),
    )

    @Test
    fun `resolve maps channel up, channel down, and close actions`() {
        assertEquals(PipAction.Zap(ZapDirection.UP), PipActionMapper.resolve(PipActionMapper.ACTION_CHANNEL_UP))
        assertEquals(PipAction.Zap(ZapDirection.DOWN), PipActionMapper.resolve(PipActionMapper.ACTION_CHANNEL_DOWN))
        assertEquals(PipAction.Close, PipActionMapper.resolve(PipActionMapper.ACTION_CLOSE))
        assertNull(PipActionMapper.resolve("app.grainwave.livetv.phone.UNKNOWN"))
        assertNull(PipActionMapper.resolve(null))
    }

    @Test
    fun `channel up intent zaps navigator up and schedules debounced tune`() = runTest {
        val tuned = mutableListOf<String>()
        val previews = mutableListOf<String>()
        var closed = false
        val scheduler = virtualTimeScheduler()
        val debouncer = ChannelZapDebouncer(scope = this, scheduler = scheduler, debounceMs = 600L) { target ->
            tuned += target.channelId
        }
        val navigator = ChannelNavigator(source = { channels }, debouncer = debouncer)

        val handled = PipActionMapper.dispatch(
            action = PipActionMapper.ACTION_CHANNEL_UP,
            navigator = navigator,
            currentChannelId = "2",
            onZapPreview = { previews += it.channelId },
            onClose = { closed = true },
        )

        assertTrue(handled)
        assertFalse(closed)
        assertEquals(listOf("1"), previews)
        assertTrue(tuned.isEmpty())

        advanceTimeBy(600L)
        runCurrent()
        assertEquals(listOf("1"), tuned)
    }

    @Test
    fun `channel down intent zaps navigator down and wraps at end`() = runTest {
        val tuned = mutableListOf<String>()
        val previews = mutableListOf<String>()
        val scheduler = virtualTimeScheduler()
        val debouncer = ChannelZapDebouncer(scope = this, scheduler = scheduler, debounceMs = 600L) { target ->
            tuned += target.channelId
        }
        val navigator = ChannelNavigator(source = { channels }, debouncer = debouncer)

        val handled = PipActionMapper.dispatch(
            action = PipActionMapper.ACTION_CHANNEL_DOWN,
            navigator = navigator,
            currentChannelId = "3",
            onZapPreview = { previews += it.channelId },
        )

        assertTrue(handled)
        assertEquals(listOf("1"), previews)

        advanceTimeBy(600L)
        runCurrent()
        assertEquals(listOf("1"), tuned)
    }

    @Test
    fun `close intent invokes onClose without calling navigator`() {
        var closed = false
        val previews = mutableListOf<String>()
        val navigator = ChannelNavigator(source = { channels })

        val handled = PipActionMapper.dispatch(
            action = PipActionMapper.ACTION_CLOSE,
            navigator = navigator,
            currentChannelId = "2",
            onZapPreview = { previews += it.channelId },
            onClose = { closed = true },
        )

        assertTrue(handled)
        assertTrue(closed)
        assertTrue(previews.isEmpty())
    }

    @Test
    fun `unknown intent returns false and does nothing`() {
        var closed = false
        val previews = mutableListOf<String>()
        val navigator = ChannelNavigator(source = { channels })

        val handled = PipActionMapper.dispatch(
            action = "other.action",
            navigator = navigator,
            currentChannelId = "2",
            onZapPreview = { previews += it.channelId },
            onClose = { closed = true },
        )

        assertFalse(handled)
        assertFalse(closed)
        assertTrue(previews.isEmpty())
    }

    /**
     * A [ZapScheduler] whose wait suspends on the test dispatcher, so `advanceTimeBy` drives it and
     * the test never sleeps.
     */
    private fun virtualTimeScheduler(): ZapScheduler = object : ZapScheduler {
        override suspend fun await(ms: Long) {
            delay(ms)
        }
    }

    private fun channel(
        id: String,
        number: Double,
        name: String,
    ): LiveChannelEntity = LiveChannelEntity(
        scope = "scope",
        channelId = id,
        sortIndex = 0,
        number = number,
        name = name,
        groupId = 1,
    )
}
