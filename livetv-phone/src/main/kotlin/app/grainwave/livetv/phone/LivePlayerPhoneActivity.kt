// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.withStarted
import androidx.media3.common.Player
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.phone.ui.LiveTvPhoneTheme
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.recordings.RecordingsSource
import app.grainwave.livetv.recordings.toPlayTarget
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.zap.ChannelNavigator
import app.grainwave.livetv.zap.ChannelZapDebouncer
import app.grainwave.livetv.zap.LastChannelTracker
import app.grainwave.livetv.zap.PipActionMapper
import app.grainwave.livetv.zap.RepositoryZapChannelSource
import app.grainwave.livetv.zap.ZapDirection
import app.grainwave.livetv.zap.ZapScheduler
import app.grainwave.livetv.zap.ZapTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private const val PLAYER_NOW_TICK_MS: Long = 30_000L

/**
 * The player's rule for restricted profiles: [begin] only once [gate] allows the active profile, then
 * [deny] as soon as it no longer does. [deny] runs exactly once.
 *
 * An allowed viewer who is offline or whose profile is being re-read keeps the answer already known,
 * so neither ends playback.
 */
internal suspend fun playWhileAllowed(
    gate: LiveTvProfileGate,
    begin: suspend () -> Unit,
    deny: () -> Unit,
) {
    if (gate.isAllowedNow() || gate.allows()) {
        begin()
        gate.awaitDenied()
    }
    deny()
}

/**
 * Fullscreen landscape phone live player with Picture-in-Picture support.
 *
 * Owns one [LivePlayerController] (Koin `factory`) and releases it exactly once when PiP closes
 * or the activity is destroyed.
 *
 * Nothing is shown or played until the active profile is known to be allowed, and the activity closes
 * itself, in PiP and in the background too, as soon as it is not (see [playWhileAllowed]).
 */
class LivePlayerPhoneActivity : ComponentActivity(), KoinComponent {
    private val controller: LivePlayerController by inject()
    private val channelSource: GuideChannelSource by inject()
    private val guideWindowCache: GuideWindowCache by inject()
    private val lastChannels: LastChannelTracker by inject()
    private val zapScheduler: ZapScheduler by inject()
    private val recordingsSource: RecordingsSource by inject()
    private val preferences: LiveTvPreferences by inject()
    private val profileGate: LiveTvProfileGate by inject()
    private val liveCastUi: LiveCastUi? by lazy { getKoin().getOrNull<LiveCastUi>() }

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val composeScope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    private val recomposer = Recomposer(AndroidUiDispatcher.Main)

    private var currentGroupId: String = ChannelGroupIds.ALL
    private var focusChannelId: String? = null
    private var focusChannelName: String = ""
    private var stoppedLiveChannel: LiveChannel? = null
    private var isActivityStarted: Boolean = false
    private var isActivityResumed: Boolean = false
    private var released: Boolean = false

    // False until the profile gate allows playback; until then the player is not even created.
    private var begun: Boolean = false
    private var restoredState: Bundle? = null

    private var inPipMode by mutableStateOf(false)
    private var pipAllowed by mutableStateOf(false)
    private var previewChannel by mutableStateOf<LiveChannel?>(null)
    private var channels by mutableStateOf<List<LiveChannelEntity>>(emptyList())

    /** Every cached channel, sports-only ones included: where the playing channel's row is looked up. */
    private var allChannels by mutableStateOf<List<LiveChannelEntity>>(emptyList())
    private var programmesByChannel by mutableStateOf<Map<Int, List<GuideProgrammeDto>>>(emptyMap())
    private var nowUtcMs by mutableLongStateOf(System.currentTimeMillis())

