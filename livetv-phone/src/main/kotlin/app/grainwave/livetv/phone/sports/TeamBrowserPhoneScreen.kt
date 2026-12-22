// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsLeagueOption
import app.grainwave.livetv.sports.TeamBrowserUiState
import app.grainwave.livetv.sports.TeamBrowserViewModel
import app.grainwave.livetv.sports.TeamFollowEvent
import app.grainwave.livetv.sports.sportsLeagueCode

internal const val SPORTS_PHONE_TEAM_GRID_TAG: String = "sports_phone_team_grid"

/** Test tag of the part of [teamId]'s tile that opens its page. */
internal fun sportsPhoneTeamTileTag(teamId: String): String = "sports_phone_team_tile_$teamId"

/** Test tag of the follow toggle on [teamId]'s tile. */
internal fun sportsPhoneTeamTileFollowTag(teamId: String): String = "sports_phone_team_tile_follow_$teamId"

/** What the team browser does when it is touched. */
internal data class TeamBrowserActions(
    val onSelectLeague: (leagueId: String) -> Unit = {},
    val onOpenTeam: (league: String, teamId: String) -> Unit = { _, _ -> },
    val onToggleFollow: (SportsTeamDto) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onBack: () -> Unit = {},
)

@Composable
internal fun TeamBrowserPhoneScreen(
    viewModel: TeamBrowserViewModel,
    onOpenTeam: (league: String, teamId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val notices = rememberTeamNoticeState()
    // The view model is rebuilt with the activity, so the league is kept here and handed back to it.
    var league by rememberSaveable {
        mutableStateOf((viewModel.state.value as? TeamBrowserUiState.Ready)?.selectedLeague)
    }

    DisposableEffect(viewModel) {
        league?.let(viewModel::selectLeague)
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            // The toggle itself shows a follow that worked.
            if (event is TeamFollowEvent.Failed) notices.show(R.string.livetv_phone_sports_follow_failed)
        }
    }

    TeamBrowserPhoneContent(
        state = state,
        actions =
            TeamBrowserActions(
                onSelectLeague = { id ->
                    league = id
                    viewModel.selectLeague(id)
                },
                onOpenTeam = onOpenTeam,
                onToggleFollow = viewModel::toggleFollow,
                onRetry = viewModel::retry,
                onBack = onBack,
            ),
        notice = notices.current?.let { stringResource(it.textRes) },
        modifier = modifier,
    )
}

/** How the team grid fills a window. */
internal data class TeamBrowserLayout(
    val columns: Int,
    /** True when a tile is too narrow for a name between its logo and its toggle. */
    val stacked: Boolean,
    /** True when the leagues fit beside the title. */
    val broad: Boolean,
)

private const val TILE_MIN_DP = 296f
private const val GUTTERS_DP = 32f
private const val GAP_DP = 8f

/** What the logo, the toggle and the padding take from a tile's width. */
private const val TILE_FIXED_DP = 152f

/** The width of the longest single word in a team name, such as "Diamondbacks", at the normal font size. */
private const val NAME_MIN_DP = 130f
private const val BROAD_MIN_DP = 600f

internal fun teamBrowserLayout(
    widthDp: Float,
    fontScale: Float,
): TeamBrowserLayout {
    val scale = fontScale.coerceAtLeast(1f)
    val gridWidth = widthDp - GUTTERS_DP
    val columns = ((gridWidth + GAP_DP) / (TILE_MIN_DP * scale + GAP_DP)).toInt().coerceAtLeast(1)
    val tileWidth = (gridWidth - GAP_DP * (columns - 1)) / columns
    return TeamBrowserLayout(
        columns = columns,
        stacked = tileWidth - TILE_FIXED_DP < NAME_MIN_DP * scale,
        broad = widthDp >= BROAD_MIN_DP * scale,
    )
}

