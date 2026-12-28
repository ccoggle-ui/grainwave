// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.player

import android.util.Log
import androidx.media3.common.C
import app.grainwave.livetv.api.LiveTvApi
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * An HLS session the controller has left but not ended yet. [handover] is the cancelled hand-over
 * that may still have a playlist GET open, which must be over before the session's DELETE is sent.
 */
internal class LeftHlsSession(
    val url: String,
    val handover: Job?,
)

/**
 * Owns the live-pause (timeshift) state machine for one [LivePlayerController].
 *
 * Keeps [LivePlayerController.state] untouched (`LiveState.Playing`) while paused or behind live,
 * manages the `.ts` -> HLS handover on the same ExoPlayer, tracks `behindMs` in period coordinates
 * (immune to sliding HLS window trims), carries audio/subtitle selection across source swaps, and
 * isolates timeshift faults from the live retry path.
 *
 * All public methods are main-thread calls, matching [LivePlayerController].
 */
internal class LiveTimeshiftController(
    private val engine: LivePlayerEngine,
    private val scope: CoroutineScope,
    private val cleanupScope: CoroutineScope,
    private val gateway: LiveTimeshiftGateway?,
    private val policy: LiveRetryPolicy,
    private val clock: LiveClock,
    private val delay: LiveDelay,
    private val currentGeneration: () -> Long,
    private val isReleased: () -> Boolean,
    private val isRecordingMode: () -> Boolean,
    private val currentAudioTracks: () -> List<LiveAudioTrack>,
    private val currentTextTracks: () -> List<LiveTextTrack>,
    private val onRetuneCurrentChannel: (LeftHlsSession?) -> Unit,
) {
    private val _timeshift = MutableStateFlow<LiveTimeshift>(LiveTimeshift.Unavailable)
    val timeshift: StateFlow<LiveTimeshift> = _timeshift.asStateFlow()

    private val _events = MutableSharedFlow<LiveTimeshiftEvent>(extraBufferCapacity = EVENT_BUFFER_CAPACITY)
    val events: SharedFlow<LiveTimeshiftEvent> = _events.asSharedFlow()

    /** True from `Switching` through `Lost`, when timeshift owns playback events and faults. */
    val isActive: Boolean
        get() =
            when (_timeshift.value) {
                LiveTimeshift.Unavailable,
                LiveTimeshift.Live,
                -> false
                is LiveTimeshift.Switching,
                is LiveTimeshift.Paused,
                is LiveTimeshift.BehindLive,
                is LiveTimeshift.Lost,
                -> true
            }

    private var liveChannel: LiveChannel? = null
    private var liveTsUrl: String? = null
    private var liveVariant: String = StreamVariants.SOURCE

    private var activeHlsUrl: String? = null
    private var sessionLimitMs: Long = 0L
    private var swappedToHls: Boolean = false
    private var awaitingSwapReady: Boolean = false

    /** The `.ts` stream failed or ended while timeshift owned it, so playing on needs a re-tune. */
    private var tsDied: Boolean = false

    /** Paused by something other than a press (headphones unplugged, screen gone), so only a press may resume it. */
    private var pausedExternally: Boolean = false

    private var pausePts90k: Long? = null
    private var pendingRefinement: Boolean = false
    private var pauseEpochClockMs: Long = 0L
    private var anchorPeriodPosMs: Long = 0L
    private var lastKnownWindowPosMs: Long = 0L
    private var lastKnownPeriodPosMs: Long = 0L
    private var lastKnownRawPts90k: Long? = null
    private var pausedPeriodPosMs: Long = 0L

    private var inErrorRecovery: Boolean = false
    private var pausedFellBehindWindow: Boolean = false
    private var redrawSeekInFlight: Boolean = false
    private var suppressNextBehindWindowSkip: Boolean = false

    /** A missing segment was already answered with a fresh playlist, and nothing has played since. */
    private var missingSegmentRetried: Boolean = false
    private var pendingReanchorMediaOffsetMs: Long? = null
    private var pendingBehindWindowRecovery: BehindWindowRecovery? = null
    private var timeshiftRetryAttempts: Int = 0
    private var timeshiftRetryWindowStartMs: Long? = null
    private var timeshiftStallRecoveries: Int = 0

    private data class BehindWindowRecovery(
        val fromPeriodPosMs: Long,
        val fromMediaOffsetMs: Long,
        val fromRawPts90k: Long?,
        val emitEvent: Boolean,
    )

    private var pendingAudioCarryOver: LiveAudioTrack? = null
    private var pendingTextCarryOver: LiveTextTrack? = null

    /** True once the source the pending tracks are meant for is on the player. */
    private var carryOverSourceAttached: Boolean = false

    /** Whether the server should count the session as paused, and the last answer it confirmed. */
    private var serverPauseWanted: Boolean = false
    private var serverPauseConfirmed: Boolean? = null
    private var serverPauseJob: Job? = null
    private var serverPauseBackingOff: Boolean = false

    /** The latest DELETE, which finishes only after every earlier one has. */
    private var endingJob: Job? = null

    private var switchJob: Job? = null
    private var retryJob: Job? = null
    private var tickerJob: Job? = null

    /** Called by [LivePlayerController] when live `.ts` playback enters [LiveState.Playing]. */
    fun onLivePlaying(
        channel: LiveChannel,
        tsUrl: String?,
        variant: String,
    ) {
        if (isActive) return
        liveChannel = channel
        liveTsUrl = tsUrl
        liveVariant = variant
        val gw = gateway
        _timeshift.value =
            if (gw != null && channel.id >= 0 && !isRecordingMode() && gw.isAvailable && gw.limitMs > 0L) {
                LiveTimeshift.Live
            } else {
                LiveTimeshift.Unavailable
            }
    }

    /** Called when [LivePlayerController.state] is no longer [LiveState.Playing] (e.g. Retrying/Error). */
    fun onLiveNotPlaying() {
        if (isActive) return
        liveTsUrl = null
        _timeshift.value = LiveTimeshift.Unavailable
    }

    /** Called when the player reports `isPlaying = true` while timeshift is active. */
    fun onPlaying() {
        if (!swappedToHls || awaitingSwapReady) return
        inErrorRecovery = false
        resetRetryBudget()
        captureHealthySnapshot()
        refreshBehindMs()
    }

    /** Called when the player enters `Player.STATE_READY` (playing or paused). */
    fun onReady() {
        if (!swappedToHls) return
        val snap = engine.playbackSnapshot()
        val fromRedraw = redrawSeekInFlight
        redrawSeekInFlight = false
        inErrorRecovery = false
        resetRetryBudget()
        suppressNextBehindWindowSkip = false
        missingSegmentRetried = false

        if (awaitingSwapReady) {
            completeInitialSwap(snap)
            return
        }

        val behindRecovery = pendingBehindWindowRecovery
        if (behindRecovery != null) {
            pendingBehindWindowRecovery = null
            pendingReanchorMediaOffsetMs = null
            if (snap != null) {
                val skipped = computeBehindWindowSkipMs(behindRecovery, snap)
                anchorPeriodPosMs = snap.periodPositionMs - (behindRecovery.fromMediaOffsetMs + skipped)
                lastKnownWindowPosMs = snap.windowPositionMs
                lastKnownPeriodPosMs = snap.periodPositionMs
                lastKnownRawPts90k = snap.rawPts90k
                if (_timeshift.value is LiveTimeshift.Paused) {
                    pausedPeriodPosMs = snap.periodPositionMs
                }
                if (behindRecovery.emitEvent && skipped > 0L) {
                    _events.tryEmit(LiveTimeshiftEvent.SkippedForward(skipped))
                }
            }
            refreshBehindMs()
            return
        }

        val reanchorOffset = pendingReanchorMediaOffsetMs
        if (reanchorOffset != null) {
            pendingReanchorMediaOffsetMs = null
            if (snap != null) {
                // Re-preparing a fresh HlsMediaSource resets its period origin, so re-anchor
                // in the new timeline's coordinates while preserving media time advanced so far.
                anchorPeriodPosMs = snap.periodPositionMs - reanchorOffset
                lastKnownWindowPosMs = snap.windowPositionMs
                lastKnownPeriodPosMs = snap.periodPositionMs
                lastKnownRawPts90k = snap.rawPts90k
                if (_timeshift.value is LiveTimeshift.Paused) {
                    pausedPeriodPosMs = snap.periodPositionMs
                }
            }
            refreshBehindMs()
            return
        }

        if (snap != null) {
            lastKnownWindowPosMs = snap.windowPositionMs
            lastKnownPeriodPosMs = snap.periodPositionMs
            lastKnownRawPts90k = snap.rawPts90k
            if (_timeshift.value is LiveTimeshift.Paused && !fromRedraw) {
                pausedPeriodPosMs = snap.periodPositionMs
            }
        }
        refreshBehindMs()
    }

    /**
     * Handles `onEnded()` from the engine. Returns true when timeshift owns the event
     * (so [LivePlayerController] must not route it to the live retry path).
     */
    fun onEnded(): Boolean {
        if (!isActive) return false
        if (!swappedToHls) {
            // The .ts stream died before the swap: note it so going back to it re-tunes.
            tsDied = true
            return true
        }
        transitionToLost(LiveTimeshiftLostReason.FAILED)
        return true
    }

    /**
     * Handles `onError()` from the engine. Returns true when timeshift owns the fault
     * (so [LivePlayerController] must never enter the live retry path).
     */
    fun onError(failure: LiveFailure): Boolean {
        if (!isActive) return false
        val fromRedraw = redrawSeekInFlight
        redrawSeekInFlight = false
        if (!swappedToHls) {
            tsDied = true
            return true
        }
        val hlsUrl = activeHlsUrl ?: run {
            transitionToLost(LiveTimeshiftLostReason.FAILED)
            return true
        }

        // 404 or 410: server expired or ended the HLS session.
        if (failure.status == 404 || failure.status == 410 || failure.kind == LiveFailureKind.NOT_FOUND) {
            if (fromRedraw && failure.status != 410 && _timeshift.value is LiveTimeshift.Paused) {
                // The redraw may have asked for a segment that is gone while the session is not. Play finds out.
                handleBehindLiveWindow(hlsUrl)
                return true
            }
            if (failure.status != 410 && _timeshift.value is LiveTimeshift.BehindLive && !missingSegmentRetried) {
                // The playlist can still list a segment the server has just dropped. A fresh one settles it:
                // if the session is gone too, that request fails as well.
                missingSegmentRetried = true
                handleBehindLiveWindow(hlsUrl)
                return true
            }
            transitionToLost(LiveTimeshiftLostReason.EXPIRED)
            return true
        }

        // Behind live window: move to oldest available point and report skipped time.
        if (failure.kind == LiveFailureKind.BEHIND_LIVE_WINDOW) {
            handleBehindLiveWindow(hlsUrl)
            return true
        }

        // Network / transient errors: keep current state and re-prepare the same HLS URL at the same position.
        if (failure.kind == LiveFailureKind.IO ||
            failure.kind == LiveFailureKind.EOF ||
            failure.kind == LiveFailureKind.UNAVAILABLE
        ) {
            scheduleTimeshiftRetry(hlsUrl, failure)
            return true
        }

        // Non-retryable client/auth errors end the timeshift session.
        transitionToLost(LiveTimeshiftLostReason.FAILED)
        return true
    }

    /**
     * Handles a decoder stall or failure while timeshifted by re-preparing the same HLS URL
     * at the same position (the engine has already chosen the decoder to play it on). At most
     * [MAX_STALL_RECOVERIES] per session.
     */
    fun onVideoStalled(): Boolean {
        if (!isActive) return false
        redrawSeekInFlight = false
        if (!swappedToHls) {
            tsDied = true
            return true
        }
        val hlsUrl = activeHlsUrl ?: return true
        if (timeshiftStallRecoveries >= MAX_STALL_RECOVERIES) {
            Log.w(TAG, "timeshift video stall recovery exhausted: channel=${liveChannel?.id}")
            transitionToLost(LiveTimeshiftLostReason.FAILED)
            return true
        }
        timeshiftStallRecoveries++
        Log.w(TAG, "timeshift video stall recovery $timeshiftStallRecoveries: channel=${liveChannel?.id}")
        if (!awaitingSwapReady) captureHealthySnapshot()
        reprepareAtLastPosition(hlsUrl)
        return true
    }

    /**
     * Re-prepares like [onVideoStalled] after the engine put a decoder back because its replacement
     * drops most frames. The picture still moves, so this never ends the session: the engine puts
     * each decoder back at most once, and the stall budget is not touched.
     */
    fun onVideoDecoderPutBack(): Boolean {
        if (!isActive) return false
        val hlsUrl = activeHlsUrl.takeIf { swappedToHls } ?: return true
        redrawSeekInFlight = false
        if (!awaitingSwapReady) captureHealthySnapshot()
        reprepareAtLastPosition(hlsUrl)
        return true
    }

    /** Called once the re-tuned `.ts` stream is on the player, so its tracks can take the carry-over. */
    fun onLiveSourceAttached() {
        carryOverSourceAttached = true
    }

    /**
     * Carries the selected audio track across `.ts` <-> HLS swaps. Tracks of the old source are
     * ignored, and a source that lacks the track leaves the wish open for a later one.
     */
    fun onAudioTracksChanged(tracks: List<LiveAudioTrack>) {
        if (!carryOverSourceAttached) return
        val target = pendingAudioCarryOver ?: return
        val match = findMatchingAudioTrack(tracks, target) ?: return
        pendingAudioCarryOver = null
        if (!match.isSelected) {
            engine.selectAudioTrack(match.id)
        }
    }

    /** Carries the selected subtitle track across swaps, like [onAudioTracksChanged]. */
    fun onTextTracksChanged(tracks: List<LiveTextTrack>) {
        if (!carryOverSourceAttached) return
        val target = pendingTextCarryOver ?: return
        val match = findMatchingTextTrack(tracks, target) ?: return
        pendingTextCarryOver = null
        if (!match.isSelected) {
            engine.selectTextTrack(match.id)
        }
    }

    /** Clears pending audio carry-over when the user explicitly selects audio. */
    fun clearPendingAudioCarryOver() {
        pendingAudioCarryOver = null
    }

    /** Clears pending subtitle carry-over when the user explicitly toggles subtitles. */
    fun clearPendingTextCarryOver() {
        pendingTextCarryOver = null
    }

    /**
     * Routes permanent audio focus loss, a headphones-unplugged pause or a screen going away into the
     * pause flow. If the hand-over then fails, playback stays paused until the viewer resumes it.
     */
    fun onExternalPauseRequested() {
        if (isReleased() || isRecordingMode()) return
        when (val current = _timeshift.value) {
            LiveTimeshift.Live -> startPauseHandover(external = true)
            is LiveTimeshift.Switching -> {
                pausedExternally = true
                if (current.resumeRequested) {
                    _timeshift.value = LiveTimeshift.Switching(resumeRequested = false)
                }
            }
            is LiveTimeshift.BehindLive -> pauseExistingHlsSession()
            LiveTimeshift.Unavailable,
            is LiveTimeshift.Paused,
            is LiveTimeshift.Lost,
            -> Unit
        }
    }

    fun pauseLive() {
        if (isReleased() || isRecordingMode()) return
        when (val current = _timeshift.value) {
            LiveTimeshift.Live -> startPauseHandover(external = false)
            is LiveTimeshift.Switching -> {
                if (current.resumeRequested) {
                    _timeshift.value = LiveTimeshift.Switching(resumeRequested = false)
                }
            }
            is LiveTimeshift.BehindLive -> pauseExistingHlsSession()
            LiveTimeshift.Unavailable,
            is LiveTimeshift.Paused,
            is LiveTimeshift.Lost,
            -> Unit
        }
    }

    fun resumeLive() {
        if (isReleased() || isRecordingMode()) return
        when (val current = _timeshift.value) {
            is LiveTimeshift.Switching -> {
                pausedExternally = false
                if (!current.resumeRequested) {
                    resetRetryBudget()
                    _timeshift.value = LiveTimeshift.Switching(resumeRequested = true)
                }
            }
            is LiveTimeshift.Paused -> if (swappedToHls) resumeExistingHlsSession() else resumeHeldTs()
            LiveTimeshift.Unavailable,
            LiveTimeshift.Live,
            is LiveTimeshift.BehindLive,
            is LiveTimeshift.Lost,
            -> Unit
        }
    }

    fun toggleLive() {
        if (isReleased() || isRecordingMode()) return
        when (val current = _timeshift.value) {
            LiveTimeshift.Live,
            is LiveTimeshift.BehindLive,
            -> pauseLive()
            is LiveTimeshift.Paused -> resumeLive()
            is LiveTimeshift.Switching -> {
                if (current.resumeRequested) pauseLive() else resumeLive()
            }
            LiveTimeshift.Unavailable,
            is LiveTimeshift.Lost,
            -> Unit
        }
    }

    fun seekLive(deltaMs: Long) {
        if (isReleased() || isRecordingMode()) return
        val current = _timeshift.value
        if (current !is LiveTimeshift.Paused && current !is LiveTimeshift.BehindLive) return
        // After an error the player reports position 0, which must not replace the position being retried.
        if (!swappedToHls || inErrorRecovery) return

        val snap = engine.playbackSnapshot() ?: return
        val nowMs = clock.elapsedMs()
        val liveEdgePeriodPosMs = anchorPeriodPosMs + (nowMs - pauseEpochClockMs)
        val maxWindowPosForZeroBehind = (liveEdgePeriodPosMs - snap.windowStartInPeriodMs).coerceAtLeast(0L)
        val maxWindowPosMs =
            if (snap.windowDurationMs != C.TIME_UNSET && snap.windowDurationMs >= 0L) {
                minOf(maxWindowPosForZeroBehind, snap.windowDurationMs)
            } else {
                maxWindowPosForZeroBehind
            }
        val targetWindowPosMs = (snap.windowPositionMs + deltaMs).coerceIn(0L, maxWindowPosMs)
        val targetPeriodPosMs = snap.windowStartInPeriodMs + targetWindowPosMs

        redrawSeekInFlight = false
        engine.seekTo(targetWindowPosMs)
        lastKnownWindowPosMs = targetWindowPosMs
        lastKnownPeriodPosMs = targetPeriodPosMs
        if (current is LiveTimeshift.Paused) {
            pausedPeriodPosMs = targetPeriodPosMs
        }

        val newBehindMs = computeBehindMs(targetPeriodPosMs, nowMs)
        _timeshift.value =
            when (current) {
                is LiveTimeshift.Paused -> LiveTimeshift.Paused(behindMs = newBehindMs, limitMs = sessionLimitMs)
                is LiveTimeshift.BehindLive -> LiveTimeshift.BehindLive(behindMs = newBehindMs, limitMs = sessionLimitMs)
                else -> current
            }
    }

    /**
     * Seeks to the held pause point so a newly attached video surface receives a decoded frame,
     * without moving [pausedPeriodPosMs], changing the published state, clamping, or starting
     * playback. Leaves the picture blank rather than seeking near or past the sliding window edge.
     */
    fun redrawPausedFrame() {
        if (isReleased() || isRecordingMode()) return
        if (_timeshift.value !is LiveTimeshift.Paused) return
        if (!swappedToHls || awaitingSwapReady) return
        if (inErrorRecovery || pausedFellBehindWindow) return
        val maxRedrawBehindMs = (sessionLimitMs - REDRAW_LIMIT_MARGIN_MS).coerceAtLeast(0L)
        if (computeBehindMs(pausedPeriodPosMs) >= maxRedrawBehindMs) return
        val snap = engine.playbackSnapshot() ?: return
        if (snap.windowStartInPeriodMs > pausedPeriodPosMs) return
        val targetWindowPosMs = pausedPeriodPosMs - snap.windowStartInPeriodMs
        if (snap.windowDurationMs != C.TIME_UNSET && snap.windowDurationMs >= 0L && targetWindowPosMs > snap.windowDurationMs) {
            return
        }
        redrawSeekInFlight = true
        engine.seekTo(targetWindowPosMs)
        lastKnownWindowPosMs = targetWindowPosMs
        lastKnownPeriodPosMs = pausedPeriodPosMs
    }

    fun goLive() {
        if (isReleased() || isRecordingMode()) return
        if (!isActive) return
        retuneKeepingTracks()
    }

    /**
     * Leaves any active timeshift session and stages audio/subtitle carry-over for the next
     * live stream. Returns the HLS session that was open, if any.
     */
    fun leaveKeepingTracks(carryAudio: Boolean = true): LeftHlsSession? {
        rememberSelectedTracks()
        val audio = if (carryAudio) pendingAudioCarryOver else null
        val text = pendingTextCarryOver
        val left = detachForNewSession()
        // The overrides point at the old source's tracks; the carry-over picks the new ones.
        engine.selectAutoAudio()
        engine.subtitlesOff()
        pendingAudioCarryOver = audio
        pendingTextCarryOver = text
        return left
    }

    /** Leaves timeshift for a fresh `.ts` stream, carrying the audio and subtitle choice over. */
    private fun retuneKeepingTracks() {
        onRetuneCurrentChannel(leaveKeepingTracks())
    }

    /** Notes the tracks to carry over. A wish the current source could not meet outranks what it plays. */
    private fun rememberSelectedTracks() {
        pendingAudioCarryOver = pendingAudioCarryOver ?: currentAudioTracks().firstOrNull { it.isSelected }
        pendingTextCarryOver = pendingTextCarryOver ?: currentTextTracks().firstOrNull { it.isSelected }
    }

    /**
     * Cancels all timeshift jobs, resets state to [LiveTimeshift.Unavailable] and returns the HLS
     * session that was open, if any. The caller stops the player and then passes it to [endSession],
     * so no playlist request of ours follows the DELETE.
     */
    fun detachForNewSession(): LeftHlsSession? {
        val left = activeHlsUrl?.let { LeftHlsSession(url = it, handover = switchJob) }
        cancelJobs()
        resetInternalState()
        _timeshift.value = LiveTimeshift.Unavailable
        return left
    }

    /** Ends [session] with a DELETE on [cleanupScope], which outlives the screen. */
    fun endSession(session: LeftHlsSession?) {
        val gw = gateway ?: return
        if (session == null) return
        val earlier = endingJob
        endingJob =
            cleanupScope.launch {
                session.handover?.join()
                try {
                    gw.endSession(session.url)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
                earlier?.join()
            }
    }

    /**
     * Waits for the DELETEs still running, capped at [END_SESSION_TIMEOUT_MS] (2 s), so a one-stream
     * user is not refused when returning to `.ts`, zapping, or pausing again.
     */
    suspend fun awaitSessionEnd() {
        val ending = endingJob?.takeIf { it.isActive } ?: return
        coroutineScope {
            val waitJob = launch { ending.join() }
            val timeoutJob =
                launch {
                    delay.await(END_SESSION_TIMEOUT_MS)
                    waitJob.cancel()
                }
            waitJob.join()
            timeoutJob.cancel()
        }
    }

    private fun startPauseHandover(external: Boolean) {
        val gw = gateway
        val channel = liveChannel
        if (gw == null || channel == null || channel.id < 0 || !gw.isAvailable || gw.limitMs <= 0L) {
            _timeshift.value = LiveTimeshift.Unavailable
            return
        }

        // Step 4a: freeze picture at once, stop stall watch, capture pause point from current position.
        engine.pause()
        val snapshot = engine.playbackSnapshot()
        rememberSelectedTracks()
        val audio = pendingAudioCarryOver
        val text = pendingTextCarryOver
        resetInternalState()
        pendingAudioCarryOver = audio
        pendingTextCarryOver = text
        pausePts90k = snapshot?.rawPts90k
        pauseEpochClockMs = clock.elapsedMs()
        sessionLimitMs = gw.limitMs
        pausedExternally = external
        _timeshift.value = LiveTimeshift.Switching(resumeRequested = false)

        val expected = currentGeneration()
        val replacesToken = liveTsUrl?.let(LiveTvApi::extractTsStreamToken)
        val channelId = channel.id
        val variant = liveVariant

        switchJob?.cancel()
        switchJob =
            scope.launch {
                // A slot still being given back after a failed pause must be back before it is replaced again.
                awaitSessionEnd()
                if (isStale(expected)) return@launch

                // Step 4b: keep .ts loaded; issue HLS with replaces + same variant, GET playlist, POST pause.
                if (!openHlsSession(gw, channelId, variant, replacesToken, expected)) return@launch
                val hlsUrl = activeHlsUrl
                if (hlsUrl == null) {
                    failBeforeSwap(expected)
                    return@launch
                }

                val firstPlaylist = gw.fetchPlaylist(hlsUrl)
                if (isStale(expected)) return@launch
                if (firstPlaylist !is LiveTimeshiftPlaylistResult.Success) {
                    failBeforeSwap(expected)
                    return@launch
                }

                val pausedOk = gw.pauseSession(hlsUrl)
                if (isStale(expected)) return@launch
                if (!pausedOk) {
                    failBeforeSwap(expected)
                    return@launch
                }
                serverPauseWanted = true
                serverPauseConfirmed = true

                // Step 4c: poll playlist (~500 ms, up to 10 s) until the window covers the pause point.
                val resolved = pollUntilWindowCoversPausePoint(gw, hlsUrl, firstPlaylist.body, expected)
                if (isStale(expected)) return@launch
                if (resolved == null) {
                    failBeforeSwap(expected)
                    return@launch
                }

                // Step 4d: swap media source on the SAME ExoPlayer with playWhenReady = false.
                // A track picked while switching replaced the earlier wish, so take it from the .ts now.
                rememberSelectedTracks()
                swappedToHls = true
                awaitingSwapReady = true
                pendingRefinement = !resolved.estimated
                lastKnownWindowPosMs = resolved.targetMs
                engine.swapToTimeshiftHls(
                    url = hlsUrl,
                    startPositionMs = resolved.targetMs,
                    playWhenReady = false,
                )
                carryOverSourceAttached = true
            }
    }

    private fun isStale(expected: Long): Boolean = expected != currentGeneration() || isReleased()

    /**
     * Issues the HLS session and stores its URL in [activeHlsUrl], which stays null when the gateway
     * refused. The request always runs to its end: a ticket that arrives after the hand-over was
     * cancelled is ended here, because nobody else knows it. Returns false in that case.
     */
    private suspend fun openHlsSession(
        gw: LiveTimeshiftGateway,
        channelId: Int,
        variant: String,
        replacesToken: String?,
        expected: Long,
    ): Boolean {
        val handover = currentCoroutineContext().job
        return withContext(NonCancellable) {
            val issued = gw.issueHls(channelId = channelId, variant = variant, replacesToken = replacesToken)
            val wanted = handover.isActive && !isStale(expected)
            if (issued is LiveStreamIssue.Issued) {
                if (wanted) activeHlsUrl = issued.url else endSession(LeftHlsSession(issued.url, handover = null))
            }
            wanted
        }
    }

    /** The pause point as a position in the playlist window; [estimated] when no PTS confirmed it. */
    private data class ResolvedTarget(
        val targetMs: Long,
        val estimated: Boolean,
    )

    private suspend fun pollUntilWindowCoversPausePoint(
        gw: LiveTimeshiftGateway,
        hlsUrl: String,
        initialPlaylist: String,
        expected: Long,
    ): ResolvedTarget? {
        val pollStartMs = clock.elapsedMs()
        val pausePts = pausePts90k
        var currentBody: String? = initialPlaylist
        var window: ParsedHlsPlaylist? = null
        var target: ResolvedTarget? = null
        var probedSegmentUrl: String? = null

        while (true) {
            val parsed = currentBody?.let { parseHlsMediaPlaylist(hlsUrl, it) }
            val probeUrl = parsed?.probeSegmentUrl
            if (parsed != null && probeUrl != null) {
                val trimmedMs = window?.let { trimmedMsBetween(it, parsed) }
                val previous = target
                var located =
                    if (previous != null && trimmedMs != null) {
                        previous.copy(targetMs = previous.targetMs - trimmedMs)
                    } else {
                        ResolvedTarget(targetMs = estimateTargetFromPlaylist(parsed.totalDurationMs), estimated = true)
                    }
                window = parsed
                if (located.estimated && pausePts != null && probeUrl != probedSegmentUrl) {
                    probedSegmentUrl = probeUrl
                    val segmentPts = gw.probeFirstSegmentPts90k(probeUrl)
                    if (isStale(expected)) return null
                    val exactMs = segmentPts?.let { exactTargetMs(parsed, it, pausePts) }
                    if (exactMs != null) located = ResolvedTarget(targetMs = exactMs, estimated = false)
                }
                target = located
                if (located.targetMs <= parsed.totalDurationMs - EDGE_MARGIN_MS) {
                    return located.startingInWindow()
                }
            }

            if (clock.elapsedMs() - pollStartMs >= SWITCH_POLL_TIMEOUT_MS) {
                val totalMs = window?.totalDurationMs ?: return null
                return target?.takeIf { it.targetMs <= totalMs }?.startingInWindow()
            }

            delay.await(SWITCH_POLL_INTERVAL_MS)
            if (isStale(expected)) return null

            currentBody =
                when (val fetched = gw.fetchPlaylist(hlsUrl)) {
                    is LiveTimeshiftPlaylistResult.Success -> fetched.body
                    is LiveTimeshiftPlaylistResult.TerminalError -> return null
                    LiveTimeshiftPlaylistResult.TransientError -> null
                }
            if (isStale(expected)) return null
        }
    }

    private fun ResolvedTarget.startingInWindow(): ResolvedTarget {
        if (estimated) Log.i(TAG, "timeshift pause point estimated from playlist durations")
        return copy(targetMs = targetMs.coerceAtLeast(0L))
    }

    /** How much media left the front of the window from [old] to [new], or null when they do not overlap. */
    private fun trimmedMsBetween(
        old: ParsedHlsPlaylist,
        new: ParsedHlsPlaylist,
    ): Long? {
        val dropped = new.mediaSequence - old.mediaSequence
        if (dropped < 0L || dropped > old.segmentDurationsMs.size) return null
        return old.segmentDurationsMs.take(dropped.toInt()).sum()
    }

    /**
     * Where [pausePts] lies in [playlist], given the PTS its probe segment starts with, or null when
     * the two are not on the same stretch of broadcast time (another discontinuity, or a PTS jump).
     */
    private fun exactTargetMs(
        playlist: ParsedHlsPlaylist,
        segmentPts: Long,
        pausePts: Long,
    ): Long? {
        val sinceSegmentMs = pts90kToMs(signedPtsDiff90k(segmentPts, pausePts))
        // Before a discontinuity the clock was a different one, so only rounding may point there.
        val earliestMs = if (playlist.probeOffsetMs > 0L) -EDGE_MARGIN_MS else -MAX_PAST_WINDOW_MARGIN_MS
        val latestMs = playlist.totalDurationMs - playlist.probeOffsetMs + MAX_CATCHUP_AHEAD_MS
        return if (sinceSegmentMs in earliestMs..latestMs) playlist.probeOffsetMs + sinceSegmentMs else null
    }

    /** Takes the end of the window for the live edge, which was at the pause point when the viewer paused. */
    private fun estimateTargetFromPlaylist(windowDurationMs: Long): Long {
        val elapsedSincePause = (clock.elapsedMs() - pauseEpochClockMs).coerceAtLeast(0L)
        return (windowDurationMs - elapsedSincePause).coerceIn(0L, windowDurationMs)
    }

    private fun completeInitialSwap(snap: LivePlaybackSnapshot?) {
        awaitingSwapReady = false
        // Left by a fault before this first READY. There was no anchor yet, so they mean nothing.
        pendingReanchorMediaOffsetMs = null
        pendingBehindWindowRecovery = null
        val targetPts = pausePts90k
        if (pendingRefinement && snap != null && snap.rawPts90k != null && targetPts != null) {
            pendingRefinement = false
            val errorMs = pts90kToMs(signedPtsDiff90k(snap.rawPts90k, targetPts))
            if (abs(errorMs) in (REFINE_THRESHOLD_MS + 1L)..MAX_REFINE_CORRECTION_MS) {
                val maxWindowPos =
                    snap.windowDurationMs.takeIf { it != C.TIME_UNSET && it >= 0L } ?: Long.MAX_VALUE
                val refinedWindowPos = (snap.windowPositionMs + errorMs).coerceIn(0L, maxWindowPos)
                // The anchor is the true pause point, even when the window no longer reaches back to it.
                anchorPeriodPosMs = snap.periodPositionMs + errorMs
                lastKnownWindowPosMs = refinedWindowPos
                lastKnownPeriodPosMs = snap.windowStartInPeriodMs + refinedWindowPos
                lastKnownRawPts90k = targetPts
                pausedPeriodPosMs = lastKnownPeriodPosMs
                engine.seekTo(refinedWindowPos)
            } else {
                anchorPeriodPosMs = snap.periodPositionMs
                lastKnownWindowPosMs = snap.windowPositionMs
                lastKnownPeriodPosMs = snap.periodPositionMs
                lastKnownRawPts90k = snap.rawPts90k
                pausedPeriodPosMs = snap.periodPositionMs
            }
        } else {
            pendingRefinement = false
            val periodPos = snap?.periodPositionMs ?: lastKnownWindowPosMs
            anchorPeriodPosMs = periodPos
            lastKnownWindowPosMs = snap?.windowPositionMs ?: lastKnownWindowPosMs
            lastKnownPeriodPosMs = periodPos
            lastKnownRawPts90k = snap?.rawPts90k
            pausedPeriodPosMs = periodPos
        }

        val behindMs = computeBehindMs(pausedPeriodPosMs)
        val resumeRequested = (_timeshift.value as? LiveTimeshift.Switching)?.resumeRequested == true
        if (resumeRequested) {
            _timeshift.value = LiveTimeshift.BehindLive(behindMs = behindMs, limitMs = sessionLimitMs)
            syncServerPause(paused = false)
            engine.setStallWatchEnabled(true)
            engine.play()
        } else {
            _timeshift.value = LiveTimeshift.Paused(behindMs = behindMs, limitMs = sessionLimitMs)
        }
        startTicker(currentGeneration())
    }

    /** Gives up on a hand-over that has not swapped the source yet, and goes back to the `.ts` stream. */
    private fun failBeforeSwap(expected: Long) {
        if (isStale(expected)) return
        if (pausedExternally) {
            holdTsPaused()
            return
        }

        _events.tryEmit(LiveTimeshiftEvent.PauseFailed)
        if (tsDied) {
            retuneKeepingTracks()
            return
        }
        cancelJobs()
        endFailedHandover()
        resetInternalState()
        _timeshift.value = LiveTimeshift.Live
        engine.setStallWatchEnabled(true)
        engine.play()
    }

    /** Ends the unused HLS session; the slot goes back to the `.ts` stream while that is still open. */
    private fun endFailedHandover() {
        val url = activeHlsUrl ?: return
        activeHlsUrl = null
        endSession(LeftHlsSession(url = if (tsDied) url else withReturnedSlot(url), handover = null))
    }

    /**
     * Stays paused on the `.ts` stream after a failed hand-over the OS asked for: sound must not
     * start by itself on a speaker or over another app. [resumeHeldTs] is the way out.
     */
    private fun holdTsPaused() {
        cancelJobs()
        endFailedHandover()
        captureHealthySnapshot()
        anchorPeriodPosMs = lastKnownPeriodPosMs
        pausedPeriodPosMs = lastKnownPeriodPosMs
        _timeshift.value = LiveTimeshift.Paused(behindMs = computeBehindMs(pausedPeriodPosMs), limitMs = sessionLimitMs)
        startTicker(currentGeneration())
    }

    /** Plays the `.ts` stream kept by [holdTsPaused], or re-tunes when it has died since. */
    private fun resumeHeldTs() {
        if (tsDied) {
            retuneKeepingTracks()
            return
        }
        cancelJobs()
        resetInternalState()
        _timeshift.value = LiveTimeshift.Live
        engine.setStallWatchEnabled(true)
        engine.play()
    }

    /**
     * Tells the server whether the session is paused. One request runs at a time and each one reads
     * the latest wish, so quick pause and resume presses cannot reach the server out of order. A
     * failed request is repeated until it succeeds, the wish changes or the session ends, because
     * the server drops an unpaused session that has gone quiet.
     */
    private fun syncServerPause(paused: Boolean) {
        serverPauseWanted = paused
        if (serverPauseJob?.isActive == true && !serverPauseBackingOff) return
        serverPauseJob?.cancel()
        serverPauseBackingOff = false
        val gw = gateway ?: return
        val url = activeHlsUrl ?: return
        serverPauseJob =
            scope.launch {
                var failures = 0
                while (serverPauseConfirmed != serverPauseWanted) {
                    val wanted = serverPauseWanted
                    // Until it is answered, the server may or may not have acted on the request.
                    serverPauseConfirmed = null
                    val accepted = if (wanted) gw.pauseSession(url) else gw.resumeSession(url)
                    if (accepted) {
                        serverPauseConfirmed = wanted
                        failures = 0
                    } else if (wanted == serverPauseWanted) {
                        serverPauseBackingOff = true
                        delay.await(SERVER_PAUSE_RETRY_MS[failures.coerceAtMost(SERVER_PAUSE_RETRY_MS.lastIndex)])
                        serverPauseBackingOff = false
                        failures++
                    }
                }
            }
    }

    private fun pauseExistingHlsSession() {
        redrawSeekInFlight = false
        engine.pause()
        if (!inErrorRecovery) captureHealthySnapshot()
        pausedPeriodPosMs = lastKnownPeriodPosMs
        val behindMs = computeBehindMs(lastKnownPeriodPosMs)
        _timeshift.value = LiveTimeshift.Paused(behindMs = behindMs, limitMs = sessionLimitMs)
        syncServerPause(paused = true)
        startTicker(currentGeneration())
    }

    private fun resumeExistingHlsSession() {
        val hlsUrl = activeHlsUrl ?: return
        redrawSeekInFlight = false
        val snap = if (inErrorRecovery) null else engine.playbackSnapshot()
        if (snap != null) {
            lastKnownWindowPosMs = snap.windowPositionMs
            lastKnownPeriodPosMs = snap.periodPositionMs
        }

        // Playback does not wait for the POST /resume round trip.
        syncServerPause(paused = false)
        resetRetryBudget()

        // In each branch the state changes before the player starts: its listeners read the state at once.
        val rawBehindMs = computeBehindMs(pausedPeriodPosMs)
        val windowSlidPastPaused = snap != null && snap.windowStartInPeriodMs > pausedPeriodPosMs
        val pastLimit = pausedFellBehindWindow || rawBehindMs > sessionLimitMs || windowSlidPastPaused

        if (pastLimit) {
            val needReprepare = inErrorRecovery || pausedFellBehindWindow
            pausedFellBehindWindow = false
            retryJob?.cancel()
            retryJob = null
            inErrorRecovery = false

            val startMs = oldestStartMs()
            val skippedMs =
                if (windowSlidPastPaused && snap != null) {
                    snap.windowStartInPeriodMs + startMs - pausedPeriodPosMs
                } else {
                    (rawBehindMs - sessionLimitMs + startMs).coerceAtLeast(1L)
                }
            _events.tryEmit(LiveTimeshiftEvent.SkippedForward(skippedMs))
            suppressNextBehindWindowSkip = true
            lastKnownWindowPosMs = startMs
            if (snap != null && windowSlidPastPaused) {
                lastKnownPeriodPosMs = snap.windowStartInPeriodMs + startMs
            }
            val updatedBehind = computeBehindMs(lastKnownPeriodPosMs).coerceAtMost(sessionLimitMs)
            _timeshift.value = LiveTimeshift.BehindLive(behindMs = updatedBehind, limitMs = sessionLimitMs)

            if (needReprepare) {
                pendingBehindWindowRecovery =
                    BehindWindowRecovery(
                        fromPeriodPosMs = pausedPeriodPosMs,
                        fromMediaOffsetMs = pausedPeriodPosMs - anchorPeriodPosMs,
                        fromRawPts90k = lastKnownRawPts90k,
                        emitEvent = false,
                    )
                engine.swapToTimeshiftHls(url = hlsUrl, startPositionMs = startMs, playWhenReady = true)
            } else {
                engine.seekTo(startMs)
                engine.setStallWatchEnabled(true)
                engine.play()
            }
        } else if (inErrorRecovery) {
            retryJob?.cancel()
            retryJob = null
            inErrorRecovery = false
            pendingReanchorMediaOffsetMs = pausedPeriodPosMs - anchorPeriodPosMs
            _timeshift.value =
                LiveTimeshift.BehindLive(
                    behindMs = computeBehindMs(lastKnownPeriodPosMs),
                    limitMs = sessionLimitMs,
                )
            engine.swapToTimeshiftHls(
                url = hlsUrl,
                startPositionMs = lastKnownWindowPosMs,
                playWhenReady = true,
            )
        } else {
            _timeshift.value =
                LiveTimeshift.BehindLive(
                    behindMs = computeBehindMs(lastKnownPeriodPosMs),
                    limitMs = sessionLimitMs,
                )
            engine.setStallWatchEnabled(true)
            engine.play()
        }
        startTicker(currentGeneration())
    }

    /**
     * Where to start when the wanted picture is gone. Not at the very front of the window: the server
     * drops that segment within seconds, while the player's playlist can be a refresh or two old.
     */
    private fun oldestStartMs(): Long = (sessionLimitMs / 10).coerceAtMost(OLDEST_START_MARGIN_MS)

    private fun handleBehindLiveWindow(hlsUrl: String) {
        if (_timeshift.value is LiveTimeshift.Paused) {
            // Keep the frozen picture while paused; on resume we jump to the oldest point and emit skipped.
            pausedFellBehindWindow = true
            inErrorRecovery = true
            return
        }
        retryJob?.cancel()
        retryJob = null
        if (awaitingSwapReady) {
            // Nothing was shown from this session yet: start at the oldest point instead.
            lastKnownWindowPosMs = 0L
            reprepareAtLastPosition(hlsUrl)
            return
        }
        val fromPeriod = lastKnownPeriodPosMs
        pendingBehindWindowRecovery =
            BehindWindowRecovery(
                fromPeriodPosMs = fromPeriod,
                fromMediaOffsetMs = fromPeriod - anchorPeriodPosMs,
                fromRawPts90k = lastKnownRawPts90k,
                emitEvent = !suppressNextBehindWindowSkip,
            )
        suppressNextBehindWindowSkip = false
        lastKnownWindowPosMs = oldestStartMs()
        engine.swapToTimeshiftHls(
            url = hlsUrl,
            startPositionMs = lastKnownWindowPosMs,
            playWhenReady = shouldPlayOnPrepare(),
        )
    }

    private fun computeBehindWindowSkipMs(
        recovery: BehindWindowRecovery,
        newSnap: LivePlaybackSnapshot,
    ): Long {
        val fromPts = recovery.fromRawPts90k
        val toPts = newSnap.rawPts90k
        if (fromPts != null && toPts != null) {
            val delta = pts90kToMs(signedPtsDiff90k(fromPts, toPts))
            if (delta in 0L..MAX_SKIP_PTS_DELTA_MS) return delta
        }
        if (newSnap.periodPositionMs > recovery.fromPeriodPosMs) {
            return newSnap.periodPositionMs - recovery.fromPeriodPosMs
        }
        val estimatedNewBehind =
            newSnap.windowDurationMs.takeIf { it != C.TIME_UNSET && it > 0L } ?: sessionLimitMs
        val oldBehind = computeBehindMs(recovery.fromPeriodPosMs)
        return (oldBehind - estimatedNewBehind).coerceAtLeast(0L)
    }

    private fun scheduleTimeshiftRetry(
        hlsUrl: String,
        failure: LiveFailure,
    ) {
        val nowMs = clock.elapsedMs()
        inErrorRecovery = true

        val delayMs: Long
        if (isHoldingPicture()) {
            if (computeBehindMs(pausedPeriodPosMs, nowMs) >= sessionLimitMs) {
                transitionToLost(LiveTimeshiftLostReason.EXPIRED)
                return
            }
            timeshiftRetryAttempts++
            delayMs =
                if (failure.kind == LiveFailureKind.UNAVAILABLE) {
                    failure.retryAfterMs ?: policy.defaultRetryAfterMs
                } else {
                    policy.backoffMs.getOrElse(timeshiftRetryAttempts - 1) { policy.backoffMs.lastOrNull() ?: 8_000L }
                }
        } else {
            val windowStart = timeshiftRetryWindowStartMs ?: nowMs
            timeshiftRetryWindowStartMs = windowStart
            val maxAttempts =
                if (failure.kind == LiveFailureKind.UNAVAILABLE) {
                    policy.maxUnavailableRetries
                } else {
                    policy.maxUrlRefreshes
                }
            if (timeshiftRetryAttempts >= maxAttempts || nowMs - windowStart >= policy.urlRefreshWindowMs) {
                transitionToLost(LiveTimeshiftLostReason.FAILED)
                return
            }
            timeshiftRetryAttempts++
            delayMs =
                if (failure.kind == LiveFailureKind.UNAVAILABLE) {
                    failure.retryAfterMs ?: policy.defaultRetryAfterMs
                } else {
                    policy.backoffMs.getOrElse(timeshiftRetryAttempts - 1) { policy.backoffMs.lastOrNull() ?: 8_000L }
                }
        }

        val expected = currentGeneration()
        retryJob?.cancel()
        retryJob =
            scope.launch {
                delay.await(delayMs)
                if (expected != currentGeneration() || isReleased() || !swappedToHls) return@launch
                if (isHoldingPicture() && computeBehindMs(pausedPeriodPosMs) >= sessionLimitMs) {
                    transitionToLost(LiveTimeshiftLostReason.EXPIRED)
                    return@launch
                }
                reprepareAtLastPosition(hlsUrl)
            }
    }

    /**
     * Prepares the same HLS URL again at the last known position. The new source restarts its period
     * coordinates, so the next READY re-anchors, except before the first READY, which sets the anchor.
     */
    private fun reprepareAtLastPosition(hlsUrl: String) {
        if (!awaitingSwapReady) {
            val activePeriod = if (_timeshift.value is LiveTimeshift.Paused) pausedPeriodPosMs else lastKnownPeriodPosMs
            pendingReanchorMediaOffsetMs = activePeriod - anchorPeriodPosMs
        }
        engine.swapToTimeshiftHls(
            url = hlsUrl,
            startPositionMs = lastKnownWindowPosMs,
            playWhenReady = shouldPlayOnPrepare(),
        )
    }

    private fun resetRetryBudget() {
        timeshiftRetryAttempts = 0
        timeshiftRetryWindowStartMs = null
    }

    private fun transitionToLost(reason: LiveTimeshiftLostReason) {
        rememberSelectedTracks()
        carryOverSourceAttached = false
        cancelJobs()
        val url = activeHlsUrl
        activeHlsUrl = null
        swappedToHls = false
        awaitingSwapReady = false
        inErrorRecovery = false
        redrawSeekInFlight = false
        engine.stop()
        if (url != null) {
            endSession(LeftHlsSession(url, handover = null))
        }
        _timeshift.value = LiveTimeshift.Lost(reason)
    }

    private fun startTicker(expected: Long) {
        tickerJob?.cancel()
        tickerJob =
            scope.launch {
                while (expected == currentGeneration() && !isReleased()) {
                    delay.await(BEHIND_UPDATE_INTERVAL_MS)
                    if (expected != currentGeneration() || isReleased()) return@launch
                    val state = _timeshift.value
                    if (state !is LiveTimeshift.Paused && state !is LiveTimeshift.BehindLive) {
                        return@launch
                    }
                    if (!inErrorRecovery) {
                        captureHealthySnapshot()
                    }
                    refreshBehindMs()
                }
            }
    }

    private fun captureHealthySnapshot() {
        val snap = engine.playbackSnapshot() ?: return
        lastKnownWindowPosMs = snap.windowPositionMs
        lastKnownPeriodPosMs = snap.periodPositionMs
        lastKnownRawPts90k = snap.rawPts90k
    }

    private fun refreshBehindMs() {
        val current = _timeshift.value
        val periodPos = if (current is LiveTimeshift.Paused) pausedPeriodPosMs else lastKnownPeriodPosMs
        val behindMs = computeBehindMs(periodPos)
        when (current) {
            is LiveTimeshift.Paused -> {
                if (current.behindMs != behindMs || current.limitMs != sessionLimitMs) {
                    _timeshift.value = LiveTimeshift.Paused(behindMs = behindMs, limitMs = sessionLimitMs)
                }
            }
            is LiveTimeshift.BehindLive -> {
                if (current.behindMs != behindMs || current.limitMs != sessionLimitMs) {
                    _timeshift.value = LiveTimeshift.BehindLive(behindMs = behindMs, limitMs = sessionLimitMs)
                }
            }
            else -> Unit
        }
    }

    private fun computeBehindMs(
        periodPosMs: Long,
        nowMs: Long = clock.elapsedMs(),
    ): Long {
        val timeSincePause = nowMs - pauseEpochClockMs
        val mediaAdvanced = periodPosMs - anchorPeriodPosMs
        return (timeSincePause - mediaAdvanced).coerceAtLeast(0L)
    }

    /**
     * Before the first READY the source is always prepared paused: [completeInitialSwap] still has to
     * correct the position, and starts playback itself if the viewer asked for it by then.
     */
    private fun shouldPlayOnPrepare(): Boolean = _timeshift.value is LiveTimeshift.BehindLive

    /** Paused, or switching with nobody waiting to watch: retries may go on for the whole buffer. */
    private fun isHoldingPicture(): Boolean =
        when (val state = _timeshift.value) {
            is LiveTimeshift.Paused -> true
            is LiveTimeshift.Switching -> !state.resumeRequested
            LiveTimeshift.Unavailable,
            LiveTimeshift.Live,
            is LiveTimeshift.BehindLive,
            is LiveTimeshift.Lost,
            -> false
        }

    private fun cancelJobs() {
        switchJob?.cancel()
        switchJob = null
        retryJob?.cancel()
        retryJob = null
        tickerJob?.cancel()
        tickerJob = null
        serverPauseJob?.cancel()
        serverPauseJob = null
        serverPauseBackingOff = false
    }

    private fun resetInternalState() {
        activeHlsUrl = null
        sessionLimitMs = 0L
        swappedToHls = false
        awaitingSwapReady = false
        tsDied = false
        pausedExternally = false
        pausePts90k = null
        pendingRefinement = false
        pauseEpochClockMs = 0L
        anchorPeriodPosMs = 0L
        lastKnownWindowPosMs = 0L
        lastKnownPeriodPosMs = 0L
        lastKnownRawPts90k = null
        pausedPeriodPosMs = 0L
        inErrorRecovery = false
        pausedFellBehindWindow = false
        redrawSeekInFlight = false
        suppressNextBehindWindowSkip = false
        missingSegmentRetried = false
        pendingReanchorMediaOffsetMs = null
        pendingBehindWindowRecovery = null
        timeshiftRetryAttempts = 0
        timeshiftRetryWindowStartMs = null
        timeshiftStallRecoveries = 0
        pendingAudioCarryOver = null
        pendingTextCarryOver = null
        carryOverSourceAttached = false
        serverPauseWanted = false
        serverPauseConfirmed = null
    }

    companion object {
        private const val TAG: String = "GrainwaveLive"
        private const val EVENT_BUFFER_CAPACITY: Int = 8
        internal const val SWITCH_POLL_INTERVAL_MS: Long = 500L
        internal const val SWITCH_POLL_TIMEOUT_MS: Long = 10_000L
        internal const val END_SESSION_TIMEOUT_MS: Long = 2_000L
        internal const val BEHIND_UPDATE_INTERVAL_MS: Long = 1_000L
        internal const val REFINE_THRESHOLD_MS: Long = 250L
        internal const val REDRAW_LIMIT_MARGIN_MS: Long = 10_000L
        private const val OLDEST_START_MARGIN_MS: Long = 30_000L
        private const val EDGE_MARGIN_MS: Long = 1_000L
        private const val MAX_PAST_WINDOW_MARGIN_MS: Long = 15_000L
        private const val MAX_CATCHUP_AHEAD_MS: Long = 30_000L
        private const val MAX_REFINE_CORRECTION_MS: Long = 30_000L
        private const val MAX_SKIP_PTS_DELTA_MS: Long = 12L * 60L * 60L * 1_000L

        /** One lone glitch, then a stall that comes back: once on the same decoder, once on another. */
        private const val MAX_STALL_RECOVERIES: Int = 3

        /** Waits between failed pause and resume calls, far inside the server's 45 s idle rule. */
        private val SERVER_PAUSE_RETRY_MS: List<Long> = listOf(1_000L, 2_000L, 4_000L, 8_000L)
    }
}
