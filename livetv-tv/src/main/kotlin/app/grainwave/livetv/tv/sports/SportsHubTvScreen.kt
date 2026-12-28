// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterDetailChannels
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.sports.FollowedTeamTile
import app.grainwave.livetv.sports.SportsHubEvent
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.SportsTuneTarget
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.tv.sports.components.GameDayBoard
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayGameCard
import app.grainwave.livetv.tv.sports.components.GameDayGameStrip
import app.grainwave.livetv.tv.sports.components.GameDayLabel
import app.grainwave.livetv.tv.sports.components.GameDayMessage
import app.grainwave.livetv.tv.sports.components.GameDayPhase
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.gameDayPhase
import app.grainwave.livetv.tv.sports.components.gameDayVerticalEdgeFade
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import app.grainwave.livetv.tv.ui.LiveTvDimens
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

/** The LivePerf marker written when the first games of a visit have been placed. */
internal const val SPORTS_READY_MARK: String = "sports_ready"

internal const val SPORTS_HUB_ROOT_TAG: String = "sports_hub_root"
internal const val SPORTS_HUB_CALENDAR_TAG: String = "sports_hub_calendar"
internal const val SPORTS_HUB_TEAMS_TAG: String = "sports_hub_teams"
internal const val SPORTS_HUB_FOLLOWED_LIVE_MULTI_VIEW_TAG: String = "sports_hub_followed_live_multi_view"
internal const val SPORTS_HUB_FEATURED_TAG: String = "sports_hub_featured"
internal const val SPORTS_HUB_REVEAL_TAG: String = "sports_hub_reveal"
internal const val SPORTS_HUB_REMIND_TAG: String = "sports_hub_remind"
internal const val SPORTS_HUB_FOLLOW_TEAMS_TAG: String = "sports_hub_follow_teams"
internal const val SPORTS_HUB_STATUS_TAG: String = "sports_hub_status"

internal fun sportsHubCardTag(gameId: String): String = "sports_hub_card_$gameId"

internal fun sportsHubSlotTag(index: Int): String = "sports_hub_slot_$index"

internal fun sportsHubTeamTag(tileKey: String): String = "sports_hub_$tileKey"

internal fun sportsHubLeagueTag(leagueId: String?): String = "sports_hub_league_${leagueId ?: "all"}"

private val RAIL_WIDTH = 204.dp
private const val TODAY_COLUMNS = 4

private const val NOTICE_TIMEOUT_MS: Long = 4_000L

/** How long to wait before asking again for the channels of a featured game that should have some. */
private const val CHANNEL_RETRY_MS: Long = 60_000L

/** What the hub's elements do. */
internal data class SportsHubActions(
    /** Tunes the game's first channel, with the next one as fallback. */
    val onTuneGame: (ScheduleGameDto) -> Unit = {},
    val onTuneChannel: (ScheduleGameDto, SportsTuneTarget) -> Unit = { _, _ -> },
    val onOpenPicker: (ScheduleGameDto) -> Unit = {},
    val onOpenGame: (ScheduleGameDto) -> Unit = {},
    val onOpenTeam: (SportsTeamDto) -> Unit = {},
    /** OK on a followed team that has neither a page nor a game. */
    val onTeamWithoutGame: () -> Unit = {},
    val onOpenTeams: () -> Unit = {},
    val onOpenCalendar: () -> Unit = {},
    val onSelectLeague: (leagueId: String?) -> Unit = {},
    val onToggleReminder: (ScheduleGameDto) -> Unit = {},
    val onReveal: (ScheduleGameDto) -> Unit = {},
    val onRetry: () -> Unit = {},
    /** Null while no followed team is live. */
    val onOpenMultiView: (() -> Unit)? = null,
    val onGamesPlaced: () -> Unit = {},
)

/**
 * The sports hub, bound to [viewModel].
 *
 * OK on a live game tunes its first channel ([SportsHubViewModel.tuneGame]); the tune arrives as
 * [SportsHubEvent.Tune] and goes to [onTune]. A long press opens the channel picker, which lists
 * every channel of the game and offers the game details, Follow team and Set reminder.
 * [onOpenGame], [onOpenTeam], [onOpenTeams] and [onOpenCalendar] open the other sports screens.
 * [loadChannels] reads a game's channels for the featured game and the picker.
 *
 * [memory] outlives the screen, so coming back lands on the element the viewer left. The screen is
 * visible while composed: its live-score poll starts on entry and stops on exit. [LivePerf]
 * `sports_ready` is written once per visit, when the first games are placed. [topMargin] is the space
 * above the header, which a host with its own bar above the hub makes smaller.
 */
