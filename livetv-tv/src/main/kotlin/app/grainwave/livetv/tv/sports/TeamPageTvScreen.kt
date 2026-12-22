// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.SportsTuneTarget
import app.grainwave.livetv.sports.TeamPageLoadState
import app.grainwave.livetv.sports.TeamPageUiState
import app.grainwave.livetv.sports.TeamPageViewModel
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.GameDayAction
import app.grainwave.livetv.tv.sports.components.GameDayBoard
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayGameStrip
import app.grainwave.livetv.tv.sports.components.GameDayLabel
import app.grainwave.livetv.tv.sports.components.GameDayNotice
import app.grainwave.livetv.tv.sports.components.GameDayPhase
import app.grainwave.livetv.tv.sports.components.GameDayTeamBanner
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.GameDayWatchButton
import app.grainwave.livetv.tv.sports.components.gameDayPhase
import app.grainwave.livetv.tv.sports.components.gameDayVerticalEdgeFade
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import app.grainwave.livetv.tv.sports.components.rememberGameDayTeamColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

internal const val TEAM_PAGE_ROOT_TAG: String = "team_page_root"
internal const val TEAM_PAGE_STATUS_TAG: String = "team_page_status"
internal const val TEAM_PAGE_BANNER_TAG: String = "team_page_banner"
internal const val TEAM_PAGE_FOLLOW_TAG: String = "team_page_follow"
internal const val TEAM_PAGE_REVEAL_TAG: String = "team_page_reveal"

internal fun teamPageChannelTag(channelId: String): String = "team_page_channel_$channelId"

internal fun teamPageGameTag(gameId: String): String = "team_page_game_$gameId"

private const val CHANNEL_COLUMNS = 3

/** Longest channel name that fits on one line beside its number. */
private const val CHANNEL_NAME_ONE_LINE = 28

/** What the team page's elements do. */
internal data class TeamPageActions(
    val onToggleFollow: () -> Unit = {},
    val onTuneChannel: (TeamChannelDto) -> Unit = {},
    val onOpenGame: (ScheduleGameDto) -> Unit = {},
    /** Shows the scores of these games. */
    val onReveal: (gameIds: Set<String>) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onBack: () -> Unit = {},
)

/**
 * One team's page: its follow button, the channels that carry it, which [onTune] plays at any time,
 * and its live and next games, which [onOpenGame] opens.
 *
 * [memory] outlives the screen, so coming back from the player or a game lands on the element the
 * viewer left. [scope] outlives it too, so a follow toggled just before Back is still written.
 */
@Composable
internal fun TeamPageTvScreen(
    league: String,
    teamId: String,
    memory: TeamPageMemory,
    scope: CoroutineScope,
    onTune: (SportsTuneTarget) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    repository: SportsSource = koinInject(),
    preferences: LiveTvPreferences = koinInject(),
    playback: SportsPlaybackHelper = koinInject(),
) {
    val viewModel =
        remember(league, teamId, repository, preferences, scope) {
            TeamPageViewModel(league, teamId, repository, preferences, scope)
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
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(TEAM_NOTICE_TIMEOUT_MS)
            notice = null
        }
    }

    TeamPageTvContent(
        state = state,
        today = remember(state) { LocalDate.now() },
        actions =
            TeamPageActions(
                onToggleFollow = viewModel::toggleFollow,
                onTuneChannel = { channel ->
                    val target = playback.target(channel)
                    if (target != null) onTune(target) else notice = R.string.livetv_team_channel_unplayable
                },
                onOpenGame = { game -> onOpenGame(game.id) },
                onReveal = { gameIds -> memory.revealedGames += gameIds },
                onRetry = viewModel::retry,
                onBack = onBack,
            ),
        modifier = modifier,
        memory = memory,
        notice = notice?.let { stringResource(it) },
    )
}

/**
 * The stateless body of [TeamPageTvScreen]: draws [state] and reports presses to [actions]. [today]
 * decides which start times need a day.
 */
@Composable
internal fun TeamPageTvContent(
    state: TeamPageUiState,
    today: LocalDate,
    actions: TeamPageActions,
    modifier: Modifier = Modifier,
    memory: TeamPageMemory = remember { TeamPageMemory() },
    notice: String? = null,
) {
    val revealed = memory.revealedGames
    val layout = remember(state, revealed) { teamPageLayout(state, revealed) }
    val focus = remember { SportsHubFocus() }
    val place = remember { memory.place }
    val gridState = rememberLazyGridState(place?.index ?: 0, place?.offset ?: 0)
    TeamBoardFocusEffect(layout, focus, gridState, place, onLeave = { memory.place = it })

    GameDayBoard(
        live = state.nextGames.any { gameDayPhase(it) == GameDayPhase.LIVE },
        modifier =
            modifier
                .testTag(TEAM_PAGE_ROOT_TAG)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) focus.onKeyPress()
                    false
                },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = LiveTvDimens.SafeArea)) {
            val team = state.team
            if (team != null) {
                GameDayTeamBanner(
                    team = team,
                    followed = state.followed,
                    channelCount = state.channels.size,
                    onToggleFollow = actions.onToggleFollow,
                    followModifier = Modifier.hubFocus(focus, TeamBoardKeys.FOLLOW).testTag(TEAM_PAGE_FOLLOW_TAG),
                    modifier = Modifier.testTag(TEAM_PAGE_BANNER_TAG),
                )
                PageGrid(state, team, revealed, today, actions, focus, gridState, Modifier.weight(1f))
            } else {
                PageStatus(state, layout.status, actions, focus, Modifier.weight(1f).fillMaxWidth())
            }
        }
        if (notice != null) GameDayNotice(notice)
    }
}

