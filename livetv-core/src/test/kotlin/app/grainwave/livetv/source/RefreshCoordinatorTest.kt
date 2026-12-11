// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RefreshCoordinator] single-flight semantics: one source's refresh waits for
 * the other's, different sources never block, and the lock is released on
 * exception and on cancellation. No sleeps — [CompletableDeferred] gates
 * driven by `runCurrent`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RefreshCoordinatorTest {

    @Test
    fun `two calls for the same source run one after the other`() =
        runTest {
            val coordinator = RefreshCoordinator()
            val events = mutableListOf<String>()
            val releaseFirst = CompletableDeferred<Unit>()

            val first =
                async {
                    coordinator.withSourceLock("src-a") {
                        events += "first-start"
                        releaseFirst.await()
                        events += "first-end"
                        "first"
                    }
                }
            runCurrent()
            assertEquals(listOf("first-start"), events)

            val second =
                async {
                    coordinator.withSourceLock("src-a") {
                        events += "second"
                        "second"
                    }
                }
            runCurrent()

            assertEquals("the second call waits for the first", listOf("first-start"), events)
            assertFalse(second.isCompleted)

            releaseFirst.complete(Unit)
            runCurrent()

            assertEquals("first", first.await())
            assertEquals("second", second.await())
            assertEquals(listOf("first-start", "first-end", "second"), events)
        }

    @Test
    fun `calls for different sources run concurrently`() =
        runTest {
            val coordinator = RefreshCoordinator()
            val events = mutableListOf<String>()
            val releaseFirst = CompletableDeferred<Unit>()

            val first =
                async {
                    coordinator.withSourceLock("src-a") {
                        events += "a-start"
                        releaseFirst.await()
                        events += "a-end"
                        "a"
                    }
                }
            runCurrent()

            val second =
                async {
                    coordinator.withSourceLock("src-b") {
                        events += "b"
                        "b"
                    }
                }
            runCurrent()

            assertEquals("the other source is not blocked by src-a", "b", second.await())
            assertFalse("src-a is still held", first.isCompleted)

            releaseFirst.complete(Unit)
            runCurrent()

            assertEquals("a", first.await())
            assertEquals(listOf("a-start", "b", "a-end"), events)
        }

    @Test
    fun `an exception releases the lock`() =
        runTest {
            val coordinator = RefreshCoordinator()

            val failure =
                runCatching {
                    coordinator.withSourceLock<String>("src-a") {
                        throw IllegalStateException("boom")
                    }
                }.exceptionOrNull()

            assertTrue(failure is IllegalStateException)
            assertEquals("boom", failure?.message)
            assertEquals(
                "the next call for the same source proceeds",
                "after",
                coordinator.withSourceLock("src-a") { "after" },
            )
        }

    @Test
    fun `cancelling the holder releases the lock`() =
        runTest {
            val coordinator = RefreshCoordinator()
            val events = mutableListOf<String>()
            val neverReleased = CompletableDeferred<Unit>()

            val holder =
                async {
                    coordinator.withSourceLock("src-a") {
                        events += "holder"
                        neverReleased.await()
                        "holder"
                    }
                }
            runCurrent()
            val second =
                async {
                    coordinator.withSourceLock("src-a") {
                        events += "second"
                        "second"
                    }
                }
            runCurrent()
            assertFalse(second.isCompleted)

            holder.cancel()
            runCurrent()

            assertTrue(holder.isCancelled)
            assertEquals("the waiter proceeds once the holder is cancelled", "second", second.await())
            assertEquals(listOf("holder", "second"), events)
        }

    @Test
    fun `cancelling a waiter neither runs its block nor strands the lock`() =
        runTest {
            val coordinator = RefreshCoordinator()
            val events = mutableListOf<String>()
            val releaseHolder = CompletableDeferred<Unit>()

            val holder =
                async {
                    coordinator.withSourceLock("src-a") {
                        events += "holder"
                        releaseHolder.await()
                        "holder"
                    }
                }
            runCurrent()
            val waiter =
                async {
                    coordinator.withSourceLock("src-a") {
                        events += "waiter"
                        "waiter"
                    }
                }
            runCurrent()

            waiter.cancel()
            runCurrent()

            assertTrue(waiter.isCancelled)
            assertEquals(listOf("holder"), events)

            releaseHolder.complete(Unit)
            runCurrent()

            assertEquals("holder", holder.await())
            assertEquals(
                "a later call still acquires the lock",
                "third",
                coordinator.withSourceLock("src-a") { "third" },
            )
            assertEquals(listOf("holder"), events)
        }
}