@Composable
internal fun SportsHubTvScreen(
    viewModel: SportsHubViewModel,
    memory: SportsHubMemory,
    onTune: (SportsHubEvent.Tune) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onOpenTeam: (league: String, teamId: String) -> Unit,
    onOpenTeams: () -> Unit,
    onOpenCalendar: () -> Unit,
    onSetReminder: (game: ScheduleGameDto, channelId: String) -> Unit,
    onRemoveReminder: (gameId: String) -> Unit,
    loadChannels: suspend (gameId: String) -> List<DetailChannelDto>,
    modifier: Modifier = Modifier,
    hidden: HiddenSet = HiddenSet.EMPTY,
    remindedGameIds: Set<String> = emptySet(),
    onWatchFollowedLiveMultiView: (() -> Unit)? = null,
    followedLiveMultiViewLoading: Boolean = false,
    externalNotice: String? = null,
    topMargin: Dp = LiveTvDimens.SafeAreaVertical,
) {
    val state by viewModel.state.collectAsState()
    var notice by remember { mutableStateOf<Int?>(null) }
    var picker by remember { mutableStateOf<SportsHubPicker?>(null) }
    var pickerDismissals by remember { mutableIntStateOf(0) }
    val readyMarked = remember { AtomicBoolean(false) }
    val currentOnTune by rememberUpdatedState(onTune)
    val currentLoadChannels by rememberUpdatedState(loadChannels)
    val playback: SportsPlaybackHelper = koinInject()
    val teamChannels = GatewayFeatureNames.SPORTS_TEAM_CHANNELS in rememberLiveTvGatewayFeatures()

    DisposableEffect(viewModel) {
        LivePerf.mark("sports_open")
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SportsHubEvent.Tune -> currentOnTune(event)
                is SportsHubEvent.OfferNextChannel ->
                    currentOnTune(
                        SportsHubEvent.Tune(
                            gameId = event.gameId,
                            channelId = event.channelId,
                            channelName = event.channelName,
                            streamId = event.streamId,
                        ),
                    )
                is SportsHubEvent.ChannelsExhausted -> notice = R.string.livetv_sports_channels_exhausted
                is SportsHubEvent.NoChannelsAvailable -> notice = R.string.livetv_sports_no_channels
                is SportsHubEvent.RefreshFailed -> notice = R.string.livetv_sports_refresh_failed
                is SportsHubEvent.FollowUpdated ->
                    notice = if (event.following) R.string.livetv_sports_followed else R.string.livetv_sports_unfollowed
                SportsHubEvent.FollowFailed -> notice = R.string.livetv_sports_follow_failed
            }
        }
    }

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(NOTICE_TIMEOUT_MS)
            notice = null
        }
    }

    val pickerGameId = picker?.game?.id
    LaunchedEffect(pickerGameId) {
        val gameId = pickerGameId ?: return@LaunchedEffect
        val loaded = currentLoadChannels(gameId)
        picker = picker?.takeIf { it.game.id == gameId }?.copy(channels = loaded)
    }

    val featuredGame = state.sections.featured?.game
    LaunchedEffect(featuredGame?.id, featuredGame?.channelCount) {
        val game = featuredGame ?: return@LaunchedEffect
        while (true) {
            val loaded = currentLoadChannels(game.id)
            // An empty answer can be a failed read, so it never replaces channels already shown.
            if (loaded.isNotEmpty() || memory.featured?.gameId != game.id) {
                memory.featured = FeaturedChannels(game.id, loaded)
            }
            if (loaded.isNotEmpty() || game.channelCount == 0) break
            delay(CHANNEL_RETRY_MS)
        }
    }
    val featuredChannels = memory.featured?.takeIf { it.gameId == featuredGame?.id }?.channels
    val tuneOrder =
        remember(featuredChannels, hidden, teamChannels) {
            playback.tuneOrder(filterDetailChannels(featuredChannels.orEmpty(), hidden))
        }
    val slots =
        remember(featuredGame == null, featuredChannels, tuneOrder) {
            if (featuredGame == null) emptyList() else featuredSlots(featuredChannels, tuneOrder)
        }

    SportsHubTvContent(
        state = state,
        slots = slots,
        today = remember(state) { LocalDate.now() },
        actions =
            SportsHubActions(
                onTuneGame = { game -> viewModel.tuneGame(game.id) },
                onTuneChannel = { game, target -> currentOnTune(tuneEvent(game, target)) },
                onOpenPicker = { game -> picker = SportsHubPicker(game) },
                onOpenGame = { game -> onOpenGame(game.id) },
                onOpenTeam = { team -> onOpenTeam(team.league, team.id) },
                onTeamWithoutGame = { notice = R.string.livetv_sports_no_game_today },
                onOpenTeams = onOpenTeams,
                onOpenCalendar = onOpenCalendar,
                onSelectLeague = viewModel::selectLeague,
                onToggleReminder = { game ->
                    val channel = tuneOrder.firstOrNull()
                    when {
                        game.id in remindedGameIds -> onRemoveReminder(game.id)
                        channel != null -> onSetReminder(game, channel.streamId.toString())
                        featuredChannels == null -> notice = R.string.livetv_sports_channels_loading
                        else -> notice = R.string.livetv_sports_no_channels
                    }
                },
                onReveal = { game -> memory.revealedGames += game.id },
                onRetry = viewModel::refreshNow,
                onOpenMultiView = onWatchFollowedLiveMultiView,
                onGamesPlaced = {
                    if (readyMarked.compareAndSet(false, true)) LivePerf.mark(SPORTS_READY_MARK)
                },
            ),
        modifier = modifier,
        memory = memory,
        notice = notice?.let { stringResource(it) } ?: externalNotice,
        teamChannels = teamChannels,
        remindedGameIds = remindedGameIds,
        multiViewLoading = followedLiveMultiViewLoading,
        topMargin = topMargin,
        pickerOpen = picker != null,
        restoreFocusCount = pickerDismissals,
    )

    fun dismissPicker() {
        if (picker == null) return
        picker = null
        pickerDismissals++
    }

    picker?.let { current ->
        SportsChannelPickerDialog(
            game = current.game,
            channels = current.channels,
            playback = playback,
            teamChannels = teamChannels,
            isFollowed = { team ->
                val key = followKeyFor(team)
                key != null && state.followedTeams.any { it.league == current.game.league && it.teamKey == key }
            },
            onTune = { target ->
                picker = null
                currentOnTune(tuneEvent(current.game, target))
            },
            onFollowTeam = { team ->
                followKeyFor(team)?.let { key -> viewModel.toggleFollow(league = current.game.league, teamKey = key) }
            },
            onOpenDetails = {
                picker = null
                onOpenGame(current.game.id)
            },
            onSetReminder = { channelId ->
                dismissPicker()
                onSetReminder(current.game, channelId)
            },
            onDismiss = ::dismissPicker,
            hidden = hidden,
        )
    }
}

