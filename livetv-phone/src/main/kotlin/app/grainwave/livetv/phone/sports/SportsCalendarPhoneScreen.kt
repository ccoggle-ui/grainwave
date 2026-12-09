// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.leagueOptions
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Test tag of the empty-day message. */
internal const val SPORTS_PHONE_CALENDAR_EMPTY_TAG: String = "sports_phone_calendar_empty"

/** Test tag of the league chip row. */
internal const val SPORTS_PHONE_CALENDAR_LEAGUES_TAG: String = "sports_phone_calendar_leagues"

internal fun sportsPhoneCalendarDayTag(date: String): String = "sports_phone_calendar_day_$date"

/** Test tag of the league chip for [leagueId]; null is the "All" chip. */
internal fun sportsPhoneCalendarLeagueTag(leagueId: String?): String =
    "sports_phone_calendar_league_${leagueId ?: "all"}"

internal fun sportsPhoneCalendarGameTag(gameId: String): String = "sports_phone_calendar_game_$gameId"

/** Days the calendar strip shows: today plus the next six. */
private const val CALENDAR_DAYS: Int = 7

/** What the calendar route has to show while it loads. */
internal sealed interface PhoneCalendarLoad {
    /** The calendar and schedule reads are in flight. */
    data object Loading : PhoneCalendarLoad

    /** The calendar read failed, or no schedule is available to list games from. */
    data object Failed : PhoneCalendarLoad

    /** [days] is `/sports/calendar` (today to +6); [games] are the schedule's games on those days. */
    data class Loaded(
        val days: List<SportsCalendarDayDto>,
        val games: List<ScheduleGameDto>,
    ) : PhoneCalendarLoad
}

/**
 * Loads what the phone calendar draws: the per-day counts from `/sports/calendar` and the games from
 * the shared schedule. Each game is placed on the device-local day of its start, so the strip's
 * counts and the listed games agree. A failed schedule refresh falls back to the schedule already
 * held. Mirrors the TV calendar loader, which lives in `:livetv-tv` and cannot be shared here.
 */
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

/** The device-local day ([zone]) a game starts on, or the payload's `day` when the start does not parse. */
private fun localDay(
    game: ScheduleGameDto,
    zone: ZoneId,
): String =
    parseGuideInstantMs(game.startUtc)
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() }
        ?: game.day

