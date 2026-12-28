// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.MultiViewCapability
import app.grainwave.livetv.player.MultiViewLimits
import app.grainwave.livetv.player.MultiViewPlayerPool
import app.grainwave.livetv.player.MultiViewPlayerPoolFactory
import app.grainwave.livetv.player.MultiViewTileState
import app.grainwave.livetv.player.recordingCapturedDurationMs
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.GuideWindowLoad
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.channelHiddenKey
import app.grainwave.livetv.reminders.Reminder
import app.grainwave.livetv.reminders.ReminderKind
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.reminders.reminderKeysOf
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingPlaybackKind
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsSource
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.recordings.isDueAt
import app.grainwave.livetv.recordings.scheduledRecordingKeysOf
import app.grainwave.livetv.recordings.toPlayTarget
import app.grainwave.livetv.tv.recordings.GuideRecordDecision
import app.grainwave.livetv.tv.recordings.RECORDING_FOLLOW_UP_REFRESH_MS
import app.grainwave.livetv.tv.recordings.RECORDING_MESSAGE_TIMEOUT_MS
import app.grainwave.livetv.tv.recordings.RecordingMessage
import app.grainwave.livetv.tv.recordings.RecordingMessageCard
import app.grainwave.livetv.tv.recordings.RecordingMessageKind
import app.grainwave.livetv.tv.recordings.RecordingsEntry
import app.grainwave.livetv.tv.recordings.RecordingsTvScreen
import app.grainwave.livetv.tv.recordings.formatRecordingTime
import app.grainwave.livetv.tv.recordings.guideRecordDecision
import app.grainwave.livetv.tv.recordings.recordingMessageFor
import app.grainwave.livetv.tv.recordings.recordingsAvailabilitySignal
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.discovery.MultiViewFourTileLayout
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.sleep.LiveSleepTimer
import app.grainwave.livetv.sleep.LiveSleepTimerChoice
import app.grainwave.livetv.sleep.LiveSleepTimerEvent
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.sports.GameDetailEvent
import app.grainwave.livetv.sports.GameDetailViewModel
import app.grainwave.livetv.sports.SportsHubEvent
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsScheduleState
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.SportsTuneFailure
import app.grainwave.livetv.tv.guide.EditGroupsTvScreen
import app.grainwave.livetv.tv.guide.rememberGuideNowUtcMs
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.multiview.MultiViewTvScreen
import app.grainwave.livetv.tv.multiview.initialMultiViewChannels
import app.grainwave.livetv.tv.multiview.liveFollowedGames
import app.grainwave.livetv.tv.multiview.resolveFollowedLiveMultiViewChannels
import app.grainwave.livetv.tv.player.LiveSleepTimerStoppedNotice
import app.grainwave.livetv.tv.player.LiveSleepTimerWarningBanner
import app.grainwave.livetv.tv.player.findActivity
import app.grainwave.livetv.tv.player.isSleepTimerWarningVisible
import app.grainwave.livetv.tv.player.shouldClearSleepTimerOnDispose
import app.grainwave.livetv.tv.player.shouldEndSleepTimerOnScreenChange
import app.grainwave.livetv.tv.player.shouldSuppressGuidePreview
import app.grainwave.livetv.tv.reminders.LiveReminderBannerFocus
import app.grainwave.livetv.tv.reminders.LiveReminderBannerHost
import app.grainwave.livetv.tv.reminders.RemindersTvScreen
import app.grainwave.livetv.tv.search.LiveSearchRoute
import app.grainwave.livetv.tv.search.searchChannelResultKey
import app.grainwave.livetv.tv.search.searchProgrammeResultKey
import app.grainwave.livetv.tv.sports.GameDetailMemory
import app.grainwave.livetv.tv.sports.GameDetailTvScreen
import app.grainwave.livetv.tv.sports.SportsCalendarLoad
import app.grainwave.livetv.tv.sports.SportsCalendarLoader
import app.grainwave.livetv.tv.sports.SportsCalendarMemory
import app.grainwave.livetv.tv.sports.SportsCalendarTvContent
import app.grainwave.livetv.tv.sports.SportsHubMemory
import app.grainwave.livetv.tv.sports.SportsHubTvScreen
import app.grainwave.livetv.tv.sports.TeamBrowserMemory
import app.grainwave.livetv.tv.sports.TeamBrowserTvScreen
import app.grainwave.livetv.tv.sports.TeamPageMemory
import app.grainwave.livetv.tv.sports.TeamPageTvScreen
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.zap.LastChannelTracker
import app.grainwave.livetv.zap.RepositoryZapChannelSource
import java.time.LocalDate
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

/** Which Live TV screen the root shows. Upstream navigation is not involved: this is local state. */
internal enum class LiveTvScreen {
    Guide,
    Player,
    Search,
    Settings,
    MultiView,
    Sports,
    SportsGame,
    SportsCalendar,
    TeamBrowser,
    TeamPage,
    EditGroups,
    Recordings,
    Reminders,
}

/**
 * Whether [screen] is a fullscreen Live TV playback surface that must hide the host TV top bar
 * and keep D-pad Up inside the player instead of focusing the shell menu.
 */
internal fun shouldHideHostTopBarForLiveTvScreen(screen: LiveTvScreen): Boolean =
    screen == LiveTvScreen.Player || screen == LiveTvScreen.MultiView

/**
 * Whether the active Live TV screen needs the host `TvMainShell` top navigation bar hidden and
 * unfocusable (fullscreen live/DVR player and multi-view).
 *
 * Mirrors [LiveTvBackOwnership]: written by `LiveTvHome` and read by `TvMainShell` so fullscreen
 * Live TV playback matches top-level `TvPlayerScreen` without moving Live TV out of the shell.
 */
object LiveTvHostChrome {
    var hideTopBar: Boolean by mutableStateOf(false)
}

/**
 * Who owns Back while Live TV is the shell's destination.
 *
 * `TvMainShell` registers a Back callback around every destination, and does its own routing on a
 * Back key as well. Which of the two callbacks the dispatcher runs first depends on registration
 * order, and the shell can re-register, so a screen cannot win by adding its callback last: on the
 * fullscreen player a Back press went to the shell, which moved focus to the top menu bar and left
 * the stream playing, and on the search screen Back left Live TV. The shell therefore steps aside
 * instead of racing: it disables its Back callback while [screenOwnsBack] is true, and its key
 * fallback asks the back dispatcher instead of acting, so the Live TV screen's [LiveTvBackHandler]
 * is the only Live TV Back handler for the press.
 *
 * Public because the shell lives in `androidTvApp`, which already depends on this module.
 */
object LiveTvBackOwnership {
    /**
     * True while a Live TV screen other than the guide (player, search, settings) is on screen, or
     * the guide's channel-order editor is open. Written by the Live TV root (see `LiveTvHome`) and
     * read by the shell.
     */
    var screenOwnsBack: Boolean by mutableStateOf(false)

    /**
     * True while Live TV is the shell's active route. Written by the shell seam and provided to
     * Live TV's screen-level [LiveTvBackHandler]s so a fading-out screen cannot handle Back for
     * the destination that replaced it. Defaults to true for standalone hosts without the shell.
     */
    var routeActive: Boolean by mutableStateOf(true)

    /** Whether the shell must step aside for Back: a Live TV screen owns it, or the reminder banner has focus. */
    fun ownsBack(onLiveTv: Boolean): Boolean = (onLiveTv && screenOwnsBack) || LiveReminderBannerFocus.hasFocus
}

/**
 * The Android TV Live TV destination: one `shellComposable(TvMainRoute.LiveTv.route)` in
 * `TvMainShell` renders exactly this, and nothing else in the app knows what Live TV is.
 *
 * Without an enabled gateway it shows the availability state (no gateway, not enabled for this
 * account, or still checking), unless an enabled local source opens the guide with no gateway.
 * When enabled (or on a local source) it hosts the guide, the fullscreen player, search and
 * settings, switching between them with local state. A `grainwave://livetv/tune/{channelId}` link
 * opens the fullscreen player on the channel it names.
 */
/** How long one-shot Live TV notices stay visible before clearing automatically. */
private const val LIVE_TV_NOTICE_TIMEOUT_MS: Long = 4_000L

/** Tracks a sports-originated tune so player failures can offer the next channel carrying the game. */
private data class ActiveSportsTune(
    val origin: LiveTvScreen,
    val gameId: String,
    val detailChannelId: String,
    val streamId: Int,
    val failedHandled: Boolean = false,
)

/** A recording message on screen. Compared by identity, so the same message twice restarts its timer. */
private class ShownRecordingMessage(val message: RecordingMessage)

