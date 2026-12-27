// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvPlayerDisc
import app.grainwave.livetv.player.LiveAspectMode
import app.grainwave.livetv.player.LiveAudioTrack
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.player.LiveTextTrack
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftEvent
import app.grainwave.livetv.player.formatPlaybackTime
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.zap.ZapDirection
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow

private const val CONTROLS_AUTO_HIDE_MS: Long = 4_000L
private const val EMPTY_IDLE_GRACE_MS: Long = 500L
private val SWIPE_ZAP_THRESHOLD_DP = 48.dp

/** Height of the top bar without its insets; messages appear below it so the channel title stays readable. */
private val TOP_BAR_HEIGHT = 72.dp

/**
 * Fullscreen landscape phone live player UI styled with the host `PlayerChrome` smoked discs
 * and panels.
 */
@Composable
internal fun PhoneLivePlayerScreen(
    player: Player?,
    state: LiveState,
    previewChannel: LiveChannel?,
    channels: List<LiveChannelEntity>,
    allChannels: List<LiveChannelEntity>,
    programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
    nowUtcMs: Long,
    inPipMode: Boolean,
    pipSupported: Boolean,
    pauseMode: LivePauseMode,
    timeshift: StateFlow<LiveTimeshift>,
    onZap: (ZapDirection) -> Unit,
    onSelectChannel: (LiveChannelEntity) -> Unit,
    onRetry: () -> Unit,
    onEnterPip: () -> Unit,
    onClose: () -> Unit,
    liveCastUi: LiveCastUi? = null,
    castHandoff: LiveCastHandoff? = null,
    audioTracks: List<LiveAudioTrack> = emptyList(),
    isAutoAudio: Boolean = true,
    onSelectAudioTrack: (String) -> Unit = {},
    onSelectAutoAudio: () -> Unit = {},
    soundEffects: PlayerSoundEffectsControls? = null,
    textTracks: List<LiveTextTrack> = emptyList(),
    onSelectTextTrack: (String) -> Unit = {},
    onSubtitlesOff: () -> Unit = {},
    aspectMode: LiveAspectMode = LiveAspectMode.DEFAULT,
    onSelectAspectMode: (LiveAspectMode) -> Unit = {},
    lighterVersion: Boolean = false,
    onPlayFullQuality: () -> Unit = {},
    timeshiftEvents: Flow<LiveTimeshiftEvent> = emptyFlow(),
    onToggleLive: () -> Unit = {},
    onSeekLive: (Long) -> Unit = {},
    onGoLive: () -> Unit = {},
    record: PlayerRecordControls? = null,
    sleepTimer: PlayerSleepTimerControls? = null,
    modifier: Modifier = Modifier,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var miniSheetVisible by remember { mutableStateOf(false) }
    var audioSheetVisible by remember { mutableStateOf(false) }
    var subtitlesSheetVisible by remember { mutableStateOf(false) }
    var pictureSheetVisible by remember { mutableStateOf(false) }
    var sleepTimerSheetVisible by remember { mutableStateOf(false) }
    var castPickerVisible by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var showEmptyIdle by remember { mutableStateOf(false) }

    val isEmptyIdle = state is LiveState.Idle && previewChannel == null && channels.isEmpty()
    LaunchedEffect(isEmptyIdle) {
        if (isEmptyIdle) {
            delay(EMPTY_IDLE_GRACE_MS)
            showEmptyIdle = true
        } else {
            showEmptyIdle = false
        }
    }

    val showSubtitlesAction = textTracks.isNotEmpty()

    val activeChannel = previewChannel ?: state.activeChannel()
    val canCastChannel = liveCastUi?.isAvailable == true &&
        activeChannel != null &&
        activeChannel.id >= 0 &&
        (state as? LiveState.Error)?.kind != LiveErrorKind.ChannelHidden
    val channelEntity = activeChannel?.let { ch ->
        allChannels.firstOrNull { it.channelId == ch.id.toString() }
    }
    // While a swipe previews the next channel, the pause still belongs to the one being left.
    val previewsOther = previewChannel != null && previewChannel.id != state.activeChannel()?.id
    val shownMode = if (previewsOther) LivePauseMode.UNAVAILABLE else pauseMode
    val playingUtcMs = rememberWatchedUtcMs(timeshift, nowUtcMs)
    val watchedUtcMs = if (previewsOther) nowUtcMs else playingUtcMs
    val programmes = rememberProgrammesWithHistory(
        channelId = activeChannel?.id,
        programmes = activeChannel?.let { programmesByChannel[it.id] }.orEmpty(),
    )
    val recordUi = rememberPlayerRecordUi(
        controls = record,
        channelId = activeChannel?.id,
        channelName = (channelEntity?.name ?: activeChannel?.name).orEmpty(),
        channelHidden = (state as? LiveState.Error)?.kind == LiveErrorKind.ChannelHidden,
        programmes = programmes,
        nowUtcMs = nowUtcMs,
        inPipMode = inPipMode,
    )
    val isCasting = liveCastUi?.activeTargetName != null
    // The sound switches act on this device's own playback, so alone they give no entry while casting.
    val showAudioAction = audioTracks.size >= 2 || (soundEffects != null && !isCasting)
    val showSleepTimer = sleepTimer != null && showsSleepTimerOption(isRecording = false, isCasting = isCasting)
    val sleepTimerState = sleepTimer?.state ?: LiveSleepTimerState.Off
    val showSleepTimerWarning = sleepTimer != null && showsSleepTimerWarning(
        state = sleepTimerState,
        isRecording = false,
        isCasting = isCasting,
        inPipMode = inPipMode,
    )
    val sleepTimerRemainingMs = if (sleepTimer != null) {
        rememberSleepTimerRemainingMs(
            state = sleepTimerState,
            nowElapsedMs = sleepTimer.nowElapsedMs,
            tickEnabled = shouldTickSleepTimerReadout(
                state = sleepTimerState,
                inPipMode = inPipMode,
                controlsVisible = controlsVisible,
                sheetVisible = sleepTimerSheetVisible,
            ),
        )
    } else {
        0L
    }
    LaunchedEffect(sleepTimerSheetVisible, activeChannel?.id) {
        val channelId = activeChannel?.id
        if (sleepTimerSheetVisible && channelId != null) sleepTimer?.onSheetOpened?.invoke(channelId)
    }
    val recordSheetVisible = recordUi.sheet != null
    val anySideSheetVisible = miniSheetVisible || audioSheetVisible || subtitlesSheetVisible ||
        pictureSheetVisible || sleepTimerSheetVisible || recordSheetVisible
    BackHandler(enabled = !inPipMode && anySideSheetVisible) {
        miniSheetVisible = false
        audioSheetVisible = false
        subtitlesSheetVisible = false
        pictureSheetVisible = false
        sleepTimerSheetVisible = false
        recordUi.onCloseSheet()
        interactionTick++
    }
    val nowNext = remember(programmes, watchedUtcMs) { nowNextFor(programmes, watchedUtcMs) }
    val holdControls = shownMode.holdsControls
    val pauseLost = shownMode.isLost
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(inPipMode) {
        if (inPipMode) {
            snackbarHostState.currentSnackbarData?.dismiss()
            controlsVisible = false
            miniSheetVisible = false
            audioSheetVisible = false
            subtitlesSheetVisible = false
            pictureSheetVisible = false
            sleepTimerSheetVisible = false
            castPickerVisible = false
        }
    }

    LaunchedEffect(showSleepTimer) {
        if (!showSleepTimer) {
            sleepTimerSheetVisible = false
        }
    }

    LaunchedEffect(activeChannel?.id) {
        audioSheetVisible = false
        subtitlesSheetVisible = false
    }

    LaunchedEffect(showAudioAction) {
        if (!showAudioAction) {
            audioSheetVisible = false
        }
    }

    LaunchedEffect(showSubtitlesAction) {
        if (!showSubtitlesAction) {
            subtitlesSheetVisible = false
        }
    }

    LaunchedEffect(canCastChannel) {
        if (!canCastChannel) {
            castPickerVisible = false
        }
    }

    // Unplugged headphones can pause too, so a frozen or ended picture always brings up the way to resume.
    LaunchedEffect(holdControls, pauseLost, inPipMode) {
        if (holdControls && !inPipMode) {
            controlsVisible = true
        }
    }

    LaunchedEffect(controlsVisible, interactionTick, anySideSheetVisible, castPickerVisible, inPipMode, holdControls) {
        if (controlsVisible && !holdControls && !anySideSheetVisible && !castPickerVisible && !inPipMode) {
            delay(CONTROLS_AUTO_HIDE_MS)
            controlsVisible = false
        }
    }

    val currentInPip by rememberUpdatedState(inPipMode)
    val currentPauseLost by rememberUpdatedState(pauseLost)
    val currentOnZap by rememberUpdatedState(onZap)
    val pauseFailedMessage = stringResource(R.string.livetv_phone_player_pause_failed)
    val skippedMessage = stringResource(R.string.livetv_phone_player_skipped_ahead)
    LaunchedEffect(timeshiftEvents, pauseFailedMessage, skippedMessage) {
        timeshiftEvents.collectLatest { event ->
            if (currentInPip) return@collectLatest
            val message = when (event) {
                LiveTimeshiftEvent.PauseFailed -> pauseFailedMessage
                is LiveTimeshiftEvent.SkippedForward -> skippedMessage.format(formatPlaybackTime(event.skippedMs))
            }
            snackbarHostState.showSnackbar(message)
        }
    }
    val localContext = LocalContext.current
    val recordingMessages = record?.messages
    val currentRecord by rememberUpdatedState(record)
    LaunchedEffect(recordingMessages, localContext) {
        recordingMessages?.collectLatest { stamped ->
            val activeRecord = currentRecord
            if (currentInPip || activeRecord?.isInPipMode?.invoke() == true) {
                activeRecord?.requeueInPip?.invoke(stamped)
            } else {
                snackbarHostState.showSnackbar(stamped.message.text(localContext))
            }
        }
    }

    val swipeThresholdPx = with(LocalDensity.current) { SWIPE_ZAP_THRESHOLD_DP.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        // The end-of-pause card is part of the controls, so it cannot be tapped away.
                        if (!currentInPip && !currentPauseLost) {
                            controlsVisible = !controlsVisible
                            interactionTick++
                        }
                    },
                )
            }
            .pointerInput(swipeThresholdPx) {
                var totalDrag = 0f
                var zapped = false
                detectVerticalDragGestures(
                    onDragStart = {
                        totalDrag = 0f
                        zapped = false
                    },
                    onVerticalDrag = { _, dragAmount ->
                        if (currentInPip || zapped) return@detectVerticalDragGestures
                        totalDrag += dragAmount
                        if (totalDrag <= -swipeThresholdPx) {
                            zapped = true
                            currentOnZap(ZapDirection.DOWN)
                            interactionTick++
                        } else if (totalDrag >= swipeThresholdPx) {
                            zapped = true
                            currentOnZap(ZapDirection.UP)
                            interactionTick++
                        }
                    },
                )
            },
    ) {
        val videoContainerModifier = when (aspectMode) {
            LiveAspectMode.RATIO_16_9 -> Modifier.aspectRatio(16f / 9f)
            LiveAspectMode.RATIO_4_3 -> Modifier.aspectRatio(4f / 3f)
            LiveAspectMode.FIT, LiveAspectMode.FILL, LiveAspectMode.STRETCH -> Modifier.fillMaxSize()
        }
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Box(modifier = videoContainerModifier) {
                AndroidView(
                    factory = { context ->
                        PlayerView(context).apply {
                            useController = false
                            resizeMode = aspectMode.toMedia3ResizeMode()
                            subtitleView?.apply {
                                setUserDefaultStyle()
                                setUserDefaultTextSize()
                            }
                        }
                    },
                    update = { playerView ->
                        playerView.player = player
                        val targetResizeMode = aspectMode.toMedia3ResizeMode()
                        if (playerView.resizeMode != targetResizeMode) {
                            playerView.resizeMode = targetResizeMode
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (!inPipMode) {
            PlayerStatusOverlay(
                state = state,
                showEmptyIdle = showEmptyIdle && isEmptyIdle,
                onRetry = onRetry,
                onClose = onClose,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && controlsVisible && !anySideSheetVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            PlayerControlsOverlay(
                channel = activeChannel,
                channelEntity = channelEntity,
                nowNext = nowNext,
                watchedUtcMs = watchedUtcMs,
                pauseMode = shownMode,
                timeshift = timeshift,
                onToggleLive = {
                    onToggleLive()
                    interactionTick++
                },
                onSeekLive = { deltaMs ->
                    onSeekLive(deltaMs)
                    interactionTick++
                },
                onGoLive = {
                    onGoLive()
                    interactionTick++
                },
                canCast = canCastChannel,
                pipSupported = pipSupported,
                showAudioAction = showAudioAction,
                showSubtitlesAction = showSubtitlesAction,
                onZapUp = {
                    onZap(ZapDirection.UP)
                    interactionTick++
                },
                onZapDown = {
                    onZap(ZapDirection.DOWN)
                    interactionTick++
                },
                onOpenAudio = {
                    audioSheetVisible = true
                    interactionTick++
                },
                onOpenSubtitles = {
                    subtitlesSheetVisible = true
                    interactionTick++
                },
                onOpenPicture = {
                    pictureSheetVisible = true
                    interactionTick++
                },
                showSleepTimer = showSleepTimer,
                sleepTimerState = sleepTimerState,
                sleepTimerRemainingMs = sleepTimerRemainingMs,
                onOpenSleepTimer = {
                    sleepTimerSheetVisible = true
                    interactionTick++
                },
                onOpenChannels = {
                    miniSheetVisible = true
                    interactionTick++
                },
                onOpenCast = {
                    castPickerVisible = true
                    interactionTick++
                },
                onEnterPip = onEnterPip,
                onClose = onClose,
                recordState = recordUi.button,
                onRecord = {
                    recordUi.onPress()
                    interactionTick++
                },
            )
        }

        AnimatedVisibility(
            visible = showSleepTimerWarning && !anySideSheetVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .padding(
                    top = if (controlsVisible) TOP_BAR_HEIGHT else 16.dp,
                    start = 16.dp,
                    end = 16.dp,
                    bottom = 16.dp,
                ),
        ) {
            SleepTimerWarningBanner(
                remainingMs = sleepTimerRemainingMs,
                onKeepWatching = {
                    sleepTimer?.onKeepWatching?.invoke()
                    interactionTick++
                },
            )
        }

        if (!inPipMode) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(top = TOP_BAR_HEIGHT),
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && miniSheetVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            MiniChannelSheetOverlay(
                channels = channels,
                currentChannelId = activeChannel?.id?.toString(),
                programmesByChannel = programmesByChannel,
                nowUtcMs = nowUtcMs,
                onSelectChannel = { selected ->
                    miniSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onSelectChannel(selected)
                },
                onDismiss = {
                    miniSheetVisible = false
                    interactionTick++
                },
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && audioSheetVisible && showAudioAction,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            PhoneAudioSheetOverlay(
                tracks = audioTracks,
                isAutoSelected = isAutoAudio,
                soundEffects = soundEffects.takeUnless { isCasting },
                onSelectAuto = {
                    audioSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onSelectAutoAudio()
                },
                onSelectTrack = { trackId ->
                    audioSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onSelectAudioTrack(trackId)
                },
                onDismiss = {
                    audioSheetVisible = false
                    interactionTick++
                },
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && subtitlesSheetVisible && showSubtitlesAction,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            SubtitleTrackSheetOverlay(
                tracks = textTracks,
                onSelectOff = {
                    subtitlesSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onSubtitlesOff()
                },
                onSelectTrack = { trackId ->
                    subtitlesSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onSelectTextTrack(trackId)
                },
                onDismiss = {
                    subtitlesSheetVisible = false
                    interactionTick++
                },
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && pictureSheetVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            PictureAspectSheetOverlay(
                selectedMode = aspectMode,
                onSelectMode = { mode ->
                    pictureSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onSelectAspectMode(mode)
                },
                lighterVersion = lighterVersion,
                onPlayFullQuality = {
                    pictureSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onPlayFullQuality()
                },
                onDismiss = {
                    pictureSheetVisible = false
                    interactionTick++
                },
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && sleepTimerSheetVisible && showSleepTimer,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            val currentTimeshift by timeshift.collectAsState()
            val watchedProgramme = if (!previewsOther && activeChannel != null) {
                sleepTimer?.watchedProgrammeFor?.invoke(programmes, currentTimeshift)
            } else {
                null
            }
            SleepTimerSheetOverlay(
                state = sleepTimerState,
                remainingMs = sleepTimerRemainingMs,
                offerEndOfProgramme = shouldOfferEndOfProgramme(
                    watchedProgramme = watchedProgramme,
                    currentState = sleepTimerState,
                    previewsOther = previewsOther,
                ),
                watchedProgrammeTitle = watchedProgramme?.title,
                onSelectOff = {
                    sleepTimerSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    sleepTimer?.onTurnOff?.invoke()
                },
                onSelectMinutes = { minutes ->
                    sleepTimerSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    sleepTimer?.onChooseMinutes?.invoke(minutes)
                },
                onSelectEndOfProgramme = {
                    sleepTimerSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    val channelId = activeChannel?.id
                    if (channelId != null && watchedProgramme != null) {
                        sleepTimer?.onChooseEndOfProgramme?.invoke(channelId, watchedProgramme)
                    }
                },
                onDismiss = {
                    sleepTimerSheetVisible = false
                    interactionTick++
                },
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && recordSheetVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            recordUi.drawnSheet?.let { sheet ->
                PlayerRecordSheetOverlay(
                    sheet = sheet,
                    onOption = { option ->
                        controlsVisible = true
                        interactionTick++
                        recordUi.onOption(option)
                    },
                    onPickLength = { minutes ->
                        controlsVisible = true
                        interactionTick++
                        recordUi.onPickLength(minutes)
                    },
                    onDismiss = {
                        interactionTick++
                        recordUi.onCloseSheet()
                    },
                )
            }
        }

        if (!inPipMode && castPickerVisible && canCastChannel && liveCastUi != null && activeChannel != null) {
            liveCastUi.TargetPicker(
                channel = activeChannel,
                handoff = castHandoff,
                onDismiss = {
                    castPickerVisible = false
                    interactionTick++
                },
            )
        }
    }
}

@Composable
private fun PlayerControlsOverlay(
    channel: LiveChannel?,
    channelEntity: LiveChannelEntity?,
    nowNext: NowNext,
    watchedUtcMs: Long,
    pauseMode: LivePauseMode,
    timeshift: StateFlow<LiveTimeshift>,
    onToggleLive: () -> Unit,
    onSeekLive: (Long) -> Unit,
    onGoLive: () -> Unit,
    canCast: Boolean,
    pipSupported: Boolean,
    showAudioAction: Boolean,
    showSubtitlesAction: Boolean,
    onZapUp: () -> Unit,
    onZapDown: () -> Unit,
    onOpenAudio: () -> Unit,
    onOpenSubtitles: () -> Unit,
    onOpenPicture: () -> Unit,
    showSleepTimer: Boolean,
    sleepTimerState: LiveSleepTimerState,
    sleepTimerRemainingMs: Long,
    onOpenSleepTimer: () -> Unit,
    onOpenChannels: () -> Unit,
    onOpenCast: () -> Unit,
    onEnterPip: () -> Unit,
    onClose: () -> Unit,
    recordState: RecordButtonState?,
    onRecord: () -> Unit,
) {
    val displayNumber = channelEntity?.displayNumber?.takeIf { it.isNotBlank() }
    val channelTitle = buildString {
        if (displayNumber != null) {
            append(displayNumber)
            append(" · ")
        }
        append(channelEntity?.name ?: channel?.name?.ifBlank { channel.id.toString() }.orEmpty())
    }

    val bottomScroll = rememberScrollState()

    LiveControlsLayout(
        modifier = Modifier.fillMaxSize(),
        statusVisible = pauseMode.isSeekable,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                        ),
                    )
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LiveTvPlayerDisc(
                    contentDescription = stringResource(R.string.livetv_phone_player_back),
                    onClick = onClose,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = LiveTvPhoneColors.Paper,
                        modifier = Modifier.size(20.dp),
                    )
                }
                channelEntity?.logoUrl?.let { logo ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(LiveTvPhoneColors.PlayerDisc)
                            .padding(3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model = logo,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Text(
                    text = channelTitle,
                    color = LiveTvPhoneColors.Paper,
                    style = LiveTvPhoneText.Headline.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (recordState != null) {
                    PlayerRecordButton(state = recordState, onClick = onRecord)
                }
                if (canCast) {
                    LiveTvPlayerDisc(
                        contentDescription = stringResource(R.string.livetv_phone_player_cast),
                        onClick = onOpenCast,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cast,
                            contentDescription = null,
                            tint = LiveTvPhoneColors.Paper,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (pipSupported) {
                    LiveTvPlayerDisc(
                        contentDescription = stringResource(R.string.livetv_phone_player_pip),
                        onClick = onEnterPip,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PictureInPictureAlt,
                            contentDescription = null,
                            tint = LiveTvPhoneColors.Paper,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        },
        transport = {
            LivePauseTransport(
                mode = pauseMode,
                timeshift = timeshift,
                onToggle = onToggleLive,
                onSeek = onSeekLive,
                onGoLive = onGoLive,
            )
        },
        status = {
            if (pauseMode != LivePauseMode.UNAVAILABLE && !pauseMode.isLost) {
                LivePauseStatus(timeshift = timeshift, onGoLive = onGoLive)
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f)),
                        ),
                    )
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    )
                    // Only when the text is too large to fit; otherwise vertical swipes must keep changing channel.
                    .verticalScroll(bottomScroll, enabled = bottomScroll.maxValue > 0)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val nowProgramme = nowNext.now
                if (nowProgramme != null) {
                    Text(
                        text = stringResource(R.string.livetv_phone_now, nowProgramme.title),
                        color = LiveTvPhoneColors.Paper,
                        style = LiveTvPhoneText.Body.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    PlayerProgressBar(
                        fraction = progressOf(nowProgramme, watchedUtcMs),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                val nextProgramme = nowNext.next
                if (nextProgramme != null) {
                    Text(
                        text = stringResource(R.string.livetv_phone_next, nextProgramme.title),
                        color = LiveTvPhoneColors.PlayerGraphite,
                        style = LiveTvPhoneText.Caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showAudioAction) {
                        PlayerDiscPill(
                            label = stringResource(R.string.livetv_phone_player_audio),
                            icon = Icons.AutoMirrored.Rounded.VolumeUp,
                            onClick = onOpenAudio,
                        )
                    }
                    if (showSubtitlesAction) {
                        PlayerDiscPill(
                            label = stringResource(R.string.livetv_phone_player_subtitles),
                            icon = Icons.Rounded.Subtitles,
                            onClick = onOpenSubtitles,
                        )
                    }
                    PlayerDiscPill(
                        label = stringResource(R.string.livetv_phone_player_picture),
                        icon = Icons.Rounded.AspectRatio,
                        onClick = onOpenPicture,
                    )
                    if (showSleepTimer) {
                        SleepTimerPill(
                            state = sleepTimerState,
                            remainingMs = sleepTimerRemainingMs,
                            onClick = onOpenSleepTimer,
                        )
                    }
                    PlayerDiscPill(
                        label = stringResource(R.string.livetv_phone_player_ch_up),
                        onClick = onZapUp,
                    )
                    PlayerDiscPill(
                        label = stringResource(R.string.livetv_phone_player_ch_down),
                        onClick = onZapDown,
                    )
                    PlayerDiscPill(
                        label = stringResource(R.string.livetv_phone_player_channels),
                        icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                        onClick = onOpenChannels,
                    )
                }
            }
        },
    )
}

@Composable
private fun PlayerProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(3.dp)
            .clip(RoundedCornerShape(1.5.dp))
            .background(Color.White.copy(alpha = 0.20f))
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) },
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(LiveTvPhoneColors.Paper),
            )
        }
    }
}

@Composable
internal fun PlayerDiscPill(
    label: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    fill: Color = LiveTvPhoneColors.PlayerDisc,
) {
    Row(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .height(38.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, LiveTvPhoneColors.PlayerDiscStroke, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = LiveTvPhoneColors.Paper,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = label,
            color = LiveTvPhoneColors.Paper,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlayerStatusOverlay(
    state: LiveState,
    showEmptyIdle: Boolean,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(20.dp)
    when (state) {
        is LiveState.Tuning -> {
            Column(
                modifier = modifier
                    .clip(cardShape)
                    .background(LiveTvPhoneColors.PlayerSmoke)
                    .border(1.dp, LiveTvPhoneColors.PlayerPanelStroke, cardShape)
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    color = LiveTvPhoneColors.Paper,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(36.dp),
                )
                Text(
                    text = state.channel.name.ifBlank { stringResource(R.string.livetv_phone_player_tuning) },
                    color = LiveTvPhoneColors.Paper,
                    style = LiveTvPhoneText.Body,
                )
            }
        }
        is LiveState.Retrying -> {
            Column(
                modifier = modifier
                    .clip(cardShape)
                    .background(LiveTvPhoneColors.PlayerSmoke)
                    .border(1.dp, LiveTvPhoneColors.PlayerPanelStroke, cardShape)
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    color = LiveTvPhoneColors.Paper,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(36.dp),
                )
                Text(
                    text = stringResource(R.string.livetv_phone_player_retrying, state.attempt, state.maxAttempts),
                    color = LiveTvPhoneColors.Paper,
                    style = LiveTvPhoneText.Body,
                )
            }
        }
        is LiveState.Error -> {
            Column(
                modifier = modifier
                    .clip(cardShape)
                    .background(LiveTvPhoneColors.PlayerSmoke)
                    .border(1.dp, LiveTvPhoneColors.PlayerPanelStroke, cardShape)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = errorMessage(state.kind),
                    color = LiveTvPhoneColors.Paper,
                    style = LiveTvPhoneText.Body.copy(fontSize = 15.sp),
                )
                if (state.kind != LiveErrorKind.ChannelHidden) {
                    LiveTvActionButton(
                        text = stringResource(R.string.livetv_phone_player_retry),
                        onClick = onRetry,
                        kind = LiveTvButtonKind.Primary,
                        fullWidth = false,
                        compact = true,
                    )
                }
            }
        }
        LiveState.Idle -> if (showEmptyIdle) {
            Column(
                modifier = modifier
                    .clip(cardShape)
                    .background(LiveTvPhoneColors.PlayerSmoke)
                    .border(1.dp, LiveTvPhoneColors.PlayerPanelStroke, cardShape)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_phone_player_no_channels),
                    color = LiveTvPhoneColors.Paper,
                    style = LiveTvPhoneText.Body.copy(fontSize = 15.sp),
                )
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_phone_player_back),
                    onClick = onClose,
                    kind = LiveTvButtonKind.Primary,
                    fullWidth = false,
                    compact = true,
                )
            }
        }
        is LiveState.Playing -> Unit
    }
}

