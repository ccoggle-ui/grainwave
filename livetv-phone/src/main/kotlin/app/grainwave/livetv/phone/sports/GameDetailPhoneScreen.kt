// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvErrorState
import app.grainwave.livetv.phone.ui.LiveTvLoadingState
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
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

internal const val GAME_DETAIL_PHONE_REVEAL_TAG: String = "sports_phone_reveal"

internal fun gameDetailPhoneChannelTag(index: Int): String = "sports_phone_channel_$index"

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
    val teamChannels = GatewayFeatureNames.SPORTS_TEAM_CHANNELS in rememberLiveTvGatewayFeatures()
    val channelGroups =
        remember(state.channels, teamChannels) {
            val channels = state.channels
            sportsChannelGroups(
                channels = if (teamChannels) rankSportsChannels(channels, playback.tuneOrder(channels)) else channels,
                teamChannels = teamChannels,
            )
        }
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
        notice?.let {
            Text(
                text = stringResource(it),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        GameDetailPhoneContent(
            state = state,
            reminded = reminded,
            onTuneChannel = { channel -> viewModel.playChannel(channel) },
            onToggleFollow = { team -> viewModel.toggleFollow(team) },
            onRemindToggle = onRemindToggle,
            onReveal = { viewModel.revealScores() },
            onRetry = { viewModel.retry() },
            modifier = Modifier.weight(1f),
            channelGroups = channelGroups,
            teamChannels = teamChannels,
        )
    }
}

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
    channelGroups: List<SportsChannelGroup> = sportsChannelGroups(state.channels, teamChannels = false),
    teamChannels: Boolean = false,
) {
    val labels = rememberSportsLabels()
    val bottomPadding = rememberLiveTvBottomContentPadding(24.dp)
    when (val detail = state.detail) {
        GameDetailLoadState.Loading -> LiveTvLoadingState(modifier = modifier.padding(bottom = bottomPadding))

        is GameDetailLoadState.Error -> GameDetailErrorBlock(
            error = detail.error,
            onRetry = onRetry,
            modifier = modifier.padding(bottom = bottomPadding),
        )

        is GameDetailLoadState.Ready -> GameDetailReady(
            state = state,
            game = detail.detail.game,
            channelGroups = channelGroups,
            teamChannels = teamChannels,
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
    LiveTvErrorState(
        message = message,
        onRetry = onRetry,
        retryLabel = stringResource(R.string.livetv_phone_game_retry),
        modifier = modifier.testTag("sports_phone_game_error"),
    )
}

@Composable
private fun GameDetailReady(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    channelGroups: List<SportsChannelGroup>,
    teamChannels: Boolean,
    reminded: Boolean,
    labels: SportsLabels,
    onTuneChannel: (DetailChannelDto) -> Unit,
    onToggleFollow: (ScheduleTeamDto) -> Unit,
    onRemindToggle: () -> Unit,
    onReveal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val metadata = listOfNotNull(networkLabel(game, state.broadcasts), venueLabel(state.venue)).joinToString(" - ")
    val bottomPadding = rememberLiveTvBottomContentPadding(24.dp)

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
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
            Text(
                text = stringResource(R.string.livetv_phone_game_watch_on),
                style = LiveTvPhoneText.TitleBold,
                color = LiveTvPhoneColors.OnSurface,
            )
        }

        if (state.channels.isEmpty()) {
            item(key = "no_channels") {
                val pending =
                    SportsContract.normalizeAvailability(game.availability) == SportsContract.AVAILABILITY_PENDING
                Text(
                    text = stringResource(
                        if (pending) R.string.livetv_phone_game_channels_pending else R.string.livetv_phone_game_no_channels,
                    ),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        } else {
            var firstIndex = 0
            channelGroups.forEach { group ->
                val offset = firstIndex
                firstIndex += group.channels.size
                group.header?.let { section ->
                    item(key = "section_${section.name}") {
                        Text(
                            text = stringResource(section.titleRes),
                            style = LiveTvPhoneText.Subheadline,
                            color = LiveTvPhoneColors.SecondaryText,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                }
                itemsIndexed(
                    items = group.channels,
                    key = { index, channel -> "${offset + index}:${channel.id}" },
                ) { index, channel ->
                    ChannelRowPhone(
                        channel = channel,
                        index = offset + index,
                        expected = isExpectedSportsChannel(channel, teamChannels),
                        onTune = { onTuneChannel(channel) },
                    )
                }
            }
        }

        state.venue?.let { venue ->
            item(key = "venue") {
                SectionCardPhone {
                    Text(
                        text = stringResource(R.string.livetv_phone_game_venue),
                        style = LiveTvPhoneText.Subheadline,
                        color = LiveTvPhoneColors.SecondaryText,
                    )
                    Text(
                        text = listOfNotNull(
                            venue.name.trim().takeIf { it.isNotEmpty() },
                            venue.city?.trim()?.takeIf { it.isNotEmpty() },
                        ).joinToString(", "),
                        style = LiveTvPhoneText.RowLabel,
                        color = LiveTvPhoneColors.OnSurface,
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
    val canReveal =
        state.hideScores && !state.revealing && SportsSpoiler.shouldShowScore(game.state, hideScores = false)
    val showRemind = SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE
    val away = game.away
    val home = game.home
    val oddsLine = (state.odds as? OddsSectionState.Available)?.line
    val leagueLabel = game.leagueName.ifBlank { game.league.uppercase(Locale.ROOT) }
    val cardShape = RoundedCornerShape(18.dp)

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(LiveTvPhoneColors.GroupedCell)
            .border(1.dp, Color.White.copy(alpha = 0.08f), cardShape)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                hideScores = masked,
                labels = labels,
            )
        }
        if (metadata.isNotEmpty()) {
            Text(
                text = metadata,
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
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
            Text(
                text = game.title,
                style = LiveTvPhoneText.TitleBold,
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (oddsLine != null && SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE) {
            SportsOddsChip(line = oddsLine, overUnderFormat = stringResource(R.string.livetv_phone_game_odds_over_under))
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (away != null && followKeyFor(away) != null) {
                val following = state.isFollowed(away)
                LiveTvActionButton(
                    text = stringResource(
                        if (following) R.string.livetv_phone_game_action_unfollow else R.string.livetv_phone_game_action_follow,
                        away.name,
                    ),
                    onClick = { onToggleFollow(away) },
                    kind = if (following) LiveTvButtonKind.Glass else LiveTvButtonKind.Primary,
                    fullWidth = false,
                    compact = true,
                    icon = if (following) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    modifier = Modifier.testTag("sports_phone_follow_away"),
                )
            }
            if (home != null && followKeyFor(home) != null) {
                val following = state.isFollowed(home)
                LiveTvActionButton(
                    text = stringResource(
                        if (following) R.string.livetv_phone_game_action_unfollow else R.string.livetv_phone_game_action_follow,
                        home.name,
                    ),
                    onClick = { onToggleFollow(home) },
                    kind = if (following) LiveTvButtonKind.Glass else LiveTvButtonKind.Primary,
                    fullWidth = false,
                    compact = true,
                    icon = if (following) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    modifier = Modifier.testTag("sports_phone_follow_home"),
                )
            }
            if (showRemind) {
                LiveTvControlPill(
                    label = stringResource(
                        if (reminded) R.string.livetv_phone_game_action_remove_reminder else R.string.livetv_phone_game_action_remind,
                    ),
                    icon = if (reminded) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications,
                    active = reminded,
                    onClick = onRemindToggle,
                    modifier = Modifier.testTag("sports_phone_remind"),
                )
            }
            if (canReveal) {
                LiveTvControlPill(
                    label = stringResource(R.string.livetv_phone_game_action_reveal),
                    icon = Icons.Outlined.Visibility,
                    onClick = onReveal,
                    modifier = Modifier.testTag(GAME_DETAIL_PHONE_REVEAL_TAG),
                )
            }
        }
    }
}

@Composable
private fun ChannelRowPhone(
    channel: DetailChannelDto,
    index: Int,
    expected: Boolean,
    onTune: () -> Unit,
) {
    val isGameChannel = sportsChannelSection(channel.source) == SportsChannelSection.GAME
    val detailText =
        listOfNotNull(
            if (expected) stringResource(R.string.livetv_phone_sports_channel_expected) else null,
            sportsChannelLabel(channel),
            channel.title.takeIf { it.isNotBlank() },
        ).joinToString(" - ")
    val airText =
        when {
            channel.onNow -> stringResource(R.string.livetv_phone_game_on_now)
            else -> sportsPhoneStart(channel.airStartUtc)?.let { stringResource(R.string.livetv_phone_game_starts_at, it) }
        }
    val kindText =
        stringResource(if (isGameChannel) R.string.livetv_phone_game_channel_game else R.string.livetv_phone_game_channel_linear)
    Surface(
        onClick = onTune,
        shape = RoundedCornerShape(14.dp),
        color = LiveTvPhoneColors.GroupedCell,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(gameDetailPhoneChannelTag(index)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = channel.num.ifBlank { "--" },
                style = LiveTvPhoneText.Headline.copy(fontFeatureSettings = "tnum"),
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 1,
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                Text(
                    text = channel.name,
                    style = LiveTvPhoneText.RowLabel,
                    color = LiveTvPhoneColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detailText.isNotEmpty()) {
                    Text(
                        text = detailText,
                        style = LiveTvPhoneText.RowDescription,
                        color = LiveTvPhoneColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (airText != null) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = airText,
                            style = LiveTvPhoneText.Caption.copy(fontWeight = FontWeight.Medium),
                            color = LiveTvPhoneColors.OnSurface,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text = kindText,
                    style = LiveTvPhoneText.Caption,
                    color = LiveTvPhoneColors.SecondaryText,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun OddsBlockPhone(
    game: ScheduleGameDto,
    odds: OddsSectionState,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.livetv_phone_game_odds_title),
            style = LiveTvPhoneText.TitleBold,
            color = LiveTvPhoneColors.OnSurface,
        )
        when (odds) {
            OddsSectionState.Loading ->
                Text(
                    text = stringResource(R.string.livetv_phone_game_odds_loading),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )

            OddsSectionState.NotAvailable ->
                Text(
                    text = stringResource(R.string.livetv_phone_game_odds_unavailable),
                    style = LiveTvPhoneText.Body,
                    color = LiveTvPhoneColors.SecondaryText,
                )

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
            style = LiveTvPhoneText.Subheadline,
            color = LiveTvPhoneColors.SecondaryText,
        )
        if (spread != null) {
            Text(
                text = stringResource(R.string.livetv_phone_game_odds_spread, spread),
                style = LiveTvPhoneText.RowLabel.copy(fontFeatureSettings = "tnum"),
                color = LiveTvPhoneColors.OnSurface,
            )
        }
        if (overUnder != null) {
            Text(
                text = stringResource(R.string.livetv_phone_game_odds_over_under, overUnder),
                style = LiveTvPhoneText.RowLabel.copy(fontFeatureSettings = "tnum"),
                color = LiveTvPhoneColors.OnSurface,
            )
        }
        if (moneylines != null) {
            Text(
                text = stringResource(R.string.livetv_phone_game_odds_moneylines, moneylines),
                style = LiveTvPhoneText.RowLabel.copy(fontFeatureSettings = "tnum"),
                color = LiveTvPhoneColors.OnSurface,
            )
        }
    }
}

@Composable
private fun SectionCardPhone(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvPhoneColors.GroupedCell)
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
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
