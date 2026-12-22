// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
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
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.tv.sports.components.OddsChip
import app.grainwave.livetv.tv.sports.components.SportsPalette
import app.grainwave.livetv.tv.sports.components.StatusPill
import app.grainwave.livetv.tv.sports.components.TeamLine
import app.grainwave.livetv.tv.sports.components.formatSportsStart
import app.grainwave.livetv.tv.sports.components.oddsOverUnderText
import app.grainwave.livetv.tv.sports.components.oddsSpreadText
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvErrorView
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvSectionHeader
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvInvertedRowColors
import java.util.Locale
import org.koin.compose.koinInject

/** Test tag of the Reveal action shown while scores are hidden for this game. */
internal const val GAME_DETAIL_REVEAL_TAG: String = "livetv_game_reveal"

/** Test tag of the channel row at [index] in the Watch on list. */
internal fun gameDetailChannelTag(index: Int): String = "livetv_game_channel_$index"

/**
 * The game detail screen, bound to [viewModel].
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
    val playback: SportsPlaybackHelper = koinInject()
    val teamChannels = GatewayFeatureNames.SPORTS_TEAM_CHANNELS in rememberLiveTvGatewayFeatures()
    val tuneOrder = remember(state.channels, teamChannels) { playback.tuneOrder(state.channels) }
    val channelGroups =
        remember(state.channels, tuneOrder, teamChannels) {
            sportsChannelGroups(
                channels = if (teamChannels) rankSportsChannels(state.channels, tuneOrder) else state.channels,
                teamChannels = teamChannels,
            )
        }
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
        channelGroups = channelGroups,
        teamChannels = teamChannels,
        firstChannelId = tuneOrder.firstOrNull()?.channelId,
    )
}

/**
 * The stateless body of [GameDetailTvScreen]: draws [state] and reports taps.
 *
 * [firstChannelId] is the channel a tune would try first; it takes the initial focus wherever its
 * section puts it.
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
    channelGroups: List<SportsChannelGroup> = sportsChannelGroups(state.channels, teamChannels = false),
    teamChannels: Boolean = false,
    firstChannelId: String? = null,
) {
    val palette = rememberSportsPalette()
    val labels = rememberSportsLabels()
    val actions = DetailActions(onTuneChannel, onToggleFollow, onRemind, onReveal, onBack)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvColors.Background),
    ) {
        when (val detail = state.detail) {
            GameDetailLoadState.Loading ->
                LiveTvLoadingView(message = stringResource(R.string.livetv_game_loading))

            is GameDetailLoadState.Error ->
                GameDetailErrorBlock(
                    error = detail.error,
                    onRetry = onRetry,
                    onBack = onBack,
                )

            is GameDetailLoadState.Ready ->
                GameDetailReady(
                    state = state,
                    game = detail.detail.game,
                    channelGroups = channelGroups,
                    teamChannels = teamChannels,
                    firstChannelId = firstChannelId,
                    reminded = reminded,
                    palette = palette,
                    labels = labels,
                    actions = actions,
                )
        }
    }
}

private data class DetailActions(
    val onTuneChannel: (DetailChannelDto) -> Unit,
    val onToggleFollow: (ScheduleTeamDto) -> Unit,
    val onRemind: () -> Unit,
    val onReveal: () -> Unit,
    val onBack: () -> Unit,
)

@Composable
private fun rememberSportsPalette(): SportsPalette =
    SportsPalette(
        onSurface = LiveTvColors.Paper,
        onSurfaceVariant = LiveTvColors.SecondaryText,
        surfaceVariant = Color.White.copy(alpha = 0.10f),
        live = LiveTvColors.Stop,
        onLive = Color.White,
    )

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
    LiveTvErrorView(
        message = message,
        retryLabel = stringResource(R.string.livetv_game_retry),
        onRetry = onRetry,
        retryFocusRequester = retryFocus,
        secondaryLabel = stringResource(R.string.livetv_game_back),
        onSecondary = onBack,
        modifier = modifier.testTag("livetv_game_error"),
    )
}

@Composable
private fun GameDetailReady(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    channelGroups: List<SportsChannelGroup>,
    teamChannels: Boolean,
    firstChannelId: String?,
    reminded: Boolean,
    palette: SportsPalette,
    labels: SportsLabels,
    actions: DetailActions,
    modifier: Modifier = Modifier,
) {
    val firstChannel = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val focusRow = channelGroups.flatMap { it.channels }.indexOfFirst { it.id == firstChannelId }.coerceAtLeast(0)
    val focusItem = channelListItemIndex(channelGroups, focusRow)
    LaunchedEffect(game.id, state.channels.isNotEmpty()) {
        if (state.channels.isNotEmpty()) {
            withFrameNanos { }
            // A row below the fold is not composed yet, so it cannot take focus until it is scrolled in.
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == focusItem }) {
                listState.scrollToItem(focusItem - 1)
            }
            requestFocusWhenAttached { firstChannel }
        }
    }
    val metadata =
        listOfNotNull(networkLabel(game, state.broadcasts), venueLabel(state.venue))
            .joinToString(" - ")

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(
            start = LiveTvDimens.SafeArea,
            end = LiveTvDimens.SafeArea,
            top = 16.dp,
            bottom = LiveTvDimens.SafeAreaVertical,
        ),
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
            LiveTvSectionHeader(
                title = stringResource(R.string.livetv_game_watch_on),
                modifier = Modifier.padding(top = 4.dp),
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
                    style = LiveTvType.dialogBody(),
                    color = LiveTvColors.SecondaryText,
                    modifier = Modifier.testTag("livetv_game_no_channels"),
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
                            text = stringResource(section.titleRes).liveTvDisplayUppercase(),
                            style = LiveTvType.eyebrow(),
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                }
                itemsIndexed(
                    items = group.channels,
                    key = { index, channel -> "${offset + index}:${channel.id}" },
                ) { index, channel ->
                    ChannelRow(
                        channel = channel,
                        index = offset + index,
                        expected = isExpectedSportsChannel(channel, teamChannels),
                        onTune = { actions.onTuneChannel(channel) },
                        focusRequester = if (offset + index == focusRow) firstChannel else null,
                    )
                }
            }
        }

        state.venue?.let { venue ->
            item(key = "venue") {
                SectionCard {
                    Text(
                        text = stringResource(R.string.livetv_game_venue),
                        style = LiveTvType.sectionHeader(),
                    )
                    Text(
                        text = listOfNotNull(
                            venue.name.trim().takeIf { it.isNotEmpty() },
                            venue.city?.trim()?.takeIf { it.isNotEmpty() },
                        ).joinToString(", "),
                        style = LiveTvType.dialogBody(),
                        color = LiveTvColors.SecondaryText,
                    )
                }
            }
        }

        if (state.odds != OddsSectionState.Disabled) {
            item(key = "odds") {
                OddsBlock(game = game, odds = state.odds)
            }
        }
    }
}

/** Items the detail list draws before its first channel section: the header and "Watch on". */
private const val ITEMS_BEFORE_CHANNELS = 2

