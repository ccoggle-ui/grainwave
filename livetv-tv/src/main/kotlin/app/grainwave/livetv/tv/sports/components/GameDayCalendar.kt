// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports.components

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import java.time.LocalDate

/**
 * One day of the calendar: its [label], how many games it has and, with the live dot, how many are
 * being played. The [selected] day is lighter and underlined. [spokenDay] is read out for [label].
 */
@Composable
internal fun GameDayDayTile(
    label: String,
    spokenDay: String,
    games: Int,
    liveGames: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count =
        if (games > 0) {
            pluralStringResource(R.plurals.livetv_sports_game_count, games, games)
        } else {
            stringResource(R.string.livetv_sports_no_games_day_short)
        }
    val live = if (liveGames > 0) stringResource(R.string.livetv_sports_live_count, liveGames) else null
    val spoken = listOfNotNull(spokenDay, count, live).joinToString(", ")
    GameDayTile(
        onClick = onClick,
        container = if (selected) GameDayColors.LeagueSlab else GameDayColors.Tile,
        modifier =
            modifier.semantics {
                role = Role.Tab
                this.selected = selected
                contentDescription = spoken
            },
    ) { focused ->
        val ink = GameDayInk.of(focused)
        val underline = if (selected) ink.primary else Color.Transparent
        Column(
            verticalArrangement = Arrangement.Center,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(GameDayDimens.StripHeight)
                    .drawBehind {
                        val bar = 3.dp.toPx()
                        drawRect(underline, topLeft = Offset(0f, size.height - bar), size = Size(size.width, bar))
                    }.padding(horizontal = 9.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                GameDayFitText(
                    text = label.liveTvDisplayUppercase(),
                    style = GameDayType.Tab,
                    color = ink.primary,
                    modifier = Modifier.weight(1f),
                )
                if (live != null) {
                    GameDayTileLiveDot(focused)
                    Text(
                        text = liveGames.toString(),
                        style = GameDayType.Detail,
                        color = ink.primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            GameDayFitText(text = count, style = GameDayType.Detail, color = ink.muted)
        }
    }
}

/**
 * What a screen reader says for a game's card, with the full names its codes stand for: "Utah Jazz
 * at Denver Nuggets, NBA, 8:00 PM, 3 channels". Scores and the clock stay out while [hideScores] is set.
 */
@Composable
internal fun gameDaySpokenGame(
    game: ScheduleGameDto,
    hideScores: Boolean,
    today: LocalDate,
): String {
    val masked = !SportsSpoiler.shouldShowScore(game.state, hideScores)

    fun side(team: ScheduleTeamDto): String =
        listOfNotNull(team.name.trim().ifEmpty { team.abbr.trim() }, SportsSpoiler.visibleScore(team, masked))
            .joinToString(" ")

    val away = game.away
    val home = game.home
    return listOf(
        if (away != null && home != null) {
            stringResource(R.string.livetv_sports_spoken_matchup, side(away), side(home))
        } else {
            game.title
        },
        game.leagueName.ifBlank { gameDayLeagueCode(game.league, game.leagueName) },
        gameDayStatusText(game, hideScores, today),
        if (game.channelCount > 0) {
            pluralStringResource(R.plurals.livetv_sports_channel_count, game.channelCount, game.channelCount)
        } else {
            stringResource(R.string.livetv_sports_no_channels_short)
        },
    ).filter { it.isNotBlank() }.joinToString(", ")
}

/** [gameDayEdgeFade] for a lazy row. */
internal fun Modifier.gameDayLazyEdgeFade(scroll: ScrollableState): Modifier =
    drawWithContent {
        drawContent()
        val fade = 28.dp.toPx().coerceAtMost(size.width / 2)
        val clear = GameDayColors.Ground.copy(alpha = 0f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        if (if (rtl) scroll.canScrollForward else scroll.canScrollBackward) {
            drawRect(
                Brush.horizontalGradient(listOf(GameDayColors.Ground, clear), startX = 0f, endX = fade),
                size = Size(fade, size.height),
            )
        }
        if (if (rtl) scroll.canScrollBackward else scroll.canScrollForward) {
            drawRect(
                Brush.horizontalGradient(listOf(clear, GameDayColors.Ground), startX = size.width - fade, endX = size.width),
                topLeft = Offset(size.width - fade, 0f),
                size = Size(fade, size.height),
            )
        }
    }
