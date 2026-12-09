// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.sports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsTuneTarget
import app.grainwave.livetv.sports.followKeyFor
import app.grainwave.livetv.tv.R

/** Test tag of the channel picker's column. */
internal const val SPORTS_CHANNEL_PICKER_TAG: String = "sports_channel_picker"

/** Test tag of the picker row for [channelId]. */
internal fun sportsChannelPickerRowTag(channelId: String): String = "sports_channel_picker_$channelId"

/**
 * The long-press menu of a game card: the game's details, Follow for each team that can be
 * followed, Set reminder, then every channel carrying the game.
 *
 * [channels] is null while the channels load. The channel rows list all of them, the Teamarr event
 * channel first, then the gateway's own order; a channel whose id carries no numeric channel cannot
 * be played, so its row is disabled. [onSetReminder] gets the first playable channel's id.
 */
@Composable
internal fun SportsChannelPickerDialog(
    game: ScheduleGameDto,
    channels: List<DetailChannelDto>?,
    isFollowed: (ScheduleTeamDto) -> Boolean,
    onTune: (SportsTuneTarget) -> Unit,
    onFollowTeam: (ScheduleTeamDto) -> Unit,
    onOpenDetails: () -> Unit,
    onSetReminder: (channelId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val playback = remember { SportsPlaybackHelper() }
    val ordered: List<DetailChannelDto>? =
        remember(channels) {
            channels?.sortedWith(
                compareBy<DetailChannelDto>(
                    { if (SportsContract.normalizeChannelSource(it.source) == SportsContract.CHANNEL_SOURCE_TEAMARR) 0 else 1 },
                    { it.idx },
                ),
            )
        }
    val firstTarget = remember(ordered) { ordered?.firstNotNullOfOrNull { playback.target(it) } }
    val upcoming = SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(game.id) {
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true),
    ) {
        Surface {
            Column(
                modifier =
                    Modifier
                        .widthIn(min = 420.dp)
                        .heightIn(max = 640.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(32.dp)
                        .testTag(SPORTS_CHANNEL_PICKER_TAG),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = game.title,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Button(
                    onClick = onOpenDetails,
                    modifier = Modifier.fillMaxWidth().focusRequester(firstFocus),
                ) {
                    Text(text = stringResource(R.string.livetv_sports_game_details))
                }
                listOfNotNull(game.away, game.home).forEach { team ->
                    if (followKeyFor(team) != null) {
                        val following = isFollowed(team)
                        Button(onClick = { onFollowTeam(team) }, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(
                                    if (following) R.string.livetv_sports_unfollow_team else R.string.livetv_sports_follow_team,
                                    team.name,
                                ),
                            )
                        }
                    }
                }
                Button(
                    onClick = { firstTarget?.let { onSetReminder(it.streamId.toString()) } },
                    enabled = upcoming && firstTarget != null,
                    modifier = Modifier.fillMaxWidth().testTag(SPORTS_CHANNEL_PICKER_TAG + "_reminder"),
                ) {
                    Text(text = stringResource(R.string.livetv_sports_set_reminder))
                }

                Text(
                    text = stringResource(R.string.livetv_sports_channel_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                when {
                    ordered == null ->
                        Text(text = stringResource(R.string.livetv_sports_channels_loading), style = MaterialTheme.typography.bodyLarge)

                    ordered.isEmpty() ->
                        Text(text = stringResource(R.string.livetv_sports_no_channels), style = MaterialTheme.typography.bodyLarge)

                    else ->
                        ordered.forEach { channel ->
                            val target = playback.target(channel)
                            Button(
                                onClick = { target?.let(onTune) },
                                enabled = target != null,
                                modifier = Modifier.fillMaxWidth().testTag(sportsChannelPickerRowTag(channel.id)),
                            ) {
                                Text(
                                    text = listOf(channel.num.ifBlank { "--" }, channel.name).joinToString("  "),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                }
            }
        }
    }
}
