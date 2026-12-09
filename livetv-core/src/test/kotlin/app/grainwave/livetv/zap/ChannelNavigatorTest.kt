// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.zap

import app.grainwave.livetv.data.LiveChannelEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Zapping is what a viewer feels on every D-pad press, so the ordering rules, the wrap-around, the
 * number jump and the debounce are all pinned here. Virtual time drives the debounce; nothing
 * sleeps.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChannelNavigatorTest {
    private val channels =
        mutableListOf(
            channel("1", 1.0, "BBC One"),
            channel("2", 2.0, "BBC Two"),
            channel("5", 5.0, "Channel 5"),
        )

    @Test
    fun `neighbours step forward and backward in group order`() {
        val nav = navigator()

        assertEquals("2", nav.next("1")?.channelId)
        assertEquals("5", nav.next("2")?.channelId)
        assertEquals("2", nav.previous("5")?.channelId)
        assertEquals("1", nav.previous("2")?.channelId)
    }

    @Test
    fun `wraps around at both ends without leaving the group`() {
        val nav = navigator()

        assertEquals("1", nav.next("5")?.channelId)
        assertEquals("5", nav.previous("1")?.channelId)
    }

    @Test
    fun `single-channel group returns null when already on that channel`() {
        val nav = ChannelNavigator({ listOf(channel("1", 1.0, "BBC One")) })

        assertNull(nav.next("1"))
        assertNull(nav.previous("1"))
    }

    @Test
    fun `an unknown current id enters at the start forward and at the end backward`() {
        val nav = navigator()

        assertEquals("1", nav.next("nowhere")?.channelId)
        assertEquals("5", nav.previous("nowhere")?.channelId)
        assertEquals("1", nav.next(null)?.channelId)
        assertEquals("5", nav.previous(null)?.channelId)

        val single = ChannelNavigator({ listOf(channel("9", 9.0, "Only")) })
        assertEquals("9", single.next(null)?.channelId)
        assertEquals("9", single.previous("nowhere")?.channelId)
    }

    @Test
    fun `empty group and zero delta return null`() {
        val empty = ChannelNavigator({ emptyList() })

        assertNull(empty.next("1"))
        assertNull(empty.previous("1"))
        assertNull(navigator().step("1", 0))
    }

    @Test
    fun `a channel removed from the group mid-zap is skipped`() {
        val nav = navigator()
        assertEquals("2", nav.next("1")?.channelId)

        channels.removeAll { it.channelId == "2" }

        assertEquals("5", nav.next("1")?.channelId)
        // Stepping off a channel that no longer exists re-enters the group instead of throwing.
        assertEquals("1", nav.next("2")?.channelId)
        assertEquals("5", nav.previous("2")?.channelId)
    }

    @Test
    fun `a channel added to the group mid-zap is reachable`() {
        val nav = navigator()

        channels.add(channel("7", 7.0, "BBC News"))

        assertEquals("7", nav.next("5")?.channelId)
        assertEquals("7", nav.previous("1")?.channelId)
        assertEquals(4, nav.size)
    }

    @Test
    fun `a typed number tunes the nearest higher channel`() {
        val nav = navigator()

        assertEquals("5", nav.jumpTo(3.0)?.channelId)
        assertEquals("5", nav.jumpTo(5.0)?.channelId)
        assertEquals("1", nav.jumpTo(0.5)?.channelId)
        assertEquals(5.0, nav.jumpTo(3.0)?.displayNumber?.toDouble() ?: 0.0, 0.0)
    }

    @Test
    fun `a typed number above every channel has no target`() {
        val nav = navigator()

        assertNull(nav.jumpTo(6.0))
    }

    @Test
    fun `a group without numbered channels has no target`() {
        val nav = ChannelNavigator({ listOf(channel("a", null, "Unnumbered")) })

        assertNull(nav.jumpTo(1.0))
    }

    @Test
    fun `the debounce collapses rapid zaps into one tune`() =
        runTest {
            val tuned = mutableListOf<String>()
            val debouncer =
                ChannelZapDebouncer(
                    scope = backgroundScope,
                    onTune = { target -> tuned.add(target.channelId) },
                )
            val nav = ChannelNavigator({ channels.toList() }, debouncer)

            // Five presses, 200 ms apart: 1 -> 2 -> 5 -> 1 -> 2 -> 5.
            var current = "1"
            repeat(PRESSES) { index ->
                current = nav.zap(ZapDirection.DOWN, current)?.channelId ?: current
                if (index < PRESSES - 1) advanceTimeBy(200)
            }
            assertEquals("5", current)

            // Last press at t = 800 ms; +599 ms is still inside the debounce.
            advanceTimeBy(599)
            runCurrent()
            assertEquals(emptyList<String>(), tuned)

            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf("5"), tuned)
            nav.cancel()
        }

    @Test
    fun `zap returns its target before the debounce elapses`() =
        runTest {
            val tuned = mutableListOf<String>()
            val scheduler = RecordingZapScheduler()
            val debouncer =
                ChannelZapDebouncer(
                    scope = backgroundScope,
                    scheduler = scheduler,
                    onTune = { target -> tuned.add(target.channelId) },
                )
            val nav = ChannelNavigator({ channels.toList() }, debouncer)

            val target = nav.zap(ZapDirection.DOWN, "1")
            runCurrent()

            assertEquals("2", target?.channelId)
            assertEquals(listOf(ChannelZapDebouncer.DEFAULT_DEBOUNCE_MS), scheduler.waits)
            assertTrue("nothing tunes before the wait finishes", tuned.isEmpty())

            scheduler.elapse()
            runCurrent()

            assertEquals(listOf("2"), tuned)
            nav.cancel()
        }

    @Test
    fun `cancel drops a scheduled tune`() =
        runTest {
            val tuned = mutableListOf<String>()
            val scheduler = RecordingZapScheduler()
            val debouncer =
                ChannelZapDebouncer(
                    scope = backgroundScope,
                    scheduler = scheduler,
                    onTune = { target -> tuned.add(target.channelId) },
                )
            val nav = ChannelNavigator({ channels.toList() }, debouncer)

            nav.zap(ZapDirection.UP, "1")
            runCurrent()
            nav.cancel()
            scheduler.elapse()
            runCurrent()

            assertTrue("a cancelled zap never tunes", tuned.isEmpty())
        }

    @Test
    fun `a navigator without a debouncer only resolves targets`() =
        runTest {
            val nav = navigator()

            assertEquals("2", nav.zap(ZapDirection.DOWN, "1")?.channelId)
            assertEquals("5", nav.zap(ZapDirection.UP, "1")?.channelId)
            nav.cancel()
        }

    private fun navigator(): ChannelNavigator = ChannelNavigator({ channels.toList() })

    private companion object {
        private const val PRESSES = 5

        private fun channel(
            id: String,
            number: Double?,
            name: String,
        ) = LiveChannelEntity(
            scope = "scope",
            channelId = id,
            sortIndex = 0,
            number = number,
            name = name,
            groupId = 1,
        )
    }
}

/** A [ZapScheduler] that records its waits and only elapses when the test says so. */
private class RecordingZapScheduler : ZapScheduler {
    val waits = mutableListOf<Long>()

    private var pending: CompletableDeferred<Unit>? = null

    override suspend fun await(ms: Long) {
        waits.add(ms)
        val signal = CompletableDeferred<Unit>()
        pending = signal
        signal.await()
    }

    fun elapse() {
        pending?.complete(Unit)
        pending = null
    }
}
