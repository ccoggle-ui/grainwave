// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.favorites.FavoriteListsRepository
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.guide.GuideStateMachine
import app.grainwave.livetv.guide.GuideUiState
import app.grainwave.livetv.guide.GuideWindowCache
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.guide.custom.GuideCustomizationResolver
import app.grainwave.livetv.guide.custom.GuideCustomizationResult
import app.grainwave.livetv.guide.custom.HighlightRuleKind
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.favorites.AddToListPhoneSheet
import app.grainwave.livetv.phone.guide.LocalGuideGenrePalette
import app.grainwave.livetv.phone.guide.LocalPhoneGuideLook
import app.grainwave.livetv.phone.guide.PhoneGuideGenreChips
import app.grainwave.livetv.phone.guide.ResolvedPhoneGuideLook
import app.grainwave.livetv.phone.sports.PhoneSportsHost
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvErrorState
import app.grainwave.livetv.phone.ui.LiveTvFilterChip
import app.grainwave.livetv.phone.ui.LiveTvLoadingState
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.phone.ui.LocalLiveTvBottomInset
import app.grainwave.livetv.phone.ui.liveTvPageBackdrop
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.player.LivePlayerController
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.player.recordingCapturedDurationMs
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingPlaybackKind
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.recordings.hasScheduledRecordingFor
import app.grainwave.livetv.recordings.scheduledRecordingKeysOf
import app.grainwave.livetv.reminders.Reminder
import app.grainwave.livetv.reminders.ReminderKind
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.reminders.hasReminderFor
import app.grainwave.livetv.reminders.reminderKeysOf
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.SourceCapabilities
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.sports.SportsSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/** How often the root re-reads the clock, so the now line and progress bars move. */
private const val NOW_TICK_MS: Long = 30_000L

/** The phone Live TV tabs, in display order. */
internal enum class LiveTvPhoneTab(val labelRes: Int) {
    GUIDE(R.string.livetv_phone_tab_guide),
    SPORTS(R.string.livetv_phone_tab_sports),
    RECORDINGS(R.string.livetv_phone_tab_recordings),
    MULTI_VIEW(R.string.livetv_phone_tab_multi_view),
}

/**
 * Visibility of the tabs that later todos build. Each todo flips its own flag when it ships the tab:
 * [RECORDINGS_VISIBLE] with todo 60. Multi-view stays hidden on phones.
 */
internal object LiveTvPhoneTabFlags {
    const val RECORDINGS_VISIBLE: Boolean = false
    const val MULTI_VIEW_VISIBLE: Boolean = false
}

/** The tabs a viewer sees: Guide always, Sports only when the server advertises the sports capability. */
internal fun visibleLiveTvPhoneTabs(sportsCapable: Boolean): List<LiveTvPhoneTab> = buildList {
    add(LiveTvPhoneTab.GUIDE)
    if (sportsCapable) add(LiveTvPhoneTab.SPORTS)
    if (LiveTvPhoneTabFlags.RECORDINGS_VISIBLE) add(LiveTvPhoneTab.RECORDINGS)
    if (LiveTvPhoneTabFlags.MULTI_VIEW_VISIBLE) add(LiveTvPhoneTab.MULTI_VIEW)
}

/**
 * The phone Live TV destination: `composable(Route.LiveTv)` in the app's graph renders exactly this.
 *
 * Without an enabled gateway it shows the availability sentence, unless an enabled local source
 * opens the guide with no gateway. With an enabled gateway (or a local source) it shows the guide:
 * group chips, the channel list (or the EPG grid), pull to refresh, and the long-press actions sheet.
 * A profile that may not use Live TV gets an empty page, for the moment until the shell leaves it.
 */
@Composable
fun LiveTvPhoneRoot(
    modifier: Modifier = Modifier,
    onPlay: ((LiveChannel) -> Unit)? = null,
    contentBottomPadding: Dp = LiveTvPhoneDimens.DefaultBottomChromeClearance,
    onScrolledToTop: (() -> Unit)? = null,
) {
    val availability = rememberLiveTvAvailability()
    CompositionLocalProvider(LocalLiveTvBottomInset provides contentBottomPadding) {
        when (rememberLiveTvEntry()) {
            LiveTvEntry.GatewayGuide -> LiveTvPhoneGuide(
                enabled = availability as? LiveTvAvailability.Enabled,
                onPlay = onPlay,
                onScrolledToTop = onScrolledToTop,
                modifier = modifier,
            )
            LiveTvEntry.LocalGuide -> LiveTvPhoneGuide(
                enabled = null,
                onPlay = onPlay,
                onScrolledToTop = onScrolledToTop,
                modifier = modifier,
            )
            LiveTvEntry.Unavailable -> if (rememberLiveTvAllowed()) {
                LiveTvUnavailable(availability = availability, modifier = modifier)
            } else {
                Box(modifier = modifier.fillMaxSize().liveTvPageBackdrop())
            }
        }
    }
}

