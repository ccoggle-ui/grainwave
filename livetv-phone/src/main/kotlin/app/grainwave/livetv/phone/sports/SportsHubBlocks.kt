// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.FeaturedGame
import app.grainwave.livetv.sports.FeaturedReason
import app.grainwave.livetv.sports.FollowedTeamTile
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler

/** The featured game: a scoreboard that opens the game, its actions, and its channels. */
@Composable
internal fun FeaturedGameBlock(
    featured: FeaturedGame,
    scope: HubScope,
    modifier: Modifier,
) {
    val game = featured.game
    val actions = scope.actions
    val hideScores = scope.hidesScores(game)
    val gameState = SportsContract.normalizeGameState(game.state)
    val scoresHidden = SportsSpoiler.isScoreHidden(game.state, hideScores)
    val upcoming = gameState == SportsContract.STATE_PRE || gameState == SportsContract.STATE_UNKNOWN
    Column(verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap), modifier = modifier) {
        SportsSectionLabel(
            text = stringResource(
                when (featured.reason) {
                    FeaturedReason.LIVE_FOLLOWED -> R.string.livetv_phone_sports_featured_live_followed
                    FeaturedReason.LIVE -> R.string.livetv_phone_sports_featured_live
                    FeaturedReason.NEXT_FOLLOWED -> R.string.livetv_phone_sports_featured_next_followed
                    FeaturedReason.NEXT -> R.string.livetv_phone_sports_featured_next
                },
            ),
            modifier = Modifier.padding(top = 4.dp),
        )
        val description = sportsGameDescription(game, hideScores, scope.labels)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(sportsPhoneCardTag(game.id))
                .background(SportsBoardColors.Panel)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.livetv_phone_sports_action_details),
                    onClick = { actions.onOpenGame(game.id) },
                )
                .semantics { contentDescription = description },
        ) {
            val away = game.away
            val home = game.home
            when {
                away == null || home == null -> EventBoard(game = game, hideScores = hideScores, labels = scope.labels)
                scope.layout.roomy ->
                    RoomyScoreboard(game = game, away = away, home = home, hideScores = hideScores, labels = scope.labels)
                else ->
                    StackedScoreboard(game = game, away = away, home = home, hideScores = hideScores, labels = scope.labels)
            }
        }
        if (scoresHidden) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.livetv_phone_sports_scores_hidden),
                    style = SportsBoardType.Body,
                    color = SportsBoardColors.TextMuted,
                    modifier = Modifier.weight(1f),
                )
                SportsBoardButton(
                    label = stringResource(R.string.livetv_phone_game_action_reveal),
                    icon = Icons.Outlined.Visibility,
                    onClick = { actions.onReveal(game.id) },
                    modifier = Modifier.testTag(SPORTS_PHONE_HUB_REVEAL_TAG),
                )
            }
        }
        if (upcoming) {
            val reminded = game.id in scope.extras.remindedGameIds
            SportsBoardButton(
                label = stringResource(
                    if (reminded) R.string.livetv_phone_game_action_remove_reminder else R.string.livetv_phone_game_action_remind,
                ),
                icon = if (reminded) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                emphasized = !reminded,
                onClick = { actions.onToggleReminder(game) },
                modifier = Modifier
                    .then(if (scope.layout.broad) Modifier else Modifier.fillMaxWidth())
                    .testTag(SPORTS_PHONE_HUB_REMIND_TAG),
            )
        }
        WatchButtons(game = game, scope = scope)
    }
}

