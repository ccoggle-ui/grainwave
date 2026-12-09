// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.GameDetailEvent
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.GameDetailViewModel
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.followKeyFor
import java.util.Locale

/** Test tag of the Reveal action shown while scores are hidden for this game. */
internal const val GAME_DETAIL_PHONE_REVEAL_TAG: String = "sports_phone_reveal"

/** Test tag of the channel row at [index] in the Watch on list. */
internal fun gameDetailPhoneChannelTag(index: Int): String = "sports_phone_channel_$index"

/**
 * The game detail screen, bound to [viewModel]. A top row carries Back and the game's title; the
 * body is the same content the TV detail draws, in a scrollable list.
 *
 * Tapping a channel tunes it through [onTune]. Follow writes go through the view model. Remind adds
 * a reminder on the game's first playable channel through [onSetReminder], or removes the existing
 * one through [onRemoveReminder]; [reminded] says which applies. Reveal unmasks this game's scores for
 * the visit. [playback] picks the first playable channel for the reminder.
 */
@Composable
internal fun GameDetailPhoneScreen(
    viewModel: GameDetailViewModel,
    playback: SportsPlaybackHelper,
    reminded: Boolean,
    onTune: (streamId: Int, channelName: String) -> Unit,
    onSetReminder: (ScheduleGameDto, String) -> Unit,
    onRemoveReminder: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    var notice by remember { mutableStateOf<Int?>(null) }
    val currentOnTune by rememberUpdatedState(onTune)

    DisposableEffect(viewModel) {
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is GameDetailEvent.Tune -> currentOnTune(event.streamId, event.channelName)
                is GameDetailEvent.OfferNextChannel -> currentOnTune(event.streamId, event.channelName)
                is GameDetailEvent.ChannelsExhausted -> notice = R.string.livetv_phone_sports_channels_exhausted
                is GameDetailEvent.NoChannelsAvailable -> notice = R.string.livetv_phone_sports_no_channels
                is GameDetailEvent.FollowUpdated ->
                    notice = if (event.following) R.string.livetv_phone_sports_followed else R.string.livetv_phone_sports_unfollowed
                GameDetailEvent.FollowFailed -> notice = R.string.livetv_phone_sports_follow_failed
            }
        }
    }

    val onRemindToggle: () -> Unit = {
        val game = state.game
        val channelId = playback.tuneOrder(state.channels).firstOrNull()?.streamId?.toString()
        when {
            reminded -> onRemoveReminder()
            game == null -> Unit
            channelId == null -> notice = R.string.livetv_phone_sports_no_channels
            else -> onSetReminder(game, channelId)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        SportsBackRow(title = state.game?.title.orEmpty(), onBack = onBack)
        notice?.let { Text(text = stringResource(it), style = MaterialTheme.typography.bodyMedium) }
        GameDetailPhoneContent(
            state = state,
            reminded = reminded,
            onTuneChannel = { channel -> viewModel.playChannel(channel) },
            onToggleFollow = { team -> viewModel.toggleFollow(team) },
            onRemindToggle = onRemindToggle,
            onReveal = { viewModel.revealScores() },
            onRetry = { viewModel.retry() },
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * The stateless body of [GameDetailPhoneScreen]: draws [state] and reports taps. Tests drive it with
 * fixed state, so nothing here needs a view model, a gateway or a clock.
 */
@Composable
internal fun GameDetailPhoneContent(
    state: GameDetailUiState,
    reminded: Boolean,
    onTuneChannel: (DetailChannelDto) -> Unit,
    onToggleFollow: (ScheduleTeamDto) -> Unit,
    onRemindToggle: () -> Unit,
    onReveal: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val labels = rememberSportsLabels()
    when (val detail = state.detail) {
        GameDetailLoadState.Loading ->
            Text(
                text = stringResource(R.string.livetv_phone_game_loading),
                style = MaterialTheme.typography.bodyLarge,
                modifier = modifier.padding(16.dp),
            )

        is GameDetailLoadState.Error ->
            GameDetailErrorBlock(error = detail.error, onRetry = onRetry, modifier = modifier)

        is GameDetailLoadState.Ready ->
            GameDetailReady(
                state = state,
                game = detail.detail.game,
                reminded = reminded,
                labels = labels,
                onTuneChannel = onTuneChannel,
                onToggleFollow = onToggleFollow,
                onRemindToggle = onRemindToggle,
                onReveal = onReveal,
                modifier = modifier,
            )
    }
}

@Composable
private fun GameDetailErrorBlock(
    error: SportsError,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val message =
        stringResource(
            if (error == SportsError.NotReady) {
                R.string.livetv_phone_game_detail_not_ready
            } else {
                R.string.livetv_phone_game_detail_load_error
            },
        )
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth().padding(16.dp).testTag("sports_phone_game_error"),
    ) {
        Text(text = message, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(text = stringResource(R.string.livetv_phone_game_retry))
        }
    }
}

@Composable
private fun GameDetailReady(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    reminded: Boolean,
    labels: SportsLabels,
    onTuneChannel: (DetailChannelDto) -> Unit,
    onToggleFollow: (ScheduleTeamDto) -> Unit,
    onRemindToggle: () -> Unit,
    onReveal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val metadata = listOfNotNull(networkLabel(game, state.broadcasts), venueLabel(state.venue)).joinToString(" - ")

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize(),
    ) {
        item(key = "header") {
            GameHeader(
                state = state,
                game = game,
                metadata = metadata,
                reminded = reminded,
                labels = labels,
                onToggleFollow = onToggleFollow,
                onRemindToggle = onRemindToggle,
                onReveal = onReveal,
            )
        }

        item(key = "watch_on") {
            Text(text = stringResource(R.string.livetv_phone_game_watch_on), style = MaterialTheme.typography.titleMedium)
        }

        if (state.channels.isEmpty()) {
            item(key = "no_channels") {
                val pending =
                    SportsContract.normalizeAvailability(game.availability) == SportsContract.AVAILABILITY_PENDING
                Text(
                    text =
                        stringResource(
                            if (pending) R.string.livetv_phone_game_channels_pending else R.string.livetv_phone_game_no_channels,
                        ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        } else {
            itemsIndexed(
                items = state.channels,
                key = { index, channel -> "$index:${channel.id}" },
            ) { index, channel ->
                ChannelRowPhone(channel = channel, index = index, onTune = { onTuneChannel(channel) })
            }
        }

        state.venue?.let { venue ->
            item(key = "venue") {
                SectionCardPhone {
                    Text(text = stringResource(R.string.livetv_phone_game_venue), style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = listOfNotNull(
                            venue.name.trim().takeIf { it.isNotEmpty() },
                            venue.city?.trim()?.takeIf { it.isNotEmpty() },
                        ).joinToString(", "),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }

        if (state.odds != OddsSectionState.Disabled) {
            item(key = "odds") {
                OddsBlockPhone(game = game, odds = state.odds)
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
    labels: SportsLabels,
    onToggleFollow: (ScheduleTeamDto) -> Unit,
    onRemindToggle: () -> Unit,
    onReveal: () -> Unit,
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
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                hideScores = masked,
                labels = labels,
            )
        }
        if (metadata.isNotEmpty()) {
            Text(
                text = metadata,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (away != null && home != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SportsTeamLine(
                    team = away,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(away, game.state, hideScores = masked),
                    hideScores = masked,
                    logoSize = 36.dp,
                    useFullName = true,
                )
                SportsTeamLine(
                    team = home,
                    showScore = showScore,
                    isWinnerEmphasis = SportsSpoiler.isWinnerEmphasis(home, game.state, hideScores = masked),
                    hideScores = masked,
                    logoSize = 36.dp,
                    useFullName = true,
                )
            }
        } else {
            Text(text = game.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }

        if (oddsLine != null && SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE) {
            SportsOddsChip(line = oddsLine, overUnderFormat = stringResource(R.string.livetv_phone_game_odds_over_under))
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (away != null && followKeyFor(away) != null) {
                val following = state.isFollowed(away)
                Button(
                    onClick = { onToggleFollow(away) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("sports_phone_follow_away"),
                ) {
                    Text(
                        text = stringResource(
                            if (following) R.string.livetv_phone_game_action_unfollow else R.string.livetv_phone_game_action_follow,
                            away.name,
                        ),
                    )
                }
            }
            if (home != null && followKeyFor(home) != null) {
                val following = state.isFollowed(home)
                Button(
                    onClick = { onToggleFollow(home) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("sports_phone_follow_home"),
                ) {
                    Text(
                        text = stringResource(
                            if (following) R.string.livetv_phone_game_action_unfollow else R.string.livetv_phone_game_action_follow,
                            home.name,
                        ),
                    )
                }
            }
            if (showRemind) {
                OutlinedButton(
                    onClick = onRemindToggle,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("sports_phone_remind"),
                ) {
                    Text(
                        text = stringResource(
                            if (reminded) R.string.livetv_phone_game_action_remove_reminder else R.string.livetv_phone_game_action_remind,
                        ),
                    )
                }
            }
            if (canReveal) {
                OutlinedButton(
                    onClick = onReveal,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(GAME_DETAIL_PHONE_REVEAL_TAG),
                ) {
                    Text(text = stringResource(R.string.livetv_phone_game_action_reveal))
                }
            }
        }
    }
}

@Composable
private fun ChannelRowPhone(
    channel: DetailChannelDto,
    index: Int,
    onTune: () -> Unit,
) {
    val isTeamarr = SportsContract.normalizeChannelSource(channel.source) == SportsContract.CHANNEL_SOURCE_TEAMARR
    val airText =
        when {
            channel.onNow -> stringResource(R.string.livetv_phone_game_on_now)
            else -> sportsPhoneStart(channel.airStartUtc)?.let { stringResource(R.string.livetv_phone_game_starts_at, it) }
        }
    val kindText =
        stringResource(if (isTeamarr) R.string.livetv_phone_game_channel_game else R.string.livetv_phone_game_channel_linear)
    OutlinedButton(
        onClick = onTune,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(gameDetailPhoneChannelTag(index)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(text = channel.num.ifBlank { "--" }, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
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
            Text(text = kindText, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@Composable
private fun OddsBlockPhone(
    game: ScheduleGameDto,
    odds: OddsSectionState,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(text = stringResource(R.string.livetv_phone_game_odds_title), style = MaterialTheme.typography.titleMedium)
        when (odds) {
            OddsSectionState.Loading ->
                Text(text = stringResource(R.string.livetv_phone_game_odds_loading), style = MaterialTheme.typography.bodyMedium)

            OddsSectionState.NotAvailable ->
                Text(text = stringResource(R.string.livetv_phone_game_odds_unavailable), style = MaterialTheme.typography.bodyMedium)

            OddsSectionState.Disabled -> Unit

            is OddsSectionState.Available -> OddsCardPhone(game = game, line = odds.line)
        }
    }
}

@Composable
private fun OddsCardPhone(
    game: ScheduleGameDto,
    line: OddsLineDto,
) {
    val spread = sportsOddsSpread(line)
    val overUnder = sportsOverUnder(line)
    val moneylines = moneylinesText(game, line)
    SectionCardPhone {
        Text(
            text = line.provider.ifBlank { stringResource(R.string.livetv_phone_game_odds_title) },
            style = MaterialTheme.typography.titleSmall,
        )
        if (spread != null) {
            Text(text = stringResource(R.string.livetv_phone_game_odds_spread, spread), style = MaterialTheme.typography.bodyLarge)
        }
        if (overUnder != null) {
            Text(
                text = stringResource(R.string.livetv_phone_game_odds_over_under, overUnder),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        if (moneylines != null) {
            Text(text = stringResource(R.string.livetv_phone_game_odds_moneylines, moneylines), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun SectionCardPhone(content: @Composable () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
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
