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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.api.TeamChannelDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.TeamFollowEvent
import app.grainwave.livetv.sports.TeamPageLoadState
import app.grainwave.livetv.sports.TeamPageUiState
import app.grainwave.livetv.sports.TeamPageViewModel

/** Test tag of the page's list; in a wide window, of the column with the team and its channels. */
internal const val SPORTS_PHONE_TEAM_PAGE_TAG: String = "sports_phone_team_page"

/** Test tag of the second column, which a wide window shows the games in. */
internal const val SPORTS_PHONE_TEAM_GAMES_TAG: String = "sports_phone_team_games"
internal const val SPORTS_PHONE_TEAM_HEADER_TAG: String = "sports_phone_team_header"
internal const val SPORTS_PHONE_TEAM_FOLLOW_TAG: String = "sports_phone_team_follow"

internal fun sportsPhoneTeamChannelTag(index: Int): String = "sports_phone_team_channel_$index"

/** Test tag of the button that shows the scores of [gameId]. */
internal fun sportsPhoneTeamRevealTag(gameId: String): String = "sports_phone_team_reveal_$gameId"

/** What the team page does when it is touched. */
internal data class TeamPageActions(
    val onToggleFollow: () -> Unit = {},
    val onTuneChannel: (TeamChannelDto) -> Unit = {},
    val onOpenGame: (gameId: String) -> Unit = {},
    val onReveal: (gameId: String) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onBack: () -> Unit = {},
)

@Composable
internal fun TeamPagePhoneScreen(
    viewModel: TeamPageViewModel,
    leagueName: String,
    playback: SportsPlaybackHelper,
    onTune: (streamId: Int, channelName: String) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val notices = rememberTeamNoticeState()
    var revealedGameIds by rememberSaveable { mutableStateOf(emptyList<String>()) }

    DisposableEffect(viewModel) {
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            // The toggle itself shows a follow that worked.
            if (event is TeamFollowEvent.Failed) notices.show(R.string.livetv_phone_sports_follow_failed)
        }
    }

    TeamPagePhoneContent(
        state = state,
        leagueName = leagueName,
        revealedGameIds = revealedGameIds,
        actions =
            TeamPageActions(
                onToggleFollow = viewModel::toggleFollow,
                onTuneChannel = { channel ->
                    val target = playback.target(channel)
                    if (target == null) {
                        notices.show(R.string.livetv_phone_sports_channel_unplayable)
                    } else {
                        onTune(target.streamId, target.name)
                    }
                },
                onOpenGame = onOpenGame,
                onReveal = { id -> revealedGameIds = revealedGameIds + id },
                onRetry = viewModel::retry,
                onBack = onBack,
            ),
        notice = notices.current?.let { stringResource(it.textRes) },
        modifier = modifier,
    )
}

/** From this width, in dp at the normal font size, the games get a column of their own. */
private const val WIDE_MIN_DP = 840f

/**
 * The stateless team page: the team, its channels and its next games in one column, or with the games
 * in a second one when the window is wide.
 */