/** The featured game's channel buttons: side by side when there is room, else one below the other. */
@Composable
private fun WatchButtons(
    game: ScheduleGameDto,
    scope: HubScope,
) {
    val slots = sportsWatchSlots(scope.extras.featuredChannels, game.channelCount)
    if (slots.isEmpty()) return
    if (scope.layout.broad) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        ) {
            slots.forEachIndexed { index, slot ->
                WatchSlot(
                    slot = slot,
                    index = index,
                    game = game,
                    scope = scope,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap)) {
            slots.forEachIndexed { index, slot ->
                WatchSlot(slot = slot, index = index, game = game, scope = scope, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun WatchSlot(
    slot: SportsWatchSlot,
    index: Int,
    game: ScheduleGameDto,
    scope: HubScope,
    modifier: Modifier,
) {
    when (slot) {
        is SportsWatchSlot.Channel -> {
            val channel = slot.channel
            val section = sportsChannelSection(channel.source)
            val expected = isExpectedSportsChannel(channel, scope.extras.teamChannels)
            SportsChannelButton(
                kind =
                    listOfNotNull(
                        stringResource(section.kindRes),
                        if (expected) stringResource(R.string.livetv_phone_sports_channel_expected) else null,
                    ).joinToString(" \u00B7 "),
                name = channel.name.ifBlank { channel.title },
                number = channel.num,
                tag = watchTag(section, channel.teamId, game),
                onClickLabel = stringResource(R.string.livetv_phone_sports_action_watch),
                onClick = { scope.actions.onTuneChannel(channel) },
                modifier = modifier.testTag(sportsPhoneWatchTag(index)),
            )
        }

        is SportsWatchSlot.All ->
            SportsBoardButton(
                label = pluralStringResource(R.plurals.livetv_phone_sports_all_channels, slot.count, slot.count),
                onClick = { scope.actions.onOpenGame(game.id) },
                modifier = modifier.heightIn(min = 56.dp).testTag(SPORTS_PHONE_ALL_CHANNELS_TAG),
            )

        SportsWatchSlot.Pending ->
            Box(modifier = modifier.heightIn(min = 56.dp).background(SportsBoardColors.Card))
    }
}

/** A team channel carries its team's colour; red stays with what is live, so no other kind has one. */
@Composable
private fun watchTag(
    section: SportsChannelSection,
    teamId: String?,
    game: ScheduleGameDto,
): Color {
    val team = listOfNotNull(game.away, game.home).firstOrNull { teamId != null && it.espnId == teamId }
    val teamColor = rememberSportsTeamPaint(team).slab
    return when (section) {
        SportsChannelSection.GAME -> SportsBoardColors.Text
        SportsChannelSection.NETWORK -> SportsBoardColors.NeutralTag
        SportsChannelSection.TEAM -> if (team == null) SportsBoardColors.NeutralTag else teamColor
    }
}

/** The scoreboard of a narrow column: a status line over one slab per team with its score. */
@Composable
private fun StackedScoreboard(
    game: ScheduleGameDto,
    away: ScheduleTeamDto,
    home: ScheduleTeamDto,
    hideScores: Boolean,
    labels: SportsLabels,
) {
    val largeText = sportsBoardLargeText()
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        BoardStatus(
            game = game,
            hideScores = hideScores,
            labels = labels,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        )
        for (team in listOf(away, home)) {
            val score = sportsShownScore(game, team, hideScores)
            val behind = isSportsTeamBehind(game, team, hideScores)
            if (largeText) {
                BoardSlab(team = team, hideScores = hideScores, modifier = Modifier.fillMaxWidth())
                if (score != null) {
                    BoardScore(score = score, behind = behind, modifier = Modifier.align(Alignment.End))
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BoardSlab(team = team, hideScores = hideScores, modifier = Modifier.weight(1f))
                    if (score != null) BoardScore(score = score, behind = behind)
                }
            }
        }
    }
}

/** The scoreboard of a roomy column: both teams facing each other around the clock. */
@Composable
private fun RoomyScoreboard(
    game: ScheduleGameDto,
    away: ScheduleTeamDto,
    home: ScheduleTeamDto,
    hideScores: Boolean,
    labels: SportsLabels,
) {
    val awayScore = sportsShownScore(game, away, hideScores)
    val homeScore = sportsShownScore(game, home, hideScores)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 112.dp),
    ) {
        BoardSlab(team = away, hideScores = hideScores, logoSize = 56.dp, modifier = Modifier.weight(1f).fillMaxHeight())
        if (awayScore != null) {
            BoardScore(score = awayScore, behind = isSportsTeamBehind(game, away, hideScores), large = true)
        }
        BoardStatus(
            game = game,
            hideScores = hideScores,
            labels = labels,
            centered = true,
            // Scores take their width from the names, so the status gives some of it back.
            modifier = Modifier
                .widthIn(min = 132.dp, max = if (awayScore == null) 200.dp else 160.dp)
                .padding(horizontal = 8.dp, vertical = 8.dp),
        )
        if (homeScore != null) {
            BoardScore(score = homeScore, behind = isSportsTeamBehind(game, home, hideScores), large = true)
        }
        BoardSlab(
            team = home,
            hideScores = hideScores,
            logoSize = 56.dp,
            mirrored = true,
            modifier = Modifier.weight(1f).fillMaxHeight(),
        )
    }
}

/** A featured race or event: there are no sides, so its title takes the whole board. */
@Composable
private fun EventBoard(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
) {
    Column {
        BoardStatus(
            game = game,
            hideScores = hideScores,
            labels = labels,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        )
        Text(
            text = game.title.boardCaps(),
            style = SportsBoardType.Clock,
            color = SportsBoardColors.Text,
            maxLines = if (sportsBoardLargeText()) 8 else 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .background(SportsBoardColors.CardRaised, SportsSlantShape(slantEnd = true))
                .padding(start = 14.dp, end = SportsBoardDimens.Slant + 10.dp, top = 18.dp, bottom = 18.dp),
        )
    }
}

@Composable
private fun BoardSlab(
    team: ScheduleTeamDto,
    hideScores: Boolean,
    modifier: Modifier,
    logoSize: Dp = 48.dp,
    mirrored: Boolean = false,
) {
    SportsTeamSlab(
        name = sportsTeamName(team),
        abbr = team.abbr,
        logo = team.logo,
        logoLarge = team.logoLarge,
        paint = rememberSportsTeamPaint(team),
        detail = SportsSpoiler.visibleRecord(team, hideScores),
        logoSize = logoSize,
        mirrored = mirrored,
        modifier = modifier,
    )
}

@Composable
private fun BoardScore(
    score: String,
    behind: Boolean,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    Text(
        text = score,
        style = if (large) SportsBoardType.ScoreLarge else SportsBoardType.Score,
        color = if (behind) SportsBoardColors.TextMuted else SportsBoardColors.Text,
        textAlign = TextAlign.Center,
        maxLines = 1,
        modifier = modifier.widthIn(min = 72.dp).padding(horizontal = 10.dp),
    )
}

/**
 * The scoreboard's status: the LIVE badge with the clock, or the start time, then the league with the
 * period, the network and the odds. The clock and the period go with the scores when those are hidden.
 */
@Composable
private fun BoardStatus(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    modifier: Modifier,
    centered: Boolean = false,
) {
    val live = isSportsGameLive(game)
    val clock = sportsLiveDetail(game, hideScores)?.let(::splitSportsClock)
    val formatStart = rememberSportsStartFormatter()
    val headline =
        if (live) {
            clock?.clock
        } else {
            SportsSpoiler.statusLabel(labels, game.state, game.detail, hideScores, formatStart(game.startUtc))
        }
    val odds =
        game.odds
            ?.takeIf { SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE }
            ?.let { sportsOddsSummary(it, stringResource(R.string.livetv_phone_game_odds_over_under)) }
    val facts =
        listOfNotNull(sportsLeagueLabel(game), clock?.period, game.network?.trim()?.takeIf { it.isNotEmpty() })
            .joinToString(" \u00B7 ")
    val textAlign = if (centered) TextAlign.Center else TextAlign.Start
    val parts: @Composable (Modifier) -> Unit = { partModifier ->
        if (live) SportsLiveBadge(label = labels.live, modifier = partModifier)
        if (headline != null) {
            Text(
                text = headline.boardCaps(),
                style = SportsBoardType.Clock,
                color = SportsBoardColors.Text,
                textAlign = textAlign,
                modifier = partModifier,
            )
        }
        for (line in listOfNotNull(facts.boardCaps(), odds)) {
            Text(
                text = line,
                style = SportsBoardType.Small,
                color = SportsBoardColors.TextMuted,
                textAlign = textAlign,
                modifier = partModifier,
            )
        }
    }
    if (centered) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = modifier,
        ) { parts(Modifier) }
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = modifier,
        ) { parts(Modifier.align(Alignment.CenterVertically)) }
    }
}

