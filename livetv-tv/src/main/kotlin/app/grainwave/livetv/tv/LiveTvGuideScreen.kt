// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvErrorView
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvPaneHeader
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.custom.GuideCustomizationResolver
import app.grainwave.livetv.guide.custom.HighlightRuleKind
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.pro.Entitlements
import app.grainwave.livetv.pro.ProFeature
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.hasScheduledRecordingFor
import app.grainwave.livetv.reminders.hasReminderFor
import app.grainwave.livetv.remote.RemoteAction
import app.grainwave.livetv.remote.RemoteShortcutResolver
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelGroupView
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.tv.actions.ChannelActionsDialog
import app.grainwave.livetv.tv.favorites.AddToListTvDialog
import app.grainwave.livetv.tv.guide.GuideHeader
import app.grainwave.livetv.tv.guide.GuidePreviewPane
import app.grainwave.livetv.tv.guide.LiveTvGuideGrid
import app.grainwave.livetv.tv.guide.ResolvedGuideLook
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.rail.ChannelOrderEditor
import app.grainwave.livetv.tv.rail.ChannelOrderEditorState
import app.grainwave.livetv.tv.rail.LiveGroupRail
import app.grainwave.livetv.tv.recordings.RecordWithPaddingDialog
import app.grainwave.livetv.tv.recordings.RecordingPaddingChoice
import app.grainwave.livetv.tv.recordings.recordPaddingPlanFor
import app.grainwave.livetv.tv.search.isLiveSearchKey
import org.koin.compose.koinInject

/** Reserved height for the compact preview strip below the guide grid at default font scale. */
private val GUIDE_PREVIEW_RESERVED_HEIGHT: Dp = 76.dp

/** Maximum width for the single-line toolbar notice so it never squeezes tabs or action buttons. */
private val GUIDE_TOOLBAR_NOTICE_MAX_WIDTH: Dp = 240.dp

/** D-pad keys: pressing one means the user is moving focus, so the guide stops placing focus for them. */
private val GUIDE_DPAD_KEYS = setOf(
    Key.DirectionUp,
    Key.DirectionDown,
    Key.DirectionLeft,
    Key.DirectionRight,
    Key.DirectionCenter,
)

/** A channel whose actions menu is open, and the programme cell it was opened on. */
private data class ChannelActionsTarget(
    val channel: LiveChannelEntity,
    val programme: GuideProgrammeDto?,
)

/** The programme a "Record with extra time" is being set up for, and what it can change. */
private data class RecordPaddingTarget(
    val channel: LiveChannelEntity,
    val programme: GuideProgrammeDto,
    val choice: RecordingPaddingChoice,
)

/** The gateway group being reordered and the channel whose Move action opened the editor. */
private data class ChannelOrderTarget(
    val groupId: String,
    val channelId: String,
)

/**
 * The groups whose channels can be reordered. A sports-only group is one of them: its channels open the
 * actions menu from Favorites and custom lists.
 */
private val GuideUiState.orderableGroups: List<ChannelGroupView>
    get() = groups.filter { !it.isVirtual } + sportsOnlyGroups

/**
 * The Live TV guide: a toolbar, then the group rail on the left and, on the right, the timeline
 * header, the programme grid and the preview pane.
 *
 * The header and the grid share one horizontal scroll state, so the ruler and the programmes stay
 * aligned. The rail's expanded state lives here. Effects from the ViewModel are handled here too:
 * a tune becomes [onPlay], a reminder becomes [onRequestReminder], and a long press opens the
 * channel actions menu, whose Move row opens the channel-order editor for the channel's group.
 *
 * [returnTarget] chooses where focus lands when [restoreFocusOnEntry] is true (falling back to
 * [GuideReturnTarget.Channel] when that control is not shown).
 *
 * Preview: [onPreviewTune] / [onPreviewRelease] map the pane's policy to the shared controller.
 */
