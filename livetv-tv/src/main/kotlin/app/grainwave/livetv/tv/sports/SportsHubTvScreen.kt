// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvErrorView
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSectionHeader
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.player.LivePerf
import app.grainwave.livetv.sports.SportsHubEvent
import app.grainwave.livetv.sports.SportsHubRowKind
import app.grainwave.livetv.sports.SportsHubUiState
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.tv.sports.components.OddsChip
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.tv.sports.components.SportsPalette
import app.grainwave.livetv.tv.sports.components.StatusPill
import app.grainwave.livetv.tv.sports.components.TeamLine
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** The LivePerf marker written when the first game card of a visit has been placed. */
internal const val SPORTS_READY_MARK: String = "sports_ready"

/** Row id of the "Later today" row, which the hub core does not build. */
internal const val SPORTS_HUB_LATER_TODAY_ROW_ID: String = "later-today"

internal const val SPORTS_HUB_ROOT_TAG: String = "sports_hub_root"
internal const val SPORTS_HUB_CALENDAR_TAG: String = "sports_hub_calendar"
internal const val SPORTS_HUB_FOLLOWED_LIVE_MULTI_VIEW_TAG: String = "sports_hub_followed_live_multi_view"

internal fun sportsHubRowTag(rowId: String): String = "sports_hub_row_$rowId"

internal fun sportsHubCardTag(gameId: String): String = "sports_hub_card_$gameId"

private val HUB_CARD_WIDTH = 256.dp

/** A hub row as drawn: the core rows plus the TV-side "Later today" row. */
internal data class SportsHubDisplayRow(
    val id: String,
    val title: String,
    val games: List<ScheduleGameDto>,
)

/**
 * The rows of the hub in display order: "Live now", "Your teams", one row per league (the core's
 * priority order), then "Later today" when any upcoming game starts before the end of today.
 *
 * "Later today" is built from the league rows, which hold every game, so a game is listed there
 * whether or not it is followed. [zone] decides where "today" ends.
 */
internal fun sportsHubDisplayRows(
    state: SportsHubUiState,
    nowMs: Long,
    laterTodayTitle: String,
    zone: ZoneId = ZoneId.systemDefault(),
): List<SportsHubDisplayRow> {
    val rows = state.rows.map { SportsHubDisplayRow(id = it.id, title = it.label, games = it.games) }
    val later = laterTodayGames(state, nowMs, zone)
    return if (later.isEmpty()) {
        rows
    } else {
        rows + SportsHubDisplayRow(id = SPORTS_HUB_LATER_TODAY_ROW_ID, title = laterTodayTitle, games = later)
    }
}

/** Upcoming games (not live, not yet started, start before the next local midnight), soonest first. */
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

/** The channel picker a long press opens: the game and its channels (null while they load). */
internal data class SportsHubPicker(
    val game: ScheduleGameDto,
    val channels: List<DetailChannelDto>? = null,
)

/**
 * The sports hub, bound to [viewModel].
 *
 * OK on a game tunes its first channel ([SportsHubViewModel.tuneGame]); the tune arrives as
 * [SportsHubEvent.Tune] and goes to [onTune]. A long press opens the channel picker, which lists
 * every channel of the game and offers the game details, Follow team and Set reminder.
 * [onOpenGame] opens the game's detail screen; [onOpenCalendar] opens the multi-day calendar.
 * [loadChannels] reads a game's channels for the picker.
 *
 * The screen is visible while composed: its live-score poll starts on entry and stops on exit.
 * [LivePerf] `sports_ready` is written once per visit, when the first game card is placed.
 */
