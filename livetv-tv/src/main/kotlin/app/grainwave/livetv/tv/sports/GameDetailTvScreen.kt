// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.GameDetailViewModel
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.sports.SportsError
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.tv.sports.components.GameDayAction
import app.grainwave.livetv.tv.sports.components.GameDayBoard
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayFollowChip
import app.grainwave.livetv.tv.sports.components.GameDayNotice
import app.grainwave.livetv.tv.sports.components.GameDayPhase
import app.grainwave.livetv.tv.sports.components.GameDayScoreboard
import app.grainwave.livetv.tv.sports.components.GameDayTab
import app.grainwave.livetv.tv.sports.components.GameDayTopBar
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.gameDayPhase
import app.grainwave.livetv.tv.sports.components.gameDayVerticalEdgeFade
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import app.grainwave.livetv.tv.ui.LiveTvDimens
import java.time.LocalDate
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** Test tag of the screen's root. */
internal const val GAME_DETAIL_ROOT_TAG: String = "livetv_game_root"

internal const val GAME_DETAIL_BACK_TAG: String = "livetv_game_back"

/** Test tag of the Reveal action shown while scores are hidden for this game. */
internal const val GAME_DETAIL_REVEAL_TAG: String = "livetv_game_reveal"

/** Test tag of the channel at [index], counted across the sections. */
internal fun gameDetailChannelTag(index: Int): String = "livetv_game_channel_$index"

/** Test tag of the tab that jumps to [section]. */
internal fun gameDetailSectionTag(section: SportsChannelSection): String = "livetv_game_section_${section.name}"

private const val CHANNEL_COLUMNS = 3
private val INFO_WIDTH = 204.dp

/**
 * The game detail screen, bound to [viewModel].
 *
 * [memory] outlives the screen, so coming back from the player lands on the channel the viewer left.
 */
@Composable
internal fun GameDetailTvScreen(
    viewModel: GameDetailViewModel,
    onTune: (channelId: String) -> Unit,
    onFollowToggle: (teamKey: String) -> Unit,
    onRemind: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    reminded: Boolean = false,
    memory: GameDetailMemory = remember { GameDetailMemory() },
    notice: String? = null,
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
        memory = memory,
        notice = notice,
    )
}

