// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.compactName
import app.grainwave.livetv.sports.sportsLeagueCode
import java.util.Date
import java.util.Locale

/** True while ESPN tracks [game] in progress, so it carries the LIVE badge, clock and score. */
internal fun isSportsGameLive(game: ScheduleGameDto): Boolean =
    SportsContract.normalizeGameState(game.state) == SportsContract.STATE_IN

/**
 * True when [game] is an untracked event (`STATE_UNKNOWN`) that has started at [nowMs] and is on
 * air. Matches core's `isInProgress` without counting `pre` or `post` games whose programmes air.
 */
internal fun isSportsGameOnAir(
    game: ScheduleGameDto,
    nowMs: Long = System.currentTimeMillis(),
): Boolean =
    SportsContract.normalizeGameState(game.state) == SportsContract.STATE_UNKNOWN &&
        game.onNow &&
        (parseGuideInstantMs(game.startUtc) ?: Long.MAX_VALUE) <= nowMs

/** True while [game] is in progress at [nowMs]: ESPN-tracked live, or an untracked event on air. */
internal fun isSportsGameInProgress(
    game: ScheduleGameDto,
    nowMs: Long = System.currentTimeMillis(),
): Boolean = isSportsGameLive(game) || isSportsGameOnAir(game, nowMs)

/** True when a reminder makes sense for [game]: scheduled (`pre`), or untracked and not yet on air. */
internal fun canRemindSportsGame(
    game: ScheduleGameDto,
    nowMs: Long = System.currentTimeMillis(),
): Boolean =
    when (SportsContract.normalizeGameState(game.state)) {
        SportsContract.STATE_PRE -> true
        SportsContract.STATE_UNKNOWN -> !isSportsGameOnAir(game, nowMs)
        else -> false
    }

/** The team's name, or its abbreviation when it has none. */
internal fun sportsTeamName(team: ScheduleTeamDto): String = team.name.trim().ifEmpty { team.abbr.trim() }

/** The team's short name for the screen; a screen reader gets [sportsTeamName]. */
internal fun sportsTeamShortName(team: ScheduleTeamDto): String = team.compactName.ifEmpty { team.abbr.trim() }

/** The team's abbreviation, or its short name when it has none. */
internal fun sportsTeamCode(team: ScheduleTeamDto): String = team.abbr.trim().ifEmpty { team.compactName }

internal fun sportsLeagueLabel(game: ScheduleGameDto): String =
    game.leagueName.trim().ifEmpty { game.league.uppercase(Locale.ROOT) }

/** The league as a few letters for the screen; a screen reader gets [sportsLeagueLabel]. */
internal fun sportsLeagueShortLabel(game: ScheduleGameDto): String = sportsLeagueCode(game.league, game.leagueName)

/** The score [team] may show in [game], or null when it has none or it is hidden. */
internal fun sportsShownScore(
    game: ScheduleGameDto,
    team: ScheduleTeamDto?,
    hideScores: Boolean,
): String? =
    if (SportsSpoiler.shouldShowScore(game.state, hideScores)) SportsSpoiler.visibleScore(team, hideScores) else null

/** True when [team] lost, or is behind in a live game. Never true while scores are hidden. */
internal fun isSportsTeamBehind(
    game: ScheduleGameDto,
    team: ScheduleTeamDto?,
    hideScores: Boolean,
): Boolean {
    val own = sportsShownScore(game, team, hideScores) ?: return false
    if (!isSportsGameLive(game)) return team?.winner == false
    val other = sportsShownScore(game, if (team == game.home) game.away else game.home, hideScores)
    return (own.toIntOrNull() ?: return false) < (other?.toIntOrNull() ?: return false)
}

/** A live game's clock and period, or null when it is not live, scores are hidden or it has none. */
internal fun sportsLiveDetail(
    game: ScheduleGameDto,
    hideScores: Boolean,
): String? {
    if (hideScores || !isSportsGameLive(game)) return null
    return game.detail?.trim()?.takeIf { it.isNotEmpty() && !it.equals("live", ignoreCase = true) }
}

