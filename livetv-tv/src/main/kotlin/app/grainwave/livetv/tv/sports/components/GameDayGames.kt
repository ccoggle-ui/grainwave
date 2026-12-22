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
import androidx.compose.material.icons.filled.Star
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.compactName
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import java.time.LocalDate

/** The short form of a team for narrow slots: its abbreviation, else its name. */
internal fun ScheduleTeamDto.boardAbbr(): String = abbr.trim().ifEmpty { name.trim() }

private fun ScheduleTeamDto.boardName(): String = compactName.ifEmpty { abbr.trim() }

private const val BOARD_CODE_MAX = 5

/** The abbreviation, or null when there is none short enough for a card. */
private fun ScheduleTeamDto.boardCode(): String? = abbr.trim().takeIf { it.length in 1..BOARD_CODE_MAX }

private fun ScheduleTeamDto.hasLogo(): Boolean = listOf(logo, logoLarge, logoDark).any { logoModel(it) is TeamLogoModel.Remote }

/**
 * One side of the big scoreboard: the team's slab with its logo, name and [detail] line, which a
 * [followed] team starts with a star. Without a detail the star goes beside the name. The away side is
 * cut at its end and the home side at its start, so the two lean into the score.
 */
@Composable
internal fun GameDayTeamBlock(
    team: ScheduleTeamDto,
    home: Boolean,
    modifier: Modifier = Modifier,
    detail: String? = null,
    followed: Boolean = false,
) {
    val colors = rememberGameDayTeamColors(team.color, team.altColor)
    val logoStyle = rememberGameDayLogoStyle(colors.slab, team.logo ?: team.logoLarge)
    val outer = 12.dp
    // The text sits where the slant has not yet taken the whole cut.
    val inner = GameDayDimens.SlantCut - 2.dp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (logoStyle.well) 14.dp else 8.dp),
        modifier =
            modifier
                .gameDaySlab(
                    color = colors.slab,
                    shadeTo = colors.slabShade,
                    slant = if (home) GameDaySlant.Start else GameDaySlant.End,
                    underline = colors.accent,
                    well = if (logoStyle.well) BLOCK_LOGO_WELL else null,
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
                tint = logoStyle.tint,
                logoDark = team.logoDark.takeIf { logoStyle.dark },
            )
        }
        val star: @Composable () -> Unit = {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = stringResource(R.string.livetv_sports_followed_team),
                tint = colors.onSlab,
                modifier = Modifier.size(14.dp),
            )
        }
        if (!home) logo()
        Column(
            horizontalAlignment = if (home) Alignment.End else Alignment.Start,
            modifier = Modifier.weight(1f),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (followed && detail == null) star()
                GameDayTeamName(
                    name = team.boardName(),
                    large = GameDayType.Name,
                    small = GameDayType.NameSmall,
                    largeMaxChars = NAME_MAX_CHARS,
                    color = colors.onSlab,
                    textAlign = align,
                    fit = true,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            if (detail != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    if (followed) star()
                    GameDayFitText(text = detail, style = GameDayType.Detail, color = colors.onSlab)
                }
            }
        }
        if (home) logo()
    }
}

private val BLOCK_LOGO_WELL: Dp = 80.dp

/** Longest name that stays on one line; a longer one is a full name, which breaks into two. */
internal const val NAME_MAX_CHARS: Int = 14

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
 * [number]. Focused, it shows a play mark beside the number. A name longer than [oneLineMaxChars] takes
 * two lines and keeps its end, which is what tells two feeds of one game apart.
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
    oneLineMaxChars: Int = if (number == null) WATCH_NAME_MAX_CHARS else WATCH_NAME_MAX_CHARS_WITH_NUMBER,
) {
    GameDayTile(
        onClick = onClick,
        onLongClick = onLongClick,
        focusedScale = 1.02f,
        modifier = modifier,
    ) { focused ->
        val ink = GameDayInk.of(focused)
        val label = gameDayChannelName(name)
        val oneLine = label.length <= oneLineMaxChars
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().height(GameDayDimens.WatchHeight).padding(end = 10.dp),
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
                GameDayFitText(
                    text = if (oneLine) label else gameDayNameLines(label),
                    spoken = name,
                    style = if (oneLine) GameDayType.Body else GameDayType.BodySmall,
                    color = ink.primary,
                    maxLines = if (oneLine) 1 else 2,
                )
            }
            if (number != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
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
}

private const val WATCH_NAME_MAX_CHARS = 22
private const val WATCH_NAME_MAX_CHARS_WITH_NUMBER = 14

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
 * channel count. The network joins the status only when both fit whole. An event without two teams
 * shows its title instead. Nothing a score would give away is composed while [hideScores] is set.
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
                StripTeam(away, awayScore, gameDayTrails(awayScore, homeScore), focused)
                StripTeam(home, homeScore, gameDayTrails(homeScore, awayScore), focused)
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
                modifier = Modifier.width(144.dp).padding(start = 10.dp, end = 4.dp),
            ) {
                if (gameDayPhase(game) == GameDayPhase.LIVE) GameDayTileLiveDot(focused)
                val network = game.network?.trim()?.takeIf { it.isNotEmpty() }
                GameDayPriorityRow(spacing = 4.dp, modifier = Modifier.weight(1f)) {
                    GameDayFitText(
                        text = gameDayStatusText(game, hideScores, today),
                        style = GameDayType.BodySmall,
                        color = ink.primary,
                    )
                    if (network != null) {
                        Text(
                            text = "\u00B7 $network",
                            style = GameDayType.Detail,
                            color = ink.muted,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            // Ends as far from the edge as the league code starts.
            Box(contentAlignment = Alignment.CenterEnd, modifier = Modifier.width(58.dp).padding(end = 15.dp)) {
                GameDayChannelCount(count = game.channelCount, color = ink.muted, modifier = Modifier.gameDayShrinkToFit())
            }
        }
    }
}

@Composable
private fun RowScope.StripTeam(
    team: ScheduleTeamDto,
    score: String?,
    trails: Boolean,
    focused: Boolean,
) {
    val colors = rememberGameDayTeamColors(team.color, team.altColor)
    val ink = GameDayInk.of(focused)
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
            logoDark = team.logoDark.takeUnless { focused },
        )
        GameDayTeamName(
            name = team.boardName(),
            large = GameDayType.Body,
            small = GameDayType.BodySmall,
            largeMaxChars = NAME_MAX_CHARS,
            color = color,
            fit = true,
            modifier = Modifier.weight(1f),
        )
        if (score != null) {
            Text(
                text = score,
                style = if (score.length <= 3) GameDayType.StripScore else GameDayType.BodySmall,
                color = color,
                maxLines = 1,
                modifier = Modifier.padding(start = 4.dp).widthIn(max = 64.dp).gameDayShrinkToFit(),
            )
        }
    }
}

