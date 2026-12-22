// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.TeamBrowserUiState
import app.grainwave.livetv.sports.TeamBrowserViewModel
import app.grainwave.livetv.sports.TeamFollowEvent
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.GameDayBoard
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayMessage
import app.grainwave.livetv.tv.sports.components.GameDayNotice
import app.grainwave.livetv.tv.sports.components.GameDayTab
import app.grainwave.livetv.tv.sports.components.GameDayTeamTile
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.gameDayVerticalEdgeFade
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import app.grainwave.livetv.tv.ui.LiveTvDimens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

internal const val TEAM_BROWSER_ROOT_TAG: String = "team_browser_root"
internal const val TEAM_BROWSER_STATUS_TAG: String = "team_browser_status"

internal fun teamBrowserLeagueTag(leagueId: String): String = "team_browser_league_$leagueId"

internal fun teamBrowserTeamTag(
    league: String,
    teamId: String,
): String = "team_browser_team_${league}_$teamId"

private const val TEAM_COLUMNS = 4
internal const val TEAM_NOTICE_TIMEOUT_MS: Long = 4_000L

/** What the team browser's elements do. */
internal data class TeamBrowserActions(
    val onSelectLeague: (leagueId: String) -> Unit = {},
    val onOpenTeam: (SportsTeamDto) -> Unit = {},
    val onToggleFollow: (SportsTeamDto) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onBack: () -> Unit = {},
)

/**
 * The team browser: a tab per league and the teams of the selected one. OK opens a team through
 * [onOpenTeam], and a held OK follows it.
 *
 * [memory] outlives the screen, so coming back from a team page lands on the tile that opened it.
 * [scope] outlives it too, so a follow toggled just before Back is still written.
 */
@Composable
internal fun TeamBrowserTvScreen(
    memory: TeamBrowserMemory,
    scope: CoroutineScope,
    onOpenTeam: (league: String, teamId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    repository: SportsSource = koinInject(),
) {
    val viewModel =
        remember(repository, scope) {
            TeamBrowserViewModel(repository, scope).also { created -> memory.league?.let(created::selectLeague) }
        }
    val state by viewModel.state.collectAsState()
    var notice by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(viewModel) {
        viewModel.setScreenVisible(true)
        onDispose {
            viewModel.setScreenVisible(false)
            scope.closeAfterFollowWrites(viewModel::close)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event -> notice = followNotice(event) }
    }
    val refreshError = (state as? TeamBrowserUiState.Ready)?.error
    LaunchedEffect(refreshError) {
        if (refreshError != null) notice = R.string.livetv_teams_refresh_failed
    }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(TEAM_NOTICE_TIMEOUT_MS)
            notice = null
        }
    }

    TeamBrowserTvContent(
        state = state,
        actions =
            TeamBrowserActions(
                onSelectLeague = { leagueId ->
                    memory.league = leagueId
                    viewModel.selectLeague(leagueId)
                },
                onOpenTeam = { team -> onOpenTeam(team.league, team.id) },
                onToggleFollow = viewModel::toggleFollow,
                onRetry = viewModel::retry,
                onBack = onBack,
            ),
        modifier = modifier,
        memory = memory,
        notice = notice?.let { stringResource(it) },
    )
}

/** The message for a follow toggle's outcome. */
internal fun followNotice(event: TeamFollowEvent): Int =
    when (event) {
        is TeamFollowEvent.Updated ->
            if (event.following) R.string.livetv_sports_followed else R.string.livetv_sports_unfollowed
        is TeamFollowEvent.Failed -> R.string.livetv_sports_follow_failed
    }

/** The stateless body of [TeamBrowserTvScreen]: draws [state] and reports presses to [actions]. */
@Composable
internal fun TeamBrowserTvContent(
    state: TeamBrowserUiState,
    actions: TeamBrowserActions,
    modifier: Modifier = Modifier,
    memory: TeamBrowserMemory = remember { TeamBrowserMemory() },
    notice: String? = null,
) {
    val layout = remember(state) { teamBrowserLayout(state) }
    val focus = remember { SportsHubFocus() }
    val place = remember { memory.place }
    val gridState = rememberLazyGridState(place?.index ?: 0, place?.offset ?: 0)
    TeamBoardFocusEffect(layout, focus, gridState, place, onLeave = { memory.place = it })

    GameDayBoard(
        modifier =
            modifier
                .testTag(TEAM_BROWSER_ROOT_TAG)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) focus.onKeyPress()
                    false
                },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = LiveTvDimens.SafeArea)) {
            if (state is TeamBrowserUiState.Ready) {
                BrowserHeader(
                    state = state,
                    onSelectLeague = { leagueId ->
                        gridState.requestScrollToItem(0)
                        actions.onSelectLeague(leagueId)
                    },
                    focus = focus,
                )
                BrowserGrid(state, actions, focus, gridState, Modifier.weight(1f))
            } else {
                BrowserStatus(state, layout.status, actions, focus, Modifier.weight(1f).fillMaxWidth())
            }
        }
        if (notice != null) GameDayNotice(notice)
    }
}

