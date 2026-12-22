// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import java.time.LocalDate

/** The short form of a team for narrow slots: its abbreviation, else its name. */
internal fun ScheduleTeamDto.boardAbbr(): String = abbr.trim().ifEmpty { name.trim() }

private fun ScheduleTeamDto.boardName(): String = name.trim().ifEmpty { abbr.trim() }

/**
 * One side of the big scoreboard: the team's slab with its logo, name and [detail] line. The away
 * side is cut at its end and the home side at its start, so the two lean into the score.
 */
@Composable
internal fun GameDayTeamBlock(
    team: ScheduleTeamDto,
    home: Boolean,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    val colors = rememberGameDayTeamColors(team.color, team.altColor)
    val outer = 14.dp
    val inner = GameDayDimens.SlantCut + 6.dp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            modifier
                .gameDaySlab(
                    color = colors.slab,
                    shadeTo = colors.slabShade,
                    slant = if (home) GameDaySlant.Start else GameDaySlant.End,
                    underline = colors.accent,
                ).semantics(mergeDescendants = true) {}
                .padding(start = if (home) inner else outer, end = if (home) outer else inner),
    ) {
        val align = if (home) TextAlign.End else TextAlign.Start
        val logo: @Composable () -> Unit = {
            GameDayLogo(
                logo = team.logo,
                logoLarge = team.logoLarge,
                abbr = team.abbr,
                name = team.name,
                size = 52.dp,
                tint = colors.onSlab,
            )
        }
        if (!home) logo()
        Column(
            horizontalAlignment = if (home) Alignment.End else Alignment.Start,
            modifier = Modifier.weight(1f),
        ) {
            GameDayTeamName(
                name = team.boardName(),
                large = GameDayType.Name,
                small = GameDayType.NameSmall,
                largeMaxChars = 8,
                color = colors.onSlab,
                textAlign = align,
            )
            if (detail != null) {
                Text(
                    text = detail,
                    style = GameDayType.Detail,
                    color = colors.onSlab,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (home) logo()
    }
}

/** The big scoreboard's block for an event without two teams, such as a race. */
@Composable
internal fun GameDayEventBlock(
    title: String,
    detail: String?,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        modifier =
            modifier
                .gameDaySlab(
                    color = GameDayColors.NeutralSlab,
                    shadeTo = GameDayColors.LeagueSlab,
                    slant = GameDaySlant.End,
                    underline = GameDayColors.Steel,
                ).semantics(mergeDescendants = true) {}
                .padding(start = 18.dp, end = GameDayDimens.SlantCut + 8.dp),
    ) {
        GameDayTeamName(
            name = title,
            large = GameDayType.Name,
            small = GameDayType.Body,
            largeMaxChars = 24,
            color = GameDayColors.Text,
        )
        if (detail != null) {
            Text(
                text = detail,
                style = GameDayType.Detail,
                color = GameDayColors.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * A large button in the "watch" row: a color [tag], a small [kind] line, the [name] and a channel
 * [number]. Focused, it shows a play mark beside the number.
 */
@Composable
internal fun GameDayWatchButton(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: String? = null,
    number: String? = null,
    tag: Color = GameDayColors.Steel,
    onLongClick: (() -> Unit)? = null,
) {
    GameDayTile(
        onClick = onClick,
        onLongClick = onLongClick,
        focusedScale = 1.02f,
        modifier = modifier,
    ) { focused ->
        val ink = GameDayInk.of(focused)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().height(GameDayDimens.WatchHeight).padding(end = 12.dp),
        ) {
            Box(Modifier.width(9.dp).fillMaxHeight().background(tag))
            Column(modifier = Modifier.weight(1f)) {
                if (kind != null) {
                    Text(
                        text = kind.liveTvDisplayUppercase(),
                        style = GameDayType.Kind,
                        color = ink.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = name,
                    style = GameDayType.Body,
                    color = ink.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (number != null) {
                if (focused) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = ink.primary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = number,
                    style = GameDayType.Body,
                    color = ink.muted,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** The slanted league tag at the start of a row. */
@Composable
internal fun GameDayLeagueTag(
    code: String,
    focused: Boolean,
    modifier: Modifier = Modifier,
    width: Dp = 62.dp,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .width(width)
                .fillMaxHeight()
                .gameDaySlab(
                    color = if (focused) GameDayColors.LeagueSlabFocused else GameDayColors.LeagueSlab,
                    slant = GameDaySlant.End,
                    cut = 11.dp,
                ).padding(start = 4.dp, end = 11.dp),
    ) {
        Text(
            text = code,
            style = GameDayType.Detail,
            color = GameDayInk.of(focused).primary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** "3 CH", read out as "3 channels". Draws nothing for a game without channels. */
@Composable
internal fun GameDayChannelCount(
    count: Int,
    color: Color,
    modifier: Modifier = Modifier,
    style: TextStyle = GameDayType.Detail,
) {
    if (count <= 0) return
    val spoken = pluralStringResource(R.plurals.livetv_sports_channel_count, count, count)
    Text(
        text = stringResource(R.string.livetv_sports_channel_count_short, count),
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        modifier = modifier.semantics { contentDescription = spoken },
    )
}

/**
 * One game as a full-width row: league, both teams with scores and color underlines, status and
 * channel count. An event without two teams shows its title instead. Nothing a score would give
 * away is composed while [hideScores] is set.
 */
@Composable
internal fun GameDayGameStrip(
    game: ScheduleGameDto,
    hideScores: Boolean,
    today: LocalDate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    GameDayTile(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth()) { focused ->
        val ink = GameDayInk.of(focused)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().height(GameDayDimens.StripHeight),
        ) {
            GameDayLeagueTag(code = gameDayLeagueCode(game.league, game.leagueName), focused = focused)
            val away = game.away
            val home = game.home
            if (away != null && home != null) {
                val masked = !SportsSpoiler.shouldShowScore(game.state, hideScores)
                val awayScore = SportsSpoiler.visibleScore(away, masked)
                val homeScore = SportsSpoiler.visibleScore(home, masked)
                StripTeam(away, awayScore, gameDayTrails(awayScore, homeScore), ink)
                StripTeam(home, homeScore, gameDayTrails(homeScore, awayScore), ink)
            } else {
                Text(
                    text = game.title,
                    style = GameDayType.Body,
                    color = ink.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.width(140.dp).padding(horizontal = 10.dp),
            ) {
                if (gameDayPhase(game) == GameDayPhase.LIVE) GameDayLiveDot()
                val network = game.network?.trim()?.takeIf { it.isNotEmpty() }
                Text(
                    text = listOfNotNull(gameDayStatusText(game, hideScores, today), network).joinToString(" \u00B7 "),
                    style = GameDayType.Tool.copy(letterSpacing = GameDayType.Detail.letterSpacing),
                    color = ink.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(contentAlignment = Alignment.Center, modifier = Modifier.width(60.dp)) {
                GameDayChannelCount(count = game.channelCount, color = ink.muted)
            }
        }
    }
}

@Composable
private fun RowScope.StripTeam(
    team: ScheduleTeamDto,
    score: String?,
    trails: Boolean,
    ink: GameDayInk,
) {
    val colors = rememberGameDayTeamColors(team.color, team.altColor)
    val color = if (trails) ink.muted else ink.primary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(horizontal = 9.dp)
                .drawBehind {
                    val bar = 4.dp.toPx()
                    drawRect(colors.accent, topLeft = Offset(0f, size.height - bar), size = Size(size.width, bar))
                },
    ) {
        GameDayLogo(
            logo = team.logo,
            logoLarge = team.logoLarge,
            abbr = team.abbr,
            name = team.name,
            size = 27.dp,
            tint = color,
        )
        GameDayTeamName(
            name = team.boardName(),
            large = GameDayType.Body,
            small = GameDayType.BodySmall,
            largeMaxChars = 11,
            color = color,
            modifier = Modifier.weight(1f),
        )
        if (score != null) {
            Text(
                text = score,
                style = if (score.length <= 3) GameDayType.StripScore else GameDayType.BodySmall,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 64.dp),
            )
        }
    }
}

/**
 * One game as a small card for a grid: status and league on top, the teams below. Upcoming cards
 * carry both teams' colors along the top edge; a final is gray.
 */
@Composable
internal fun GameDayGameCard(
    game: ScheduleGameDto,
    hideScores: Boolean,
    today: LocalDate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val away = game.away
    val home = game.home
    val final = gameDayPhase(game) == GameDayPhase.FINAL
    val awayAccent = rememberGameDayTeamColors(away?.color, away?.altColor).accent
    val homeAccent = rememberGameDayTeamColors(home?.color, home?.altColor).accent
    GameDayTile(
        onClick = onClick,
        onLongClick = onLongClick,
        focusedScale = 1.02f,
        modifier = modifier.fillMaxWidth(),
    ) { focused ->
        val ink = GameDayInk.of(focused)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(GameDayDimens.CardHeight)
                    .drawBehind {
                        val bar = Size(size.width / 2, 4.dp.toPx())
                        drawRect(if (final) GameDayColors.FinalBar else awayAccent, size = bar)
                        drawRect(
                            if (final) GameDayColors.FinalBar else homeAccent,
                            topLeft = Offset(size.width / 2, 0f),
                            size = bar,
                        )
                    }.padding(start = 10.dp, end = 10.dp, top = 9.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = gameDayStatusText(game, hideScores, today).liveTvDisplayUppercase(),
                    style = GameDayType.BodySmall,
                    color = if (final) ink.muted else ink.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = gameDayLeagueCode(game.league, game.leagueName),
                    style = GameDayType.Detail,
                    color = ink.muted,
                    maxLines = 1,
                    softWrap = false,
                )
                if (!final) GameDayChannelCount(count = game.channelCount, color = ink.muted)
            }
            if (away != null && home != null) {
                CardTeams(game, away, home, hideScores, ink, awayAccent, homeAccent)
            } else {
                Text(
                    text = game.title,
                    style = GameDayType.Detail.copy(lineHeight = GameDayType.Kind.lineHeight),
                    color = ink.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CardTeams(
    game: ScheduleGameDto,
    away: ScheduleTeamDto,
    home: ScheduleTeamDto,
    hideScores: Boolean,
    ink: GameDayInk,
    awayAccent: Color,
    homeAccent: Color,
) {
    val masked = !SportsSpoiler.shouldShowScore(game.state, hideScores)
    val awayScore = SportsSpoiler.visibleScore(away, masked)
    val homeScore = SportsSpoiler.visibleScore(home, masked)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.height(30.dp),
    ) {
        if (awayScore != null && homeScore != null) {
            listOf(away to awayScore, home to homeScore).forEach { (team, score) ->
                val won = SportsSpoiler.isWinnerEmphasis(team, game.state, masked)
                Text(
                    text = "${team.boardAbbr()} $score",
                    style = GameDayType.BodySmall,
                    color = if (won) ink.primary else ink.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        } else {
            listOf(away to awayAccent, home to homeAccent).forEach { (team, accent) ->
                GameDayLogo(
                    logo = team.logo,
                    logoLarge = team.logoLarge,
                    abbr = team.abbr,
                    name = team.name,
                    size = 20.dp,
                    tint = accent,
                )
            }
            Text(
                text = stringResource(R.string.livetv_sports_matchup, away.boardAbbr(), home.boardAbbr()),
                style = GameDayType.BodySmall,
                color = ink.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