/** A followed team: its colour and logo, and its live score or its next game. */
@Composable
internal fun FollowedTeamBlock(
    tile: FollowedTeamTile,
    scope: HubScope,
    modifier: Modifier,
) {
    val target = sportsTeamTarget(tile, scope.state.teamsSupported, scope.extras.catalogue)
    val team = tile.team
    val game = tile.game
    val side = sportsFollowedSide(tile)
    val name =
        team?.let { listOf(it.shortName, it.name, it.abbr).firstOrNull { text -> text.isNotBlank() } }
            // A key that is a name, such as "utah-jazz", still says who it is; an id does not.
            ?: tile.follow.normalizedKey.takeIf { key -> key.any(Char::isLetter) }
            ?: stringResource(R.string.livetv_phone_sports_followed_team)
    val hideScores = game == null || scope.hidesScores(game)
    val ownScore = if (game != null) sportsShownScore(game, side?.own, hideScores) else null
    val opponentScore = if (game != null) sportsShownScore(game, side?.opponent, hideScores) else null
    val matchup =
        when {
            game == null -> stringResource(R.string.livetv_phone_sports_no_next_game)
            side == null -> game.title
            ownScore != null && opponentScore != null -> "$ownScore \u00B7 ${sportsTeamCode(side.opponent)} $opponentScore"
            else ->
                stringResource(
                    if (side.isHome) R.string.livetv_phone_sports_versus else R.string.livetv_phone_sports_at,
                    sportsTeamCode(side.opponent),
                )
        }
    val formatStart = rememberSportsStartFormatter()
    val status = game?.let { sportsTileStatus(it, hideScores, scope.labels, formatStart(it.startUtc)) }
    val spokenStatus =
        game?.let {
            SportsSpoiler.statusLabel(scope.labels, it.state, it.detail, hideScores, formatStart(it.startUtc))
        }
    val description = listOfNotNull(name, matchup, spokenStatus).joinToString(", ")
    val paint = remember(team?.color, team?.altColor) { sportsTeamPaint(team?.color, team?.altColor) }
    val clickLabel =
        stringResource(
            if (target is SportsTeamTarget.Page) {
                R.string.livetv_phone_sports_action_team
            } else {
                R.string.livetv_phone_sports_action_details
            },
        )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .testTag(sportsPhoneTeamTag(tile.key))
            .height(IntrinsicSize.Min)
            .heightIn(min = 100.dp)
            .background(SportsBoardColors.Card)
            .clickable(enabled = target != null, role = Role.Button, onClickLabel = clickLabel) {
                when (target) {
                    is SportsTeamTarget.Page -> scope.actions.onOpenTeam(target.league, target.teamId)
                    is SportsTeamTarget.Game -> scope.actions.onOpenGame(target.gameId)
                    null -> Unit
                }
            }
            .semantics { contentDescription = description },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxHeight()
                .background(paint.slab, SportsSlantShape(slantEnd = true))
                .padding(start = 12.dp, end = SportsBoardDimens.Slant + 6.dp),
        ) {
            SportsBoardLogo(
                logo = team?.logo,
                logoLarge = team?.logoLarge,
                abbr = team?.abbr.orEmpty(),
                name = name,
                size = 48.dp,
            )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp)) {
            Text(
                text = name.boardCaps(),
                style = SportsBoardType.Title,
                color = SportsBoardColors.Text,
                maxLines = sportsBoardNameLines(),
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = matchup,
                style = SportsBoardType.Body,
                color = if (ownScore != null) SportsBoardColors.Text else SportsBoardColors.TextMuted,
                maxLines = sportsBoardNameLines(),
                overflow = TextOverflow.Ellipsis,
            )
            if (status != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (tile.isLive) SportsLivePulse()
                    Text(text = status, style = SportsBoardType.Small, color = SportsBoardColors.TextMuted)
                }
            }
        }
    }
}

