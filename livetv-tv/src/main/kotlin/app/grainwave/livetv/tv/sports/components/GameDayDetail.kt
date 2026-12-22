// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports.components

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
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

private val SCORE_WIDTH: Dp = 92.dp
private val CENTER_WIDTH: Dp = 150.dp
private const val DISABLED_ALPHA = 0.5f

/**
 * One game as a full-width scoreboard: both teams, their scores and the clock or start time, with
 * [info] in a line below. [action] sits under the clock. Nothing a score would give away is composed
 * while [hideScores] is set.
 */
@Composable
internal fun GameDayScoreboard(
    game: ScheduleGameDto,
    hideScores: Boolean,
    today: LocalDate,
    isFollowed: (ScheduleTeamDto) -> Boolean,
    modifier: Modifier = Modifier,
    info: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(modifier = modifier.fillMaxWidth().background(GameDayColors.Well)) {
        Row(modifier = Modifier.fillMaxWidth().height(GameDayDimens.FeaturedHeight)) {
            val away = game.away
            val home = game.home
            if (away != null && home != null) {
                val masked = !SportsSpoiler.shouldShowScore(game.state, hideScores)
                val awayScore = SportsSpoiler.visibleScore(away, masked)
                val homeScore = SportsSpoiler.visibleScore(home, masked)
                val hasScores = awayScore != null || homeScore != null
                GameDayTeamBlock(
                    team = away,
                    home = false,
                    detail = SportsSpoiler.visibleRecord(away, hideScores),
                    followed = isFollowed(away),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                if (hasScores) BoardScore(away, awayScore, trails = gameDayTrails(awayScore, homeScore))
                BoardCenter(
                    game = game,
                    hideScores = hideScores,
                    today = today,
                    action = action,
                    modifier = Modifier.width(if (hasScores) CENTER_WIDTH else CENTER_WIDTH + SCORE_WIDTH * 2),
                )
                if (hasScores) BoardScore(home, homeScore, trails = gameDayTrails(homeScore, awayScore))
                GameDayTeamBlock(
                    team = home,
                    home = true,
                    detail = SportsSpoiler.visibleRecord(home, hideScores),
                    followed = isFollowed(home),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            } else {
                GameDayEventBlock(title = game.title, detail = null, modifier = Modifier.weight(1f).fillMaxHeight())
                BoardCenter(game, hideScores, today, action, Modifier.width(CENTER_WIDTH + SCORE_WIDTH))
            }
        }
        if (info != null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 14.dp)) {
                GameDayFitText(text = info, style = GameDayType.Detail, color = GameDayColors.TextMuted)
            }
        }
    }
}

@Composable
private fun BoardScore(
    team: ScheduleTeamDto,
    score: String?,
    trails: Boolean,
) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.width(SCORE_WIDTH).fillMaxHeight().padding(horizontal = 4.dp)) {
        if (score != null) {
            val spoken = "${team.compactName.ifEmpty { team.abbr }} $score"
            GameDayFitText(
                text = score,
                style =
                    when {
                        score.length <= 2 -> GameDayType.Score
                        score.length == 3 -> GameDayType.ScoreSmall
                        else -> GameDayType.ScoreTiny
                    },
                color = if (trails) GameDayColors.TextMuted else GameDayColors.Text,
                modifier = Modifier.semantics { contentDescription = spoken },
            )
        }
    }
}

@Composable
private fun BoardCenter(
    game: ScheduleGameDto,
    hideScores: Boolean,
    today: LocalDate,
    action: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val live = gameDayPhase(game) == GameDayPhase.LIVE
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        modifier = modifier.fillMaxHeight().padding(horizontal = 4.dp),
    ) {
        if (live) GameDayLiveBadge()
        if (SportsSpoiler.isScoreHidden(game.state, hideScores)) {
            if (!live) CenterLine(gameDayStatusText(game, hideScores, today))
            CenterLine(stringResource(R.string.livetv_sports_scores_hidden))
        } else if (live) {
            val detail = gameDayLiveDetail(game.detail)
            (detail?.clock ?: detail?.period)?.let { CenterClock(it) }
            detail?.period?.takeIf { detail.clock != null }?.let { CenterLine(it) }
        } else {
            CenterClock(gameDayStatusText(game, hideScores, today))
        }
        action?.invoke()
    }
}

@Composable
private fun CenterClock(text: String) {
    GameDayFitText(
        text = text,
        style = if (text.length <= 12) GameDayType.Clock else GameDayType.Body,
        color = GameDayColors.Text,
    )
}

