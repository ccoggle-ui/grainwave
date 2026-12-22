// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.sports.SportsLeagueOption
import app.grainwave.livetv.sports.leagueOptions
import app.grainwave.livetv.sports.sportsDayOrder
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.GameDayBoard
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDayTile
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayGameCard
import app.grainwave.livetv.tv.sports.components.GameDayTab
import app.grainwave.livetv.tv.sports.components.GameDayTopBar
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.gameDayLazyEdgeFade
import app.grainwave.livetv.tv.sports.components.gameDayLeagueCode
import app.grainwave.livetv.tv.sports.components.gameDaySpokenGame
import app.grainwave.livetv.tv.sports.components.gameDayVerticalEdgeFade
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import app.grainwave.livetv.tv.ui.LiveTvDimens
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Test tag of the calendar root. */
internal const val SPORTS_CALENDAR_TAG: String = "livetv_sports_calendar"

internal const val SPORTS_CALENDAR_BACK_TAG: String = "livetv_sports_calendar_back"

/** Test tag of the loading or error message. */
internal const val SPORTS_CALENDAR_STATUS_TAG: String = "livetv_sports_calendar_status"

/** Test tag of the empty-day message. */
internal const val SPORTS_CALENDAR_EMPTY_TAG: String = "livetv_sports_calendar_empty"

/** Test tag of the league tab row (a horizontal list: it scrolls, so late tabs sit off screen). */
internal const val SPORTS_CALENDAR_LEAGUE_ROW_TAG: String = "livetv_sports_calendar_leagues"

/** Test tag of the day tile for [date] (ISO `yyyy-MM-dd`). */
internal fun sportsCalendarDayTag(date: String): String = "livetv_calendar_day_$date"

/** Test tag of the league tab for [leagueId]; null is the "All" tab. */
internal fun sportsCalendarLeagueTag(leagueId: String?): String = "livetv_calendar_league_${leagueId ?: "all"}"

/** Test tag of the game card for [gameId]. */
internal fun sportsCalendarGameTag(gameId: String): String = "livetv_calendar_game_$gameId"

private const val GAME_COLUMNS = 5

private fun dayKey(date: String): String = "day:$date"

private const val BACK_KEY = "header:back"

/**
 * What [SportsCalendarTvScreen] draws.
 */
data class SportsCalendarTvState(
    val days: List<SportsCalendarDayDto>,
    val games: List<ScheduleGameDto>,
    val hideScores: Boolean = true,
)

/**
 * What the calendar keeps while a game's detail covers it, so Back returns to the same card. The host
 * holds it for the Live TV visit and calls [forget] when the calendar is opened anew.
 */
internal class SportsCalendarMemory {
    /** The last calendar read, drawn again at once on the way back. */
    var load: SportsCalendarLoad by mutableStateOf(SportsCalendarLoad.Loading)

    /** The day and league the viewer picked. */
    var date: String? by mutableStateOf(null)
    var league: String? by mutableStateOf(null)

    var place: TeamBoardPlace? = null

    fun forget() {
        load = SportsCalendarLoad.Loading
        date = null
        league = null
        place = null
    }
}

/**
 * The multi-day sports calendar: a day strip (today to +6), league tabs, and the games of the
 * selected day in the order they start.
 */
@Composable
internal fun SportsCalendarTvScreen(
    viewModel: SportsCalendarTvState,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    memory: SportsCalendarMemory = remember { SportsCalendarMemory() },
    today: LocalDate = remember(viewModel) { LocalDate.now() },
) {
    SportsCalendarTvContent(
        load = remember(viewModel) { SportsCalendarLoad.Loaded(days = viewModel.days, games = viewModel.games) },
        hideScores = viewModel.hideScores,
        today = today,
        onOpenGame = onOpenGame,
        onRetry = {},
        onBack = onBack,
        modifier = modifier,
        memory = memory,
    )
}

/** The days, leagues and games of the calendar as the viewer has filtered them. */
private data class CalendarView(
    val days: List<SportsCalendarDayDto>,
    val leagues: List<SportsLeagueOption>,
    val date: String,
    val league: String?,
    val games: List<ScheduleGameDto>,
)

