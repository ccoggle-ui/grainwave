// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.requests

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.model.request.MediaRequest
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.TokenManagerImpl

/** The store over Silo's real [DefaultIdentityTransitionBarrier], with a scripted plugin. */
@OptIn(ExperimentalCoroutinesApi::class)
class SentRequestCancelsTest {
    private val barrier = DefaultIdentityTransitionBarrier()
    private val tokens = FakeIdentity()
    private val api = FakeApi()
    private val events = mutableListOf<SentCancelEvent>()
    private var profiles: ApiResult<List<Profile>> =
        ApiResult.Success(listOf(Profile(id = "main", name = "Main", isPrimary = true), Profile(id = "other", name = "O")))

    @Test
    fun `without the plugin nothing else is asked and nothing is offered`() =
        runTest {
            api.plugin = CancelCall.Ok(null)
            val store = store()
            screen(store).cancel()
            screen(store)

            assertEquals(listOf("plugins"), api.calls)
            assertFalse(store.state.value.canStop(request()))
        }

    @Test
    fun `cancelling switched off is kept, and no answer is asked again by the next screen`() =
        runTest {
            api.capability = CancelCall.Refused(CancelRefusal.Unavailable)
            val store = store()
            screen(store).cancel()
            assertFalse(store.state.value.available)

            api.capability = CancelCall.Ok(false)
            screen(store).cancel()
            screen(store)

            assertEquals(listOf("plugins", "capability", "plugins", "capability"), api.calls)
            assertFalse(store.state.value.available)
        }

    @Test
    fun `a profile stops its own requests and the primary profile stops any`() =
        runTest {
            val mine = request(profileId = "other")
            val theirs = request(profileId = "main")
            tokens.current = scopeOf("other")
            val store = store()
            screen(store)

            assertTrue(store.state.value.canStop(mine))
            assertTrue(store.state.value.canStop(mine.copy(status = "downloading")))
            assertFalse(store.state.value.canStop(theirs))
            assertFalse(store.state.value.canStop(mine.copy(status = "pending")))
            assertFalse(store.state.value.canStop(mine.copy(status = "approved")))
            assertFalse(store.state.value.canStop(mine.copy(outcome = "failed")))

            switchTo(scopeOf("main"))
            assertTrue(store.state.value.canStop(mine))
        }

    @Test
    fun `an unreadable profile list means not primary`() =
        runTest {
            profiles = ApiResult.NetworkError(java.io.IOException("offline"))
            val store = store()
            screen(store)

            assertTrue(store.state.value.available)
            assertFalse(store.state.value.canStop(request(profileId = "other")))
        }

    @Test
    fun `a request being cancelled reads as queued whatever Silo says`() =
        runTest {
            api.list = listOf(cancellation(CancellationState.Cancelling))
            val store = store()
            screen(store)
            val state = store.state.value
            val failed = request().copy(outcome = "failed", status = "failed", state = "failed", lastError = "x")

            val shown = state.mask(failed)

            assertEquals("queued", shown.status)
            assertEquals("active", shown.outcome)
            assertNull(shown.state)
            assertEquals("", shown.lastError)
            assertFalse(shown.isRemovableFailure)
            assertFalse(state.canStop(shown))
            assertTrue(state.isCancellingTitle("movie", 5))
            assertFalse(state.isCancellingTitle("series", 5))
            val other = request(id = "req-2")
            assertSame(other, state.mask(other))
        }

    @Test
    fun `two presses send one cancel, and 202 shows cancelling at once`() =
        runTest {
            val held = CompletableDeferred<CancelCall<CancellationState>>()
            api.post = { held.await() }
            val store = store()
            screen(store)

            store.start(request())
            store.start(request())
            assertTrue(store.state.value.isCancelling(request()))
            runCurrent()

            api.list = listOf(cancellation(CancellationState.Cancelling))
            held.complete(CancelCall.Ok(CancellationState.Cancelling))
            runCurrent()

            store.start(request())
            runCurrent()

            assertEquals(1, api.count("cancel"))
            assertTrue(store.state.value.isCancelling(request()))
            assertEquals(listOf<SentCancelEvent>(SentCancelEvent.Started), events)
            assertEquals(0, store.state.value.changes)
        }

    @Test
    fun `200 says cancelled and asks for the lists again`() =
        runTest {
            api.post = { CancelCall.Ok(CancellationState.Cancelled) }
            val store = store()
            screen(store)

            store.start(request())
            runCurrent()

            assertEquals(listOf<SentCancelEvent>(SentCancelEvent.Cancelled), events)
            assertEquals(1, store.state.value.changes)
        }

