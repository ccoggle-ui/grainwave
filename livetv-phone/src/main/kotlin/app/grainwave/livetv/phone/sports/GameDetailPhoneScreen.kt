// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class)

package app.grainwave.livetv.phone.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.sports.GameDetailEvent
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.GameDetailViewModel
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsLabels
import app.grainwave.livetv.sports.SportsPlaybackHelper
import kotlinx.coroutines.launch

internal const val GAME_DETAIL_PHONE_REVEAL_TAG: String = "sports_phone_reveal"

/** Test tag of the detail's list; in a wide window, of the column with everything but the channels. */
internal const val GAME_DETAIL_PHONE_LIST_TAG: String = "sports_phone_game_list"

/** Test tag of the second column, which a wide window shows the channels in. */
internal const val GAME_DETAIL_PHONE_CHANNELS_TAG: String = "sports_phone_game_channels"
internal const val GAME_DETAIL_PHONE_BOARD_TAG: String = "sports_phone_game_board"
internal const val GAME_DETAIL_PHONE_ODDS_TAG: String = "sports_phone_game_odds"
internal const val GAME_DETAIL_PHONE_INFO_TAG: String = "sports_phone_game_info"
internal const val GAME_DETAIL_PHONE_INJURIES_TAG: String = "sports_phone_game_injuries"

internal fun gameDetailPhoneChannelTag(index: Int): String = "sports_phone_channel_$index"

/** Test tag of the button that shows every channel of [section]; null is a list without sections. */
internal fun gameDetailPhoneAllChannelsTag(section: SportsChannelSection?): String =
    "sports_phone_game_all_${sportsChannelFoldKey(section)}"

/** Test tag of the button that folds [section] again. */
internal fun gameDetailPhoneFoldTag(section: SportsChannelSection?): String =
    "sports_phone_game_fold_${sportsChannelFoldKey(section)}"

/** What the game detail does when it is touched. */
internal data class GameDetailActions(
    val onTuneChannel: (DetailChannelDto) -> Unit = {},
    val onToggleFollow: (ScheduleTeamDto) -> Unit = {},
    val onToggleReminder: () -> Unit = {},
    val onReveal: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onBack: () -> Unit = {},
)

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
    teamChannels: Boolean = GatewayFeatureNames.SPORTS_TEAM_CHANNELS in rememberLiveTvGatewayFeatures(),
) {
    val state by viewModel.state.collectAsState()
    // The view model is rebuilt with the activity, so a reveal is kept here per game and handed back to it.
    var revealedGameId by rememberSaveable(viewModel.gameId) { mutableStateOf<String?>(null) }
    val revealed = revealedGameId == viewModel.gameId
    val channelGroups =
        remember(state.channels, teamChannels) {
            val channels = state.channels
            sportsChannelGroups(
                channels = if (teamChannels) rankSportsChannels(channels, playback.tuneOrder(channels)) else channels,
                teamChannels = teamChannels,
            )
        }
    val notices = rememberTeamNoticeState()
    val currentOnTune by rememberUpdatedState(onTune)

    DisposableEffect(viewModel) {
        if (revealed) viewModel.revealScores()
        viewModel.setScreenVisible(true)
        onDispose { viewModel.setScreenVisible(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is GameDetailEvent.Tune -> currentOnTune(event.streamId, event.channelName)
                is GameDetailEvent.OfferNextChannel -> currentOnTune(event.streamId, event.channelName)
                is GameDetailEvent.ChannelsExhausted -> notices.show(R.string.livetv_phone_sports_channels_exhausted)
                // Sent for the one channel that was tapped, not for the game.
                is GameDetailEvent.NoChannelsAvailable -> notices.show(R.string.livetv_phone_sports_channel_unplayable)
                is GameDetailEvent.FollowUpdated ->
                    notices.show(
                        if (event.following) R.string.livetv_phone_sports_followed else R.string.livetv_phone_sports_unfollowed,
                    )
                GameDetailEvent.FollowFailed -> notices.show(R.string.livetv_phone_sports_follow_failed)
            }
        }
    }

    val toggleReminder: () -> Unit = {
        val game = state.game
        val channelId = playback.tuneOrder(state.channels).firstOrNull()?.streamId?.toString()
        when {
            reminded -> onRemoveReminder()
            game == null -> Unit
            channelId == null -> notices.show(R.string.livetv_phone_sports_no_channels)
            else -> onSetReminder(game, channelId)
        }
    }

    GameDetailPhoneContent(
        state = if (revealed && !state.revealing) state.copy(revealing = true) else state,
        channelGroups = channelGroups,
        teamChannels = teamChannels,
        reminded = reminded,
        actions =
            GameDetailActions(
                onTuneChannel = viewModel::playChannel,
                onToggleFollow = viewModel::toggleFollow,
                onToggleReminder = toggleReminder,
                onReveal = {
                    revealedGameId = viewModel.gameId
                    viewModel.revealScores()
                },
                onRetry = viewModel::retry,
                onBack = onBack,
            ),
        notice = notices.current?.let { stringResource(it.textRes) },
        modifier = modifier,
    )
}

