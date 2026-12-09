// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.parseGuideInstantMs

/** The channel a long press opened the actions sheet for, with the programme under the press if any. */
internal data class ChannelActionsTarget(
    val channel: LiveChannelEntity,
    val programme: GuideProgrammeDto?,
)

/** [programme] when it has not started yet at [nowUtcMs]; a reminder for a started programme does nothing. */
internal fun reminderProgrammeFor(programme: GuideProgrammeDto?, nowUtcMs: Long): GuideProgrammeDto? =
    programme?.takeIf { candidate -> parseGuideInstantMs(candidate.start)?.let { it > nowUtcMs } == true }

/**
 * The long-press actions sheet: favorite and, when a future programme exists, reminder.
 *
 * Stateless: the caller decides the favorite state and the reminder programme. Each action closes
 * the sheet, so a second toggle cannot be issued while the first write is still in flight.
 * Channel ordering is not on this sheet; it opens from the guide's overflow menu.
 */
@Composable
internal fun ChannelActionsSheet(
    target: ChannelActionsTarget,
    isFavorite: Boolean,
    reminderProgramme: GuideProgrammeDto?,
    onToggleFavorite: (String) -> Unit,
    onSetReminder: (LiveChannelEntity, GuideProgrammeDto) -> Unit,
    onDismiss: () -> Unit,
    onRecord: ((LiveChannelEntity, GuideProgrammeDto?) -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = target.channel.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
            )
            SheetAction(
                label = stringResource(
                    if (isFavorite) {
                        R.string.livetv_phone_action_favorite_remove
                    } else {
                        R.string.livetv_phone_action_favorite_add
                    },
                ),
                onClick = {
                    onToggleFavorite(target.channel.channelId)
                    onDismiss()
                },
            )
            reminderProgramme?.let { programme ->
                SheetAction(
                    label = stringResource(R.string.livetv_phone_action_reminder),
                    onClick = {
                        onSetReminder(target.channel, programme)
                        onDismiss()
                    },
                )
            }
            if (onRecord != null) {
                SheetAction(
                    label = stringResource(R.string.livetv_phone_action_record),
                    onClick = {
                        onRecord(target.channel, target.programme)
                        onDismiss()
                    },
                )
            }
            SheetAction(
                label = stringResource(R.string.livetv_phone_action_close),
                onClick = onDismiss,
            )
        }
    }
}

/** One full-width sheet row with a 48dp touch target. */
@Composable
private fun SheetAction(
    label: String,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text = label)
    }
}