/** The availability sentence for a viewer who cannot use Live TV yet. */
@Composable
private fun LiveTvUnavailable(
    availability: LiveTvAvailability,
    modifier: Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .liveTvPageBackdrop(),
    ) {
        LiveTvEmptyState(
            title = stringResource(R.string.livetv_nav_title),
            subtitle = availabilityMessage(availability),
            icon = Icons.Outlined.LiveTv,
        )
    }
}

/**
 * The stateful guide host. It owns one [GuideStateMachine] for as long as the guide is composed,
 * drains its effects, and resolves the reminder and player collaborators through Koin.
 */
@Composable
private fun LiveTvPhoneGuide(
    enabled: LiveTvAvailability.Enabled?,
    onPlay: ((LiveChannel) -> Unit)?,
    onScrolledToTop: (() -> Unit)?,
    modifier: Modifier,
) {
    val guideChannelSource: GuideChannelSource = koinInject()
    val windowCache: GuideWindowCache = koinInject()
    val windowLoader: GuideWindowLoader = koinInject()
    val reminders: ReminderService = koinInject()
    val recordings: RecordingsViewModel = koinInject()
    val favoriteLists: FavoriteListsRepository = koinInject()
    val entitlements: Entitlements = koinInject()
    val guideCustomizationResolver: GuideCustomizationResolver = koinInject()
    val koin = getKoin()
    val sportsSource = remember(koin) { koin.getOrNull<SportsSource>() }
    val isPro by entitlements.isPro.collectAsState()
    val hasGuideCustomizationPro = remember(isPro, entitlements) {
        entitlements.has(ProFeature.GUIDE_CUSTOMIZATION)
    }
    val initialGuideCustomization = remember(guideCustomizationResolver) {
        guideCustomizationResolver.currentEffective()
    }
    val effectiveGuideCustomization by guideCustomizationResolver.effective.collectAsState(
        initial = initialGuideCustomization,
    )
    val guideLook = remember(effectiveGuideCustomization) {
        ResolvedPhoneGuideLook.from(effectiveGuideCustomization)
    }
    val followedTeams by remember(sportsSource, enabled) {
        if (enabled != null && sportsSource != null) {
            sportsSource.followedTeams
        } else {
            MutableStateFlow(emptyList<FollowedTeam>())
        }
    }.collectAsState()
    val hasTeamHighlightRule = remember(effectiveGuideCustomization.highlightRules) {
        effectiveGuideCustomization.highlightRules.any { it.kind == HighlightRuleKind.TEAM }
    }
    LaunchedEffect(sportsSource, enabled, hasTeamHighlightRule) {
        if (enabled != null && sportsSource != null && hasTeamHighlightRule) {
            sportsSource.refreshFollowsIfDue()
        }
    }
    val initialListsReadOnly = remember(entitlements) { !entitlements.has(ProFeature.MULTIPLE_FAVORITES) }
    val listsReadOnly by favoriteLists.isReadOnly.collectAsState(initial = initialListsReadOnly)
    val scope = rememberCoroutineScope()
    val sink = remember { PhoneGuideEffects() }
    val machine = remember(guideChannelSource, windowCache, windowLoader) {
        GuideStateMachine(
            scope = scope,
            channelRepository = guideChannelSource,
            guideWindowCache = windowCache,
            guideWindowLoader = windowLoader,
            effects = sink,
        )
    }
    DisposableEffect(machine) {
        onDispose { machine.close() }
    }

    val state by machine.state.collectAsState()
    val nowMs by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(NOW_TICK_MS)
        }
    }
    var selectedTab by rememberSaveable { mutableStateOf(LiveTvPhoneTab.GUIDE) }
    var gridVisible by rememberSaveable { mutableStateOf(false) }
    var actionsTarget by remember { mutableStateOf<ChannelActionsTarget?>(null) }
    var listPickerChannel by remember { mutableStateOf<LiveChannelEntity?>(null) }
    var detailsTarget by remember { mutableStateOf<ProgrammeDetailsTarget?>(null) }
    var debugTuneId by rememberSaveable { mutableStateOf<Int?>(null) }
    var overlay by rememberSaveable { mutableStateOf<LiveTvPhoneOverlayScreen?>(null) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var showPro by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val reminderSaved = stringResource(R.string.livetv_phone_reminder_saved)
    val reminderFailed = stringResource(R.string.livetv_phone_reminder_failed)
    val reminderRemoveFailed = stringResource(R.string.livetv_phone_reminder_remove_failed)
    val localActive = enabled == null
    val gatewayFeatures = rememberLiveTvGatewayFeatures()
    val activeGatewayFeatures = if (localActive) emptySet() else gatewayFeatures
    val remindersList by reminders.reminders.collectAsState()
    val reminderKeys = remember(remindersList, localActive) {
        if (localActive) emptySet() else reminderKeysOf(remindersList)
    }
    val recordingsState by recordings.state.collectAsState()
    val preferences: LiveTvPreferences = koinInject()
    val recordingPadding by preferences.recordingPadding.collectAsState(
        initial = preferences.current.recordingPadding,
    )
    val scheduledRecordingKeys = remember(recordingsState, localActive) {
        if (localActive) emptySet() else scheduledRecordingKeysOf(recordingsState)
    }
    val availabilityHolder: LiveTvAvailabilityHolder = koinInject()
    val sessionProvider: SiloSessionProvider = koinInject()
    val profileGate: LiveTvProfileGate = koinInject()
    val currentOverlay by rememberUpdatedState(overlay)
    LaunchedEffect(recordings, availabilityHolder, sessionProvider, profileGate) {
        recordingsAvailabilitySignal(
            availability = availabilityHolder.availability,
            sessionSignals = sessionProvider.sessionSignals,
            profileAccess = profileGate.access,
        ).collect { key ->
            // RecordingsOverlay refreshes itself when it is open.
            if (key != null && currentOverlay != LiveTvPhoneOverlayScreen.RECORDINGS) {
                recordings.refresh()
            }
        }
    }

    val context = LocalContext.current
    val currentOnPlay by rememberUpdatedState(onPlay)
    val currentOnScrolledToTop by rememberUpdatedState(onScrolledToTop)

    val liveCastUi = remember(koin) { koin.getOrNull<LiveCastUi>() }
    var castPickerOpen by remember { mutableStateOf(false) }
    val castFailed = stringResource(R.string.livetv_phone_cast_failed)
    val tune: (Int, String) -> Unit = { id, name ->
        val host = currentOnPlay
        val cast = liveCastUi
        if (cast != null && cast.activeTargetName != null && id >= 0) {
            // A chosen cast target takes the channel; no local stream is opened beside it.
            scope.launch {
                if (!cast.castChannel(LiveChannel(id = id, name = name))) {
                    snackbarHostState.showSnackbar(castFailed)
                }
            }
        } else if (host != null) {
            host(LiveChannel(id = id, name = name))
        } else {
            context.startActivity(
                LivePlayerPhoneActivity.intent(
                    context = context,
                    channelId = id,
                    channelName = name,
                    groupId = state.selectedGroupId,
                ),
            )
        }
    }
    val play: (LiveChannelEntity) -> Unit = { channel ->
        channel.channelId.toIntOrNull()?.let { id -> tune(id, channel.name) }
    }

    val sportsReminderRemoveFailed = stringResource(R.string.livetv_phone_sports_reminder_remove_failed)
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
            snackbarHostState.showSnackbar(if (saved) reminderSaved else reminderFailed)
        }
    }
    fun removeSportsReminder(gameId: String) {
        scope.launch {
            if (!reminders.removeReminder(ReminderKind.PROGRAMME, gameId)) {
                snackbarHostState.showSnackbar(sportsReminderRemoveFailed)
            }
        }
    }
    // The Sports tab body: the hub, a game's detail and the calendar. Its tunes use the same path as the guide.
    val sportsContent: @Composable () -> Unit = {
        PhoneSportsHost(
            onTune = tune,
            onSetReminder = ::saveSportsReminder,
            onRemoveReminder = ::removeSportsReminder,
        )
    }

    LaunchedEffect(machine) {
        for (event in sink.events) {
            when (event) {
                is PhoneGuideEffect.Tune -> {
                    val channel = machine.state.value.channels
                        .firstOrNull { it.channelId == event.channelId.toString() }
                    if (channel != null) play(channel)
                }
                is PhoneGuideEffect.Reminder -> launch {
                    val saved = reminders.addReminder(
                        Reminder(
                            kind = ReminderKind.PROGRAMME,
                            refId = event.programme.id,
                            channelId = event.channelId,
                            startUtc = event.programme.start,
                            title = event.programme.title,
                        ),
                    )
                    snackbarHostState.showSnackbar(if (saved) reminderSaved else reminderFailed)
                }
                is PhoneGuideEffect.Actions -> {
                    val channel = machine.state.value.channels
                        .firstOrNull { it.channelId == event.channelId }
                    if (channel != null) {
                        actionsTarget = ChannelActionsTarget(channel = channel, programme = event.programme)
                    }
                }
            }
        }
    }

    val recordingNothing = stringResource(R.string.livetv_phone_recording_nothing_to_record)
    val recordingEnded = stringResource(R.string.livetv_phone_recording_programme_ended)
    // DVR outcomes: open the player for a ready recording, and route messages to the resumed activity.
    LaunchedEffect(recordings, context) {
        recordings.events.collect { event ->
            if (event is RecordingsEvent.Ready) {
                context.startActivity(
                    LivePlayerPhoneActivity.recordingIntent(
                        context = context,
                        title = event.recording.displayTitle(),
                        url = event.playback.url,
                        hls = event.playback.kind == RecordingPlaybackKind.HLS,
                        recordingId = event.recording.id,
                        expiresAtMs = parseGuideInstantMs(event.playback.expiresAt),
                        capturedDurationMs = recordingCapturedDurationMs(event.recording),
                    ),
                )
            }
        }
    }
    val recordingMessages = rememberPhoneRecordingMessages(recordings)
    LaunchedEffect(recordingMessages, context) {
        recordingMessages.collectLatest { message ->
            snackbarHostState.showSnackbar(message.text(context))
        }
    }

    val tuneId = debugTuneId
    if (BuildConfig.DEBUG && tuneId != null) {
        BackHandler { debugTuneId = null }
        LiveTvDebugTuner(
            initialChannelId = tuneId,
            onClose = { debugTuneId = null },
            modifier = modifier.fillMaxSize(),
        )
        return
    }

    val activeOverlay = overlay
    BackHandler(enabled = activeOverlay != null) { overlay = null }
    if (activeOverlay != null) {
        LiveTvPhoneOverlayContent(
            screen = activeOverlay,
            state = state,
            reminders = reminders,
            recordings = recordings,
            saveOrder = { groupId, ids -> guideChannelSource.setChannelOrder(machine.fullCustomOrder(groupId, ids)) },
            onTuneChannel = { channel -> tune(channel.id, channel.name) },
            onTuneProgramme = { hit ->
                val name = state.findChannel(hit.channelId.toString())?.name.orEmpty()
                tune(hit.channelId, name)
            },
            onRequestReminder = { hit -> sink.requestReminder(hit.channelId.toString(), "", hit.programme) },
            onBack = { overlay = null },
            snackbarHostState = snackbarHostState,
            commitScope = scope,
            modifier = modifier,
        )
    } else {
        LiveTvPhoneContent(
            state = state,
            nowUtcMs = nowMs,
            tabs = visibleLiveTvPhoneTabs(sportsCapable = GatewayFeatureNames.SPORTS in activeGatewayFeatures),
            selectedTab = selectedTab,
            gridVisible = gridVisible,
            actionsTarget = actionsTarget,
            detailsTarget = detailsTarget,
            reminderKeys = reminderKeys,
            scheduledRecordingKeys = scheduledRecordingKeys,
            gatewayEnabled = enabled != null,
            snackbarHostState = snackbarHostState,
            onSelectTab = { selectedTab = it },
            onToggleGrid = { gridVisible = !gridVisible },
            onSelectGroup = { groupId -> machine.selectGroup(groupId) },
            onEditGroups = { overlay = LiveTvPhoneOverlayScreen.EDIT_GROUPS },
            onPlay = play,
            onActivateProgramme = { channel, programme ->
                if (programme != null && !airingAt(programme, nowMs)) {
                    detailsTarget = ProgrammeDetailsTarget(channel = channel, programme = programme)
                } else {
                    machine.activateProgramme(channel, programme)
                }
            },
            onLongPress = { channel, programme -> machine.onLongPress(channel, programme) },
            onVisibleRow = { row ->
                machine.moveFocus(row, 0)
                if (row == 0) currentOnScrolledToTop?.invoke()
            },
            onShiftWindow = { deltaMs -> machine.shiftWindow(deltaMs) },
            onJumpToNow = { machine.jumpToNow() },
            onRefresh = { machine.refresh() },
            onToggleFavorite = { channelId -> machine.toggleFavorite(channelId) },
            onAddToList = { channel ->
                if (listsReadOnly) {
                    showPro = true
                } else {
                    listPickerChannel = channel
                }
            },
            onSetReminder = { channel, programme -> machine.requestReminder(channel, programme) },
            onRemoveReminder = { programme ->
                scope.launch {
                    if (!reminders.removeReminder(ReminderKind.PROGRAMME, programme.id)) {
                        snackbarHostState.showSnackbar(reminderRemoveFailed)
                    }
                }
            },
            onRecord = if (enabled != null) {
                { channel, programme, padding ->
                    channel.channelId.toIntOrNull()?.let { id ->
                        when (
                            val decision = guideRecordDecision(
                                channelId = id,
                                programme = programme,
                                programmesOnChannel = state.programmesFor(channel),
                                nowMs = System.currentTimeMillis(),
                                padding = padding ?: recordingPadding,
                                paddingSupported = recordingsState.canPadRecordings,
                            )
                        ) {
                            is GuideRecordDecision.Schedule -> recordings.schedule(decision.request)
                            GuideRecordDecision.ProgrammeEnded ->
                                scope.launch { snackbarHostState.showSnackbar(recordingEnded) }
                            GuideRecordDecision.NothingOnAir ->
                                scope.launch { snackbarHostState.showSnackbar(recordingNothing) }
                        }
                    }
                }
            } else {
                null
            },
            recordingPadding = recordingPadding.takeIf { recordingsState.canPadRecordings },
            onShowProgrammeDetails = { channel, programme ->
                detailsTarget = ProgrammeDetailsTarget(channel = channel, programme = programme)
            },
            onDismissDetails = { detailsTarget = null },
            onDismissActions = { actionsTarget = null },
            menuActions = LiveTvPhoneMenuActions(
                onSearch = { overlay = LiveTvPhoneOverlayScreen.SEARCH },
                onOrder = { overlay = LiveTvPhoneOverlayScreen.ORDER },
                onReminders = if (enabled != null) {
                    { overlay = LiveTvPhoneOverlayScreen.REMINDERS }
                } else {
                    null
                },
                onRecordings = if (enabled != null) {
                    { overlay = LiveTvPhoneOverlayScreen.RECORDINGS }
                } else {
                    null
                },
                onSettings = { settingsOpen = true },
            ),
            sportsContent = sportsContent,
            castUi = liveCastUi,
            onOpenCast = { castPickerOpen = true },
            guideLook = guideLook,
            followedTeams = followedTeams,
            showGenreFilterChips = hasGuideCustomizationPro,
            onToggleGenreFilter = { genre ->
                scope.launch {
                    val result = guideCustomizationResolver.update { current ->
                        val updated = if (genre in current.hiddenGenres) {
                            current.hiddenGenres - genre
                        } else {
                            current.hiddenGenres + genre
                        }
                        current.copy(hiddenGenres = updated)
                    }
                    if (result is GuideCustomizationResult.NeedsPro) {
                        showPro = true
                    }
                }
            },
            onClearGenreFilters = {
                scope.launch {
                    val result = guideCustomizationResolver.update { current ->
                        current.copy(hiddenGenres = emptySet())
                    }
                    if (result is GuideCustomizationResult.NeedsPro) {
                        showPro = true
                    }
                }
            },
            modifier = modifier,
        )
    }
    if (castPickerOpen && liveCastUi != null) {
        liveCastUi.TargetPicker(channel = null, handoff = null, onDismiss = { castPickerOpen = false })
    }
    if (settingsOpen) {
        LiveTvSettingsScreen(onDismiss = { settingsOpen = false })
    }
    listPickerChannel?.let { channel ->
        AddToListPhoneSheet(
            channel = channel,
            onRequirePro = {
                listPickerChannel = null
                showPro = true
            },
            onDismiss = { listPickerChannel = null },
            favoriteLists = favoriteLists,
            entitlements = entitlements,
        )
    }
    if (showPro) {
        ProScreen(onDismiss = { showPro = false })
    }
}