@Composable
private fun MiniChannelSheetOverlay(
    channels: List<LiveChannelEntity>,
    currentChannelId: String?,
    programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
    nowUtcMs: Long,
    onSelectChannel: (LiveChannelEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.50f))
                .clickable(onClick = onDismiss),
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(320.dp)
                .fillMaxHeight()
                .background(LiveTvPhoneColors.PlayerSmoke)
                .drawBehind {
                    drawLine(
                        color = LiveTvPhoneColors.PlayerPanelStroke,
                        start = Offset(0f, 0f),
                        end = Offset(0f, size.height),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End,
                    ),
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.livetv_phone_player_channels),
                    color = LiveTvPhoneColors.Paper,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                LiveTvPlayerDisc(
                    contentDescription = stringResource(R.string.livetv_phone_action_close),
                    onClick = onDismiss,
                    size = 32.dp,
                    fill = Color.White.copy(alpha = 0.08f),
                    stroke = Color.Transparent,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = LiveTvPhoneColors.Paper,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(LiveTvPhoneColors.PlayerGroupSeparator),
            )
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                itemsIndexed(channels, key = { _, ch -> ch.channelId }) { index, channel ->
                    val isSelected = channel.channelId == currentChannelId
                    val channelIdInt = channel.channelId.toIntOrNull()
                    val nowTitle = channelIdInt?.let { id ->
                        nowNextFor(programmesByChannel[id].orEmpty(), nowUtcMs).now?.title
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (isSelected) LiveTvPhoneColors.PlayerRaised else Color.Transparent,
                            )
                            .drawBehind {
                                if (index > 0) {
                                    drawLine(
                                        color = LiveTvPhoneColors.PlayerGroupSeparator,
                                        start = Offset(0f, 0f),
                                        end = Offset(size.width, 0f),
                                        strokeWidth = 0.5.dp.toPx(),
                                    )
                                }
                            }
                            .clickable { onSelectChannel(channel) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(26.dp)
                                .clip(RoundedCornerShape(1.5.dp))
                                .background(
                                    if (isSelected) LiveTvPhoneColors.Paper else Color.Transparent,
                                ),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = buildString {
                                    if (channel.displayNumber.isNotBlank()) {
                                        append(channel.displayNumber)
                                        append("  ")
                                    }
                                    append(channel.name)
                                },
                                color = LiveTvPhoneColors.Paper,
                                style = LiveTvPhoneText.Body.copy(
                                    fontSize = 14.5.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!nowTitle.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = nowTitle,
                                    style = LiveTvPhoneText.Caption,
                                    color = LiveTvPhoneColors.PlayerGraphite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class TrackSheetOption(
    val id: String,
    val label: String,
    val isSelected: Boolean,
)

@Composable
private fun SubtitleTrackSheetOverlay(
    tracks: List<LiveTextTrack>,
    onSelectOff: () -> Unit,
    onSelectTrack: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    TrackSelectionSheetOverlay(
        title = stringResource(R.string.livetv_phone_player_subtitles_title),
        defaultKey = "subtitles_off",
        defaultLabel = stringResource(R.string.livetv_phone_player_subtitles_off),
        isDefaultSelected = tracks.none { it.isSelected },
        onSelectDefault = onSelectOff,
        tracks = tracks.map { TrackSheetOption(it.id, it.label, it.isSelected) },
        onSelectTrack = onSelectTrack,
        onDismiss = onDismiss,
    )
}

@Composable
private fun PictureAspectSheetOverlay(
    selectedMode: LiveAspectMode,
    onSelectMode: (LiveAspectMode) -> Unit,
    lighterVersion: Boolean = false,
    onPlayFullQuality: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    PlayerOptionSideSheet(
        title = stringResource(R.string.livetv_phone_player_picture_title),
        onDismiss = onDismiss,
    ) {
        if (lighterVersion) {
            item(key = "full_quality") {
                TrackSheetRow(
                    label = stringResource(R.string.livetv_phone_player_full_quality),
                    isSelected = false,
                    showDivider = false,
                    onClick = onPlayFullQuality,
                    supportingText = stringResource(R.string.livetv_phone_player_full_quality_note),
                )
            }
        }
        itemsIndexed(LiveAspectMode.entries, key = { _, mode -> mode.wireValue }) { index, mode ->
            TrackSheetRow(
                label = stringResource(mode.labelRes),
                isSelected = mode == selectedMode,
                showDivider = lighterVersion || index > 0,
                onClick = { onSelectMode(mode) },
            )
        }
    }
}

@Composable
private fun TrackSelectionSheetOverlay(
    title: String,
    defaultKey: String,
    defaultLabel: String,
    isDefaultSelected: Boolean,
    onSelectDefault: () -> Unit,
    tracks: List<TrackSheetOption>,
    onSelectTrack: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    PlayerOptionSideSheet(
        title = title,
        onDismiss = onDismiss,
    ) {
        item(key = defaultKey) {
            TrackSheetRow(
                label = defaultLabel,
                isSelected = isDefaultSelected,
                showDivider = false,
                onClick = onSelectDefault,
            )
        }
        items(tracks, key = { it.id }) { track ->
            TrackSheetRow(
                label = track.label,
                isSelected = track.isSelected,
                showDivider = true,
                onClick = { onSelectTrack(track.id) },
            )
        }
    }
}

@Composable
internal fun PlayerOptionSideSheet(
    title: String,
    onDismiss: () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.50f))
                .clickable(onClick = onDismiss),
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(320.dp)
                .fillMaxHeight()
                .background(LiveTvPhoneColors.PlayerSmoke)
                .drawBehind {
                    drawLine(
                        color = LiveTvPhoneColors.PlayerPanelStroke,
                        start = Offset(0f, 0f),
                        end = Offset(0f, size.height),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End,
                    ),
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    color = LiveTvPhoneColors.Paper,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                LiveTvPlayerDisc(
                    contentDescription = stringResource(R.string.livetv_phone_action_close),
                    onClick = onDismiss,
                    size = 32.dp,
                    fill = Color.White.copy(alpha = 0.08f),
                    stroke = Color.Transparent,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = LiveTvPhoneColors.Paper,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(LiveTvPhoneColors.PlayerGroupSeparator),
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                content = content,
            )
        }
    }
}

