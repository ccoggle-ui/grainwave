// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterDetailChannels
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsTuneTarget
import app.grainwave.livetv.sports.compactName
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.sports.components.GameDayBoard
import app.grainwave.livetv.tv.sports.components.GameDayColors
import app.grainwave.livetv.tv.sports.components.GameDayDimens
import app.grainwave.livetv.tv.sports.components.GameDayFitText
import app.grainwave.livetv.tv.sports.components.GameDayMatchup
import app.grainwave.livetv.tv.sports.components.GameDayMenuRow
import app.grainwave.livetv.tv.sports.components.GameDayType
import app.grainwave.livetv.tv.sports.components.followIcon
import app.grainwave.livetv.tv.sports.components.gameDayFollowSemantics
import app.grainwave.livetv.tv.sports.components.gameDayVerticalEdgeFade
import app.grainwave.livetv.tv.sports.components.isGameDayConfirmKey
import app.grainwave.livetv.tv.sports.components.rememberGameDayScrollSpec
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import java.time.LocalDate

/** Test tag of the channel picker's panel. */
internal const val SPORTS_CHANNEL_PICKER_TAG: String = "sports_channel_picker"
internal const val SPORTS_CHANNEL_PICKER_DETAILS_TAG: String = SPORTS_CHANNEL_PICKER_TAG + "_details"
internal const val SPORTS_CHANNEL_PICKER_REMINDER_TAG: String = SPORTS_CHANNEL_PICKER_TAG + "_reminder"

/** Test tag of the picker tile for [channelId]. */
internal fun sportsChannelPickerRowTag(channelId: String): String = "sports_channel_picker_$channelId"

private object PickerKeys {
    const val DETAILS = "menu:details"
    const val FOLLOW_AWAY = "menu:follow-away"
    const val FOLLOW_HOME = "menu:follow-home"
    const val REMINDER = "menu:reminder"
}

private val PANEL_SIZE = DpSize(width = 800.dp, height = 456.dp)
private val PANEL_PADDING = 18.dp
private val MENU_WIDTH = 220.dp
private const val CHANNEL_COLUMNS = 2

/** What the picker's elements do. */
internal data class SportsChannelPickerActions(
    val onTune: (SportsTuneTarget) -> Unit = {},
    val onFollowTeam: (ScheduleTeamDto) -> Unit = {},
    val onOpenDetails: () -> Unit = {},
    val onSetReminder: (channelId: String) -> Unit = {},
)

/**
 * The long-press menu of a game: its details, Follow for each team that can be followed and Set
 * reminder on one side, every channel carrying the game on the other.
 *
 * Focus starts on the channel [playback] would tune first. The channels load after the dialog
 * opens, so "Game details" holds focus until they arrive, and keeps it if the viewer has moved.
 * [teamChannels] says the gateway sends the newer channel kinds, which are listed in sections.
 */
@Composable
internal fun SportsChannelPickerDialog(
    game: ScheduleGameDto,
    channels: List<DetailChannelDto>?,
    playback: SportsPlaybackHelper,
    teamChannels: Boolean,
    isFollowed: (ScheduleTeamDto) -> Boolean,
    onTune: (SportsTuneTarget) -> Unit,
    onFollowTeam: (ScheduleTeamDto) -> Unit,
    onOpenDetails: () -> Unit,
    onSetReminder: (channelId: String) -> Unit,
    onDismiss: () -> Unit,
    hidden: HiddenSet = HiddenSet.EMPTY,
) {
    val visible = remember(channels, hidden) { channels?.let { filterDetailChannels(it, hidden) } }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(LiveTvColors.DialogScrim),
            contentAlignment = Alignment.Center,
        ) {
            SportsChannelPickerContent(
                game = game,
                channels = visible,
                playback = playback,
                teamChannels = teamChannels,
                isFollowed = isFollowed,
                today = remember(game.id) { LocalDate.now() },
                actions = SportsChannelPickerActions(onTune, onFollowTeam, onOpenDetails, onSetReminder),
            )
        }
    }
}