@Composable
fun LiveTvTvRoot(
    modifier: Modifier = Modifier,
    contentTopInset: Dp = 0.dp,
    castRegistrar: LiveTvCastPlayerRegistrar? = null,
) {
    // Nothing of Live TV, not even a message, for a profile that is restricted or not known yet. This
    // disposes LiveTvHome, and with it the player, multi-view, every dialog and the shell flags it set.
    if (rememberLiveTvProfileAccess() != LiveTvProfileAccess.Allowed) {
        Box(modifier = modifier.fillMaxSize().background(LiveTvColors.Background))
        return
    }
    val availability = rememberLiveTvAvailability()
    val entry = rememberLiveTvEntry()
    val sessionProvider: SiloSessionProvider = koinInject()
    val sessionKey by remember(sessionProvider) { sessionProvider.sessionSignals }
        .collectAsState(initial = null)
    // Keep LiveTvHome mounted across transient Unknown availability flickers on the same session
    // so playback is not torn down; only unmount when definitively unavailable or signed out/switched.
    var lastGatewayStreamLimit by remember { mutableStateOf<Int?>(null) }
    var lastGatewaySessionKey by remember { mutableStateOf<String?>(null) }
    val showGatewayGuide = when {
        entry == LiveTvEntry.GatewayGuide && availability is LiveTvAvailability.Enabled -> true
        lastGatewayStreamLimit != null &&
            availability is LiveTvAvailability.Unknown &&
            sessionKey != null &&
            sessionKey == lastGatewaySessionKey &&
            entry != LiveTvEntry.LocalGuide -> true
        else -> false
    }
    val gatewayStreamLimit = (availability as? LiveTvAvailability.Enabled)?.me?.streamLimit
        ?: lastGatewayStreamLimit
        ?: 1
    LaunchedEffect(entry, availability, sessionKey) {
        when {
            entry == LiveTvEntry.GatewayGuide && availability is LiveTvAvailability.Enabled && sessionKey != null -> {
                lastGatewayStreamLimit = availability.me.streamLimit
                lastGatewaySessionKey = sessionKey
            }
            sessionKey == null ||
                sessionKey != lastGatewaySessionKey ||
                availability is LiveTvAvailability.NotEnabled ||
                availability is LiveTvAvailability.NoGateway ||
                entry == LiveTvEntry.LocalGuide -> {
                lastGatewayStreamLimit = null
                lastGatewaySessionKey = null
            }
        }
    }
    if (showGatewayGuide) {
        val homeFocusRequester = remember { FocusRequester() }
        Box(modifier = modifier) {
            LiveTvHome(
                modifier = Modifier.focusRequester(homeFocusRequester).focusGroup(),
                contentTopInset = contentTopInset,
                streamLimit = gatewayStreamLimit,
                castRegistrar = castRegistrar,
            )
            // One of two hosts (the other is the shell seam); the first composed one draws.
            LiveReminderBannerHost(restoreFocusRequester = homeFocusRequester)
        }
    } else if (entry == LiveTvEntry.LocalGuide) {
        LiveTvHome(
            modifier = modifier,
            contentTopInset = contentTopInset,
            streamLimit = 1,
            localActive = true,
            castRegistrar = castRegistrar,
        )
    } else {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(LiveTvColors.Background)
                .padding(
                    start = LiveTvDimens.SafeArea,
                    end = LiveTvDimens.SafeArea,
                    top = contentTopInset.coerceAtLeast(LiveTvDimens.SafeAreaVertical),
                    bottom = LiveTvDimens.SafeAreaVertical,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(LiveTvColors.PaneHeaderTile),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LiveTv,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    text = stringResource(R.string.livetv_nav_title),
                    style = LiveTvType.confirmTitle(),
                    color = LiveTvColors.Paper,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = availabilityMessage(availability),
                    style = LiveTvType.dialogBody(),
                    color = LiveTvColors.SecondaryText,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * The enabled Live TV surface. It owns the one [LivePlayerController] through [LiveTvPlayback], so
 * the guide preview and the fullscreen player share a single stream slot. The controller is
 * released when this leaves composition.
 *
 * On a local source ([localActive]) the gateway destinations are not offered: transitions to
 * Sports, Recordings and DVR are refused and the guide's record action is withheld.
 */
@Composable
private fun LiveTvHome(
    modifier: Modifier,
    contentTopInset: Dp,
    streamLimit: Int,
    localActive: Boolean = false,
    castRegistrar: LiveTvCastPlayerRegistrar? = null,
) {
    val viewModel: LiveTvTvViewModel = koinViewModel()
    val controller: LivePlayerController = koinInject()
    val channelSource: GuideChannelSource = koinInject()
    val reminders: ReminderService = koinInject()
    val lastChannels: LastChannelTracker = koinInject()
    val recordings: RecordingsViewModel = koinInject()
    val recordingsSource: RecordingsSource = koinInject()
    val hiddenChannels: HiddenChannels = koinInject()
    val hidden by hiddenChannels.snapshot.collectAsState()
    val guide by viewModel.state.collectAsState()
    val remindersList by reminders.reminders.collectAsState()
    val reminderKeys = remember(remindersList, localActive) {
        if (localActive) emptySet() else reminderKeysOf(remindersList)
    }
    val recordingsState by recordings.state.collectAsState()
    val scheduledRecordingKeys = remember(recordingsState, localActive) {
        if (localActive) emptySet() else scheduledRecordingKeysOf(recordingsState)
    }
    val availabilityHolder: LiveTvAvailabilityHolder = koinInject()
    val sessionProvider: SiloSessionProvider = koinInject()
    val sleepTimer: LiveSleepTimer = koinInject()
    val guideWindowLoader: GuideWindowLoader = koinInject()
    val sleepTimerState by sleepTimer.state.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Ticks every 30 s, so the now-line, the airing cell and the banner move with the clock.
    val tick = rememberGuideNowUtcMs()
    val nowUtcMs = remember(tick) { viewModel.nowUtcMs }

    val source = remember(channelSource) {
        RepositoryZapChannelSource(channelSource) { viewModel.state.value.selectedGroupId }
    }
    val playback = remember(controller) { LiveTvPlayback(scope, controller, source, lastChannels) }
    DisposableEffect(playback, context, sleepTimer) {
        onDispose {
            if (shouldClearSleepTimerOnDispose(
                    isChangingConfigurations = context.findActivity()?.isChangingConfigurations == true,
                )
            ) {
                sleepTimer.onPlaybackEnded()
            }
            playback.close()
        }
    }

    // The recording on the shared player, or null while live. Read through the controller, so a recording never reads as a channel.
    val recordingPlayback by playback.controller.recording.collectAsState()

    // Multi-view: the capability is read once per Live TV visit, and a pool lives as long as its screen.
    val preferences: LiveTvPreferences = koinInject()
    val activeSourceId by preferences.activeSourceId.collectAsState(initial = preferences.current.activeSourceId)
    val isGatewaySource = !localActive && activeSourceId == SourceId.GATEWAY.value
    val gatewayFeatures = rememberLiveTvGatewayFeatures()
    @Suppress("UNUSED_VARIABLE")
    val activeGatewayFeatures = if (localActive) emptySet() else gatewayFeatures
    val canRecord by remember(channelSource) {
        channelSource.state.map { it.capabilities.canRecord }.distinctUntilChanged()
    }.collectAsState(initial = false)
    val multiViewFourTileLayout by preferences.multiViewFourTileLayout.collectAsState(
        initial = preferences.current.multiViewFourTileLayout,
    )
    val multiViewCapability: MultiViewCapability = koinInject()
    val multiViewFactory: MultiViewPlayerPoolFactory = koinInject()
    val entitlements: Entitlements = koinInject()
    val multiViewLimits by produceState(
        initialValue = MultiViewLimits(maxTiles = 0, decoderInstances = 0, totalMemoryBytes = 0L),
        key1 = multiViewCapability,
        key2 = streamLimit,
    ) {
        value = multiViewCapability.evaluateAsync(streamLimit)
    }
    var multiView by remember { mutableStateOf<MultiViewPlayerPool?>(null) }
    var pendingMultiViewJob by remember { mutableStateOf<Job?>(null) }
    val currentMultiView by rememberUpdatedState(multiView)
    DisposableEffect(Unit) {
        onDispose { currentMultiView?.release() }
    }

    fun cancelPendingMultiView() {
        pendingMultiViewJob?.cancel()
        pendingMultiViewJob = null
    }

    var screen by remember { mutableStateOf(LiveTvScreen.Guide) }
    var backStack by remember { mutableStateOf(LiveTvBackStack()) }
    var guideReturnTarget by remember { mutableStateOf<GuideReturnTarget>(GuideReturnTarget.Channel) }
    var watchedChannelIdSinceGuide by remember { mutableStateOf<String?>(null) }
    var searchReturnFocusKey by remember { mutableStateOf<String?>(null) }
    var guideOverlayOpen by remember { mutableStateOf(false) }
    var showProScreen by remember { mutableStateOf(false) }
    var proRestorePending by remember { mutableStateOf(false) }
    var proSavedFocus by remember { mutableStateOf(false) }
    val contentFocusRequester = remember { FocusRequester() }
    var reminderNotice by remember { mutableStateOf<Int?>(null) }
    // Held true after the sleep timer fires so guide preview does not reopen a stream until a key press.
    var suppressPreviewUntilKey by remember { mutableStateOf(false) }
    // Set when the timer fires with focus in the top bar, which takes the key press that enters the guide.
    val releasePreviewOnFocus = remember { BooleanArray(1) }
    var sleepTimerStoppedNotice by remember { mutableStateOf(false) }
    var clearKeepScreenOnPending by remember { mutableStateOf(false) }
    // The outcome of the last recording action, over the guide or the player. The Recordings screen shows its own.
    var recordingNotice by remember { mutableStateOf<ShownRecordingMessage?>(null) }
    // True after Back from another Live TV screen, so the guide takes focus back on guideReturnTarget.
    var returnedToGuide by remember { mutableStateOf(false) }
    // One-shot tab focus request after choosing a non-guide section from the guide's own tab row.
    var pendingTabFocus by remember { mutableStateOf<SectionTabFocusRequest?>(null) }
    val contentHasFocus = remember { BooleanArray(1) }
    // One-shot: the Recordings list was reached from the player, so a row takes focus, the one just played if any.
    var recordingsEntry by remember { mutableStateOf<RecordingsEntry?>(null) }
    // A tune link (a reminder's Watch or SiloCast included) can arrive while Live TV is already
    // showing, so watch requestId and consume the pending request inside a LaunchedEffect (never
    // inside remember during composition, which can discard the request if composition aborts).
    val launchRequestId = LiveTvLaunch.requestId
    val profileGate: LiveTvProfileGate = koinInject()
    var activeCastLaunchId by remember { mutableStateOf<String?>(null) }
    var activeSportsTune by remember { mutableStateOf<ActiveSportsTune?>(null) }
    var sportsGameId by remember { mutableStateOf<String?>(null) }
    var teamPageLeague by remember { mutableStateOf<String?>(null) }
    var teamPageTeamId by remember { mutableStateOf<String?>(null) }
    var hostStarted by remember(context) {
        mutableStateOf(
            context.findLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) ?: true,
        )
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { /* fire-and-forget */ }
    fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && reminders.needsNotificationPermission()) {
            reminders.markPermissionRequested()
            runCatching { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    // Every screen but the guide takes Back away from the shell, and so does the guide's order editor
    // or Pro screen. Fullscreen player and multi-view also hide the host top bar so it never leaks
    // over video. Updated synchronously in transitions and via SideEffect so there is no one-frame
    // gap, and reset on dispose so leaving Live TV never strands the shell.
    fun syncHostFlags(
        nextScreen: LiveTvScreen = screen,
        nextGuideOverlayOpen: Boolean = guideOverlayOpen,
        nextShowProScreen: Boolean = showProScreen,
    ) {
        LiveTvBackOwnership.screenOwnsBack =
            nextScreen != LiveTvScreen.Guide || nextGuideOverlayOpen || nextShowProScreen
        LiveTvHostChrome.hideTopBar = shouldHideHostTopBarForLiveTvScreen(nextScreen)
    }
    SideEffect { syncHostFlags() }
    DisposableEffect(Unit) {
        onDispose {
            LiveTvBackOwnership.screenOwnsBack = false
            LiveTvHostChrome.hideTopBar = false
        }
    }

    fun openProScreen() {
        proSavedFocus = runCatching { contentFocusRequester.saveFocusedChild() }.getOrDefault(false)
        proRestorePending = true
        showProScreen = true
        syncHostFlags(nextShowProScreen = true)
    }

    fun dismissProScreen() {
        showProScreen = false
        syncHostFlags(nextShowProScreen = false)
    }

    LaunchedEffect(showProScreen) {
        if (showProScreen || !proRestorePending) return@LaunchedEffect
        proRestorePending = false
        val hadSaved = proSavedFocus
        proSavedFocus = false
        withFrameNanos { }
        if (showProScreen || contentHasFocus[0]) return@LaunchedEffect
        val restored = hadSaved && runCatching { contentFocusRequester.restoreFocusedChild() }.getOrDefault(false)
        if (!restored && !contentHasFocus[0]) {
            requestFocusWhenAttached(
                traceLabel = "proReturn",
                stopWhen = { showProScreen || contentHasFocus[0] },
            ) { contentFocusRequester }
        }
    }

    fun channelFor(channelId: Int): LiveChannel =
        LiveChannel(id = channelId, name = viewModel.state.value.findChannel(channelId.toString())?.name.orEmpty())

    fun isChannelAvailableForReturn(channelId: Int): Boolean {
        val currentGuide = viewModel.state.value
        val currentHidden = hiddenChannels.snapshot.value
        val catalogLoaded = currentGuide.groups.isNotEmpty() || !currentGuide.isLoading
        if (!catalogLoaded) {
            return !currentHidden.isChannelKeyHidden(activeSourceId, channelId.toString())
        }
        val entity = currentGuide.findChannel(channelId.toString()) ?: return false
        return !currentHidden.isChannelHidden(
            sourceId = activeSourceId,
            channelKey = channelHiddenKey(activeSourceId, entity),
            groupId = entity.groupId,
        )
    }

    fun currentBackAvailability(allowPlaybackSurfaces: Boolean = true): LiveTvBackAvailability {
        val currentAvailability = availabilityHolder.availability.value
        val gatewayAvailable = !localActive &&
            currentAvailability !is LiveTvAvailability.NotEnabled &&
            currentAvailability !is LiveTvAvailability.NoGateway
        val multiViewAvailable = multiViewLimits.isAvailable && entitlements.has(ProFeature.MULTI_VIEW)
        return LiveTvBackAvailability(
            gatewayAvailable = gatewayAvailable,
            multiViewAvailable = multiViewAvailable,
            allowPlaybackSurfaces = allowPlaybackSurfaces,
            isChannelAvailable = ::isChannelAvailableForReturn,
        )
    }

    fun currentGuideGroupIdForStack(): String =
        if (screen == LiveTvScreen.Guide) {
            viewModel.state.value.selectedGroupId
        } else {
            backStack.guideGroupId ?: viewModel.state.value.selectedGroupId
        }

    fun currentPlayerBackEntry(): LiveTvBackEntry.Player? {
        val channel = playback.currentChannel()
            ?: playback.lastShownChannelId()?.toIntOrNull()?.let(::channelFor)
            ?: return null
        return LiveTvBackEntry.Player(channelId = channel.id, channelName = channel.name)
    }

    fun captureMultiViewSnapshot(
        pool: MultiViewPlayerPool,
        focusedSlot: Int = pool.focusedIndex.value,
    ): LiveTvBackEntry.MultiView? {
        val tiles = (0 until pool.tileCount).mapNotNull { slot ->
            val channel = pool.state(slot).value.channelOrNull() ?: return@mapNotNull null
            MultiViewTileSnapshot(slot = slot, channelId = channel.id, channelName = channel.name)
        }
        if (tiles.isEmpty()) return null
        return LiveTvBackEntry.MultiView(
            tiles = tiles,
            focusedSlot = focusedSlot,
            fourTileLayout = multiViewFourTileLayout,
        )
    }

    fun syncSportsBackIds(nextScreen: LiveTvScreen, nextStack: LiveTvBackStack) {
        if (nextScreen != LiveTvScreen.SportsGame) {
            sportsGameId = nextStack.latestSportsGameId()
        }
        if (nextScreen != LiveTvScreen.TeamPage) {
            val savedTeam = nextStack.latestTeamPage()
            teamPageLeague = savedTeam?.league
            teamPageTeamId = savedTeam?.teamId
        }
    }

    fun transitionTo(next: LiveTvScreen, nextStack: LiveTvBackStack) {
        // Gateway destinations stay unreachable on a local source.
        if (localActive && (next == LiveTvScreen.Sports || next == LiveTvScreen.SportsGame ||
                next == LiveTvScreen.SportsCalendar || next == LiveTvScreen.TeamBrowser ||
                next == LiveTvScreen.TeamPage || next == LiveTvScreen.Recordings ||
                next == LiveTvScreen.Reminders)) return
        if (shouldEndSleepTimerOnScreenChange(from = screen, to = next)) {
            sleepTimer.onPlaybackEnded()
        }
        if (next != LiveTvScreen.Guide) {
            sleepTimerStoppedNotice = false
        }
        // Any transition away from MultiView (other than fullscreenTile, which already nulled
        // multiView after handing off the surviving controller) releases the pool and its slots.
        if (next != LiveTvScreen.MultiView) {
            cancelPendingMultiView()
            multiView?.release()
            multiView = null
        }
        // The guide's preview target means nothing once the guide is gone.
        if (screen == LiveTvScreen.Guide && next != LiveTvScreen.Guide) viewModel.clearPreview()
        // Guide-only channel history is for the guide -> multi-view/player handoff; clear it
        // whenever leaving for any non-player destination.
        if (next != LiveTvScreen.Guide && next != LiveTvScreen.Player && next != LiveTvScreen.MultiView) {
            playback.clearGuideHistory()
        }
        if (next != LiveTvScreen.Player) {
            activeCastLaunchId = null
            activeSportsTune = null
        }
        if (next != LiveTvScreen.Search) {
            searchReturnFocusKey = null
        }
        backStack = nextStack
        syncSportsBackIds(nextScreen = next, nextStack = nextStack)
        returnedToGuide = false
        pendingTabFocus = null
        contentHasFocus[0] = false
        recordingsEntry = null
        screen = next
        syncHostFlags(nextScreen = next)
    }

    fun showGuide(
        returnTarget: GuideReturnTarget = GuideReturnTarget.Channel,
        preferredGroupId: String? = backStack.guideGroupId,
    ) {
        val watchedChannelId = watchedChannelIdSinceGuide
        watchedChannelIdSinceGuide = null
        activeCastLaunchId = null
        activeSportsTune = null
        cancelPendingMultiView()
        multiView?.release()
        multiView = null
        playback.cancelPending()
        if (shouldEndSleepTimerOnScreenChange(from = screen, to = LiveTvScreen.Guide)) {
            sleepTimer.onPlaybackEnded()
        }
        backStack = backStack.clear()
        syncSportsBackIds(nextScreen = LiveTvScreen.Guide, nextStack = backStack)
        searchReturnFocusKey = null
        pendingTabFocus = null
        contentHasFocus[0] = false
        recordingsEntry = null
        guideReturnTarget = returnTarget
        screen = LiveTvScreen.Guide
        returnedToGuide = true
        syncHostFlags(nextScreen = LiveTvScreen.Guide)
        if (watchedChannelId != null) {
            viewModel.returnToChannel(watchedChannelId, preferredGroupId)
        } else if (preferredGroupId != null &&
            viewModel.state.value.selectedGroupId != preferredGroupId &&
            viewModel.state.value.groups.any { it.id == preferredGroupId }
        ) {
            viewModel.selectGroup(preferredGroupId)
        }
    }

    /**
     * Stops the shared player, waits for any live-pause teardown, and opens a fresh multi-view
     * pool with [tiles] and [focusedSlot]. Shared between fresh opens and Back restores so two
     * streams never occupy the same slot.
     */
    fun launchMultiViewPool(
        tiles: List<MultiViewTileSnapshot>,
        focusedSlot: Int,
        nextStack: LiveTvBackStack,
        fourTileLayoutToRestore: MultiViewFourTileLayout? = null,
    ) {
        if (!multiViewLimits.isAvailable || tiles.isEmpty()) return
        cancelPendingMultiView()
        multiView?.release()
        multiView = null
        val originScreen = screen
        val activeController = playback.controller
        playback.cancelPending()
        playback.clearGuideHistory()
        playback.stopPreview()
        var launchedJob: Job? = null
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                activeController.awaitTimeshiftEnd()
                if (screen != originScreen ||
                    !hostStarted ||
                    playback.closed ||
                    playback.controller !== activeController ||
                    activeController.state.value != LiveState.Idle ||
                    playback.zapPending ||
                    showProScreen ||
                    !multiViewLimits.isAvailable
                ) {
                    return@launch
                }
                if (fourTileLayoutToRestore != null && fourTileLayoutToRestore != multiViewFourTileLayout) {
                    preferences.setMultiViewFourTileLayout(fourTileLayoutToRestore)
                }
                val pool = multiViewFactory.create(multiViewLimits.maxTiles)
                val activeTiles = tiles.filter { it.slot in 0 until pool.tileCount }
                if (activeTiles.isEmpty()) {
                    pool.release()
                    return@launch
                }
                val targetFocus = activeTiles.firstOrNull { it.slot == focusedSlot }?.slot ?: activeTiles.first().slot
                LivePerf.mark(
                    "multiview_open tiles=${activeTiles.size} maxTiles=${pool.tileCount} ids=${activeTiles.joinToString(",") { it.channelId.toString() }}",
                )
                pool.focus(targetFocus)
                activeTiles.forEach { tile ->
                    pool.tune(tile.slot, LiveChannel(id = tile.channelId, name = tile.channelName))
                }
                suppressPreviewUntilKey = false
                sleepTimerStoppedNotice = false
                watchedChannelIdSinceGuide = activeTiles.firstOrNull { it.slot == targetFocus }?.channelId?.toString()
                    ?: activeTiles.first().channelId.toString()
                sleepTimer.onEnteredMultiView(activeTiles.associate { it.slot to it.channelId })
                multiView = pool
                transitionTo(LiveTvScreen.MultiView, nextStack)
            } finally {
                if (launchedJob != null && pendingMultiViewJob === launchedJob) {
                    pendingMultiViewJob = null
                }
            }
        }
        if (job.isActive) {
            launchedJob = job
            pendingMultiViewJob = job
        }
    }

    fun popBack(allowPlaybackSurfaces: Boolean = true) {
        val availability = currentBackAvailability(allowPlaybackSurfaces = allowPlaybackSurfaces)
        var current = backStack
        while (true) {
            val popped = current.pop(availability)
            when (val target = popped.target) {
                is LiveTvBackEntry.Guide -> {
                    showGuide(returnTarget = target.returnTarget, preferredGroupId = target.groupId)
                    return
                }

                is LiveTvBackEntry.Player -> {
                    cancelPendingMultiView()
                    if (multiView != null) {
                        multiView?.release()
                        multiView = null
                        sleepTimer.onLeftMultiView(survivingSlot = null)
                    }
                    suppressPreviewUntilKey = false
                    sleepTimerStoppedNotice = false
                    activeCastLaunchId = null
                    activeSportsTune = null
                    val resolvedName = target.channelName.ifBlank {
                        viewModel.state.value.findChannel(target.channelId.toString())?.name.orEmpty()
                    }
                    val channel = LiveChannel(id = target.channelId, name = resolvedName)
                    watchedChannelIdSinceGuide = channel.id.toString()
                    viewModel.onGuideFirstPaint()
                    transitionTo(LiveTvScreen.Player, popped.stack)
                    playback.enter(channel)
                    return
                }

                is LiveTvBackEntry.MultiView -> {
                    val restored = resolveRestoredMultiView(
                        entry = target,
                        maxTiles = multiViewLimits.maxTiles,
                        isChannelAvailable = ::isChannelAvailableForReturn,
                    )
                    if (restored == null) {
                        current = popped.stack
                        continue
                    }
                    backStack = popped.stack
                    launchMultiViewPool(
                        tiles = restored.tiles,
                        focusedSlot = restored.focusedSlot,
                        nextStack = popped.stack,
                        fourTileLayoutToRestore = restored.fourTileLayout,
                    )
                    return
                }

                is LiveTvBackEntry.Search -> {
                    playback.cancelPending()
                    transitionTo(LiveTvScreen.Search, popped.stack)
                    searchReturnFocusKey = target.focusedResultKey
                    return
                }

                LiveTvBackEntry.Sports -> {
                    playback.cancelPending()
                    transitionTo(LiveTvScreen.Sports, popped.stack)
                    return
                }

                is LiveTvBackEntry.SportsGame -> {
                    playback.cancelPending()
                    sportsGameId = target.gameId
                    transitionTo(LiveTvScreen.SportsGame, popped.stack)
                    return
                }

                LiveTvBackEntry.SportsCalendar -> {
                    playback.cancelPending()
                    transitionTo(LiveTvScreen.SportsCalendar, popped.stack)
                    return
                }

                LiveTvBackEntry.TeamBrowser -> {
                    playback.cancelPending()
                    transitionTo(LiveTvScreen.TeamBrowser, popped.stack)
                    return
                }

                is LiveTvBackEntry.TeamPage -> {
                    playback.cancelPending()
                    teamPageLeague = target.league
                    teamPageTeamId = target.teamId
                    transitionTo(LiveTvScreen.TeamPage, popped.stack)
                    return
                }

                is LiveTvBackEntry.Recordings -> {
                    playback.cancelPending()
                    transitionTo(LiveTvScreen.Recordings, popped.stack)
                    recordingsEntry = target.focusRecordingId?.let(::RecordingsEntry)
                    return
                }

                LiveTvBackEntry.Reminders -> {
                    playback.cancelPending()
                    transitionTo(LiveTvScreen.Reminders, popped.stack)
                    return
                }
            }
        }
    }

    // Pressing Home stops the activity without disposing LiveTvHome. Release active live,
    // recording and multi-view streams on ON_STOP so gateway stream slots and audio stop at once,
    // and move off fullscreen playback surfaces so resume lands on a sane screen. The one exception is
    // a pause covered by the screensaver, which LivePauseKeeper holds until the viewer is back.
    fun clearKeepScreenOnWindowFlag() {
        val window = context.findActivity()?.window ?: return
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.post {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    val endStoppedPlayback by rememberUpdatedState {
        sleepTimer.onPlaybackEnded()
        cancelPendingMultiView()
        val wasRecording = playback.controller.recording.value != null
        if (!wasRecording && screen == LiveTvScreen.Player) {
            playback.lastShownChannelId()?.let { watchedChannelIdSinceGuide = it }
        }
        val pool = currentMultiView
        if (pool != null) {
            pool.state(pool.focusedIndex.value).value.channelIdOrNull()?.toString()
                ?.let { watchedChannelIdSinceGuide = it }
            pool.release()
            multiView = null
        }
        playback.cancelPending()
        if (wasRecording) {
            playback.closeRecording()
        } else {
            playback.stopPreview()
        }
        if (screen == LiveTvScreen.MultiView || screen == LiveTvScreen.Player) {
            activeCastLaunchId = null
            activeSportsTune = null
            popBack(allowPlaybackSurfaces = false)
        }
    }
    val pauseKeeper = remember(scope) { LivePauseKeeper(scope) { endStoppedPlayback() } }
    var pauseRedrawJob by remember { mutableStateOf<Job?>(null) }
    fun cancelPauseRedraw() {
        pauseRedrawJob?.cancel()
        pauseRedrawJob = null
    }
    val onHostStop by rememberUpdatedState {
        if ((context.findLifecycleOwner() as? Activity)?.isChangingConfigurations == true) return@rememberUpdatedState
        hostStarted = false
        cancelPauseRedraw()
        val timeshift = playback.controller.timeshift
        // Anything but the player's own pause, another screen included, counts as nothing to keep.
        fun shownOn(current: LiveTvScreen, value: LiveTimeshift): LiveTimeshift =
            if (current == LiveTvScreen.Player) value else LiveTimeshift.Unavailable
        val kept = pauseKeeper.onHostStop(
            shown = shownOn(screen, timeshift.value),
            changes = combine(snapshotFlow { screen }, timeshift) { current, value -> shownOn(current, value) },
            interactive = context.getSystemService(PowerManager::class.java)?.isInteractive != false,
        )
        if (kept) {
            cancelPendingMultiView()
            playback.cancelPending()
            // A pause still being set up must stay a pause if it fails, not go back to playing live.
            playback.controller.holdPause()
        } else {
            endStoppedPlayback()
        }
    }
    val onHostStart by rememberUpdatedState {
        hostStarted = true
        cancelPauseRedraw()
        val wasSleepTimerRunning = sleepTimer.state.value is LiveSleepTimerState.Running
        sleepTimer.recheck()
        val firedOnRecheck = wasSleepTimerRunning && sleepTimer.state.value is LiveSleepTimerState.Off
        if (pauseKeeper.onHostStart() && !firedOnRecheck) {
            val job = scope.launch {
                val self = coroutineContext[Job]
                try {
                    if (playback.awaitVideoSurface() && hostStarted) {
                        playback.redrawHeldPicture()
                    }
                } finally {
                    if (pauseRedrawJob === self) {
                        pauseRedrawJob = null
                    }
                }
            }
            if (job.isActive) {
                pauseRedrawJob = job
            }
        }
    }
    val onHostResume by rememberUpdatedState {
        if (clearKeepScreenOnPending || (screen == LiveTvScreen.Guide && suppressPreviewUntilKey)) {
            clearKeepScreenOnPending = false
            clearKeepScreenOnWindowFlag()
        }
    }
    val handleSleepTimerFired by rememberUpdatedState {
        pauseKeeper.cancel()
        cancelPauseRedraw()
        cancelPendingMultiView()
        val pool = currentMultiView
        val multiViewChannelId = pool?.let { activePool ->
            val focusedSlot = activePool.focusedIndex.value
            activePool.state(focusedSlot).value.channelIdOrNull()?.toString()
        }
        val lastChannelId = multiViewChannelId ?: playback.lastShownChannelId()
        if (activeCastLaunchId != null) {
            castRegistrar?.returnControlToTv()
        }
        playback.cancelPending()
        if (playback.controller.recording.value != null) {
            playback.closeRecording()
        } else {
            playback.stopPreview()
        }
        if (pool != null) {
            pool.release()
            multiView = null
        }
        activeCastLaunchId = null
        activeSportsTune = null
        proRestorePending = false
        proSavedFocus = false
        showProScreen = false
        suppressPreviewUntilKey = true
        releasePreviewOnFocus[0] = screen == LiveTvScreen.Guide && !contentHasFocus[0]
        sleepTimerStoppedNotice = true
        clearKeepScreenOnPending = true
        clearKeepScreenOnWindowFlag()
        if (screen != LiveTvScreen.Guide) {
            if (lastChannelId != null) watchedChannelIdSinceGuide = lastChannelId
            showGuide(returnTarget = GuideReturnTarget.Channel, preferredGroupId = backStack.guideGroupId)
        } else {
            syncHostFlags(nextShowProScreen = false)
        }
    }
    LaunchedEffect(sleepTimer) {
        // Immediate, so a timer that ran out behind the screensaver ends the pause before ON_START redraws it.
        launch(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            sleepTimer.events.collect { event ->
                when (event) {
                    // Nothing plays behind search, so a timer that ends there just ends.
                    is LiveSleepTimerEvent.Fired -> if (screen != LiveTvScreen.Search) handleSleepTimerFired()
                }
            }
        }
        sleepTimer.recheck()
    }
    DisposableEffect(context, pauseKeeper) {
        val appContext = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_DREAMING_STARTED -> pauseKeeper.onDreamStarted()
                    Intent.ACTION_DREAMING_STOPPED -> pauseKeeper.onDreamStopped()
                    Intent.ACTION_SCREEN_OFF -> pauseKeeper.onScreenOff()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DREAMING_STARTED)
            addAction(Intent.ACTION_DREAMING_STOPPED)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            appContext.unregisterReceiver(receiver)
            cancelPauseRedraw()
            pauseKeeper.cancel()
        }
    }
    DisposableEffect(context) {
        val lifecycle = context.findLifecycleOwner()?.lifecycle
        if (lifecycle == null) {
            hostStarted = true
            return@DisposableEffect onDispose {}
        }
        hostStarted = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> onHostStart()
                Lifecycle.Event.ON_RESUME -> onHostResume()
                Lifecycle.Event.ON_STOP -> onHostStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun openPlayerInternal(
        channel: LiveChannel,
        origin: LiveTvBackEntry? = null,
        sportsTune: ActiveSportsTune? = null,
    ) {
        suppressPreviewUntilKey = false
        sleepTimerStoppedNotice = false
        activeCastLaunchId = null
        activeSportsTune = sportsTune
        watchedChannelIdSinceGuide = channel.id.toString()
        viewModel.onGuideFirstPaint()
        // A tune made while the player is already up (next channel offer) keeps the stack as-is.
        val nextStack = if (screen == LiveTvScreen.Player) {
            backStack
        } else {
            val entry = origin ?: when (screen) {
                LiveTvScreen.Guide -> LiveTvBackEntry.Guide(GuideReturnTarget.Channel, currentGuideGroupIdForStack())
                LiveTvScreen.Sports -> LiveTvBackEntry.Sports
                LiveTvScreen.SportsGame -> sportsGameId?.let(LiveTvBackEntry::SportsGame)
                LiveTvScreen.TeamPage -> if (!teamPageLeague.isNullOrBlank() && !teamPageTeamId.isNullOrBlank()) {
                    LiveTvBackEntry.TeamPage(teamPageLeague!!, teamPageTeamId!!)
                } else {
                    null
                }
                LiveTvScreen.Search -> LiveTvBackEntry.Search(focusedResultKey = null)
                else -> null
            }
            if (entry != null) backStack.push(entry) else backStack
        }
        transitionTo(LiveTvScreen.Player, nextStack)
        playback.enter(channel)
    }

    fun openPlayer(channel: LiveChannel) {
        openPlayerInternal(channel, origin = null, sportsTune = null)
    }

    fun openCastPlayer(channel: LiveChannel, castLaunchId: String?) {
        suppressPreviewUntilKey = false
        sleepTimerStoppedNotice = false
        activeCastLaunchId = castLaunchId
        activeSportsTune = null
        proRestorePending = false
        proSavedFocus = false
        showProScreen = false
        watchedChannelIdSinceGuide = channel.id.toString()
        viewModel.onGuideFirstPaint()
        val nextStack = backStack.resetToGuide(
            returnTarget = GuideReturnTarget.Channel,
            groupId = currentGuideGroupIdForStack(),
        )
        transitionTo(LiveTvScreen.Player, nextStack)
        playback.enter(channel)
    }

    /** Back in the live player: pops the back stack to the screen that opened it. */
    fun closePlayer() {
        if (recordingPlayback == null) {
            playback.lastShownChannelId()?.let { watchedChannelIdSinceGuide = it }
        }
        playback.cancelPending()
        popBack()
    }

    /**
     * Opens multi-view with [channels] (capped to the pool's tile budget). The shared controller
     * stops first and waits for any live-pause session teardown, so its stream does not count
     * against the account next to the tiles'.
     */
    fun openMultiViewChannels(channels: List<LiveChannel>, fromSports: Boolean = false) {
        if (!multiViewLimits.isAvailable || channels.isEmpty()) return
        if (!entitlements.has(ProFeature.MULTI_VIEW)) {
            openProScreen()
            return
        }
        val nextStack = when {
            fromSports -> backStack.push(LiveTvBackEntry.Sports)
            screen == LiveTvScreen.Player -> currentPlayerBackEntry()?.let(backStack::push) ?: backStack
            else -> backStack.push(LiveTvBackEntry.Guide(GuideReturnTarget.Channel, currentGuideGroupIdForStack()))
        }
        val tiles = channels.take(multiViewLimits.maxTiles).mapIndexed { slot, channel ->
            MultiViewTileSnapshot(slot = slot, channelId = channel.id, channelName = channel.name)
        }
        launchMultiViewPool(
            tiles = tiles,
            focusedSlot = 0,
            nextStack = nextStack,
        )
    }

    /**
     * Opens multi-view with [target] (and [playing] when there is one). The shared controller stops
     * first, so its stream does not count against the account next to the tiles'.
     */
    fun openMultiViewWith(target: LiveChannel, playing: LiveChannel?) {
        openMultiViewChannels(initialMultiViewChannels(playing, target), fromSports = false)
    }

    fun openMultiView(target: LiveChannel) {
        openMultiViewWith(target, playing = playback.currentChannel())
    }

    fun openMultiViewFromGuide(channel: LiveChannelEntity) {
        channel.channelId.toIntOrNull()?.let { id ->
            val target = channelFor(id)
            openMultiViewWith(target, playing = playback.guideChannelBefore(target.id))
        }
    }

    /** Back in multi-view: every tile is released and the caller's origin screen is shown. */
    fun exitMultiView() {
        multiView?.let { pool ->
            pool.state(pool.focusedIndex.value).value.channelIdOrNull()?.toString()
                ?.let { watchedChannelIdSinceGuide = it }
        }
        cancelPendingMultiView()
        multiView?.release()
        multiView = null
        sleepTimer.onLeftMultiView(survivingSlot = null)
        popBack()
    }

    /** Play/Pause on a tile: that tile's controller keeps playing fullscreen; the other tiles are released. */
    fun fullscreenTile(slot: Int) {
        cancelPendingMultiView()
        val pool = multiView ?: return
        val snapshot = captureMultiViewSnapshot(pool, focusedSlot = slot)
        val survivorChannelId = pool.state(slot).value.channelIdOrNull()?.toString()
        multiView = null
        val survivor = pool.leave(slot)
        if (survivor == null) {
            sleepTimer.onLeftMultiView(survivingSlot = null)
            popBack()
            return
        }
        sleepTimer.onLeftMultiView(survivingSlot = slot)
        playback.adopt(survivor)
        watchedChannelIdSinceGuide = survivorChannelId ?: playback.lastShownChannelId()
        val nextStack = snapshot?.let(backStack::push) ?: backStack
        transitionTo(LiveTvScreen.Player, nextStack)
    }

    fun saveReminder(channelId: String, programme: GuideProgrammeDto) {
        scope.launch {
            val saved = reminders.addReminder(
                Reminder(
                    kind = ReminderKind.PROGRAMME,
                    refId = programme.id,
                    channelId = channelId,
                    startUtc = programme.start,
                    title = programme.title,
                ),
            )
            reminderNotice = if (saved) R.string.livetv_root_reminder_saved else R.string.livetv_root_reminder_failed
            if (saved) requestNotificationPermissionOnce()
        }
    }

    fun tuneFirstChannel() {
        scope.launch {
            val first = lowestNumberedChannel(channelSource) ?: return@launch
            first.channelId.toIntOrNull()?.let { id -> openPlayer(LiveChannel(id = id, name = first.name)) }
        }
    }

    /**
     * Record from the channel menu: plain Record uses [fallbackToOnNow] = true so a past cell records
     * what is on air now; "Record with extra time" uses false so a programme that ended while the
     * dialog was open is not replaced silently by the next.
     */
    fun recordChannel(
        channel: LiveChannelEntity,
        programme: GuideProgrammeDto?,
        padding: RecordingPadding?,
        fallbackToOnNow: Boolean = true,
    ) {
        val channelId = channel.channelId.toIntOrNull() ?: return
        when (
            val decision = guideRecordDecision(
                channelId = channelId,
                programme = programme,
                programmesOnChannel = guide.programmesByChannel[channelId].orEmpty(),
                nowMs = System.currentTimeMillis(),
                padding = padding ?: preferences.current.recordingPadding,
                paddingSupported = recordings.state.value.canPadRecordings,
                fallbackToOnNow = fallbackToOnNow,
            )
        ) {
            is GuideRecordDecision.Schedule -> recordings.schedule(decision.request)
            GuideRecordDecision.ProgrammeEnded ->
                recordingNotice = ShownRecordingMessage(RecordingMessage(RecordingMessageKind.ProgrammeEnded))
            GuideRecordDecision.NothingOnAir ->
                reminderNotice = R.string.livetv_recording_nothing_to_record
        }
    }

    val currentScreen by rememberUpdatedState(screen)
    LaunchedEffect(recordings, localActive, availabilityHolder, sessionProvider, profileGate) {
        if (localActive) return@LaunchedEffect
        recordingsAvailabilitySignal(
            availability = availabilityHolder.availability,
            sessionSignals = sessionProvider.sessionSignals,
            profileAccess = profileGate.access,
        ).collect { key ->
            // RecordingsTvScreen and LiveTvPlayerHost refresh themselves when they are on screen.
            if (key != null && currentScreen != LiveTvScreen.Recordings && currentScreen != LiveTvScreen.Player) {
                recordings.refresh()
            }
        }
    }

    /** Opens the player on a recording whose signed URL the Recordings screen has. */
    fun playRecording(recording: RecordingDto, response: RecordingPlayResponse) {
        sleepTimer.onPlaybackEnded()
        suppressPreviewUntilKey = false
        sleepTimerStoppedNotice = false
        playback.playRecording(
            title = recording.title.orEmpty().ifBlank { recording.channelName.orEmpty() },
            url = response.url,
            hls = response.kind == RecordingPlaybackKind.HLS,
            expiresAtMs = parseGuideInstantMs(response.expiresAt),
            refresh = {
                when (val result = recordingsSource.play(recording.id)) {
                    is GatewayResult.Success -> result.data.toPlayTarget()
                    else -> null
                }
            },
            capturedDurationMs = recordingCapturedDurationMs(recording),
        )
        transitionTo(
            LiveTvScreen.Player,
            backStack.push(LiveTvBackEntry.Recordings(focusRecordingId = recording.id)),
        )
    }

    /** Back from a recording: its stream closes and the Recordings list is shown again. */
    fun closeRecording() {
        playback.closeRecording()
        popBack()
    }

    // Recording outcomes show over whatever is on screen, the player included. The Recordings screen
    // collects the same events and shows them itself.
    LaunchedEffect(recordings) {
        var followUp: Job? = null
        recordings.events.collect { event ->
            val nowMs = System.currentTimeMillis()
            if (event is RecordingsEvent.Scheduled && event.recording.isDueAt(nowMs)) {
                followUp?.cancel()
                followUp = launch {
                    delay(RECORDING_FOLLOW_UP_REFRESH_MS)
                    recordings.refresh()
                }
            }
            if (screen != LiveTvScreen.Recordings && event !is RecordingsEvent.PlayFailed) {
                recordingMessageFor(event, nowMs) { formatRecordingTime(it, context) }
                    ?.let { recordingNotice = ShownRecordingMessage(it) }
            }
        }
    }
    LaunchedEffect(recordingNotice) {
        if (recordingNotice != null) {
            delay(RECORDING_MESSAGE_TIMEOUT_MS)
            recordingNotice = null
        }
    }

    LaunchedEffect(launchRequestId) {
        val req = LiveTvLaunch.takeRequestWhenAllowed(profileGate) ?: return@LaunchedEffect
        val resolvedName = req.channelName?.takeIf { it.isNotBlank() }
            ?: viewModel.state.value.findChannel(req.channelId.toString())?.name.orEmpty()
        openCastPlayer(
            channel = LiveChannel(id = req.channelId, name = resolvedName),
            castLaunchId = req.castLaunchId,
        )
    }

    // Sports: the hub is one shared ViewModel for this Live TV visit; a game's detail ViewModel is built per game id.
    // koinInject remembers its result, so the factory-built hub lives as long as this composition.
    val sportsHub: SportsHubViewModel = koinInject()
    val sportsSource: SportsSource = koinInject()
    val sportsPlayback: SportsPlaybackHelper = koinInject()
    val sportsScheduleState by remember(sportsSource, isGatewaySource) {
        if (isGatewaySource) sportsSource.scheduleState else flowOf(SportsScheduleState.Loading)
    }.collectAsState(initial = SportsScheduleState.Loading)
    val followedLiveGames = remember(sportsScheduleState, isGatewaySource) {
        if (isGatewaySource) liveFollowedGames(sportsScheduleState.scheduleOrNull) else emptyList()
    }
    var loadingSportsMultiView by remember { mutableStateOf(false) }
    var sportsHubNotice by remember { mutableStateOf<Int?>(null) }
    val sportsHubMemory = remember { SportsHubMemory() }
    val teamBrowserMemory = remember { TeamBrowserMemory() }
    val teamPageMemory = remember(teamPageLeague, teamPageTeamId) { TeamPageMemory() }
    val sportsCalendarMemory = remember { SportsCalendarMemory() }
    val gameDetailMemory = remember(sportsGameId) { GameDetailMemory() }
    val remindedGameIds = remember(remindersList) {
        remindersList.filter { it.kind == ReminderKind.PROGRAMME }.mapTo(HashSet()) { it.refId }
    }
    val gameDetail = remember(sportsGameId) {
        sportsGameId?.let { id ->
            GameDetailViewModel(gameId = id, repository = sportsSource, preferences = preferences, playback = sportsPlayback, scope = scope)
        }
    }
    DisposableEffect(gameDetail) {
        onDispose { gameDetail?.close() }
    }
    var sportsNotice by remember { mutableStateOf<Int?>(null) }
    val gameDetailState = gameDetail?.let { it.state.collectAsState().value }
    val gameReminded = remember(gameDetailState?.game?.id, remindersList) {
        val gameId = gameDetailState?.game?.id ?: return@remember false
        remindersList.any { it.kind == ReminderKind.PROGRAMME && it.refId == gameId }
    }

    // Clear one-shot notices automatically while their owning screen is visible, and clear stale
    // notices on screen changes while keeping player-emitted sports notices until return.
    LaunchedEffect(reminderNotice, screen) {
        if (reminderNotice != null && screen == LiveTvScreen.Guide) {
            delay(LIVE_TV_NOTICE_TIMEOUT_MS)
            reminderNotice = null
        }
    }
    LaunchedEffect(sportsNotice, screen) {
        if (sportsNotice != null && screen == LiveTvScreen.SportsGame) {
            delay(LIVE_TV_NOTICE_TIMEOUT_MS)
            sportsNotice = null
        }
    }
    LaunchedEffect(sportsHubNotice, screen) {
        if (sportsHubNotice != null && screen == LiveTvScreen.Sports) {
            delay(LIVE_TV_NOTICE_TIMEOUT_MS)
            sportsHubNotice = null
        }
    }
    LaunchedEffect(screen) {
        if (screen != LiveTvScreen.Guide) reminderNotice = null
        if (screen != LiveTvScreen.SportsGame && screen != LiveTvScreen.Player) sportsNotice = null
        if (screen != LiveTvScreen.Sports && screen != LiveTvScreen.Player) sportsHubNotice = null
    }
    LaunchedEffect(sleepTimerStoppedNotice, hostStarted, suppressPreviewUntilKey, screen) {
        if (!sleepTimerStoppedNotice) return@LaunchedEffect
        if (screen != LiveTvScreen.Guide) {
            sleepTimerStoppedNotice = false
            return@LaunchedEffect
        }
        if (hostStarted && !suppressPreviewUntilKey) {
            delay(LIVE_TV_NOTICE_TIMEOUT_MS)
            sleepTimerStoppedNotice = false
        }
    }

    // Keep followed-team live games current when multi-view opens directly from the guide or player.
    LaunchedEffect(screen, isGatewaySource) {
        if (screen != LiveTvScreen.Sports) {
            sportsHubNotice = null
        }
        if (screen == LiveTvScreen.MultiView && isGatewaySource) {
            sportsSource.refreshFollowsIfDue()
            if (sportsSource.scheduleState.value.scheduleOrNull == null) {
                sportsSource.refreshSchedule()
            } else {
                sportsSource.refreshLive()
            }
        }
    }

    fun openFollowedLiveMultiViewFromSports() {
        if (!isGatewaySource || !multiViewLimits.isAvailable || loadingSportsMultiView) return
        if (!entitlements.has(ProFeature.MULTI_VIEW)) {
            openProScreen()
            return
        }
        val games = followedLiveGames
        if (games.isEmpty()) return
        sportsHubNotice = null
        loadingSportsMultiView = true
        scope.launch {
            try {
                val resolved = resolveFollowedLiveMultiViewChannels(
                    games = games,
                    maxTiles = multiViewLimits.maxTiles,
                    sportsSource = sportsSource,
                    playback = sportsPlayback,
                    hidden = hiddenChannels.currentSnapshot(),
                    groupIdsByChannel = guide.channels.mapNotNull { entity ->
                        entity.channelId.substringAfterLast(':').toIntOrNull()?.let { it to entity.groupId }
                    }.toMap(),
                )
                if (screen != LiveTvScreen.Sports) return@launch
                if (resolved.isEmpty()) {
                    sportsHubNotice = R.string.multi_view_sports_preset_no_channels
                } else {
                    openMultiViewChannels(resolved, fromSports = true)
                }
            } finally {
                loadingSportsMultiView = false
            }
        }
    }

    fun tuneSportsChannel(
        origin: LiveTvScreen,
        gameId: String,
        channelId: String,
        channelName: String,
        streamId: Int,
    ) {
        openPlayerInternal(
            channel = LiveChannel(id = streamId, name = channelName),
            sportsTune = ActiveSportsTune(
                origin = origin,
                gameId = gameId,
                detailChannelId = channelId,
                streamId = streamId,
            ),
        )
    }

    fun tuneSportsGame(event: SportsHubEvent.Tune) {
        tuneSportsChannel(
            origin = LiveTvScreen.Sports,
            gameId = event.gameId,
            channelId = event.channelId,
            channelName = event.channelName,
            streamId = event.streamId,
        )
    }

    fun openSportsGame(gameId: String) {
        val origin = when (screen) {
            LiveTvScreen.TeamPage -> if (!teamPageLeague.isNullOrBlank() && !teamPageTeamId.isNullOrBlank()) {
                LiveTvBackEntry.TeamPage(teamPageLeague!!, teamPageTeamId!!)
            } else {
                LiveTvBackEntry.Sports
            }
            LiveTvScreen.SportsCalendar -> LiveTvBackEntry.SportsCalendar
            else -> LiveTvBackEntry.Sports
        }
        sportsGameId = gameId
        transitionTo(LiveTvScreen.SportsGame, backStack.push(origin))
    }

    fun saveSportsReminder(game: ScheduleGameDto, channelId: String) {
        scope.launch {
            val saved = reminders.addReminder(
                Reminder(
                    kind = ReminderKind.PROGRAMME,
                    refId = game.id,
                    channelId = channelId,
                    startUtc = game.startUtc,
                    title = game.title,
                ),
            )
            val notice = if (saved) R.string.livetv_root_reminder_saved else R.string.livetv_root_reminder_failed
            if (saved) requestNotificationPermissionOnce()
            when (screen) {
                LiveTvScreen.Sports -> sportsHubNotice = notice
                LiveTvScreen.SportsGame -> sportsNotice = notice
                else -> reminderNotice = notice
            }
        }
    }

    fun removeHubReminder(gameId: String) {
        scope.launch {
            val removed = reminders.removeReminder(ReminderKind.PROGRAMME, gameId)
            if (!removed) sportsHubNotice = R.string.livetv_root_reminder_failed
        }
    }

    fun openTeamPage(league: String, teamId: String) {
        val origin = if (screen == LiveTvScreen.Sports) LiveTvBackEntry.Sports else LiveTvBackEntry.TeamBrowser
        teamPageLeague = league
        teamPageTeamId = teamId
        transitionTo(LiveTvScreen.TeamPage, backStack.push(origin))
    }

    /** Reminder toggle from game detail: removes if already reminded, else sets on first playable channel. */
    fun remindSportsGame() {
        val state = gameDetail?.state?.value ?: return
        val game = state.game ?: return
        val alreadyReminded = reminders.reminders.value.any {
            it.kind == ReminderKind.PROGRAMME && it.refId == game.id
        }
        if (alreadyReminded) {
            scope.launch {
                val removed = reminders.removeReminder(ReminderKind.PROGRAMME, game.id)
                if (!removed) sportsNotice = R.string.livetv_root_reminder_failed
            }
            return
        }
        val channelId = sportsPlayback.tuneOrder(state.channels).firstOrNull()?.streamId?.toString()
        if (channelId == null) {
            sportsNotice = R.string.livetv_sports_no_channels
            return
        }
        saveSportsReminder(game, channelId)
    }

    suspend fun loadSportsChannels(gameId: String): List<DetailChannelDto> =
        when (val result = sportsSource.gameDetail(gameId)) {
            is GatewayResult.Success -> result.data.channels
            else -> emptyList()
        }

    // Observe player failures for sports-originated tunes so SportsHub/GameDetail can offer the next channel.
    val activeController = playback.controller
    val livePlayerState by activeController.state.collectAsState()
    val activeSingleChannelId = if (recordingPlayback == null && screen != LiveTvScreen.MultiView) {
        livePlayerState.channelIdOrNull()
    } else {
        null
    }
    LaunchedEffect(activeSingleChannelId) {
        if (activeSingleChannelId != null) {
            sleepTimer.onChannelChanged(activeSingleChannelId)
        }
    }
    LaunchedEffect(screen, recordingPlayback != null, activeSingleChannelId) {
        if (screen == LiveTvScreen.Player && recordingPlayback == null && activeSingleChannelId != null) {
            watchedChannelIdSinceGuide = activeSingleChannelId.toString()
        }
    }
    LaunchedEffect(activeController, recordingPlayback != null) {
        if (recordingPlayback != null) return@LaunchedEffect
        activeController.timeshift.collect { timeshift ->
            sleepTimer.updateTimeshift(timeshift)
        }
    }
    val trackedEndOfProgrammeChannelId = (sleepTimerState as? LiveSleepTimerState.Running)
        ?.takeIf { it.choice == LiveSleepTimerChoice.EndOfProgramme }
        ?.channelId
    val trackedProgrammes = trackedEndOfProgrammeChannelId?.let { guide.programmesByChannel[it] }
    LaunchedEffect(trackedEndOfProgrammeChannelId, trackedProgrammes) {
        val channelId = trackedEndOfProgrammeChannelId ?: return@LaunchedEffect
        val programmes = trackedProgrammes ?: return@LaunchedEffect
        if (programmes.isNotEmpty()) {
            sleepTimer.onGuideProgrammesUpdated(channelId, programmes)
        }
    }
    LaunchedEffect(livePlayerState, screen, activeSportsTune) {
        val tune = activeSportsTune ?: return@LaunchedEffect
        if (screen != LiveTvScreen.Player) {
            activeSportsTune = null
            return@LaunchedEffect
        }
        val error = livePlayerState as? LiveState.Error ?: return@LaunchedEffect
        if (tune.failedHandled || error.channel?.id != tune.streamId) return@LaunchedEffect
        val failure = error.kind.toSportsTuneFailureOrNull() ?: return@LaunchedEffect
        activeSportsTune = tune.copy(failedHandled = true)
        when (tune.origin) {
            LiveTvScreen.Sports -> sportsHub.onTuneFailed(tune.detailChannelId, failure)
            LiveTvScreen.SportsGame ->
                gameDetail?.takeIf { it.gameId == tune.gameId }?.onTuneFailed(tune.detailChannelId, failure)
            else -> Unit
        }
    }

    // SportsHubTvScreen is unmounted while the player is open, so handle its fallback events here.
    LaunchedEffect(sportsHub) {
        sportsHub.events.collect { event ->
            if (screen != LiveTvScreen.Player) return@collect
            when (event) {
                is SportsHubEvent.OfferNextChannel -> tuneSportsChannel(
                    origin = LiveTvScreen.Sports,
                    gameId = event.gameId,
                    channelId = event.channelId,
                    channelName = event.channelName,
                    streamId = event.streamId,
                )
                is SportsHubEvent.ChannelsExhausted -> {
                    activeSportsTune = null
                    sportsHubNotice = R.string.livetv_sports_channels_exhausted
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(gameDetail) {
        gameDetail?.events?.collect { event ->
            when (event) {
                is GameDetailEvent.Tune -> tuneSportsChannel(
                    origin = LiveTvScreen.SportsGame,
                    gameId = event.gameId,
                    channelId = event.channelId,
                    channelName = event.channelName,
                    streamId = event.streamId,
                )
                is GameDetailEvent.OfferNextChannel -> tuneSportsChannel(
                    origin = LiveTvScreen.SportsGame,
                    gameId = event.gameId,
                    channelId = event.channelId,
                    channelName = event.channelName,
                    streamId = event.streamId,
                )
                is GameDetailEvent.ChannelsExhausted -> {
                    activeSportsTune = null
                    sportsNotice = R.string.livetv_sports_channels_exhausted
                }
                is GameDetailEvent.NoChannelsAvailable -> sportsNotice = R.string.livetv_sports_no_channels
                is GameDetailEvent.FollowUpdated ->
                    sportsNotice = if (event.following) R.string.livetv_sports_followed else R.string.livetv_sports_unfollowed
                GameDetailEvent.FollowFailed -> sportsNotice = R.string.livetv_sports_follow_failed
            }
        }
    }

    // The guide draws its own tab row (with its actions); the sports hub, recordings and reminders use the row below.
    fun selectSection(section: LiveTvSection, fromTab: Boolean = false) {
        if (localActive && section != LiveTvSection.Guide) return
        val fromScreen = screen
        val targetScreen = when (section) {
            LiveTvSection.Guide -> LiveTvScreen.Guide
            LiveTvSection.Sports -> LiveTvScreen.Sports
            LiveTvSection.Recordings -> LiveTvScreen.Recordings
            LiveTvSection.Reminders -> LiveTvScreen.Reminders
        }
        val focusTab = tabToFocusAfterSectionSwitch(
            from = fromScreen,
            to = targetScreen,
            viaTab = fromTab,
        )
        when (section) {
            LiveTvSection.Guide -> if (screen != LiveTvScreen.Guide) {
                showGuide(returnTarget = GuideReturnTarget.Channel, preferredGroupId = backStack.guideGroupId)
            }
            LiveTvSection.Sports -> {
                sportsHubMemory.forgetPlace()
                transitionTo(LiveTvScreen.Sports, backStack.selectTab(section, currentGuideGroupIdForStack()))
            }
            LiveTvSection.Recordings -> {
                transitionTo(LiveTvScreen.Recordings, backStack.selectTab(section, currentGuideGroupIdForStack()))
            }
            LiveTvSection.Reminders -> {
                val nextStack = if (!fromTab && (fromScreen == LiveTvScreen.Sports || fromScreen == LiveTvScreen.Recordings)) {
                    val origin = if (fromScreen == LiveTvScreen.Sports) {
                        LiveTvBackEntry.Sports
                    } else {
                        LiveTvBackEntry.Recordings(focusRecordingId = null)
                    }
                    backStack.push(origin)
                } else {
                    backStack.selectTab(section, currentGuideGroupIdForStack())
                }
                transitionTo(LiveTvScreen.Reminders, nextStack)
            }
        }
        if (focusTab != null && screen == targetScreen) {
            pendingTabFocus = SectionTabFocusRequest(focusTab)
        }
    }

    fun openRecordingsFromPlayer() {
        val origin = currentPlayerBackEntry()
        playback.cancelPending()
        val nextStack = origin?.let(backStack::push) ?: backStack
        transitionTo(LiveTvScreen.Recordings, nextStack)
        recordingsEntry = RecordingsEntry(recordingId = null)
    }

    fun openSportsFromPlayer() {
        val origin = currentPlayerBackEntry()
        playback.cancelPending()
        sportsHubMemory.forgetPlace()
        val nextStack = origin?.let(backStack::push) ?: backStack
        transitionTo(LiveTvScreen.Sports, nextStack)
    }

    fun openLastChannelFromGuide() {
        scope.launch {
            playback.previousChannel()?.let(::openPlayer)
        }
    }

    // The space above a sports board has the board's ground, so no edge shows between the two.
    val background = when (screen) {
        LiveTvScreen.Sports,
        LiveTvScreen.TeamBrowser,
        LiveTvScreen.TeamPage,
        LiveTvScreen.SportsGame,
        LiveTvScreen.SportsCalendar,
        -> GameDayColors.Ground
        else -> LiveTvColors.Background
    }
    CompositionLocalProvider(LocalLiveTvBackActive provides LiveTvBackOwnership.routeActive) {
    Column(modifier = modifier.fillMaxSize().background(background)) {
        val activeSection = when (screen) {
            LiveTvScreen.Sports -> LiveTvSection.Sports
            LiveTvScreen.Recordings -> LiveTvSection.Recordings
            LiveTvScreen.Reminders -> LiveTvSection.Reminders
            else -> null
        }
        if (activeSection != null) {
            LiveTvSectionTabs(
                selected = activeSection,
                onSelect = { section -> selectSection(section, fromTab = true) },
                focusRequest = pendingTabFocus?.takeIf { it.section == activeSection },
                stopFocusRequestWhen = { contentHasFocus[0] },
                onFocusRequestHandled = { pendingTabFocus = null },
                modifier = Modifier.padding(start = LiveTvDimens.SafeArea, top = contentTopInset, end = LiveTvDimens.SafeArea),
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .focusRequester(contentFocusRequester)
                .focusGroup()
                .onFocusChanged {
                    contentHasFocus[0] = it.hasFocus
                    if (it.hasFocus && releasePreviewOnFocus[0]) {
                        releasePreviewOnFocus[0] = false
                        suppressPreviewUntilKey = false
                    }
                },
        ) {
        when (screen) {
            LiveTvScreen.Guide -> LiveTvGuideScreen(
                viewModel = viewModel,
                guide = guide,
                nowUtcMs = nowUtcMs,
                previewPlayer = playback.controller.player,
                noticeRes = reminderNotice,
                onPlay = ::openPlayer,
                onPreviewTune = playback::previewTune,
                onPreviewRelease = {
                    // The fullscreen player reuses the stream when the guide hands over, so only a
                    // release that leaves the player may stop it.
                    if (screen != LiveTvScreen.Player) playback.stopPreview()
                },
                onRequestReminder = ::saveReminder,
                onOpenSearch = {
                    transitionTo(
                        LiveTvScreen.Search,
                        backStack.push(LiveTvBackEntry.Guide(GuideReturnTarget.SearchButton, currentGuideGroupIdForStack())),
                    )
                },
                onOpenSettings = {
                    transitionTo(
                        LiveTvScreen.Settings,
                        backStack.push(LiveTvBackEntry.Guide(GuideReturnTarget.SettingsButton, currentGuideGroupIdForStack())),
                    )
                },
                onDebugTuneFirst = ::tuneFirstChannel,
                onSelectSection = { section -> selectSection(section, fromTab = true) },
                onShortcutSection = { section -> selectSection(section, fromTab = false) },
                onOverlayOpenChange = { open ->
                    guideOverlayOpen = open
                    syncHostFlags(nextGuideOverlayOpen = open)
                },
                contentTopInset = contentTopInset,
                restoreFocusOnEntry = returnedToGuide,
                onOpenMultiView = if (multiViewLimits.isAvailable) ::openMultiViewFromGuide else null,
                onLastChannel = ::openLastChannelFromGuide,
                onOpenPro = ::openProScreen,
                onRecord = if (localActive) null else { ch, prog, pad -> recordChannel(ch, prog, pad, fallbackToOnNow = true) },
                onRecordWithPadding = if (localActive) null else { ch, prog, pad -> recordChannel(ch, prog, pad, fallbackToOnNow = false) },
                canPadRecordings = !localActive && recordingsState.canPadRecordings,
                visibleSections = if (localActive) listOf(LiveTvSection.Guide) else LiveTvSection.entries,
                reminderKeys = reminderKeys,
                scheduledRecordingKeys = scheduledRecordingKeys,
                suppressPreview = shouldSuppressGuidePreview(
                    showProScreen = showProScreen,
                    hostStarted = hostStarted,
                    pendingMultiView = pendingMultiViewJob != null,
                    suppressPreviewUntilKey = suppressPreviewUntilKey,
                ),
                onUserKeyPressed = {
                    if (suppressPreviewUntilKey) suppressPreviewUntilKey = false
                },
                onEditGroups = {
                    transitionTo(
                        LiveTvScreen.EditGroups,
                        backStack.push(LiveTvBackEntry.Guide(GuideReturnTarget.EditGroups, currentGuideGroupIdForStack())),
                    )
                },
                returnTarget = guideReturnTarget,
            )

            LiveTvScreen.Player -> LiveTvPlayerHost(
                playback = playback,
                guide = guide,
                nowUtcMs = nowUtcMs,
                onOpenSearch = {
                    val origin = currentPlayerBackEntry()
                    playback.cancelPending()
                    val nextStack = origin?.let(backStack::push) ?: backStack
                    transitionTo(LiveTvScreen.Search, nextStack)
                },
                onSelectGroup = { groupId -> viewModel.onAction(GuideAction.SelectGroup(groupId)) },
                onBack = if (recordingPlayback != null) ::closeRecording else ::closePlayer,
                onAddToMultiView = if (recordingPlayback == null && multiViewLimits.isAvailable) ::openMultiView else null,
                onOpenRecordings = if (localActive) null else ::openRecordingsFromPlayer,
                onOpenSports = if (localActive) null else ::openSportsFromPlayer,
                onOpenPro = ::openProScreen,
                recording = recordingPlayback,
                castRegistrar = castRegistrar,
                castLaunchId = activeCastLaunchId,
                recordings = if (localActive) null else recordings,
                canRecord = canRecord,
                recordingMessage = recordingNotice?.message,
            )

            LiveTvScreen.Search -> {
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                LiveSearchRoute(
                    onTuneChannel = { channelId ->
                        openPlayerInternal(
                            channel = channelFor(channelId),
                            origin = LiveTvBackEntry.Search(focusedResultKey = searchChannelResultKey(channelId)),
                        )
                    },
                    onTuneProgramme = { channelId, programme ->
                        openPlayerInternal(
                            channel = channelFor(channelId),
                            origin = LiveTvBackEntry.Search(
                                focusedResultKey = searchProgrammeResultKey(channelId, programme.id),
                            ),
                        )
                    },
                    onRequestReminder = { channelId, programme -> saveReminder(channelId.toString(), programme) },
                    onBack = { popBack() },
                    returnFocusKey = searchReturnFocusKey,
                    onReturnFocusHandled = { searchReturnFocusKey = null },
                    modifier = Modifier.padding(top = contentTopInset),
                )
            }

            LiveTvScreen.MultiView -> multiView?.let { pool ->
                val loadFollowedLivePreset: suspend (Int) -> List<LiveChannel> = { maxTiles ->
                    resolveFollowedLiveMultiViewChannels(
                        games = followedLiveGames,
                        maxTiles = maxTiles,
                        sportsSource = sportsSource,
                        playback = sportsPlayback,
                        hidden = hiddenChannels.currentSnapshot(),
                        groupIdsByChannel = guide.channels.mapNotNull { entity ->
                            entity.channelId.substringAfterLast(':').toIntOrNull()?.let { it to entity.groupId }
                        }.toMap(),
                    )
                }
                MultiViewTvScreen(
                    pool = pool,
                    groups = guide.groups,
                    selectedGroupId = guide.selectedGroupId,
                    channels = guide.channels,
                    programmesByChannel = guide.programmesByChannel,
                    onSelectGroup = { groupId -> viewModel.onAction(GuideAction.SelectGroup(groupId)) },
                    onFullscreen = ::fullscreenTile,
                    onExit = ::exitMultiView,
                    modifier = Modifier.fillMaxSize(),
                    fourTileLayout = multiViewFourTileLayout,
                    onToggleFourTileLayout = {
                        scope.launch { preferences.setMultiViewFourTileLayout(multiViewFourTileLayout.toggled()) }
                    },
                    onLoadFollowedLivePreset =
                        if (isGatewaySource && followedLiveGames.isNotEmpty()) loadFollowedLivePreset else null,
                    sleepTimerState = sleepTimerState,
                    sleepTimerNowElapsedMs = sleepTimer::nowElapsedMs,
                    resolveWatchedProgramme = { programmes -> sleepTimer.watchedProgrammeFor(programmes) },
                    loadProgrammesForChannel = { channelId ->
                        (guideWindowLoader.window(System.currentTimeMillis(), listOf(channelId)) as? GuideWindowLoad.Loaded)
                            ?.programmesByChannelId
                            ?.get(channelId)
                            .orEmpty()
                    },
                    onSleepTimerChooseMinutes = { minutes -> sleepTimer.chooseMinutes(minutes) },
                    onSleepTimerChooseEndOfProgramme = { channelId, programme, tileSlot ->
                        sleepTimer.chooseEndOfProgramme(
                            channelId = channelId,
                            programme = programme,
                            tileSlot = tileSlot,
                        )
                    },
                    onSleepTimerTurnOff = { sleepTimer.turnOff() },
                    onSleepTimerKeepWatching = { sleepTimer.keepWatching() },
                    onTileRemoved = { slot -> sleepTimer.onTileRemoved(slot) },
                    onTileReplaced = { slot, newChannelId -> sleepTimer.onTileReplaced(slot, newChannelId) },
                )
            }

            LiveTvScreen.Recordings -> {
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                RecordingsTvScreen(
                    viewModel = recordings,
                    onPlay = ::playRecording,
                    entry = recordingsEntry,
                    onEntryHandled = { recordingsEntry = null },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            LiveTvScreen.Reminders -> {
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                RemindersTvScreen(
                    reminders = reminders,
                    channelNameFor = { channelId -> guide.findChannel(channelId)?.name },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            LiveTvScreen.Settings -> {
                // The settings dialog takes Back itself while its window has focus; this covers the
                // moment before it does, so Back can never fall through to the shell.
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                LiveTvSettingsScreen(onDismiss = { popBack() })
            }

            LiveTvScreen.Sports -> {
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                SportsHubTvScreen(
                    viewModel = sportsHub,
                    memory = sportsHubMemory,
                    onTune = ::tuneSportsGame,
                    onOpenGame = ::openSportsGame,
                    onOpenTeam = ::openTeamPage,
                    onOpenTeams = {
                        teamBrowserMemory.forget()
                        transitionTo(LiveTvScreen.TeamBrowser, backStack.push(LiveTvBackEntry.Sports))
                    },
                    onOpenCalendar = {
                        sportsCalendarMemory.forget()
                        transitionTo(LiveTvScreen.SportsCalendar, backStack.push(LiveTvBackEntry.Sports))
                    },
                    onSetReminder = ::saveSportsReminder,
                    onRemoveReminder = ::removeHubReminder,
                    loadChannels = { gameId -> loadSportsChannels(gameId) },
                    modifier = Modifier.fillMaxSize(),
                    hidden = hidden,
                    remindedGameIds = remindedGameIds,
                    onWatchFollowedLiveMultiView =
                        if (isGatewaySource && multiViewLimits.isAvailable && followedLiveGames.isNotEmpty()) {
                            ::openFollowedLiveMultiViewFromSports
                        } else {
                            null
                        },
                    followedLiveMultiViewLoading = loadingSportsMultiView,
                    externalNotice = sportsHubNotice?.let { stringResource(it) },
                    // The section tabs above already keep clear of the screen's edge.
                    topMargin = 8.dp,
                )
            }

            LiveTvScreen.SportsGame -> {
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                gameDetail?.let { detail ->
                    GameDetailTvScreen(
                        viewModel = detail,
                        onTune = {},
                        onFollowToggle = {},
                        onRemind = ::remindSportsGame,
                        onBack = { popBack() },
                        reminded = gameReminded,
                        modifier = Modifier.padding(top = contentTopInset),
                        memory = gameDetailMemory,
                        notice = sportsNotice?.let { stringResource(it) },
                    )
                }
            }

            LiveTvScreen.SportsCalendar -> SportsCalendarRoute(
                memory = sportsCalendarMemory,
                onOpenGame = ::openSportsGame,
                onBack = { popBack() },
                modifier = Modifier.padding(top = contentTopInset),
            )

            LiveTvScreen.TeamBrowser -> {
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                TeamBrowserTvScreen(
                    memory = teamBrowserMemory,
                    scope = scope,
                    onOpenTeam = ::openTeamPage,
                    onBack = { popBack() },
                    modifier = Modifier.padding(top = contentTopInset),
                )
            }

            LiveTvScreen.TeamPage -> {
                LiveTvBackHandler(enabled = true, reattachKey = null, onBack = { popBack() })
                TeamPageTvScreen(
                    league = teamPageLeague.orEmpty(),
                    teamId = teamPageTeamId.orEmpty(),
                    memory = teamPageMemory,
                    scope = scope,
                    onTune = { target -> openPlayer(LiveChannel(id = target.streamId, name = target.name)) },
                    onOpenGame = ::openSportsGame,
                    onBack = { popBack() },
                    modifier = Modifier.padding(top = contentTopInset),
                )
            }

            LiveTvScreen.EditGroups -> EditGroupsTvScreen(
                groups = guide.groups,
                onBack = { popBack() },
                commitScope = scope,
                modifier = Modifier.padding(top = contentTopInset),
            )
        }
        if (screen == LiveTvScreen.Guide &&
            isSleepTimerWarningVisible(sleepTimerState, playingRecording = recordingPlayback != null)
        ) {
            (sleepTimerState as? LiveSleepTimerState.Running)?.let { runningSleepTimer ->
                LiveSleepTimerWarningBanner(
                    state = runningSleepTimer,
                    nowElapsedMs = sleepTimer::nowElapsedMs,
                    showKeepWatchingHint = false,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = LiveTvDimens.SafeArea, bottom = 100.dp),
                )
            }
        }
        if (screen == LiveTvScreen.Guide && sleepTimerStoppedNotice) {
            LiveSleepTimerStoppedNotice(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 100.dp),
            )
        }
        if (screen != LiveTvScreen.Player && screen != LiveTvScreen.Recordings) {
            recordingNotice?.let { notice ->
                RecordingMessageCard(
                    message = notice.message,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
                )
            }
        }
        }
    }

    if (showProScreen) {
        LiveTvBackHandler(enabled = true, reattachKey = null, onBack = ::dismissProScreen)
        ProScreen(onDismiss = ::dismissProScreen)
    }
    }
}

/**
 * The Sports calendar: loads today to +6 from the sports repository once on entry, then draws it.
 * Coming back from a game, it shows what [memory] holds while it loads again.
 * Back returns to the sports hub. Opening a game goes to its detail screen, which the root shows.
 * Scores follow the same hide-scores preference the hub reads.
 */
@Composable
private fun SportsCalendarRoute(
    memory: SportsCalendarMemory,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LiveTvBackHandler(enabled = true, reattachKey = null, onBack = onBack)
    val source: SportsSource = koinInject()
    val preferences: LiveTvPreferences = koinInject()
    val loader = remember(source) { SportsCalendarLoader(source) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(loader, attempt) {
        val loaded = loader.load()
        // A failed read keeps the calendar that is already on screen.
        if (loaded != SportsCalendarLoad.Failed || memory.load !is SportsCalendarLoad.Loaded) memory.load = loaded
    }
    val hideScores by preferences.hideSportsScores.collectAsState(initial = preferences.current.hideSportsScores)

    SportsCalendarTvContent(
        load = memory.load,
        hideScores = hideScores,
        today = remember(memory.load) { LocalDate.now() },
        onOpenGame = onOpenGame,
        onRetry = {
            memory.load = SportsCalendarLoad.Loading
            attempt++
        },
        onBack = onBack,
        modifier = modifier,
        memory = memory,
    )
}

/** The lowest-numbered guide channel of the cached catalog, refreshing once if the cache is empty. */
private suspend fun lowestNumberedChannel(channelSource: GuideChannelSource): LiveChannelEntity? {
    var snapshot = channelSource.state.first()
    if (snapshot.channels.isEmpty()) {
        channelSource.refresh()
        snapshot = channelSource.state.first()
    }
    return snapshot.guideChannels.filter { it.number != null }.minByOrNull { it.number!! }
        ?: snapshot.guideChannels.firstOrNull()
}

private fun LiveErrorKind.toSportsTuneFailureOrNull(): SportsTuneFailure? = when (this) {
    is LiveErrorKind.StreamLimit -> SportsTuneFailure(status = SportsTuneFailure.HTTP_STREAM_LIMIT)
    LiveErrorKind.UpstreamUnavailable -> SportsTuneFailure(status = SportsTuneFailure.HTTP_UNAVAILABLE)
    else -> null
}

private fun LiveState.channelIdOrNull(): Int? = when (this) {
    LiveState.Idle -> null
    is LiveState.Tuning -> channel.id
    is LiveState.Playing -> channel.id
    is LiveState.Retrying -> channel.id
    is LiveState.Error -> channel?.id
}

private fun MultiViewTileState.channelIdOrNull(): Int? = channelOrNull()?.id

private fun MultiViewTileState.channelOrNull(): LiveChannel? = when (this) {
    is MultiViewTileState.Tuning -> channel
    is MultiViewTileState.Playing -> channel
    is MultiViewTileState.Retrying -> channel
    is MultiViewTileState.Failed -> channel
    MultiViewTileState.Idle, MultiViewTileState.NotEnoughDecoders -> null
}

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}
