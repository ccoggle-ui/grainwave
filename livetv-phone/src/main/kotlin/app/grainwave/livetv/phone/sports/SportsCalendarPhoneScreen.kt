// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarDayDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvErrorState
import app.grainwave.livetv.phone.ui.LiveTvFilterChip
import app.grainwave.livetv.phone.ui.LiveTvLoadingState
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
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
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)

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

        PhoneCalendarLoad.Loading -> Column(modifier = modifier.fillMaxSize()) {
            SportsBackRow(title = stringResource(R.string.livetv_phone_sports_calendar), onBack = onBack)
            LiveTvLoadingState(modifier = Modifier.padding(bottom = bottomPadding))
        }

        PhoneCalendarLoad.Failed -> Column(modifier = modifier.fillMaxSize()) {
            SportsBackRow(title = stringResource(R.string.livetv_phone_sports_calendar), onBack = onBack)
            LiveTvErrorState(
                message = stringResource(R.string.livetv_phone_sports_load_error),
                modifier = Modifier.padding(bottom = bottomPadding),
            )
        }
    }
}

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
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SportsBackRow(title = stringResource(R.string.livetv_phone_sports_calendar), onBack = onBack)

        if (days.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(items = days, key = { day -> day.date }) { day ->
                    LiveTvFilterChip(
                        label = stringResource(
                            R.string.livetv_phone_sports_day_count,
                            calendarDayLabel(day.date),
                            day.games,
                        ),
                        selected = day.date == activeDate,
                        onClick = { pickedDate = day.date },
                        role = Role.Tab,
                        modifier = Modifier.testTag(sportsPhoneCalendarDayTag(day.date)),
                    )
                }
            }
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            modifier = Modifier.fillMaxWidth().testTag(SPORTS_PHONE_CALENDAR_LEAGUES_TAG),
        ) {
            item(key = "all") {
                LiveTvFilterChip(
                    label = stringResource(R.string.livetv_phone_group_all),
                    selected = activeLeague == null,
                    onClick = { pickedLeague = null },
                    modifier = Modifier.testTag(sportsPhoneCalendarLeagueTag(null)),
                )
            }
            items(items = leagues, key = { league -> league.id }) { league ->
                LiveTvFilterChip(
                    label = league.name,
                    selected = activeLeague == league.id,
                    onClick = { pickedLeague = league.id },
                    modifier = Modifier.testTag(sportsPhoneCalendarLeagueTag(league.id)),
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (dayGames.isEmpty()) {
                LiveTvEmptyState(
                    title = stringResource(R.string.livetv_phone_sports_calendar_empty),
                    icon = Icons.Outlined.CalendarMonth,
                    modifier = Modifier
                        .padding(bottom = bottomPadding)
                        .testTag(SPORTS_PHONE_CALENDAR_EMPTY_TAG),
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomPadding),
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
        shape = RoundedCornerShape(16.dp),
        color = LiveTvPhoneColors.GroupedCell,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth().testTag(sportsPhoneCalendarGameTag(game.id)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(14.dp),
        ) {
            val formatStart = rememberSportsStartFormatter()
            Text(
                text = formatStart(game.startUtc) ?: labels.tbd,
                style = LiveTvPhoneText.TimeTabular,
                color = LiveTvPhoneColors.SecondaryText,
                maxLines = 1,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                Text(
                    text = leagueLabel,
                    style = LiveTvPhoneText.Caption,
                    color = LiveTvPhoneColors.SecondaryText,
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
                        style = LiveTvPhoneText.Headline,
                        color = LiveTvPhoneColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SportsStatusPill(
                    state = game.state,
                    detail = game.detail,
                    startUtc = game.startUtc,
                    hideScores = hideScores,
                    labels = labels,
                )
                Text(
                    text = stringResource(R.string.livetv_phone_sports_calendar_channels, game.channelCount),
                    style = LiveTvPhoneText.Caption.copy(fontFeatureSettings = "tnum"),
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun calendarDayLabel(date: String): String =
    runCatching { DateTimeFormatter.ofPattern("EEE d", Locale.getDefault()).format(LocalDate.parse(date)) }
        .getOrDefault(date)
