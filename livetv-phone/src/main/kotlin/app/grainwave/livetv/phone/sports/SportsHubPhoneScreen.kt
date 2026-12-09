// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.sports.SportsHubEvent
import app.grainwave.livetv.sports.SportsHubRowKind
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Test tag of the calendar button in the hub's header. */
internal const val SPORTS_PHONE_CALENDAR_TAG: String = "sports_phone_calendar"

/** Row id of the "Later today" section, which the hub core does not build. */
internal const val SPORTS_PHONE_LATER_TODAY_ROW_ID: String = "later-today"

internal fun sportsPhoneRowTag(rowId: String): String = "sports_phone_row_$rowId"

internal fun sportsPhoneCardTag(gameId: String): String = "sports_phone_card_$gameId"

/** Test tag of the channel action on the card for [gameId]. */
internal fun sportsPhoneTuneTag(gameId: String): String = "sports_phone_tune_$gameId"

private val SPORTS_PHONE_CARD_WIDTH = 248.dp

/** A hub section as drawn: the core rows plus the phone-side "Later today" section. */
internal data class SportsPhoneRow(
    val id: String,
    val title: String,
    val games: List<ScheduleGameDto>,
)

/**
 * The sections of the hub in display order: the core rows, then "Later today" when any upcoming
 * game starts before the end of today. [zone] decides where "today" ends.
 */
internal fun sportsPhoneRows(
    state: SportsHubUiState,
    nowMs: Long,
    laterTodayTitle: String,
    zone: ZoneId = ZoneId.systemDefault(),
): List<SportsPhoneRow> {
    val rows = state.rows.map { SportsPhoneRow(id = it.id, title = it.label, games = it.games) }
    val later = laterTodayGames(state, nowMs, zone)
    return if (later.isEmpty()) {
        rows
    } else {
        rows + SportsPhoneRow(id = SPORTS_PHONE_LATER_TODAY_ROW_ID, title = laterTodayTitle, games = later)
    }
}

/**
 * Upcoming games (not live, not yet started, start before the next local midnight), soonest first.
 * Built from the league rows, which hold every game, so a followed game is listed here too.
 * Mirrors the TV hub's rule, which keeps the two hubs' "Later today" sections the same.
 */
internal fun laterTodayGames(
    state: SportsHubUiState,
    nowMs: Long,
    zone: ZoneId,
): List<ScheduleGameDto> {
    val endOfDayMs =
        Instant
            .ofEpochMilli(nowMs)
            .atZone(zone)
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()
    return state.rows
        .filter { it.kind == SportsHubRowKind.LEAGUE }
        .flatMap { it.games }
        .distinctBy { it.id }
        .filter { game ->
            val startMs = parseGuideInstantMs(game.startUtc) ?: return@filter false
            !game.onNow &&
                SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE &&
                startMs >= nowMs &&
                startMs < endOfDayMs
        }.sortedBy { parseGuideInstantMs(it.startUtc) ?: Long.MAX_VALUE }
}

/**
 * The sports hub, bound to [viewModel]. OK on a card's channel action tunes the game's first
 * channel ([SportsHubViewModel.tuneGame]); the tune arrives as an event and goes to [onTune].
 * Tapping a card opens the game's detail through [onOpenGame]; [onOpenCalendar] opens the calendar.
 *
 * The screen is visible while composed: its live-score poll starts on entry and stops on exit.
 */
@Composable
internal fun SportsHubPhoneScreen(
    viewModel: SportsHubViewModel,
    onTune: (streamId: Int, channelName: String) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onOpenCalendar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    var notice by remember { mutableStateOf<Int?>(null) }
    val currentOnTune by rememberUpdatedState(onTune)
    val readyMarked = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    DisposableEffect(viewModel) {
        LivePerf.mark("sports_open")
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SportsHubEvent.Tune -> currentOnTune(event.streamId, event.channelName)
                is SportsHubEvent.OfferNextChannel -> currentOnTune(event.streamId, event.channelName)
                is SportsHubEvent.ChannelsExhausted -> notice = R.string.livetv_phone_sports_channels_exhausted
                is SportsHubEvent.NoChannelsAvailable -> notice = R.string.livetv_phone_sports_no_channels
                is SportsHubEvent.RefreshFailed -> notice = R.string.livetv_phone_sports_refresh_failed
                is SportsHubEvent.FollowUpdated ->
                    notice = if (event.following) R.string.livetv_phone_sports_followed else R.string.livetv_phone_sports_unfollowed
                SportsHubEvent.FollowFailed -> notice = R.string.livetv_phone_sports_follow_failed
            }
        }
    }

    SportsHubPhoneContent(
        state = state,
        nowMs = System.currentTimeMillis(),
        laterTodayTitle = stringResource(R.string.livetv_phone_sports_later_today),
        notice = notice?.let { stringResource(it) },
        onTuneGame = { game -> viewModel.tuneGame(game.id) },
        onOpenGame = onOpenGame,
        onOpenCalendar = onOpenCalendar,
        onFirstCardPlaced = {
            if (readyMarked.compareAndSet(false, true)) LivePerf.mark("sports_ready")
        },
        modifier = modifier,
    )
}