/** The stateless team browser: the leagues over a grid with one league's teams. */
@Composable
internal fun TeamBrowserPhoneContent(
    state: TeamBrowserUiState,
    actions: TeamBrowserActions,
    modifier: Modifier = Modifier,
    notice: String? = null,
) {
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = modifier.fillMaxSize().sportsBoardBackdrop()) {
        val width = maxWidth.value
        val layout = remember(width, fontScale) { teamBrowserLayout(width, fontScale) }
        Column(modifier = Modifier.fillMaxSize()) {
            BrowserHeader(state = state as? TeamBrowserUiState.Ready, layout = layout, actions = actions)
            when (state) {
                TeamBrowserUiState.Loading -> TeamScreenLoading()

                TeamBrowserUiState.Unsupported ->
                    TeamScreenMessage(
                        text = stringResource(R.string.livetv_phone_sports_teams_unsupported),
                        icon = Icons.Outlined.CloudOff,
                        bottomPadding = bottomPadding,
                    )

                TeamBrowserUiState.Empty ->
                    TeamScreenMessage(
                        text = stringResource(R.string.livetv_phone_sports_teams_empty),
                        icon = Icons.Outlined.StarOutline,
                        bottomPadding = bottomPadding,
                    )

                is TeamBrowserUiState.Error ->
                    TeamScreenMessage(
                        text = stringResource(
                            if (state.error == SportsError.NotReady) {
                                R.string.livetv_phone_game_detail_not_ready
                            } else {
                                R.string.livetv_phone_sports_teams_load_error
                            },
                        ),
                        icon = Icons.Outlined.ErrorOutline,
                        bottomPadding = bottomPadding,
                        onRetry = actions.onRetry,
                    )

                is TeamBrowserUiState.Ready ->
                    // Each league starts at its own top.
                    key(state.selectedLeague) {
                        TeamGrid(state = state, layout = layout, actions = actions, bottomPadding = bottomPadding)
                    }
            }
        }
        if (notice != null) TeamScreenNotice(text = notice, bottomPadding = bottomPadding)
    }
}

/** The title and the league switcher, on one line when there is room. */
@Composable
private fun BrowserHeader(
    state: TeamBrowserUiState.Ready?,
    layout: TeamBrowserLayout,
    actions: TeamBrowserActions,
) {
    val title = stringResource(R.string.livetv_phone_sports_teams)
    if (layout.broad) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TeamScreenBar(title = title, onBack = actions.onBack)
            if (state != null) LeagueSwitcher(state, actions.onSelectLeague, Modifier.weight(1f))
        }
    } else {
        TeamScreenBar(title = title, onBack = actions.onBack, modifier = Modifier.fillMaxWidth())
        if (state != null) LeagueSwitcher(state, actions.onSelectLeague, Modifier.fillMaxWidth())
    }
}

@Composable
private fun LeagueSwitcher(
    state: TeamBrowserUiState.Ready,
    onSelect: (String) -> Unit,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = SportsBoardDimens.Gutter),
        modifier = modifier.selectableGroup().sportsFadingEdges(listState),
    ) {
        items(items = state.leagues, key = SportsLeagueOption::id) { league ->
            SportsBoardTab(
                label = sportsLeagueCode(league.id, league.name),
                description = league.name,
                selected = league.id == state.selectedLeague,
                onClick = { onSelect(league.id) },
                modifier = Modifier.testTag(sportsPhoneLeagueTag(league.id)),
            )
        }
    }
}

@Composable
private fun TeamGrid(
    state: TeamBrowserUiState.Ready,
    layout: TeamBrowserLayout,
    actions: TeamBrowserActions,
    bottomPadding: Dp,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(layout.columns),
        state = rememberLazyGridState(),
        contentPadding = PaddingValues(
            start = SportsBoardDimens.Gutter,
            end = SportsBoardDimens.Gutter,
            top = 12.dp,
            bottom = bottomPadding,
        ),
        horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
        verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
        modifier = Modifier.fillMaxSize().testTag(SPORTS_PHONE_TEAM_GRID_TAG),
    ) {
        if (state.error != null) {
            item(key = "stale", span = { GridItemSpan(maxLineSpan) }) { StaleTeams(onRetry = actions.onRetry) }
        }
        items(items = state.teams, key = { "team:${it.id}" }) { team ->
            TeamTile(team = team, stacked = layout.stacked, actions = actions)
        }
    }
}