@Composable
private fun CenterLine(text: String) {
    GameDayFitText(
        text = text.liveTvDisplayUppercase(),
        spoken = text,
        style = GameDayType.Kind,
        color = GameDayColors.TextMuted,
    )
}

/**
 * One channel of a grid, drawn like [GameDayWatchButton]. Of its [notes] the first always shows, and
 * the others only while they fit whole; [spoken] says them all. Without [onClick] it is dimmed and
 * takes no focus.
 */
@Composable
internal fun GameDayChannelTile(
    name: String,
    number: String?,
    notes: List<String>,
    tag: Color,
    spoken: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (onClick == null) {
        Box(
            modifier =
                modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        contentDescription = spoken
                        disabled()
                    }.background(GameDayColors.Tile)
                    .alpha(DISABLED_ALPHA),
        ) {
            ChannelTileBody(name, number, notes, tag, focused = false)
        }
        return
    }
    GameDayTile(
        onClick = onClick,
        focusedScale = 1.02f,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = spoken },
    ) { focused ->
        ChannelTileBody(name, number, notes, tag, focused)
    }
}

@Composable
private fun ChannelTileBody(
    name: String,
    number: String?,
    notes: List<String>,
    tag: Color,
    focused: Boolean,
) {
    val ink = GameDayInk.of(focused)
    val label = remember(name) { gameDayChannelName(name) }
    val oneLine = label.length <= if (number == null) NAME_MAX_CHARS_ALONE else NAME_MAX_CHARS_WITH_NUMBER
    val lines = remember(label, oneLine) { if (oneLine) label else gameDayNameLines(label) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().height(GameDayDimens.WatchHeight).padding(end = 10.dp),
    ) {
        Box(Modifier.width(9.dp).fillMaxHeight().background(tag))
        Column(modifier = Modifier.weight(1f)) {
            GameDayPriorityRow(spacing = 4.dp) {
                notes.forEachIndexed { index, note ->
                    GameDayFitText(
                        text = (if (index == 0) note else "\u00B7 $note").liveTvDisplayUppercase(),
                        style = GameDayType.Kind,
                        color = ink.muted,
                    )
                }
            }
            GameDayFitText(
                text = lines,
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
                if (focused) TileIcon(Icons.Filled.PlayArrow, ink.primary, 16.dp)
                Text(text = number, style = GameDayType.Body, color = ink.muted, maxLines = 1, softWrap = false)
            }
        }
    }
}

private const val NAME_MAX_CHARS_ALONE = 22
private const val NAME_MAX_CHARS_WITH_NUMBER = 14

@Composable
private fun TileIcon(
    icon: ImageVector,
    tint: Color,
    size: Dp,
) {
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(size))
}

/** Reads a follow button as a switch named after the team, whatever its short label says. */
@Composable
internal fun Modifier.gameDayFollowSemantics(
    team: ScheduleTeamDto,
    followed: Boolean,
): Modifier {
    val spoken = stringResource(R.string.livetv_sports_follow_team, team.name.trim().ifEmpty { team.abbr.trim() })
    val spokenState =
        stringResource(if (followed) R.string.livetv_team_following else R.string.livetv_team_not_following)
    return semantics {
        role = Role.Switch
        toggleableState = ToggleableState(followed)
        contentDescription = spoken
        stateDescription = spokenState
    }
}

/** A compact follow button for one team of a game: "Follow NE". */
@Composable
internal fun GameDayFollowChip(
    team: ScheduleTeamDto,
    followed: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val code = team.abbr.trim().takeIf { it.length in 1..CODE_MAX_CHARS } ?: team.compactName
    GameDayTile(
        onClick = onToggle,
        container = GameDayColors.LeagueSlab,
        modifier = modifier.gameDayFollowSemantics(team, followed),
    ) { focused ->
        val ink = GameDayInk.of(focused).primary
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.height(26.dp).widthIn(max = 180.dp).padding(horizontal = 10.dp),
        ) {
            TileIcon(followIcon(followed), ink, 15.dp)
            GameDayFitText(
                text =
                    stringResource(
                        if (followed) R.string.livetv_game_following else R.string.livetv_game_action_follow,
                        code,
                    ).liveTvDisplayUppercase(),
                style = GameDayType.Tool,
                color = ink,
            )
        }
    }
}

private const val CODE_MAX_CHARS = 5

internal fun followIcon(followed: Boolean): ImageVector = if (followed) Icons.Filled.Star else Icons.Outlined.StarBorder