/** The calendar route: loads once on entry, then shows the calendar, a loading line, or an error line. */
@Composable
internal fun SportsCalendarPhoneRoute(
    source: SportsSource,
    preferences: LiveTvPreferences,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var load by remember(source) { mutableStateOf<PhoneCalendarLoad>(PhoneCalendarLoad.Loading) }
    LaunchedEffect(source) { load = loadPhoneCalendar(source) }
    val hideScores by preferences.hideSportsScores.collectAsState(initial = preferences.current.hideSportsScores)

    when (val current = load) {
        is PhoneCalendarLoad.Loaded ->
            SportsCalendarPhoneScreen(
                days = current.days,
                games = current.games,
                hideScores = hideScores,
                onOpenGame = onOpenGame,
                onBack = onBack,
                modifier = modifier,
            )

        PhoneCalendarLoad.Loading, PhoneCalendarLoad.Failed -> Column(modifier = modifier.fillMaxSize()) {
            SportsBackRow(title = stringResource(R.string.livetv_phone_sports_calendar), onBack = onBack)
            Text(
                text = stringResource(
                    if (current == PhoneCalendarLoad.Loading) {
                        R.string.livetv_phone_sports_loading
                    } else {
                        R.string.livetv_phone_sports_load_error
                    },
                ),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

/**
 * The multi-day sports calendar: a day strip (today to +6), league chips, and the games of the
 * selected day with their start time, status and channel count. Scores follow [hideScores].
 */
@Composable
internal fun SportsCalendarPhoneScreen(
    days: List<SportsCalendarDayDto>,
    games: List<ScheduleGameDto>,
    hideScores: Boolean,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val leagues = remember(games) { leagueOptions(games) }
    var pickedDate by remember(days) { mutableStateOf<String?>(null) }
    var pickedLeague by remember(leagues) { mutableStateOf<String?>(null) }
    val activeDate =
        pickedDate?.takeIf { picked -> days.any { it.date == picked } }
            ?: days.firstOrNull()?.date.orEmpty()
    val activeLeague = pickedLeague?.takeIf { picked -> leagues.any { it.id == picked } }
    val dayGames =
        remember(games, activeDate, activeLeague) {
            games
                .filter { it.day == activeDate && (activeLeague == null || it.league == activeLeague) }
                .sortedBy { parseGuideInstantMs(it.startUtc) ?: Long.MAX_VALUE }
        }
    val labels = rememberSportsLabels()

    Column(
        modifier = modifier.fillMaxSize().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SportsBackRow(title = stringResource(R.string.livetv_phone_sports_calendar), onBack = onBack)

        if (days.isNotEmpty()) {
            val selectedIndex = days.indexOfFirst { it.date == activeDate }.coerceAtLeast(0)
            ScrollableTabRow(selectedTabIndex = selectedIndex, edgePadding = 12.dp) {
                days.forEach { day ->
                    Tab(
                        selected = day.date == activeDate,
                        onClick = { pickedDate = day.date },
                        modifier = Modifier.testTag(sportsPhoneCalendarDayTag(day.date)),
                        text = {
                            Text(
                                text = stringResource(
                                    R.string.livetv_phone_sports_day_count,
                                    calendarDayLabel(day.date),
                                    day.games,
                                ),
                            )
                        },
                    )
                }
            }
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.fillMaxWidth().testTag(SPORTS_PHONE_CALENDAR_LEAGUES_TAG),
        ) {
            item(key = "all") {
                FilterChip(
                    selected = activeLeague == null,
                    onClick = { pickedLeague = null },
                    label = { Text(text = stringResource(R.string.livetv_phone_group_all)) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(sportsPhoneCalendarLeagueTag(null)),
                )
            }
            items(items = leagues, key = { league -> league.id }) { league ->
                FilterChip(
                    selected = activeLeague == league.id,
                    onClick = { pickedLeague = league.id },
                    label = { Text(text = league.name) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(sportsPhoneCalendarLeagueTag(league.id)),
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (dayGames.isEmpty()) {
                Text(
                    text = stringResource(R.string.livetv_phone_sports_calendar_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(16.dp).testTag(SPORTS_PHONE_CALENDAR_EMPTY_TAG),
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items = dayGames, key = { game -> game.id }) { game ->
                        CalendarGameRowPhone(
                            game = game,
                            hideScores = hideScores,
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
private fun CalendarGameRowPhone(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    onOpen: () -> Unit,
) {
    val away = game.away
    val home = game.home
    val showScore = SportsSpoiler.shouldShowScore(game.state, hideScores)
    val leagueLabel = game.leagueName.ifBlank { game.league.uppercase(Locale.ROOT) }
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag(sportsPhoneCalendarGameTag(game.id)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) {
            Text(
                text = sportsPhoneStart(game.startUtc) ?: labels.tbd,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                Text(
                    text = leagueLabel,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (away != null && home != null) {
                    SportsTeamLine(
                        team = away,
                        showScore = showScore,
                        isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(away, game.state, hideScores),
                        hideScores = hideScores,
                        logoSize = 24.dp,
                        useFullName = true,
                    )
                    SportsTeamLine(
                        team = home,
                        showScore = showScore,
                        isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(home, game.state, hideScores),
                        hideScores = hideScores,
                        logoSize = 24.dp,
                        useFullName = true,
                    )
                } else {
                    Text(
                        text = game.title,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SportsStatusPill(
                state = game.state,
                detail = game.detail,
                startUtc = game.startUtc,
                hideScores = hideScores,
                labels = labels,
            )
            Text(
                text = stringResource(R.string.livetv_phone_sports_calendar_channels, game.channelCount),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

/** Short day label such as "Sun 6", or the raw date when it does not parse. */
private fun calendarDayLabel(date: String): String =
    runCatching { DateTimeFormatter.ofPattern("EEE d", Locale.getDefault()).format(LocalDate.parse(date)) }
        .getOrDefault(date)