    @Test
    fun `a request read before its cancel went through offers nothing until it is read again`() =
        runTest {
            api.list = listOf(cancellation(CancellationState.Cancelled, finishedAt = "2026-01-02T00:00:00Z"))
            val store = store()
            screen(store)
            val state = store.state.value
            val old = request()
            val oldFailed = old.copy(outcome = "failed", updatedAt = "2026-01-01T23:59:59.5Z")

            assertFalse(state.canStop(old))
            assertTrue(state.isCancelling(old))
            assertFalse(state.mask(oldFailed).isRemovableFailure)

            val cancelled = old.copy(outcome = "cancelled")
            assertSame(cancelled, state.mask(cancelled))
            val triedAgain = old.copy(updatedAt = "2026-01-03T00:00:00Z")
            assertTrue(state.canStop(triedAgain))
            assertSame(triedAgain, state.mask(triedAgain))

            store.start(old)
            runCurrent()
            assertEquals(0, api.count("cancel"))
        }

    @Test
    fun `one that arrived is not offered again, one that gave up is`() =
        runTest {
            api.list = listOf(cancellation(CancellationState.Arrived, finishedAt = "2026-01-02T00:00:00Z"))
            val store = store()
            screen(store).cancel()
            assertFalse(store.state.value.canStop(request()))
            assertFalse(store.state.value.isCancelling(request()))

            api.list = listOf(cancellation(CancellationState.GaveUp, finishedAt = "2026-01-02T00:00:00Z"))
            screen(store)
            assertTrue(store.state.value.canStop(request()))
        }

    @Test
    fun `an unclear answer reads the list instead of sending again`() =
        runTest {
            api.post = {
                api.list = listOf(cancellation(CancellationState.Cancelling))
                CancelCall.Refused(CancelRefusal.Unavailable)
            }
            val store = store()
            screen(store)

            store.start(request())
            runCurrent()

            assertEquals(1, api.count("cancel"))
            assertTrue(store.state.value.isCancelling(request()))
            assertEquals(listOf<SentCancelEvent>(SentCancelEvent.Refused(CancelRefusal.Unavailable)), events)
            assertEquals(1, store.state.value.changes)
        }

    @Test
    fun `each ending is announced once`() =
        runTest {
            val endings =
                mapOf(
                    CancellationState.Cancelled to SentCancelEvent.Cancelled,
                    CancellationState.Arrived to SentCancelEvent.Arrived,
                    CancellationState.GaveUp to SentCancelEvent.GaveUp,
                    null to null,
                )
            api.list = listOf(cancellation(CancellationState.Cancelling))
            val store = store()
            screen(store)

            for ((ending, message) in endings) {
                api.list = listOf(cancellation(CancellationState.Cancelling))
                screen(store).cancel()
                events.clear()
                val before = store.state.value.changes

                api.list = listOfNotNull(ending?.let { cancellation(it) })
                advanceTimeBy(CANCEL_POLL_INTERVAL_MS * 3)

                assertEquals("$ending", listOfNotNull(message), events)
                assertEquals("$ending", before + 1, store.state.value.changes)
            }
        }

    @Test
    fun `a cancel already finished on the first read is not announced, only noted`() =
        runTest {
            api.list = listOf(cancellation(CancellationState.GaveUp))
            val store = store()
            screen(store)

            assertTrue(events.isEmpty())
            assertEquals(CancelNote.GaveUp, store.state.value.noteFor(request()))
            assertNull(store.state.value.noteFor(request().copy(outcome = "cancelled")))
        }

    @Test
    fun `polling runs only while something is cancelling and a screen is open`() =
        runTest {
            val store = store()
            val idle = screen(store)
            advanceTimeBy(CANCEL_POLL_INTERVAL_MS * 3)
            assertEquals(1, api.count("list"))
            idle.cancel()

            api.list = listOf(cancellation(CancellationState.Cancelling))
            val open = screen(store)
            advanceTimeBy(CANCEL_POLL_INTERVAL_MS * 2 + 1)
            assertEquals(4, api.count("list"))

            open.cancel()
            advanceTimeBy(CANCEL_POLL_INTERVAL_MS * 3)
            assertEquals(4, api.count("list"))

            screen(store)
            val second = screen(store)
            api.listFails = true
            val whileFailing = api.count("list")
            advanceTimeBy(CANCEL_POLL_INTERVAL_MS + 1)
            assertTrue("a failed poll keeps the last state", store.state.value.isCancelling(request()))
            assertEquals("two screens share one poll", whileFailing + 1, api.count("list"))
            second.cancel()

            api.listFails = false
            api.list = emptyList()
            advanceTimeBy(CANCEL_POLL_INTERVAL_MS)
            val atEnd = api.count("list")
            advanceTimeBy(CANCEL_POLL_INTERVAL_MS * 3)
            assertEquals(atEnd, api.count("list"))
        }

    @Test
    fun `an answer that arrives after a profile switch is dropped`() =
        runTest {
            val held = CompletableDeferred<CancelCall<CancellationState>>()
            api.post = { held.await() }
            val store = store()
            val open = screen(store)
            store.start(request())
            runCurrent()
            open.cancel()

            barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) {
                assertEquals(SentCancelState(), store.state.value)
                tokens.current = scopeOf("other")
            }
            held.complete(CancelCall.Ok(CancellationState.Cancelling))
            runCurrent()

