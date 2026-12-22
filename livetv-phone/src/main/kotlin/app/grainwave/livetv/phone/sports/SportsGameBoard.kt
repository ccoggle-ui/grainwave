// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler

/** How many letters of a team name a slab draws on one line: normally, at a large font, and in a large board. */
private const val LINE_LENGTH = 14
private const val LINE_LENGTH_LARGE_TEXT = 10
private const val LINE_LENGTH_LARGE_BOARD = 20

/** What a game's own board says besides the teams, the score and the status. */
internal data class SportsBoardFacts(
    val network: String? = null,
    val venue: String? = null,
    val odds: String? = null,
)

/**
 * The scoreboard over a game's detail, drawn like the hub's featured game: the status, one slab per team
 * with its score, and the venue. [large] is for a column with room to spare. Score, record and clock are
 * left out of the text and of the description while [hideScores] is set.
 */
@Composable
internal fun SportsGameBoard(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    facts: SportsBoardFacts,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
) {
    val away = game.away
    val home = game.home
    val teams = if (away != null && home != null) listOf(away, home) else emptyList()
    val recordFormat = stringResource(R.string.livetv_phone_game_record)
    val records =
        teams.mapNotNull { team ->
            SportsSpoiler.visibleRecord(team, hideScores)?.let { recordFormat.format(sportsTeamName(team), it) }
        }
    val description =
        (listOfNotNull(sportsGameDescription(game, hideScores, labels, nowMs), facts.network, facts.odds, facts.venue) + records)
            .joinToString(", ")
    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .background(SportsBoardColors.Panel)
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = description
            },
    ) {
        GameBoardStatus(game = game, hideScores = hideScores, labels = labels, facts = facts, nowMs = nowMs)
        if (away == null || home == null) {
            SportsFitText(
                text = game.title.boardCaps(),
                style = SportsBoardType.Clock,
                color = SportsBoardColors.Text,
                maxLines = if (sportsBoardLargeText()) 8 else 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SportsBoardColors.CardRaised, SportsSlantShape(slantEnd = true))
                    .padding(start = 14.dp, end = SportsBoardDimens.Slant + 10.dp, top = 18.dp, bottom = 18.dp),
            )
        } else {
            GameBoardTeams(game = game, away = away, home = home, hideScores = hideScores, large = large)
        }
        if (facts.venue != null) {
            Text(
                text = facts.venue,
                style = SportsBoardType.Small,
                color = SportsBoardColors.TextMuted,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun GameBoardTeams(
    game: ScheduleGameDto,
    away: ScheduleTeamDto,
    home: ScheduleTeamDto,
    hideScores: Boolean,
    large: Boolean,
) {
    val largeText = sportsBoardLargeText()
    val names =
        sportsSlabNames(
            away = sportsTeamShortName(away),
            home = sportsTeamShortName(home),
            lineLength = when {
                large -> LINE_LENGTH_LARGE_BOARD
                largeText -> LINE_LENGTH_LARGE_TEXT
                else -> LINE_LENGTH
            },
        )
    for ((team, name) in listOf(away to names.away, home to names.home)) {
        val score = sportsShownScore(game, team, hideScores)
        Row(verticalAlignment = Alignment.CenterVertically) {
            SportsTeamSlab(
                name = name,
                fixedLines = names.lines,
                abbr = team.abbr,
                logo = team.logo,
                logoLarge = team.logoLarge,
                logoDark = team.logoDark,
                paint = rememberSportsTeamPaint(team),
                detail = SportsSpoiler.visibleRecord(team, hideScores),
                logoSize = when {
                    large -> 64.dp
                    largeText -> 40.dp
                    else -> 48.dp
                },
                modifier = Modifier.weight(1f),
            )
            if (score != null) {
                Text(
                    text = score,
                    style = if (large) SportsBoardType.ScoreLarge else SportsBoardType.Score,
                    color = if (isSportsTeamBehind(game, team, hideScores)) SportsBoardColors.TextMuted else SportsBoardColors.Text,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.widthIn(min = if (large) 112.dp else 72.dp).padding(horizontal = 10.dp),
                )
            }
        }
    }
}

/** The LIVE badge with the clock, or the start time, then the league with the period, the network and the odds. */
@Composable
private fun GameBoardStatus(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    facts: SportsBoardFacts,
    nowMs: Long,
) {
    val live = isSportsGameLive(game)
    val clock = sportsLiveDetail(game, hideScores)?.let(::splitSportsClock)
    val formatStart = rememberSportsStartFormatter()
    val onNow = stringResource(R.string.livetv_phone_game_on_now)
    val headline =
        if (live) {
            clock?.clock
        } else {
            sportsStatusLabel(game, hideScores, labels, formatStart(game.startUtc), onNow, nowMs)
        }
    val line = listOfNotNull(sportsLeagueShortLabel(game), clock?.period, facts.network).joinToString(" \u00B7 ")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        val part = Modifier.align(Alignment.CenterVertically)
        if (live) SportsLiveBadge(label = labels.live, modifier = part)
        if (headline != null) {
            Text(text = headline.boardCaps(), style = SportsBoardType.Clock, color = SportsBoardColors.Text, modifier = part)
        }
        for (text in listOfNotNull(line.boardCaps(), facts.odds)) {
            Text(text = text, style = SportsBoardType.Small, color = SportsBoardColors.TextMuted, modifier = part)
        }
    }
}