/**
 * The stateless body of [GameDetailTvScreen]: draws [state] and reports taps.
 *
 * [firstChannelId] is the channel a tune would try first; it takes the initial focus wherever its
 * section puts it. [today] decides which start times need a day.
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
    memory: GameDetailMemory = remember { GameDetailMemory() },
    notice: String? = null,
    today: LocalDate = remember(state) { LocalDate.now() },
) {
    val actions = DetailActions(onTuneChannel, onToggleFollow, onRemind, onReveal, onBack)
    val sections = remember(channelGroups) { sportsChannelRows(channelGroups) }
    val layout = remember(state, sections, firstChannelId) { gameDetailLayout(state, sections, firstChannelId) }
    val focus = remember { SportsHubFocus() }
    val place = remember { memory.place }
    val infoIndex = remember { memory.infoIndex }
    val infoOffset = remember { memory.infoOffset }
    val gridState = rememberLazyGridState(place?.index ?: 0, place?.offset ?: 0)
    val infoListState = rememberLazyListState(infoIndex, infoOffset)
    TeamBoardFocusEffect(
        layout = layout,
        focus = focus,
        gridState = gridState,
        place = place,
        onLeave = { leaving ->
            memory.place = leaving
            memory.infoIndex = infoListState.firstVisibleItemIndex
            memory.infoOffset = infoListState.firstVisibleItemScrollOffset
        },
        sideListState = infoListState,
    )

    val game = state.game
    GameDayBoard(
        live = game != null && gameDayPhase(game) == GameDayPhase.LIVE,
        modifier =
            modifier
                .testTag(GAME_DETAIL_ROOT_TAG)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) focus.onKeyPress()
                    false
                },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = LiveTvDimens.SafeArea)) {
            GameDayTopBar(
                onBack = onBack,
                backModifier = Modifier.hubFocus(focus, GameDetailKeys.BACK).testTag(GAME_DETAIL_BACK_TAG),
            ) {
                Spacer(Modifier.weight(1f))
                if (game != null) GameTools(state, game, reminded, actions, focus)
            }
            if (game == null) {
                val error = (state.detail as? GameDetailLoadState.Error)?.error
                TeamBoardMessage(
                    status = layout.status,
                    text =
                        when (error) {
                            null -> R.string.livetv_game_loading
                            SportsError.NotReady -> R.string.livetv_game_detail_not_ready
                            else -> R.string.livetv_game_detail_load_error
                        },
                    onRetry = onRetry,
                    onBack = onBack,
                    focus = focus,
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag(if (error != null) "livetv_game_error" else "livetv_game_loading"),
                )
            } else {
                GameDayScoreboard(
                    game = game,
                    hideScores = !state.showScores,
                    today = today,
                    isFollowed = state::isFollowed,
                    info = remember(state.detail) { gameInfoLine(game, state.broadcasts, state.venue) },
                    action = if (canRevealScores(state)) ({ RevealAction(onReveal, focus) }) else null,
                    modifier = Modifier.padding(top = GameDayDimens.Gap).testTag("livetv_game_header"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.weight(1f)) {
                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        val focusedRow = remember { mutableStateOf<String?>(null) }
                        if (hasSectionTabs(sections)) SectionTabs(sections, focus, gridState, focusedRow)
                        ChannelGrid(game, sections, teamChannels, today, actions, focus, gridState, focusedRow, Modifier.weight(1f))
                    }
                    if (state.odds != OddsSectionState.Disabled || state.injuries != InjuriesSectionState.Disabled) {
                        GameDetailInfoRail(
                            game = game,
                            odds = state.odds,
                            injuries = state.injuries,
                            focus = focus,
                            modifier = Modifier.width(INFO_WIDTH).fillMaxHeight(),
                            listState = infoListState,
                        )
                    }
                }
            }
        }
        if (notice != null) GameDayNotice(notice)
    }
}

private data class DetailActions(
    val onTuneChannel: (DetailChannelDto) -> Unit,
    val onToggleFollow: (ScheduleTeamDto) -> Unit,
    val onRemind: () -> Unit,
    val onReveal: () -> Unit,
    val onBack: () -> Unit,
)

/** Follow for each team that can be followed, and Remind while the game is still to come. */
@Composable
private fun GameTools(
    state: GameDetailUiState,
    game: ScheduleGameDto,
    reminded: Boolean,
    actions: DetailActions,
    focus: SportsHubFocus,
) {
    @Composable
    fun Follow(
        team: ScheduleTeamDto?,
        key: String,
        tag: String,
    ) {
        if (team == null || followKeyFor(team) == null) return
        GameDayFollowChip(
            team = team,
            followed = state.isFollowed(team),
            onToggle = { actions.onToggleFollow(team) },
            modifier = Modifier.hubFocus(focus, key).testTag(tag),
        )
    }
    Follow(game.away, GameDetailKeys.FOLLOW_AWAY, "livetv_game_follow_away")
    Follow(game.home, GameDetailKeys.FOLLOW_HOME, "livetv_game_follow_home")
    if (canRemind(game)) {
        GameDayAction(
            label =
                stringResource(
                    if (reminded) R.string.livetv_game_action_remove_reminder else R.string.livetv_game_action_remind,
                ),
            icon = Icons.Outlined.Notifications,
            onClick = actions.onRemind,
            modifier = Modifier.hubFocus(focus, GameDetailKeys.REMIND).testTag("livetv_game_remind"),
        )
    }
}

@Composable
private fun RevealAction(
    onReveal: () -> Unit,
    focus: SportsHubFocus,
) {
    GameDayAction(
        label = stringResource(R.string.livetv_game_action_reveal),
        icon = Icons.Outlined.Visibility,
        onClick = onReveal,
        modifier = Modifier.hubFocus(focus, TeamBoardKeys.REVEAL).testTag(GAME_DETAIL_REVEAL_TAG),
    )
}