/** A live detail split for drawing: [clock] large and [period] small. Either may be missing. */
internal data class SportsClock(
    val clock: String?,
    val period: String?,
)

private val CLOCK = Regex("""\d{1,2}:\d{2}(\.\d+)?|\d{1,2}\.\d+""")

/**
 * Splits `"4:12 - 4th"`, `"Q4 4:12"` or, in the last minute, `"0.1 - 2nd"`; a detail without a clock
 * (`"Halftime"`) is all period.
 */
internal fun splitSportsClock(detail: String): SportsClock {
    val match = CLOCK.find(detail) ?: return SportsClock(clock = null, period = detail.trim())
    val period = detail.removeRange(match.range).trim(' ', '-', '\u2013', '\u00B7', ',')
    return SportsClock(clock = match.value, period = period.ifEmpty { null })
}

private const val DEFAULT_ON_NOW = "On now"

/**
 * The status text of [game]: [onNow] for an untracked event on air, otherwise
 * [SportsSpoiler.statusLabel].
 */
internal fun sportsStatusLabel(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    start: String?,
    onNow: String = DEFAULT_ON_NOW,
    nowMs: Long = System.currentTimeMillis(),
): String =
    if (isSportsGameOnAir(game, nowMs)) {
        onNow
    } else {
        SportsSpoiler.statusLabel(labels, game.state, game.detail, hideScores, start)
    }

/** The one-word or one-time status of a tile: LIVE or its clock, On now, FINAL, or the start [time]. */
internal fun sportsTileStatus(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    time: String?,
    onNow: String = DEFAULT_ON_NOW,
    nowMs: Long = System.currentTimeMillis(),
): String =
    if (isSportsGameLive(game)) {
        sportsLiveDetail(game, hideScores) ?: labels.live
    } else {
        sportsStatusLabel(game, hideScores, labels, time, onNow, nowMs)
    }

/**
 * What a screen reader says for [game]: league, teams, then status. Scores and the clock are in it
 * only when [hideScores] lets them on screen. [matchup] joins the away and the home name.
 */
internal fun describeSportsGame(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    start: String?,
    onNow: String = DEFAULT_ON_NOW,
    nowMs: Long = System.currentTimeMillis(),
    matchup: (away: String, home: String) -> String,
): String {
    val away = game.away
    val home = game.home
    val teams =
        if (away == null || home == null) {
            game.title
        } else {
            val awayScore = sportsShownScore(game, away, hideScores)
            val homeScore = sportsShownScore(game, home, hideScores)
            if (awayScore != null && homeScore != null) {
                "${sportsTeamName(away)} $awayScore, ${sportsTeamName(home)} $homeScore"
            } else {
                matchup(sportsTeamName(away), sportsTeamName(home))
            }
        }
    val status = sportsStatusLabel(game, hideScores, labels, start, onNow, nowMs)
    return listOf(sportsLeagueLabel(game), teams, status).filter { it.isNotBlank() }.joinToString(", ")
}

/** [describeSportsGame] with the phone's words and the device's time format. */
@Composable
internal fun sportsGameDescription(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    nowMs: Long = System.currentTimeMillis(),
): String {
    val start = rememberSportsStartFormatter()(game.startUtc)
    val onNow = stringResource(R.string.livetv_phone_game_on_now)
    val matchup = stringResource(R.string.livetv_phone_sports_matchup)
    return describeSportsGame(game, hideScores, labels, start, onNow, nowMs) { away, home ->
        matchup.format(away, home)
    }
}

/**
 * The game as one line without scores: "away at home", or its own title when it has no two teams.
 * [short] is for the screen and takes the teams' short names.
 */
@Composable
internal fun sportsMatchupTitle(
    game: ScheduleGameDto,
    short: Boolean = false,
): String {
    val away = game.away ?: return game.title
    val home = game.home ?: return game.title
    val name = if (short) ::sportsTeamShortName else ::sportsTeamName
    return stringResource(R.string.livetv_phone_sports_matchup, name(away), name(home))
}