/** One line of a menu. Without [onClick] it is dimmed and takes no focus. */
@Composable
internal fun GameDayMenuRow(
    label: String,
    icon: ImageVector,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (onClick == null) {
        Box(modifier.fillMaxWidth().semantics(mergeDescendants = true) { disabled() }.alpha(DISABLED_ALPHA)) {
            MenuRowBody(label, icon, GameDayColors.Text)
        }
        return
    }
    GameDayTile(onClick = onClick, modifier = modifier.fillMaxWidth()) { focused ->
        MenuRowBody(label, icon, GameDayInk.of(focused).primary)
    }
}

@Composable
private fun MenuRowBody(
    label: String,
    icon: ImageVector,
    ink: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        modifier = Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 11.dp),
    ) {
        TileIcon(icon, ink, 18.dp)
        GameDayFitText(
            text = label.liveTvDisplayUppercase(),
            spoken = label,
            style = GameDayType.Tool,
            color = ink,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * A block of text that takes focus only so that a remote can scroll to it, and so is no button. It
 * turns white with a ring like [GameDayTile]; [spoken] is read out for the whole block.
 */
@Composable
internal fun GameDayInfoTile(
    spoken: String,
    modifier: Modifier = Modifier,
    content: @Composable (GameDayInk) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { contentDescription = spoken }
                .drawBehind {
                    drawRect(if (focused) GameDayColors.Focus else GameDayColors.Tile)
                    if (focused) {
                        val width = GameDayDimens.FocusRingWidth.toPx()
                        val reach = GameDayDimens.FocusRingGap.toPx() + width / 2
                        drawRect(
                            color = GameDayColors.Focus,
                            topLeft = Offset(-reach, -reach),
                            size = Size(size.width + 2 * reach, size.height + 2 * reach),
                            style = Stroke(width),
                        )
                    }
                }.onFocusChanged { focused = it.isFocused }
                .focusable(),
    ) {
        content(GameDayInk.of(focused))
    }
}

/** The first line of a board screen: its Back button, then what [content] adds, over a rule. */
@Composable
internal fun GameDayTopBar(
    onBack: () -> Unit,
    backModifier: Modifier,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit = {},
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier =
            modifier
                .fillMaxWidth()
                // Room for the focus ring of a button at the top of the screen.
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
        GameDayAction(
            label = stringResource(R.string.livetv_game_back),
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            container = Color.Transparent,
            onClick = onBack,
            modifier = backModifier,
        )
        content()
    }
}

/** Both teams of a game as two stacked slabs, or its title when it has none. Read out as the title. */
@Composable
internal fun GameDayMatchup(
    game: ScheduleGameDto,
    modifier: Modifier = Modifier,
) {
    val teams = listOfNotNull(game.away, game.home)
    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier =
            modifier.fillMaxWidth().clearAndSetSemantics {
                contentDescription = game.title
                heading()
            },
    ) {
        if (teams.size < 2) {
            GameDayTeamName(
                name = game.title,
                large = GameDayType.Name,
                small = GameDayType.Body,
                largeMaxChars = NAME_MAX_CHARS,
                color = GameDayColors.Text,
                fit = true,
            )
        } else {
            teams.forEach { MatchupTeam(it) }
        }
    }
}

@Composable
private fun MatchupTeam(team: ScheduleTeamDto) {
    val colors = rememberGameDayTeamColors(team.color, team.altColor)
    val logoStyle = rememberGameDayLogoStyle(colors.slab, team.logo ?: team.logoLarge)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .height(GameDayDimens.RowHeight)
                .gameDaySlab(
                    color = colors.slab,
                    shadeTo = colors.slabShade,
                    slant = GameDaySlant.End,
                    cut = 11.dp,
                    underline = colors.accent,
                    underlineHeight = 3.dp,
                    well = if (logoStyle.well) 42.dp else null,
                ).padding(start = 8.dp, end = 18.dp, bottom = 3.dp),
    ) {
        GameDayLogo(
            logo = team.logo,
            logoLarge = team.logoLarge,
            abbr = team.abbr,
            name = team.name,
            size = 25.dp,
            tint = logoStyle.tint,
            logoDark = team.logoDark.takeIf { logoStyle.dark },
        )
        GameDayFitText(
            text = team.compactName.ifEmpty { team.abbr.trim() }.liveTvDisplayUppercase(),
            style = GameDayType.Body,
            color = colors.onSlab,
            modifier = Modifier.weight(1f),
        )
    }
}
