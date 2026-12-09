// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.GameDetailViewModel
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.OddsChip
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.tv.sports.components.SportsPalette
import app.grainwave.livetv.tv.sports.components.StatusPill
import app.grainwave.livetv.tv.sports.components.TeamLine
import app.grainwave.livetv.tv.sports.components.formatSportsStart
import app.grainwave.livetv.tv.sports.components.oddsOverUnderText
import app.grainwave.livetv.tv.sports.components.oddsSpreadText
import java.util.Locale

/** Test tag of the Reveal action shown while scores are hidden for this game. */
internal const val GAME_DETAIL_REVEAL_TAG: String = "livetv_game_reveal"

/** Test tag of the channel row at [index] in the Watch on list. */
internal fun gameDetailChannelTag(index: Int): String = "livetv_game_channel_$index"

/**
 * The game detail screen, bound to [viewModel].
 *
 * The screen drives the view model: it keeps live scores polling while visible, starts tunes and
 * follow writes, and reveals a game's scores. The callbacks are notifications for the route:
 * [onTune] gets the channel id after the tune was requested, [onFollowToggle] gets the team key
 * after its write was requested. Playback, tune fallbacks and follow outcomes arrive on
 * `viewModel.events`, which the route must collect. [reminded] says whether a reminder exists for
 * this game; reminders are owned by the route, not by this view model.
 */
@Composable
fun GameDetailTvScreen(
    viewModel: GameDetailViewModel,
    onTune: (channelId: String) -> Unit,
    onFollowToggle: (teamKey: String) -> Unit,
    onRemind: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    reminded: Boolean = false,
) {
    val state by viewModel.state.collectAsState()
    DisposableEffect(viewModel) {
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }
    GameDetailTvContent(
        state = state,
        reminded = reminded,
        onTuneChannel = { channel ->
            viewModel.playChannel(channel)
            onTune(channel.id)
        },
        onToggleFollow = { team ->
            viewModel.toggleFollow(team)
            followKeyFor(team)?.let(onFollowToggle)
        },
        onRemind = onRemind,
        onReveal = viewModel::revealScores,
        onBack = onBack,
        onRetry = viewModel::retry,
        modifier = modifier,
    )
}

/**
 * The stateless body of [GameDetailTvScreen]: draws [state] and reports taps. Tests drive it with
 * fixed state, so nothing here needs a view model, a gateway or a clock.
 */
@Composable
internal fun GameDetailTvContent(
    state: GameDetailUiState,
    reminded: Boolean,
    onTuneChannel: (DetailChannelDto) -> Unit,
    onToggleFollow: (ScheduleTeamDto) -> Unit,
    onRemind: () -> Unit,
    onReveal: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = rememberSportsPalette()
    val labels = rememberSportsLabels()
    val actions = DetailActions(onTuneChannel, onToggleFollow, onRemind, onReveal, onBack)
    when (val detail = state.detail) {
        GameDetailLoadState.Loading ->
            Box(modifier = modifier.fillMaxSize().padding(24.dp)) {
                Text(text = stringResource(R.string.livetv_game_loading))
            }

        is GameDetailLoadState.Error ->
            GameDetailErrorBlock(
                error = detail.error,
                onRetry = onRetry,
                onBack = onBack,
                modifier = modifier,
            )

        is GameDetailLoadState.Ready ->
            GameDetailReady(
                state = state,
                game = detail.detail.game,
                reminded = reminded,
                palette = palette,
                labels = labels,
                actions = actions,
                modifier = modifier,
            )
    }
}

/** The screen's tap handlers, bundled so the sections take one parameter rather than six. */
private data class DetailActions(
    val onTuneChannel: (DetailChannelDto) -> Unit,
    val onToggleFollow: (ScheduleTeamDto) -> Unit,
    val onRemind: () -> Unit,
    val onReveal: () -> Unit,
    val onBack: () -> Unit,
)

@Composable
private fun rememberSportsPalette(): SportsPalette {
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
private fun rememberSportsLabels(): SportsLabels =
    SportsLabels(
        live = stringResource(R.string.livetv_game_status_live),
        liveHidden = stringResource(R.string.livetv_game_status_live_hidden),
        final = stringResource(R.string.livetv_game_status_final),
        postponed = stringResource(R.string.livetv_game_status_postponed),
        canceled = stringResource(R.string.livetv_game_status_canceled),
        delayed = stringResource(R.string.livetv_game_status_delayed),
        tbd = stringResource(R.string.livetv_game_status_tbd),
    )

@Composable
private fun GameDetailErrorBlock(
    error: SportsError,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { retryFocus.requestFocus() }
    }
    val message =
        stringResource(
            if (error == SportsError.NotReady) {
                R.string.livetv_game_detail_not_ready
            } else {
                R.string.livetv_game_detail_load_error
            },
        )
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 48.dp).testTag("livetv_game_error"),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.error,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRetry, modifier = Modifier.focusRequester(retryFocus)) {
                Text(text = stringResource(R.string.livetv_game_retry))
            }
            Button(onClick = onBack) {
                Text(text = stringResource(R.string.livetv_game_back))
            }
        }
    }
}