private fun calendarView(
    load: SportsCalendarLoad.Loaded,
    pickedDate: String?,
    pickedLeague: String?,
): CalendarView {
    val leagues = leagueOptions(load.games)
    val date = pickedDate?.takeIf { picked -> load.days.any { it.date == picked } } ?: load.days.firstOrNull()?.date.orEmpty()
    val league = pickedLeague?.takeIf { picked -> leagues.any { it.id == picked } }
    return CalendarView(
        days = load.days,
        leagues = leagues,
        date = date,
        league = league,
        games =
            load.games
                .filter { it.day == date && (league == null || it.league == league) }
                .distinctBy { it.id }
                .sortedWith(sportsDayOrder(System.currentTimeMillis())),
    )
}

/** Focus starts on the selected day, or on the message that stands in for a missing [view]. */
private fun calendarLayout(
    view: CalendarView?,
    failed: Boolean,
): TeamBoardLayout {
    if (view == null) {
        return TeamBoardLayout(
            focusable = listOf(BACK_KEY, TeamBoardKeys.STATUS),
            items = emptyList(),
            initial = TeamBoardKeys.STATUS,
            status = if (failed) TeamBoardStatus.ERROR else TeamBoardStatus.LOADING,
        )
    }
    val games = view.games.map { TeamBoardKeys.game(it.id) }
    return TeamBoardLayout(
        focusable =
            buildList {
                add(BACK_KEY)
                add(TeamBoardKeys.league(""))
                view.leagues.mapTo(this) { TeamBoardKeys.league(it.id) }
                view.days.mapTo(this) { dayKey(it.date) }
                addAll(games)
            },
        items = games,
        initial = if (view.days.isEmpty()) BACK_KEY else dayKey(view.date),
    )
}