/** The one tile of "Your teams" for a viewer who follows nobody. */
@Composable
internal fun FollowTeamsBlock(
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val title = stringResource(R.string.livetv_phone_sports_follow_teams)
    val hint = stringResource(R.string.livetv_phone_sports_follow_teams_hint)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .testTag(SPORTS_PHONE_FOLLOW_TEAMS_TAG)
            .height(IntrinsicSize.Min)
            .heightIn(min = 72.dp)
            .background(SportsBoardColors.Card)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "$title. $hint" },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxHeight()
                .background(SportsBoardColors.CardRaised, SportsSlantShape(slantEnd = true))
                .padding(start = 18.dp, end = SportsBoardDimens.Slant + 12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.StarOutline,
                contentDescription = null,
                tint = SportsBoardColors.Text,
                modifier = Modifier.size(28.dp),
            )
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 10.dp)) {
            Text(text = title.boardCaps(), style = SportsBoardType.Title, color = SportsBoardColors.Text)
            Text(text = hint, style = SportsBoardType.Body, color = SportsBoardColors.TextMuted)
        }
    }
}

/** One upcoming game of a followed team: both logos, the teams, the start and where it is on. */
@Composable
internal fun UpNextBlock(
    game: ScheduleGameDto,
    scope: HubScope,
    modifier: Modifier,
) {
    val away = game.away
    val home = game.home
    val hideScores = scope.hidesScores(game)
    val formatStart = rememberSportsStartFormatter()

    val whenAndWhere =
        listOfNotNull(
            SportsSpoiler.statusLabel(scope.labels, game.state, game.detail, hideScores, formatStart(game.startUtc)),
            sportsAiringLabel(game) ?: sportsLeagueLabel(game),
        ).joinToString(" \u00B7 ")
    val description =
        listOfNotNull(sportsGameDescription(game, hideScores, scope.labels), sportsAiringLabel(game, spoken = true))
            .joinToString(", ")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .testTag(sportsPhoneCardTag(game.id))
            .heightIn(min = 56.dp)
            .background(SportsBoardColors.Card)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.livetv_phone_sports_action_details),
                onClick = { scope.actions.onOpenGame(game.id) },
            )
            .semantics { contentDescription = description }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (away != null && home != null) {
            for (team in listOf(away, home)) {
                SportsBoardLogo(
                    logo = team.logo,
                    logoLarge = team.logoLarge,
                    abbr = team.abbr,
                    name = team.name,
                    size = 28.dp,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = sportsMatchupTitle(game).boardCaps(),
                style = SportsBoardType.Body,
                color = SportsBoardColors.Text,
                maxLines = sportsBoardNameLines(),
                overflow = TextOverflow.Ellipsis,
            )
            Text(text = whenAndWhere, style = SportsBoardType.Small, color = SportsBoardColors.TextMuted)
        }
    }
}