@Composable
private fun PageGrid(
    state: TeamPageUiState,
    team: SportsTeamDto,
    revealed: Set<String>,
    today: LocalDate,
    actions: TeamPageActions,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
) {
    val channels = state.channels
    val games = state.nextGames
    val channelKeys = remember(channels) { teamPageChannelKeys(channels) }
    val gameKeys = remember(games) { teamPageGameKeys(games) }
    val hiddenGames = hiddenScoreGames(state, revealed)
    val accent = rememberGameDayTeamColors(team.color, team.altColor).accent
    val follow = focus.requester(TeamBoardKeys.FOLLOW)
    // The lead keeps a section's label in view above its first row.
    val scrollSpec = rememberGameDayScrollSpec(lead = 48.dp, trail = GameDayDimens.BottomClearance)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(CHANNEL_COLUMNS),
            state = gridState,
            contentPadding = PaddingValues(top = 14.dp, bottom = GameDayDimens.BottomClearance),
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = modifier.fillMaxWidth().gameDayVerticalEdgeFade(gridState),
        ) {
            item(key = TeamBoardItems.LABEL_CHANNELS, span = { GridItemSpan(maxLineSpan) }) {
                GameDayLabel(stringResource(R.string.livetv_sports_section_team))
            }
            if (channels.isEmpty()) {
                item(key = TeamBoardItems.NO_CHANNELS, span = { GridItemSpan(maxLineSpan) }) {
                    PageLine(stringResource(R.string.livetv_team_no_channel))
                }
            }
            itemsIndexed(
                channels,
                key = { index, _ -> channelKeys[index] },
                contentType = { _, _ -> "channel" },
            ) { index, channel ->
                val key = channelKeys[index]
                val label = channel.label?.trim().orEmpty()
                val name = channel.name.trim().ifEmpty { label }
                GameDayWatchButton(
                    name = name,
                    // Most labels are the team's name, which the channel's own name already has.
                    kind =
                        if (name.contains(label, ignoreCase = true)) {
                            stringResource(R.string.livetv_sports_kind_team)
                        } else {
                            label
                        },
                    oneLineMaxChars = CHANNEL_NAME_ONE_LINE,
                    number = channel.num.trim().takeIf { it.isNotEmpty() },
                    tag = accent,
                    onClick = { actions.onTuneChannel(channel) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .focusProperties { if (index < CHANNEL_COLUMNS) up = follow }
                            .hubFocus(focus, key)
                            .testTag(teamPageChannelTag(channel.id)),
                )
            }
            item(key = TeamBoardItems.LABEL_GAMES, span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(top = 5.dp),
                ) {
                    GameDayLabel(
                        text = stringResource(R.string.livetv_team_next_games),
                        live = games.any { gameDayPhase(it) == GameDayPhase.LIVE },
                    )
                    if (hiddenGames.isNotEmpty()) {
                        GameDayAction(
                            label = stringResource(R.string.livetv_game_action_reveal),
                            icon = Icons.Outlined.Visibility,
                            onClick = { actions.onReveal(hiddenGames) },
                            modifier = Modifier.hubFocus(focus, TeamBoardKeys.REVEAL).testTag(TEAM_PAGE_REVEAL_TAG),
                        )
                    }
                }
            }
            if (games.isEmpty()) {
                item(key = TeamBoardItems.NO_GAMES, span = { GridItemSpan(maxLineSpan) }) {
                    PageLine(stringResource(R.string.livetv_sports_no_games))
                }
            }
            itemsIndexed(
                games,
                key = { index, _ -> gameKeys[index] },
                span = { _, _ -> GridItemSpan(maxLineSpan) },
                contentType = { _, _ -> "game" },
            ) { index, game ->
                GameDayGameStrip(
                    game = game,
                    hideScores = state.hideScores && game.id !in revealed,
                    today = today,
                    onClick = { actions.onOpenGame(game) },
                    modifier = Modifier.hubFocus(focus, gameKeys[index]).testTag(teamPageGameTag(game.id)),
                )
            }
        }
    }
}

@Composable
private fun PageLine(text: String) {
    Text(text = text, style = GameDayType.Message, color = GameDayColors.Text)
}

@Composable
private fun PageStatus(
    state: TeamPageUiState,
    status: TeamBoardStatus?,
    actions: TeamPageActions,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    TeamBoardMessage(
        status = status,
        text =
            when (status) {
                TeamBoardStatus.UNSUPPORTED -> R.string.livetv_teams_unsupported
                TeamBoardStatus.ERROR ->
                    if ((state.load as? TeamPageLoadState.Error)?.error == SportsError.NotReady) {
                        R.string.livetv_game_detail_not_ready
                    } else {
                        R.string.livetv_team_load_error
                    }
                else -> R.string.livetv_team_loading
            },
        onRetry = actions.onRetry,
        onBack = actions.onBack,
        focus = focus,
        modifier = modifier.testTag(TEAM_PAGE_STATUS_TAG),
    )
}