/** The stateless body of the calendar: draws [load] and reports presses. The picked day and league live in [memory]. */
@Composable
internal fun SportsCalendarTvContent(
    load: SportsCalendarLoad,
    hideScores: Boolean,
    today: LocalDate,
    onOpenGame: (gameId: String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    memory: SportsCalendarMemory = remember { SportsCalendarMemory() },
) {
    val view =
        remember(load, memory.date, memory.league) {
            (load as? SportsCalendarLoad.Loaded)?.let { calendarView(it, memory.date, memory.league) }
        }
    val failed = load == SportsCalendarLoad.Failed
    val layout = remember(view, failed) { calendarLayout(view, failed) }
    val focus = remember { SportsHubFocus() }
    val place = remember { memory.place }
    val gridState = rememberLazyGridState(place?.index ?: 0, place?.offset ?: 0)
    TeamBoardFocusEffect(layout, focus, gridState, place, onLeave = { memory.place = it })

    GameDayBoard(
        live = view != null && view.days.any { it.liveGames > 0 },
        modifier =
            modifier
                .testTag(SPORTS_CALENDAR_TAG)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) focus.onKeyPress()
                    false
                },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = LiveTvDimens.SafeArea)) {
            GameDayTopBar(
                onBack = onBack,
                backModifier = Modifier.hubFocus(focus, BACK_KEY).testTag(SPORTS_CALENDAR_BACK_TAG),
            ) {
                if (view != null) {
                    LeagueTabs(
                        view = view,
                        onSelect = { league ->
                            gridState.requestScrollToItem(0)
                            memory.league = league
                        },
                        focus = focus,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (view == null) {
                TeamBoardMessage(
                    status = layout.status,
                    text = if (failed) R.string.livetv_sports_load_error else R.string.livetv_sports_loading,
                    onRetry = onRetry,
                    onBack = onBack,
                    focus = focus,
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag(SPORTS_CALENDAR_STATUS_TAG),
                )
            } else {
                DayStrip(
                    view = view,
                    today = today,
                    onSelect = { date ->
                        gridState.requestScrollToItem(0)
                        memory.date = date
                    },
                    focus = focus,
                )
                GameGrid(view, hideScores, today, onOpenGame, focus, gridState, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LeagueTabs(
    view: CalendarView,
    onSelect: (leagueId: String?) -> Unit,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    val listState =
        rememberLazyListState(
            initialFirstVisibleItemIndex = remember { view.leagues.indexOfFirst { it.id == view.league }.coerceAtLeast(0) },
        )
    val scrollSpec = rememberGameDayScrollSpec(lead = 36.dp, trail = 36.dp)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            // The padding keeps the focus ring inside the scrolling row's clip.
            contentPadding = PaddingValues(horizontal = 6.dp),
            modifier = modifier.gameDayLazyEdgeFade(listState).testTag(SPORTS_CALENDAR_LEAGUE_ROW_TAG),
        ) {
            item(key = "all") {
                GameDayTab(
                    text = stringResource(R.string.livetv_sports_all_leagues),
                    selected = view.league == null,
                    onClick = { onSelect(null) },
                    modifier = Modifier.hubFocus(focus, TeamBoardKeys.league("")).testTag(sportsCalendarLeagueTag(null)),
                )
            }
            items(items = view.leagues, key = { "league:${it.id}" }) { league ->
                GameDayTab(
                    text = gameDayLeagueCode(league.id, league.name),
                    spoken = league.name.ifBlank { null },
                    selected = view.league == league.id,
                    onClick = { onSelect(league.id) },
                    modifier =
                        Modifier
                            .hubFocus(focus, TeamBoardKeys.league(league.id))
                            .testTag(sportsCalendarLeagueTag(league.id)),
                )
            }
        }
    }
}

@Composable
private fun DayStrip(
    view: CalendarView,
    today: LocalDate,
    onSelect: (date: String) -> Unit,
    focus: SportsHubFocus,
) {
    val todayLabel = stringResource(R.string.livetv_sports_today)
    Row(
        horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
        modifier = Modifier.fillMaxWidth().padding(top = GameDayDimens.Gap, bottom = 6.dp),
    ) {
        view.days.forEach { day ->
            val date = remember(day.date) { runCatching { LocalDate.parse(day.date) }.getOrNull() }
            GameDayDayTile(
                label = if (date == today) todayLabel else calendarDayLabel(date, "EEE d") ?: day.date,
                spokenDay = if (date == today) todayLabel else calendarDayLabel(date, "EEEE, MMMM d") ?: day.date,
                games = day.games,
                liveGames = day.liveGames,
                selected = day.date == view.date,
                onClick = { onSelect(day.date) },
                modifier = Modifier.weight(1f).hubFocus(focus, dayKey(day.date)).testTag(sportsCalendarDayTag(day.date)),
            )
        }
    }
}

@Composable
private fun GameGrid(
    view: CalendarView,
    hideScores: Boolean,
    today: LocalDate,
    onOpenGame: (gameId: String) -> Unit,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
) {
    // The strip already names the day, so the cards only say the time.
    val shownDay = remember(view.date, today) { runCatching { LocalDate.parse(view.date) }.getOrDefault(today) }
    val scrollSpec = rememberGameDayScrollSpec(lead = GameDayDimens.EdgeFadeClearance, trail = GameDayDimens.BottomClearance)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(GAME_COLUMNS),
            state = gridState,
            contentPadding = PaddingValues(top = 6.dp, bottom = GameDayDimens.BottomClearance),
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = modifier.fillMaxWidth().gameDayVerticalEdgeFade(gridState),
        ) {
            if (view.games.isEmpty()) {
                item(key = "item:empty", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(R.string.livetv_sports_no_games_day),
                        style = GameDayType.Message,
                        color = GameDayColors.Text,
                        modifier = Modifier.padding(top = 6.dp).testTag(SPORTS_CALENDAR_EMPTY_TAG),
                    )
                }
            }
            items(view.games, key = { TeamBoardKeys.game(it.id) }, contentType = { "game" }) { game ->
                val spoken = gameDaySpokenGame(game, hideScores, shownDay)
                GameDayGameCard(
                    game = game,
                    hideScores = hideScores,
                    today = shownDay,
                    onClick = { onOpenGame(game.id) },
                    modifier =
                        Modifier
                            .hubFocus(focus, TeamBoardKeys.game(game.id))
                            .testTag(sportsCalendarGameTag(game.id))
                            .semantics { contentDescription = spoken },
                )
            }
        }
    }
}

private fun calendarDayLabel(
    date: LocalDate?,
    pattern: String,
): String? = date?.let { DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(it) }