@Composable
fun SportsHubTvScreen(
    viewModel: SportsHubViewModel,
    onTune: (SportsHubEvent.Tune) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onOpenCalendar: () -> Unit,
    onSetReminder: (game: ScheduleGameDto, channelId: String) -> Unit,
    loadChannels: suspend (gameId: String) -> List<DetailChannelDto>,
    modifier: Modifier = Modifier,
    hidden: HiddenSet = HiddenSet.EMPTY,
    onWatchFollowedLiveMultiView: (() -> Unit)? = null,
    followedLiveMultiViewLoading: Boolean = false,
    externalNotice: String? = null,
) {
    val state by viewModel.state.collectAsState()
    var notice by remember { mutableStateOf<Int?>(null) }
    var picker by remember { mutableStateOf<SportsHubPicker?>(null) }
    val readyMarked = remember { AtomicBoolean(false) }
    val currentOnTune by rememberUpdatedState(onTune)

    DisposableEffect(viewModel) {
        LivePerf.mark("sports_open")
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SportsHubEvent.Tune -> currentOnTune(event)
                is SportsHubEvent.OfferNextChannel ->
                    currentOnTune(
                        SportsHubEvent.Tune(
                            gameId = event.gameId,
                            channelId = event.channelId,
                            channelName = event.channelName,
                            streamId = event.streamId,
                        ),
                    )
                is SportsHubEvent.ChannelsExhausted -> notice = R.string.livetv_sports_channels_exhausted
                is SportsHubEvent.NoChannelsAvailable -> notice = R.string.livetv_sports_no_channels
                is SportsHubEvent.RefreshFailed -> notice = R.string.livetv_sports_refresh_failed
                is SportsHubEvent.FollowUpdated ->
                    notice = if (event.following) R.string.livetv_sports_followed else R.string.livetv_sports_unfollowed
                SportsHubEvent.FollowFailed -> notice = R.string.livetv_sports_follow_failed
            }
        }
    }

    val pickerGameId = picker?.game?.id
    LaunchedEffect(pickerGameId) {
        val gameId = pickerGameId ?: return@LaunchedEffect
        val loaded = loadChannels(gameId)
        picker = picker?.takeIf { it.game.id == gameId }?.copy(channels = loaded)
    }

    SportsHubTvContent(
        state = state,
        nowMs = System.currentTimeMillis(),
        laterTodayTitle = stringResource(R.string.livetv_sports_later_today),
        notice = notice?.let { stringResource(it) } ?: externalNotice,
        onActivate = { game -> viewModel.tuneGame(game.id) },
        onLongPress = { game -> picker = SportsHubPicker(game) },
        onOpenCalendar = onOpenCalendar,
        onFirstCardPlaced = {
            if (readyMarked.compareAndSet(false, true)) LivePerf.mark(SPORTS_READY_MARK)
        },
        modifier = modifier,
        onWatchFollowedLiveMultiView = onWatchFollowedLiveMultiView,
        followedLiveMultiViewLoading = followedLiveMultiViewLoading,
        onRetry = viewModel::refreshNow,
    )

    val playback: SportsPlaybackHelper = koinInject()
    val teamChannels = GatewayFeatureNames.SPORTS_TEAM_CHANNELS in rememberLiveTvGatewayFeatures()
    picker?.let { current ->
        SportsChannelPickerDialog(
            game = current.game,
            channels = current.channels,
            playback = playback,
            teamChannels = teamChannels,
            isFollowed = { team ->
                val key = followKeyFor(team)
                key != null && state.followedTeams.any { it.league == current.game.league && it.teamKey == key }
            },
            onTune = { target ->
                picker = null
                currentOnTune(
                    SportsHubEvent.Tune(
                        gameId = current.game.id,
                        channelId = target.channelId,
                        channelName = target.name,
                        streamId = target.streamId,
                    ),
                )
            },
            onFollowTeam = { team ->
                followKeyFor(team)?.let { key -> viewModel.toggleFollow(league = current.game.league, teamKey = key) }
            },
            onOpenDetails = {
                picker = null
                onOpenGame(current.game.id)
            },
            onSetReminder = { channelId ->
                picker = null
                onSetReminder(current.game, channelId)
            },
            onDismiss = { picker = null },
            hidden = hidden,
        )
    }
}

/**
 * The stateless body of [SportsHubTvScreen]: draws [state] and reports card and button presses.
 * Tests drive it with fixed state and a fixed [nowMs], so nothing here reads a clock or a gateway.
 */
