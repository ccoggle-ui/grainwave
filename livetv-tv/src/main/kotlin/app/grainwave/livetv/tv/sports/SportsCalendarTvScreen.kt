// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.sports.leagueOptions
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.tv.sports.components.SportsPalette
import app.grainwave.livetv.tv.sports.components.StatusPill
import app.grainwave.livetv.tv.sports.components.TeamLine
import app.grainwave.livetv.tv.sports.components.formatSportsStart
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Test tag of the calendar root. */
internal const val SPORTS_CALENDAR_TAG: String = "livetv_sports_calendar"

/** Test tag of the empty-day message. */
internal const val SPORTS_CALENDAR_EMPTY_TAG: String = "livetv_sports_calendar_empty"

/** Test tag of the league chip row (a horizontal list: it scrolls, so late chips sit off screen). */
internal const val SPORTS_CALENDAR_LEAGUE_ROW_TAG: String = "livetv_sports_calendar_leagues"

/** Test tag of the day chip for [date] (ISO `yyyy-MM-dd`). */
internal fun sportsCalendarDayTag(date: String): String = "livetv_calendar_day_$date"

/** Test tag of the league chip for [leagueId]; null is the "All" chip. */
internal fun sportsCalendarLeagueTag(leagueId: String?): String = "livetv_calendar_league_${leagueId ?: "all"}"

/** Test tag of the game row for [gameId]. */
internal fun sportsCalendarGameTag(gameId: String): String = "livetv_calendar_game_$gameId"

/**
 * What [SportsCalendarTvScreen] draws.
 *
 * [days] is the `/sports/calendar` response (today to +6): one entry per day with its game count.
 * That response carries counts only, so [games] are the games of those days from the schedule
 * payload; the screen groups them by their `day` field. [hideScores] is the spoiler preference.
 */
data class SportsCalendarTvState(
    val days: List<SportsCalendarDayDto>,
    val games: List<ScheduleGameDto>,
    val hideScores: Boolean = true,
)

/**
 * The multi-day sports calendar: a day strip (today to +6), league filter chips, and the games of
 * the selected day with their start time and channel count.
 *
 * Selecting a game with OK calls [onOpenGame] with its id; the route opens the game detail. The
 * selected day and league are local to the screen. [onBack] returns to the hub.
 */
@Composable
fun SportsCalendarTvScreen(
    viewModel: SportsCalendarTvState,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val days = viewModel.days
    val leagues = remember(viewModel.games) { leagueOptions(viewModel.games) }
    var pickedDate by remember(days) { mutableStateOf<String?>(null) }
    var pickedLeague by remember(leagues) { mutableStateOf<String?>(null) }
    val activeDate =
        pickedDate?.takeIf { picked -> days.any { it.date == picked } }
            ?: days.firstOrNull()?.date.orEmpty()
    val activeLeague = pickedLeague?.takeIf { picked -> leagues.any { it.id == picked } }
    val games =
        remember(viewModel.games, activeDate, activeLeague) {
            viewModel.games
                .filter { it.day == activeDate && (activeLeague == null || it.league == activeLeague) }
                .sortedBy { parseGuideInstantMs(it.startUtc) ?: Long.MAX_VALUE }
        }
    val palette = calendarPalette()
    val labels = calendarLabels()

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp).testTag(SPORTS_CALENDAR_TAG),
    ) {
        Button(onClick = onBack) {
            Text(text = stringResource(R.string.livetv_game_back))
        }
        // Both chip rows scroll sideways: with dozens of leagues a plain Row overflows the screen
        // and squeezes its last chip into a sliver. D-pad left/right walks through every chip.
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(items = days, key = { it.date }) { day ->
                val selected = day.date == activeDate
                Button(
                    onClick = { pickedDate = day.date },
                    modifier = Modifier.testTag(sportsCalendarDayTag(day.date)),
                ) {
                    Text(
                        text = "${calendarDayLabel(day.date)} (${day.games})",
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        ),
                    )
                }
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().testTag(SPORTS_CALENDAR_LEAGUE_ROW_TAG),
        ) {
            item(key = "all") {
                Button(
                    onClick = { pickedLeague = null },
                    modifier = Modifier.testTag(sportsCalendarLeagueTag(null)),
                ) {
                    Text(text = "All")
                }
            }
            items(items = leagues, key = { it.id }) { league ->
                Button(
                    onClick = { pickedLeague = league.id },
                    modifier = Modifier.testTag(sportsCalendarLeagueTag(league.id)),
                ) {
                    Text(text = league.name)
                }
            }
        }
        // The list region always gets the leftover height, whether it holds games or the
        // empty-day message. The message uses the default text color: the theme's
        // onSurfaceVariant renders near-black on the TV background.
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (games.isEmpty()) {
                Text(
                    text = "No games on this day",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag(SPORTS_CALENDAR_EMPTY_TAG),
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items = games, key = { it.id }) { game ->
                        CalendarGameRow(
                            game = game,
                            hideScores = viewModel.hideScores,
                            palette = palette,
                            labels = labels,
                            onOpen = { onOpenGame(game.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarGameRow(
    game: ScheduleGameDto,
    hideScores: Boolean,
    palette: SportsPalette,
    labels: SportsLabels,
    onOpen: () -> Unit,
) {
    val away = game.away
    val home = game.home
    Button(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().testTag(sportsCalendarGameTag(game.id)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = formatSportsStart(game.startUtc) ?: labels.tbd,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = game.leagueName.ifBlank { game.league.uppercase(Locale.ROOT) },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (away != null && home != null) {
                    TeamLine(
                        team = away,
                        showScore = SportsSpoiler.shouldShowScore(game.state, hideScores),
                        isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(away, game.state, hideScores),
                        hideScores = hideScores,
                        palette = palette,
                        logoSize = 24.dp,
                        useFullName = true,
                    )
                    TeamLine(
                        team = home,
                        showScore = SportsSpoiler.shouldShowScore(game.state, hideScores),
                        isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(home, game.state, hideScores),
                        hideScores = hideScores,
                        palette = palette,
                        logoSize = 24.dp,
                        useFullName = true,
                    )
                } else {
                    Text(text = game.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            StatusPill(
                state = game.state,
                detail = game.detail,
                startUtc = game.startUtc,
                hideScores = hideScores,
                labels = labels,
                palette = palette,
            )
            Text(
                text = "${game.channelCount} ch",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun calendarPalette(): SportsPalette {
    val scheme = MaterialTheme.colorScheme
    return SportsPalette(
        onSurface = scheme.onSurface,
        onSurfaceVariant = scheme.onSurfaceVariant,
        surfaceVariant = scheme.surfaceVariant,
        live = scheme.error,
        onLive = Color.White,
    )
}

@Composable
private fun calendarLabels(): SportsLabels =
    SportsLabels(
        live = stringResource(R.string.livetv_game_status_live),
        liveHidden = stringResource(R.string.livetv_game_status_live_hidden),
        final = stringResource(R.string.livetv_game_status_final),
        postponed = stringResource(R.string.livetv_game_status_postponed),
        canceled = stringResource(R.string.livetv_game_status_canceled),
        delayed = stringResource(R.string.livetv_game_status_delayed),
        tbd = stringResource(R.string.livetv_game_status_tbd),
    )

/** Short day label such as "Sun 6", or the raw date when it does not parse. */
private fun calendarDayLabel(date: String): String =
    runCatching { DateTimeFormatter.ofPattern("EEE d", Locale.getDefault()).format(LocalDate.parse(date)) }
        .getOrDefault(date)