/**
 * The stateless body of [SportsHubPhoneScreen]: draws [state] and reports taps. Tests drive it with
 * fixed state and a fixed [nowMs], so nothing here reads a clock or a gateway.
 */
@Composable
internal fun SportsHubPhoneContent(
    state: SportsHubUiState,
    nowMs: Long,
    laterTodayTitle: String,
    notice: String?,
    onTuneGame: (ScheduleGameDto) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onOpenCalendar: () -> Unit,
    modifier: Modifier = Modifier,
    onFirstCardPlaced: () -> Unit = {},
) {
    val rows = remember(state, nowMs, laterTodayTitle) { sportsPhoneRows(state, nowMs, laterTodayTitle) }
    val labels = rememberSportsLabels()

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                onClick = onOpenCalendar,
                modifier = Modifier.heightIn(min = 48.dp).testTag(SPORTS_PHONE_CALENDAR_TAG),
            ) {
                Text(text = stringResource(R.string.livetv_phone_sports_calendar))
            }
            if (notice != null) {
                Text(text = notice, style = MaterialTheme.typography.bodyMedium)
            }
        }

        when {
            state.loading ->
                Text(text = stringResource(R.string.livetv_phone_sports_loading), style = MaterialTheme.typography.bodyLarge)

            rows.isEmpty() && state.error != null ->
                Text(
                    text = stringResource(R.string.livetv_phone_sports_load_error),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error,
                )

            rows.isEmpty() ->
                Text(text = stringResource(R.string.livetv_phone_sports_empty), style = MaterialTheme.typography.bodyLarge)

            else ->
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(items = rows, key = { row -> row.id }) { row ->
                        HubRowSection(
                            row = row,
                            hideScores = state.hideScores,
                            labels = labels,
                            onOpenGame = onOpenGame,
                            onTuneGame = onTuneGame,
                            onFirstCardPlaced = onFirstCardPlaced,
                        )
                    }
                }
        }
    }
}

@Composable
private fun HubRowSection(
    row: SportsPhoneRow,
    hideScores: Boolean,
    labels: SportsLabels,
    onOpenGame: (gameId: String) -> Unit,
    onTuneGame: (ScheduleGameDto) -> Unit,
    onFirstCardPlaced: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().testTag(sportsPhoneRowTag(row.id)),
    ) {
        Text(text = row.title, style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items = row.games, key = { game -> game.id }) { game ->
                SportsPhoneGameCard(
                    game = game,
                    hideScores = hideScores,
                    labels = labels,
                    onOpen = { onOpenGame(game.id) },
                    onTune = { onTuneGame(game) },
                    onPlaced = onFirstCardPlaced,
                )
            }
        }
    }
}

/**
 * One game card. The card opens the detail; its channel action tunes the first channel. The action
 * reads "network - N channels" like the TV hub, and is absent when no channel carries the game.
 */
@Composable
private fun SportsPhoneGameCard(
    game: ScheduleGameDto,
    hideScores: Boolean,
    labels: SportsLabels,
    onOpen: () -> Unit,
    onTune: () -> Unit,
    onPlaced: () -> Unit,
) {
    val away = game.away
    val home = game.home
    val showScore = SportsSpoiler.shouldShowScore(game.state, hideScores = hideScores)
    val upcoming = SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE
    val oddsLine = game.odds?.takeIf { upcoming }
    val network = game.network?.trim()?.takeIf { it.isNotEmpty() }
    val channelsText =
        if (game.channelCount > 0) stringResource(R.string.livetv_phone_sports_card_channels, game.channelCount) else null
    val tuneLabel = listOfNotNull(network, channelsText).joinToString(" - ")
    val leagueLabel = game.leagueName.ifBlank { game.league.uppercase(Locale.ROOT) }

    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.width(SPORTS_PHONE_CARD_WIDTH).testTag(sportsPhoneCardTag(game.id))
            .onGloballyPositioned { onPlaced() },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = leagueLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SportsStatusPill(
                    state = game.state,
                    detail = game.detail,
                    startUtc = game.startUtc,
                    hideScores = hideScores,
                    labels = labels,
                )
            }
            if (away != null && home != null) {
                SportsTeamLine(
                    team = away,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(away, game.state, hideScores = hideScores),
                    hideScores = hideScores,
                    logoSize = 28.dp,
                    useFullName = false,
                )
                SportsTeamLine(
                    team = home,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(home, game.state, hideScores = hideScores),
                    hideScores = hideScores,
                    logoSize = 28.dp,
                    useFullName = false,
                )
            } else {
                Text(text = game.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (oddsLine != null) {
                SportsOddsChip(
                    line = oddsLine,
                    overUnderFormat = stringResource(R.string.livetv_phone_game_odds_over_under),
                )
            }
            if (game.channelCount > 0) {
                TextButton(
                    onClick = onTune,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(sportsPhoneTuneTag(game.id)),
                ) {
                    Text(text = tuneLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
