// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvErrorState
import app.grainwave.livetv.phone.ui.LiveTvLoadingState
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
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
import kotlinx.coroutines.delay

/** Test tag of the calendar button in the hub's header. */
internal const val SPORTS_PHONE_CALENDAR_TAG: String = "sports_phone_calendar"

/** Row id of the "Later today" section, which the hub core does not build. */
internal const val SPORTS_PHONE_LATER_TODAY_ROW_ID: String = "later-today"

internal fun sportsPhoneRowTag(rowId: String): String = "sports_phone_row_$rowId"

internal fun sportsPhoneCardTag(gameId: String): String = "sports_phone_card_$gameId"

/** Test tag of the channel action on the card for [gameId]. */
internal fun sportsPhoneTuneTag(gameId: String): String = "sports_phone_tune_$gameId"

private val SPORTS_PHONE_CARD_WIDTH = 256.dp
private const val SPORTS_NOW_TICK_MS: Long = 30_000L

/** A hub section as drawn: the core rows plus the phone-side "Later today" section. */
internal data class SportsPhoneRow(
    val id: String,
    val title: String,
    val games: List<ScheduleGameDto>,
)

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

    val nowMs by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(SPORTS_NOW_TICK_MS)
        }
    }

    SportsHubPhoneContent(
        state = state,
        nowMs = nowMs,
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
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)

    Column(
        modifier = modifier.fillMaxSize().padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LiveTvControlPill(
                label = stringResource(R.string.livetv_phone_sports_calendar),
                icon = Icons.Outlined.CalendarMonth,
                onClick = onOpenCalendar,
                modifier = Modifier.testTag(SPORTS_PHONE_CALENDAR_TAG),
            )
            if (notice != null) {
                Text(
                    text = notice,
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        when {
            state.loading -> LiveTvLoadingState(modifier = Modifier.padding(bottom = bottomPadding))

            rows.isEmpty() && state.error != null -> LiveTvErrorState(
                message = stringResource(R.string.livetv_phone_sports_load_error),
                modifier = Modifier.padding(bottom = bottomPadding),
            )

            rows.isEmpty() -> LiveTvEmptyState(
                title = stringResource(R.string.livetv_phone_sports_empty),
                icon = Icons.Outlined.LiveTv,
                modifier = Modifier.padding(bottom = bottomPadding),
            )

            else ->
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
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
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().testTag(sportsPhoneRowTag(row.id)),
    ) {
        Text(
            text = row.title,
            style = LiveTvPhoneText.TitleBold,
            color = LiveTvPhoneColors.OnSurface,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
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
        shape = RoundedCornerShape(16.dp),
        color = LiveTvPhoneColors.GroupedCell,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
        modifier = Modifier
            .width(SPORTS_PHONE_CARD_WIDTH)
            .testTag(sportsPhoneCardTag(game.id))
            .onGloballyPositioned { onPlaced() },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = leagueLabel,
                    style = LiveTvPhoneText.Subheadline.copy(fontWeight = FontWeight.SemiBold),
                    color = LiveTvPhoneColors.SecondaryText,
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
                Text(
                    text = game.title,
                    style = LiveTvPhoneText.Headline,
                    color = LiveTvPhoneColors.OnSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (oddsLine != null) {
                SportsOddsChip(
                    line = oddsLine,
                    overUnderFormat = stringResource(R.string.livetv_phone_game_odds_over_under),
                )
            }
            if (game.channelCount > 0) {
                LiveTvControlPill(
                    label = tuneLabel,
                    icon = Icons.Outlined.PlayArrow,
                    onClick = onTune,
                    modifier = Modifier.testTag(sportsPhoneTuneTag(game.id)),
                )
            }
        }
    }
}