@Composable
internal fun LiveTvGuideScreen(
    viewModel: LiveTvTvViewModel,
    guide: GuideUiState,
    nowUtcMs: Long,
    previewPlayer: Player?,
    noticeRes: Int?,
    onPlay: (LiveChannel) -> Unit,
    onPreviewTune: (LiveChannel) -> Unit,
    onPreviewRelease: () -> Unit,
    onRequestReminder: (channelId: String, programme: GuideProgrammeDto) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onDebugTuneFirst: () -> Unit,
    onSelectSection: (LiveTvSection) -> Unit,
    modifier: Modifier = Modifier,
    onShortcutSection: (LiveTvSection) -> Unit = onSelectSection,
    onOverlayOpenChange: (Boolean) -> Unit = {},
    contentTopInset: Dp = 0.dp,
    restoreFocusOnEntry: Boolean = false,
    onOpenMultiView: ((LiveChannelEntity) -> Unit)? = null,
    onLastChannel: (() -> Unit)? = null,
    onOpenPro: (() -> Unit)? = null,
    onRecord: ((LiveChannelEntity, GuideProgrammeDto?, RecordingPadding?) -> Unit)? = null,
    onRecordWithPadding: ((LiveChannelEntity, GuideProgrammeDto, RecordingPadding) -> Unit)? = null,
    canPadRecordings: Boolean = false,
    visibleSections: List<LiveTvSection> = LiveTvSection.entries,
    reminderKeys: Set<String> = emptySet(),
    scheduledRecordingKeys: Set<String> = emptySet(),
    suppressPreview: Boolean = false,
    onUserKeyPressed: () -> Unit = {},
    onRefresh: () -> Unit = { viewModel.refresh() },
    onEditGroups: (() -> Unit)? = null,
    returnTarget: GuideReturnTarget = GuideReturnTarget.Channel,
) {
    DisposableEffect(Unit) {
        LivePerf.mark("guide_open")
        onDispose { }
    }
    val currentGuide by rememberUpdatedState(guide)
    val currentPlay by rememberUpdatedState(onPlay)
    val currentReminder by rememberUpdatedState(onRequestReminder)

    val entitlements: Entitlements = koinInject()
    val preferences: LiveTvPreferences = koinInject()
    val remoteShortcutResolver: RemoteShortcutResolver = koinInject()
    val guideCustomizationResolver: GuideCustomizationResolver = koinInject()
    val sportsSource: SportsSource = koinInject()
    val savedShortcuts by preferences.remoteShortcuts.collectAsState(initial = preferences.current.remoteShortcuts)
    val guideCustomization by guideCustomizationResolver.effective.collectAsState(
        initial = guideCustomizationResolver.currentEffective(),
    )
    val guideLook = remember(guideCustomization) { ResolvedGuideLook.from(guideCustomization) }
    val followedTeams by sportsSource.followedTeams.collectAsState()
    val hasTeamHighlightRules = remember(guideCustomization.highlightRules) {
        guideCustomization.highlightRules.any { it.kind == HighlightRuleKind.TEAM }
    }
    LaunchedEffect(hasTeamHighlightRules, visibleSections) {
        if (hasTeamHighlightRules && LiveTvSection.Sports in visibleSections) {
            runCatching { sportsSource.refreshFollowsIfDue() }
        }
    }
    val effectiveReturnTarget = when (returnTarget) {
        GuideReturnTarget.Channel -> GuideReturnTarget.Channel
        GuideReturnTarget.EditGroups ->
            if (onEditGroups != null) GuideReturnTarget.EditGroups else GuideReturnTarget.Channel
        GuideReturnTarget.SearchButton -> GuideReturnTarget.SearchButton
        GuideReturnTarget.SettingsButton -> GuideReturnTarget.SettingsButton
        is GuideReturnTarget.Tab ->
            if (returnTarget.section in visibleSections) returnTarget else GuideReturnTarget.Channel
    }
    val restoreRailOnEntry = restoreFocusOnEntry && effectiveReturnTarget == GuideReturnTarget.EditGroups
    val enterOnChannel = !restoreFocusOnEntry || effectiveReturnTarget == GuideReturnTarget.Channel

    var railExpanded by remember { mutableStateOf(restoreRailOnEntry) }
    var actionsTarget by remember { mutableStateOf<ChannelActionsTarget?>(null) }
    var paddingTarget by remember { mutableStateOf<RecordPaddingTarget?>(null) }
    var addToListChannel by remember { mutableStateOf<LiveChannelEntity?>(null) }
    var showProFallback by remember { mutableStateOf(false) }
    var editingTarget by remember { mutableStateOf<ChannelOrderTarget?>(null) }
    val railFocus = remember { FocusRequester() }
    val guideFocus = remember { FocusRequester() }
    // Focus entering the guide from outside lands on the cell this requester is attached to (see LiveTvGuideGrid).
    val guideEntryFocus = remember { FocusRequester() }
    val emptyRetryFocus = remember { FocusRequester() }
    val searchButtonFocus = remember { FocusRequester() }
    val settingsButtonFocus = remember { FocusRequester() }
    val errorRetryFocus = remember { FocusRequester() }
    val tabFocusRequesters = remember { LiveTvSection.entries.associateWith { FocusRequester() } }
    val lanesScroll = rememberScrollState()
    // Both reset when the screen leaves composition (LiveTvTvRoot shows it in a when branch), so each
    // entry starts with no user key press and no focus inside the guide.
    var userNavigated by remember { mutableStateOf(false) }
    var guideHasFocus by remember { mutableStateOf(false) }
    var toolbarHasFocus by remember { mutableStateOf(false) }
    var errorRetryHasFocus by remember { mutableStateOf(false) }
    var wasErrorRetryFocused by remember { mutableStateOf(false) }
    var gridFocusRequestToken by remember { mutableIntStateOf(0) }
    var handledEmptyFocusToken by remember { mutableIntStateOf(0) }
    fun requestGridFocus() {
        gridFocusRequestToken++
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is GuideEffect.TuneChannel ->
                    currentPlay(LiveChannel(id = effect.channelId, name = effect.channelName))
                is GuideEffect.RequestReminder -> currentReminder(effect.channelId, effect.programme)
                is GuideEffect.ShowChannelActions -> currentGuide.findChannel(effect.channelId)?.let { channel ->
                    actionsTarget = ChannelActionsTarget(channel = channel, programme = effect.programme)
                }
            }
        }
    }

    val editing = editingTarget?.let { target ->
        guide.orderableGroups.firstOrNull { it.id == target.groupId }?.let { group -> group to target.channelId }
    }
    val overlaysOpen = actionsTarget != null || paddingTarget != null || addToListChannel != null ||
        showProFallback || editing != null
    val focusActive = !railExpanded && !overlaysOpen
    val shortcutHandler = rememberRemoteShortcutKeyHandler(
        resolver = remoteShortcutResolver,
        savedAssignments = savedShortcuts,
        onAction = { action ->
            when (action) {
                RemoteAction.FAVORITES -> {
                    railExpanded = false
                    viewModel.onAction(GuideAction.SelectGroup(ChannelGroupIds.FAVORITES))
                    requestGridFocus()
                }
                RemoteAction.RECORDINGS -> onShortcutSection(LiveTvSection.Recordings)
                RemoteAction.SPORTS -> onShortcutSection(LiveTvSection.Sports)
                RemoteAction.MULTI_VIEW -> {
                    if (!entitlements.has(ProFeature.MULTI_VIEW)) {
                        if (onOpenPro != null) onOpenPro() else showProFallback = true
                    } else {
                        val targetChannel = currentGuide.focusedChannel
                            ?: currentGuide.channels.getOrNull(currentGuide.focusedPosition.row)
                            ?: currentGuide.previewChannel
                            ?: currentGuide.channels.firstOrNull()
                        targetChannel?.let { channel -> onOpenMultiView?.invoke(channel) }
                    }
                }
                RemoteAction.LAST_CHANNEL -> onLastChannel?.invoke()
                RemoteAction.AUDIO_TRACK, RemoteAction.DEFAULT, RemoteAction.NONE -> Unit
            }
        },
    )
    LaunchedEffect(overlaysOpen) {
        if (overlaysOpen) shortcutHandler.cancel()
    }
    LaunchedEffect(focusActive) { liveRailTrace { "guide focusActive=$focusActive railExpanded=$railExpanded" } }
    // The expanded rail, order editor and Pro fallback own Back, so the root must tell the shell to step aside.
    val currentOverlayOpenChange by rememberUpdatedState(onOverlayOpenChange)
    val ownsBack = railExpanded || editing != null || showProFallback
    LaunchedEffect(ownsBack) { currentOverlayOpenChange(ownsBack) }
    DisposableEffect(Unit) { onDispose { currentOverlayOpenChange(false) } }

    // Back in the open group list closes it and returns focus to the grid cell (or empty retry).
    LiveTvBackHandler(
        enabled = railExpanded && !overlaysOpen,
        reattachKey = railExpanded,
        onBack = {
            userNavigated = true
            railExpanded = false
            requestGridFocus()
        },
    )

    // After a menu, dialog, or the order editor closes, return focus to the focused grid cell.
    var wasOverlaysOpen by remember { mutableStateOf(false) }
    LaunchedEffect(overlaysOpen) {
        if (wasOverlaysOpen && !overlaysOpen && !railExpanded) {
            requestGridFocus()
        }
        wasOverlaysOpen = overlaysOpen
    }

    // Back from the player, search, settings or another tab: the shell moves focus to its top bar,
    // outside this screen. Take it back to the requested return target until the user presses a D-pad
    // key here or focus arrives. The shell's top bar is never a target for this.
    val currentFocusActive by rememberUpdatedState(focusActive)
    LaunchedEffect(
        guideHasFocus,
        restoreFocusOnEntry,
        effectiveReturnTarget,
        userNavigated,
        guide.channels.isEmpty(),
        guide.isLoading,
    ) {
        if (!restoreFocusOnEntry || guideHasFocus || userNavigated) return@LaunchedEffect
        when (val target = effectiveReturnTarget) {
            GuideReturnTarget.EditGroups -> {
                requestFocusWhenAttached(
                    traceLabel = "guideRail",
                    stopWhen = { guideHasFocus || userNavigated },
                ) { railFocus }
            }
            GuideReturnTarget.SearchButton -> {
                requestFocusWhenAttached(
                    traceLabel = "guideSearch",
                    stopWhen = { guideHasFocus || userNavigated || !currentFocusActive },
                ) { searchButtonFocus }
            }
            GuideReturnTarget.SettingsButton -> {
                requestFocusWhenAttached(
                    traceLabel = "guideSettings",
                    stopWhen = { guideHasFocus || userNavigated || !currentFocusActive },
                ) { settingsButtonFocus }
            }
            is GuideReturnTarget.Tab -> {
                requestFocusWhenAttached(
                    traceLabel = "guideTab_${target.section.name}",
                    stopWhen = { guideHasFocus || userNavigated || !currentFocusActive },
                ) { tabFocusRequesters[target.section] }
            }
            GuideReturnTarget.Channel -> {
                if (guide.channels.isNotEmpty()) {
                    requestFocusWhenAttached(
                        traceLabel = "guideEntry",
                        stopWhen = { guideHasFocus || userNavigated || !currentFocusActive },
                    ) { guideEntryFocus }
                } else if (!guide.isLoading) {
                    requestFocusWhenAttached(
                        traceLabel = "guideEmptyRetry",
                        stopWhen = { guideHasFocus || userNavigated || !currentFocusActive },
                    ) { emptyRetryFocus }
                } else {
                    // The grid takes focus from the tab once the channels are there.
                    requestFocusWhenAttached(
                        traceLabel = "guideLoadingTab",
                        stopWhen = { guideHasFocus || userNavigated || !currentFocusActive },
                    ) { tabFocusRequesters[LiveTvSection.Guide] }
                }
            }
        }
    }

    val showProgrammesErrorRetry = guide.channels.isNotEmpty() && guide.guideError != null
    val toolbarDownTarget = if (showProgrammesErrorRetry) errorRetryFocus else guideFocus
    LaunchedEffect(showProgrammesErrorRetry) {
        if (!showProgrammesErrorRetry && wasErrorRetryFocused && currentFocusActive) {
            wasErrorRetryFocused = false
            requestGridFocus()
        }
        if (!showProgrammesErrorRetry) {
            errorRetryHasFocus = false
        }
    }
    LaunchedEffect(railExpanded) {
        if (railExpanded) wasErrorRetryFocused = false
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(guideLook.theme.background)
            .onFocusChanged { focus ->
                liveRailTrace { "guide hasFocus=${focus.hasFocus}" }
                guideHasFocus = focus.hasFocus
            }
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    onUserKeyPressed()
                }
                // A new Back press leaves for the top bar, so the entry must not take focus back either.
                val leaves = event.key == Key.Back && event.nativeKeyEvent.repeatCount == 0
                if (event.type == KeyEventType.KeyDown && (event.key in GUIDE_DPAD_KEYS || leaves)) {
                    if (!userNavigated) liveRailTrace { "guide userNavigated=true" }
                    userNavigated = true
                }
                if (!overlaysOpen && shortcutHandler.onKeyEvent(event, allowLong0 = true)) {
                    return@onPreviewKeyEvent true
                }
                if (event.type == KeyEventType.KeyDown && isLiveSearchKey(event.nativeKeyEvent.keyCode)) {
                    onOpenSearch()
                    true
                } else {
                    false
                }
            },
    ) {
        // Entering this group from outside (the shell's top bar, or its default hand-off) lands on the
        // entry cell. Without that cell composed yet, the entry falls back to the default focus search.
        Column(
            modifier = Modifier
                .fillMaxSize()
                // Content starts under the shell's top bar (contentTopInset) and keeps 10-foot side margins.
                .padding(start = LiveTvDimens.SafeArea, end = LiveTvDimens.SafeArea, top = contentTopInset, bottom = 16.dp)
                .focusGroup()
                .focusProperties {
                    // Only focus entering the guide from outside (the top bar) lands on the entry cell. Focus
                    // moving inside it (grid to rail, toolbar to grid) must not be pulled back to the entry cell.
                    onEnter = {
                        liveRailTrace { "guide onEnter guideHasFocus=$guideHasFocus userNavigated=$userNavigated" }
                        // After a D-pad press, focus re-entering the guide (the rail's handle is replaced and
                        // focus is dropped, then the rail's rows take it) must stay where the user put it.
                        if (!guideHasFocus && !userNavigated) {
                            val target = if (restoreFocusOnEntry) effectiveReturnTarget else GuideReturnTarget.Channel
                            val entryFocus = when (target) {
                                GuideReturnTarget.EditGroups -> railFocus
                                GuideReturnTarget.SearchButton -> searchButtonFocus
                                GuideReturnTarget.SettingsButton -> settingsButtonFocus
                                is GuideReturnTarget.Tab -> tabFocusRequesters[target.section]
                                GuideReturnTarget.Channel -> when {
                                    currentGuide.channels.isNotEmpty() -> guideEntryFocus
                                    !currentGuide.isLoading -> emptyRetryFocus
                                    else -> null
                                }
                            }
                            val granted = entryFocus?.tryRequestFocus() ?: false
                            liveRailTrace { "guide onEnter entryRequest granted=$granted" }
                        }
                    }
                },
        ) {
            // One row: the section tabs on the left, the guide's actions on the right. Down from a tab or an
            // action goes to the programme-error Retry pill when shown, else into the grid. Its target stays
            // attached while this row is shown, because an unattached FocusRequester fails the focus search.
            LiveTvSectionTabs(
                selected = LiveTvSection.Guide,
                onSelect = onSelectSection,
                modifier = Modifier.onFocusChanged {
                    toolbarHasFocus = it.hasFocus
                    if (it.hasFocus) wasErrorRetryFocused = false
                },
                downFocus = toolbarDownTarget,
                visibleSections = visibleSections,
                tabFocusRequesters = tabFocusRequesters,
            ) {
                val toolbarDown = Modifier.focusProperties { down = toolbarDownTarget }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiveTvHeroActionPill(
                        label = stringResource(R.string.livetv_root_search),
                        icon = Icons.Outlined.Search,
                        onClick = onOpenSearch,
                        variant = LiveTvPillVariant.Hollow,
                        heightOverride = 34.dp,
                        horizontalPaddingOverride = 14.dp,
                        iconSizeOverride = 16.dp,
                        iconLabelSpacingOverride = 6.dp,
                        labelStyle = LiveTvType.tabLabel(),
                        modifier = toolbarDown.focusRequester(searchButtonFocus),
                    )
                    LiveTvHeroActionPill(
                        label = stringResource(R.string.livetv_root_settings),
                        icon = Icons.Outlined.Settings,
                        onClick = onOpenSettings,
                        variant = LiveTvPillVariant.Hollow,
                        heightOverride = 34.dp,
                        horizontalPaddingOverride = 14.dp,
                        iconSizeOverride = 16.dp,
                        iconLabelSpacingOverride = 6.dp,
                        labelStyle = LiveTvType.tabLabel(),
                        modifier = toolbarDown.focusRequester(settingsButtonFocus),
                    )
                    if (BuildConfig.DEBUG) {
                        LiveTvHeroActionPill(
                            label = stringResource(R.string.livetv_debug_tune_first),
                            icon = Icons.Filled.PlayArrow,
                            onClick = onDebugTuneFirst,
                            variant = LiveTvPillVariant.Hollow,
                            heightOverride = 34.dp,
                            horizontalPaddingOverride = 14.dp,
                            iconSizeOverride = 16.dp,
                            iconLabelSpacingOverride = 6.dp,
                            labelStyle = LiveTvType.tabLabel(),
                            modifier = toolbarDown,
                        )
                    }
                    noticeRes?.let { res ->
                        val noticeText = stringResource(res)
                        Text(
                            text = noticeText,
                            style = LiveTvType.rowDetail(),
                            color = LiveTvColors.SecondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .widthIn(max = GUIDE_TOOLBAR_NOTICE_MAX_WIDTH)
                                .semantics { contentDescription = noticeText },
                        )
                    }
                }
            }
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LiveGroupRail(
                    groups = guide.groups,
                    selectedGroupId = guide.selectedGroupId,
                    expanded = railExpanded,
                    // While the rail is being restored, the shell taking focus for a moment must not close it.
                    onExpandedChange = { if (it || userNavigated || !restoreRailOnEntry) railExpanded = it },
                    onSelectGroup = { groupId -> viewModel.onAction(GuideAction.SelectGroup(groupId)) },
                    railFocusRequester = railFocus,
                    guideFocusRequester = guideFocus,
                    backgroundColor = guideLook.theme.background,
                    onEditGroups = onEditGroups,
                    enterOnEditGroups = restoreRailOnEntry,
                    onExitToGuide = { requestGridFocus() },
                )
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    LaunchedEffect(
                        gridFocusRequestToken,
                        focusActive,
                        guide.channels.isEmpty(),
                        guide.isLoading,
                        enterOnChannel,
                        guideHasFocus,
                        userNavigated,
                    ) {
                        if (!focusActive || guide.channels.isNotEmpty() || guide.isLoading) return@LaunchedEffect
                        val hasExplicitRequest = gridFocusRequestToken > handledEmptyFocusToken
                        val shouldClaimInitial = enterOnChannel && guideHasFocus && !userNavigated
                        if (!hasExplicitRequest && !shouldClaimInitial) return@LaunchedEffect
                        if (hasExplicitRequest) {
                            handledEmptyFocusToken = gridFocusRequestToken
                        }
                        requestFocusWhenAttached(
                            traceLabel = "guideEmptyRetry",
                            stopWhen = { !currentFocusActive || (!hasExplicitRequest && userNavigated) },
                        ) { emptyRetryFocus }
                    }
                    when {
                        guide.channels.isEmpty() && guide.isLoading -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .focusRequester(guideFocus)
                                    .focusGroup(),
                            ) {
                                LiveTvLoadingView(message = stringResource(R.string.livetv_guide_loading))
                            }
                        }
                        guide.channels.isEmpty() && guide.error != null -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .focusRequester(guideFocus)
                                    .focusGroup(),
                            ) {
                                LiveTvErrorView(
                                    message = stringResource(R.string.livetv_guide_load_error),
                                    retryLabel = stringResource(R.string.livetv_guide_retry),
                                    onRetry = onRefresh,
                                    retryFocusRequester = emptyRetryFocus,
                                )
                            }
                        }
                        guide.channels.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .focusRequester(guideFocus)
                                    .focusGroup(),
                            ) {
                                LiveTvErrorView(
                                    message = stringResource(R.string.livetv_guide_empty_group),
                                    retryLabel = stringResource(R.string.livetv_guide_retry),
                                    onRetry = onRefresh,
                                    retryFocusRequester = emptyRetryFocus,
                                )
                            }
                        }
                        else -> {
                            if (guide.guideError != null || guide.isCatalogStale || guide.isGuideStale) {
                                val statusText = stringResource(
                                    if (guide.guideError != null) {
                                        R.string.livetv_guide_programmes_error
                                    } else {
                                        R.string.livetv_guide_stale
                                    },
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = statusText,
                                        style = LiveTvType.rowDetail(),
                                        color = if (guide.guideError != null) LiveTvColors.StopText else LiveTvColors.SecondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (guide.guideError != null) {
                                        LiveTvHeroActionPill(
                                            label = stringResource(R.string.livetv_guide_retry),
                                            onClick = onRefresh,
                                            variant = LiveTvPillVariant.Hollow,
                                            heightOverride = 30.dp,
                                            horizontalPaddingOverride = 12.dp,
                                            labelStyle = LiveTvType.tabLabel(),
                                            modifier = Modifier
                                                .focusRequester(errorRetryFocus)
                                                .onFocusChanged {
                                                    errorRetryHasFocus = it.hasFocus
                                                    if (it.hasFocus) wasErrorRetryFocused = true
                                                }
                                                .focusProperties { down = guideFocus },
                                        )
                                    }
                                }
                            }
                            GuideHeader(
                                windowStartUtcMs = guide.windowStartUtcMs,
                                windowDurationMs = guide.windowDurationMs,
                                scrollState = lanesScroll,
                                nowUtcMs = nowUtcMs,
                                guideLook = guideLook,
                            )
                            LiveTvGuideGrid(
                                state = guide,
                                nowUtcMs = nowUtcMs,
                                onMoveFocus = { row, column -> viewModel.moveFocus(row, column) },
                                onWindowFollow = { startUtcMs -> viewModel.setWindowStart(startUtcMs) },
                                onFocusAiringProgramme = { row, nowMs -> viewModel.focusAiringProgramme(row, nowMs) },
                                onFirstPaint = { viewModel.onGuideFirstPaint() },
                                onTune = { channel -> viewModel.tuneChannel(channel) },
                                onRequestReminder = { channel, programme -> viewModel.requestReminder(channel, programme) },
                                onLongPress = { channel, programme -> viewModel.onLongPress(channel, programme) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .onFocusChanged { if (it.hasFocus) wasErrorRetryFocused = false }
                                    .focusRequester(guideFocus)
                                    .focusGroup(),
                                focusActive = focusActive,
                                lanesScroll = lanesScroll,
                                railFocusRequester = railFocus,
                                entryFocusRequester = guideEntryFocus,
                                // Only while entering onto the channel cell (not returning to a toolbar/tab button),
                                // when focus is inside the guide and the user has not moved it.
                                entryFocusAllowed = enterOnChannel && guideHasFocus && !userNavigated,
                                reminderKeys = reminderKeys,
                                scheduledRecordingKeys = scheduledRecordingKeys,
                                guideLook = guideLook,
                                followedTeams = followedTeams,
                                focusRequestToken = gridFocusRequestToken,
                                externalFocusActive = toolbarHasFocus || errorRetryHasFocus,
                                expectInitialGridFocus = restoreFocusOnEntry && enterOnChannel && !userNavigated,
                            )
                        }
                    }
                    val previewChannelId = guide.previewChannel?.channelId
                    val previewChannelName = guide.previewChannel?.name
                    val previewProgramme = guide.previewProgramme
                    val previewStartMs = remember(previewProgramme?.start) {
                        previewProgramme?.let { parseGuideInstantMs(it.start) }
                    }
                    val previewEndMs = remember(previewProgramme?.end) {
                        previewProgramme?.let { parseGuideInstantMs(it.end) }
                    }
                    val previewHasReminder = previewChannelId != null && previewProgramme != null &&
                        previewStartMs != null &&
                        reminderKeys.hasReminderFor(previewChannelId, previewProgramme.id, previewStartMs)
                    val previewHasRecording = previewChannelId != null && previewProgramme != null &&
                        previewStartMs != null && previewEndMs != null &&
                        scheduledRecordingKeys.hasScheduledRecordingFor(previewChannelId, previewStartMs, previewEndMs)
                    val previewHighlightRule = remember(previewProgramme, previewChannelName, guideLook, followedTeams) {
                        if (previewProgramme != null && guideLook.hasHighlights) {
                            guideLook.compiled.highlightFor(
                                programme = previewProgramme,
                                channelName = previewChannelName,
                                followedTeams = followedTeams,
                            )
                        } else {
                            null
                        }
                    }
                    GuidePreviewPane(
                        channel = guide.previewChannel,
                        programme = guide.previewProgramme,
                        player = previewPlayer,
                        nowUtcMs = nowUtcMs,
                        onPreviewRequested = { channel, programme ->
                            viewModel.onAction(GuideAction.RequestPreview(channel, programme))
                            channel.channelId.toIntOrNull()?.let { id ->
                                onPreviewTune(LiveChannel(id = id, name = channel.name))
                            }
                        },
                        onPreviewReleased = onPreviewRelease,
                        hasReminder = previewHasReminder,
                        hasRecording = previewHasRecording,
                        guideLook = guideLook,
                        highlightRule = previewHighlightRule,
                        suppressed = overlaysOpen || suppressPreview,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = GUIDE_PREVIEW_RESERVED_HEIGHT),
                    )
                }
            }
        }

        actionsTarget?.let { target ->
            // The optional actions are built by local functions, so their lambdas are not created inside a
            // conditional expression: a lambda built there sits behind that condition in the compiler's
            // memoization slots, and these callbacks turn on and off while the screen stays composed.
            fun multiViewAction(open: (LiveChannelEntity) -> Unit): () -> Unit = {
                actionsTarget = null
                open(target.channel)
            }
            fun recordAction(record: (LiveChannelEntity, GuideProgrammeDto?, RecordingPadding?) -> Unit): () -> Unit = {
                actionsTarget = null
                record(target.channel, target.programme, null)
            }
            // Decided once per opening, like the reminder row; past cells resolve to what is on now.
            val paddingPlan = remember(target, canPadRecordings) {
                val channelId = target.channel.channelId.toIntOrNull()
                if (channelId == null) {
                    null
                } else {
                    recordPaddingPlanFor(
                        channelId = channelId,
                        selected = target.programme,
                        programmesOnChannel = currentGuide.programmesByChannel[channelId].orEmpty(),
                        nowMs = System.currentTimeMillis(),
                        canPad = canPadRecordings,
                    )
                }
            }
            val recordWithPaddingAction: () -> Unit = {
                actionsTarget = null
                paddingPlan?.let { plan ->
                    paddingTarget = RecordPaddingTarget(
                        channel = target.channel,
                        programme = plan.programme,
                        choice = plan.choice,
                    )
                }
            }
            val openProAction: () -> Unit = {
                if (onOpenPro != null) onOpenPro() else showProFallback = true
            }
            ChannelActionsDialog(
                channel = target.channel,
                onDismiss = { actionsTarget = null },
                onMove = {
                    val groupId = guide.orderableGroups
                        .firstOrNull { it.gatewayGroupId == target.channel.groupId }
                        ?.id
                    if (groupId != null) {
                        editingTarget = ChannelOrderTarget(
                            groupId = groupId,
                            channelId = target.channel.channelId,
                        )
                    }
                    actionsTarget = null
                },
                upcomingProgramme = target.programme,
                onSetReminder = { programme ->
                    actionsTarget = null
                    viewModel.requestReminder(target.channel, programme)
                },
                onOpenInMultiView = onOpenMultiView?.let { open -> multiViewAction(open) },
                onAddToList = {
                    actionsTarget = null
                    if (!entitlements.has(ProFeature.MULTIPLE_FAVORITES)) {
                        openProAction()
                    } else {
                        addToListChannel = target.channel
                    }
                },
                onRecord = onRecord?.let { record -> recordAction(record) },
                onRecordWithPadding = recordWithPaddingAction.takeIf {
                    onRecordWithPadding != null && paddingPlan != null
                },
            )
        }

        paddingTarget?.let { target ->
            RecordWithPaddingDialog(
                programmeTitle = target.programme.title.takeIf { it.isNotBlank() } ?: target.channel.name,
                choice = target.choice,
                initial = preferences.current.recordingPadding,
                onRecord = { padding ->
                    paddingTarget = null
                    onRecordWithPadding?.invoke(target.channel, target.programme, padding)
                },
                onDismiss = { paddingTarget = null },
            )
        }

        addToListChannel?.let { channel ->
            AddToListTvDialog(
                channel = channel,
                onOpenPro = {
                    addToListChannel = null
                    if (onOpenPro != null) onOpenPro() else showProFallback = true
                },
                onDismiss = { addToListChannel = null },
            )
        }

        if (showProFallback) {
            ProScreen(onDismiss = { showProFallback = false })
        }

        editing?.let { (group, channelId) ->
            ChannelOrderOverlay(
                viewModel = viewModel,
                group = group,
                initialChannelId = channelId,
                contentTopInset = contentTopInset,
                onClose = {
                    if (currentGuide.focusedChannel?.channelId != channelId) {
                        viewModel.focusChannelById(channelId)
                    }
                    editingTarget = null
                },
            )
        }
    }
}

