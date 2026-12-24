// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.access

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.TokenManager

/** How often the profile is re-read while Live TV plays. */
const val PROFILE_RECHECK_INTERVAL_MS: Long = 5L * 60L * 1000L

/** How long [LiveTvProfileGate.check] waits for a first answer. */
const val PROFILE_CHECK_TIMEOUT_MS: Long = 10_000L

/** First wait before another try while there is no answer at all; it doubles from there. */
private const val PROFILE_FIRST_RETRY_MS: Long = 5_000L

/**
 * [LiveTvProfileGate] over Silo's own identity and profile list.
 *
 * Every write to the answer happens under [IdentityTransitionBarrier]'s lock, which every sign-in,
 * sign-out, server, account and profile switch and every cast handoff also takes:
 * - the barrier's inline gate clears the answer *before* the identity moves, and
 * - an answer is published only if the identity it was loaded for is still in effect.
 * So an answer can never outlive its identity, and a late one is dropped.
 *
 * Loads run one at a time and a newer request replaces the one in flight, so an older reply cannot
 * overwrite a newer one either. The active profile is read here rather than from
 * `ActiveProfileStore`, which is memory-only and not refreshed on TV.
 */
class SiloLiveTvProfileGate(
    private val tokenManager: TokenManager,
    private val identityTransitions: IdentityTransitionBarrier,
    private val store: LiveTvProfileAccessStore,
    private val scope: CoroutineScope,
    private val elapsedMs: () -> Long,
    /** Anything that may mean the profile was edited; each emission re-reads it. */
    refreshSignals: Flow<Any?> = emptyFlow(),
    private val listProfiles: suspend () -> ApiResult<List<Profile>>,
) : LiveTvProfileGate {
    private class Decision(
        val identity: LiveTvProfileIdentity,
        val access: LiveTvProfileAccess,
    )

    private class Capture(
        val generation: Long,
        val identity: LiveTvProfileIdentity?,
    )

    private val _access = MutableStateFlow(LiveTvProfileAccess.Unknown)
    override val access: StateFlow<LiveTvProfileAccess> = _access.asStateFlow()

    private val decision = MutableStateFlow<Decision?>(null)

    /** Number of the newest load asked for; the first one runs at construction. */
    private val requested = MutableStateFlow(0L)

    /** Number of the newest load that made its first attempt. Behind [requested] while one runs. */
    private val settled = MutableStateFlow(-1L)

    private val watchers = MutableStateFlow(0)

    @Volatile
    private var lastRequestMs: Long = elapsedMs()

    init {
        identityTransitions.installGate { transition ->
            // Asked for first, so check() never sees "no answer and none coming". The load itself
            // waits for the barrier, and so reads the identity this transition leaves behind.
            refresh()
            if (transition.affectsCurrentIdentity) publish(null)
        }
        scope.launch { requested.collectLatest { request -> load(request) } }
        scope.launch { refreshSignals.collect { refresh() } }
        scope.launch {
            watchers.map { it > 0 }.distinctUntilChanged().collectLatest { playing ->
                if (playing) recheckWhilePlaying()
            }
        }
    }

    /** Re-reads the profile. The current answer stands until the server gives another. */
    fun refresh() {
        lastRequestMs = elapsedMs()
        requested.update { it + 1 }
    }

    override suspend fun check(): LiveTvProfileAccess {
        val identity = currentIdentity() ?: return LiveTvProfileAccess.Unknown
        answerFor(identity)?.let { return it }
        if (!isLoading()) refresh()
        withTimeoutOrNull(PROFILE_CHECK_TIMEOUT_MS) {
            combine(decision, requested, settled) { _, _, _ -> answerFor(identity) != null || !isLoading() }
                .first { it }
        }
        // The identity may have moved during the wait, so ask for the one in effect now.
        return currentIdentity()?.let(::answerFor) ?: LiveTvProfileAccess.Unknown
    }

    override suspend fun awaitDenied() {
        watchers.update { it + 1 }
        try {
            access.first { it != LiveTvProfileAccess.Allowed }
        } finally {
            watchers.update { it - 1 }
        }
    }

    private fun answerFor(identity: LiveTvProfileIdentity): LiveTvProfileAccess? =
        decision.value?.takeIf { it.identity == identity }?.access

    private fun isLoading(): Boolean = settled.value < requested.value

    private suspend fun recheckWhilePlaying() {
        while (true) {
            val dueInMs = lastRequestMs + PROFILE_RECHECK_INTERVAL_MS - elapsedMs()
            if (dueInMs > 0) delay(dueInMs) else refresh()
        }
    }

    /** Runs load number [request], and keeps trying while the active profile has no answer at all. */
    private suspend fun load(request: Long) {
        var retryMs = PROFILE_FIRST_RETRY_MS
        while (true) {
            val finished =
                try {
                    loadOnce()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    decision.value != null
                }
            settled.value = request
            if (finished) return
            delay(retryMs)
            retryMs = (retryMs * 2).coerceAtMost(PROFILE_RECHECK_INTERVAL_MS)
        }
    }

    /** One attempt; false when it left the active profile without any answer. */
    private suspend fun loadOnce(): Boolean {
        val capture = capture()
        val identity = capture.identity ?: return true

        if (decision.value == null && identity.isSaved) {
            store.load(identity)?.let { publishFor(capture, Decision(identity, it)) }
        }

        val result = listProfiles()
        if (result !is ApiResult.Success) return decision.value != null
        val profile = result.data.firstOrNull { it.id == identity.profileId }
        val answer =
            when {
                // The server answered and no longer lists the profile, so nothing vouches for it.
                profile == null -> LiveTvProfileAccess.Unknown
                isProfileAllowedLiveTv(profile) -> LiveTvProfileAccess.Allowed
                else -> LiveTvProfileAccess.Blocked
            }
        // Published and saved together: a newer request must not leave a stale answer on disk.
        withContext(NonCancellable) {
            val next = Decision(identity, answer).takeIf { answer != LiveTvProfileAccess.Unknown }
            if (publishFor(capture, next) && identity.isSaved) {
                try {
                    store.save(identity, answer)
                } catch (_: IOException) {
                    // The answer still holds for this process; the next load saves it again.
                }
            }
        }
        return true
    }

    /** Reads the identity in effect, dropping an answer that belongs to another one. */
    private suspend fun capture(): Capture {
        while (true) {
            val generation = identityTransitions.generation.value
            // Null when a transition was under way: this load may be the one it asked for, so try again.
            identityTransitions
                .withCurrentGeneration(generation) {
                    val identity = currentIdentity()
                    if (decision.value?.identity != identity) publish(null)
                    Capture(generation, identity)
                }?.let { return it }
        }
    }

    /** Publishes [next] only while [capture] is still the identity in effect; false when it is not. */
    private suspend fun publishFor(
        capture: Capture,
        next: Decision?,
    ): Boolean =
        identityTransitions.withCurrentGeneration(capture.generation) {
            val current = currentIdentity() == capture.identity
            if (current) publish(next)
            current
        } ?: false

    /** Call only under the barrier's lock. [_access] goes first, so it is never behind [decision]. */
    private fun publish(next: Decision?) {
        _access.value = next?.access ?: LiveTvProfileAccess.Unknown
        decision.value = next
    }

    /**
     * The identity requests go out under now, or null when signed out or no profile is picked. An
     * expired session keeps its profile id but has no token, and counts as signed out.
     *
     * Runs under the barrier's lock, so it may use only [TokenManager] calls that do not take it.
     */
    private suspend fun currentIdentity(): LiveTvProfileIdentity? {
        val current = tokenManager.snapshotCurrentScope() ?: return null
        val profileId = current.profileId?.takeIf { it.isNotBlank() } ?: return null
        if (tokenManager.getAccessToken().isNullOrBlank()) return null
        return LiveTvProfileIdentity(
            serverId = current.serverId,
            accountId = current.accountId,
            profileId = profileId,
            handoffId = current.credentialGenerationId,
        )
    }
}
