// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.phone

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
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
import androidx.media3.ui.PlayerView
import app.grainwave.audiofx.AudioFxSettings
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.GuideWindowLoad
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.phone.ui.LiveTvPhoneTheme
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.recordings.RecordingsSource
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.recordings.toPlayTarget
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.sleep.LiveSleepTimer
import app.grainwave.livetv.sleep.LiveSleepTimerEvent
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.zap.ChannelNavigator
import app.grainwave.livetv.zap.ChannelZapDebouncer
import app.grainwave.livetv.zap.LastChannelTracker
import app.grainwave.livetv.zap.PipActionMapper
import app.grainwave.livetv.zap.RepositoryZapChannelSource
import app.grainwave.livetv.zap.ZapDirection
import app.grainwave.livetv.zap.ZapScheduler
import app.grainwave.livetv.zap.ZapTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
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
    private val recordings: RecordingsViewModel by inject()
    private val guideWindowLoader: GuideWindowLoader by inject()
    private val availabilityHolder: LiveTvAvailabilityHolder by inject()
    private val sessionProvider: SiloSessionProvider by inject()
    private val recordingsRefresh = RecordingsRefreshPolicy()
    private val preferences: LiveTvPreferences by inject()
    private val profileGate: LiveTvProfileGate by inject()
    private val sleepTimer: LiveSleepTimer by inject()
    private val audioFxSettings: AudioFxSettings by inject()
    private val liveCastUi: LiveCastUi? by lazy { getKoin().getOrNull<LiveCastUi>() }
    private val otherVideo: LiveTvOtherVideo? by lazy { getKoin().getOrNull<LiveTvOtherVideo>() }

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val composeScope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    private val recomposer = Recomposer(AndroidUiDispatcher.Main)

    private var currentGroupId: String = ChannelGroupIds.ALL
    private var focusChannelId: String? = null
    private var focusChannelName: String = ""
    private var stoppedLiveChannel: LiveChannel? = null
    private var keptPauseAcrossStop: Boolean = false

    private var isActivityStarted: Boolean = false
    private var isActivityResumed: Boolean = false
    private var released: Boolean = false
    private var sourceCanRecord: Boolean = false

    private var rootComposeView: ComposeView? = null
    private val mediaMetadata = MutableStateFlow(LivePauseMetadata(channelName = ""))
    private var mediaBridgeToken: Long? = null
    private var mediaServiceStarted: Boolean = false
    private var mediaServiceBound: Boolean = false
    private var mediaHistory = ProgrammeHistory()
    private var mediaHistoryChannelId: Int? = null

    /** Carries no calls: being bound is what keeps the media service once Android stops it (see its docs). */
    private val mediaServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit

        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    // False until the profile gate allows playback; until then the player is not even created.
    private var begun: Boolean = false
    private var restoredState: Bundle? = null

    private var pauseMode by mutableStateOf(LivePauseMode.UNAVAILABLE)

    /** False while a kept pause sits behind a stopped activity, whose surface is gone. */
    private var videoAttached by mutableStateOf(true)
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
            when (action) {
                ACTION_PIP_PLAY_PAUSE -> {
                    if (!released && !isRecordingMode()) {
                        controller.toggleLive()
                    }
                    return
                }
                ACTION_PIP_GO_LIVE -> {
                    if (!released && !isRecordingMode()) {
                        controller.goLive()
                    }
                    return
                }
            }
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
                onClose = { closeByViewer() },
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LiveTvPhonePlayerWindow.attach(this)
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
        if (shouldCloseOtherVideoOnBegin(restoredFromState = savedInstanceState != null)) {
            otherVideo?.closeForLiveTv()
            LiveTvPhonePlayerWindow.closeOthers(this)
        }
        observeSleepTimer()
        val isRecordingLaunch = intent?.getStringExtra(EXTRA_RECORDING_URL)?.isNotBlank() == true
        if (!isRecordingLaunch) {
            recheckSleepTimer()
            if (released) return
        }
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
                val audioFxState by audioFxSettings.state.collectAsState()
                val soundEffectsUnavailable by controller.soundEffectsUnavailable.collectAsState()

                val textTracks by controller.textTracks.collectAsState()
                val lighterVersion by controller.lighterVersion.collectAsState()
                val sleepTimerState by sleepTimer.state.collectAsState()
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
                        player = if (videoAttached) controller.player else null,
                        state = playerState,
                        previewChannel = previewChannel,
                        channels = channels,
                        allChannels = allChannels,
                        programmesByChannel = programmesByChannel,
                        nowUtcMs = nowUtcMs,
                        inPipMode = inPipMode,
                        pipSupported = pipAllowed,
                        pauseMode = pauseMode,
                        timeshift = controller.timeshift,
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
                            enterLivePipMode(
                                activity = this@LivePlayerPhoneActivity,
                                isRecording = isRecordingMode(),
                                timeshift = controller.timeshift.value,
                            )
                        },
                        onClose = ::closeByViewer,
                        audioTracks = audioTracks,
                        isAutoAudio = isAutoAudio,
                        onSelectAudioTrack = controller::selectAudioTrack,
                        onSelectAutoAudio = controller::selectAutoAudio,
                        soundEffects = PlayerSoundEffectsControls(
                            state = audioFxState,
                            unavailable = soundEffectsUnavailable,
                            setClearVoices = audioFxSettings::setClearVoices,
                            setNightSound = audioFxSettings::setNightSound,
                        ),
                        textTracks = textTracks,
                        onSelectTextTrack = controller::selectTextTrack,
                        onSubtitlesOff = controller::subtitlesOff,
                        aspectMode = aspectMode,
                        onSelectAspectMode = { mode ->
                            activityScope.launch { preferences.setLiveAspectMode(mode) }
                        },
                        lighterVersion = lighterVersion,
                        onPlayFullQuality = controller::playFullQuality,
                        timeshiftEvents = controller.timeshiftEvents,
                        onToggleLive = controller::toggleLive,
                        onSeekLive = controller::seekLive,
                        onGoLive = controller::goLive,
                        liveCastUi = liveCastUi,
                        castHandoff = castHandoff,
                        record = rememberPlayerRecordControls(
                            recordings = recordings,
                            preferences = preferences,
                            profileGate = profileGate,
                            guideWindowLoader = guideWindowLoader,
                            channelSource = channelSource,
                            availabilityHolder = availabilityHolder,
                            inPipMode = inPipMode,
                            isInPipMode = { inPipMode || isInPictureInPictureMode },
                        ),
                        sleepTimer = PlayerSleepTimerControls(
                            state = sleepTimerState,
                            nowElapsedMs = sleepTimer::nowElapsedMs,
                            watchedProgrammeFor = sleepTimer::watchedProgrammeFor,
                            onSheetOpened = ::loadSleepTimerProgrammes,
                            onChooseMinutes = sleepTimer::chooseMinutes,
                            onChooseEndOfProgramme = { channelId, programme ->
                                sleepTimer.chooseEndOfProgramme(
                                    channelId = channelId,
                                    programme = programme,
                                    timeshift = controller.timeshift.value,
                                )
                            },
                            onTurnOff = sleepTimer::turnOff,
                            onKeepWatching = sleepTimer::keepWatching,
                        ),
                    )
                    }
                }
            }
        }
        rootComposeView = composeView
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
        if (begun && !released && !isRecordingMode()) {
            recheckSleepTimer()
        }
        if (released) {
            updateKeepScreenOn()
            return
        }
        if (begun && !released) attachVideo(true)
        if (begun && !released && !inPipMode && !isInPictureInPictureMode && !isRecordingMode()) {
            val decision = decideLiveOnStart(
                timeshift = controller.timeshift.value,
                stoppedLiveChannel = stoppedLiveChannel,
                keptPauseAcrossStop = keptPauseAcrossStop,
            )
            keptPauseAcrossStop = false
            stoppedLiveChannel = null
            when (decision) {
                LiveStartAction.None -> Unit
                is LiveStartAction.Retune -> tuneChannel(decision.channel)
                LiveStartAction.ReattachTimeshift -> {
                    rootComposeView?.post {
                        if (!released && isActivityStarted) {
                            val currentTimeshift = controller.timeshift.value
                            if (currentTimeshift is LiveTimeshift.Paused &&
                                currentTimeshift.behindMs < currentTimeshift.limitMs
                            ) {
                                controller.seekLive(0L)
                            }
                        }
                    }
                }
            }
            // Brings back a media service the system stopped, or took out of the foreground, meanwhile.
            mediaServiceStarted = false
            syncLivePauseMediaSession()
        }
        updateKeepScreenOn()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        pipAllowed = supportsLivePip() && isLivePipAllowed()
        updateKeepScreenOn()
        refreshRecordings(RecordingsRefreshTrigger.RESUMED)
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
        if (intent.getBooleanExtra(EXTRA_RETURN_TO_EXISTING, false) && begun && !released) {
            return
        }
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
            enterLivePipMode(
                activity = this,
                isRecording = isRecordingMode(),
                timeshift = controller.timeshift.value,
            )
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
            if (shouldEndSleepTimerOnStopFinish(
                    begun = begun,
                    released = released,
                    isRecording = isRecordingMode(),
                    isChangingConfigurations = isChangingConfigurations,
                )
            ) {
                sleepTimer.onPlaybackEnded()
            }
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
            previewChannel = null
            when (decideLiveOnStop(controller.timeshift.value)) {
                LiveStopAction.STOP_AND_REMEMBER -> {
                    keptPauseAcrossStop = false
                    stoppedLiveChannel = activeChannel
                    controller.stop()
                }
                LiveStopAction.KEEP_PAUSE -> {
                    keptPauseAcrossStop = true
                    stoppedLiveChannel = activeChannel
                    attachVideo(false)
                }
                LiveStopAction.HOLD_PAUSE -> {
                    keptPauseAcrossStop = true
                    stoppedLiveChannel = activeChannel
                    controller.holdPause()
                    attachVideo(false)
                }
            }
        }
    }

    override fun onDestroy() {
        LiveTvPhonePlayerWindow.detach(this)
        runCatching { unregisterReceiver(pipReceiver) }
        if (shouldEndSleepTimerOnStopFinish(
                begun = begun,
                released = released,
                isRecording = isRecordingMode(),
                isChangingConfigurations = isChangingConfigurations,
            )
        ) {
            sleepTimer.onPlaybackEnded()
        }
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
        keptPauseAcrossStop = false
        val recordingUrl = launchIntent?.getStringExtra(EXTRA_RECORDING_URL)?.takeIf { it.isNotBlank() }
        if (recordingUrl != null) {
            sleepTimer.onPlaybackEnded()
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
                capturedDurationMs = launchIntent
                    ?.getLongExtra(EXTRA_RECORDING_DURATION_MS, 0L)
                    ?.takeIf { it > 0L },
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
        sleepTimer.onChannelChanged(channel.id)
        controller.tune(channel)
        refreshRecordings(RecordingsRefreshTrigger.TUNED)
    }

    private fun refreshRecordings(trigger: RecordingsRefreshTrigger) {
        if (!begun || released || isRecordingMode()) return
        val channelId = focusChannelId?.toIntOrNull()
        val available = availabilityHolder.availability.value is LiveTvAvailability.Enabled
        if (recordingsRefresh.shouldRefresh(trigger, channelId, SystemClock.elapsedRealtime(), sourceCanRecord, available)) {
            recordings.refresh()
        }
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
                sourceCanRecord = snapshot.capabilities.canRecord
                channels = channelSource.channelsForGroup(currentGroupId).ifEmpty { snapshot.guideChannels }
                allChannels = snapshot.channels
                refreshNowNextProgrammes()
                refreshMediaMetadata()
            }
        }
        activityScope.launch {
            combine(
                recordingsAvailabilitySignal(
                    availability = availabilityHolder.availability,
                    sessionSignals = sessionProvider.sessionSignals,
                    profileAccess = profileGate.access,
                ),
                channelSource.state.map { it.capabilities.canRecord }.distinctUntilChanged(),
            ) { key, canRecord ->
                key.takeIf { canRecord }
            }.distinctUntilChanged().collect { key ->
                if (key != null && !released && !isRecordingMode()) {
                    val channelId = focusChannelId?.toIntOrNull()
                    if (channelId == null || capabilitiesForChannel(channelId.toString()).canRecord) {
                        recordingsRefresh.markRefreshed(SystemClock.elapsedRealtime())
                        recordings.refresh()
                    }
                }
            }
        }
    }

    private fun observeSleepTimer() {
        // Lives on activityScope so Fired still closes the player in PiP, behind a stopped
        // activity with only the paused media notification, and while the screen is locked.
        activityScope.launch(start = CoroutineStart.UNDISPATCHED) {
            sleepTimer.events.collect { event ->
                when (event) {
                    is LiveSleepTimerEvent.Fired -> {
                        if (!released && !isRecordingMode()) {
                            closeForSleepTimer()
                        }
                    }
                }
            }
        }
    }

    private fun recheckSleepTimer() {
        val wasRunning = sleepTimer.state.value is LiveSleepTimerState.Running
        sleepTimer.recheck()
        if (!released && wasRunning && sleepTimer.state.value is LiveSleepTimerState.Off) {
            closeForSleepTimer()
        }
    }

    private fun observePlayerState() {
        activityScope.launch {
            controller.state.collect { state ->
                val channel = state.liveChannel()
                if (channel != null && state !is LiveState.Error) {
                    lastChannels.record(channel.id.toString())
                }
                if (channel != null && !released && !isRecordingMode()) {
                    sleepTimer.onChannelChanged(channel.id)
                }
                refreshMediaMetadata()
                updateKeepScreenOn()
            }
        }
        activityScope.launch {
            controller.timeshift.collect { timeshift ->
                if (!released && !isRecordingMode()) {
                    sleepTimer.updateTimeshift(timeshift)
                }
            }
        }
        activityScope.launch {
            controller.recording.collect { recording ->
                if (recording != null) {
                    detachLivePauseMediaSession()
                }
                updateLivePipParams(
                    activity = this@LivePlayerPhoneActivity,
                    isRecording = recording != null,
                    timeshift = controller.timeshift.value,
                )
                updateKeepScreenOn()
            }
        }
        activityScope.launch {
            controller.timeshift
                .map { it.toPauseMode() }
                .distinctUntilChanged()
                .collect { mode ->
                    pauseMode = mode
                    updateLivePipParams(
                        activity = this@LivePlayerPhoneActivity,
                        isRecording = isRecordingMode(),
                        timeshift = controller.timeshift.value,
                    )
                    syncLivePauseMediaSession()
                    updateKeepScreenOn()
                    stopLiveBehindStoppedActivity()
                }
        }
        activityScope.launch {
            // The notification names the programme being watched, which a seek can change too.
            controller.timeshift.watchedUtcMs().collect { refreshMediaMetadata() }
        }
    }

    /** A pause kept across [onStop] must not turn back into live TV nobody can see or stop. */
    private fun stopLiveBehindStoppedActivity() {
        if (!keptPauseAcrossStop || !mustStopWhileActivityStopped(controller.timeshift.value)) return
        activityScope.launch {
            // The controller may be in the middle of the change that was just reported.
            yield()
            if (released || !keptPauseAcrossStop || !mustStopWhileActivityStopped(controller.timeshift.value)) {
                return@launch
            }
            val state = controller.state.value
            if (state is LiveState.Idle || state is LiveState.Error) return@launch
            keptPauseAcrossStop = false
            stoppedLiveChannel = stoppedLiveChannel ?: state.liveChannel()
            controller.stop()
        }
    }

    private fun startClockTick() {
        activityScope.launch {
            while (isActive) {
                nowUtcMs = System.currentTimeMillis()
                refreshNowNextProgrammes()
                refreshMediaMetadata()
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
            reportGuideProgrammesToSleepTimer(entry.programmesByChannelId)
        }
        val tracked = (sleepTimer.state.value as? LiveSleepTimerState.Running)?.channelId
        if (tracked != null && entry?.programmesByChannelId?.containsKey(tracked) != true) {
            loadSleepTimerProgrammes(tracked)
        }
    }

    /** The guide cache only has what the guide loaded, so ask for the one channel the sleep timer needs. */
    private fun loadSleepTimerProgrammes(channelId: Int) {
        if (released || isRecordingMode()) return
        activityScope.launch {
            val loaded = (guideWindowLoader.window(nowUtcMs, listOf(channelId)) as? GuideWindowLoad.Loaded)
                ?.programmesByChannelId
                ?.get(channelId)
                .orEmpty()
            if (released || loaded.isEmpty()) return@launch
            programmesByChannel = programmesByChannel + (channelId to loaded)
            sleepTimer.onGuideProgrammesUpdated(channelId, loaded)
        }
    }

    private fun reportGuideProgrammesToSleepTimer(programmesMap: Map<Int, List<GuideProgrammeDto>>) {
        if (released || isRecordingMode()) return
        val trackedChannelId = (sleepTimer.state.value as? LiveSleepTimerState.Running)?.channelId
            ?: activeChannelId()?.toIntOrNull()
            ?: return
        val programmes = programmesMap[trackedChannelId] ?: return
        sleepTimer.onGuideProgrammesUpdated(trackedChannelId, programmes)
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
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_GO_LIVE)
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
            detachLivePauseMediaSession()
            controller.stop()
            // The paused stream's slot is only free once the gateway has closed its session.
            controller.awaitTimeshiftEnd()
            delay(CAST_HANDOFF_SETTLE_MS)
        },
        onStarted = { closeByViewer() },
        onFailed = {
            previewChannel = null
            if (isActivityStarted) {
                handoffChannel?.let { tuneChannel(it) }
            } else {
                stoppedLiveChannel = handoffChannel
            }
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
        val timeshift = controller.timeshift.value
        if (timeshift is LiveTimeshift.Switching ||
            timeshift is LiveTimeshift.Paused ||
            timeshift is LiveTimeshift.Lost
        ) {
            return false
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

    /** Publishes the pause to the notification and lock screen, or withdraws it when there is none. */
    private fun syncLivePauseMediaSession() {
        if (released || !begun || isRecordingMode() || !controller.timeshift.value.shouldPublishMediaSession()) {
            detachLivePauseMediaSession()
            return
        }
        refreshMediaMetadata()
        if (mediaBridgeToken == null) {
            mediaBridgeToken = LivePauseMediaBridge.attach(
                controller = controller,
                metadata = mediaMetadata,
                // The next onStart starts it again.
                onServiceDestroyed = { mediaServiceStarted = false },
                onPlaybackEnded = sleepTimer::onPlaybackEnded,
            )
        }
        if (isActivityStarted && !mediaServiceStarted) {
            val service = Intent(this, LivePauseMediaSessionService::class.java)
            mediaServiceStarted = true
            runCatching {
                startService(Intent(service).setAction(LivePauseMediaSessionService.ACTION_SHOW))
                if (!mediaServiceBound) {
                    // Set first: a refused or failed bind has to be unbound as well.
                    mediaServiceBound = true
                    bindService(service, mediaServiceConnection, Context.BIND_AUTO_CREATE)
                }
            }.onFailure { error ->
                mediaServiceStarted = false
                Log.w(LIVE_PAUSE_MEDIA_TAG, "Could not start live-pause media service", error)
            }
        }
    }

    /** Releases the media session before returning, so the player may be stopped or released next. */
    private fun detachLivePauseMediaSession() {
        val token = mediaBridgeToken
        mediaBridgeToken = null
        if (token != null) {
            LivePauseMediaBridge.detach(token)
        }
        if (mediaServiceBound) {
            mediaServiceBound = false
            runCatching { unbindService(mediaServiceConnection) }
        }
        if (mediaServiceStarted) {
            mediaServiceStarted = false
            runCatching {
                stopService(Intent(this, LivePauseMediaSessionService::class.java))
            }
        }
    }

    private fun refreshMediaMetadata() {
        if (!begun || released || isRecordingMode()) return
        val channel = previewChannel ?: controller.state.value.liveChannel() ?: return
        val entity = allChannels.firstOrNull { it.channelId == channel.id.toString() }
        val channelName = entity?.name?.takeIf { it.isNotBlank() }
            ?: channel.name.takeIf { it.isNotBlank() }
            ?: ""
        val behindMs = controller.timeshift.value.behindMsOrNull() ?: 0L
        if (mediaHistoryChannelId != channel.id) {
            mediaHistoryChannelId = channel.id
            mediaHistory = ProgrammeHistory()
        }
        val programmes = mediaHistory.including(programmesByChannel[channel.id].orEmpty())
        val programmeTitle = if (programmes.isNotEmpty()) {
            nowNextFor(programmes, (System.currentTimeMillis() - behindMs).coerceAtLeast(0L))
                .now
                ?.title
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        mediaMetadata.value = LivePauseMetadata(
            channelName = channelName,
            programmeTitle = programmeTitle,
        )
    }

    /**
     * Shows the player's picture or lets go of its surface. The state keeps a recomposition from undoing
     * it; the view is also set at once, as a stopped activity may draw no further frame.
     */
    private fun attachVideo(attached: Boolean) {
        if (videoAttached == attached) return
        videoAttached = attached
        findPlayerView(rootComposeView)?.player = if (attached) controller.player else null
    }

    private fun findPlayerView(view: View?): PlayerView? {
        if (view is PlayerView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findPlayerView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    internal fun closeForOtherVideo() {
        if (begun && !released && !isRecordingMode()) {
            sleepTimer.onPlaybackEnded()
        }
        closeForReplacement()
    }

    internal fun closeForReplacement() {
        LiveTvPhonePlayerWindow.detach(this)
        releasePlayerOnce()
        finishWithExclusivityMode()
    }

    private fun closeForSleepTimer() {
        if (released) return
        LiveTvPhonePlayerWindow.detach(this)
        releasePlayerOnce()
        finishWithExclusivityMode()
    }

    private fun finishWithExclusivityMode() {
        when (livePlayerFinishModeForOtherVideo(isTaskRoot = isTaskRoot)) {
            LivePlayerFinishMode.FINISH_AND_REMOVE_TASK -> finishAndRemoveTask()
            LivePlayerFinishMode.FINISH_ACTIVITY -> finish()
        }
    }

    private fun closeByViewer() {
        if (begun && !released && !isRecordingMode()) {
            sleepTimer.onPlaybackEnded()
        }
        releaseAndFinish()
    }

    private fun releaseAndFinish() {
        LiveTvPhonePlayerWindow.detach(this)
        releasePlayerOnce()
        finish()
    }

    private fun releasePlayerOnce() {
        if (released) return
        released = true
        stoppedLiveChannel = null
        keptPauseAcrossStop = false
        if (!begun) return
        navigator.cancel()
        detachLivePauseMediaSession()
        controller.player?.removeListener(screenOnPlayerListener)
        controller.release()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        const val EXTRA_CHANNEL_ID: String = "app.grainwave.livetv.phone.EXTRA_CHANNEL_ID"
        const val EXTRA_CHANNEL_NAME: String = "app.grainwave.livetv.phone.EXTRA_CHANNEL_NAME"
        const val EXTRA_GROUP_ID: String = "app.grainwave.livetv.phone.EXTRA_GROUP_ID"
        internal const val EXTRA_RETURN_TO_EXISTING: String = "app.grainwave.livetv.phone.EXTRA_RETURN_TO_EXISTING"
        private const val LIVE_PAUSE_MEDIA_TAG: String = "LivePlayerPhoneMedia"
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
        const val EXTRA_RECORDING_DURATION_MS: String = "app.grainwave.livetv.phone.EXTRA_RECORDING_DURATION_MS"
        private const val NO_EXPIRES_AT_MS: Long = Long.MIN_VALUE

        /** Builds an [Intent] that plays the recording at [url] (a signed relay URL) in this player. */
        fun recordingIntent(
            context: Context,
            title: String,
            url: String,
            hls: Boolean,
            recordingId: String? = null,
            expiresAtMs: Long? = null,
            capturedDurationMs: Long? = null,
        ): Intent = Intent(context, LivePlayerPhoneActivity::class.java)
            .putExtra(EXTRA_RECORDING_TITLE, title)
            .putExtra(EXTRA_RECORDING_URL, url)
            .putExtra(EXTRA_RECORDING_HLS, hls)
            .apply {
                if (!recordingId.isNullOrBlank()) putExtra(EXTRA_RECORDING_ID, recordingId)
                if (expiresAtMs != null) putExtra(EXTRA_RECORDING_EXPIRES_AT_MS, expiresAtMs)
                if (capturedDurationMs != null) putExtra(EXTRA_RECORDING_DURATION_MS, capturedDurationMs)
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