@Composable
private fun GameDetailReady(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    reminded: Boolean,
    palette: SportsPalette,
    labels: SportsLabels,
    actions: DetailActions,
    modifier: Modifier = Modifier,
) {
    val firstChannel = remember { FocusRequester() }
    LaunchedEffect(game.id, state.channels.isNotEmpty()) {
        if (state.channels.isNotEmpty()) {
            withFrameNanos { }
            runCatching { firstChannel.requestFocus() }
        }
    }
    val metadata =
        listOfNotNull(networkLabel(game, state.broadcasts), venueLabel(state.venue))
            .joinToString(" - ")

    LazyColumn(
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize().testTag("livetv_game_detail_list"),
    ) {
        item(key = "header") {
            GameHeader(
                state = state,
                game = game,
                metadata = metadata,
                reminded = reminded,
                palette = palette,
                labels = labels,
                actions = actions,
            )
        }

        item(key = "watch_on") {
            Text(
                text = stringResource(R.string.livetv_game_watch_on),
                style = MaterialTheme.typography.titleLarge,
            )
        }

        if (state.channels.isEmpty()) {
            item(key = "no_channels") {
                val pending =
                    SportsContract.normalizeAvailability(game.availability) == SportsContract.AVAILABILITY_PENDING
                Text(
                    text =
                        stringResource(
                            if (pending) R.string.livetv_game_channels_pending else R.string.livetv_game_no_channels,
                        ),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("livetv_game_no_channels"),
                )
            }
        } else {
            itemsIndexed(
                items = state.channels,
                key = { index, channel -> "$index:${channel.id}" },
            ) { index, channel ->
                ChannelRow(
                    channel = channel,
                    index = index,
                    onTune = { actions.onTuneChannel(channel) },
                    focusRequester = if (index == 0) firstChannel else null,
                )
            }
        }

        state.venue?.let { venue ->
            item(key = "venue") {
                SectionCard(palette = palette) {
                    Text(
                        text = stringResource(R.string.livetv_game_venue),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = listOfNotNull(venue.name.trim().takeIf { it.isNotEmpty() }, venue.city?.trim()?.takeIf { it.isNotEmpty() })
                            .joinToString(", "),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }

        if (state.odds != OddsSectionState.Disabled) {
            item(key = "odds") {
                OddsBlock(game = game, odds = state.odds, palette = palette)
            }
        }
    }
}

@Composable
private fun GameHeader(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    metadata: String,
    reminded: Boolean,
    palette: SportsPalette,
    labels: SportsLabels,
    actions: DetailActions,
) {
    val masked = !state.showScores
    val showScore = SportsSpoiler.shouldShowScore(game.state, hideScores = masked)
    // Reveal is offered only when the preference hides a score that would otherwise be drawn.
    val canReveal =
        state.hideScores && !state.revealing && SportsSpoiler.shouldShowScore(game.state, hideScores = false)
    val showRemind = SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE
    val away = game.away
    val home = game.home
    val oddsLine = (state.odds as? OddsSectionState.Available)?.line
    val leagueLabel = game.leagueName.ifBlank { game.league.uppercase(Locale.ROOT) }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .background(palette.surfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                .padding(20.dp)
                .testTag("livetv_game_header"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            BasicText(
                text = leagueLabel,
                style = TextStyle(color = palette.onSurfaceVariant, fontSize = 14.sp, fontWeight = FontWeight.Bold),
                maxLines = 1,
            )
            StatusPill(
                state = game.state,
                detail = game.detail,
                startUtc = game.startUtc,
                hideScores = masked,
                labels = labels,
                palette = palette,
            )
            if (metadata.isNotEmpty()) {
                BasicText(
                    text = metadata,
                    style = TextStyle(color = palette.onSurfaceVariant, fontSize = 14.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (oddsLine != null && SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE) {
                OddsChip(
                    line = oddsLine,
                    overUnderFormat = stringResource(R.string.livetv_game_odds_over_under_format),
                    palette = palette,
                )
            }
        }

        if (away != null && home != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TeamLine(
                    team = away,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(away, game.state, hideScores = masked),
                    hideScores = masked,
                    palette = palette,
                    logoSize = 36.dp,
                    useFullName = true,
                )
                TeamLine(
                    team = home,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(home, game.state, hideScores = masked),
                    hideScores = masked,
                    palette = palette,
                    logoSize = 36.dp,
                    useFullName = true,
                )
            }
        } else {
            BasicText(
                text = game.title,
                style = TextStyle(color = palette.onSurface, fontSize = 24.sp, fontWeight = FontWeight.Bold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Button(onClick = actions.onBack) {
                Text(text = stringResource(R.string.livetv_game_back))
            }
            if (away != null && followKeyFor(away) != null) {
                val following = state.isFollowed(away)
                Button(
                    onClick = { actions.onToggleFollow(away) },
                    modifier = Modifier.testTag("livetv_game_follow_away"),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (following) R.string.livetv_game_action_unfollow else R.string.livetv_game_action_follow,
                                away.name,
                            ),
                    )
                }
            }
            if (home != null && followKeyFor(home) != null) {
                val following = state.isFollowed(home)
                Button(
                    onClick = { actions.onToggleFollow(home) },
                    modifier = Modifier.testTag("livetv_game_follow_home"),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (following) R.string.livetv_game_action_unfollow else R.string.livetv_game_action_follow,
                                home.name,
                            ),
                    )
                }
            }
            if (showRemind) {
                Button(
                    onClick = actions.onRemind,
                    modifier = Modifier.testTag("livetv_game_remind"),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (reminded) R.string.livetv_game_action_remove_reminder else R.string.livetv_game_action_remind,
                            ),
                    )
                }
            }
            if (canReveal) {
                Button(
                    onClick = actions.onReveal,
                    modifier = Modifier.testTag(GAME_DETAIL_REVEAL_TAG),
                ) {
                    Text(text = stringResource(R.string.livetv_game_action_reveal))
                }
            }
        }
    }
}

@Composable
private fun ChannelRow(
    channel: DetailChannelDto,
    index: Int,
    onTune: () -> Unit,
    focusRequester: FocusRequester?,
) {
    val isTeamarr = SportsContract.normalizeChannelSource(channel.source) == SportsContract.CHANNEL_SOURCE_TEAMARR
    val airText =
        when {
            channel.onNow -> stringResource(R.string.livetv_game_on_now)
            else -> formatSportsStart(channel.airStartUtc)?.let { stringResource(R.string.livetv_game_starts_at, it) }
        }
    val rowModifier = Modifier.fillMaxWidth().testTag(gameDetailChannelTag(index))
    Button(
        onClick = onTune,
        modifier = if (focusRequester != null) rowModifier.focusRequester(focusRequester) else rowModifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = channel.num.ifBlank { "--" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channel.title.isNotBlank()) {
                    Text(
                        text = channel.title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (airText != null) {
                Text(text = airText, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            Text(
                text =
                    stringResource(
                        if (isTeamarr) R.string.livetv_game_channel_game else R.string.livetv_game_channel_linear,
                    ),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun OddsBlock(
    game: ScheduleGameDto,
    odds: OddsSectionState,
    palette: SportsPalette,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(text = stringResource(R.string.livetv_game_odds_title), style = MaterialTheme.typography.titleLarge)
        when (odds) {
            OddsSectionState.Loading ->
                Text(
                    text = stringResource(R.string.livetv_game_odds_loading),
                    style = MaterialTheme.typography.bodyMedium,
                )

            OddsSectionState.NotAvailable ->
                Text(
                    text = stringResource(R.string.livetv_game_odds_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                )

            OddsSectionState.Disabled -> Unit

            is OddsSectionState.Available -> OddsCard(game = game, line = odds.line, palette = palette)
        }
    }
}

@Composable
private fun OddsCard(
    game: ScheduleGameDto,
    line: OddsLineDto,
    palette: SportsPalette,
) {
    val spread = oddsSpreadText(line)
    val overUnder = oddsOverUnderText(line)
    val moneylines = moneylinesText(game, line)
    SectionCard(palette = palette) {
        Text(
            text = line.provider.ifBlank { stringResource(R.string.livetv_game_odds_title) },
            style = MaterialTheme.typography.titleMedium,
        )
        if (spread != null) {
            Text(text = stringResource(R.string.livetv_game_odds_spread, spread), style = MaterialTheme.typography.bodyLarge)
        }
        if (overUnder != null) {
            Text(
                text = stringResource(R.string.livetv_game_odds_over_under_format, overUnder),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        if (moneylines != null) {
            Text(text = stringResource(R.string.livetv_game_odds_moneylines, moneylines), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun SectionCard(
    palette: SportsPalette,
    content: @Composable () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .background(palette.surfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                .padding(16.dp),
    ) {
        content()
    }
}

private fun networkLabel(
    game: ScheduleGameDto,
    broadcasts: List<BroadcastDto>,
): String? =
    game.network?.trim()?.takeIf { it.isNotEmpty() }
        ?: broadcasts
            .flatMap { it.names }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.joinToString(", ")

private fun venueLabel(venue: VenueDto?): String? =
    venue
        ?.let { v ->
            listOfNotNull(
                v.name.trim().takeIf { it.isNotEmpty() },
                v.city?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(", ")
        }?.takeIf { it.isNotEmpty() }

private fun moneylinesText(
    game: ScheduleGameDto,
    line: OddsLineDto,
): String? {
    val away = line.awayMoneyline?.let(::signedMoneyline)
    val home = line.homeMoneyline?.let(::signedMoneyline)
    if (away == null && home == null) return null
    return listOfNotNull(
        away?.let { "${teamPrefix(game.away)} $it".trim() },
        home?.let { "${teamPrefix(game.home)} $it".trim() },
    ).joinToString(" - ")
}

private fun teamPrefix(team: ScheduleTeamDto?): String =
    team?.abbr?.trim()?.takeIf { it.isNotEmpty() } ?: team?.name?.trim().orEmpty()

private fun signedMoneyline(value: Int): String = if (value > 0) "+$value" else value.toString()