/** The panel of [SportsChannelPickerDialog]. Null [channels] have not loaded yet. */
@Composable
internal fun SportsChannelPickerContent(
    game: ScheduleGameDto,
    channels: List<DetailChannelDto>?,
    playback: SportsPlaybackHelper,
    teamChannels: Boolean,
    isFollowed: (ScheduleTeamDto) -> Boolean,
    today: LocalDate,
    actions: SportsChannelPickerActions,
    modifier: Modifier = Modifier,
) {
    val tuneOrder = remember(channels, teamChannels) { playback.tuneOrder(channels.orEmpty()) }
    val sections =
        remember(channels, tuneOrder, teamChannels) {
            channels?.let { sportsChannelRows(sportsChannelGroups(rankSportsChannels(it, tuneOrder), teamChannels)) }
        }
    val firstTarget = tuneOrder.firstOrNull()
    val canSetReminder = canRemind(game) && firstTarget != null
    val layout =
        remember(game, sections, firstTarget, canSetReminder) {
            pickerLayout(game, sections.orEmpty(), playback, firstTarget?.channelId, canSetReminder)
        }
    val focus = remember(game.id) { SportsHubFocus() }
    val gridState = rememberLazyGridState()
    var selectPressed by remember(game.id) { mutableStateOf(false) }
    TeamBoardFocusEffect(layout, focus, gridState, place = null, onLeave = {})

    GameDayBoard(
        modifier =
            modifier
                .size(PANEL_SIZE)
                .border(1.5.dp, GameDayColors.Rule)
                .onPreviewKeyEvent { event ->
                    val down = event.type == KeyEventType.KeyDown
                    if (!event.key.isGameDayConfirmKey()) {
                        if (down) focus.onKeyPress()
                        return@onPreviewKeyEvent false
                    }
                    // The OK that opened this menu may still be held; its release must not tune a channel.
                    if (down && event.nativeKeyEvent.repeatCount == 0) selectPressed = true
                    !selectPressed
                }.focusGroup()
                .testTag(SPORTS_CHANNEL_PICKER_TAG),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(PANEL_PADDING),
            modifier = Modifier.padding(start = PANEL_PADDING, end = PANEL_PADDING),
        ) {
            PickerMenu(
                game = game,
                isFollowed = isFollowed,
                actions = actions,
                onSetReminder =
                    firstTarget?.takeIf { canSetReminder }?.let { target ->
                        { actions.onSetReminder(target.streamId.toString()) }
                    },
                focus = focus,
                modifier = Modifier.width(MENU_WIDTH).fillMaxHeight().padding(vertical = PANEL_PADDING),
            )
            if (sections.isNullOrEmpty()) {
                PickerStatus(loading = sections == null, Modifier.weight(1f).fillMaxHeight())
            } else {
                PickerChannels(game, sections, playback, teamChannels, today, actions, focus, gridState, Modifier.weight(1f))
            }
        }
    }
}

/** The menu comes first, so it holds focus until the channels are in; a channel that cannot play takes none. */
private fun pickerLayout(
    game: ScheduleGameDto,
    sections: List<SportsChannelRows>,
    playback: SportsPlaybackHelper,
    firstChannelId: String?,
    canSetReminder: Boolean,
): TeamBoardLayout {
    val playable = sections.map { section -> section.copy(rows = section.rows.filter { playback.target(it.channel) != null }) }
    return TeamBoardLayout(
        focusable =
            buildList {
                add(PickerKeys.DETAILS)
                if (followKeyFor(game.away) != null) add(PickerKeys.FOLLOW_AWAY)
                if (followKeyFor(game.home) != null) add(PickerKeys.FOLLOW_HOME)
                if (canSetReminder) add(PickerKeys.REMINDER)
                playable.forEach { section -> section.rows.mapTo(this) { it.key } }
            },
        items = sportsChannelItemKeys(sections, labelFirst = true),
        initial = firstSportsChannelKey(playable, firstChannelId) ?: PickerKeys.DETAILS,
    )
}

