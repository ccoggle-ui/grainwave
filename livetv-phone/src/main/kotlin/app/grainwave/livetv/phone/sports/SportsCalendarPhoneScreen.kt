// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.sports.SportsLeagueOption
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.leagueOptions
import app.grainwave.livetv.sports.sportsDayOrder
import app.grainwave.livetv.sports.sportsLeagueCode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal const val SPORTS_PHONE_CALENDAR_LIST_TAG: String = "sports_phone_calendar_list"
internal const val SPORTS_PHONE_CALENDAR_EMPTY_TAG: String = "sports_phone_calendar_empty"
internal const val SPORTS_PHONE_CALENDAR_LEAGUES_TAG: String = "sports_phone_calendar_leagues"
internal fun sportsPhoneCalendarDayTag(date: String): String = "sports_phone_calendar_day_$date"
internal fun sportsPhoneCalendarLeagueTag(leagueId: String?): String =
    "sports_phone_calendar_league_${leagueId ?: "all"}"
internal fun sportsPhoneCalendarGameTag(gameId: String): String = "sports_phone_calendar_game_$gameId"

private const val CALENDAR_DAYS: Int = 7

internal sealed interface PhoneCalendarLoad {
    data object Loading : PhoneCalendarLoad
    data object Failed : PhoneCalendarLoad
    data class Loaded(
        val days: List<SportsCalendarDayDto>,
        val games: List<ScheduleGameDto>,
    ) : PhoneCalendarLoad
}

internal suspend fun loadPhoneCalendar(source: SportsSource): PhoneCalendarLoad =
    coroutineScope {
        val zone = runCatching { ZoneId.of(source.deviceTimeZone()) }.getOrDefault(ZoneId.systemDefault())
        val from = LocalDate.now(zone)
        val calendar =
            async { source.refreshCalendar(from = from.toString(), to = from.plusDays(CALENDAR_DAYS - 1L).toString()) }
        val schedule = async { source.refreshSchedule() }

        val days =
            when (val result = calendar.await()) {
                is GatewayResult.Success -> result.data.days
                else -> null
            }
        schedule.await()
        val games = source.scheduleState.value.scheduleOrNull?.games?.map { it.copy(day = localDay(it, zone)) }

        if (days == null || games == null) {
            PhoneCalendarLoad.Failed
        } else {
            val dates = days.mapTo(HashSet()) { it.date }
            PhoneCalendarLoad.Loaded(days = days, games = games.filter { it.day in dates })
        }
    }

private fun localDay(
    game: ScheduleGameDto,
    zone: ZoneId,
): String =
    parseGuideInstantMs(game.startUtc)
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() }
        ?: game.day

/**
 * The last calendar read while the viewer stays inside Sports, so Back from a game draws it at once
 * instead of flashing a loading spinner. Held by [PhoneSportsHost] and cleared when the calendar is
 * opened anew from the hub.
 */
@Stable
internal class PhoneCalendarMemory {
    var load: PhoneCalendarLoad by mutableStateOf(PhoneCalendarLoad.Loading)

    fun forget() {
        load = PhoneCalendarLoad.Loading
    }
}

@Composable
internal fun SportsCalendarPhoneRoute(
    source: SportsSource,
    preferences: LiveTvPreferences,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    memory: PhoneCalendarMemory = remember(source) { PhoneCalendarMemory() },
) {
    val hideScores by preferences.hideSportsScores.collectAsState(initial = preferences.current.hideSportsScores)
    SportsCalendarPhoneRoute(
        source = source,
        hideScores = hideScores,
        onOpenGame = onOpenGame,
        onBack = onBack,
        modifier = modifier,
        memory = memory,
    )
}

@Composable
internal fun SportsCalendarPhoneRoute(
    source: SportsSource,
    hideScores: Boolean,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    memory: PhoneCalendarMemory = remember(source) { PhoneCalendarMemory() },
) {
    var attempt by remember(source, memory) { mutableIntStateOf(0) }
    LaunchedEffect(source, memory, attempt) {
        val loaded = loadPhoneCalendar(source)
        if (loaded != PhoneCalendarLoad.Failed || memory.load !is PhoneCalendarLoad.Loaded) {
            memory.load = loaded
        }
    }

    SportsCalendarPhoneContent(
        load = memory.load,
        hideScores = hideScores,
        onOpenGame = onOpenGame,
        onRetry = {
            memory.load = PhoneCalendarLoad.Loading
            attempt++
        },
        onBack = onBack,
        modifier = modifier,
    )
}