@Composable
internal fun TeamPagePhoneContent(
    state: TeamPageUiState,
    leagueName: String,
    actions: TeamPageActions,
    modifier: Modifier = Modifier,
    revealedGameIds: Collection<String> = emptyList(),
    notice: String? = null,
) {
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)
    BoxWithConstraints(modifier = modifier.fillMaxSize().sportsBoardBackdrop()) {
        val wide = maxWidth.value >= WIDE_MIN_DP * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(modifier = Modifier.fillMaxSize()) {
            TeamScreenBar(title = leagueName, onBack = actions.onBack, modifier = Modifier.fillMaxWidth())
            when (val load = state.load) {
                TeamPageLoadState.Loading -> TeamScreenLoading()

                TeamPageLoadState.Unsupported ->
                    TeamScreenMessage(
                        text = stringResource(R.string.livetv_phone_sports_teams_unsupported),
                        icon = Icons.Outlined.CloudOff,
                        bottomPadding = bottomPadding,
                    )

                is TeamPageLoadState.Error ->
                    TeamScreenMessage(
                        text = stringResource(
                            if (load.error == SportsError.NotReady) {
                                R.string.livetv_phone_game_detail_not_ready
                            } else {
                                R.string.livetv_phone_sports_team_load_error
                            },
                        ),
                        icon = Icons.Outlined.ErrorOutline,
                        bottomPadding = bottomPadding,
                        onRetry = actions.onRetry,
                    )

                is TeamPageLoadState.Ready ->
                    TeamPageBody(
                        state = state,
                        team = load.page.team,
                        wide = wide,
                        revealedGameIds = revealedGameIds,
                        actions = actions,
                        bottomPadding = bottomPadding,
                    )
            }
        }
        if (notice != null) TeamScreenNotice(text = notice, bottomPadding = bottomPadding)
    }
}

@Composable
private fun TeamPageBody(
    state: TeamPageUiState,
    team: SportsTeamDto,
    wide: Boolean,
    revealedGameIds: Collection<String>,
    actions: TeamPageActions,
    bottomPadding: Dp,
) {
    val paint = rememberSportsTeamPaint(team)
    val labels = rememberSportsLabels()
    val nowMs = System.currentTimeMillis()
    val teamList = rememberLazyListState()
    val gameList = rememberLazyListState()
    val games: LazyListScope.() -> Unit = {
        teamGames(
            games = state.nextGames,
            hidesScores = { state.hideScores && it.id !in revealedGameIds },
            labels = labels,
            actions = actions,
            nowMs = nowMs,
        )
    }
    val padding = PaddingValues(
        start = SportsBoardDimens.Gutter,
        end = SportsBoardDimens.Gutter,
        top = 4.dp,
        bottom = bottomPadding,
    )
    Row(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = teamList,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
            modifier = Modifier.weight(1f).fillMaxHeight().testTag(SPORTS_PHONE_TEAM_PAGE_TAG),
        ) {
            item(key = "team") {
                TeamHeader(team = team, paint = paint, followed = state.followed, channelCount = state.channels.size)
            }
            item(key = "follow") {
                TeamFollowToggle(
                    teamName = teamDisplayName(team),
                    followed = state.followed,
                    onToggle = actions.onToggleFollow,
                    labelled = true,
                    modifier = Modifier.fillMaxWidth().testTag(SPORTS_PHONE_TEAM_FOLLOW_TAG),
                )
            }
            teamChannels(channels = state.channels, tag = paint.slab, actions = actions)
            if (!wide) games()
        }
        if (wide) {
            LazyColumn(
                state = gameList,
                // The first column's end gutter is the space between the two.
                contentPadding = PaddingValues(end = SportsBoardDimens.Gutter, top = 4.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
                modifier = Modifier.weight(1f).fillMaxHeight().testTag(SPORTS_PHONE_TEAM_GAMES_TAG),
                content = games,
            )
        }
    }
}

private fun LazyListScope.teamChannels(
    channels: List<TeamChannelDto>,
    tag: Color,
    actions: TeamPageActions,
) {
    item(key = "channels") {
        SportsSectionLabel(
            text = stringResource(R.string.livetv_phone_sports_section_team),
            modifier = Modifier.padding(top = 12.dp),
        )
    }
    if (channels.isEmpty()) {
        item(key = "no-channels") { TeamPageNote(stringResource(R.string.livetv_phone_sports_team_no_channel)) }
    }
    itemsIndexed(items = channels, key = { index, channel -> "channel:$index:${channel.id}" }) { index, channel ->
        val label = channel.label?.trim().orEmpty()
        val name = channel.name.ifBlank { label }
        SportsChannelButton(
            kind = label.takeIf { it.isNotEmpty() && !name.contains(it, ignoreCase = true) },
            name = name,
            number = channel.num,
            tag = tag,
            onClickLabel = stringResource(R.string.livetv_phone_sports_action_watch),
            onClick = { actions.onTuneChannel(channel) },
            modifier = Modifier.fillMaxWidth().testTag(sportsPhoneTeamChannelTag(index)),
        )
    }
}