/** The names of a scoreboard's two slabs, both broken for the same number of [lines]. */
internal data class SportsSlabNames(
    val away: String,
    val home: String,
    val lines: Int,
)

/**
 * One line for both names while neither is longer than [lineLength], else two where there is a space to
 * break at. The break is part of the text, so it stays in place when the scores come and go.
 */
internal fun sportsSlabNames(
    away: String,
    home: String,
    lineLength: Int,
): SportsSlabNames {
    if (maxOf(away.length, home.length) <= lineLength) return SportsSlabNames(away, home, lines = 1)
    val broken = listOf(away, home).map(::splitSportsName)
    return SportsSlabNames(broken[0], broken[1], lines = if (broken.any { '\n' in it }) 2 else 1)
}

/** Breaks [name] where its longer half is shortest, as late as possible, if it has a space to break at. */
private fun splitSportsName(name: String): String {
    val at = name.indices.reversed().filter { name[it] == ' ' }.minByOrNull { maxOf(it, name.length - it - 1) } ?: return name
    return name.replaceRange(at, at + 1, "\n")
}

/** Remembers a formatter for the time of day alone, for games that are known to be today. */
@Composable
internal fun rememberSportsTimeFormatter(): (String?) -> String? {
    val context = LocalContext.current
    return remember(context) {
        val format = android.text.format.DateFormat.getTimeFormat(context)
        val formatter: (String?) -> String? = { utc -> utc?.let(::parseGuideInstantMs)?.let { format.format(Date(it)) } }
        formatter
    }
}

/** The colour of [team]'s half of the stripe on a card of [game]: grey once the game is over or called off. */
@Composable
internal fun sportsStripeColor(
    game: ScheduleGameDto,
    team: ScheduleTeamDto?,
): Color =
    when (SportsContract.normalizeGameState(game.state)) {
        SportsContract.STATE_POST, SportsContract.STATE_POSTPONED, SportsContract.STATE_CANCELED -> SportsBoardColors.Neutral
        else -> rememberSportsTeamPaint(team).slab
    }

/** A stripe in both teams' colours along the top edge; see [sportsStripeColor]. */
internal fun Modifier.sportsTeamStripe(
    away: Color,
    home: Color,
): Modifier =
    drawBehind {
        val height = 4.dp.toPx()
        val half = Size(size.width / 2, height)
        val ltr = layoutDirection == LayoutDirection.Ltr
        drawRect(if (ltr) away else home, topLeft = Offset.Zero, size = half)
        drawRect(if (ltr) home else away, topLeft = Offset(size.width / 2, 0f), size = half)
    }

/**
 * A team as a solid block on its [paint]'s ground: logo, name and an optional [detail] line such as the
 * record. The inner edge leans; [mirrored] turns the block around for the home side of a scoreboard.
 * With [fixedLines] the name comes broken into lines, which shrink rather than wrap once more, and the
 * block is as tall as that many lines.
 */