/**
 * Full-screen channel-order editor for one gateway group, opened from the channel actions menu.
 * Back closes it; a drop saves the whole custom order through [LiveTvTvViewModel.fullCustomOrder].
 */
@Composable
private fun ChannelOrderOverlay(
    viewModel: LiveTvTvViewModel,
    group: ChannelGroupView,
    initialChannelId: String,
    contentTopInset: Dp,
    onClose: () -> Unit,
) {
    val guideChannelSource: GuideChannelSource = koinInject()
    val editor = remember(group.id) {
        ChannelOrderEditorState(committedIds = group.channels.map { it.channelId }) { ids ->
            guideChannelSource.setChannelOrder(viewModel.fullCustomOrder(group.id, ids))
        }
    }

    // Back cancels an active pickup first, otherwise closes the editor; the shell steps aside while it is open.
    LiveTvBackHandler(
        enabled = true,
        reattachKey = group.id,
        onBack = {
            if (editor.model.value.selectedId != null) {
                editor.cancel()
            } else {
                onClose()
            }
        },
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LiveTvColors.Background)
            .padding(
                start = LiveTvDimens.SafeArea,
                top = contentTopInset.coerceAtLeast(LiveTvDimens.SafeAreaVertical),
                end = LiveTvDimens.SafeArea,
                bottom = LiveTvDimens.SafeAreaVertical,
            )
            .focusProperties {
                onExit = { cancelFocusChange() }
            }
            .focusGroup(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(max = LiveTvDimens.RowMaxWidth)
                .fillMaxWidth(),
        ) {
            LiveTvPaneHeader(
                icon = Icons.AutoMirrored.Filled.Sort,
                title = stringResource(R.string.livetv_order_editor_title),
                blurb = stringResource(R.string.livetv_order_editor_hint),
            )
            ChannelOrderEditor(
                channels = group.channels,
                state = editor,
                initialFocusChannelId = initialChannelId,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

/**
 * Requests focus on this requester and reports whether it was granted. A requester that is not
 * attached to a composed node throws [IllegalStateException]; that means "no target yet", so it
 * returns false and the caller's default focus search takes over.
 */
private fun FocusRequester.tryRequestFocus(): Boolean =
    try {
        requestFocus()
    } catch (_: IllegalStateException) {
        false
    }
