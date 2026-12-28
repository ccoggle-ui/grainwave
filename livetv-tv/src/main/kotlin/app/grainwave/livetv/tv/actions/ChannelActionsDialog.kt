// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.actions

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
 * The long-press menu for a channel row or guide cell, styled after the host `TvOptionDialog`.
 *
 * Rows, top to bottom: add/remove favorite, move (the order editor, [onMove]), set reminder (only
 * when [upcomingProgramme] is still in the future), record, record with extra time (only with
 * [onRecordWithPadding]), open in multi-view, and close.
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
    onAddToList: (() -> Unit)? = null,
    /** Opens the extra time choice for this one recording; null when nothing about it can be changed. */
    onRecordWithPadding: (() -> Unit)? = null,
    viewModel: ChannelActionsViewModel = rememberChannelActionsViewModel(),
) {
    val state: ChannelActionsUiState by viewModel.state.collectAsState()
    DisposableEffect(viewModel, channel.channelId) {
        onDispose { viewModel.dismissFavoriteError() }
    }
    val isLocalChannel = isLocalChannelId(channel.channelId)
    val isFavorite = state.isFavorite(channel.channelId)
    // The clock is read once per opening: a menu is short-lived, and re-reading it per recomposition
    // would make the reminder row appear mid-interaction.
    val reminderProgramme = remember(channel.channelId, upcomingProgramme) {
        upcomingProgramme?.takeIf { isFutureProgramme(it, System.currentTimeMillis()) }
    }

    val favoriteLabel = stringResource(
        if (isFavorite) {
            R.string.livetv_channel_actions_favorite_remove
        } else {
            R.string.livetv_channel_actions_favorite_add
        },
    )
    val addToListLabel = stringResource(R.string.livetv_fav_lists_add_to_list)
    val moveLabel = stringResource(R.string.livetv_channel_actions_move)
    val reminderLabel = stringResource(R.string.livetv_channel_actions_reminder)
    val recordLabel = stringResource(R.string.livetv_channel_actions_record)
    val recordWithPaddingLabel = stringResource(R.string.livetv_channel_actions_record_with_padding)
    val multiViewLabel = stringResource(R.string.livetv_channel_actions_multiview)
    val closeLabel = stringResource(R.string.livetv_channel_actions_close)

    val options = buildList {
        add(
            LiveTvDialogOption(
                key = "favorite",
                title = favoriteLabel,
                icon = if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                onClick = {
                    if (!state.isWritingFavorites) viewModel.toggleFavorite(channel.channelId)
                },
            ),
        )
        if (onAddToList != null) {
            add(
                LiveTvDialogOption(
                    key = "add_to_list",
                    title = addToListLabel,
                    icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                    onClick = onAddToList,
                ),
            )
        }
        add(
            LiveTvDialogOption(
                key = "move",
                title = moveLabel,
                icon = Icons.Outlined.SwapVert,
                onClick = onMove,
            ),
        )
        if (state.canReminder && !isLocalChannel && reminderProgramme != null) {
            add(
                LiveTvDialogOption(
                    key = "reminder",
                    title = reminderLabel,
                    icon = Icons.Outlined.Notifications,
                    onClick = { onSetReminder(reminderProgramme) },
                ),
            )
        }
        if (state.canRecord && !isLocalChannel && onRecord != null) {
            add(
                LiveTvDialogOption(
                    key = "record",
                    title = recordLabel,
                    icon = Icons.Outlined.FiberManualRecord,
                    onClick = onRecord,
                ),
            )
            if (onRecordWithPadding != null) {
                add(
                    LiveTvDialogOption(
                        key = "record_with_padding",
                        title = recordWithPaddingLabel,
                        icon = Icons.Outlined.Timer,
                        onClick = onRecordWithPadding,
                    ),
                )
            }
        }
        if (onOpenInMultiView != null) {
            add(
                LiveTvDialogOption(
                    key = "multiview",
                    title = multiViewLabel,
                    icon = Icons.Outlined.GridView,
                    onClick = onOpenInMultiView,
                ),
            )
        }
        add(
            LiveTvDialogOption(
                key = "close",
                title = closeLabel,
                icon = Icons.Outlined.Close,
                onClick = onDismiss,
            ),
        )
    }

    val error = state.favoriteError
    LiveTvOptionDialog(
        title = channel.name,
        eyebrow = channel.displayNumber.takeIf { it.isNotEmpty() },
        options = options,
        onDismiss = onDismiss,
        initialFocusKey = "favorite",
        footerContent = if (error != null) {
            {
                Text(
                    text = stringResource(
                        if (error.wasFavorite) {
                            R.string.livetv_channel_actions_remove_failed
                        } else {
                            R.string.livetv_channel_actions_add_failed
                        },
                    ),
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.StopText,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        } else {
            null
        },
    )
}

/**
 * The menu's [ChannelActionsViewModel], built from the core-registered [GuideChannelSource].
 */
@Composable
private fun rememberChannelActionsViewModel(): ChannelActionsViewModel {
    val guideChannelSource: GuideChannelSource = koinInject()
    val favorites: ChannelFavorites = remember(guideChannelSource) { GuideSourceFavorites(guideChannelSource) }
    val capabilities = remember(guideChannelSource) {
        guideChannelSource.state.map { it.capabilities }.distinctUntilChanged()
    }
    return viewModel { ChannelActionsViewModel(favorites = favorites, capabilities = capabilities) }
}