    private val screenOnPlayerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateKeepScreenOn()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateKeepScreenOn()
        }
    }

    private val zapSource = RepositoryZapChannelSource(channelSource) { currentGroupId }
    private val debouncer by lazy {
        ChannelZapDebouncer(scope = activityScope, scheduler = zapScheduler) { target ->
            target.toLiveChannel()?.let { channel ->
                previewChannel = null
                tuneChannel(channel)
            }
        }
    }
    private val navigator by lazy {
        ChannelNavigator(source = zapSource, debouncer = debouncer)
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action
            if (isRecordingMode() &&
                (action == PipActionMapper.ACTION_CHANNEL_UP || action == PipActionMapper.ACTION_CHANNEL_DOWN)
            ) {
                return
            }
            PipActionMapper.dispatch(
                action = action,
                navigator = navigator,
                currentChannelId = focusChannelId ?: activeChannelId(),
                onZapPreview = { target ->
                    focusChannelId = target.channelId
                    focusChannelName = target.name
                    previewChannel = target.toLiveChannel()
                },
                onClose = { releaseAndFinish() },
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredState = savedInstanceState
        if (profileGate.isAllowedNow()) begin()
        activityScope.launch {
            playWhileAllowed(
                gate = profileGate,
                begin = {
                    // An answer that arrives in the background waits, so no stream opens behind the user.
                    withStarted { if (profileGate.isAllowedNow()) begin() }
                },
                deny = ::releaseAndFinish,
            )
        }
    }

    private fun begin() {
        if (begun || released) return
        begun = true
        val savedInstanceState = restoredState
        restoredState = null
        pipAllowed = supportsLivePip() && isLivePipAllowed()
        registerPipReceiver()
        controller.player?.addListener(screenOnPlayerListener)

        composeScope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composeView = ComposeView(this).apply {
            setParentCompositionContext(recomposer)
            setContent {
                val playerState by controller.state.collectAsState()
                val recordingPlayback by controller.recording.collectAsState()
                val audioTracks by controller.audioTracks.collectAsState()
                val isAutoAudio by controller.isAutoAudio.collectAsState()
                val textTracks by controller.textTracks.collectAsState()
                val aspectMode by preferences.liveAspectMode.collectAsState(
                    initial = preferences.current.liveAspectMode,
                )
                LiveTvPhoneTheme {
                    val recording = recordingPlayback
                    if (recording != null) {
                        PhoneRecordingPlayer(
                            player = controller.player,
                            recording = recording,
                            inPipMode = inPipMode,
                            onSeek = controller::seekBy,
                            onTogglePlayback = controller::togglePlayback,
                            onClose = ::releaseAndFinish,
                        )
                    } else {
                    PhoneLivePlayerScreen(
                        player = controller.player,
                        state = playerState,
                        previewChannel = previewChannel,
                        channels = channels,
                        allChannels = allChannels,
                        programmesByChannel = programmesByChannel,
                        nowUtcMs = nowUtcMs,
                        inPipMode = inPipMode,
                        pipSupported = pipAllowed,
                        onZap = ::zap,
                        onSelectChannel = { entity ->
                            entity.toLiveChannel()?.let { channel ->
                                navigator.cancel()
                                previewChannel = null
                                tuneChannel(channel)
                            }
                        },
                        onRetry = {
                            (playerState as? LiveState.Error)?.channel?.let { failed ->
                                tuneChannel(failed)
                            }
                        },
                        onEnterPip = {
                            enterLivePipMode(this@LivePlayerPhoneActivity, isRecording = isRecordingMode())
                        },
                        onClose = ::releaseAndFinish,
                        audioTracks = audioTracks,
                        isAutoAudio = isAutoAudio,
                        onSelectAudioTrack = controller::selectAudioTrack,
                        onSelectAutoAudio = controller::selectAutoAudio,
                        textTracks = textTracks,
                        onSelectTextTrack = controller::selectTextTrack,
                        onSubtitlesOff = controller::subtitlesOff,
                        aspectMode = aspectMode,
                        onSelectAspectMode = { mode ->
                            activityScope.launch { preferences.setLiveAspectMode(mode) }
                        },
                        liveCastUi = liveCastUi,
                        castHandoff = castHandoff,
                    )
                    }
                }
            }
        }
        setContentView(composeView)
        applyImmersiveFullscreen()

        observeRepository()
        observePlayerState()
        startClockTick()
        handleLaunchIntent(intent, savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        isActivityStarted = true
        val channelToResume = stoppedLiveChannel
        if (channelToResume != null && !released && !inPipMode && !isInPictureInPictureMode && !isRecordingMode()) {
            stoppedLiveChannel = null
            tuneChannel(channelToResume)
        }
        updateKeepScreenOn()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        pipAllowed = supportsLivePip() && isLivePipAllowed()
        updateKeepScreenOn()
    }

    override fun onPause() {
        isActivityResumed = false
        updateKeepScreenOn()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!begun) {
            restoredState?.let { outState.putAll(it) }
            return
        }
        if (!isRecordingMode()) {
            val savedId = focusChannelId ?: stoppedLiveChannel?.id?.toString() ?: activeChannelId()
            if (!savedId.isNullOrBlank()) {
                outState.putString(STATE_FOCUS_CHANNEL_ID, savedId)
                outState.putString(
                    STATE_CHANNEL_NAME,
                    focusChannelName.ifBlank { stoppedLiveChannel?.name.orEmpty() },
                )
            }
            outState.putString(STATE_GROUP_ID, currentGroupId)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!begun) {
            // begin() reads the newest Intent; the saved channel belonged to the one it replaces.
            restoredState = null
            return
        }
        handleLaunchIntent(intent, savedInstanceState = null)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (begun && !released && !inPipMode && !isInPictureInPictureMode && canAutoEnterPip()) {
            enterLivePipMode(this, isRecording = isRecordingMode())
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode = isInPictureInPictureMode
        if (!isInPictureInPictureMode) {
            applyImmersiveFullscreen()
        }
        updateKeepScreenOn()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !inPipMode) {
            applyImmersiveFullscreen()
        }
    }

    override fun onStop() {
        isActivityStarted = false
        updateKeepScreenOn()
        super.onStop()
        if (inPipMode || isInPictureInPictureMode || isFinishing) {
            releasePlayerOnce()
            if (!isFinishing) {
                finish()
            }
            return
        }
        if (released || !begun) return
        navigator.cancel()
        if (isRecordingMode()) {
            controller.player?.pause()
        } else {
            val liveState = controller.state.value
            val activeChannel = if (liveState is LiveState.Error || liveState is LiveState.Idle) {
                null
            } else {
                previewChannel ?: liveState.liveChannel()
            }
            stoppedLiveChannel = activeChannel
            previewChannel = null
            controller.stop()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipReceiver) }
        releasePlayerOnce()
        recomposer.cancel()
        composeScope.cancel()
        activityScope.cancel()
        super.onDestroy()
    }

    private fun handleLaunchIntent(
        launchIntent: Intent?,
        savedInstanceState: Bundle? = null,
    ) {
        stoppedLiveChannel = null
        val recordingUrl = launchIntent?.getStringExtra(EXTRA_RECORDING_URL)?.takeIf { it.isNotBlank() }
        if (recordingUrl != null) {
            focusChannelId = null
            focusChannelName = ""
            val recordingId = launchIntent?.getStringExtra(EXTRA_RECORDING_ID)?.takeIf { it.isNotBlank() }
            val expiresAtMs = launchIntent
                ?.getLongExtra(EXTRA_RECORDING_EXPIRES_AT_MS, NO_EXPIRES_AT_MS)
                ?.takeIf { it != NO_EXPIRES_AT_MS }
            controller.playRecording(
                title = launchIntent?.getStringExtra(EXTRA_RECORDING_TITLE).orEmpty(),
                url = recordingUrl,
                hls = launchIntent?.getBooleanExtra(EXTRA_RECORDING_HLS, false) == true,
                expiresAtMs = expiresAtMs,
                refresh = recordingId?.let { id ->
                    suspend {
                        when (val result = recordingsSource.play(id)) {
                            is GatewayResult.Success -> result.data.toPlayTarget()
                            else -> null
                        }
                    }
                },
            )
            return
        }
        currentGroupId = savedInstanceState?.getString(STATE_GROUP_ID)
            ?.takeIf { it.isNotBlank() }
            ?: launchIntent?.getStringExtra(EXTRA_GROUP_ID)
                ?.takeIf { it.isNotBlank() }
            ?: ChannelGroupIds.ALL
        val restoredChannelId = savedInstanceState?.getString(STATE_FOCUS_CHANNEL_ID)?.toIntOrNull()
        if (restoredChannelId != null) {
            val restoredChannelName = savedInstanceState.getString(STATE_CHANNEL_NAME).orEmpty()
            tuneChannel(LiveChannel(id = restoredChannelId, name = restoredChannelName))
            return
        }
        val channelId = launchIntent?.getIntExtra(EXTRA_CHANNEL_ID, NO_CHANNEL_ID) ?: NO_CHANNEL_ID
        val channelName = launchIntent?.getStringExtra(EXTRA_CHANNEL_NAME).orEmpty()
        if (channelId != NO_CHANNEL_ID) {
            tuneChannel(LiveChannel(id = channelId, name = channelName))
        } else {
            activityScope.launch {
                val first = lowestNumberedChannel() ?: return@launch
                tuneChannel(first)
            }
        }
    }

    private fun tuneChannel(channel: LiveChannel) {
        if (released) return
        focusChannelId = channel.id.toString()
        focusChannelName = channel.name
        controller.tune(channel)
    }

    private fun zap(direction: ZapDirection) {
        if (released) return
        val target = navigator.zap(direction, focusChannelId ?: activeChannelId()) ?: return
        focusChannelId = target.channelId
        focusChannelName = target.name
        previewChannel = target.toLiveChannel()
    }

    private fun observeRepository() {
        activityScope.launch {
            channelSource.onGuideFirstPaint()
        }
        activityScope.launch {
            channelSource.state.collect { snapshot ->
                channels = channelSource.channelsForGroup(currentGroupId).ifEmpty { snapshot.guideChannels }
                allChannels = snapshot.channels
                refreshNowNextProgrammes()
            }
        }
    }

    private fun observePlayerState() {
        activityScope.launch {
            controller.state.collect { state ->
                val channel = state.liveChannel()
                if (channel != null && state !is LiveState.Error) {
                    lastChannels.record(channel.id.toString())
                }
                updateKeepScreenOn()
            }
        }
        activityScope.launch {
            controller.recording.collect { recording ->
                updateLivePipParams(this@LivePlayerPhoneActivity, isRecording = recording != null)
                updateKeepScreenOn()
            }
        }
    }

    private fun startClockTick() {
        activityScope.launch {
            while (isActive) {
                nowUtcMs = System.currentTimeMillis()
                refreshNowNextProgrammes()
                delay(PLAYER_NOW_TICK_MS)
            }
        }
    }

    private fun refreshNowNextProgrammes() {
        val ids = channels.mapNotNull { it.channelId.toIntOrNull() }
        if (ids.isEmpty()) return
        val entry = guideWindowCache.get(GuideWindowCache.Key.at(nowUtcMs, ids))
            ?: guideWindowCache.peek(GuideWindowCache.Key.at(nowUtcMs, ids))
        if (entry != null) {
            programmesByChannel = entry.programmesByChannelId
        }
    }

    private suspend fun lowestNumberedChannel(): LiveChannel? {
        var snapshot = channelSource.state.first()
        if (snapshot.channels.isEmpty()) {
            channelSource.refresh()
            snapshot = channelSource.state.first()
        }
        val entity = snapshot.guideChannels.filter { it.number != null }.minByOrNull { it.number!! }
            ?: snapshot.guideChannels.firstOrNull()
        return entity?.toLiveChannel()
    }

    private fun registerPipReceiver() {
        val filter = IntentFilter().apply {
            addAction(PipActionMapper.ACTION_CHANNEL_UP)
            addAction(PipActionMapper.ACTION_CHANNEL_DOWN)
            addAction(PipActionMapper.ACTION_CLOSE)
        }
        ContextCompat.registerReceiver(
            this,
            pipReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun applyImmersiveFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    // Casting replaces the local stream. The local stream is closed before the cast stream is
    // requested, so one viewer never holds two slots; a failed cast tunes the channel again.
    private val castHandoff = LiveCastHandoff(
        beforeStream = {
            handoffChannel = controller.state.value.liveChannel()
            // Keeps the picker's channel while the player is idle, or the picker would close and cancel the cast.
            previewChannel = handoffChannel
            navigator.cancel()
            controller.stop()
            delay(CAST_HANDOFF_SETTLE_MS)
        },
        onStarted = { releaseAndFinish() },
        onFailed = {
            previewChannel = null
            handoffChannel?.let { tuneChannel(it) }
        },
    )
    private var handoffChannel: LiveChannel? = null

    private fun isRecordingMode(): Boolean = controller.recording.value != null

    private fun canAutoEnterPip(): Boolean {
        val recording = controller.recording.value
        if (recording != null) {
            if (recording.failed || recording.ended) return false
            val player = controller.player ?: return false
            return player.isPlaying ||
                (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING)
        }
        val state = controller.state.value
        return state !is LiveState.Idle && state !is LiveState.Error
    }

    private fun isPlaybackActiveForScreenOn(): Boolean {
        val player = controller.player ?: return false
        if (!player.isPlaying) return false
        val recording = controller.recording.value
        return if (recording != null) {
            !recording.failed && !recording.ended
        } else {
            controller.state.value is LiveState.Playing
        }
    }

    private fun updateKeepScreenOn() {
        val shouldKeepOn = begun &&
            !released &&
            isActivityStarted &&
            isActivityResumed &&
            !inPipMode &&
            !isInPictureInPictureMode &&
            isPlaybackActiveForScreenOn()
        if (shouldKeepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun activeChannelId(): String? = controller.state.value.liveChannel()?.id?.toString()

    private fun releaseAndFinish() {
        releasePlayerOnce()
        finish()
    }

    private fun releasePlayerOnce() {
        if (released) return
        released = true
        stoppedLiveChannel = null
        if (!begun) return
        navigator.cancel()
        controller.player?.removeListener(screenOnPlayerListener)
        controller.release()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        const val EXTRA_CHANNEL_ID: String = "app.grainwave.livetv.phone.EXTRA_CHANNEL_ID"
        const val EXTRA_CHANNEL_NAME: String = "app.grainwave.livetv.phone.EXTRA_CHANNEL_NAME"
        const val EXTRA_GROUP_ID: String = "app.grainwave.livetv.phone.EXTRA_GROUP_ID"
        private const val STATE_FOCUS_CHANNEL_ID: String = "app.grainwave.livetv.phone.STATE_FOCUS_CHANNEL_ID"
        private const val STATE_CHANNEL_NAME: String = "app.grainwave.livetv.phone.STATE_CHANNEL_NAME"
        private const val STATE_GROUP_ID: String = "app.grainwave.livetv.phone.STATE_GROUP_ID"
        private const val NO_CHANNEL_ID: Int = -1
        private const val CAST_HANDOFF_SETTLE_MS: Long = 400L

        const val EXTRA_RECORDING_TITLE: String = "app.grainwave.livetv.phone.EXTRA_RECORDING_TITLE"
        const val EXTRA_RECORDING_URL: String = "app.grainwave.livetv.phone.EXTRA_RECORDING_URL"
        const val EXTRA_RECORDING_HLS: String = "app.grainwave.livetv.phone.EXTRA_RECORDING_HLS"
        const val EXTRA_RECORDING_ID: String = "app.grainwave.livetv.phone.EXTRA_RECORDING_ID"
        const val EXTRA_RECORDING_EXPIRES_AT_MS: String = "app.grainwave.livetv.phone.EXTRA_RECORDING_EXPIRES_AT_MS"
        private const val NO_EXPIRES_AT_MS: Long = Long.MIN_VALUE

        /** Builds an [Intent] that plays the recording at [url] (a signed relay URL) in this player. */
        fun recordingIntent(
            context: Context,
            title: String,
            url: String,
            hls: Boolean,
            recordingId: String? = null,
            expiresAtMs: Long? = null,
        ): Intent = Intent(context, LivePlayerPhoneActivity::class.java)
            .putExtra(EXTRA_RECORDING_TITLE, title)
            .putExtra(EXTRA_RECORDING_URL, url)
            .putExtra(EXTRA_RECORDING_HLS, hls)
            .apply {
                if (!recordingId.isNullOrBlank()) putExtra(EXTRA_RECORDING_ID, recordingId)
                if (expiresAtMs != null) putExtra(EXTRA_RECORDING_EXPIRES_AT_MS, expiresAtMs)
            }

        /** Builds an [Intent] that opens [LivePlayerPhoneActivity] tuned to [channelId]. */
        fun intent(
            context: Context,
            channelId: Int,
            channelName: String = "",
            groupId: String = ChannelGroupIds.ALL,
        ): Intent = Intent(context, LivePlayerPhoneActivity::class.java)
            .putExtra(EXTRA_CHANNEL_ID, channelId)
            .putExtra(EXTRA_CHANNEL_NAME, channelName)
            .putExtra(EXTRA_GROUP_ID, groupId)
    }
}

private fun LiveState.liveChannel(): LiveChannel? = when (this) {
    LiveState.Idle -> null
    is LiveState.Tuning -> channel
    is LiveState.Playing -> channel
    is LiveState.Retrying -> channel
    is LiveState.Error -> channel
}

private fun LiveChannelEntity.toLiveChannel(): LiveChannel? =
    channelId.toIntOrNull()?.let { id -> LiveChannel(id = id, name = name) }

private fun ZapTarget.toLiveChannel(): LiveChannel? =
    channelId.toIntOrNull()?.let { id -> LiveChannel(id = id, name = name) }