/** Where the channel at [row], counted across [groups], sits in the detail list. */
internal fun channelListItemIndex(
    groups: List<SportsChannelGroup>,
    row: Int,
): Int {
    var firstRow = 0
    var headers = 0
    for (group in groups) {
        if (group.header != null) headers++
        firstRow += group.channels.size
        if (row < firstRow) break
    }
    return ITEMS_BEFORE_CHANNELS + headers + row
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
                .clip(LiveTvShapes.CardShape)
                .background(LiveTvColors.CardRest)
                .border(1.dp, LiveTvColors.CardBorder, LiveTvShapes.CardShape)
                .padding(20.dp)
                .testTag("livetv_game_header"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = leagueLabel,
                style = LiveTvType.time(),
                color = LiveTvColors.SecondaryText,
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
                Text(
                    text = metadata,
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.SecondaryText,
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
            Text(
                text = game.title,
                style = LiveTvType.confirmTitle(),
                color = LiveTvColors.Paper,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            LiveTvHeroActionPill(
                label = stringResource(R.string.livetv_game_back),
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                onClick = actions.onBack,
                variant = LiveTvPillVariant.Hollow,
                heightOverride = 38.dp,
                horizontalPaddingOverride = 16.dp,
                iconSizeOverride = 16.dp,
                iconLabelSpacingOverride = 6.dp,
                labelStyle = LiveTvType.tabLabel(),
            )
            if (away != null && followKeyFor(away) != null) {
                val following = state.isFollowed(away)
                LiveTvHeroActionPill(
                    label = stringResource(
                        if (following) R.string.livetv_game_action_unfollow else R.string.livetv_game_action_follow,
                        away.name,
                    ),
                    icon = if (following) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    onClick = { actions.onToggleFollow(away) },
                    variant = LiveTvPillVariant.Hollow,
                    selected = following,
                    heightOverride = 38.dp,
                    horizontalPaddingOverride = 16.dp,
                    iconSizeOverride = 16.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.testTag("livetv_game_follow_away"),
                )
            }
            if (home != null && followKeyFor(home) != null) {
                val following = state.isFollowed(home)
                LiveTvHeroActionPill(
                    label = stringResource(
                        if (following) R.string.livetv_game_action_unfollow else R.string.livetv_game_action_follow,
                        home.name,
                    ),
                    icon = if (following) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    onClick = { actions.onToggleFollow(home) },
                    variant = LiveTvPillVariant.Hollow,
                    selected = following,
                    heightOverride = 38.dp,
                    horizontalPaddingOverride = 16.dp,
                    iconSizeOverride = 16.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.testTag("livetv_game_follow_home"),
                )
            }
            if (showRemind) {
                LiveTvHeroActionPill(
                    label = stringResource(
                        if (reminded) R.string.livetv_game_action_remove_reminder else R.string.livetv_game_action_remind,
                    ),
                    icon = Icons.Outlined.Notifications,
                    onClick = actions.onRemind,
                    variant = LiveTvPillVariant.Hollow,
                    selected = reminded,
                    heightOverride = 38.dp,
                    horizontalPaddingOverride = 16.dp,
                    iconSizeOverride = 16.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.testTag("livetv_game_remind"),
                )
            }
            if (canReveal) {
                LiveTvHeroActionPill(
                    label = stringResource(R.string.livetv_game_action_reveal),
                    icon = Icons.Outlined.Visibility,
                    onClick = actions.onReveal,
                    variant = LiveTvPillVariant.Filled,
                    heightOverride = 38.dp,
                    horizontalPaddingOverride = 18.dp,
                    iconSizeOverride = 16.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    modifier = Modifier.testTag(GAME_DETAIL_REVEAL_TAG),
                )
            }
        }
    }
}

@Composable
private fun ChannelRow(
    channel: DetailChannelDto,
    index: Int,
    expected: Boolean,
    onTune: () -> Unit,
    focusRequester: FocusRequester?,
) {
    val isGameChannel = sportsChannelSection(channel.source) == SportsChannelSection.GAME
    val detailText =
        listOfNotNull(
            if (expected) stringResource(R.string.livetv_sports_channel_expected) else null,
            sportsChannelLabel(channel),
            channel.title.takeIf { it.isNotBlank() },
        ).joinToString(" - ")
    val airText =
        when {
            channel.onNow -> stringResource(R.string.livetv_game_on_now)
            else -> formatSportsStart(channel.airStartUtc)?.let { stringResource(R.string.livetv_game_starts_at, it) }
        }
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val primary = if (isFocused) LiveTvColors.DarkInk else LiveTvColors.Paper
    val secondary = if (isFocused) LiveTvColors.InkMuted else LiveTvColors.SecondaryText
    val rowModifier = Modifier
        .fillMaxWidth()
        .testTag(gameDetailChannelTag(index))
        .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)

    Surface(
        onClick = onTune,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(LiveTvShapes.CellShape),
        colors = liveTvInvertedRowColors(),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, LiveTvColors.RowBorder), shape = LiveTvShapes.CellShape),
            focusedBorder = Border.None,
            pressedBorder = Border.None,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        modifier = rowModifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = channel.num.ifBlank { "--" },
                style = LiveTvType.time(),
                color = secondary,
                maxLines = 1,
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = channel.name,
                    style = LiveTvType.optionRow(),
                    fontWeight = FontWeight.SemiBold,
                    color = primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detailText.isNotEmpty()) {
                    Text(
                        text = detailText,
                        style = LiveTvType.rowDetail(),
                        color = secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (airText != null) {
                Text(
                    text = airText,
                    style = LiveTvType.time(),
                    color = secondary,
                    maxLines = 1,
                )
            }
            Text(
                text =
                    stringResource(
                        if (isGameChannel) R.string.livetv_game_channel_game else R.string.livetv_game_channel_linear,
                    ),
                style = LiveTvType.rowDetail(),
                color = secondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun OddsBlock(
    game: ScheduleGameDto,
    odds: OddsSectionState,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        LiveTvSectionHeader(title = stringResource(R.string.livetv_game_odds_title))
        when (odds) {
            OddsSectionState.Loading ->
                Text(
                    text = stringResource(R.string.livetv_game_odds_loading),
                    style = LiveTvType.dialogBody(),
                    color = LiveTvColors.SecondaryText,
                )

            OddsSectionState.NotAvailable ->
                Text(
                    text = stringResource(R.string.livetv_game_odds_unavailable),
                    style = LiveTvType.dialogBody(),
                    color = LiveTvColors.SecondaryText,
                )

            OddsSectionState.Disabled -> Unit

            is OddsSectionState.Available -> OddsCard(game = game, line = odds.line)
        }
    }
}

@Composable
private fun OddsCard(
    game: ScheduleGameDto,
    line: OddsLineDto,
) {
    val spread = oddsSpreadText(line)
    val overUnder = oddsOverUnderText(line)
    val moneylines = moneylinesText(game, line)
    SectionCard {
        Text(
            text = line.provider.ifBlank { stringResource(R.string.livetv_game_odds_title) },
            style = LiveTvType.optionRow(),
            fontWeight = FontWeight.SemiBold,
            color = LiveTvColors.Paper,
        )
        if (spread != null) {
            Text(
                text = stringResource(R.string.livetv_game_odds_spread, spread),
                style = LiveTvType.rowDetail().copy(fontFeatureSettings = "tnum"),
                color = LiveTvColors.SecondaryText,
            )
        }
        if (overUnder != null) {
            Text(
                text = stringResource(R.string.livetv_game_odds_over_under_format, overUnder),
                style = LiveTvType.rowDetail().copy(fontFeatureSettings = "tnum"),
                color = LiveTvColors.SecondaryText,
            )
        }
        if (moneylines != null) {
            Text(
                text = stringResource(R.string.livetv_game_odds_moneylines, moneylines),
                style = LiveTvType.rowDetail().copy(fontFeatureSettings = "tnum"),
                color = LiveTvColors.SecondaryText,
            )
        }
    }
}

@Composable
private fun SectionCard(
    content: @Composable () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(LiveTvShapes.CardShape)
                .background(LiveTvColors.CardRest)
                .border(1.dp, LiveTvColors.CardBorder, LiveTvShapes.CardShape)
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
