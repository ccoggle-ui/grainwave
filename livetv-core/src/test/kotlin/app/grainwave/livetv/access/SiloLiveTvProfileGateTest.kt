// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.access

import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.network.TokenManagerImpl

/**
 * The restricted-profile gate over Silo's real [DefaultIdentityTransitionBarrier]: the rule, and the
 * promise that an answer is only ever used for the identity it was loaded for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SiloLiveTvProfileGateTest {
    private val barrier = DefaultIdentityTransitionBarrier()
    private val tokens = FakeIdentity()
    private val store = PreferencesLiveTvProfileAccessStore(InMemoryPreferencesDataStore())
    private var listProfiles: suspend () -> ApiResult<List<Profile>> = { ApiResult.Success(listOf(ADULT, KID)) }

    @Test
    fun `any single restriction refuses live tv, and so does an unknown profile`() {
        assertTrue(isProfileAllowedLiveTv(ADULT))
        assertTrue(isProfileAllowedLiveTv(ADULT.copy(maxContentRating = "")))
        assertTrue(isProfileAllowedLiveTv(ADULT.copy(maxContentRating = "  ")))

        assertFalse(isProfileAllowedLiveTv(null))
        assertFalse(isProfileAllowedLiveTv(ADULT.copy(isChild = true)))
        assertFalse(isProfileAllowedLiveTv(ADULT.copy(maxContentRating = "PG-13")))
        assertFalse(isProfileAllowedLiveTv(ADULT.copy(maxAdvisoryAge = 0)))
        assertFalse(isProfileAllowedLiveTv(ADULT.copy(requireAdvisoryAge = true)))
    }

    @Test
    fun `the answer is dropped before the identity changes and loaded again for the next one`() =
        runTest {
            val gate = gate()
            runCurrent()
            assertEquals(LiveTvProfileAccess.Allowed, gate.access.value)

            barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) {
                assertEquals(LiveTvProfileAccess.Unknown, gate.access.value)
                tokens.current = scopeOf(KID.id)
            }
            runCurrent()

            assertEquals(LiveTvProfileAccess.Blocked, gate.access.value)
            assertEquals(LiveTvProfileAccess.Blocked, gate.check())
        }

    @Test
    fun `a late answer for the previous profile is never used`() =
        runTest {
            val late = CompletableDeferred<ApiResult<List<Profile>>>()
            // Not cancellable, so the reply really does arrive after the switch.
            listProfiles = { withContext(NonCancellable) { late.await() } }
            val gate = gate()
            val seen = mutableListOf<LiveTvProfileAccess>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { gate.access.collect { seen += it } }
            runCurrent()

            switchTo(scopeOf(KID.id))
            listProfiles = { ApiResult.Success(listOf(ADULT, KID)) }
            late.complete(ApiResult.Success(listOf(ADULT, KID)))
            runCurrent()

            assertEquals(listOf(LiveTvProfileAccess.Unknown, LiveTvProfileAccess.Blocked), seen)
            assertNull("the late answer is not saved either", store.load(identityOf(ADULT.id)))
        }

    @Test
    fun `offline the last known answer is used for the same profile only`() =
        runTest {
            store.save(identityOf(ADULT.id), LiveTvProfileAccess.Allowed)
            listProfiles = { OFFLINE }
            val gate = gate()

            assertEquals(LiveTvProfileAccess.Allowed, gate.check())

            switchTo(scopeOf("other"))
            assertEquals("another profile", LiveTvProfileAccess.Unknown, gate.check())

            switchTo(scopeOf(ADULT.id, accountId = "acc-2"))
            assertEquals("another account", LiveTvProfileAccess.Unknown, gate.check())

            switchTo(scopeOf(ADULT.id, accountId = null, handoffId = "cast-1"))
            assertEquals("a profile lent by a phone", LiveTvProfileAccess.Unknown, gate.check())

            switchTo(scopeOf(ADULT.id))
            assertEquals("the hand-back", LiveTvProfileAccess.Allowed, gate.check())
        }

    @Test
    fun `a failed refresh keeps an allowed viewer, and signing out does not`() =
        runTest {
            val gate = gate()
            runCurrent()

            listProfiles = { OFFLINE }
            gate.refresh()
            runCurrent()
            assertEquals(LiveTvProfileAccess.Allowed, gate.access.value)

            switchTo(null)
            assertEquals(LiveTvProfileAccess.Unknown, gate.access.value)
            assertEquals(LiveTvProfileAccess.Unknown, gate.check())
        }

    @Test
    fun `a restriction added while live tv plays is picked up`() =
        runTest {
            val gate = gate()
            runCurrent()
            val playing = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { gate.awaitDenied() }
            listProfiles = { ApiResult.Success(listOf(ADULT.copy(isChild = true))) }
            runCurrent()
            assertTrue(playing.isActive)

            advanceTimeBy(PROFILE_RECHECK_INTERVAL_MS + 1)
            runCurrent()

            assertTrue(playing.isCompleted)
            assertEquals(LiveTvProfileAccess.Blocked, gate.access.value)
            assertEquals(LiveTvProfileAccess.Blocked, store.load(identityOf(ADULT.id)))
        }

    private fun TestScope.gate(): SiloLiveTvProfileGate =
        SiloLiveTvProfileGate(
            tokenManager = tokens,
            identityTransitions = barrier,
            store = store,
            scope = backgroundScope,
            elapsedMs = { testScheduler.currentTime },
            listProfiles = { listProfiles() },
        )

    private suspend fun switchTo(next: AuthScopeSnapshot?) {
        barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) { tokens.current = next }
    }

    private fun identityOf(profileId: String) =
        LiveTvProfileIdentity(serverId = "srv-1", accountId = "acc-1", profileId = profileId)

    private companion object {
        val ADULT = Profile(id = "adult", name = "Adult")
        val KID = Profile(id = "kid", name = "Kid", isChild = true)
        val OFFLINE = ApiResult.NetworkError(IOException("offline"))

        fun scopeOf(
            profileId: String,
            accountId: String? = "acc-1",
            handoffId: String? = null,
        ) = AuthScopeSnapshot(
            serverId = "srv-1",
            profileId = profileId,
            serverUrl = "https://silo.test",
            profileToken = null,
            credentialGenerationId = handoffId,
            accountId = accountId,
        )
    }

    /** The identity in effect; null is signed out. */
    private class FakeIdentity(
        delegate: TokenManager = TokenManagerImpl(),
    ) : TokenManager by delegate {
        var current: AuthScopeSnapshot? = scopeOf(ADULT.id)

        override suspend fun snapshotCurrentScope(): AuthScopeSnapshot? = current

        override suspend fun getAccessToken(): String? = current?.let { "token" }
    }
}
