// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.sports.SportsHubEvent
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsLeagueOption
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.sportsLeagueCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Test tags of the entries in the hub's header. */
internal const val SPORTS_PHONE_CALENDAR_TAG: String = "sports_phone_calendar"
internal const val SPORTS_PHONE_TEAMS_TAG: String = "sports_phone_teams"

/** Test tag of the tile a viewer without followed teams gets. */
internal const val SPORTS_PHONE_FOLLOW_TEAMS_TAG: String = "sports_phone_follow_teams"

/** Test tags of the featured game's actions. */
internal const val SPORTS_PHONE_HUB_REMIND_TAG: String = "sports_phone_hub_remind"
internal const val SPORTS_PHONE_HUB_REVEAL_TAG: String = "sports_phone_hub_reveal"
internal const val SPORTS_PHONE_ALL_CHANNELS_TAG: String = "sports_phone_all_channels"

/** Test tag of the rail a wide window shows beside the games. */
internal const val SPORTS_PHONE_RAIL_TAG: String = "sports_phone_rail"

internal const val SPORTS_PHONE_LIST_TAG: String = "sports_phone_list"

/** Test tag of the block or tile that shows [gameId]. */
internal fun sportsPhoneCardTag(gameId: String): String = "sports_phone_card_$gameId"

/** Test tag of the button that leads to the channels of the live game [gameId]. */
internal fun sportsPhoneChannelsTag(gameId: String): String = "sports_phone_channels_$gameId"

internal fun sportsPhoneWatchTag(index: Int): String = "sports_phone_watch_$index"

internal fun sportsPhoneTeamTag(tileKey: String): String = "sports_phone_$tileKey"

internal fun sportsPhoneLeagueTag(leagueId: String?): String = "sports_phone_league_${leagueId ?: "all"}"

private const val NOTICE_MS = 6_000L

/** A line the hub shows for a while. Compared by identity, so that the same words can show twice. */
private class HubNotice(
    val textRes: Int,
)

/** What the hub's blocks do when they are touched. */
internal data class SportsHubActions(
    val onTuneGame: (ScheduleGameDto) -> Unit = {},
    val onTuneChannel: (DetailChannelDto) -> Unit = {},
    val onOpenGame: (gameId: String) -> Unit = {},
    val onOpenTeam: (league: String, teamId: String) -> Unit = { _, _ -> },
    val onOpenTeams: () -> Unit = {},
    val onOpenCalendar: () -> Unit = {},
    val onSelectLeague: (leagueId: String?) -> Unit = {},
    val onToggleReminder: (ScheduleGameDto) -> Unit = {},
    val onReveal: (gameId: String) -> Unit = {},
)

/** What the hub shows besides its [SportsHubUiState]. */
internal data class SportsHubExtras(
    val featuredChannels: SportsChannelLoad = SportsChannelLoad.Loading,
    /** True when the gateway says whether a channel is confirmed; see [isExpectedSportsChannel]. */
    val teamChannels: Boolean = false,
    val remindedGameIds: Set<String> = emptySet(),
    /** The game whose scores the viewer asked for on this visit. */
    val revealedGameId: String? = null,
    /** The teams that have a page, as [sportsCatalogueKey]s. */
    val catalogue: Set<String> = emptySet(),
    val followsKnown: Boolean = true,
)

