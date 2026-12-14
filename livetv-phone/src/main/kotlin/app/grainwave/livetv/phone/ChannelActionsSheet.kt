// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.guideGenreOf
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.guide.LocalGuideGenrePalette
import app.grainwave.livetv.phone.guide.guideGenreFill
import app.grainwave.livetv.phone.guide.labelRes
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.source.SourceCapabilities

/** The channel a long press opened the actions sheet for, with the programme under the press if any. */
internal data class ChannelActionsTarget(
    val channel: LiveChannelEntity,
    val programme: GuideProgrammeDto?,
)

/** True when [channelId] is a negative local channel id allocated for a direct source. */
internal fun isLocalChannelId(channelId: String): Boolean =
    channelId.toIntOrNull()?.let { it < 0 } == true

/** Per-channel [SourceCapabilities] derived from the negative-id convention when no state is passed. */
internal fun capabilitiesForChannel(channelId: String): SourceCapabilities =
    if (isLocalChannelId(channelId)) SourceCapabilities.LOCAL else SourceCapabilities.GATEWAY

/** [programme] when it has not started yet at [nowUtcMs]; a reminder for a started programme does nothing. */
internal fun reminderProgrammeFor(programme: GuideProgrammeDto?, nowUtcMs: Long): GuideProgrammeDto? =
    programme?.takeIf { candidate -> parseGuideInstantMs(candidate.start)?.let { it > nowUtcMs } == true }

/**
 * The long-press actions sheet: favorite and, when a future programme exists, reminder.
 *
 * Stateless: the caller decides the favorite state and the reminder programme. Each action closes
 * the sheet, so a second toggle cannot be issued while the first write is still in flight.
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
    detailsProgramme: GuideProgrammeDto? = target.programme,
    onShowDetails: ((LiveChannelEntity, GuideProgrammeDto) -> Unit)? = null,
    onAddToList: ((LiveChannelEntity) -> Unit)? = null,
    capabilities: SourceCapabilities = capabilitiesForChannel(target.channel.channelId),
) {
    val headerText = listOf(target.channel.displayNumber, target.channel.name)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    val selectedProgramme = target.programme
    val programmeGenre = remember(
        selectedProgramme?.id,
        selectedProgramme?.category,
        selectedProgramme?.title,
    ) {
        selectedProgramme?.let(::guideGenreOf)
    }
    val palette = LocalGuideGenrePalette.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LiveTvPhoneColors.DialogSurface,
        contentColor = LiveTvPhoneColors.Foreground,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.24f)),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = headerText,
                    color = LiveTvPhoneColors.OnSurface,
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selectedProgramme != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = selectedProgramme.title,
                            style = LiveTvPhoneText.Body,
                            color = LiveTvPhoneColors.SecondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (programmeGenre != null) {
                            val badgeShape = RoundedCornerShape(6.dp)
                            val badgeBg = guideGenreFill(programmeGenre, palette = palette)
                                .compositeOver(LiveTvPhoneColors.DialogSurface)
                            val badgeBorder = palette.baseColor(programmeGenre).copy(alpha = 0.60f)
                            Box(
                                modifier = Modifier
                                    .clip(badgeShape)
                                    .background(badgeBg)
                                    .border(1.dp, badgeBorder, badgeShape)
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = stringResource(programmeGenre.labelRes()),
                                    style = LiveTvPhoneText.Small.copy(fontWeight = FontWeight.Medium),
                                    color = LiveTvPhoneColors.OnSurface,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            if (detailsProgramme != null && onShowDetails != null) {
                SheetActionRow(
                    icon = Icons.Outlined.Info,
                    label = stringResource(R.string.livetv_phone_action_details),
                    onClick = {
                        onDismiss()
                        onShowDetails(target.channel, detailsProgramme)
                    },
                )
            }
            SheetActionRow(
                icon = if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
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
            if (onAddToList != null) {
                SheetActionRow(
                    icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                    label = stringResource(R.string.livetv_fav_lists_action_add_to_list),
                    onClick = {
                        onDismiss()
                        onAddToList(target.channel)
                    },
                )
            }
            if (capabilities.canReminders) {
                reminderProgramme?.let { programme ->
                    SheetActionRow(
                        icon = Icons.Outlined.Notifications,
                        label = stringResource(R.string.livetv_phone_action_reminder),
                        onClick = {
                            onSetReminder(target.channel, programme)
                            onDismiss()
                        },
                    )
                }
            }
            if (capabilities.canRecord && onRecord != null) {
                SheetActionRow(
                    icon = Icons.Outlined.FiberManualRecord,
                    label = stringResource(R.string.livetv_phone_action_record),
                    onClick = {
                        onRecord(target.channel, target.programme)
                        onDismiss()
                    },
                )
            }
            SheetActionRow(
                icon = Icons.Outlined.Close,
                label = stringResource(R.string.livetv_phone_action_close),
                onClick = onDismiss,
            )
        }
    }
}

/** One full-width left-aligned sheet row matching host `SiloMenuItem` with a 48dp touch target. */
@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .liveTvRowDivider(show = true, startInset = 20.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LiveTvPhoneColors.MenuIcon,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            color = LiveTvPhoneColors.Foreground,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
