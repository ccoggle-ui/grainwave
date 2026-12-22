// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterDetailChannels
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsTuneTarget
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvOptionDialogRow
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import app.grainwave.livetv.tv.ui.liveTvDialogSurface

/** Test tag of the channel picker's column. */
internal const val SPORTS_CHANNEL_PICKER_TAG: String = "sports_channel_picker"

/** Test tag of the picker row for [channelId]. */
internal fun sportsChannelPickerRowTag(channelId: String): String = "sports_channel_picker_$channelId"

/**
 * The long-press menu of a game card, styled after the host `TvOptionDialog`:
 * the game's details, Follow for each team that can be followed, Set reminder,
 * then every channel carrying the game.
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
    val tuneOrder = remember(visible, teamChannels) { playback.tuneOrder(visible.orEmpty()) }
    val groups =
        remember(visible, tuneOrder, teamChannels) {
            visible?.let { sportsChannelGroups(rankSportsChannels(it, tuneOrder), teamChannels) }
        }
    val firstTarget = tuneOrder.firstOrNull()
    val upcoming = SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE
    val detailsFocus = remember { FocusRequester() }
    val channelFocus = remember { FocusRequester() }
    var viewerMoved by remember(game.id) { mutableStateOf(false) }
    var selectPressed by remember(game.id) { mutableStateOf(false) }
    LaunchedEffect(game.id, firstTarget != null) {
        if (viewerMoved) return@LaunchedEffect
        withFrameNanos { }
        requestFocusWhenAttached(stopWhen = { viewerMoved }) {
            if (firstTarget != null) channelFocus else detailsFocus
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvColors.DialogScrim)
                .padding(horizontal = 36.dp, vertical = 42.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(440.dp)
                    .heightIn(max = 500.dp)
                    .liveTvDialogSurface(LiveTvShapes.OptionDialogShape)
                    .onPreviewKeyEvent { event ->
                        val down = event.type == KeyEventType.KeyDown
                        if (event.key != Key.DirectionCenter && event.key != Key.Enter) {
                            if (down) viewerMoved = true
                            return@onPreviewKeyEvent false
                        }
                        // The OK that opened this menu may still be held; its release must not tune a channel.
                        if (down && event.nativeKeyEvent.repeatCount == 0) selectPressed = true
                        !selectPressed
                    }
                    .focusGroup()
                    .padding(start = 10.dp, end = 10.dp, top = 14.dp, bottom = 10.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag(SPORTS_CHANNEL_PICKER_TAG),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val league = game.leagueName.ifBlank { game.league.uppercase() }
                    if (league.isNotBlank()) {
                        Text(
                            text = league.liveTvDisplayUppercase(),
                            style = LiveTvType.eyebrow(),
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = game.title,
                        style = LiveTvType.dialogTitle(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .height(1.dp)
                        .background(LiveTvColors.Hairline),
                )
                LiveTvOptionDialogRow(
                    title = stringResource(R.string.livetv_sports_game_details),
                    icon = Icons.Outlined.Info,
                    onClick = onOpenDetails,
                    modifier = Modifier.focusRequester(detailsFocus),
                )
                listOfNotNull(game.away, game.home).forEach { team ->
                    if (followKeyFor(team) != null) {
                        val following = isFollowed(team)
                        LiveTvOptionDialogRow(
                            title = stringResource(
                                if (following) R.string.livetv_sports_unfollow_team else R.string.livetv_sports_follow_team,
                                team.name,
                            ),
                            selected = following,
                            icon = if (following) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            onClick = { onFollowTeam(team) },
                        )
                    }
                }
                LiveTvOptionDialogRow(
                    title = stringResource(R.string.livetv_sports_set_reminder),
                    enabled = upcoming && firstTarget != null,
                    icon = Icons.Outlined.Notifications,
                    onClick = { firstTarget?.let { onSetReminder(it.streamId.toString()) } },
                    modifier = Modifier.testTag(SPORTS_CHANNEL_PICKER_TAG + "_reminder"),
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .height(1.dp)
                        .background(LiveTvColors.Hairline),
                )
                // Section headers, when there are any, stand in for the plain "Channels" title.
                if (groups.orEmpty().none { it.header != null }) {
                    Text(
                        text = stringResource(R.string.livetv_sports_channel_picker_title).liveTvDisplayUppercase(),
                        style = LiveTvType.eyebrow(),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                when {
                    groups == null ->
                        Text(
                            text = stringResource(R.string.livetv_sports_channels_loading),
                            style = LiveTvType.dialogBody(),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )

                    groups.isEmpty() ->
                        Text(
                            text = stringResource(R.string.livetv_sports_no_channels),
                            style = LiveTvType.dialogBody(),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )

                    else ->
                        groups.forEach { group ->
                            group.header?.let { section ->
                                Text(
                                    text = stringResource(section.titleRes).liveTvDisplayUppercase(),
                                    style = LiveTvType.eyebrow(),
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                        .semantics { heading() },
                                )
                            }
                            group.channels.forEach { channel ->
                                val target = playback.target(channel)
                                val expected =
                                    if (isExpectedSportsChannel(channel, teamChannels)) {
                                        stringResource(R.string.livetv_sports_channel_expected)
                                    } else {
                                        null
                                    }
                                LiveTvOptionDialogRow(
                                    title = listOf(channel.num.ifBlank { "--" }, channel.name).joinToString("  "),
                                    subtitle = listOfNotNull(expected, sportsChannelLabel(channel)).joinToString(" - "),
                                    enabled = target != null,
                                    icon = Icons.Outlined.Tv,
                                    onClick = { target?.let(onTune) },
                                    modifier = Modifier
                                        .testTag(sportsChannelPickerRowTag(channel.id))
                                        .then(
                                            if (channel.id == firstTarget?.channelId) {
                                                Modifier.focusRequester(channelFocus)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                )
                            }
                        }
                }
            }
        }
    }
}