@Composable
internal fun SportsHubTvContent(
    state: SportsHubUiState,
    nowMs: Long,
    laterTodayTitle: String,
    notice: String?,
    onActivate: (ScheduleGameDto) -> Unit,
    onLongPress: (ScheduleGameDto) -> Unit,
    onOpenCalendar: () -> Unit,
    onFirstCardPlaced: () -> Unit,
    modifier: Modifier = Modifier,
    onWatchFollowedLiveMultiView: (() -> Unit)? = null,
    followedLiveMultiViewLoading: Boolean = false,
    onRetry: (() -> Unit)? = null,
) {
    val rows = remember(state, nowMs, laterTodayTitle) { sportsHubDisplayRows(state, nowMs, laterTodayTitle) }
    val palette = rememberHubPalette()
    val labels = rememberHubLabels()
    val firstCard = remember { FocusRequester() }
    val statusFocus = remember { FocusRequester() }
    var initialFocusDone by remember { mutableStateOf(false) }

    val firstFocusableTarget = remember(rows) {
        var found: Pair<String, String>? = null
        for (row in rows) {
            val game = row.games.firstOrNull { !isEndedSportsDeadEnd(it) }
            if (game != null) {
                found = row.id to game.id
                break
            }
        }
        found
    }
    val statusMode = when {
        state.loading -> "loading"
        rows.isEmpty() && state.error != null -> "error"
        rows.isEmpty() -> "empty"
        else -> null
    }

    LaunchedEffect(statusMode) {
        if (statusMode != null) {
            requestFocusWhenAttached { statusFocus }
        }
    }

    // Request initial focus once per screen visit so live-score polls never steal focus from the user.
    LaunchedEffect(firstFocusableTarget != null) {
        if (!initialFocusDone && firstFocusableTarget != null) {
            initialFocusDone = true
            requestFocusWhenAttached { firstCard }
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(LiveTvColors.Background)
                .padding(horizontal = LiveTvDimens.SafeArea, vertical = 16.dp)
                .testTag(SPORTS_HUB_ROOT_TAG),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            LiveTvHeroActionPill(
                label = stringResource(R.string.livetv_sports_calendar),
                icon = Icons.Outlined.CalendarMonth,
                onClick = onOpenCalendar,
                variant = LiveTvPillVariant.Hollow,
                heightOverride = 36.dp,
                horizontalPaddingOverride = 16.dp,
                iconSizeOverride = 16.dp,
                iconLabelSpacingOverride = 6.dp,
                labelStyle = LiveTvType.tabLabel(),
                modifier = Modifier.testTag(SPORTS_HUB_CALENDAR_TAG),
            )
            onWatchFollowedLiveMultiView?.let { openMultiView ->
                LiveTvHeroActionPill(
                    label = stringResource(
                        if (followedLiveMultiViewLoading) {
                            R.string.multi_view_sports_preset_loading
                        } else {
                            R.string.multi_view_sports_preset_followed_live
                        },
                    ),
                    icon = Icons.Outlined.GridView,
                    onClick = openMultiView,
                    enabled = !followedLiveMultiViewLoading,
                    variant = LiveTvPillVariant.Hollow,
                    heightOverride = 36.dp,
                    horizontalPaddingOverride = 16.dp,
                    iconSizeOverride = 16.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.testTag(SPORTS_HUB_FOLLOWED_LIVE_MULTI_VIEW_TAG),
                )
            }
            if (notice != null) {
                Text(
                    text = notice,
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.SecondaryText,
                )
            }
        }

        when {
            state.loading ->
                LiveTvLoadingView(
                    message = stringResource(R.string.livetv_sports_loading),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .focusRequester(statusFocus)
                        .focusable(),
                )

            rows.isEmpty() && state.error != null ->
                LiveTvErrorView(
                    message = stringResource(R.string.livetv_sports_load_error),
                    retryLabel = if (onRetry != null) stringResource(R.string.livetv_sports_retry) else null,
                    onRetry = onRetry,
                    retryFocusRequester = if (onRetry != null) statusFocus else null,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(if (onRetry == null) Modifier.focusRequester(statusFocus).focusable() else Modifier),
                )

            rows.isEmpty() ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(if (onRetry == null) Modifier.focusRequester(statusFocus).focusable() else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_sports_empty),
                            style = LiveTvType.dialogBody(),
                            color = LiveTvColors.SecondaryText,
                        )
                        if (onRetry != null) {
                            LiveTvHeroActionPill(
                                label = stringResource(R.string.livetv_sports_retry),
                                onClick = onRetry,
                                variant = LiveTvPillVariant.Hollow,
                                focusRequester = statusFocus,
                            )
                        }
                    }
                }

            else ->
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(bottom = LiveTvDimens.SafeAreaVertical),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    itemsIndexed(items = rows, key = { _, row -> row.id }) { rowIndex, row ->
                        val firstGameInRow = if (firstFocusableTarget?.first == row.id) firstFocusableTarget.second else null
                        HubRowSection(
                            row = row,
                            isFirstRow = rowIndex == 0,
                            firstFocusableGameId = firstGameInRow,
                            hideScores = state.hideScores,
                            palette = palette,
                            labels = labels,
                            firstCard = firstCard,
                            onActivate = onActivate,
                            onLongPress = onLongPress,
                            onFirstCardPlaced = onFirstCardPlaced,
                        )
                    }
                }
        }
    }
}