            assertEquals(SentCancelState(), store.state.value)
            assertTrue(events.isEmpty())
        }

    @Test
    fun `news reaches one screen, and none after the identity changed`() =
        runTest {
            api.post = { CancelCall.Ok(CancellationState.Cancelled) }
            val store = store()
            val elsewhere = mutableListOf<SentCancelEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.events.collect { elsewhere += it } }
            screen(store)
            store.start(request())
            runCurrent()
            assertEquals(1, events.size + elsewhere.size)

            for (kind in listOf(IdentityTransitionKind.SERVER_SWITCH, IdentityTransitionKind.SIGN_OUT)) {
                tokens.current = scopeOf("main")
                screen(store).cancel()
                store.start(request(id = "$kind"))
                barrier.changing(kind) { tokens.current = null }
                runCurrent()
                assertFalse(store.state.value.available)
                assertEquals("nothing was sent for $kind", 1, api.count("cancel"))
            }
        }

    @Test
    fun `an open screen loads the next identity, and signing out leaves nothing`() =
        runTest {
            api.list = listOf(cancellation(CancellationState.Cancelling))
            val store = store()
            screen(store)

            api.list = emptyList()
            switchTo(scopeOf("other"))
            assertEquals("other", store.state.value.profileId)
            assertTrue(store.state.value.records.isEmpty())
            assertEquals(2, api.count("plugins"))

            switchTo(null)
            assertEquals(SentCancelState(), store.state.value)
            assertTrue(events.isEmpty())
        }

    private fun TestScope.store(): SentRequestCancels {
        val store =
            SentRequestCancels(
                api = api,
                tokenManager = tokens,
                identityTransitions = barrier,
                scope = backgroundScope,
                listProfiles = { profiles },
            )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.events.collect { events += it } }
        return store
    }

    private fun TestScope.screen(store: SentRequestCancels): Job {
        val job = backgroundScope.launch { store.observe() }
        runCurrent()
        return job
    }

    private suspend fun TestScope.switchTo(next: AuthScopeSnapshot?) {
        barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) { tokens.current = next }
        runCurrent()
    }

    private fun request(
        id: String = "req-1",
        profileId: String = "main",
    ) = MediaRequest(
        id = id,
        mediaType = "movie",
        tmdbId = 5,
        title = "T",
        status = "queued",
        outcome = "active",
        requestedByProfileId = profileId,
        createdAt = "2026-01-01T00:00:00Z",
        updatedAt = "2026-01-01T00:00:00Z",
    )

    private fun cancellation(
        state: CancellationState,
        finishedAt: String? = null,
    ) = Cancellation(requestId = "req-1", mediaType = "movie", tmdbId = 5, state = state, finishedAt = finishedAt)

    private class FakeApi : SentCancelApi {
        val calls = mutableListOf<String>()
        var plugin: CancelCall<String?> = CancelCall.Ok("9")
        var capability: CancelCall<Boolean> = CancelCall.Ok(true)
        var list: List<Cancellation> = emptyList()
        var listFails = false
        var post: suspend () -> CancelCall<CancellationState> = { CancelCall.Ok(CancellationState.Cancelling) }

        fun count(call: String) = calls.count { it == call }

        override suspend fun findPlugin(scope: AuthScopeSnapshot): CancelCall<String?> {
            calls += "plugins"
            return plugin
        }

        override suspend fun canCancel(scope: AuthScopeSnapshot, installation: String): CancelCall<Boolean> {
            calls += "capability"
            return capability
        }

        override suspend fun cancellations(
            scope: AuthScopeSnapshot,
            installation: String,
        ): CancelCall<List<Cancellation>> {
            calls += "list"
            return if (listFails) CancelCall.Refused(CancelRefusal.Unavailable) else CancelCall.Ok(list)
        }

        override suspend fun cancel(
            scope: AuthScopeSnapshot,
            installation: String,
            requestId: String,
        ): CancelCall<CancellationState> {
            calls += "cancel"
            return post()
        }
    }

    /** The identity in effect; null is signed out. */
    private class FakeIdentity(
        delegate: TokenManager = TokenManagerImpl(),
    ) : TokenManager by delegate {
        var current: AuthScopeSnapshot? = scopeOf("main")

        override suspend fun snapshotCurrentScope(): AuthScopeSnapshot? = current

        override suspend fun getAccessToken(): String? = current?.let { "token" }
    }

    private companion object {
        fun scopeOf(profileId: String) =
            AuthScopeSnapshot(
                serverId = "srv-1",
                profileId = profileId,
                serverUrl = "https://silo.test",
                profileToken = null,
                accountId = "acc-1",
            )
    }
}