private fun LazyListScope.teamGames(
    games: List<ScheduleGameDto>,
    hidesScores: (ScheduleGameDto) -> Boolean,
    labels: SportsLabels,
    actions: TeamPageActions,
    nowMs: Long,
) {
    val (live, upcoming) = games.partition { isSportsGameInProgress(it, nowMs) }
    val block: LazyListScope.(List<ScheduleGameDto>) -> Unit = { section ->
        items(items = section, key = { "game:${it.id}" }) { game ->
            TeamGameBlock(game = game, hideScores = hidesScores(game), labels = labels, actions = actions, nowMs = nowMs)
        }
    }
    if (live.isNotEmpty()) {
        item(key = "live") {
            SportsSectionLabel(
                text = stringResource(R.string.livetv_phone_sports_featured_live),
                live = true,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        block(live)
    }
    if (upcoming.isNotEmpty() || live.isEmpty()) {
        item(key = "upcoming") {
            SportsSectionLabel(
                text = stringResource(R.string.livetv_phone_sports_up_next),
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
    if (games.isEmpty()) {
        item(key = "no-games") { TeamPageNote(stringResource(R.string.livetv_phone_sports_no_next_game)) }
    }
    block(upcoming)
}

private fun teamDisplayName(team: SportsTeamDto): String = team.name.ifBlank { team.abbr }

/** What a section of the page says when it has nothing to list. */
@Composable
private fun TeamPageNote(text: String) {
    Text(
        text = text,
        style = SportsBoardType.Body,
        color = SportsBoardColors.TextMuted,
        modifier = Modifier
            .fillMaxWidth()
            .background(SportsBoardColors.Card)
            .padding(horizontal = 16.dp, vertical = 18.dp),
    )
}

private val HeaderBand = 14.dp

/** The team as one block on its [paint]'s ground, with a band in its other colour along the slanted edge. */
@Composable
private fun TeamHeader(
    team: SportsTeamDto,
    paint: SportsTeamPaint,
    followed: Boolean,
    channelCount: Int,
) {
    val name = teamDisplayName(team)
    val description = listOf(name, teamFollowState(followed), teamChannelCount(channelCount)).joinToString(", ")
    val band = remember(team.color, team.altColor, paint) { teamBandColor(team, paint) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(SPORTS_PHONE_TEAM_HEADER_TAG)
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = description
            },
    ) {
        val look = teamHeaderLook(maxWidth.value, LocalDensity.current.fontScale)
        if (band != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .wrapContentWidth(Alignment.End)
                    .width(SportsBoardDimens.Slant + HeaderBand - 4.dp)
                    .background(band, SportsSlantShape(slantStart = true, slantEnd = true)),
            )
        }
        val slab =
            Modifier
                .fillMaxWidth()
                .padding(end = if (band != null) HeaderBand else 0.dp)
                .sportsTeamGround(paint, SportsSlantShape(slantEnd = true))
                .heightIn(min = look.logo + 32.dp)
                .padding(start = 12.dp, end = SportsBoardDimens.Slant + 4.dp, top = 12.dp, bottom = 12.dp)
        val logo: @Composable () -> Unit = {
            SportsBoardLogo(
                logo = team.logo,
                logoLarge = team.logoLarge,
                abbr = team.abbr,
                name = name,
                size = look.logo,
                logoDark = team.logoDark,
                ground = paint.ground,
            )
        }
        val title: @Composable (Modifier) -> Unit = { titleModifier ->
            Text(text = name.boardCaps(), style = look.name, color = paint.onGround, modifier = titleModifier)
        }
        if (look.stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = slab) {
                logo()
                title(Modifier)
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = slab,
            ) {
                logo()
                title(Modifier.weight(1f))
            }
        }
    }
}

/** The team's other colour, or null when it has only one or both look the same. */
private fun teamBandColor(
    team: SportsTeamDto,
    paint: SportsTeamPaint,
): Color? =
    listOf(team.color, team.altColor)
        .filterNot { it.isNullOrBlank() }
        .map { sportsTeamPaint(it, null).slab }
        .firstOrNull { it != paint.slab && it != SportsBoardColors.Neutral }

private class TeamHeaderLook(
    val logo: Dp,
    val name: TextStyle,
    val stacked: Boolean,
)

/** Picks a size at which the longest word of a team name fits [widthDp], so that names break between words. */
private fun teamHeaderLook(
    widthDp: Float,
    fontScale: Float,
): TeamHeaderLook {
    val width = widthDp / fontScale.coerceAtLeast(1f)
    return when {
        width >= 560f -> TeamHeaderLook(logo = 112.dp, name = SportsBoardType.Score, stacked = false)
        width >= 320f -> TeamHeaderLook(logo = 72.dp, name = SportsBoardType.Clock, stacked = false)
        width >= 240f -> TeamHeaderLook(logo = 72.dp, name = SportsBoardType.Clock, stacked = true)
        else -> TeamHeaderLook(logo = 72.dp, name = SportsBoardType.Title, stacked = true)
    }
}

/** One of the team's games: its status or start, both teams, and where it is on. */
@Composable
private fun TeamGameBlock(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    actions: TeamPageActions,
    nowMs: Long,
) {
    val teams = listOfNotNull(game.away, game.home).takeIf { it.size == 2 }.orEmpty()
    val live = isSportsGameLive(game)
    val formatStart = rememberSportsStartFormatter()
    val onNow = stringResource(R.string.livetv_phone_game_on_now)
    val headline =
        if (live) {
            sportsLiveDetail(game, hideScores)
        } else {
            sportsStatusLabel(game, hideScores, labels, formatStart(game.startUtc), onNow, nowMs)
        }
    val airing = sportsAiringLabel(game)
    val description =
        listOfNotNull(sportsGameDescription(game, hideScores, labels, nowMs), sportsAiringLabel(game, spoken = true))
            .joinToString(", ")
    Column(verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(sportsPhoneCardTag(game.id))
                .background(SportsBoardColors.Card)
                .sportsTeamStripe(sportsStripeColor(game, game.away), sportsStripeColor(game, game.home))
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.livetv_phone_sports_action_details),
                    onClick = { actions.onOpenGame(game.id) },
                )
                .semantics { contentDescription = description }
                .padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (live) SportsLiveBadge(label = labels.live, modifier = Modifier.align(Alignment.CenterVertically))
                if (headline != null) {
                    Text(
                        text = headline.boardCaps(),
                        style = SportsBoardType.Title,
                        color = SportsBoardColors.Text,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }
            for (team in teams) {
                SportsTeamStrip(
                    team = team,
                    score = sportsShownScore(game, team, hideScores),
                    behind = isSportsTeamBehind(game, team, hideScores),
                    logoSize = 32.dp,
                    underline = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (teams.isEmpty()) {
                Text(text = game.title.boardCaps(), style = SportsBoardType.Title, color = SportsBoardColors.Text)
            }
            if (airing != null) {
                Text(text = airing.boardCaps(), style = SportsBoardType.Small, color = SportsBoardColors.TextMuted)
            }
        }
        if (SportsSpoiler.isScoreHidden(game.state, hideScores)) {
            SportsBoardButton(
                label = stringResource(R.string.livetv_phone_game_action_reveal),
                icon = Icons.Outlined.Visibility,
                onClick = { actions.onReveal(game.id) },
                modifier = Modifier.fillMaxWidth().testTag(sportsPhoneTeamRevealTag(game.id)),
            )
        }
    }
}