/**
 * The stateless guide screen: tabs, the Guide body (group chips, channel list or EPG grid, pull to
 * refresh), and the long-press actions sheet. Everything it shows comes from [state] and the flags
 * and callbacks it is given, so a UI test can drive it without Koin or a gateway.
 */
@Composable
internal fun LiveTvPhoneContent(
    state: GuideUiState,
    nowUtcMs: Long,
    tabs: List<LiveTvPhoneTab>,
    selectedTab: LiveTvPhoneTab,
    gridVisible: Boolean,
    actionsTarget: ChannelActionsTarget?,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (LiveTvPhoneTab) -> Unit,
    onToggleGrid: () -> Unit,
    onSelectGroup: (String) -> Unit,
    onPlay: (LiveChannelEntity) -> Unit,
    onActivateProgramme: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onVisibleRow: (Int) -> Unit,
    onShiftWindow: (Long) -> Unit,
    onJumpToNow: () -> Unit,
    onRefresh: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSetReminder: (LiveChannelEntity, GuideProgrammeDto) -> Unit,
    onDismissActions: () -> Unit,
    detailsTarget: ProgrammeDetailsTarget? = null,
    reminderKeys: Set<String> = emptySet(),
    scheduledRecordingKeys: Set<String> = emptySet(),
    gatewayEnabled: Boolean = true,
    onShowProgrammeDetails: ((LiveChannelEntity, GuideProgrammeDto) -> Unit)? = null,
    onAddToList: ((LiveChannelEntity) -> Unit)? = null,
    onRemoveReminder: ((GuideProgrammeDto) -> Unit)? = null,
    onDismissDetails: () -> Unit = {},
    menuActions: LiveTvPhoneMenuActions? = null,
    onRecord: ((LiveChannelEntity, GuideProgrammeDto?, RecordingPadding?) -> Unit)? = null,
    recordingPadding: RecordingPadding? = null,
    sportsContent: @Composable () -> Unit = {},
    castUi: LiveCastUi? = null,
    onOpenCast: () -> Unit = {},
    guideLook: ResolvedPhoneGuideLook = ResolvedPhoneGuideLook.Default,
    followedTeams: List<FollowedTeam> = emptyList(),
    showGenreFilterChips: Boolean = false,
    onToggleGenreFilter: (GuideGenre) -> Unit = {},
    onClearGenreFilters: () -> Unit = {},
    onEditGroups: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val activeTab = if (selectedTab in tabs) selectedTab else LiveTvPhoneTab.GUIDE
    val bottomClearance = rememberLiveTvBottomContentPadding()
    CompositionLocalProvider(
        LocalPhoneGuideLook provides guideLook,
        LocalGuideGenrePalette provides guideLook.palette,
    ) {
        val backdropModifier = if (activeTab == LiveTvPhoneTab.GUIDE && !guideLook.theme.useDefaultBackdrop) {
            Modifier.background(guideLook.theme.pageBackground)
        } else {
            Modifier.liveTvPageBackdrop()
        }
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(backdropModifier),
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                ),
                topBar = {
                    LiveTvTopBar(
                        title = stringResource(R.string.livetv_nav_title),
                        onBackClick = null,
                        containerColor = Color.Transparent,
                        centerTitle = false,
                        actions = {
                            if (castUi?.isAvailable == true) {
                                val castLabel = stringResource(R.string.livetv_phone_player_cast)
                                IconButton(
                                    onClick = onOpenCast,
                                    modifier = Modifier.semantics { contentDescription = castLabel },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Cast,
                                        contentDescription = null,
                                        tint = if (castUi.activeTargetName != null) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            LiveTvPhoneColors.OnSurface
                                        },
                                    )
                                }
                            }
                            if (activeTab == LiveTvPhoneTab.GUIDE) {
                                val toggleLabel = stringResource(
                                    if (gridVisible) R.string.livetv_phone_list_show else R.string.livetv_phone_grid_show,
                                )
                                IconButton(
                                    onClick = onToggleGrid,
                                    modifier = Modifier.semantics { contentDescription = toggleLabel },
                                ) {
                                    Icon(
                                        imageVector = if (gridVisible) {
                                            Icons.AutoMirrored.Filled.ViewList
                                        } else {
                                            Icons.Outlined.GridView
                                        },
                                        contentDescription = null,
                                        tint = LiveTvPhoneColors.OnSurface,
                                    )
                                }
                                menuActions?.let { GuideTopBarActions(actions = it) }
                            }
                        },
                    )
                },
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.padding(bottom = bottomClearance),
                    )
                },
            ) { innerPadding ->
                Column(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                    castUi?.StatusBar(modifier = Modifier)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val chipSelectedBg = if (activeTab == LiveTvPhoneTab.GUIDE) {
                            guideLook.theme.chipSelectedBg
                        } else {
                            LiveTvPhoneColors.Paper
                        }
                        val chipSelectedFg = if (activeTab == LiveTvPhoneTab.GUIDE) {
                            guideLook.theme.chipSelectedFg
                        } else {
                            LiveTvPhoneColors.Ink
                        }
                        tabs.forEach { tab ->
                            LiveTvFilterChip(
                                label = stringResource(tab.labelRes),
                                selected = tab == activeTab,
                                onClick = { onSelectTab(tab) },
                                role = Role.Tab,
                                selectedBackgroundColor = chipSelectedBg,
                                selectedContentColor = chipSelectedFg,
                            )
                        }
                    }
                    when (activeTab) {
                        LiveTvPhoneTab.GUIDE -> GuideBody(
                            state = state,
                            nowUtcMs = nowUtcMs,
                            gridVisible = gridVisible,
                            selectedChannelId = actionsTarget?.channel?.channelId ?: detailsTarget?.channel?.channelId,
                            selectedProgrammeId = actionsTarget?.programme?.id ?: detailsTarget?.programme?.id,
                            reminderKeys = reminderKeys,
                            scheduledRecordingKeys = scheduledRecordingKeys,
                            guideLook = guideLook,
                            followedTeams = followedTeams,
                            showGenreFilterChips = showGenreFilterChips,
                            onToggleGenreFilter = onToggleGenreFilter,
                            onClearGenreFilters = onClearGenreFilters,
                            onSelectGroup = onSelectGroup,
                            onEditGroups = onEditGroups,
                            onPlay = onPlay,
                            onActivateProgramme = onActivateProgramme,
                            onLongPress = onLongPress,
                            onVisibleRow = onVisibleRow,
                            onShiftWindow = onShiftWindow,
                            onJumpToNow = onJumpToNow,
                            onRefresh = onRefresh,
                            modifier = Modifier.weight(1f),
                        )
                        LiveTvPhoneTab.SPORTS -> Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            sportsContent()
                        }
                        // Recordings (todo 60) and Multi-view are hidden by LiveTvPhoneTabFlags, so no tab selects them.
                        LiveTvPhoneTab.RECORDINGS, LiveTvPhoneTab.MULTI_VIEW -> Unit
                    }
                }
            }
        }

        actionsTarget?.let { target ->
            val nowNext = nowNextFor(state.programmesFor(target.channel), nowUtcMs)
            val capabilities = if (gatewayEnabled) {
                capabilitiesForChannel(target.channel.channelId)
            } else {
                SourceCapabilities.LOCAL
            }
            ChannelActionsSheet(
                target = target,
                isFavorite = state.isFavorite(target.channel.channelId),
                reminderProgramme = reminderProgrammeFor(
                    programme = target.programme ?: nowNext.next,
                    nowUtcMs = nowUtcMs,
                ),
                onToggleFavorite = onToggleFavorite,
                onSetReminder = onSetReminder,
                onDismiss = onDismissActions,
                onRecord = onRecord,
                recordingPadding = recordingPadding,
                paddingChoice = recordingPaddingChoice(
                    programme = target.programme ?: nowNext.now,
                    nowMs = nowUtcMs,
                    canPad = recordingPadding != null,
                ),
                detailsProgramme = target.programme ?: nowNext.now,
                onShowDetails = onShowProgrammeDetails,
                onAddToList = onAddToList,
                capabilities = capabilities,
            )
        }

        detailsTarget?.let { target ->
            val capabilities = if (gatewayEnabled) {
                capabilitiesForChannel(target.channel.channelId)
            } else {
                SourceCapabilities.LOCAL
            }
            val startMs = parseGuideInstantMs(target.programme.start)
            val endMs = parseGuideInstantMs(target.programme.end)
            val isReminded = capabilities.canReminders &&
                startMs != null &&
                reminderKeys.hasReminderFor(
                    channelId = target.channel.channelId,
                    programmeId = target.programme.id,
                    startMs = startMs,
                )
            val isRecordingScheduled = capabilities.canRecord &&
                startMs != null &&
                endMs != null &&
                scheduledRecordingKeys.hasScheduledRecordingFor(
                    channelId = target.channel.channelId,
                    startMs = startMs,
                    endMs = endMs,
                )
            val highlightRule = remember(target.programme, target.channel.name, guideLook, followedTeams) {
                if (!guideLook.hasHighlights) {
                    null
                } else {
                    guideLook.compiled.highlightFor(
                        programme = target.programme,
                        channelName = target.channel.name,
                        followedTeams = followedTeams,
                    )
                }
            }
            ProgrammeDetailsSheet(
                target = target,
                nowUtcMs = nowUtcMs,
                isReminded = isReminded,
                isRecordingScheduled = isRecordingScheduled,
                onWatch = onPlay,
                onSetReminder = onSetReminder,
                onRemoveReminder = onRemoveReminder,
                onRecord = onRecord?.let { record -> { ch, prog, padding -> record(ch, prog, padding) } },
                recordingPadding = recordingPadding,
                onDismiss = onDismissDetails,
                capabilities = capabilities,
                highlightRule = highlightRule,
            )
        }
    }
}

