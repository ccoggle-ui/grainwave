// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Number entry is the one zap path where the app decides when to act, so both commit triggers (the
 * 1500 ms timeout and OK) and the buffer's edges are pinned here. Virtual time drives the timeout.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NumberEntryBufferTest {
    @Test
    fun `digits accumulate and commit 1500 ms after the last one`() =
        runTest {
            val committed = mutableListOf<Int>()
            val buffer = buffer(committed)

            buffer.onDigit(1)
            buffer.onDigit(2)
            advanceTimeBy(1_499)
            runCurrent()

            assertTrue("nothing commits inside the wait", committed.isEmpty())
            assertEquals("12", buffer.digits.value)

            advanceTimeBy(1)
            runCurrent()

            assertEquals(listOf(12), committed)
            assertEquals("the buffer clears when it commits", "", buffer.digits.value)
        }

    @Test
    fun `a new digit restarts the commit timer`() =
        runTest {
            val committed = mutableListOf<Int>()
            val buffer = buffer(committed)

            buffer.onDigit(1)
            advanceTimeBy(1_000)
            buffer.onDigit(2)
            advanceTimeBy(1_000)
            runCurrent()

            assertTrue("the first timer was replaced", committed.isEmpty())

            advanceTimeBy(500)
            runCurrent()

            assertEquals(listOf(12), committed)
        }

    @Test
    fun `OK commits immediately and cancels the timeout`() =
        runTest {
            val committed = mutableListOf<Int>()
            val buffer = buffer(committed)

            buffer.onDigit(4)
            buffer.onDigit(2)
            val number = buffer.commit()

            assertEquals(42, number)
            assertEquals(listOf(42), committed)

            advanceTimeBy(5_000)
            runCurrent()

            assertEquals("the timeout must not commit twice", listOf(42), committed)
        }

    @Test
    fun `OK with no digits commits nothing`() =
        runTest {
            val committed = mutableListOf<Int>()
            val buffer = buffer(committed)

            assertNull(buffer.commit())
            advanceTimeBy(5_000)
            runCurrent()

            assertTrue(committed.isEmpty())
        }

    @Test
    fun `only digits are accepted`() =
        runTest {
            val committed = mutableListOf<Int>()
            val buffer = buffer(committed)

            buffer.onDigit(-1)
            buffer.onDigit(10)
            assertTrue("non-digits are ignored", buffer.digits.value.isEmpty())

            buffer.onDigit(7)
            advanceTimeBy(NumberEntryBuffer.DEFAULT_COMMIT_MS + 1)
            runCurrent()

            assertEquals(listOf(7), committed)
        }

    @Test
    fun `the buffer stops at five digits`() =
        runTest {
            val committed = mutableListOf<Int>()
            val buffer = buffer(committed)

            (1..7).forEach { buffer.onDigit(it) }

            assertEquals(NumberEntryBuffer.MAX_DIGITS, buffer.digits.value.length)
            assertEquals("12345", buffer.digits.value)

            buffer.commit()
            assertEquals(listOf(12345), committed)
        }

    @Test
    fun `clear drops the digits without committing`() =
        runTest {
            val committed = mutableListOf<Int>()
            val buffer = buffer(committed)

            buffer.onDigit(3)
            buffer.clear()
            advanceTimeBy(5_000)
            runCurrent()

            assertEquals("", buffer.digits.value)
            assertTrue(committed.isEmpty())
        }

    @Test
    fun `the commit wait goes through the injected scheduler`() =
        runTest {
            val committed = mutableListOf<Int>()
            val scheduler = RecordingScheduler()
            val buffer =
                NumberEntryBuffer(
                    scope = backgroundScope,
                    scheduler = scheduler,
                    onCommit = { number -> committed.add(number) },
                )

            buffer.onDigit(9)
            runCurrent()
            assertEquals(listOf(NumberEntryBuffer.DEFAULT_COMMIT_MS), scheduler.waits)
            assertTrue(committed.isEmpty())

            scheduler.elapse()
            runCurrent()

            assertEquals(listOf(9), committed)
        }

    private fun TestScope.buffer(committed: MutableList<Int>) =
        NumberEntryBuffer(
            scope = backgroundScope,
            onCommit = { number -> committed.add(number) },
        )
}

/** A [ZapScheduler] that records its waits and only elapses when the test says so. */
private class RecordingScheduler : ZapScheduler {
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