/**
 * One tab per channel section, underlined while [focusedRow] is in it, or before any channel had focus
 * while the grid shows it. OK jumps to the section's first channel, so the last section is not hundreds
 * of channels away.
 */
@Composable
private fun SectionTabs(
    sections: List<SportsChannelRows>,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    focusedRow: State<String?>,
) {
    val scope = rememberCoroutineScope()
    val shown by remember(sections, gridState) {
        derivedStateOf {
            val focused = sections.indexOfFirst { section -> section.rows.any { it.key == focusedRow.value } }
            if (focused >= 0) {
                focused
            } else if (gridState.canScrollBackward && !gridState.canScrollForward) {
                sections.lastIndex
            } else {
                sportsChannelSectionAt(sections, gridState.firstVisibleItemIndex)
            }
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.padding(top = GameDayDimens.Gap),
    ) {
        var firstItem = 0
        sections.forEachIndexed { position, section ->
            val header = section.header ?: return@forEachIndexed
            val item = firstItem
            firstItem += section.rows.size + if (position > 0) 1 else 0
            val title = stringResource(header.titleRes)
            val count = section.rows.size
            GameDayTab(
                text = "$title \u00B7 $count",
                spoken = "$title, ${pluralStringResource(R.plurals.livetv_sports_channel_count, count, count)}",
                selected = position == shown,
                onClick = {
                    scope.launch {
                        gridState.scrollToItem(item)
                        requestFocusWhenAttached { section.rows.firstOrNull()?.let { focus.requester(it.key) } }
                    }
                },
                modifier = Modifier.hubFocus(focus, GameDetailKeys.section(header)).testTag(gameDetailSectionTag(header)),
            )
        }
    }
}

@Composable
private fun ChannelGrid(
    game: ScheduleGameDto,
    sections: List<SportsChannelRows>,
    teamChannels: Boolean,
    today: LocalDate,
    actions: DetailActions,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    focusedRow: MutableState<String?>,
    modifier: Modifier = Modifier,
) {
    val words = sportsChannelWords()
    val tagOf = rememberSportsChannelTags(game)
    // The lead keeps a section's label in view above its first row.
    val scrollSpec = rememberGameDayScrollSpec(lead = 48.dp, trail = GameDayDimens.BottomClearance)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(CHANNEL_COLUMNS),
            state = gridState,
            contentPadding = PaddingValues(top = 12.dp, bottom = GameDayDimens.BottomClearance),
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = modifier.fillMaxWidth().gameDayVerticalEdgeFade(gridState).testTag("livetv_game_detail_list"),
        ) {
            if (sections.isEmpty()) {
                item(key = "item:no-channels", span = { GridItemSpan(maxLineSpan) }) { NoChannels(game) }
            }
            sportsChannelItems(
                sections = sections,
                labelFirst = !hasSectionTabs(sections),
                wholeTitle = R.string.livetv_game_watch_on,
            ) { section, row ->
                SportsChannelTile(
                    channel = row.channel,
                    grouped = section.header != null,
                    expected = isExpectedSportsChannel(row.channel, teamChannels),
                    today = today,
                    words = words,
                    tag = tagOf(row.channel),
                    onClick = { actions.onTuneChannel(row.channel) },
                    modifier =
                        Modifier
                            .hubFocus(focus, row.key)
                            .onFocusChanged { if (it.isFocused) focusedRow.value = row.key }
                            .testTag(gameDetailChannelTag(row.index)),
                )
            }
        }
    }
}

@Composable
private fun NoChannels(game: ScheduleGameDto) {
    val pending = SportsContract.normalizeAvailability(game.availability) == SportsContract.AVAILABILITY_PENDING
    Text(
        text = stringResource(if (pending) R.string.livetv_game_channels_pending else R.string.livetv_game_no_channels),
        style = GameDayType.Message,
        color = GameDayColors.Text,
        modifier = Modifier.testTag("livetv_game_no_channels"),
    )
}