@Composable
internal fun SportsHubPhoneScreen(
    viewModel: SportsHubViewModel,
    source: SportsSource,
    playback: SportsPlaybackHelper,
    channels: SportsGameChannels,
    remindedGameIds: Set<String>,
    onTune: (streamId: Int, channelName: String) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onOpenTeam: (league: String, teamId: String) -> Unit,
    onOpenTeams: () -> Unit,
    onOpenCalendar: () -> Unit,
    onSetReminder: (ScheduleGameDto, String) -> Unit,
    onRemoveReminder: (gameId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val teams by source.teamsState.collectAsState()
    val followsKnown by source.followsLoaded.collectAsState()
    val teamChannels = GatewayFeatureNames.SPORTS_TEAM_CHANNELS in rememberLiveTvGatewayFeatures()
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf<HubNotice?>(null) }
    var revealedGameId by rememberSaveable { mutableStateOf<String?>(null) }
    // The view model is rebuilt with the activity, so the filter is kept here and handed back to it.
    var league by rememberSaveable { mutableStateOf<String?>(null) }
    val currentOnTune by rememberUpdatedState(onTune)
    val readyMarked = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    DisposableEffect(viewModel) {
        LivePerf.mark("sports_open")
        viewModel.selectLeague(league)
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SportsHubEvent.Tune -> currentOnTune(event.streamId, event.channelName)
                is SportsHubEvent.OfferNextChannel -> currentOnTune(event.streamId, event.channelName)
                is SportsHubEvent.ChannelsExhausted ->
                    notice = HubNotice(R.string.livetv_phone_sports_channels_exhausted)
                is SportsHubEvent.NoChannelsAvailable -> notice = HubNotice(R.string.livetv_phone_sports_no_channels)
                is SportsHubEvent.RefreshFailed -> notice = HubNotice(R.string.livetv_phone_sports_refresh_failed)
                is SportsHubEvent.FollowUpdated ->
                    notice =
                        HubNotice(
                            if (event.following) {
                                R.string.livetv_phone_sports_followed
                            } else {
                                R.string.livetv_phone_sports_unfollowed
                            },
                        )
                SportsHubEvent.FollowFailed -> notice = HubNotice(R.string.livetv_phone_sports_follow_failed)
            }
        }
    }

    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        delay(accessibility?.calculateRecommendedTimeoutMillis(NOTICE_MS, containsText = true) ?: NOTICE_MS)
        notice = null
    }

    val featured = state.sections.featured?.game
    LaunchedEffect(channels, featured?.id, featured?.channelCount, featured?.state) {
        if (featured != null) channels.load(featured.id)
    }

    val catalogue =
        remember(teams) {
            teams.leaguesOrEmpty.flatMapTo(HashSet()) { group -> group.teams.map { sportsCatalogueKey(it.league, it.id) } }
        }
    val toggleReminder: (ScheduleGameDto) -> Unit = { game ->
        if (game.id in remindedGameIds) {
            onRemoveReminder(game.id)
        } else {
            scope.launch {
                // A reminder belongs to a channel, so it needs the list even when that is still loading.
                val load = channels.of(game.id).takeIf { it is SportsChannelLoad.Ready } ?: channels.load(game.id)
                val target = (load as? SportsChannelLoad.Ready)?.channels?.firstNotNullOfOrNull(playback::target)
                when {
                    target != null -> onSetReminder(game, target.streamId.toString())
                    load is SportsChannelLoad.Ready -> notice = HubNotice(R.string.livetv_phone_sports_no_channels)
                    else -> notice = HubNotice(R.string.livetv_phone_game_detail_load_error)
                }
            }
        }
    }

    SportsHubPhoneContent(
        state = state,
        extras =
            SportsHubExtras(
                featuredChannels = channels.of(featured?.id),
                teamChannels = teamChannels,
                remindedGameIds = remindedGameIds,
                revealedGameId = revealedGameId,
                catalogue = catalogue,
                followsKnown = followsKnown,
            ),
        actions =
            SportsHubActions(
                onTuneGame = { game -> viewModel.tuneGame(game.id) },
                onTuneChannel = { channel ->
                    val target = playback.target(channel)
                    if (target == null) {
                        notice = HubNotice(R.string.livetv_phone_sports_no_channels)
                    } else {
                        onTune(target.streamId, target.name)
                    }
                },
                onOpenGame = onOpenGame,
                onOpenTeam = onOpenTeam,
                onOpenTeams = onOpenTeams,
                onOpenCalendar = onOpenCalendar,
                onSelectLeague = { id ->
                    league = id
                    viewModel.selectLeague(id)
                },
                onToggleReminder = toggleReminder,
                onReveal = { id -> revealedGameId = id },
            ),
        notice = notice?.let { stringResource(it.textRes) },
        onGamesPlaced = {
            if (readyMarked.compareAndSet(false, true)) LivePerf.mark("sports_ready")
        },
        modifier = modifier,
    )
}

/**
 * The stateless hub. One column on a phone and an upright tablet; with enough width, a rail with
 * "Your teams" and "Up next" beside the games. See [sportsHubLayout].
 */