/** The guide body: group chips, optional Pro genre chips, grid window controls, then the list or grid. */
@Composable
private fun GuideBody(
    state: GuideUiState,
    nowUtcMs: Long,
    gridVisible: Boolean,
    selectedChannelId: String?,
    selectedProgrammeId: String?,
    reminderKeys: Set<String>,
    scheduledRecordingKeys: Set<String>,
    guideLook: ResolvedPhoneGuideLook,
    followedTeams: List<FollowedTeam>,
    showGenreFilterChips: Boolean,
    onToggleGenreFilter: (GuideGenre) -> Unit,
    onClearGenreFilters: () -> Unit,
    onSelectGroup: (String) -> Unit,
    onEditGroups: (() -> Unit)?,
    onPlay: (LiveChannelEntity) -> Unit,
    onActivateProgramme: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onLongPress: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onVisibleRow: (Int) -> Unit,
    onShiftWindow: (Long) -> Unit,
    onJumpToNow: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(Unit) {
        LivePerf.mark("guide_open")
        onDispose { }
    }
    var rowPlaced by remember { mutableStateOf(false) }
    var usableMarked by remember { mutableStateOf(false) }
    var allGroupsOpen by rememberSaveable { mutableStateOf(false) }
    val programmesLoaded = state.channels.any { state.programmesFor(it).isNotEmpty() }
    LaunchedEffect(rowPlaced, programmesLoaded) {
        if (rowPlaced && programmesLoaded && !usableMarked) {
            usableMarked = true
            LivePerf.mark("guide_usable")
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        GroupChips(
            groups = state.groups,
            selectedGroupId = state.selectedGroupId,
            onSelectGroup = onSelectGroup,
            onShowAllGroups = { allGroupsOpen = true },
        )
        if (showGenreFilterChips) {
            PhoneGuideGenreChips(
                look = guideLook,
                onToggleGenre = onToggleGenreFilter,
                onClearHidden = onClearGenreFilters,
            )
        }
        if (gridVisible) {
            GridWindowBar(
                onEarlier = { onShiftWindow(-state.windowDurationMs) },
                onNow = onJumpToNow,
                onLater = { onShiftWindow(state.windowDurationMs) },
            )
        }
        if (state.guideError != null && state.channels.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LiveTvPhoneColors.SurfaceContainerHigh)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_phone_guide_error),
                    color = LiveTvPhoneColors.OnSurface,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRefresh) {
                    Text(stringResource(R.string.livetv_phone_retry))
                }
            }
        }
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                state.channels.isEmpty() -> EmptyGuide(state = state, onRetry = onRefresh)
                gridVisible -> PhoneEpgGrid(
                    channels = state.channels,
                    state = state,
                    nowUtcMs = nowUtcMs,
                    onProgramme = onActivateProgramme,
                    onLongPress = onLongPress,
                    onVisibleRow = onVisibleRow,
                    selectedChannelId = selectedChannelId,
                    selectedProgrammeId = selectedProgrammeId,
                    reminderKeys = reminderKeys,
                    scheduledRecordingKeys = scheduledRecordingKeys,
                    followedTeams = followedTeams,
                    onRowPlaced = {
                        if (!rowPlaced) {
                            rowPlaced = true
                            LivePerf.mark("guide_first_paint")
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                else -> GuideChannelList(
                    channels = state.channels,
                    state = state,
                    nowUtcMs = nowUtcMs,
                    onPlay = onPlay,
                    onLongPress = { channel -> onLongPress(channel, null) },
                    onVisibleRow = onVisibleRow,
                    reminderKeys = reminderKeys,
                    scheduledRecordingKeys = scheduledRecordingKeys,
                    followedTeams = followedTeams,
                    onRowPlaced = {
                        if (!rowPlaced) {
                            rowPlaced = true
                            LivePerf.mark("guide_first_paint")
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    if (allGroupsOpen && state.groups.isNotEmpty()) {
        AllGroupsPhoneSheet(
            groups = state.groups,
            selectedGroupId = state.selectedGroupId,
            onSelectGroup = onSelectGroup,
            onEditGroups = onEditGroups,
            onDismiss = { allGroupsOpen = false },
        )
    }
}

/** Earlier, Now and Later controls for the EPG grid's three-hour window. */
@Composable
private fun GridWindowBar(
    onEarlier: () -> Unit,
    onNow: () -> Unit,
    onLater: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiveTvControlPill(
            label = stringResource(R.string.livetv_phone_grid_earlier),
            onClick = onEarlier,
        )
        LiveTvControlPill(
            label = stringResource(R.string.livetv_phone_grid_now),
            onClick = onNow,
        )
        LiveTvControlPill(
            label = stringResource(R.string.livetv_phone_grid_later),
            onClick = onLater,
        )
    }
}

/**
 * Centered status inside a scrollable list so pull to refresh still works on an empty or failed catalog.
 */
@Composable
private fun EmptyGuide(
    state: GuideUiState,
    onRetry: () -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Box(
                modifier = Modifier
                    .fillParentMaxSize()
                    .padding(bottom = rememberLiveTvBottomContentPadding()),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    state.isLoading -> LiveTvLoadingState()
                    state.error != null || state.guideError != null -> LiveTvErrorState(
                        message = stringResource(
                            if (state.error != null) R.string.livetv_phone_error else R.string.livetv_phone_guide_error,
                        ),
                        onRetry = onRetry,
                        retryLabel = stringResource(R.string.livetv_phone_retry),
                    )
                    else -> LiveTvEmptyState(
                        title = stringResource(R.string.livetv_phone_empty_group),
                        icon = Icons.Outlined.LiveTv,
                    )
                }
            }
        }
    }
}

/**
 * Debug-only tuning surface: tunes [initialChannelId] and renders [LivePlayerController]'s player
 * full screen. It stays until the phone player (todo 55) replaces it.
 */
@Composable
private fun LiveTvDebugTuner(
    initialChannelId: Int?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val channelSource: GuideChannelSource = koinInject()
    val controller: LivePlayerController = koinInject()
    val state by controller.state.collectAsState()
    val tuningLabel = stringResource(R.string.livetv_debug_tuning)

    LaunchedEffect(initialChannelId) {
        val channelId = initialChannelId ?: lowestNumberedChannelId(channelSource)
        if (channelId != null) controller.tune(channelId)
    }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { context ->
                PlayerView(context).apply { useController = false }
            },
            update = { playerView -> playerView.player = controller.player },
            modifier = Modifier.fillMaxSize(),
        )
        Column(modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
            TextButton(onClick = onClose) {
                Text(stringResource(R.string.livetv_debug_close))
            }
            val tuning = state as? LiveState.Tuning
            if (tuning != null) {
                Text(
                    text = "${tuning.channel.name.ifBlank { tuning.channel.id.toString() }} · $tuningLabel",
                    color = Color.White,
                )
            }
        }
    }
}

/** The lowest-numbered guide channel of the cached catalog, refreshing once if the cache is empty. */
private suspend fun lowestNumberedChannelId(channelSource: GuideChannelSource): Int? {
    var snapshot = channelSource.state.first()
    if (snapshot.channels.isEmpty()) {
        channelSource.refresh()
        snapshot = channelSource.state.first()
    }
    val ordered = snapshot.guideChannels.filter { it.number != null }.minByOrNull { it.number!! }
        ?: snapshot.guideChannels.firstOrNull()
    return ordered?.channelId?.toIntOrNull()
}