/** The channel picker a long press opens: the game and its channels (null while they load). */
private data class SportsHubPicker(
    val game: ScheduleGameDto,
    val channels: List<DetailChannelDto>? = null,
)

private fun tuneEvent(
    game: ScheduleGameDto,
    target: SportsTuneTarget,
): SportsHubEvent.Tune =
    SportsHubEvent.Tune(
        gameId = game.id,
        channelId = target.channelId,
        channelName = target.name,
        streamId = target.streamId,
    )

/**
 * The stateless body of [SportsHubTvScreen]: draws [state] and reports presses to [actions].
 * [slots] are the featured game's watch buttons, and [today] decides which start times need a day.
 */
@Composable
internal fun SportsHubTvContent(
    state: SportsHubUiState,
    slots: List<FeaturedSlot>,
    today: LocalDate,
    actions: SportsHubActions,
    modifier: Modifier = Modifier,
    memory: SportsHubMemory = remember { SportsHubMemory() },
    notice: String? = null,
    teamChannels: Boolean = false,
    remindedGameIds: Set<String> = emptySet(),
    multiViewLoading: Boolean = false,
    topMargin: Dp = LiveTvDimens.SafeAreaVertical,
    pickerOpen: Boolean = false,
    restoreFocusCount: Int = 0,
) {
    val sections = state.sections
    val revealed = memory.revealedGames
    val featured = sections.featured?.game
    val layout =
        sportsHubLayout(
            state = state,
            slots = slots,
            canRemind = featured != null && gameDayPhase(featured) == GameDayPhase.UPCOMING,
            canReveal =
                featured != null &&
                    SportsSpoiler.isScoreHidden(featured.state, state.hideScores && featured.id !in revealed),
            hasMultiView = actions.onOpenMultiView != null,
        )
    val focus = remember { SportsHubFocus() }
    val place = remember { memory.place }
    val mainState = rememberLazyGridState(place?.mainIndex ?: 0, place?.mainOffset ?: 0)
    val railState = rememberLazyListState(place?.railIndex ?: 0, place?.railOffset ?: 0)
    SportsHubFocusEffect(layout, focus, memory, mainState, railState, pickerOpen, restoreFocusCount)

    GameDayBoard(
        live = sections.alsoLive.isNotEmpty() || (featured != null && gameDayPhase(featured) == GameDayPhase.LIVE),
        modifier =
            modifier
                .testTag(SPORTS_HUB_ROOT_TAG)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) focus.onKeyPress()
                    false
                },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(start = LiveTvDimens.SafeArea, top = topMargin, end = LiveTvDimens.SafeArea),
        ) {
            SportsHubHeader(state, layout, actions, focus, multiViewLoading)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.weight(1f)) {
                if (layout.rail.isNotEmpty()) {
                    HubRail(state, layout, revealed, today, actions, focus, railState)
                }
                if (layout.status != null) {
                    HubStatus(layout.status, actions.onRetry, focus, Modifier.weight(1f).fillMaxHeight())
                } else {
                    HubMain(
                        state = state,
                        slots = slots,
                        layout = layout,
                        revealed = revealed,
                        reminded = featured?.id in remindedGameIds,
                        teamChannels = teamChannels,
                        today = today,
                        actions = actions,
                        focus = focus,
                        gridState = mainState,
                        modifier = Modifier.weight(1f).fillMaxHeight().onPlaced { actions.onGamesPlaced() },
                    )
                }
            }
        }
        if (notice != null) {
            Text(
                text = notice,
                style = GameDayType.BodySmall,
                color = GameDayColors.Text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = LiveTvDimens.SafeAreaVertical)
                        .background(GameDayColors.LeagueSlab)
                        .padding(horizontal = 18.dp, vertical = 9.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/**
 * Puts focus where the viewer expects it whenever the hub's elements change.
 *
 * Until the viewer presses a key or moves focus, it follows the initial element, which moves as data arrives.
 * After that it only moves when the focused element is gone. It never comes back from outside the
 * hub, such as from the section tabs.
 */
@Composable
private fun SportsHubFocusEffect(
    layout: SportsHubLayout,
    focus: SportsHubFocus,
    memory: SportsHubMemory,
    mainState: LazyGridState,
    railState: LazyListState,
    pickerOpen: Boolean = false,
    restoreFocusCount: Int = 0,
) {
    // Read while composing: once the new layout is applied, a removed element has lost its focus.
    val held = remember(layout, pickerOpen, restoreFocusCount) { focus.focusedKey ?: focus.pendingKey }
    var handledRestore by remember { mutableIntStateOf(restoreFocusCount) }
    LaunchedEffect(layout, pickerOpen, restoreFocusCount) {
        val restoring = restoreFocusCount != handledRestore
        handledRestore = restoreFocusCount
        val before = focus.layout
        val beforeLast = focus.lastKeyLayout ?: before
        focus.layout = layout
        if (pickerOpen) {
            if (focus.pickerKey == null) {
                focus.pickerKey = focus.lastKey
                focus.pickerLayout = beforeLast
            }
            val key = focus.pickerKey
            if (key != null && key in layout.focusable) {
                focus.pickerLayout = layout
            }
            return@LaunchedEffect
        }
        val pickerKey = focus.pickerKey
        val pickerLayout = focus.pickerLayout
        focus.pickerKey = null
        focus.pickerLayout = null
        val lastKey = focus.lastKey
        if (lastKey != null && lastKey in layout.focusable) {
            focus.lastKeyLayout = layout
        }
        if (pickerKey != null && !restoring) return@LaunchedEffect
        if (focus.entered && held == null && !restoring) return@LaunchedEffect
        // TalkBack moves focus without a key press, and that is the viewer's choice too.
        if (held != null && focus.placedKey != null && held != focus.placedKey) focus.settled = true
        val place = memory.place
        val target =
            when {
                restoring -> {
                    val wanted = pickerKey ?: lastKey
                    if (wanted != null) {
                        sportsHubFocusTarget(wanted, pickerLayout ?: beforeLast, layout)
                    } else {
                        layout.initial
                    }
                }
                focus.settled && held != null -> sportsHubFocusTarget(held, before, layout)
                place != null -> sportsHubFocusTarget(place.key, null, layout)
                else -> layout.initial
            }
        if (place != null && shouldSettleSportsHubPlace(place.key, layout)) focus.settled = true
        if (restoring) focus.settled = true

        focus.pendingKey = target
        focus.placedKey = target
        mainState.showItem(layout.main.indexOf(SportsHubItems.of(target)))
        railState.showItem(layout.rail.indexOf(target))
        val presses = focus.keyPresses
        requestFocusWhenAttached(stopWhen = { focus.keyPresses != presses && focus.focusedKey != null }) {
            focus.requester(target)
        }
        focus.pendingKey = null
    }
    DisposableEffect(focus, memory) {
        onDispose {
            focus.lastKey?.let { key ->
                memory.place =
                    SportsHubPlace(
                        key = key,
                        mainIndex = mainState.firstVisibleItemIndex,
                        mainOffset = mainState.firstVisibleItemScrollOffset,
                        railIndex = railState.firstVisibleItemIndex,
                        railOffset = railState.firstVisibleItemScrollOffset,
                    )
            }
        }
    }
}

/** Scrolls to item [index] unless it is on screen, since only a composed item can take focus. */
private suspend fun LazyGridState.showItem(index: Int) {
    if (index < 0) return
    if (layoutInfo.visibleItemsInfo.isEmpty()) withFrameNanos { }
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
}

private suspend fun LazyListState.showItem(index: Int) {
    if (index < 0) return
    if (layoutInfo.visibleItemsInfo.isEmpty()) withFrameNanos { }
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
}

private val LIST_PADDING = PaddingValues(top = GameDayDimens.Gap, bottom = GameDayDimens.BottomClearance)

/** The left column: a tile per followed team, then their next games. */
@Composable
private fun HubRail(
    state: SportsHubUiState,
    layout: SportsHubLayout,
    revealed: Set<String>,
    today: LocalDate,
    actions: SportsHubActions,
    focus: SportsHubFocus,
    listState: LazyListState,
) {
    val sections = state.sections
    val scrollSpec = rememberGameDayScrollSpec(lead = 48.dp, trail = GameDayDimens.BottomClearance)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyColumn(
            state = listState,
            contentPadding = LIST_PADDING,
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = Modifier.width(RAIL_WIDTH).fillMaxHeight().gameDayVerticalEdgeFade(listState),
        ) {
            if (SportsHubItems.LABEL_TEAMS in layout.rail) {
                item(key = SportsHubItems.LABEL_TEAMS) { GameDayLabel(stringResource(R.string.livetv_sports_your_teams)) }
            }
            items(sections.yourTeams, key = { SportsHubKeys.team(it.key) }, contentType = { "team" }) { tile ->
                val game = tile.game
                SportsHubTeamTile(
                    tile = tile,
                    hideScores = state.hideScores && game?.id !in revealed,
                    today = today,
                    onClick = { openTile(tile, state.teamsSupported, actions) },
                    onLongClick = if (game == null) null else ({ actions.onOpenPicker(game) }),
                    modifier =
                        Modifier
                            .hubFocus(focus, SportsHubKeys.team(tile.key))
                            .testTag(sportsHubTeamTag(tile.key)),
                )
            }
            if (SportsHubKeys.FOLLOW_TEAMS in layout.rail) {
                item(key = SportsHubKeys.FOLLOW_TEAMS) {
                    SportsHubFollowTile(
                        onClick = actions.onOpenTeams,
                        modifier =
                            Modifier
                                .hubFocus(focus, SportsHubKeys.FOLLOW_TEAMS)
                                .testTag(SPORTS_HUB_FOLLOW_TEAMS_TAG),
                    )
                }
            }
            if (SportsHubItems.LABEL_NEXT in layout.rail) {
                item(key = SportsHubItems.LABEL_NEXT) {
                    GameDayLabel(stringResource(R.string.livetv_sports_up_next), Modifier.padding(top = 5.dp))
                }
            }
            items(sections.upNext, key = { SportsHubKeys.next(it.id) }, contentType = { "next" }) { game ->
                SportsHubNextRow(
                    game = game,
                    hideScores = state.hideScores,
                    today = today,
                    onClick = { actions.onOpenGame(game) },
                    onLongClick = { actions.onOpenPicker(game) },
                    modifier =
                        Modifier
                            .hubFocus(focus, SportsHubKeys.next(game.id))
                            .testTag(sportsHubCardTag(game.id)),
                )
            }
        }
    }
}

/** Opens the team's page when the catalogue has the team, else its live or next game. */
private fun openTile(
    tile: FollowedTeamTile,
    teamsSupported: Boolean,
    actions: SportsHubActions,
) {
    val team = tile.team
    val game = tile.game
    when {
        teamsSupported && team != null && isCatalogueTeamId(team.id) ->
            actions.onOpenTeam(team.copy(league = tile.follow.league))
        game != null -> actions.onOpenGame(game)
        else -> actions.onTeamWithoutGame()
    }
}

/** False for a team followed by name, whose stand-in id is the follow key instead of an ESPN id. */
internal fun isCatalogueTeamId(id: String): Boolean = id.isNotEmpty() && id.all { it.isDigit() }

/** The scrolling column: the featured game, the other live games and the rest of today. */
@Composable
private fun HubMain(
    state: SportsHubUiState,
    slots: List<FeaturedSlot>,
    layout: SportsHubLayout,
    revealed: Set<String>,
    reminded: Boolean,
    teamChannels: Boolean,
    today: LocalDate,
    actions: SportsHubActions,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
) {
    val sections = state.sections
    val scrollSpec =
        rememberGameDayScrollSpec(
            // Keeps the whole scoreboard in view while a watch button has focus.
            lead = GameDayDimens.FeaturedHeight + GameDayDimens.Gap * 2,
            trail = GameDayDimens.BottomClearance,
        )
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(TODAY_COLUMNS),
            state = gridState,
            contentPadding = LIST_PADDING,
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = modifier.gameDayVerticalEdgeFade(gridState),
        ) {
            sections.featured?.game?.let { game ->
                item(key = SportsHubItems.FEATURED, span = { GridItemSpan(maxLineSpan) }) {
                    SportsHubFeatured(
                        game = game,
                        slots = slots,
                        followedTeams = sections.yourTeams,
                        layout = layout,
                        hideScores = state.hideScores && game.id !in revealed,
                        reminded = reminded,
                        teamChannels = teamChannels,
                        today = today,
                        actions = actions,
                        focus = focus,
                    )
                }
            }
            if (sections.alsoLive.isNotEmpty()) {
                item(key = SportsHubItems.LABEL_LIVE, span = { GridItemSpan(maxLineSpan) }) {
                    GameDayLabel(
                        text = stringResource(R.string.livetv_sports_also_live),
                        live = true,
                        modifier = Modifier.padding(top = 5.dp),
                    )
                }
                items(
                    sections.alsoLive,
                    key = { SportsHubKeys.live(it.id) },
                    span = { GridItemSpan(maxLineSpan) },
                    contentType = { "live" },
                ) { game ->
                    GameDayGameStrip(
                        game = game,
                        hideScores = state.hideScores && game.id !in revealed,
                        today = today,
                        onClick = { actions.onTuneGame(game) },
                        onLongClick = { actions.onOpenPicker(game) },
                        modifier =
                            Modifier
                                .hubFocus(focus, SportsHubKeys.live(game.id))
                                .testTag(sportsHubCardTag(game.id)),
                    )
                }
            }
            if (sections.today.isNotEmpty()) {
                item(key = SportsHubItems.LABEL_TODAY, span = { GridItemSpan(maxLineSpan) }) {
                    GameDayLabel(stringResource(R.string.livetv_sports_today), Modifier.padding(top = 5.dp))
                }
                items(
                    sections.today,
                    key = { SportsHubKeys.today(it.id) },
                    contentType = { "today" },
                ) { game ->
                    GameDayGameCard(
                        game = game,
                        hideScores = state.hideScores && game.id !in revealed,
                        today = today,
                        onClick = { actions.onOpenGame(game) },
                        onLongClick = { actions.onOpenPicker(game) },
                        modifier =
                            Modifier
                                .hubFocus(focus, SportsHubKeys.today(game.id))
                                .testTag(sportsHubCardTag(game.id)),
                    )
                }
            }
        }
    }
}

@Composable
private fun HubStatus(
    status: SportsHubStatus,
    onRetry: () -> Unit,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    val loading = status == SportsHubStatus.LOADING
    GameDayMessage(
        text =
            stringResource(
                when (status) {
                    SportsHubStatus.LOADING -> R.string.livetv_sports_loading
                    SportsHubStatus.ERROR -> R.string.livetv_sports_load_error
                    SportsHubStatus.EMPTY -> R.string.livetv_sports_empty
                },
            ),
        loading = loading,
        actionLabel = if (loading) null else stringResource(R.string.livetv_sports_retry),
        onAction = if (loading) null else onRetry,
        focusModifier = Modifier.hubFocus(focus, SportsHubKeys.STATUS),
        modifier = modifier.testTag(SPORTS_HUB_STATUS_TAG),
    )
}