@Composable
internal fun SportsHubPhoneContent(
    state: SportsHubUiState,
    extras: SportsHubExtras,
    actions: SportsHubActions,
    modifier: Modifier = Modifier,
    notice: String? = null,
    onGamesPlaced: () -> Unit = {},
) {
    val labels = rememberSportsLabels()
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)
    val fontScale = LocalDensity.current.fontScale
    // Both layouts share the main list's state: its keys keep the place when a rotation swaps them.
    val mainList = rememberLazyListState()
    val railList = rememberLazyListState()
    var upNextUnfolded by rememberSaveable { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize().sportsBoardBackdrop()) {
        val width = maxWidth.value
        val layout =
            remember(state, width, fontScale, extras.followsKnown, upNextUnfolded) {
                sportsHubLayout(state, width, fontScale, extras.followsKnown, upNextUnfolded)
            }
        val scope =
            HubScope(
                state = state,
                extras = extras,
                actions = actions,
                labels = labels,
                layout = layout,
                onUnfoldUpNext = { upNextUnfolded = true },
                onGamesPlaced = onGamesPlaced,
            )
        Row(modifier = Modifier.fillMaxSize()) {
            if (layout.rail.isNotEmpty()) {
                HubList(
                    items = layout.rail,
                    scope = scope,
                    listState = railList,
                    bottomPadding = bottomPadding,
                    // The main column's own gutter is the space between the two.
                    endPadding = 0.dp,
                    modifier = Modifier
                        .width(SPORTS_HUB_RAIL_DP.dp + SportsBoardDimens.Gutter)
                        .testTag(SPORTS_PHONE_RAIL_TAG),
                )
            }
            HubList(
                items = layout.main,
                scope = scope,
                listState = mainList,
                bottomPadding = bottomPadding,
                modifier = Modifier.weight(1f).testTag(SPORTS_PHONE_LIST_TAG),
            )
        }
        if (notice != null) {
            Text(
                text = notice,
                style = SportsBoardType.Body,
                color = SportsBoardColors.Ink,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = SportsBoardDimens.Gutter, end = SportsBoardDimens.Gutter, bottom = bottomPadding)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .background(SportsBoardColors.Text)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** What every block of the hub draws from. */
internal class HubScope(
    val state: SportsHubUiState,
    val extras: SportsHubExtras,
    val actions: SportsHubActions,
    val labels: SportsLabels,
    val layout: SportsHubLayout,
    val onUnfoldUpNext: () -> Unit,
    val onGamesPlaced: () -> Unit,
) {
    fun hidesScores(game: ScheduleGameDto): Boolean = state.hideScores && game.id != extras.revealedGameId
}

@Composable
private fun HubList(
    items: List<SportsHubItem>,
    scope: HubScope,
    listState: LazyListState,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    endPadding: Dp = SportsBoardDimens.Gutter,
) {
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
        modifier = modifier.fillMaxHeight(),
    ) {
        items(items = items, key = { it.key }, contentType = { it::class }) { item ->
            // The team row scrolls sideways to the edge of the screen; everything else keeps the gutter.
            val itemModifier =
                if (item is SportsHubItem.TeamRow || item == SportsHubItem.Header) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier.fillMaxWidth().padding(start = SportsBoardDimens.Gutter, end = endPadding)
                }
            HubItem(item = item, scope = scope, modifier = itemModifier)
        }
    }
}