private val LiveAspectMode.labelRes: Int
    get() = when (this) {
        LiveAspectMode.FIT -> R.string.livetv_phone_player_picture_fit
        LiveAspectMode.FILL -> R.string.livetv_phone_player_picture_fill
        LiveAspectMode.STRETCH -> R.string.livetv_phone_player_picture_stretch
        LiveAspectMode.RATIO_16_9 -> R.string.livetv_phone_player_picture_16_9
        LiveAspectMode.RATIO_4_3 -> R.string.livetv_phone_player_picture_4_3
    }

private fun LiveAspectMode.toMedia3ResizeMode(): Int = when (this) {
    LiveAspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    LiveAspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    LiveAspectMode.STRETCH,
    LiveAspectMode.RATIO_16_9,
    LiveAspectMode.RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
}

@Composable
internal fun TrackSheetRow(
    label: String,
    isSelected: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    supportingText: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) LiveTvPhoneColors.PlayerRaised else Color.Transparent)
            .drawBehind {
                if (showDivider) {
                    drawLine(
                        color = LiveTvPhoneColors.PlayerGroupSeparator,
                        start = Offset(0f, 0f),
                        end = Offset(size.width, 0f),
                        strokeWidth = 0.5.dp.toPx(),
                    )
                }
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(1.5.dp))
                .background(if (isSelected) LiveTvPhoneColors.Paper else Color.Transparent),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = LiveTvPhoneColors.Paper,
                style = LiveTvPhoneText.Body.copy(
                    fontSize = 14.5.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!supportingText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = supportingText,
                    color = LiveTvPhoneColors.PlayerGraphite,
                    style = LiveTvPhoneText.Caption,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = LiveTvPhoneColors.Paper,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private enum class PhoneStreamLimitReason {
    USER_LIMIT,
    GLOBAL_LIMIT,
    GROUP_LIMIT,
    OTHER,
}

private fun streamLimitReason(code: String): PhoneStreamLimitReason = when (code) {
    "user_limit_reached" -> PhoneStreamLimitReason.USER_LIMIT
    "global_limit_reached" -> PhoneStreamLimitReason.GLOBAL_LIMIT
    "group_limit_reached" -> PhoneStreamLimitReason.GROUP_LIMIT
    else -> PhoneStreamLimitReason.OTHER
}

@Composable
private fun errorMessage(kind: LiveErrorKind): String = when (kind) {
    is LiveErrorKind.StreamLimit -> when (streamLimitReason(kind.reason)) {
        PhoneStreamLimitReason.USER_LIMIT -> stringResource(R.string.livetv_phone_player_error_user_limit)
        PhoneStreamLimitReason.GLOBAL_LIMIT -> stringResource(R.string.livetv_phone_player_error_global_limit)
        PhoneStreamLimitReason.GROUP_LIMIT -> stringResource(R.string.livetv_phone_player_error_group_limit)
        PhoneStreamLimitReason.OTHER -> stringResource(R.string.livetv_phone_player_error_stream_limit)
    }
    LiveErrorKind.StreamUnauthorized -> stringResource(R.string.livetv_phone_player_error_unauthorized)
    LiveErrorKind.NotEnabled -> stringResource(R.string.livetv_phone_player_error_not_enabled)
    LiveErrorKind.ChannelHidden -> stringResource(R.string.livetv_phone_player_error_hidden)
    LiveErrorKind.UpstreamUnavailable -> stringResource(R.string.livetv_phone_player_error_unavailable)
    is LiveErrorKind.Unexpected -> stringResource(R.string.livetv_phone_player_error_unexpected, kind.code)
}

private fun LiveState.activeChannel(): LiveChannel? = when (this) {
    LiveState.Idle -> null
    is LiveState.Tuning -> channel
    is LiveState.Playing -> channel
    is LiveState.Retrying -> channel
    is LiveState.Error -> channel
}
