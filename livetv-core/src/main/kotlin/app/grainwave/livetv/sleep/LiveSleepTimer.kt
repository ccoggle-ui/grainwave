// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sleep

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.player.LiveClock
import app.grainwave.livetv.player.LiveDelay
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.SystemLiveClock
import app.grainwave.livetv.player.SystemLiveDelay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Process-wide sleep timer for Live TV.
 *
 * One singleton lives across fullscreen, guide preview, multi-view and picture-in-picture so
 * moving between those surfaces never resets the timer. Deadlines are checked against [clock]'s
 * monotonic [LiveClock.elapsedMs] (which includes device sleep), so an app frozen past the
 * deadline fires immediately on wake rather than counting down again.
 *
 * All public methods are thread-safe; state transitions are generation-guarded under an internal
 * lock so a cancelled or replaced timer can never emit [LiveSleepTimerEvent.Fired] afterwards.
 */
class LiveSleepTimer(
    private val scope: CoroutineScope,
    private val clock: LiveClock = SystemLiveClock,
    private val delay: LiveDelay = SystemLiveDelay,
    private val warningLeadMs: Long = WARNING_LEAD_MS,
    profileAccess: Flow<LiveTvProfileAccess>? = null,
    sessionSignals: Flow<String?>? = null,
) {
    private val lock = Any()
    private var generation: Long = 0L
    private var active: ActiveTimer? = null
    private var waitJob: Job? = null

    private val _state = MutableStateFlow<LiveSleepTimerState>(LiveSleepTimerState.Off)

    /** Current timer state: [LiveSleepTimerState.Off] or [LiveSleepTimerState.Running]. */
    val state: StateFlow<LiveSleepTimerState> = _state.asStateFlow()

    private val _events =
        MutableSharedFlow<LiveSleepTimerEvent>(
            replay = 0,
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    /** One-shot events for the active player host; never replayed to hosts that start later. */
    val events: SharedFlow<LiveSleepTimerEvent> = _events.asSharedFlow()

    init {
        require(warningLeadMs > 0L) { "warningLeadMs must be positive, got $warningLeadMs" }
        if (profileAccess != null) {
            scope.launch {
                profileAccess.collect { access ->
                    if (access != LiveTvProfileAccess.Allowed) {
                        turnOff()
                    }
                }
            }
        }
        if (sessionSignals != null) {
            scope.launch {
                var lastSignal: String? = null
                var seenFirst = false
                sessionSignals.collect { signal ->
                    if (!seenFirst) {
                        seenFirst = true
                        lastSignal = signal
                        if (signal == null) turnOff()
                    } else if (signal == null || signal != lastSignal) {
                        lastSignal = signal
                        turnOff()
                    }
                }
            }
        }
    }

    /** Current monotonic clock reading in ms, matching [LiveSleepTimerState.Running.deadlineElapsedMs]. */
    fun nowElapsedMs(): Long = clock.elapsedMs()

    /** Remaining milliseconds right now, or `0L` when off. */
    fun remainingMs(): Long =
        when (val current = _state.value) {
            LiveSleepTimerState.Off -> 0L
            is LiveSleepTimerState.Running -> current.remainingMsAt(clock.elapsedMs())
        }

    /**
     * Finds the programme airing at the viewer's watched position for [timeshift], or null when no
     * guide data covers it (so "End of programme" should not be offered).
     */
    fun watchedProgrammeFor(
        programmes: List<GuideProgrammeDto>,
        timeshift: LiveTimeshift = LiveTimeshift.Live,
    ): WatchedProgramme? {
        val fallbackBehindMs =
            synchronized(lock) {
                (active as? ActiveTimer.EndOfProgramme)?.lastBehindMs ?: 0L
            }
        val (_, behindMs) = extractPlayback(timeshift, fallbackBehindMs)
        val watchedUtcMs = clock.wallMs() - behindMs
        return findWatchedProgramme(programmes, watchedUtcMs)
    }

    /** Starts (or replaces) a fixed-duration timer for [minutes] minutes. */
    fun chooseMinutes(minutes: Int) {
        val choice = LiveSleepTimerChoice.Minutes(minutes)
        val durationMs = minutes.toLong() * MINUTE_MS
        val outcome =
            synchronized(lock) {
                val expectedGen = ++generation
                cancelWaitLocked()
                active =
                    ActiveTimer.Minutes(
                        choice = choice,
                        deadlineElapsedMs = clock.elapsedMs() + durationMs,
                    )
                evaluateLocked(expectedGen)
            }
        dispatchOutcome(outcome)
    }

    /**
     * Starts (or replaces) an "End of programme" timer for [channelId] ending at the guide's own
     * [programmeEndUtcMs]. Returns false without changing state if the programme has already ended
     * at the viewer's watched position.
     */
    fun chooseEndOfProgramme(
        channelId: Int,
        programmeEndUtcMs: Long,
        programmeId: String? = null,
        programmeStartUtcMs: Long? = null,
        tileSlot: Int? = null,
        paused: Boolean = false,
        behindMs: Long = 0L,
    ): Boolean {
        val safeBehindMs = behindMs.coerceAtLeast(0L)
        val nowWall = clock.wallMs()
        val nowElapsed = clock.elapsedMs()
        val watchedUtcMs = nowWall - safeBehindMs
        val remainingMs = programmeEndUtcMs - watchedUtcMs
        if (remainingMs <= 0L) return false

        val outcome =
            synchronized(lock) {
                val expectedGen = ++generation
                cancelWaitLocked()
                active =
                    ActiveTimer.EndOfProgramme(
                        channelId = channelId,
                        tileSlot = tileSlot,
                        programmeId = programmeId?.takeIf { it.isNotBlank() },
                        programmeStartUtcMs = programmeStartUtcMs,
                        programmeEndUtcMs = programmeEndUtcMs,
                        lastBehindMs = safeBehindMs,
                        deadlineElapsedMs = if (paused) null else nowElapsed + remainingMs,
                        pausedWatchedUtcMs = if (paused) watchedUtcMs else null,
                        pausedRemainingMs = if (paused) remainingMs else null,
                    )
                evaluateLocked(expectedGen)
            }
        dispatchOutcome(outcome)
        return true
    }

    /** Starts an "End of programme" timer from a resolved [WatchedProgramme] and [timeshift]. */
    fun chooseEndOfProgramme(
        channelId: Int,
        programme: WatchedProgramme,
        timeshift: LiveTimeshift = LiveTimeshift.Live,
        tileSlot: Int? = null,
    ): Boolean {
        val fallbackBehindMs =
            synchronized(lock) {
                (active as? ActiveTimer.EndOfProgramme)?.lastBehindMs ?: 0L
            }
        val (paused, behindMs) = extractPlayback(timeshift, fallbackBehindMs)
        return chooseEndOfProgramme(
            channelId = channelId,
            programmeEndUtcMs = programme.endUtcMs,
            programmeId = programme.id,
            programmeStartUtcMs = programme.startUtcMs,
            tileSlot = tileSlot,
            paused = paused,
            behindMs = behindMs,
        )
    }

    /**
     * Starts an "End of programme" timer from [programme]'s guide timestamps. Returns false when
     * the timestamps do not parse, are invalid, or have already ended at the viewer's position.
     */
    fun chooseEndOfProgramme(
        channelId: Int,
        programme: GuideProgrammeDto,
        timeshift: LiveTimeshift = LiveTimeshift.Live,
        tileSlot: Int? = null,
    ): Boolean {
        val startMs = parseGuideInstantMs(programme.start) ?: return false
        val endMs = parseGuideInstantMs(programme.end) ?: return false
        if (endMs <= startMs) return false
        return chooseEndOfProgramme(
            channelId = channelId,
            programme =
                WatchedProgramme(
                    id = programme.id,
                    title = programme.title.trim(),
                    startUtcMs = startMs,
                    endUtcMs = endMs,
                ),
            timeshift = timeshift,
            tileSlot = tileSlot,
        )
    }

    /** Turns the sleep timer off. Safe to call when already off. */
    fun turnOff() {
        synchronized(lock) {
            clearLocked()
        }
    }

    /** Dismisses the warning and turns the sleep timer off. */
    fun keepWatching() {
        turnOff()
    }

    /** Clears the timer when the viewer ends Live TV playback themselves. */
    fun onPlaybackEnded() {
        turnOff()
    }

    /**
     * Reports a single-channel (fullscreen / guide preview) channel change to [channelId].
     * Keeps a minutes timer; clears "End of programme" if it belongs to a different channel.
     */
    fun onChannelChanged(channelId: Int) {
        synchronized(lock) {
            val current = active as? ActiveTimer.EndOfProgramme ?: return
            if (current.tileSlot == null && current.channelId != channelId) {
                clearLocked()
            }
        }
    }

    /**
     * Reports that multi-view tile [tileSlot] was removed.
     * Keeps a minutes timer; clears "End of programme" if it belonged to [tileSlot].
     */
    fun onTileRemoved(tileSlot: Int) {
        synchronized(lock) {
            val current = active as? ActiveTimer.EndOfProgramme ?: return
            if (current.tileSlot == tileSlot) {
                clearLocked()
            }
        }
    }

    /**
     * Reports that multi-view tile [tileSlot] was replaced (or re-tuned to [newChannelId]).
     * Keeps a minutes timer; clears "End of programme" if it belonged to [tileSlot] and
     * [newChannelId] is null or differs from the tracked channel.
     */
    fun onTileReplaced(
        tileSlot: Int,
        newChannelId: Int? = null,
    ) {
        synchronized(lock) {
            val current = active as? ActiveTimer.EndOfProgramme ?: return
            if (current.tileSlot == tileSlot && (newChannelId == null || newChannelId != current.channelId)) {
                clearLocked()
            }
        }
    }

    /**
     * Reports entering multi-view from fullscreen with [tileChannelsBySlot] mapping slot -> channel id.
     * Keeps a minutes timer; attaches a fullscreen "End of programme" timer to its matching slot, or
     * clears it if its channel is not present in the new multi-view.
     */
    fun onEnteredMultiView(tileChannelsBySlot: Map<Int, Int>) {
        val outcome =
            synchronized(lock) {
                val current = active as? ActiveTimer.EndOfProgramme ?: return
                if (current.tileSlot != null) return
                val matchingSlot = tileChannelsBySlot.entries.firstOrNull { it.value == current.channelId }?.key
                if (matchingSlot == null) {
                    clearLocked()
                    return
                }
                val expectedGen = ++generation
                cancelWaitLocked()
                active = current.copy(tileSlot = matchingSlot)
                evaluateLocked(expectedGen)
            }
        dispatchOutcome(outcome)
    }

    /**
     * Reports leaving multi-view, either promoting [survivingSlot] to fullscreen or closing all tiles
     * when [survivingSlot] is null. Keeps a minutes timer; keeps "End of programme" only when its
     * tile is [survivingSlot] (detaching its slot so it continues fullscreen).
     */
    fun onLeftMultiView(survivingSlot: Int?) {
        val outcome =
            synchronized(lock) {
                val current = active as? ActiveTimer.EndOfProgramme ?: return
                val trackedSlot = current.tileSlot ?: return
                if (survivingSlot != null && trackedSlot == survivingSlot) {
                    val expectedGen = ++generation
                    cancelWaitLocked()
                    active = current.copy(tileSlot = null)
                    evaluateLocked(expectedGen)
                } else {
                    clearLocked()
                    return
                }
            }
        dispatchOutcome(outcome)
    }

    /**
     * Updates the viewer's pause and behind-live state.
     *
     * A minutes timer ignores pause and keeps running. An "End of programme" timer waits while
     * [paused] is true and adjusts its deadline to follow [behindMs] when playing. Jumping past the
     * programme's end (for example with "Go to live") gives the usual one-minute warning first.
     */
    fun updatePlayback(
        paused: Boolean,
        behindMs: Long = 0L,
    ) {
        val safeBehindMs = behindMs.coerceAtLeast(0L)
        val outcome =
            synchronized(lock) {
                val previous = active as? ActiveTimer.EndOfProgramme ?: return
                val nowWall = clock.wallMs()
                val nowElapsed = clock.elapsedMs()
                val watchedUtcMs = nowWall - safeBehindMs
                val current = withWarningAfterJump(previous, watchedUtcMs, nowElapsed)

                if (paused) {
                    val pausedRemaining = (current.programmeEndUtcMs - watchedUtcMs).coerceAtLeast(0L)
                    if (current.paused &&
                        current.pausedWatchedUtcMs == watchedUtcMs &&
                        current.pausedRemainingMs == pausedRemaining &&
                        current.lastBehindMs == safeBehindMs
                    ) {
                        return
                    }
                    val expectedGen = ++generation
                    cancelWaitLocked()
                    active =
                        current.copy(
                            lastBehindMs = safeBehindMs,
                            deadlineElapsedMs = null,
                            pausedWatchedUtcMs = watchedUtcMs,
                            pausedRemainingMs = pausedRemaining,
                        )
                    evaluateLocked(expectedGen)
                } else {
                    if (!current.paused && current.lastBehindMs == safeBehindMs) {
                        // Still playing with the same behind-live offset; only act if a boundary passed.
                        val deadline = current.deadlineElapsedMs
                        if (deadline != null && nowElapsed >= deadline) {
                            val expectedGen = ++generation
                            cancelWaitLocked()
                            evaluateLocked(expectedGen)
                        } else {
                            return
                        }
                    } else {
                        val remainingMs = current.programmeEndUtcMs - watchedUtcMs
                        val expectedGen = ++generation
                        cancelWaitLocked()
                        active =
                            current.copy(
                                lastBehindMs = safeBehindMs,
                                deadlineElapsedMs = nowElapsed + remainingMs,
                                pausedWatchedUtcMs = null,
                                pausedRemainingMs = null,
                            )
                        evaluateLocked(expectedGen)
                    }
                }
            }
        dispatchOutcome(outcome)
    }

    /** Updates pause and behind-live state directly from [LivePlayerController.timeshift]. */
    fun updateTimeshift(timeshift: LiveTimeshift) {
        val holdUnchanged =
            synchronized(lock) {
                val current = active as? ActiveTimer.EndOfProgramme ?: return
                val isHoldState =
                    timeshift is LiveTimeshift.Lost ||
                        (timeshift is LiveTimeshift.Switching && !timeshift.resumeRequested)
                if (isHoldState && current.paused) {
                    true
                } else {
                    false
                }
            }
        if (holdUnchanged) return

        val fallbackBehindMs =
            synchronized(lock) {
                (active as? ActiveTimer.EndOfProgramme)?.lastBehindMs ?: 0L
            }
        val (paused, behindMs) = extractPlayback(timeshift, fallbackBehindMs)
        updatePlayback(paused = paused, behindMs = behindMs)
    }

    /**
     * Updates the tracked programme's guide end time to [programmeEndUtcMs] if an "End of
     * programme" timer is active for [channelId].
     */
    fun updateProgrammeEnd(
        channelId: Int,
        programmeEndUtcMs: Long,
    ) {
        val outcome =
            synchronized(lock) {
                val current = active as? ActiveTimer.EndOfProgramme ?: return
                if (current.channelId != channelId) return
                val deltaMs = programmeEndUtcMs - current.programmeEndUtcMs
                if (deltaMs == 0L) return

                val expectedGen = ++generation
                cancelWaitLocked()
                active =
                    if (current.paused) {
                        val watched = current.pausedWatchedUtcMs
                        val updatedRemaining =
                            if (watched != null) {
                                (programmeEndUtcMs - watched).coerceAtLeast(0L)
                            } else {
                                ((current.pausedRemainingMs ?: 0L) + deltaMs).coerceAtLeast(0L)
                            }
                        current.copy(
                            programmeEndUtcMs = programmeEndUtcMs,
                            pausedRemainingMs = updatedRemaining,
                        )
                    } else {
                        current.copy(
                            programmeEndUtcMs = programmeEndUtcMs,
                            deadlineElapsedMs = (current.deadlineElapsedMs ?: clock.elapsedMs()) + deltaMs,
                        )
                    }
                evaluateLocked(expectedGen)
            }
        dispatchOutcome(outcome)
    }

    /**
     * Checks refreshed guide [programmes] for [channelId] and follows the tracked programme's end
     * time if the guide moved it. Programmes that no longer appear in the refreshed window (e.g.
     * while watching behind live) leave the current end time intact.
     */
    fun onGuideProgrammesUpdated(
        channelId: Int,
        programmes: List<GuideProgrammeDto>,
    ) {
        val matchEndMs =
            synchronized(lock) {
                val current = active as? ActiveTimer.EndOfProgramme ?: return
                if (current.channelId != channelId) return
                findUpdatedProgrammeEndMs(current, programmes)
            } ?: return
        updateProgrammeEnd(channelId = channelId, programmeEndUtcMs = matchEndMs)
    }

    /**
     * Re-evaluates the active deadline against [clock]'s monotonic clock right now.
     *
     * Call on host resume/start (in addition to the process foreground hook) so an app that was
     * frozen or asleep past the deadline fires immediately even if coroutine delays lagged behind
     * device sleep.
     */
    fun recheck() {
        val outcome =
            synchronized(lock) {
                if (active == null) return
                val expectedGen = ++generation
                cancelWaitLocked()
                evaluateLocked(expectedGen)
            }
        dispatchOutcome(outcome)
    }

    private fun onWakeup(expectedGen: Long) {
        val outcome =
            synchronized(lock) {
                if (expectedGen != generation || active == null) return
                waitJob = null
                evaluateLocked(expectedGen)
            }
        dispatchOutcome(outcome)
    }

    private fun clearLocked() {
        generation++
        active = null
        cancelWaitLocked()
        _state.value = LiveSleepTimerState.Off
    }

    private fun cancelWaitLocked() {
        waitJob?.cancel()
        waitJob = null
    }

    /**
     * Evaluates [active] against [clock], updates [_state], and returns either a fired event or a
     * lazy wakeup job to start outside [lock]. Must be called while holding [lock].
     */
    private fun evaluateLocked(expectedGen: Long): StepOutcome {
        val current = active ?: return StepOutcome.None
        val deadline = current.deadlineElapsedMs
        if (deadline == null) {
            cancelWaitLocked()
            _state.value = current.toRunningState(warning = false)
            return StepOutcome.None
        }

        val nowElapsed = clock.elapsedMs()
        val remaining = deadline - nowElapsed
        if (remaining <= 0L) {
            val choice = current.choice
            clearLocked()
            return StepOutcome.Fire(LiveSleepTimerEvent.Fired(choice))
        }

        val inWarning = remaining <= warningLeadMs
        _state.value = current.toRunningState(warning = inWarning)

        val waitMs = if (inWarning) remaining else (remaining - warningLeadMs)
        cancelWaitLocked()
        val nextJob =
            scope.launch(start = CoroutineStart.LAZY) {
                delay.await(waitMs)
                onWakeup(expectedGen)
            }
        waitJob = nextJob
        return StepOutcome.StartWait(nextJob)
    }

    private fun dispatchOutcome(outcome: StepOutcome) {
        when (outcome) {
            StepOutcome.None -> Unit
            is StepOutcome.StartWait -> outcome.job.start()
            is StepOutcome.Fire -> _events.tryEmit(outcome.event)
        }
    }

    /**
     * When the viewer jumped from inside the programme to past its end, moves the end one warning
     * ahead of [watchedUtcMs]. The guide programme is forgotten so a refresh cannot move it back.
     */
    private fun withWarningAfterJump(
        current: ActiveTimer.EndOfProgramme,
        watchedUtcMs: Long,
        nowElapsedMs: Long,
    ): ActiveTimer.EndOfProgramme {
        val remainingBefore = current.deadlineElapsedMs?.let { it - nowElapsedMs } ?: current.pausedRemainingMs ?: 0L
        val jumpedPastEnd = watchedUtcMs >= current.programmeEndUtcMs && remainingBefore > JUMP_MIN_MS
        if (!jumpedPastEnd) return current
        return current.copy(
            programmeId = null,
            programmeStartUtcMs = null,
            programmeEndUtcMs = watchedUtcMs + warningLeadMs,
        )
    }

    private fun findUpdatedProgrammeEndMs(
        tracked: ActiveTimer.EndOfProgramme,
        programmes: List<GuideProgrammeDto>,
    ): Long? {
        val trackedId = tracked.programmeId
        if (trackedId != null) {
            for (programme in programmes) {
                if (programme.id == trackedId) {
                    val startMs = parseGuideInstantMs(programme.start) ?: continue
                    val endMs = parseGuideInstantMs(programme.end) ?: continue
                    if (endMs > startMs) return endMs
                }
            }
        }
        val trackedStart = tracked.programmeStartUtcMs
        if (trackedStart != null) {
            for (programme in programmes) {
                val startMs = parseGuideInstantMs(programme.start) ?: continue
                val endMs = parseGuideInstantMs(programme.end) ?: continue
                if (endMs > startMs && startMs == trackedStart) return endMs
            }
        }
        return null
    }

    private fun extractPlayback(
        timeshift: LiveTimeshift,
        fallbackBehindMs: Long,
    ): Pair<Boolean, Long> =
        when (timeshift) {
            LiveTimeshift.Unavailable,
            LiveTimeshift.Live,
            -> false to 0L

            is LiveTimeshift.BehindLive -> false to timeshift.behindMs.coerceAtLeast(0L)
            is LiveTimeshift.Paused -> true to timeshift.behindMs.coerceAtLeast(0L)
            is LiveTimeshift.Switching -> (!timeshift.resumeRequested) to fallbackBehindMs.coerceAtLeast(0L)
            is LiveTimeshift.Lost -> true to fallbackBehindMs.coerceAtLeast(0L)
        }

    private sealed interface StepOutcome {
        data object None : StepOutcome

        data class StartWait(val job: Job) : StepOutcome

        data class Fire(val event: LiveSleepTimerEvent.Fired) : StepOutcome
    }

    private sealed class ActiveTimer {
        abstract val choice: LiveSleepTimerChoice
        abstract val deadlineElapsedMs: Long?

        abstract fun toRunningState(warning: Boolean): LiveSleepTimerState.Running

        data class Minutes(
            override val choice: LiveSleepTimerChoice.Minutes,
            override val deadlineElapsedMs: Long,
        ) : ActiveTimer() {
            override fun toRunningState(warning: Boolean): LiveSleepTimerState.Running =
                LiveSleepTimerState.Running(
                    choice = choice,
                    deadlineElapsedMs = deadlineElapsedMs,
                    pausedRemainingMs = null,
                    warning = warning,
                )
        }

        data class EndOfProgramme(
            val channelId: Int,
            val tileSlot: Int?,
            val programmeId: String?,
            val programmeStartUtcMs: Long?,
            val programmeEndUtcMs: Long,
            val lastBehindMs: Long,
            override val deadlineElapsedMs: Long?,
            val pausedWatchedUtcMs: Long?,
            val pausedRemainingMs: Long?,
        ) : ActiveTimer() {
            override val choice: LiveSleepTimerChoice
                get() = LiveSleepTimerChoice.EndOfProgramme

            val paused: Boolean
                get() = deadlineElapsedMs == null

            override fun toRunningState(warning: Boolean): LiveSleepTimerState.Running =
                LiveSleepTimerState.Running(
                    choice = LiveSleepTimerChoice.EndOfProgramme,
                    deadlineElapsedMs = deadlineElapsedMs,
                    pausedRemainingMs = pausedRemainingMs,
                    warning = warning,
                    channelId = channelId,
                    tileSlot = tileSlot,
                    programmeEndUtcMs = programmeEndUtcMs,
                )
        }
    }

    companion object {
        /** One minute before the deadline the timer enters warning state. */
        const val WARNING_LEAD_MS: Long = 60_000L

        /** Smaller steps past the end are ordinary drift in the behind-live time, not a jump. */
        private const val JUMP_MIN_MS: Long = 5_000L

        private const val MINUTE_MS: Long = 60_000L
    }
}
