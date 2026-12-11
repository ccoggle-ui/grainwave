// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.phone.ui.LiveTvControlPill
import app.grainwave.livetv.phone.ui.LiveTvEmptyState
import app.grainwave.livetv.phone.ui.LiveTvPageScaffold
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.phone.ui.rememberLiveTvBottomContentPadding
import app.grainwave.livetv.reminders.Reminder

/**
 * The synced reminders list: every reminder the gateway holds for this account, with a remove
 * action on each row.
 */
@Composable
internal fun RemindersPhoneScreen(
    reminders: List<Reminder>,
    onRemove: (Reminder) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bottomExtra = rememberLiveTvBottomContentPadding()
    LiveTvPageScaffold(
        title = stringResource(R.string.livetv_phone_reminders_title),
        onBackClick = onBack,
        backDescription = stringResource(R.string.livetv_phone_back),
        modifier = modifier,
        bottomExtraPadding = bottomExtra,
    ) {
        if (reminders.isEmpty()) {
            item(key = "empty") {
                Box(
                    modifier = Modifier
                        .fillParentMaxSize()
                        .padding(bottom = bottomExtra),
                ) {
                    LiveTvEmptyState(
                        title = stringResource(R.string.livetv_phone_reminders_empty),
                        icon = Icons.Outlined.NotificationsNone,
                    )
                }
            }
        } else {
            item(key = "reminders-card") {
                LiveTvSectionCard {
                    reminders.forEach { reminder ->
                        ReminderRow(
                            reminder = reminder,
                            onRemove = { onRemove(reminder) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(
    reminder: Reminder,
    onRemove: () -> Unit,
) {
    val startLabel = reminder.startMs()?.let(::formatPhoneDateTime) ?: reminder.startUtc
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LiveTvPhoneDimens.OverviewRowMinHeight)
            .liveTvRowDivider(show = true, startInset = 60.dp)
            .padding(horizontal = LiveTvPhoneDimens.RowHorizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(LiveTvPhoneColors.IconTile),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Notifications,
                contentDescription = null,
                tint = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier.size(17.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = reminder.title.ifBlank { reminder.refId },
                style = LiveTvPhoneText.RowLabel,
                color = LiveTvPhoneColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = startLabel,
                style = LiveTvPhoneText.RowDescription.copy(fontFeatureSettings = "tnum"),
                color = LiveTvPhoneColors.SecondaryText,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        LiveTvControlPill(
            label = stringResource(R.string.livetv_phone_reminders_remove),
            destructive = true,
            onClick = onRemove,
        )
    }
}