/** The stateless calendar: a week of days, the league filter, and the selected day's games as tiles. */
@Composable
internal fun SportsCalendarPhoneContent(
    load: PhoneCalendarLoad,
    hideScores: Boolean,
    onOpenGame: (gameId: String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)
    // Kept outside the load branch so saving state while loading keeps the day, league and scroll.
    var pickedDate by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedLeague by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val daysListState = rememberLazyListState()
    val leaguesListState = rememberLazyListState()
    BoxWithConstraints(modifier = modifier.fillMaxSize().sportsBoardBackdrop()) {
        val columns = calendarColumns(widthDp = maxWidth.value, fontScale = LocalDensity.current.fontScale)
        Column(modifier = Modifier.fillMaxSize()) {
            TeamScreenBar(
                title = stringResource(R.string.livetv_phone_sports_calendar),
                onBack = onBack,
                modifier = Modifier.fillMaxWidth(),
            )
            when (load) {
                PhoneCalendarLoad.Loading -> TeamScreenLoading()

                PhoneCalendarLoad.Failed ->
                    TeamScreenMessage(
                        text = stringResource(R.string.livetv_phone_sports_load_error),
                        icon = Icons.Outlined.ErrorOutline,
                        bottomPadding = bottomPadding,
                        onRetry = onRetry,
                    )

                is PhoneCalendarLoad.Loaded ->
                    CalendarBody(
                        days = load.days,
                        games = load.games,
                        pickedDate = pickedDate,
                        onPickDate = { pickedDate = it },
                        pickedLeague = pickedLeague,
                        onPickLeague = { pickedLeague = it },
                        listState = listState,
                        daysListState = daysListState,
                        leaguesListState = leaguesListState,
                        hideScores = hideScores,
                        columns = columns,
                        bottomPadding = bottomPadding,
                        onOpenGame = onOpenGame,
                    )
            }
        }
    }
}

private const val TILE_MIN_DP = 160f
private const val TILE_COLUMNS_MAX = 5

/** As many tiles side by side as the hub's "Today" has in one column of this width. */
private fun calendarColumns(
    widthDp: Float,
    fontScale: Float,
): Int {
    val gap = SportsBoardDimens.Gap.value
    val room = widthDp - 2 * SportsBoardDimens.Gutter.value + gap
    return (room / (TILE_MIN_DP * fontScale.coerceAtLeast(1f) + gap)).toInt().coerceIn(1, TILE_COLUMNS_MAX)
}

