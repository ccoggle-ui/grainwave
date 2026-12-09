// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalTvMaterial3Api::class)

package app.grainwave.livetv.tv.actions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.tv.R
import org.koin.compose.koinInject

/**
 * True when [programme] has not started yet, i.e. a reminder for it still has something to do.
 *
 * A long press lands on whatever programme cell was under the cursor, past ones included, so this
 * is what keeps "Set reminder" off the menu for a programme that already started.
 */
internal fun isFutureProgramme(programme: GuideProgrammeDto, nowUtcMs: Long): Boolean =
    parseGuideInstantMs(programme.start)?.let { startMs -> startMs > nowUtcMs } ?: false

/**
 * The long-press menu for a channel row or guide cell.
 *
 * Rows, top to bottom: add/remove favorite, move (the order editor, [onMove]), set reminder (only
 * when [upcomingProgramme] is still in the future), record, open in multi-view. Record and
 * multi-view stay off the menu while their callbacks are null: todo 60 passes [onRecord] and todo
 * 62 [onOpenInMultiView] once those surfaces exist, and this menu needs no change then.
 *
 * The favorites row is optimistic: it flips on the key press, writes `PUT /me/favorites` through
 * [ChannelActionsViewModel], and reverts with an inline message when the gateway rejects the write.
 * Every row is a tv-material [Button], so the D-pad walks them in one vertical focus order and the
 * favorites row holds focus when the menu opens.
 */
@Composable
fun ChannelActionsDialog(
    channel: LiveChannelEntity,
    onDismiss: () -> Unit,
    onMove: () -> Unit,
    upcomingProgramme: GuideProgrammeDto? = null,
    onSetReminder: (GuideProgrammeDto) -> Unit = {},
    onRecord: (() -> Unit)? = null,
    onOpenInMultiView: (() -> Unit)? = null,
    viewModel: ChannelActionsViewModel = rememberChannelActionsViewModel(),
) {
    val state: ChannelActionsUiState by viewModel.state.collectAsState()
    val firstRow = remember { FocusRequester() }
    // The clock is read once per opening: a menu is short-lived, and re-reading it per recomposition
    // would make the reminder row appear mid-interaction.
    val reminderProgramme = remember(channel.channelId, upcomingProgramme) {
        upcomingProgramme?.takeIf { isFutureProgramme(it, System.currentTimeMillis()) }
    }

    LaunchedEffect(channel.channelId) {
        // One frame, so the buttons are attached and the request lands instead of throwing.
        withFrameNanos { }
        runCatching { firstRow.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnClickOutside = true),
    ) {
        Surface {
            Column(
                modifier = Modifier
                    .widthIn(min = 360.dp)
                    .padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channel.displayNumber.isNotEmpty()) {
                    Text(
                        text = channel.displayNumber,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                    )
                }
                Button(
                    onClick = { viewModel.toggleFavorite(channel.channelId) },
                    enabled = !state.isWritingFavorites,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(firstRow),
                ) {
                    Text(
                        text = stringResource(
                            if (state.isFavorite(channel.channelId)) {
                                R.string.livetv_channel_actions_favorite_remove
                            } else {
                                R.string.livetv_channel_actions_favorite_add
                            },
                        ),
                    )
                }
                Button(
                    onClick = onMove,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(R.string.livetv_channel_actions_move))
                }
                if (reminderProgramme != null) {
                    Button(
                        onClick = { onSetReminder(reminderProgramme) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.livetv_channel_actions_reminder))
                    }
                }
                if (onRecord != null) {
                    Button(
                        onClick = onRecord,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.livetv_channel_actions_record))
                    }
                }
                if (onOpenInMultiView != null) {
                    Button(
                        onClick = onOpenInMultiView,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(text = stringResource(R.string.livetv_channel_actions_multiview))
                    }
                }
                val error = state.favoriteError
                if (error != null) {
                    Text(
                        text = stringResource(
                            if (error.wasFavorite) {
                                R.string.livetv_channel_actions_remove_failed
                            } else {
                                R.string.livetv_channel_actions_add_failed
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(R.string.livetv_channel_actions_close))
                }
            }
        }
    }
}

/**
 * The menu's [ChannelActionsViewModel], built from the core-registered [ChannelRepository].
 *
 * Built here rather than resolved through Koin so the menu works before
 * `app.grainwave.livetv.tv.di.channelActionsModule` is added to `SiloTvApplication`'s module list;
 * once that one-line app seam lands, a caller can pass `koinViewModel()` instead.
 */
@Composable
private fun rememberChannelActionsViewModel(): ChannelActionsViewModel {
    val repository: ChannelRepository = koinInject()
    val favorites: ChannelFavorites = remember(repository) { ChannelRepositoryFavorites(repository) }
    return viewModel { ChannelActionsViewModel(favorites = favorites) }
}