/**
 * The stateless game detail: the scoreboard, the channels and what else is known about the game in one
 * column, or with the channels in a second one when the window is wide. See [gameDetailLayout].
 *
 * @param teamChannels true when the gateway says whether a channel is confirmed; see [isExpectedSportsChannel].
 */
@Composable
internal fun GameDetailPhoneContent(
    state: GameDetailUiState,
    actions: GameDetailActions,
    modifier: Modifier = Modifier,
    teamChannels: Boolean = false,
    channelGroups: List<SportsChannelGroup> = sportsChannelGroups(state.channels, teamChannels),
    reminded: Boolean = false,
    notice: String? = null,
) {
    val bottomPadding = rememberLiveTvBottomContentPadding(16.dp)
    BoxWithConstraints(modifier = modifier.fillMaxSize().sportsBoardBackdrop()) {
        // A window counts as narrower the larger its font is.
        val width = maxWidth.value / LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(modifier = Modifier.fillMaxSize()) {
            TeamScreenBar(
                title = state.game?.let { sportsMatchupTitle(it, short = true) } ?: stringResource(R.string.livetv_phone_tab_sports),
                onBack = actions.onBack,
                modifier = Modifier.fillMaxWidth(),
            )
            when (val detail = state.detail) {
                GameDetailLoadState.Loading -> TeamScreenLoading()

                is GameDetailLoadState.Error ->
                    TeamScreenMessage(
                        text = stringResource(
                            if (detail.error == SportsError.NotReady) {
                                R.string.livetv_phone_game_detail_not_ready
                            } else {
                                R.string.livetv_phone_game_detail_load_error
                            },
                        ),
                        icon = Icons.Outlined.ErrorOutline,
                        bottomPadding = bottomPadding,
                        onRetry = actions.onRetry,
                        modifier = Modifier.testTag("sports_phone_game_error"),
                    )

                is GameDetailLoadState.Ready ->
                    GameDetailBody(
                        scope =
                            GameDetailScope(
                                state = state,
                                game = detail.detail.game,
                                labels = rememberSportsLabels(),
                                teamChannels = teamChannels,
                                reminded = reminded,
                                actions = actions,
                            ),
                        channelGroups = channelGroups,
                        widthDp = width,
                        bottomPadding = bottomPadding,
                    )
            }
        }
        if (notice != null) TeamScreenNotice(text = notice, bottomPadding = bottomPadding)
    }
}

/** What every block of the detail draws from. */
private class GameDetailScope(
    val state: GameDetailUiState,
    val game: ScheduleGameDto,
    val labels: SportsLabels,
    val teamChannels: Boolean,
    val reminded: Boolean,
    val actions: GameDetailActions,
)

/** From this column width, in dp at the normal font size, the scoreboard takes its large size. */
private const val LARGE_BOARD_MIN_DP = 520f

