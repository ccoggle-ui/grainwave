package org.siloserver.silo.android.cast

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.TextTrackStyle
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.siloserver.silo.common.player.cast.CastSeekResult
import org.siloserver.silo.common.player.cast.CastMediaSpec
import org.siloserver.silo.common.player.cast.CastStagedSubtitleChange
import org.siloserver.silo.common.player.cast.CastSubtitleChangeResult
import org.siloserver.silo.common.player.cast.castReceiverTrackId
import org.siloserver.silo.common.diagnostics.DiagnosticsCastLogger
import org.siloserver.silo.common.R as CommonR

data class SiloCastState(
    val isConnected: Boolean = false,
    val deviceName: String? = null,
    val isPlaying: Boolean = false,
    /** Playing, or buffering or loading to play: a rebuffer is still playback. */
    val isPlaybackActive: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val title: String = "",
    val fileId: Int? = null,
    /** Complete authoritative v3 subtitle inventory for the phone-side picker. */
    val subtitleOptions: List<CastSubtitleOption> = emptyList(),
    /** Stable option id selected by the active v3 plan, null = off. */
    val activeSubtitleId: Long? = null,
    /** True while the active or staged item is a live stream ([MediaInfo.STREAM_TYPE_LIVE]). */
    val isLive: Boolean = false,
)

/** A selectable authoritative subtitle row (id encodes its combined index). */
data class CastSubtitleOption(
    val id: Long,
    val label: String,
)

data class SiloCastRoute(
    val id: String,
    val name: String,
    val isConnecting: Boolean = false,
    val isSelected: Boolean = false,
)

private data class PendingSubtitleLoad(
    val change: CastStagedSubtitleChange,
    val predecessor: CastMediaSpec,
)

/**
 * Google Cast (Chromecast) session manager for the phone app.
 *
 * This is the Cast-SDK counterpart to the NSD/mDNS SiloCast device-remote; the
 * two coexist. The Tier-2 cast stream is prepared separately
 * ([org.siloserver.silo.common.player.cast.CastPlaybackPreparer]); this class
 * only owns the Cast session lifecycle, the live remote state, and the route
 * picker plumbing.
 *
 * Robustness fixes over the reference implementation:
 *  1. Live remote state — a [RemoteMediaClient.Callback] + progress listener
 *     keep [castState] (position / isPlaying / duration) current while casting.
 *  2. Google-Play guard — [CastContext.getSharedInstance] throws on devices
 *     without Play Services, so construction is a no-op there and never crashes.
 *  3. Scoped active scan — high-power route discovery runs only while the picker
 *     is shown ([startDiscovery] / [stopDiscovery]); passive otherwise.
 *  6. Position sync-back — the remote position is captured on session end and
 *     exposed via [getLastPosition] so local playback resumes where casting left.
 */
class SiloCastSessionManager(private val context: Context) {
    private val playServicesAvailable: Boolean =
        runCatching {
            GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        }.getOrDefault(false)

    // Lazy so no Cast-framework init happens off the main thread at DI creation
    // time. All public entry points funnel through ensureInitialized() first.
    private var castContext: CastContext? = null
    private var sessionManager: SessionManager? = null
    private var mediaRouter: MediaRouter? = null
    private var routeSelector: MediaRouteSelector = MediaRouteSelector.EMPTY
    private var initialized = false
    private var activeScanning = false
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _castState = MutableStateFlow(SiloCastState())
    val castState: StateFlow<SiloCastState> = _castState.asStateFlow()
    private val _availableRoutes = MutableStateFlow<List<SiloCastRoute>>(emptyList())
    val availableRoutes: StateFlow<List<SiloCastRoute>> = _availableRoutes.asStateFlow()

    // Pending media set by prepareMedia; loaded when a session connects.
    private var pending: CastMediaSpec? = null
    // Pending live HLS channel set by prepareLiveMedia; kept separate from VOD.
    private var pendingLive: CastLiveSpec? = null
    // Preserves pendingLive across the old session's onSessionEnded when switching routes.
    private var pendingLiveRouteSwitch: Boolean = false
    private var pendingSubtitleLoad: PendingSubtitleLoad? = null
    /** Source-time position exposed to the phone UI. */
    private var lastPosition: Double = 0.0
    /** Receiver-local position used for protocol timeline translation. */
    private var lastPlayerPosition: Double = 0.0
    private var lastProgressReportAtMs: Long = 0L
    private var progressReportJob: Job? = null
    private var listenersAttachedTo: CastSession? = null