/**
 * Another live game. A tap tunes its first channel; the button at the end and a long press lead to
 * the others. A game without a channel opens its detail instead.
 */
@Composable
internal fun AlsoLiveBlock(
    game: ScheduleGameDto,
    scope: HubScope,
    modifier: Modifier,
) {
    val actions = scope.actions
    val hideScores = scope.hidesScores(game)
    val watchable = game.channelCount > 0
    val description = sportsGameDescription(game, hideScores, scope.labels)
    val watchLabel =
        stringResource(if (watchable) R.string.livetv_phone_sports_action_watch else R.string.livetv_phone_sports_action_details)
    val channelsLabel = stringResource(R.string.livetv_phone_sports_action_channels)
    Row(
        modifier = modifier
            .height(IntrinsicSize.Min)
            .heightIn(min = 64.dp)
            .background(SportsBoardColors.Card),
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag(sportsPhoneCardTag(game.id))
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = watchLabel,
                    onLongClickLabel = if (watchable) channelsLabel else null,
                    onLongClick = if (watchable) ({ actions.onOpenGame(game.id) }) else null,
                    onClick = { if (watchable) actions.onTuneGame(game) else actions.onOpenGame(game.id) },
                )
                .semantics { contentDescription = description },
        ) {
            AlsoLiveTeams(game = game, hideScores = hideScores, scope = scope)
        }
        if (watchable) {
            val count = pluralStringResource(R.plurals.livetv_phone_sports_channel_count, game.channelCount, game.channelCount)
            val spokenChannels = listOf(channelsLabel, sportsMatchupTitle(game), count).joinToString(", ")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(min = 72.dp)
                    .testTag(sportsPhoneChannelsTag(game.id))
                    .background(SportsBoardColors.CardRaised)
                    .clickable(role = Role.Button, onClick = { actions.onOpenGame(game.id) })
                    .semantics { contentDescription = spokenChannels }
                    .padding(start = 10.dp, end = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.livetv_phone_sports_calendar_channels, game.channelCount).boardCaps(),
                    style = SportsBoardType.Body,
                    color = SportsBoardColors.Text,
                    maxLines = 1,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = SportsBoardColors.TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** The league, teams and clock of a live game: one line in a broad column, else stacked. */
@Composable
private fun AlsoLiveTeams(
    game: ScheduleGameDto,
    hideScores: Boolean,
    scope: HubScope,
) {
    val status = sportsLiveDetail(game, hideScores) ?: scope.labels.live
    val teams = listOfNotNull(game.away, game.home).takeIf { it.size == 2 }.orEmpty()
    val strips: @Composable (Modifier) -> Unit = { stripModifier ->
        for (team in teams) {
            SportsTeamStrip(
                team = team,
                score = sportsShownScore(game, team, hideScores),
                behind = isSportsTeamBehind(game, team, hideScores),
                short = scope.layout.broad && !scope.layout.roomy,
                modifier = stripModifier,
            )
        }
        if (teams.isEmpty()) {
            Text(
                text = game.title.boardCaps(),
                style = SportsBoardType.Title,
                color = SportsBoardColors.Text,
                maxLines = sportsBoardNameLines() + 1,
                overflow = TextOverflow.Ellipsis,
                modifier = stripModifier,
            )
        }
    }
    if (scope.layout.broad) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth().fillMaxHeight().padding(end = 14.dp),
        ) {
            LeagueTab(game = game, modifier = Modifier.width(84.dp).fillMaxHeight())
            // This row's strips take equal shares, so its scores line up with those above and below.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f),
            ) { strips(Modifier.weight(1f)) }
            LiveStatus(text = status, modifier = Modifier.width(108.dp))
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LeagueTab(game = game, modifier = Modifier.weight(1f, fill = false))
                LiveStatus(text = status, modifier = Modifier.padding(end = 10.dp))
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
            ) { strips(Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun LeagueTab(
    game: ScheduleGameDto,
    modifier: Modifier,
) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .background(SportsBoardColors.CardRaised, SportsSlantShape(slantEnd = true))
            .padding(start = 12.dp, end = SportsBoardDimens.Slant + 6.dp, top = 5.dp, bottom = 5.dp),
    ) {
        Text(
            text = sportsLeagueLabel(game).boardCaps(),
            style = SportsBoardType.Small,
            color = SportsBoardColors.Text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LiveStatus(
    text: String,
    modifier: Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = modifier,
    ) {
        SportsLivePulse()
        Text(text = text.boardCaps(), style = SportsBoardType.Body, color = SportsBoardColors.Text)
    }
}