@Composable
private fun PickerMenu(
    game: ScheduleGameDto,
    isFollowed: (ScheduleTeamDto) -> Boolean,
    actions: SportsChannelPickerActions,
    onSetReminder: (() -> Unit)?,
    focus: SportsHubFocus,
    modifier: Modifier = Modifier,
) {
    @Composable
    fun Follow(
        team: ScheduleTeamDto?,
        key: String,
    ) {
        if (team == null || followKeyFor(team) == null) return
        val followed = isFollowed(team)
        GameDayMenuRow(
            label =
                stringResource(
                    if (followed) R.string.livetv_sports_unfollow_team else R.string.livetv_sports_follow_team,
                    team.compactName.ifEmpty { team.abbr },
                ),
            icon = followIcon(followed),
            onClick = { actions.onFollowTeam(team) },
            modifier = Modifier.hubFocus(focus, key).gameDayFollowSemantics(team, followed),
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap), modifier = modifier) {
        val league = game.leagueName.trim().ifEmpty { game.league.trim() }
        if (league.isNotEmpty()) {
            GameDayFitText(
                text = league.liveTvDisplayUppercase(),
                style = GameDayType.Label,
                color = GameDayColors.TextMuted,
            )
        }
        GameDayMatchup(game, Modifier.padding(bottom = 6.dp))
        GameDayMenuRow(
            label = stringResource(R.string.livetv_sports_game_details),
            icon = Icons.Outlined.Info,
            onClick = actions.onOpenDetails,
            modifier = Modifier.hubFocus(focus, PickerKeys.DETAILS).testTag(SPORTS_CHANNEL_PICKER_DETAILS_TAG),
        )
        Follow(game.away, PickerKeys.FOLLOW_AWAY)
        Follow(game.home, PickerKeys.FOLLOW_HOME)
        GameDayMenuRow(
            label = stringResource(R.string.livetv_sports_set_reminder),
            icon = Icons.Outlined.Notifications,
            onClick = onSetReminder,
            modifier = Modifier.hubFocus(focus, PickerKeys.REMINDER).testTag(SPORTS_CHANNEL_PICKER_REMINDER_TAG),
        )
    }
}

@Composable
private fun PickerStatus(
    loading: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        modifier = modifier,
    ) {
        if (loading) LiveTvSpinner(size = 40.dp)
        Text(
            text = stringResource(if (loading) R.string.livetv_sports_channels_loading else R.string.livetv_sports_no_channels),
            style = GameDayType.Message,
            color = GameDayColors.Text,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PickerChannels(
    game: ScheduleGameDto,
    sections: List<SportsChannelRows>,
    playback: SportsPlaybackHelper,
    teamChannels: Boolean,
    today: LocalDate,
    actions: SportsChannelPickerActions,
    focus: SportsHubFocus,
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
) {
    val words = sportsChannelWords()
    val tagOf = rememberSportsChannelTags(game)
    val scrollSpec = rememberGameDayScrollSpec(lead = 48.dp, trail = GameDayDimens.EdgeFadeClearance)
    CompositionLocalProvider(LocalBringIntoViewSpec provides scrollSpec) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(CHANNEL_COLUMNS),
            state = gridState,
            contentPadding = PaddingValues(vertical = PANEL_PADDING),
            verticalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            horizontalArrangement = Arrangement.spacedBy(GameDayDimens.Gap),
            modifier = modifier.fillMaxHeight().gameDayVerticalEdgeFade(gridState),
        ) {
            sportsChannelItems(
                sections = sections,
                labelFirst = true,
                wholeTitle = R.string.livetv_sports_channel_picker_title,
            ) { section, row ->
                val target = remember(row.channel) { playback.target(row.channel) }
                SportsChannelTile(
                    channel = row.channel,
                    grouped = section.header != null,
                    expected = isExpectedSportsChannel(row.channel, teamChannels),
                    today = today,
                    words = words,
                    tag = tagOf(row.channel),
                    onClick = target?.let { { actions.onTune(it) } },
                    modifier =
                        Modifier
                            .hubFocus(focus, row.key)
                            .testTag(sportsChannelPickerRowTag(row.channel.id)),
                )
            }
        }
    }
}
