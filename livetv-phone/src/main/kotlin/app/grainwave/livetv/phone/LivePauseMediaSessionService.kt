// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.phone

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Non-exported phone [MediaSessionService] that publishes a media session and notification while
 * live TV timeshift is active (`Switching`, `Paused`, or `BehindLive`).
 *
 * Uses its own session id, notification id, and notification channel so it coexists with both
 * `SiloPlaybackService` (default session / notification id 1001) and `SiloCastMediaSessionService`
 * (`silocast-remote` / notification id 1002).
 *
 * It stays in the foreground for the whole pause (see [onUpdateNotificationAsync]), because Android
 * stops an ordinary service about a minute after its app leaves the screen. Newer Android versions
 * take a media service out of the foreground after 10 minutes of pause regardless; the activity also
 * binds to the service, which keeps it and its notification for as long as the process lives.
 */
@UnstableApi
class LivePauseMediaSessionService : MediaSessionService() {
    private lateinit var scope: CoroutineScope
    private var bridgeJob: Job? = null
    private var mediaSession: MediaSession? = null
    private var forwardingPlayer: LivePauseForwardingPlayer? = null
    private var activeHandle: LivePauseSessionHandle? = null
    private var servedToken: Long? = null
    private val releaseForActivity: () -> Unit = { teardownSessionAndStop() }

    /** False once Android has refused the foreground, until the viewer or the activity asks again. */
    private var holdForeground: Boolean = true

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setNotificationId(NOTIFICATION_ID)
                .setChannelId(CHANNEL_ID)
                .setChannelName(R.string.livetv_phone_media_channel_name)
                .build(),
        )
        setListener(
            object : Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    Log.w(TAG, "Foreground service start refused while updating live-pause notification")
                    if (holdForeground) {
                        // Show the update as an ordinary notification instead.
                        holdForeground = false
                        triggerNotificationUpdate()
                    }
                }
            },
        )
        LivePauseMediaBridge.registerService(releaseForActivity)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        bridgeJob = scope.launch {
            LivePauseMediaBridge.active.collectLatest { handle ->
                if (handle == null) {
                    teardownSessionAndStop()
                    return@collectLatest
                }
                bindHandle(handle)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /**
     * Media3 leaves the foreground on pause, and its own grace period
     * ([setForegroundServiceTimeoutMs]) starts only after playback and ends after 10 minutes at most.
     * This session begins paused and can stay so for 35 minutes, so it asks for the foreground itself.
     */
    override fun onUpdateNotificationAsync(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ): ListenableFuture<Void?> = super.onUpdateNotificationAsync(
        session,
        startInForegroundRequired || (holdForeground && session === mediaSession),
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val handle = LivePauseMediaBridge.active.value
        if (handle == null || !handle.controller.timeshift.value.shouldPublishMediaSession()) {
            teardownSessionAndStop()
        } else if (intent?.action != null) {
            // From the visible activity or a notification button, which both may enter the foreground,
            // and the button's start requires it. Media3's own start intent has no action.
            holdForeground = true
            triggerNotificationUpdate()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away from Recents always ends paused live TV and clears the notification.
        val handle = activeHandle ?: LivePauseMediaBridge.active.value
        LivePauseMediaBridge.clear()
        releaseSession()
        handle?.controller?.stop()
        handle?.onPlaybackEnded?.invoke()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        bridgeJob?.cancel()
        bridgeJob = null
        scope.cancel()
        releaseSession()
        LivePauseMediaBridge.unregisterService(releaseForActivity, servedToken)
        super.onDestroy()
    }

    private suspend fun bindHandle(handle: LivePauseSessionHandle) {
        servedToken = handle.token
        val rawPlayer = handle.controller.player
        if (rawPlayer == null || !handle.controller.timeshift.value.shouldPublishMediaSession()) {
            teardownSessionAndStop()
            return
        }
        attachSession(handle, rawPlayer)
        coroutineScope {
            launch {
                handle.metadata.collect { metadata ->
                    forwardingPlayer?.updateMetadata(metadata)
                }
            }
            launch {
                handle.controller.timeshift.collect { timeshift ->
                    if (!timeshift.shouldPublishMediaSession()) {
                        teardownSessionAndStop()
                    } else {
                        forwardingPlayer?.onTimeshiftChanged()
                    }
                }
            }
        }
    }

    private fun attachSession(
        handle: LivePauseSessionHandle,
        rawPlayer: Player,
    ) {
        releaseSession()
        val wrapped = LivePauseForwardingPlayer(
            player = rawPlayer,
            controller = handle.controller,
            initialMetadata = handle.metadata.value,
            fallbackTitle = getString(R.string.livetv_phone_media_default_title),
            onStopped = handle.onPlaybackEnded,
        )
        val tapIntent = Intent(this, LivePlayerPhoneActivity::class.java).apply {
            putExtra(LivePlayerPhoneActivity.EXTRA_RETURN_TO_EXISTING, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            SESSION_ACTIVITY_REQUEST_CODE,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val session = MediaSession.Builder(this, wrapped)
            .setId(SESSION_ID)
            .setSessionActivity(sessionActivity)
            .build()
        activeHandle = handle
        forwardingPlayer = wrapped
        mediaSession = session
        addSession(session)
    }

    private fun releaseSession() {
        val session = mediaSession
        mediaSession = null
        if (session != null) {
            runCatching { removeSession(session) }
            runCatching { session.release() }
        }
        forwardingPlayer?.clearListeners()
        forwardingPlayer = null
        activeHandle = null
    }

    private fun teardownSessionAndStop() {
        releaseSession()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        // stopForeground() leaves it in place once the system has taken the service out of the foreground.
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    companion object {
        /** Start action of the visible activity: show the controls, in the foreground again if need be. */
        internal const val ACTION_SHOW: String = "app.grainwave.livetv.phone.LIVE_PAUSE_SHOW"

        private const val TAG: String = "LivePauseMediaService"
        private const val SESSION_ID: String = "grainwave-live-pause"

        /** Distinct from SiloPlaybackService (1001) and SiloCastMediaSessionService (1002). */
        private const val NOTIFICATION_ID: Int = 1003
        private const val CHANNEL_ID: String = "livetv_pause_playback"
        private const val SESSION_ACTIVITY_REQUEST_CODE: Int = 1003
    }
}