@Composable
private fun HubRowSection(
    row: SportsHubDisplayRow,
    isFirstRow: Boolean,
    firstFocusableGameId: String?,
    hideScores: Boolean,
    palette: SportsPalette,
    labels: SportsLabels,
    firstCard: FocusRequester,
    onActivate: (ScheduleGameDto) -> Unit,
    onLongPress: (ScheduleGameDto) -> Unit,
    onFirstCardPlaced: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().testTag(sportsHubRowTag(row.id)),
    ) {
        LiveTvSectionHeader(title = row.title)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 6.dp),
        ) {
            itemsIndexed(items = row.games, key = { _, game -> game.id }) { index, game ->
                val isFirstCard = isFirstRow && index == 0
                val isInitialFocusTarget = firstFocusableGameId != null && game.id == firstFocusableGameId
                SportsGameCard(
                    game = game,
                    hideScores = hideScores,
                    palette = palette,
                    labels = labels,
                    focusRequester = if (isInitialFocusTarget) firstCard else null,
                    onFirstPlaced = if (isFirstCard) onFirstCardPlaced else null,
                    onActivate = onActivate,
                    onLongPress = onLongPress,
                )
            }
        }
    }
}

/** True when a game has ended and carries no channels, so pressing OK on it would be a dead end. */
private fun isEndedSportsDeadEnd(game: ScheduleGameDto): Boolean =
    SportsContract.normalizeGameState(game.state) == SportsContract.STATE_POST && game.channelCount == 0

/** Press state of one card's OK key: a short press activates, a held one long-presses. */
private class CardPress {
    var job: Job? = null
    var longPressed: Boolean = false
}

