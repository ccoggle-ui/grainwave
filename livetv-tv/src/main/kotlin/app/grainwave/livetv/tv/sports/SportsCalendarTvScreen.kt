// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.leagueOptions
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.SportsPalette
import app.grainwave.livetv.tv.sports.components.StatusPill
import app.grainwave.livetv.tv.sports.components.TeamLine
import app.grainwave.livetv.tv.sports.components.formatSportsStart
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvFilterChip
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvType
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
 */
data class SportsCalendarTvState(
    val days: List<SportsCalendarDayDto>,
    val games: List<ScheduleGameDto>,
    val hideScores: Boolean = true,
)

/**
 * The multi-day sports calendar: a day strip (today to +6), league filter chips, and the games of
 * the selected day with their start time and channel count.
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
    val focusedPalette = calendarFocusedPalette()
    val labels = calendarLabels()

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvColors.Background)
            .padding(horizontal = LiveTvDimens.SafeArea, vertical = 16.dp)
            .testTag(SPORTS_CALENDAR_TAG),
    ) {
        LiveTvHeroActionPill(
            label = stringResource(R.string.livetv_game_back),
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            onClick = onBack,
            variant = LiveTvPillVariant.Hollow,
            heightOverride = 36.dp,
            horizontalPaddingOverride = 14.dp,
            iconSizeOverride = 16.dp,
            iconLabelSpacingOverride = 6.dp,
            labelStyle = LiveTvType.tabLabel(),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(items = days, key = { it.date }) { day ->
                val selected = day.date == activeDate
                LiveTvFilterChip(
                    text = "${calendarDayLabel(day.date)} (${day.games})",
                    selected = selected,
                    onClick = { pickedDate = day.date },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                    textStyle = LiveTvType.tabLabel().copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    ),
                    modifier = Modifier.testTag(sportsCalendarDayTag(day.date)),
                )
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(SPORTS_CALENDAR_LEAGUE_ROW_TAG),
        ) {
            item(key = "all") {
                LiveTvFilterChip(
                    text = "All",
                    selected = activeLeague == null,
                    onClick = { pickedLeague = null },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                    textStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.testTag(sportsCalendarLeagueTag(null)),
                )
            }
            items(items = leagues, key = { it.id }) { league ->
                LiveTvFilterChip(
                    text = league.name,
                    selected = activeLeague == league.id,
                    onClick = { pickedLeague = league.id },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 7.dp),
                    textStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.testTag(sportsCalendarLeagueTag(league.id)),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            if (games.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No games on this day",
                        style = LiveTvType.dialogBody(),
                        color = LiveTvColors.SecondaryText,
                        modifier = Modifier.testTag(SPORTS_CALENDAR_EMPTY_TAG),
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = LiveTvDimens.SafeAreaVertical),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items = games, key = { it.id }) { game ->
                        CalendarGameRow(
                            game = game,
                            hideScores = viewModel.hideScores,
                            restPalette = palette,
                            focusedPalette = focusedPalette,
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
    restPalette: SportsPalette,
    focusedPalette: SportsPalette,
    labels: SportsLabels,
    onOpen: () -> Unit,
) {
    val away = game.away
    val home = game.home
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val activePalette = if (isFocused) focusedPalette else restPalette
    val primaryInk = if (isFocused) LiveTvColors.DarkInk else LiveTvColors.Paper
    val secondaryInk = if (isFocused) LiveTvColors.InkMuted else LiveTvColors.SecondaryText
    val shape = RoundedCornerShape(10.dp)

    Surface(
        onClick = onOpen,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = LiveTvColors.CardRest,
            contentColor = LiveTvColors.Paper,
            focusedContainerColor = LiveTvColors.Paper,
            focusedContentColor = LiveTvColors.DarkInk,
            pressedContainerColor = LiveTvColors.Paper,
            pressedContentColor = LiveTvColors.DarkInk,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, LiveTvColors.CardBorder), shape = shape),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(sportsCalendarGameTag(game.id)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = formatSportsStart(game.startUtc) ?: labels.tbd,
                style = LiveTvType.time(),
                color = secondaryInk,
                maxLines = 1,
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = game.leagueName.ifBlank { game.league.uppercase(Locale.ROOT) },
                    style = LiveTvType.rowDetail(),
                    fontWeight = FontWeight.SemiBold,
                    color = secondaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (away != null && home != null) {
                    TeamLine(
                        team = away,
                        showScore = SportsSpoiler.shouldShowScore(game.state, hideScores),
                        isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(away, game.state, hideScores),
                        hideScores = hideScores,
                        palette = activePalette,
                        logoSize = 24.dp,
                        useFullName = true,
                    )
                    TeamLine(
                        team = home,
                        showScore = SportsSpoiler.shouldShowScore(game.state, hideScores),
                        isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(home, game.state, hideScores),
                        hideScores = hideScores,
                        palette = activePalette,
                        logoSize = 24.dp,
                        useFullName = true,
                    )
                } else {
                    Text(
                        text = game.title,
                        style = LiveTvType.optionRow(),
                        color = primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            StatusPill(
                state = game.state,
                detail = game.detail,
                startUtc = game.startUtc,
                hideScores = hideScores,
                labels = labels,
                palette = activePalette,
            )
            Text(
                text = "${game.channelCount} ch",
                style = LiveTvType.time(),
                color = secondaryInk,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun calendarPalette(): SportsPalette =
    SportsPalette(
        onSurface = LiveTvColors.Paper,
        onSurfaceVariant = LiveTvColors.SecondaryText,
        surfaceVariant = Color.White.copy(alpha = 0.10f),
        live = LiveTvColors.Stop,
        onLive = Color.White,
    )

@Composable
private fun calendarFocusedPalette(): SportsPalette =
    SportsPalette(
        onSurface = LiveTvColors.DarkInk,
        onSurfaceVariant = LiveTvColors.InkMuted,
        surfaceVariant = Color.Black.copy(alpha = 0.08f),
        live = LiveTvColors.Stop,
        onLive = Color.White,
    )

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