@Composable
private fun CalendarBody(
    days: List<SportsCalendarDayDto>,
    games: List<ScheduleGameDto>,
    pickedDate: String?,
    onPickDate: (String) -> Unit,
    pickedLeague: String?,
    onPickLeague: (String?) -> Unit,
    listState: LazyListState,
    daysListState: LazyListState,
    leaguesListState: LazyListState,
    hideScores: Boolean,
    columns: Int,
    bottomPadding: Dp,
    onOpenGame: (gameId: String) -> Unit,
) {
    val leagues = remember(games) { leagueOptions(games) }
    val activeDate =
        pickedDate?.takeIf { picked -> days.any { it.date == picked } }
            ?: days.firstOrNull()?.date.orEmpty()
    val activeLeague = pickedLeague?.takeIf { picked -> leagues.any { it.id == picked } }
    val rows =
        remember(games, activeDate, activeLeague, columns) {
            games
                .filter { it.day == activeDate && (activeLeague == null || it.league == activeLeague) }
                .distinctBy { it.id }
                .sortedWith(sportsDayOrder(System.currentTimeMillis()))
                .chunked(columns)
        }
    val labels = rememberSportsLabels()
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
        modifier = Modifier.fillMaxSize().testTag(SPORTS_PHONE_CALENDAR_LIST_TAG),
    ) {
        if (days.isNotEmpty()) {
            item(key = "days") {
                CalendarDays(days = days, selected = activeDate, listState = daysListState, onSelect = onPickDate)
            }
        }
        // One league leaves nothing to filter.
        if (leagues.size > 1) {
            item(key = "leagues") {
                CalendarLeagues(
                    leagues = leagues,
                    selected = activeLeague,
                    listState = leaguesListState,
                    onSelect = onPickLeague,
                )
            }
        }
        if (rows.isEmpty()) {
            item(key = "empty") {
                SportsBoardMessage(
                    text = stringResource(R.string.livetv_phone_sports_calendar_empty),
                    icon = Icons.Outlined.CalendarMonth,
                    modifier = Modifier
                        .padding(horizontal = SportsBoardDimens.Gutter)
                        .testTag(SPORTS_PHONE_CALENDAR_EMPTY_TAG),
                )
            }
        }
        items(items = rows, key = { row -> "games:${row.first().id}" }, contentType = { "games" }) { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = SportsBoardDimens.Gutter)
                    .height(IntrinsicSize.Min),
            ) {
                for (game in row) {
                    SportsGameTile(
                        game = game,
                        hideScores = hideScores,
                        labels = labels,
                        onClick = { onOpenGame(game.id) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag(sportsPhoneCalendarGameTag(game.id)),
                    )
                }
                // A short last line keeps its tiles as wide as the others.
                repeat(columns - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun CalendarDays(
    days: List<SportsCalendarDayDto>,
    selected: String,
    listState: LazyListState,
    onSelect: (date: String) -> Unit,
) {
    LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
        contentPadding = PaddingValues(horizontal = SportsBoardDimens.Gutter),
        modifier = Modifier.fillMaxWidth().sportsFadingEdges(listState),
    ) {
        items(items = days, key = { day -> day.date }) { day ->
            CalendarDayChip(
                day = day,
                selected = day.date == selected,
                onClick = { onSelect(day.date) },
                modifier = Modifier.testTag(sportsPhoneCalendarDayTag(day.date)),
            )
        }
    }
}

/** A day with its number of games; a red dot marks one that has a live game. */
@Composable
private fun CalendarDayChip(
    day: SportsCalendarDayDto,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val count = pluralStringResource(R.plurals.livetv_phone_sports_game_count, day.games, day.games)
    val live = if (day.liveGames > 0) stringResource(R.string.livetv_phone_sports_live_count, day.liveGames) else null
    val description = listOfNotNull(calendarDayLabel(day.date, "EEEE, MMMM d"), count, live).joinToString(", ")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .heightIn(min = 60.dp)
            .background(if (selected) SportsBoardColors.CardRaised else SportsBoardColors.Card)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = description }
            .drawBehind {
                if (selected) {
                    val height = SportsBoardDimens.Underline.toPx()
                    drawRect(
                        color = SportsBoardColors.Text,
                        topLeft = Offset(0f, size.height - height),
                        size = Size(size.width, height),
                    )
                }
            }
            .padding(horizontal = 14.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (live != null) SportsLivePulse()
            Text(
                text = calendarDayLabel(day.date, "EEE d").boardCaps(),
                style = SportsBoardType.Title,
                color = if (selected) SportsBoardColors.Text else SportsBoardColors.TextMuted,
                maxLines = 1,
                softWrap = false,
            )
        }
        Text(
            text = count.boardCaps(),
            style = SportsBoardType.Small,
            color = SportsBoardColors.TextMuted,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CalendarLeagues(
    leagues: List<SportsLeagueOption>,
    selected: String?,
    listState: LazyListState,
    onSelect: (leagueId: String?) -> Unit,
) {
    LazyRow(
        state = listState,
        contentPadding = PaddingValues(horizontal = SportsBoardDimens.Gutter),
        modifier = Modifier.fillMaxWidth().sportsFadingEdges(listState).testTag(SPORTS_PHONE_CALENDAR_LEAGUES_TAG),
    ) {
        item(key = "all") {
            SportsBoardTab(
                label = stringResource(R.string.livetv_phone_group_all),
                selected = selected == null,
                onClick = { onSelect(null) },
                modifier = Modifier.testTag(sportsPhoneCalendarLeagueTag(null)),
            )
        }
        items(items = leagues, key = { league -> "league:${league.id}" }) { league ->
            SportsBoardTab(
                label = sportsLeagueCode(league.id, league.name),
                description = league.name,
                selected = selected == league.id,
                onClick = { onSelect(league.id) },
                modifier = Modifier.testTag(sportsPhoneCalendarLeagueTag(league.id)),
            )
        }
    }
}

private fun calendarDayLabel(
    date: String,
    pattern: String,
): String =
    runCatching { DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(LocalDate.parse(date)) }
        .getOrDefault(date)