/** The league tabs, with the way to follow a team spelled out beside them. */
@Composable
private fun BrowserHeader(
    state: TeamBrowserUiState.Ready,
    onSelectLeague: (String) -> Unit,
    focus: SportsHubFocus,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                // Room for the focus ring of a tab at the top of the screen.
                .padding(top = 6.dp)
                .height(GameDayDimens.HeaderHeight)
                .drawBehind {
                    val line = 1.5.dp.toPx()
                    drawRect(
                        GameDayColors.Rule,
                        topLeft = Offset(0f, size.height - line),
                        size = Size(size.width, line),
                    )
                },
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            // The padding keeps the focus ring inside the scrolling row's clip.
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
        ) {
            state.leagues.forEach { league ->
                GameDayTab(
                    text = league.name,
                    selected = league.id == state.selectedLeague,
                    onClick = { onSelectLeague(league.id) },
                    modifier =
                        Modifier
                            .hubFocus(focus, TeamBoardKeys.league(league.id))
                            .testTag(teamBrowserLeagueTag(league.id)),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.StarBorder,
                contentDescription = null,
                tint = GameDayColors.Text,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = stringResource(R.string.livetv_teams_follow_hint),
                style = GameDayType.Tool,
                color = GameDayColors.Text,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun BrowserGrid(
    state: TeamBrowserUiState.Ready,
    actions: TeamBrowserActions,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
) {
    val scrollSpec = rememberGameDayScrollSpec(lead = GameDayDimens.EdgeFadeClearance, trail = GameDayDimens.BottomClearance)
    val selectedTab = focus.requester(TeamBoardKeys.league(state.selectedLeague))
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(TEAM_COLUMNS),
            state = gridState,
            contentPadding = PaddingValues(top = 12.dp, bottom = GameDayDimens.BottomClearance),
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = modifier.fillMaxWidth().gameDayVerticalEdgeFade(gridState),
        ) {
            itemsIndexed(
                state.teams,
                key = { _, team -> TeamBoardKeys.team(team) },
                contentType = { _, _ -> "team" },
            ) { index, team ->
                GameDayTeamTile(
                    team = team,
                    onClick = { actions.onOpenTeam(team) },
                    onToggleFollow = { actions.onToggleFollow(team) },
                    modifier =
                        Modifier
                            // Up leaves the grid for the league it shows, not for the nearest tab.
                            .focusProperties { if (index < TEAM_COLUMNS) up = selectedTab }
                            .hubFocus(focus, TeamBoardKeys.team(team))
                            .testTag(teamBrowserTeamTag(team.league, team.id)),
                )
            }
        }
    }
}

@Composable
private fun BrowserStatus(
    state: TeamBrowserUiState,
    status: TeamBoardStatus?,
    actions: TeamBrowserActions,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    TeamBoardMessage(
        status = status,
        text =
            when (status) {
                TeamBoardStatus.UNSUPPORTED -> R.string.livetv_teams_unsupported
                TeamBoardStatus.EMPTY -> R.string.livetv_teams_empty
                TeamBoardStatus.ERROR ->
                    if ((state as? TeamBrowserUiState.Error)?.error == SportsError.NotReady) {
                        R.string.livetv_game_detail_not_ready
                    } else {
                        R.string.livetv_teams_load_error
                    }
                else -> R.string.livetv_teams_loading
            },
        onRetry = actions.onRetry,
        onBack = actions.onBack,
        focus = focus,
        modifier = modifier.testTag(TEAM_BROWSER_STATUS_TAG),
    )
}

/** A team screen's message: Try again when that can help, Back when the server has no team pages. */
@Composable
internal fun TeamBoardMessage(
    status: TeamBoardStatus?,
    text: Int,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    GameDayMessage(
        text = stringResource(text),
        loading = status == TeamBoardStatus.LOADING,
        actionLabel =
            when (status) {
                TeamBoardStatus.ERROR, TeamBoardStatus.EMPTY -> stringResource(R.string.livetv_sports_retry)
                TeamBoardStatus.UNSUPPORTED -> stringResource(R.string.livetv_game_back)
                else -> null
            },
        onAction =
            when (status) {
                TeamBoardStatus.ERROR, TeamBoardStatus.EMPTY -> onRetry
                TeamBoardStatus.UNSUPPORTED -> onBack
                else -> null
            },
        focusModifier = Modifier.hubFocus(focus, TeamBoardKeys.STATUS),
        modifier = modifier,
    )
}
