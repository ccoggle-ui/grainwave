// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(UnstableApi::class)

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
import androidx.media3.common.util.UnstableApi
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
 * Fullscreen landscape phone live player with Picture-in-Picture support.
 *
 * Owns one [LivePlayerController] (Koin `factory`) and releases it exactly once when PiP closes
 * or the activity is destroyed.
 */
class LivePlayerPhoneActivity : ComponentActivity(), KoinComponent {
    private val controller: LivePlayerController by inject()
    private val channelSource: GuideChannelSource by inject()
    private val guideWindowCache: GuideWindowCache by inject()
    private val lastChannels: LastChannelTracker by inject()
    private val zapScheduler: ZapScheduler by inject()
    private val recordingsSource: RecordingsSource by inject()
    private val preferences: LiveTvPreferences by inject()
    private val liveCastUi: LiveCastUi? by lazy { getKoin().getOrNull<LiveCastUi>() }

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val composeScope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    private val recomposer = Recomposer(AndroidUiDispatcher.Main)

    private var currentGroupId: String = ChannelGroupIds.ALL
    private var focusChannelId: String? = null
    private var released: Boolean = false

    private var inPipMode by mutableStateOf(false)
    private var previewChannel by mutableStateOf<LiveChannel?>(null)
    private var channels by mutableStateOf<List<LiveChannelEntity>>(emptyList())
    private var programmesByChannel by mutableStateOf<Map<Int, List<GuideProgrammeDto>>>(emptyMap())
    private var nowUtcMs by mutableLongStateOf(System.currentTimeMillis())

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
            PipActionMapper.dispatch(
                action = intent?.action,
                navigator = navigator,
                currentChannelId = focusChannelId ?: activeChannelId(),
                onZapPreview = { target ->
                    focusChannelId = target.channelId
                    previewChannel = target.toLiveChannel()
                },
                onClose = { releaseAndFinish() },
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        registerPipReceiver()
        updateLivePipParams(this)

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
                        programmesByChannel = programmesByChannel,
                        nowUtcMs = nowUtcMs,
                        inPipMode = inPipMode,
                        pipSupported = supportsLivePip(),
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
                        onEnterPip = { enterLivePipMode(this@LivePlayerPhoneActivity) },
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
        handleLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!released && !isInPictureInPictureMode) {
            enterLivePipMode(this)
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
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !inPipMode) {
            applyImmersiveFullscreen()
        }
    }

    override fun onStop() {
        super.onStop()
        if (inPipMode || isFinishing) {
            releasePlayerOnce()
            if (!isFinishing) {
                finish()
            }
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

    private fun handleLaunchIntent(launchIntent: Intent?) {
        val recordingUrl = launchIntent?.getStringExtra(EXTRA_RECORDING_URL)?.takeIf { it.isNotBlank() }
        if (recordingUrl != null) {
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
        currentGroupId = launchIntent?.getStringExtra(EXTRA_GROUP_ID)
            ?.takeIf { it.isNotBlank() }
            ?: ChannelGroupIds.ALL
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
        controller.tune(channel)
    }

    private fun zap(direction: ZapDirection) {
        if (released) return
        val target = navigator.zap(direction, focusChannelId ?: activeChannelId()) ?: return
        focusChannelId = target.channelId
        previewChannel = target.toLiveChannel()
    }

    private fun observeRepository() {
        activityScope.launch {
            channelSource.onGuideFirstPaint()
        }
        activityScope.launch {
            channelSource.state.collect { snapshot ->
                channels = channelSource.channelsForGroup(currentGroupId).ifEmpty { snapshot.channels }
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
        val entity = snapshot.channels.filter { it.number != null }.minByOrNull { it.number!! }
            ?: snapshot.channels.firstOrNull()
        return entity?.toLiveChannel()
    }

    private fun registerPipReceiver() {
        val filter = IntentFilter().apply {
            addAction(PipActionMapper.ACTION_CHANNEL_UP)
            addAction(PipActionMapper.ACTION_CHANNEL_DOWN)
            addAction(PipActionMapper.ACTION_CLOSE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(pipReceiver, filter)
        }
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

    private fun activeChannelId(): String? = controller.state.value.liveChannel()?.id?.toString()

    private fun releaseAndFinish() {
        releasePlayerOnce()
        finish()
    }

    private fun releasePlayerOnce() {
        if (released) return
        released = true
        navigator.cancel()
        controller.release()
    }

    companion object {
        const val EXTRA_CHANNEL_ID: String = "app.grainwave.livetv.phone.EXTRA_CHANNEL_ID"
        const val EXTRA_CHANNEL_NAME: String = "app.grainwave.livetv.phone.EXTRA_CHANNEL_NAME"
        const val EXTRA_GROUP_ID: String = "app.grainwave.livetv.phone.EXTRA_GROUP_ID"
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