@Composable
private fun GameDetailBody(
    scope: GameDetailScope,
    channelGroups: List<SportsChannelGroup>,
    widthDp: Float,
    bottomPadding: Dp,
) {
    val wide = widthDp >= SPORTS_HUB_WIDE_MIN_DP
    val mainList = rememberLazyListState()
    val channelList = rememberLazyListState()
    var unfolded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val layout =
        remember(scope.state, channelGroups, wide, unfolded) {
            gameDetailLayout(state = scope.state, channelGroups = channelGroups, wide = wide, unfolded = unfolded)
        }
    val list: @Composable (List<GameDetailItem>, LazyListState, Dp, Modifier) -> Unit = { items, listState, start, modifier ->
        GameDetailList(
            items = items,
            scope = scope,
            listState = listState,
            largeBoard = (if (wide) widthDp / 2 else widthDp) >= LARGE_BOARD_MIN_DP,
            onUnfold = { section -> unfolded = unfolded + sportsChannelFoldKey(section) },
            onFold = { section -> unfolded = unfolded - sportsChannelFoldKey(section) },
            contentPadding = PaddingValues(start = start, end = SportsBoardDimens.Gutter, bottom = bottomPadding),
            modifier = modifier,
        )
    }
    Row(modifier = Modifier.fillMaxSize()) {
        val column = Modifier.weight(1f).fillMaxHeight()
        list(layout.main, mainList, SportsBoardDimens.Gutter, column.testTag(GAME_DETAIL_PHONE_LIST_TAG))
        // The first column's end gutter is the space between the two.
        if (wide) list(layout.channels, channelList, 0.dp, column.testTag(GAME_DETAIL_PHONE_CHANNELS_TAG))
    }
}

@Composable
private fun GameDetailList(
    items: List<GameDetailItem>,
    scope: GameDetailScope,
    listState: LazyListState,
    largeBoard: Boolean,
    onUnfold: (SportsChannelSection?) -> Unit,
    onFold: (SportsChannelSection?) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier,
) {
    val coroutines = rememberCoroutineScope()
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(SportsBoardDimens.Gap),
        modifier = modifier,
    ) {
        items.forEachIndexed { index, item ->
            if (item is GameDetailItem.ChannelsTitle && item.unfolded) {
                // Pinned, so that folding is in reach from anywhere in a list of hundreds.
                stickyHeader(key = item.key, contentType = item::class) {
                    GameChannelsTitle(
                        title = item,
                        onFold = {
                            coroutines.launch {
                                // Back to the title first: the channels on screen are about to go.
                                if (listState.firstVisibleItemIndex >= index) listState.scrollToItem(index)
                                onFold(item.section)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                item(key = item.key, contentType = item::class) {
                    GameDetailItemView(item = item, scope = scope, largeBoard = largeBoard, onUnfold = onUnfold)
                }
            }
        }
    }
}

@Composable
private fun GameDetailItemView(
    item: GameDetailItem,
    scope: GameDetailScope,
    largeBoard: Boolean,
    onUnfold: (SportsChannelSection?) -> Unit,
) {
    val state = scope.state
    val game = scope.game
    val modifier = Modifier.fillMaxWidth()
    when (item) {
        GameDetailItem.Header ->
            GameDetailHeader(
                state = state,
                game = game,
                labels = scope.labels,
                reminded = scope.reminded,
                large = largeBoard,
                actions = scope.actions,
                modifier = modifier.padding(top = 4.dp),
            )

        is GameDetailItem.ChannelsTitle -> GameChannelsTitle(title = item, onFold = {}, modifier = modifier)

        is GameDetailItem.Channel ->
            GameChannelRow(
                item = item,
                game = game,
                expected = isExpectedSportsChannel(item.channel, scope.teamChannels),
                onTune = { scope.actions.onTuneChannel(item.channel) },
                modifier = modifier.testTag(gameDetailPhoneChannelTag(item.index)),
            )

        is GameDetailItem.AllChannels ->
            SportsBoardButton(
                label = pluralStringResource(R.plurals.livetv_phone_sports_all_channels, item.count, item.count),
                onClick = { onUnfold(item.section) },
                modifier = modifier.testTag(gameDetailPhoneAllChannelsTag(item.section)),
            )

        GameDetailItem.NoChannels -> {
            val pending = SportsContract.normalizeAvailability(game.availability) == SportsContract.AVAILABILITY_PENDING
            GameDetailNote(
                text = stringResource(
                    if (pending) R.string.livetv_phone_game_channels_pending else R.string.livetv_phone_game_no_channels,
                ),
            )
        }

        GameDetailItem.Odds ->
            GameOddsBlock(game = game, odds = state.odds, modifier = modifier.testTag(GAME_DETAIL_PHONE_ODDS_TAG))

        GameDetailItem.Info ->
            GameInfoBlock(
                game = game,
                broadcasts = state.broadcasts,
                venue = state.venue,
                modifier = modifier.testTag(GAME_DETAIL_PHONE_INFO_TAG),
            )

        GameDetailItem.Injuries ->
            GameInjuriesBlock(
                game = game,
                injuries = state.injuries,
                modifier = modifier.testTag(GAME_DETAIL_PHONE_INJURIES_TAG),
            )
    }
}