    private val remoteCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            syncCastState()
            val remoteClient = listenersAttachedTo?.remoteMediaClient
            if (
                remoteClient?.playerState == MediaStatus.PLAYER_STATE_IDLE &&
                remoteClient.idleReason == MediaStatus.IDLE_REASON_FINISHED
            ) {
                pendingLive = null
                finalizePending("ended")
            }
        }
        override fun onMetadataUpdated() = syncCastState()
    }

    // Fix 1: 1s progress ticks drive the live scrubber position while casting.
    private val progressListener = RemoteMediaClient.ProgressListener { progressMs, durationMs ->
        val isLive = pendingLive != null ||
            listenersAttachedTo?.remoteMediaClient?.mediaInfo?.streamType == MediaInfo.STREAM_TYPE_LIVE
        if (isLive) {
            _castState.value = _castState.value.copy(
                position = 0.0,
                duration = 0.0,
                isLive = true,
            )
            return@ProgressListener
        }
        val position = progressMs / 1000.0
        val spec = pending
        lastPlayerPosition = position
        lastPosition = spec?.playbackSession?.sourcePositionForPlayer(position) ?: position
        val duration = if (durationMs > 0) durationMs / 1000.0 else 0.0
        _castState.value = _castState.value.copy(
            position = lastPosition,
            duration = if (duration > 0.0) {
                spec?.playbackSession?.sourceDurationSeconds() ?: duration
            } else {
                _castState.value.duration
            },
        )
        val now = SystemClock.elapsedRealtime()
        if (
            spec != null &&
            progressReportJob?.isActive != true &&
            now - lastProgressReportAtMs >= SERVER_PROGRESS_INTERVAL_MS
        ) {
            lastProgressReportAtMs = now
            val paused = listenersAttachedTo?.remoteMediaClient?.playerState !=
                MediaStatus.PLAYER_STATE_PLAYING
            val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
                spec.playbackSession.reportProgress(position, paused)
            }
            progressReportJob = job
            job.invokeOnCompletion {
                if (progressReportJob === job) progressReportJob = null
            }
            job.start()
        }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            DiagnosticsCastLogger.event("cast session started")
            pendingLiveRouteSwitch = false
            attachRemoteListeners(session)
            syncCastState()
            if (pendingLive != null) {
                loadPendingLiveMedia(session)
            } else {
                loadPendingMedia(session)
            }
        }
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            DiagnosticsCastLogger.warning("cast session start failed")
            pendingLive = null
            pendingLiveRouteSwitch = false
            finalizePending("session_start_failed")
            detachRemoteListeners()
            _castState.value = SiloCastState()
        }
        override fun onSessionEnding(session: CastSession) {
            // Capture the remote position while the client is still reachable.
            captureRemotePosition(session)
        }
        override fun onSessionEnded(session: CastSession, error: Int) {
            DiagnosticsCastLogger.event("cast session ended")
            captureRemotePosition(session)
            if (pendingLiveRouteSwitch) {
                pendingLiveRouteSwitch = false
            } else {
                pendingLive = null
            }
            finalizePending("disconnected")
            detachRemoteListeners()
            _castState.value = SiloCastState()
        }
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            DiagnosticsCastLogger.event("cast session resumed")
            attachRemoteListeners(session)
            syncCastState()
        }
        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            DiagnosticsCastLogger.warning("cast session resume failed")
            pendingLive = null
            pendingLiveRouteSwitch = false
            finalizePending("session_resume_failed")
            detachRemoteListeners()
            _castState.value = SiloCastState()
        }
        override fun onSessionSuspended(session: CastSession, reason: Int) {
            DiagnosticsCastLogger.warning("cast session suspended")
            captureRemotePosition(session)
            pending?.let { spec ->
                lifecycleScope.launch {
                    spec.playbackSession.reportProgress(lastPlayerPosition, isPaused = true)
                }
            }
            detachRemoteListeners()
        }
    }

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = publishRoutes()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = publishRoutes()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = publishRoutes()
        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
            syncCastState()
            publishRoutes()
        }
        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
            syncCastState()
            publishRoutes()
        }
    }

    /**
     * Idempotently initializes the Cast framework and registers the session
     * listener + a passive route callback. Called from every UI entry point so
     * initialization always happens on the main thread. No-op without Play
     * Services (Fix 2).
     */
    private fun ensureInitialized() {
        if (initialized) return
        if (!playServicesAvailable) {
            Log.w(TAG, "Cast unavailable: Google Play services check failed")
            return
        }
        val ctx = runCatching { CastContext.getSharedInstance(context) }
            .onFailure { Log.w(TAG, "CastContext.getSharedInstance failed", it) }
            .getOrNull() ?: return
        castContext = ctx
        sessionManager = ctx.sessionManager
        mediaRouter = MediaRouter.getInstance(context)
        routeSelector = ctx.mergedSelector ?: MediaRouteSelector.EMPTY
        sessionManager?.addSessionManagerListener(sessionListener, CastSession::class.java)
        // Passive discovery keeps the list fresh without the active-scan battery
        // cost; startDiscovery() escalates while the picker is open.
        mediaRouter?.addCallback(routeSelector, routeCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        initialized = true
        // If a session is already live (resumed), pick it up.
        sessionManager?.currentCastSession?.let { attachRemoteListeners(it) }
        syncCastState()
        publishRoutes()
    }

    /** Fix 3: escalate to active scan while the route picker is visible. */
    fun startDiscovery() {
        DiagnosticsCastLogger.event("cast discovery started")
        ensureInitialized()
        val router = mediaRouter ?: return
        if (activeScanning) return
        router.removeCallback(routeCallback)
        router.addCallback(
            routeSelector,
            routeCallback,
            MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN,
        )
        activeScanning = true
        publishRoutes()
    }

    /** Fix 3: drop back to passive discovery once the picker is dismissed. */
    fun stopDiscovery() {
        val router = mediaRouter ?: return
        if (!activeScanning) return
        router.removeCallback(routeCallback)
        router.addCallback(routeSelector, routeCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        activeScanning = false
        DiagnosticsCastLogger.event("cast discovery stopped")
    }

    /**
     * Stage the cast-ready media. Call before/while the user picks a device; the
     * media loads automatically once a session connects. Safe to call while
     * already connected (loads immediately).
     */
    fun prepareMedia(spec: CastMediaSpec) {
        DiagnosticsCastLogger.event("cast media prepared")
        ensureInitialized()
        pendingLive = null
        pendingLiveRouteSwitch = false
        abandonPendingSubtitleLoad(spec)
        val previous = pending
        if (previous != null && previous.playbackSession !== spec.playbackSession) {
            finalizeSpec(previous, "superseded")
        }
        publishPendingSpec(spec)
        val session = sessionManager?.currentCastSession
        if (session != null && session.isConnected) loadPendingMedia(session)
    }

    /**
     * Stage a live HLS channel for Google Cast. Call before or while the user
     * picks a device; the stream loads automatically once a session connects.
     * Safe to call while already connected (loads immediately).
     */
    fun prepareLiveMedia(spec: CastLiveSpec) {
        DiagnosticsCastLogger.event("cast live media prepared")
        ensureInitialized()
        stageLiveSpec(spec)
        val session = sessionManager?.currentCastSession
        if (session != null && session.isConnected) loadPendingLiveMedia(session)
    }

    /**
     * Stages [spec] and joins the Google Cast route [routeId]. Loads immediately
     * when already connected to that route, or keeps [spec] staged across route
     * connection / route switching until the target session starts.
     */
    fun selectRouteForLive(routeId: String, spec: CastLiveSpec) {
        DiagnosticsCastLogger.event("cast live route selected")
        ensureInitialized()
        val router = mediaRouter ?: return
        val route = router.routes.firstOrNull { it.id == routeId } ?: return
        val currentSession = sessionManager?.currentCastSession
        if (route.isSelected && currentSession != null && currentSession.isConnected) {
            stageLiveSpec(spec)
            loadPendingLiveMedia(currentSession)
            return
        }
        stageLiveSpec(spec)
        pendingLiveRouteSwitch = currentSession != null
        route.select()
        syncCastState()
        publishRoutes()
    }

    private fun stageLiveSpec(spec: CastLiveSpec) {
        pendingSubtitleLoad?.let { subtitleLoad ->
            pendingSubtitleLoad = null
            lifecycleScope.launch { subtitleLoad.change.discard() }
        }
        finalizePending("superseded")
        pendingLive = spec
        pendingLiveRouteSwitch = false
        lastPosition = 0.0
        lastPlayerPosition = 0.0
        lastProgressReportAtMs = 0L
        _castState.value = _castState.value.copy(
            title = spec.title,
            fileId = null,
            position = 0.0,
            duration = 0.0,
            subtitleOptions = emptyList(),
            activeSubtitleId = null,
            isLive = true,
        )
    }

    private fun loadPendingLiveMedia(session: CastSession) {
        val spec = pendingLive ?: return
        val remoteClient = session.remoteMediaClient ?: return
        val params = buildLiveCastMediaParams(spec)

        val metadata = MediaMetadata(params.metadataType).apply {
            putString(MediaMetadata.KEY_TITLE, params.title)
            params.logoUrl?.let { addImage(WebImage(Uri.parse(it))) }
        }

        val mediaInfo = MediaInfo.Builder(params.streamUrl)
            .setStreamType(params.streamType)
            .setContentType(params.contentType)
            .setMetadata(metadata)
            .build()

        val loadRequest = MediaLoadRequestData.Builder()
            .setMediaInfo(mediaInfo)
            .setAutoplay(params.autoplay)
            .build()

        remoteClient.load(loadRequest).setResultCallback { result ->
            Log.i(TAG, "cast live load result success=${result.status.isSuccess} code=${result.status.statusCode}")
            if (!result.status.isSuccess && pendingLive === spec) {
                pendingLive = null
            }
        }
    }

    private fun publishPendingSpec(spec: CastMediaSpec) {
        progressReportJob?.cancel()
        progressReportJob = null
        pending = spec
        lastPlayerPosition = spec.positionSeconds
        lastPosition = spec.playbackSession.sourcePositionForPlayer(spec.positionSeconds)
        lastProgressReportAtMs = 0L
        _castState.value = _castState.value.copy(
            title = spec.title,
            fileId = spec.fileId,
            subtitleOptions = spec.subtitles.map { subtitle ->
                CastSubtitleOption(castReceiverTrackId(subtitle.combinedIndex), subtitle.label)
            },
            activeSubtitleId = spec.subtitles.firstOrNull { it.selected }
                ?.let { castReceiverTrackId(it.combinedIndex) },
            isLive = false,
        )
    }

    private fun loadPendingMedia(session: CastSession) {
        val spec = pending ?: return
        val remoteClient = session.remoteMediaClient ?: return

        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, spec.title)
            spec.posterUrl?.let { addImage(WebImage(Uri.parse(it))) }
        }

        // The phone exposes every authoritative inventory row. Only sidecars
        // the Default Media Receiver can render become receiver MediaTracks;
        // burn-in/bitmap choices are represented by the replanned video itself.
        val tracks = spec.subtitles.mapNotNull { sub ->
            val receiverUrl = sub.receiverUrl ?: return@mapNotNull null
            MediaTrack.Builder(castReceiverTrackId(sub.combinedIndex), MediaTrack.TYPE_TEXT)
                .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                .setContentId(receiverUrl)
                .setContentType("text/vtt")
                .setName(sub.label)
                .setLanguage(sub.language ?: "")
                .build()
        }
        val activeTrackIds = spec.subtitles
            .mapNotNull { sub ->
                if (sub.selected && sub.receiverUrl != null) {
                    castReceiverTrackId(sub.combinedIndex)
                } else {
                    null
                }
            }
            .toLongArray()

        // Fix 4: real container mime + VOD stream type.
        val mediaInfo = MediaInfo.Builder(spec.streamUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(spec.mimeType)
            .setMetadata(metadata)
            .apply { if (tracks.isNotEmpty()) setMediaTracks(tracks) }
            // Without an explicit style the Default Media Receiver renders its
            // stock boxed look (opaque black band behind every cue). Match the
            // app's default subtitle appearance instead: white text with a
            // black outline, no background, no window.
            .setTextTrackStyle(castTextTrackStyle())
            .build()

        val loadRequest = MediaLoadRequestData.Builder()
            .setMediaInfo(mediaInfo)
            .setAutoplay(true)
            .setCurrentTime((spec.positionSeconds * 1000).toLong())
            .apply { if (activeTrackIds.isNotEmpty()) setActiveTrackIds(activeTrackIds) }
            .build()

        remoteClient.load(loadRequest).setResultCallback { result ->
            Log.i(TAG, "cast load result success=${result.status.isSuccess} code=${result.status.statusCode}")
            val subtitleLoad = pendingSubtitleLoad?.takeIf { it.change.spec === spec }
            if (subtitleLoad != null) {
                lifecycleScope.launch {
                    if (result.status.isSuccess && pending === spec) {
                        spec.playbackSession.confirmReceiverLoadSucceeded()
                        val committed = subtitleLoad.change.commit()
                        if (
                            committed != null &&
                            pendingSubtitleLoad === subtitleLoad &&
                            pending === spec
                        ) {
                            pendingSubtitleLoad = null
                            pending = committed
                            applyTextTrackStyle(remoteClient)
                            syncCastState()
                        } else {
                            restorePendingSubtitleLoad(subtitleLoad, session)
                        }
                    } else {
                        subtitleLoad.change.discard()
                        restorePendingSubtitleLoad(subtitleLoad, session)
                    }
                }
            } else if (result.status.isSuccess && pending === spec) {
                spec.playbackSession.confirmReceiverLoadSucceeded()
                // The MediaInfo-embedded style alone doesn't reach the
                // receiver's renderer; re-assert via the tracks channel once
                // the load lands.
                applyTextTrackStyle(remoteClient)
            } else if (!result.status.isSuccess && pending === spec) {
                lifecycleScope.launch {
                    val replacement = spec.playbackSession.recoverFromLoadFailure(
                        playerPositionSeconds = lastPlayerPosition,
                        message = "Cast load failed (${result.status.statusCode})",
                    )
                    if (replacement != null && pending === spec) {
                        prepareMedia(replacement)
                    } else if (replacement == null && pending === spec) {
                        pending = null
                    }
                }
            }
        }
    }

    private fun applyTextTrackStyle(remoteClient: RemoteMediaClient) {
        remoteClient.setTextTrackStyle(castTextTrackStyle()).setResultCallback { styleResult ->
            Log.i(
                TAG,
                "cast setTextTrackStyle result success=${styleResult.status.isSuccess} " +
                    "code=${styleResult.status.statusCode} msg=${styleResult.status.statusMessage}",
            )
        }
    }

    private fun abandonPendingSubtitleLoad(incoming: CastMediaSpec) {
        val subtitleLoad = pendingSubtitleLoad ?: return
        if (subtitleLoad.change.spec === incoming) return
        pendingSubtitleLoad = null
        if (pending === subtitleLoad.change.spec) {
            pending = subtitleLoad.predecessor
        }
        lifecycleScope.launch { subtitleLoad.change.discard() }
    }

    private fun restorePendingSubtitleLoad(
        subtitleLoad: PendingSubtitleLoad,
        session: CastSession,
    ) {
        if (pendingSubtitleLoad !== subtitleLoad) return
        pendingSubtitleLoad = null
        if (pending !== subtitleLoad.change.spec) return
        publishPendingSpec(subtitleLoad.predecessor)
        if (sessionManager?.currentCastSession === session && session.isConnected) {
            loadPendingMedia(session)
        } else {
            syncCastState()
        }
    }

    /** White text, black outline, no background box — the app's default look. */
    private fun castTextTrackStyle(): TextTrackStyle = TextTrackStyle().apply {
        // GMS gotcha (verified against play-services-cast bytecode):
        // TextTrackStyle.COLOR_UNSPECIFIED == 0 == Color.TRANSPARENT, so a
        // pure-transparent color is treated as "unset", omitted from the
        // payload, and the receiver keeps its opaque black default band.
        // Alpha-1 black is visually transparent but survives serialization.
        val nearTransparent = android.graphics.Color.argb(1, 0, 0, 0)
        foregroundColor = android.graphics.Color.WHITE
        backgroundColor = nearTransparent
        windowColor = nearTransparent
        windowType = TextTrackStyle.WINDOW_TYPE_NONE
        edgeType = TextTrackStyle.EDGE_TYPE_OUTLINE
        edgeColor = android.graphics.Color.BLACK
        // The receiver's default caption typeface is monospaced, which renders
        // punctuation (apostrophes, commas) oddly wide; use a normal
        // proportional face. (Font sentinel is -1, so 0 == SANS_SERIF is safe
        // to send — unlike the color sentinel above.)
        fontGenericFamily = TextTrackStyle.FONT_FAMILY_SANS_SERIF
    }

    private fun attachRemoteListeners(session: CastSession) {
        val remoteClient = session.remoteMediaClient ?: return
        if (listenersAttachedTo === session) return
        detachRemoteListeners()
        remoteClient.registerCallback(remoteCallback)
        remoteClient.addProgressListener(progressListener, 1000L)
        listenersAttachedTo = session
    }

    private fun detachRemoteListeners() {
        val session = listenersAttachedTo ?: return
        session.remoteMediaClient?.let { client ->
            client.unregisterCallback(remoteCallback)
            client.removeProgressListener(progressListener)
        }
        listenersAttachedTo = null
    }

    private fun captureRemotePosition(session: CastSession) {
        val position = session.remoteMediaClient?.approximateStreamPosition?.let { it / 1000.0 }
        if (position != null && position >= 0.0) {
            lastPlayerPosition = position
            lastPosition = pending?.playbackSession?.sourcePositionForPlayer(position) ?: position
        }
    }

    /** Fix 6: last known remote position, so local playback resumes there. */
    fun getLastPosition(): Double = lastPosition

    fun isConnected(): Boolean = sessionManager?.currentCastSession?.isConnected == true

    fun disconnect() {
        DiagnosticsCastLogger.event("cast disconnect requested")
        pendingLive = null
        pendingLiveRouteSwitch = false
        val session = sessionManager?.currentCastSession
        if (session != null) {
            captureRemotePosition(session)
            finalizePending("disconnect_requested")
            sessionManager?.endCurrentSession(true)
        } else {
            finalizePending("disconnect_requested")
        }
        syncCastState()
    }

    /** Seeks the remote receiver. Optimistically updates local state so the
     * scrubber doesn't snap back while the receiver applies the seek. */
    fun seekTo(seconds: Double) {
        if (isCurrentMediaLive()) return
        val remoteClient = sessionManager?.currentCastSession?.remoteMediaClient ?: return
        lastPosition = seconds
        _castState.value = _castState.value.copy(position = seconds)
        val spec = pending
        if (spec == null) {
            seekRemotePlayer(remoteClient, seconds)
            return
        }
        lifecycleScope.launch {
            when (val result = spec.playbackSession.seekToSource(seconds)) {
                is CastSeekResult.Native -> {
                    if (pending !== spec) return@launch
                    lastPlayerPosition = result.playerPositionSeconds
                    seekRemotePlayer(remoteClient, result.playerPositionSeconds)
                }
                is CastSeekResult.Replanned -> {
                    if (pending !== spec) return@launch
                    prepareMedia(result.spec)
                }
                CastSeekResult.Failed -> if (pending === spec) syncCastState()
            }
        }
    }

    fun togglePlayback() {
        val remoteClient = sessionManager?.currentCastSession?.remoteMediaClient ?: return
        val isPlayingNow = remoteClient.playerState == MediaStatus.PLAYER_STATE_PLAYING
        if (isPlayingNow) remoteClient.pause() else remoteClient.play()
        _castState.value = _castState.value.copy(isPlaying = !isPlayingNow)
    }

    /** Applies subtitle intent through protocol v3, then reloads the returned plan. */
    fun selectSubtitleTrack(trackId: Long?) {
        val remoteClient = sessionManager?.currentCastSession?.remoteMediaClient ?: return
        val spec = pending ?: return
        val combinedIndex = trackId?.let { selectedId ->
            spec.subtitles.singleOrNull {
                castReceiverTrackId(it.combinedIndex) == selectedId
            }?.combinedIndex ?: return
        }
        val playerPosition = remoteClient.approximateStreamPosition
            .takeIf { it >= 0 }
            ?.div(1000.0)
            ?: lastPlayerPosition
        _castState.value = _castState.value.copy(activeSubtitleId = trackId)
        lifecycleScope.launch {
            when (
                val result = spec.playbackSession.selectSubtitleTrack(
                    playerPositionSeconds = playerPosition,
                    combinedIndex = combinedIndex,
                )
            ) {
                is CastSubtitleChangeResult.Staged -> {
                    val session = sessionManager?.currentCastSession
                    if (pending !== spec || session == null || !session.isConnected) {
                        result.change.discard()
                        if (pending === spec) syncCastState()
                        return@launch
                    }
                    val subtitleLoad = PendingSubtitleLoad(
                        change = result.change,
                        predecessor = spec.copy(positionSeconds = playerPosition),
                    )
                    pendingSubtitleLoad = subtitleLoad
                    publishPendingSpec(result.change.spec)
                    loadPendingMedia(session)
                }
                CastSubtitleChangeResult.Failed -> if (pending === spec) syncCastState()
            }
        }
    }

    /** Relative seek from the receiver's live position, clamped to the item. */
    fun skipBy(deltaSeconds: Double) {
        if (isCurrentMediaLive()) return
        val remoteClient = sessionManager?.currentCastSession?.remoteMediaClient ?: return
        val playerPosition = remoteClient.approximateStreamPosition
            .takeIf { it > 0 }?.let { it / 1000.0 }
        val current = playerPosition
            ?.let { pending?.playbackSession?.sourcePositionForPlayer(it) ?: it }
            ?: _castState.value.position
        val duration = _castState.value.duration
        var target = current + deltaSeconds
        if (target < 0.0) target = 0.0
        if (duration > 0.0 && target > duration) target = duration
        seekTo(target)
    }

    /**
     * [skipBy] for a notification or lock-screen action, which can arrive in a
     * process the app UI never initialized. Returns false when there is no
     * cast client to seek. Main thread only.
     */
    fun skipFromSystemControl(deltaSeconds: Double): Boolean {
        ensureInitialized()
        if (sessionManager?.currentCastSession?.remoteMediaClient == null) return false
        if (isCurrentMediaLive()) return true
        skipBy(deltaSeconds)
        return true
    }

    private fun isCurrentMediaLive(): Boolean =
        pendingLive != null ||
            sessionManager?.currentCastSession?.remoteMediaClient?.mediaInfo?.streamType ==
                MediaInfo.STREAM_TYPE_LIVE ||
            _castState.value.isLive

    fun refreshRoutes() {
        ensureInitialized()
        syncCastState()
        publishRoutes()
    }

    fun selectRoute(routeId: String) {
        val router = mediaRouter ?: return
        val route = router.routes.firstOrNull { it.id == routeId } ?: return
        route.select()
        syncCastState()
        publishRoutes()
    }

    fun release() {
        pendingLive = null
        pendingLiveRouteSwitch = false
        finalizePending("released")
        detachRemoteListeners()
        mediaRouter?.removeCallback(routeCallback)
        sessionManager?.removeSessionManagerListener(sessionListener, CastSession::class.java)
        initialized = false
        activeScanning = false
    }

    private fun publishRoutes() {
        val router = mediaRouter ?: run {
            _availableRoutes.value = emptyList()
            return
        }
        _availableRoutes.value = router.routes
            .asSequence()
            .filter { it.isEnabled }
            .filter { it.matchesSelector(routeSelector) }
            .filterNot { it.isDefaultOrBluetooth }
            .map { route ->
                SiloCastRoute(
                    id = route.id,
                    name = route.name.toString(),
                    isConnecting = route.isConnecting,
                    isSelected = route.isSelected,
                )
            }
            .sortedBy { it.name.lowercase() }
            .toList()
    }

    private fun syncCastState() {
        val session = sessionManager?.currentCastSession
        val remoteClient = session?.remoteMediaClient
        _castState.value = if (session != null && session.isConnected) {
            val isLive = pendingLive != null ||
                remoteClient?.mediaInfo?.streamType == MediaInfo.STREAM_TYPE_LIVE
            val remoteTitle = remoteClient?.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE)
            val textTracks = remoteClient?.mediaInfo?.mediaTracks.orEmpty()
                .filter { it.type == MediaTrack.TYPE_TEXT }
            val plannedSubtitles = pending?.subtitles
            val subtitleOptions = if (isLive) {
                emptyList()
            } else {
                plannedSubtitles?.map { subtitle ->
                    CastSubtitleOption(castReceiverTrackId(subtitle.combinedIndex), subtitle.label)
                } ?: textTracks.mapIndexed { index, track ->
                    CastSubtitleOption(
                        id = track.id,
                        label = track.name?.takeIf { it.isNotBlank() }
                            ?: track.language?.takeIf { it.isNotBlank() }
                            ?: context.getString(CommonR.string.player_tracks_subtitleNumbered, index + 1),
                    )
                }
            }
            val activeIds = remoteClient?.mediaStatus?.activeTrackIds
            SiloCastState(
                isConnected = true,
                deviceName = session.castDevice?.friendlyName,
                isPlaying = remoteClient?.playerState == MediaStatus.PLAYER_STATE_PLAYING,
                isPlaybackActive = remoteClient?.playerState in ACTIVE_PLAYER_STATES,
                position = if (isLive) {
                    0.0
                } else {
                    remoteClient?.approximateStreamPosition
                        ?.div(1000.0)
                        ?.let { player -> pending?.playbackSession?.sourcePositionForPlayer(player) ?: player }
                        ?: lastPosition
                },
                duration = if (isLive) {
                    0.0
                } else {
                    remoteClient?.mediaInfo?.streamDuration
                        ?.takeIf { it > 0 }
                        ?.div(1000.0)
                        ?.let { player -> pending?.playbackSession?.sourceDurationSeconds() ?: player }
                        ?: _castState.value.duration
                },
                title = pending?.title
                    ?: pendingLive?.title
                    ?: remoteTitle?.takeIf { it.isNotBlank() }
                    ?: _castState.value.title,
                // Preserve the staged file id: rebuilding without it re-arms
                // the player's auto-stage effect on every SDK callback, which
                // cancels in-flight prepares (LaunchedEffect restart), orphans
                // their server sessions, and burns the start rate limit.
                fileId = if (isLive) null else (pending?.fileId ?: _castState.value.fileId),
                subtitleOptions = subtitleOptions,
                activeSubtitleId = if (isLive) {
                    null
                } else if (plannedSubtitles != null) {
                    plannedSubtitles
                        .firstOrNull { it.selected }
                        ?.let { castReceiverTrackId(it.combinedIndex) }
                } else {
                    subtitleOptions
                        .firstOrNull { option -> activeIds?.contains(option.id) == true }
                        ?.id
                },
                isLive = isLive,
            )
        } else {
            _castState.value.copy(
                isConnected = false,
                deviceName = null,
                isPlaying = false,
                isPlaybackActive = false,
                isLive = pendingLive != null,
            )
        }
    }

    private fun seekRemotePlayer(remoteClient: RemoteMediaClient, playerSeconds: Double) {
        remoteClient.seek(
            MediaSeekOptions.Builder()
                .setPosition((playerSeconds * 1000).toLong())
                .build(),
        )
    }

    private fun finalizePending(event: String) {
        val spec = pending ?: return
        progressReportJob?.cancel()
        progressReportJob = null
        pendingSubtitleLoad = null
        pending = null
        finalizeSpec(spec, event)
    }

    private fun finalizeSpec(spec: CastMediaSpec, event: String) {
        val paused = listenersAttachedTo?.remoteMediaClient?.playerState !=
            MediaStatus.PLAYER_STATE_PLAYING
        lifecycleScope.launch {
            spec.playbackSession.stop(
                playerPositionSeconds = lastPlayerPosition,
                isPaused = paused,
                reason = event,
            )
        }
    }

    private companion object {
        private const val TAG = "SiloCastSessionMgr"
        private const val SERVER_PROGRESS_INTERVAL_MS = 10_000L
        private val ACTIVE_PLAYER_STATES = setOf(
            MediaStatus.PLAYER_STATE_PLAYING,
            MediaStatus.PLAYER_STATE_BUFFERING,
            MediaStatus.PLAYER_STATE_LOADING,
        )
    }
}