@Composable
private fun SportsGameCard(
    game: ScheduleGameDto,
    hideScores: Boolean,
    palette: SportsPalette,
    labels: SportsLabels,
    focusRequester: FocusRequester?,
    onFirstPlaced: (() -> Unit)?,
    onActivate: (ScheduleGameDto) -> Unit,
    onLongPress: (ScheduleGameDto) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val press = remember { CardPress() }
    val currentActivate by rememberUpdatedState(onActivate)
    val currentLongPress by rememberUpdatedState(onLongPress)
    val longPressTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    DisposableEffect(press) {
        onDispose {
            press.job?.cancel()
            press.job = null
            press.longPressed = false
        }
    }
    val away = game.away
    val home = game.home
    val showScore = SportsSpoiler.shouldShowScore(game.state, hideScores = hideScores)
    val upcoming = SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE
    val deadEnd = isEndedSportsDeadEnd(game)
    val oddsLine = game.odds?.takeIf { upcoming }
    val footer = hubCardFooter(game)

    var cardModifier: Modifier = Modifier
        .width(HUB_CARD_WIDTH)
        .alpha(if (deadEnd) 0.55f else 1f)
        .testTag(sportsHubCardTag(game.id))
    focusRequester?.let { cardModifier = cardModifier.focusRequester(it) }
    // The lambda is created outside the conditional below: one created inside it sits behind that condition
    // in the compiler's memoization slots, and onFirstPlaced turns on and off as the first card changes while
    // this card stays composed.
    val firstPlacedCallback: (LayoutCoordinates) -> Unit = { onFirstPlaced?.invoke() }
    onFirstPlaced?.let { cardModifier = cardModifier.onPlaced(firstPlacedCallback) }

    val shape = LiveTvShapes.CardShape
    Surface(
        onClick = { currentActivate(game) },
        enabled = !deadEnd,
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = LiveTvColors.CardRest,
            contentColor = LiveTvColors.Paper,
            focusedContainerColor = LiveTvColors.CardFocusedFill,
            focusedContentColor = LiveTvColors.Paper,
            pressedContainerColor = LiveTvColors.CardFocusedFill,
            pressedContentColor = LiveTvColors.Paper,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, LiveTvColors.CardBorder), shape = shape),
            focusedBorder = Border(BorderStroke(2.dp, LiveTvColors.CardFocusBorder), shape = shape),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        glow = ClickableSurfaceDefaults.glow(
            focusedGlow = Glow(
                elevationColor = LiveTvColors.CardShadow,
                elevation = 12.dp,
            ),
        ),
        modifier =
            cardModifier
                .onFocusChanged { focusState ->
                    if (!focusState.isFocused) {
                        press.job?.cancel()
                        press.job = null
                        press.longPressed = false
                    }
                }
                .onPreviewKeyEvent { event ->
                if (event.key != Key.DirectionCenter && event.key != Key.Enter) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        val native = event.nativeKeyEvent
                        if (native.repeatCount == 0 && !native.isLongPress) {
                            press.job?.cancel()
                            press.longPressed = false
                            press.job =
                                scope.launch {
                                    delay(longPressTimeoutMs)
                                    press.longPressed = true
                                    currentLongPress(game)
                                }
                        } else if (!press.longPressed) {
                            press.job?.cancel()
                            press.job = null
                            press.longPressed = true
                            currentLongPress(game)
                        }
                    }

                    KeyEventType.KeyUp -> {
                        press.job?.cancel()
                        press.job = null
                        if (!press.longPressed) currentActivate(game)
                    }

                    else -> return@onPreviewKeyEvent false
                }
                true
            },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = game.leagueName.ifBlank { game.league.uppercase() },
                    style = LiveTvType.time(),
                    color = LiveTvColors.SecondaryText,
                    maxLines = 1,
                )
                StatusPill(
                    state = game.state,
                    detail = game.detail,
                    startUtc = game.startUtc,
                    hideScores = hideScores,
                    labels = labels,
                    palette = palette,
                )
            }
            if (away != null && home != null) {
                TeamLine(
                    team = away,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(away, game.state, hideScores = hideScores),
                    hideScores = hideScores,
                    palette = palette,
                    logoSize = 28.dp,
                )
                TeamLine(
                    team = home,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(home, game.state, hideScores = hideScores),
                    hideScores = hideScores,
                    palette = palette,
                    logoSize = 28.dp,
                )
            } else {
                Text(
                    text = game.title,
                    style = LiveTvType.optionRow(),
                    fontWeight = FontWeight.SemiBold,
                    color = LiveTvColors.Paper,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (oddsLine != null) {
                OddsChip(
                    line = oddsLine,
                    overUnderFormat = stringResource(R.string.livetv_game_odds_over_under_format),
                    palette = palette,
                )
            }
            if (footer != null) {
                Text(
                    text = footer,
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The card's footer: the network and how many channels carry the game, when either is known. */
@Composable
private fun hubCardFooter(game: ScheduleGameDto): String? {
    val network = game.network?.trim()?.takeIf { it.isNotEmpty() }
    val channels =
        if (game.channelCount > 0) stringResource(R.string.livetv_sports_card_channels, game.channelCount) else null
    return listOfNotNull(network, channels).joinToString(" - ").takeIf { it.isNotEmpty() }
}

@Composable
private fun rememberHubPalette(): SportsPalette =
    SportsPalette(
        onSurface = LiveTvColors.Paper,
        onSurfaceVariant = LiveTvColors.SecondaryText,
        surfaceVariant = Color.White.copy(alpha = 0.10f),
        live = LiveTvColors.Stop,
        onLive = Color.White,
    )

@Composable
private fun rememberHubLabels(): SportsLabels =
    SportsLabels(
        live = stringResource(R.string.livetv_game_status_live),
        liveHidden = stringResource(R.string.livetv_game_status_live_hidden),
        final = stringResource(R.string.livetv_game_status_final),
        postponed = stringResource(R.string.livetv_game_status_postponed),
        canceled = stringResource(R.string.livetv_game_status_canceled),
        delayed = stringResource(R.string.livetv_game_status_delayed),
        tbd = stringResource(R.string.livetv_game_status_tbd),
    )