/** Says that the teams below are the last ones that loaded. */
@Composable
private fun StaleTeams(onRetry: () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.livetv_phone_sports_teams_refresh_failed),
            style = SportsBoardType.Body,
            color = SportsBoardColors.TextMuted,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        SportsBoardButton(
            label = stringResource(R.string.livetv_phone_game_retry),
            onClick = onRetry,
            modifier = Modifier.testTag(SPORTS_PHONE_TEAM_RETRY_TAG),
        )
    }
}

private val TileFollowWidth = 56.dp

/** One team: its logo on its colour, its name and channels, and beside them the follow toggle. */
@Composable
private fun TeamTile(
    team: SportsTeamDto,
    stacked: Boolean,
    actions: TeamBrowserActions,
) {
    val name = team.name.ifBlank { team.abbr }
    val description = listOf(name, teamFollowState(team.followed), teamChannelCount(team.channelCount)).joinToString(", ")
    val open =
        Modifier
            .testTag(sportsPhoneTeamTileTag(team.id))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.livetv_phone_sports_action_team),
                onClick = { actions.onOpenTeam(team.league, team.id) },
            )
            .semantics { contentDescription = description }
    val follow: @Composable (Modifier) -> Unit = { followModifier ->
        TeamFollowToggle(
            teamName = name,
            followed = team.followed,
            onToggle = { actions.onToggleFollow(team) },
            modifier = followModifier.width(TileFollowWidth).testTag(sportsPhoneTeamTileFollowTag(team.id)),
        )
    }
    if (stacked) {
        Box(modifier = Modifier.fillMaxWidth().background(SportsBoardColors.Card)) {
            Column(modifier = Modifier.fillMaxWidth().then(open)) {
                TileSlab(
                    team = team,
                    name = name,
                    modifier = Modifier.fillMaxWidth().padding(end = TileFollowWidth).height(64.dp),
                )
                TileText(team = team, name = name, modifier = Modifier.padding(12.dp))
            }
            follow(Modifier.align(Alignment.TopEnd).height(64.dp))
        }
    } else {
        // Two lines of name and the channels fit the smallest tile, so the tiles of a line are level.
        val minHeight = 80.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .heightIn(min = minHeight)
                .background(SportsBoardColors.Card),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f).fillMaxHeight().then(open),
            ) {
                TileSlab(team = team, name = name, modifier = Modifier.fillMaxHeight())
                TileText(
                    team = team,
                    name = name,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp),
                )
            }
            follow(Modifier.fillMaxHeight())
        }
    }
}

@Composable
private fun TileSlab(
    team: SportsTeamDto,
    name: String,
    modifier: Modifier,
) {
    val paint = rememberSportsTeamPaint(team)
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .sportsTeamGround(paint, SportsSlantShape(slantEnd = true))
            .padding(start = 12.dp, end = SportsBoardDimens.Slant + 6.dp),
    ) {
        SportsBoardLogo(
            logo = team.logo,
            logoLarge = team.logoLarge,
            abbr = team.abbr,
            name = name,
            size = 48.dp,
            logoDark = team.logoDark,
            ground = paint.ground,
        )
    }
}

@Composable
private fun TileText(
    team: SportsTeamDto,
    name: String,
    modifier: Modifier,
) {
    val color = if (team.channelCount > 0) SportsBoardColors.Text else SportsBoardColors.TextMuted
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = modifier) {
        Text(text = name.boardCaps(), style = SportsBoardType.Title, color = SportsBoardColors.Text)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (team.channelCount > 0) {
                Icon(
                    imageVector = Icons.Outlined.LiveTv,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(text = teamChannelCount(team.channelCount), style = SportsBoardType.Small, color = color)
        }
    }
}
