// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.requests

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.siloserver.silo.model.profile.Profile
import org.siloserver.silo.model.request.MediaRequest
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.TokenManager

/** How often the list is re-read while something is being cancelled and a screen shows it. */
internal const val CANCEL_POLL_INTERVAL_MS: Long = 5_000L

/**
 * Cancelling requests that were already sent, through the server's `ccoggle.myrequests` plugin.
 * One per process. A screen collects [state] and [events], and runs [observe] while it is visible.
 *
 * Everything belongs to one identity (a [Session]). The barrier's gate drops the session *before*
 * the identity moves, a new one is made only under the barrier's lock, and every write checks that
 * its session is still the current one, so a late answer is dropped.
 */
class SentRequestCancels internal constructor(
    private val api: SentCancelApi,
    private val tokenManager: TokenManager,
    private val identityTransitions: IdentityTransitionBarrier,
    private val scope: CoroutineScope,
    private val listProfiles: suspend () -> ApiResult<List<Profile>>,
) {
    private data class Identity(
        val serverId: String,
        val accountId: String?,
        val profileId: String,
        val handoffId: String?,
    )

    private class Session(val identity: Identity) {
        /** One availability check at a time. */
        val probe = Mutex()

        /** Held over each list read and each cancel, so an older list never lands on a newer one. */
        val calls = Mutex()

        @Volatile var installation: String? = null

        /** The plugin's true or false; null until it has given one. */
        var canCancel: Boolean? = null
        var isPrimary: Boolean? = null
    }

    private class Holder(val session: Session?)

    /** Guards [current] together with writes to [_state] and [_events]. */
    private val lock = Any()
    private var current: Session? = null

    private val _state = MutableStateFlow(SentCancelState())
    val state: StateFlow<SentCancelState> = _state.asStateFlow()

    private val _events =
        MutableSharedFlow<SentCancelEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<SentCancelEvent> = _events.asSharedFlow()

    private val screens = MutableStateFlow(0)

    init {
        identityTransitions.installGate { transition ->
            if (transition.affectsCurrentIdentity) synchronized(lock) { replace(null) }
        }
        scope.launch {
            combine(screens, _state) { count, state ->
                count > 0 && state.records.any { it.state == CancellationState.Cancelling }
            }.distinctUntilChanged().collectLatest { polling ->
                while (polling) {
                    delay(CANCEL_POLL_INTERVAL_MS)
                    synchronized(lock) { current }?.let { read(it) }
                }
            }
        }
    }

    /**
     * Run while a screen that shows requests is visible; cancel it when the screen goes. It finds
     * out whether the server can cancel, reads the list, and keeps polling while something is
     * being cancelled. Never returns.
     */
    suspend fun observe() {
        screens.update { it + 1 }
        try {
            identityTransitions.generation.collectLatest { open() }
        } finally {
            screens.update { it - 1 }
        }
    }

    /**
     * Cancels [record] if [SentCancelState.canStop] allows it, after the user confirmed. A second
     * press does nothing. It carries on when the screen is left.
     */
    fun start(record: MediaRequest) {
        val session =
            synchronized(lock) {
                val session = current ?: return
                if (!_state.value.canStop(record)) return
                val title = CancelTitle(record.mediaType, record.tmdbId)
                _state.update { it.copy(starting = it.starting + (record.id to title)) }
                session
            }
        scope.launch { session.calls.withLock { send(session, record) } }
    }

    private suspend fun open() {
        try {
            val session = currentSession() ?: return
            if (prepare(session)) read(session)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No answer: the screen stays as it is, and the next one asks again.
        }
    }

    /** True when the plugin can cancel for this session. */
    private suspend fun prepare(session: Session): Boolean =
        session.probe.withLock {
            if (session.canCancel == null) {
                val pinned = pin(session) ?: return@withLock false
                val found = api.findPlugin(pinned) as? CancelCall.Ok ?: return@withLock false
                val installation = found.value
                if (installation == null) {
                    session.canCancel = false
                } else {
                    val answer = api.canCancel(pinned, installation) as? CancelCall.Ok ?: return@withLock false
                    session.installation = installation
                    session.canCancel = answer.value
                }
            }
            if (session.canCancel != true) return@withLock false
            if (session.isPrimary == null) {
                val profiles = listProfiles()
                if (profiles is ApiResult.Success) {
                    session.isPrimary =
                        profiles.data.firstOrNull { it.id == session.identity.profileId }?.isPrimary == true
                }
            }
            commit(session) { it.copy(available = true, isPrimary = session.isPrimary == true) }
            true
        }

    private suspend fun read(session: Session) {
        session.calls.withLock { readLocked(session) }
    }

    /** A failed read keeps what is shown. Call with [Session.calls] held. */
    private suspend fun readLocked(session: Session) {
        val installation = session.installation ?: return
        val pinned = pin(session) ?: return
        val result = api.cancellations(pinned, installation) as? CancelCall.Ok ?: return
        val next = result.value
        synchronized(lock) {
            if (current !== session) return
            val ended =
                _state.value.records
                    .filter { it.state == CancellationState.Cancelling }
                    .map { before -> next.firstOrNull { it.requestId == before.requestId } }
                    .filter { it?.state != CancellationState.Cancelling }
            _state.update { it.copy(records = next) }
            ended.forEach { after ->
                when (after?.state) {
                    CancellationState.Cancelled -> _events.tryEmit(SentCancelEvent.Cancelled)
                    CancellationState.Arrived -> _events.tryEmit(SentCancelEvent.Arrived)
                    CancellationState.GaveUp -> _events.tryEmit(SentCancelEvent.GaveUp)
                    CancellationState.Cancelling, null -> Unit
                }
            }
            if (ended.isNotEmpty()) _events.tryEmit(SentCancelEvent.RequestsChanged)
        }
    }

    /** Sends one cancel, once. Call with [Session.calls] held. */
    private suspend fun send(session: Session, record: MediaRequest) {
        try {
            val installation = session.installation ?: return
            val pinned = pin(session) ?: return
            when (val result = api.cancel(pinned, installation, record.id)) {
                is CancelCall.Ok -> {
                    if (result.value == CancellationState.Cancelling) {
                        val shown =
                            Cancellation(
                                requestId = record.id,
                                mediaType = record.mediaType,
                                tmdbId = record.tmdbId,
                                title = record.title,
                                state = CancellationState.Cancelling,
                            )
                        commit(session, SentCancelEvent.Started) { state ->
                            state.copy(
                                records = listOf(shown) + state.records.filter { it.requestId != record.id },
                                starting = state.starting - record.id,
                            )
                        }
                    } else {
                        commit(session, SentCancelEvent.Cancelled, SentCancelEvent.RequestsChanged) { state ->
                            state.copy(
                                records = state.records.filter { it.requestId != record.id },
                                starting = state.starting - record.id,
                            )
                        }
                    }
                    readLocked(session)
                }
                is CancelCall.Refused -> {
                    // The answer may only be unclear, so the list says what really happened. Read
                    // it first: a cancel the server did take never stops showing as cancelling.
                    readLocked(session)
                    commit(
                        session,
                        SentCancelEvent.Refused(result.reason, result.retryAfterSeconds),
                        SentCancelEvent.RequestsChanged,
                    ) { it.copy(starting = it.starting - record.id) }
                }
            }
        } finally {
            commit(session) { it.copy(starting = it.starting - record.id) }
        }
    }

    private fun commit(
        session: Session,
        vararg events: SentCancelEvent,
        change: (SentCancelState) -> SentCancelState,
    ) {
        synchronized(lock) {
            if (current !== session) return
            _state.update(change)
            events.forEach { _events.tryEmit(it) }
        }
    }

    /** Call only with [lock] held. */
    private fun replace(next: Session?) {
        current = next
        _state.value = SentCancelState(profileId = next?.identity?.profileId)
    }

    /** The session of the identity in effect, making one when it changed; null when signed out. */
    private suspend fun currentSession(): Session? {
        while (true) {
            val generation = identityTransitions.generation.value
            identityTransitions
                .withCurrentGeneration(generation) {
                    val identity = currentIdentity()
                    synchronized(lock) {
                        if (current?.identity != identity) replace(identity?.let(::Session))
                        Holder(current)
                    }
                }?.let { return it.session }
        }
    }

    /** The scope to send [session]'s next call under, or null once its identity is gone. */
    private suspend fun pin(session: Session): AuthScopeSnapshot? {
        while (true) {
            val generation = identityTransitions.generation.value
            identityTransitions
                .withCurrentGeneration(generation) {
                    val snapshot = tokenManager.snapshotCurrentScope()
                    val live = synchronized(lock) { current === session }
                    Pinned(snapshot?.takeIf { live && currentIdentity() == session.identity })
                }?.let { return it.scope }
        }
    }

    private class Pinned(val scope: AuthScopeSnapshot?)

    /**
     * The identity requests go out under now, or null when signed out or no profile is picked.
     * Runs under the barrier's lock, so it may use only [TokenManager] calls that do not take it.
     */
    private suspend fun currentIdentity(): Identity? {
        val snapshot = tokenManager.snapshotCurrentScope() ?: return null
        val profileId = snapshot.profileId?.takeIf { it.isNotBlank() } ?: return null
        if (tokenManager.getAccessToken().isNullOrBlank()) return null
        return Identity(snapshot.serverId, snapshot.accountId, profileId, snapshot.credentialGenerationId)
    }
}