@Composable
internal fun SportsTeamSlab(
    name: String,
    abbr: String,
    logo: String?,
    logoLarge: String?,
    paint: SportsTeamPaint,
    modifier: Modifier = Modifier,
    detail: String? = null,
    mirrored: Boolean = false,
    logoSize: Dp = 48.dp,
    fixedLines: Int? = null,
    logoDark: String? = null,
) {
    val shape = SportsSlantShape(slantStart = mirrored, slantEnd = !mirrored)
    val logoView: @Composable () -> Unit = {
        SportsBoardLogo(
            logo = logo,
            logoLarge = logoLarge,
            abbr = abbr,
            name = name,
            size = logoSize,
            logoDark = logoDark,
            ground = paint.ground,
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .sportsTeamGround(paint, shape)
            .heightIn(min = 64.dp)
            .padding(
                start = if (mirrored) SportsBoardDimens.Slant + 8.dp else 12.dp,
                end = if (mirrored) 12.dp else SportsBoardDimens.Slant + 8.dp,
                top = 8.dp,
                bottom = 8.dp,
            ),
    ) {
        if (!mirrored) logoView()
        Column(
            horizontalAlignment = if (mirrored) Alignment.End else Alignment.Start,
            modifier = Modifier.weight(1f),
        ) {
            val lineHeight = with(LocalDensity.current) { SportsBoardType.Team.lineHeight.toDp() }
            SportsFitText(
                text = name.boardCaps(),
                style = SportsBoardType.Team.copy(textAlign = if (mirrored) TextAlign.End else TextAlign.Start),
                color = paint.onGround,
                // Two more than planned: a line too long even when shrunk wraps instead of being cut.
                maxLines = if (fixedLines == null) sportsBoardNameLines() else fixedLines + 2,
                lineScaleMin = if (fixedLines == null) 1f else 0f,
                modifier = if (fixedLines == null) {
                    Modifier
                } else {
                    Modifier.heightIn(min = lineHeight * fixedLines).wrapContentHeight()
                },
            )
            if (detail != null) {
                Text(text = detail, style = SportsBoardType.Body, color = paint.onGround)
            }
        }
        if (mirrored) logoView()
    }
}

/** A team on one line: logo, short name, score at the end, and its colour as an underline. */
@Composable
internal fun SportsTeamStrip(
    team: ScheduleTeamDto,
    score: String?,
    behind: Boolean,
    modifier: Modifier = Modifier,
    short: Boolean = false,
    logoSize: Dp = 28.dp,
    underline: Boolean = true,
) {
    val accent = rememberSportsTeamPaint(team).slab
    val color = if (behind) SportsBoardColors.TextMuted else SportsBoardColors.Text
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .drawBehind {
                if (underline) {
                    val height = SportsBoardDimens.Underline.toPx()
                    drawRect(accent, topLeft = Offset(0f, size.height - height), size = Size(size.width, height))
                }
            }
            .padding(top = 4.dp, bottom = if (underline) 7.dp else 4.dp),
    ) {
        SportsBoardLogo(
            logo = team.logo,
            logoLarge = team.logoLarge,
            abbr = team.abbr,
            name = team.name,
            size = logoSize,
            logoDark = team.logoDark,
        )
        SportsFitText(
            text = (if (short) sportsTeamCode(team) else sportsTeamShortName(team)).boardCaps(),
            style = SportsBoardType.Title,
            color = color,
            maxLines = sportsBoardNameLines(),
            lineScaleMin = 0.85f,
            modifier = Modifier.weight(1f),
        )
        if (score != null) {
            Text(text = score, style = SportsBoardType.Team, color = color, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * Says that scores are hidden, with a button to reveal them at the end of the line. When both do not fit
 * on one line, the button moves below and takes the full width.
 */
@Composable
internal fun SportsHiddenScoresRow(
    onReveal: () -> Unit,
    revealTag: String,
) {
    Layout(
        content = {
            Text(
                text = stringResource(R.string.livetv_phone_sports_scores_hidden),
                style = SportsBoardType.Body,
                color = SportsBoardColors.TextMuted,
                modifier = Modifier.padding(end = 12.dp),
            )
            SportsBoardButton(
                label = stringResource(R.string.livetv_phone_game_action_reveal),
                icon = Icons.Outlined.Visibility,
                onClick = onReveal,
                modifier = Modifier.testTag(revealTag),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { (label, button), constraints ->
        val needed = label.maxIntrinsicWidth(Constraints.Infinity) + button.maxIntrinsicWidth(Constraints.Infinity)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else needed
        val stacked = needed > width
        val loose = Constraints(maxWidth = width)
        val text = label.measure(loose)
        val reveal = button.measure(if (stacked) Constraints.fixedWidth(width) else loose)
        if (stacked) {
            val top = text.height + 4.dp.roundToPx()
            layout(width, top + reveal.height) {
                text.placeRelative(0, 0)
                reveal.placeRelative(0, top)
            }
        } else {
            val height = maxOf(text.height, reveal.height)
            layout(width, height) {
                text.placeRelative(0, (height - text.height) / 2)
                reveal.placeRelative(width - reveal.width, (height - reveal.height) / 2)
            }
        }
    }
}

/**
 * A game as a small card for a grid: status and league, both teams, and where an unfinished game is
 * on. [showDay] puts the weekday before the start time, for lists that span days.
 */
@Composable
internal fun SportsGameTile(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDay: Boolean = false,
) {
    val away = game.away
    val home = game.home
    val nowMs = System.currentTimeMillis()
    val finished = SportsContract.normalizeGameState(game.state) == SportsContract.STATE_POST
    val formatTime = if (showDay) rememberSportsStartFormatter() else rememberSportsTimeFormatter()
    val onNow = stringResource(R.string.livetv_phone_game_on_now)
    val airing = if (finished) null else sportsAiringLabel(game)
    val spokenAiring = if (finished) null else sportsAiringLabel(game, spoken = true)
    val description = listOfNotNull(sportsGameDescription(game, hideScores, labels, nowMs), spokenAiring).joinToString(", ")
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .background(SportsBoardColors.Card)
            .sportsTeamStripe(sportsStripeColor(game, away), sportsStripeColor(game, home))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.livetv_phone_sports_action_details),
                onClick = onClick,
            )
            .semantics { contentDescription = description }
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isSportsGameInProgress(game, nowMs)) SportsLivePulse()
            SportsFitText(
                text = sportsTileStatus(game, hideScores, labels, formatTime(game.startUtc), onNow, nowMs).boardCaps(),
                style = SportsBoardType.Body,
                color = SportsBoardColors.Text,
                maxLines = 3,
                lineScaleMin = 0f,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = sportsLeagueShortLabel(game).boardCaps(),
                style = SportsBoardType.Small,
                color = SportsBoardColors.TextMuted,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (away != null && home != null) {
            for (team in listOf(away, home)) {
                SportsTeamStrip(
                    team = team,
                    score = sportsShownScore(game, team, hideScores),
                    behind = isSportsTeamBehind(game, team, hideScores),
                    short = true,
                    underline = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            SportsFitText(
                text = game.title.boardCaps(),
                style = SportsBoardType.Title,
                color = SportsBoardColors.Text,
                maxLines = 3,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        if (airing != null) {
            Text(text = airing.boardCaps(), style = SportsBoardType.Small, color = SportsBoardColors.TextMuted)
        }
    }
}

/**
 * Where [game] is on: its network and how many channels carry it, or null when neither is known.
 * [spoken] writes the count out for a screen reader.
 */
@Composable
internal fun sportsAiringLabel(
    game: ScheduleGameDto,
    spoken: Boolean = false,
): String? {
    val count = game.channelCount
    val channels =
        when {
            count <= 0 -> null
            spoken -> pluralStringResource(R.plurals.livetv_phone_sports_channel_count, count, count)
            else -> stringResource(R.string.livetv_phone_sports_calendar_channels, count)
        }
    return listOfNotNull(game.network?.trim()?.takeIf { it.isNotEmpty() }, channels)
        .takeIf { it.isNotEmpty() }
        ?.joinToString(if (spoken) ", " else " \u00B7 ")
}

/** A channel to watch: its [kind] over its [name], the [number] at the end, and a coloured [tag]. */
@Composable
internal fun SportsChannelButton(
    kind: String?,
    name: String,
    number: String,
    tag: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onClickLabel: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(IntrinsicSize.Min)
            .heightIn(min = 56.dp)
            .background(SportsBoardColors.Card)
            .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .semantics { contentDescription = listOfNotNull(kind, name, number.ifBlank { null }).joinToString(", ") },
    ) {
        Box(modifier = Modifier.width(8.dp).fillMaxHeight().background(tag))
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (kind != null) {
                Text(
                    text = kind.boardCaps(),
                    style = SportsBoardType.Small,
                    color = SportsBoardColors.TextMuted,
                )
            }
            Text(
                text = name,
                style = SportsBoardType.Title,
                color = SportsBoardColors.Text,
                maxLines = sportsBoardNameLines(),
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (number.isNotBlank()) {
            Text(
                text = number,
                style = SportsBoardType.Title,
                color = SportsBoardColors.TextMuted,
                maxLines = 1,
                modifier = Modifier.padding(end = 14.dp),
            )
        }
    }
}