@Composable
private fun HubItem(
    item: SportsHubItem,
    scope: HubScope,
    modifier: Modifier,
) {
    val actions = scope.actions
    when (item) {
        SportsHubItem.Header -> HubHeader(scope = scope, modifier = modifier)

        SportsHubItem.Loading -> HubLoading(modifier = modifier)

        SportsHubItem.LoadError ->
            SportsBoardMessage(
                text = stringResource(R.string.livetv_phone_sports_load_error),
                icon = Icons.Outlined.ErrorOutline,
                modifier = modifier,
            )

        SportsHubItem.Empty ->
            SportsBoardMessage(
                text = stringResource(R.string.livetv_phone_sports_empty),
                icon = Icons.Outlined.LiveTv,
                modifier = modifier,
            )

        is SportsHubItem.Featured ->
            FeaturedGameBlock(
                featured = item.featured,
                scope = scope,
                modifier = modifier.onGloballyPositioned { scope.onGamesPlaced() },
            )

        is SportsHubItem.Title ->
            SportsSectionLabel(
                text = stringResource(item.section.titleRes),
                live = item.section == SportsHubSection.ALSO_LIVE,
                modifier = modifier.padding(top = 12.dp),
            )

        is SportsHubItem.TeamRow -> {
            // Tiles grow with the font, but never so far that the next one is out of sight.
            val tileWidth = 232.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
            LazyRow(
                contentPadding = PaddingValues(horizontal = SportsBoardDimens.Gutter),
                horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
                modifier = modifier,
            ) {
                items(items = item.tiles, key = { it.key }) { tile ->
                    FollowedTeamBlock(tile = tile, scope = scope, modifier = Modifier.width(tileWidth))
                }
            }
        }

        is SportsHubItem.Team -> FollowedTeamBlock(tile = item.tile, scope = scope, modifier = modifier)

        SportsHubItem.FollowTeams -> FollowTeamsBlock(onClick = actions.onOpenTeams, modifier = modifier)

        is SportsHubItem.UpNext ->
            UpNextBlock(
                game = item.game,
                scope = scope,
                modifier = modifier.onGloballyPositioned { scope.onGamesPlaced() },
            )

        is SportsHubItem.MoreUpNext ->
            SportsBoardButton(
                label = stringResource(R.string.livetv_phone_sports_show_all, item.count),
                onClick = scope.onUnfoldUpNext,
                modifier = modifier,
            )

        is SportsHubItem.AlsoLive ->
            AlsoLiveBlock(
                game = item.game,
                scope = scope,
                modifier = modifier.onGloballyPositioned { scope.onGamesPlaced() },
            )

        is SportsHubItem.TodayRow ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
                modifier = modifier
                    .height(IntrinsicSize.Min)
                    .onGloballyPositioned { scope.onGamesPlaced() },
            ) {
                for (game in item.games) {
                    SportsGameTile(
                        game = game,
                        hideScores = scope.hidesScores(game),
                        labels = scope.labels,
                        onClick = { actions.onOpenGame(game.id) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag(sportsPhoneCardTag(game.id)),
                    )
                }
                // A short last line keeps its tiles as wide as the others.
                repeat(scope.layout.todayColumns - item.games.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
    }
}

/** The league filter and the Teams and Calendar entries, on one line when there is room. */
@Composable
private fun HubHeader(
    scope: HubScope,
    modifier: Modifier,
) {
    val leagues = scope.state.leagues
    // Narrower buttons keep both on one line of a phone at a large font.
    val compact = sportsBoardLargeText()
    val entries: @Composable (Modifier) -> Unit = { entriesModifier ->
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
            verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
            modifier = entriesModifier.padding(horizontal = SportsBoardDimens.Gutter),
        ) {
            if (scope.state.teamsSupported) {
                SportsBoardButton(
                    label = stringResource(R.string.livetv_phone_sports_teams),
                    icon = Icons.Outlined.StarOutline,
                    compact = compact,
                    onClick = scope.actions.onOpenTeams,
                    modifier = Modifier.testTag(SPORTS_PHONE_TEAMS_TAG),
                )
            }
            SportsBoardButton(
                label = stringResource(R.string.livetv_phone_sports_calendar),
                icon = Icons.Outlined.CalendarMonth,
                compact = compact,
                onClick = scope.actions.onOpenCalendar,
                modifier = Modifier.testTag(SPORTS_PHONE_CALENDAR_TAG),
            )
        }
    }
    // One league leaves nothing to filter.
    if (leagues.size < 2) {
        entries(modifier)
    } else if (scope.layout.broad) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
            LeagueFilter(
                leagues = leagues,
                selected = scope.state.selectedLeague,
                onSelect = scope.actions.onSelectLeague,
                modifier = Modifier.weight(1f),
            )
            entries(Modifier)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap), modifier = modifier) {
            entries(Modifier)
            LeagueFilter(
                leagues = leagues,
                selected = scope.state.selectedLeague,
                onSelect = scope.actions.onSelectLeague,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun LeagueFilter(
    leagues: List<SportsLeagueOption>,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = SportsBoardDimens.Gutter),
        modifier = modifier.sportsFadingEdges(listState),
    ) {
        item(key = "all") {
            SportsBoardTab(
                label = stringResource(R.string.livetv_phone_group_all),
                selected = selected == null,
                onClick = { onSelect(null) },
                modifier = Modifier.testTag(sportsPhoneLeagueTag(null)),
            )
        }
        items(items = leagues, key = { "league:${it.id}" }) { league ->
            SportsBoardTab(
                label = sportsLeagueCode(league.id, league.name),
                description = league.name,
                selected = selected == league.id,
                onClick = { onSelect(league.id) },
                modifier = Modifier.testTag(sportsPhoneLeagueTag(league.id)),
            )
        }
    }
}

@Composable
private fun HubLoading(modifier: Modifier) {
    val label = stringResource(R.string.livetv_phone_sports_loading)
    Box(contentAlignment = Alignment.Center, modifier = modifier.padding(vertical = 72.dp)) {
        CircularProgressIndicator(
            color = SportsBoardColors.Text,
            strokeWidth = 4.dp,
            modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        )
    }
}