/**
 * One game as a small card for a grid: status, league and channel count on top, the teams below. The
 * count and then the league give way to the status. Upcoming cards carry both teams' colors along the
 * top edge, steel for a team without one; a final is gray.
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

    fun barColor(accent: Color): Color =
        when {
            final -> GameDayColors.FinalBar
            accent == GameDayColors.NeutralSlab -> GameDayColors.Steel
            else -> accent
        }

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
                        drawRect(barColor(awayAccent), size = bar)
                        drawRect(
                            barColor(homeAccent),
                            topLeft = Offset(size.width / 2, 0f),
                            size = bar,
                        )
                    }.padding(start = 9.dp, end = 9.dp, top = 9.dp),
        ) {
            GameDayPriorityRow(spacing = 6.dp, pushEnd = true, modifier = Modifier.fillMaxWidth()) {
                val status = gameDayStatusText(game, hideScores, today)
                GameDayFitText(
                    text = (if (final) gameDayFinalLabel(status) else status).liveTvDisplayUppercase(),
                    spoken = status.liveTvDisplayUppercase(),
                    style = GameDayType.BodySmall,
                    color = if (final) ink.muted else ink.primary,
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
            if (away != null && home != null && listOf(away, home).all { it.boardName().isNotEmpty() }) {
                CardTeams(game, away, home, hideScores, focused)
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
    focused: Boolean,
) {
    val ink = GameDayInk.of(focused)
    val masked = !SportsSpoiler.shouldShowScore(game.state, hideScores)
    val awayScore = SportsSpoiler.visibleScore(away, masked)
    val homeScore = SportsSpoiler.visibleScore(home, masked)
    val awayCode = away.boardCode()
    val homeCode = home.boardCode()

    fun scoreColor(team: ScheduleTeamDto): Color =
        if (SportsSpoiler.isWinnerEmphasis(team, game.state, masked)) ink.primary else ink.muted

    val hasScores = awayScore != null && homeScore != null
    val longScore = maxOf(awayScore?.length ?: 0, homeScore?.length ?: 0) > CARD_SCORE_MAX_CHARS
    if (awayCode == null || homeCode == null || (hasScores && longScore)) {
        CardTeamLine(away, awayScore, if (hasScores) scoreColor(away) else ink.primary)
        CardTeamLine(home, homeScore, if (hasScores) scoreColor(home) else ink.primary)
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.height(30.dp),
    ) {
        if (hasScores) {
            val awayColor = scoreColor(away)
            val homeColor = scoreColor(home)
            Text(
                text =
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = awayColor)) { append("$awayCode $awayScore") }
                        append("  ")
                        withStyle(SpanStyle(color = homeColor)) { append("$homeCode $homeScore") }
                    },
                style = GameDayType.BodySmall,
                maxLines = 1,
                modifier = Modifier.gameDayShrinkToFit(),
            )
        } else {
            listOf(away, home).filter { it.hasLogo() }.forEach { team ->
                GameDayLogo(
                    logo = team.logo,
                    logoLarge = team.logoLarge,
                    abbr = team.abbr,
                    name = team.name,
                    size = 20.dp,
                    tint = ink.primary,
                    logoDark = team.logoDark.takeUnless { focused },
                )
            }
            GameDayFitText(
                text = stringResource(R.string.livetv_sports_matchup, awayCode, homeCode),
                style = GameDayType.BodySmall,
                color = ink.primary,
            )
        }
    }
}

private const val CARD_SCORE_MAX_CHARS = 3

/** One team of a card on its own line, for a team without an abbreviation or a score too long to share one. */
@Composable
private fun CardTeamLine(
    team: ScheduleTeamDto,
    score: String?,
    color: Color,
) {
    val style = GameDayType.Detail.copy(lineHeight = GameDayType.Kind.lineHeight)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = team.boardCode() ?: team.boardName(),
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (score != null) {
            Text(text = score, style = style, color = color, maxLines = 1, softWrap = false)
        }
    }
}
