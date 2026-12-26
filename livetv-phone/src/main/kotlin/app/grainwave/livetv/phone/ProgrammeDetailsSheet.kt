// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.custom.HighlightRule
import app.grainwave.livetv.guide.guideGenreOf
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.guide.LocalGuideGenrePalette
import app.grainwave.livetv.phone.guide.LocalPhoneGuideLook
import app.grainwave.livetv.phone.guide.PhoneGuideBadgeKind
import app.grainwave.livetv.phone.guide.PhoneGuideBadgePill
import app.grainwave.livetv.phone.guide.PhoneGuideHighlightBadgePill
import app.grainwave.livetv.phone.guide.PhoneGuideHighlightStarMarker
import app.grainwave.livetv.phone.guide.guideGenreFill
import app.grainwave.livetv.phone.guide.labelRes
import app.grainwave.livetv.phone.guide.phoneHighlightRuleDisplayLabel
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.LiveTvSectionHeader
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.source.SourceCapabilities
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val MINUTE_MS: Long = 60_000L

/** The channel and programme shown in the phone guide's programme details sheet. */
internal data class ProgrammeDetailsTarget(
    val channel: LiveChannelEntity,
    val programme: GuideProgrammeDto,
)

/**
 * Programme details sheet for the phone guide: artwork when present, title/subtitle, air time and
 * duration, channel, genre/flags/categories, scrollable synopsis, and Watch / Remind / Record.
 */
@Composable
internal fun ProgrammeDetailsSheet(
    target: ProgrammeDetailsTarget,
    nowUtcMs: Long,
    isReminded: Boolean,
    isRecordingScheduled: Boolean,
    onWatch: (LiveChannelEntity) -> Unit,
    onSetReminder: ((LiveChannelEntity, GuideProgrammeDto) -> Unit)?,
    onRemoveReminder: ((GuideProgrammeDto) -> Unit)?,
    onRecord: ((LiveChannelEntity, GuideProgrammeDto, RecordingPadding?) -> Unit)?,
    onDismiss: () -> Unit,
    recordingPadding: RecordingPadding? = null,
    capabilities: SourceCapabilities = capabilitiesForChannel(target.channel.channelId),
    highlightRule: HighlightRule? = null,
) {
    val channel = target.channel
    val programme = target.programme
    val startMs = remember(programme.start) { parseGuideInstantMs(programme.start) }
    val endMs = remember(programme.end) { parseGuideInstantMs(programme.end) }
    val airing = startMs != null && endMs != null && nowUtcMs in startMs until endMs
    val canWatch = channel.channelId.toIntOrNull() != null
    val canRemind = capabilities.canReminders &&
        onSetReminder != null &&
        programme.id.isNotBlank() &&
        reminderProgrammeFor(programme, nowUtcMs) != null
    val canRecord = capabilities.canRecord &&
        onRecord != null &&
        endMs != null &&
        endMs > nowUtcMs
    val paddingChoice = recordingPaddingChoice(programme, nowUtcMs, canPad = recordingPadding != null)
    // Starts from the settings and changes only this recording.
    var padding by remember(programme.id, recordingPadding) { mutableStateOf(recordingPadding) }

    val channelLabel = remember(channel.displayNumber, channel.name) {
        listOf(channel.displayNumber, channel.name)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }
    val timeLine = formatProgrammeTimeLine(startMs = startMs, endMs = endMs, nowUtcMs = nowUtcMs)
    val subTitle = programme.subTitle?.trim()?.takeIf { it.isNotEmpty() }
    val description = programme.desc?.trim()?.takeIf { it.isNotEmpty() }
    val imageUrl = programme.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
    var imageFailed by remember(imageUrl) { mutableStateOf(false) }

    val genre = remember(programme.id, programme.category, programme.title) {
        guideGenreOf(programme)
    }
    val genreLabel = genre?.let { stringResource(it.labelRes()) }
    val look = LocalPhoneGuideLook.current
    val palette = LocalGuideGenrePalette.current
    val highlightColor = remember(highlightRule, look) {
        highlightRule?.let(look::highlightColorFor)
    }
    val anyFollowedTeamBadge = stringResource(R.string.livetv_phone_guide_look_highlights_followed_team_badge)
    val highlightLabel = highlightRule?.let { rule ->
        phoneHighlightRuleDisplayLabel(rule, anyFollowedTeamBadge).takeIf { it.isNotBlank() }
    }
    val extraCategories = remember(programme.category, genreLabel) {
        val seen = LinkedHashSet<String>()
        genreLabel?.lowercase(Locale.ROOT)?.let(seen::add)
        programme.category.mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            if (seen.add(trimmed.lowercase(Locale.ROOT))) trimmed else null
        }
    }
    val showLive = airing && programme.isLive
    val showPremiere = programme.isPremiere
    val showNew = programme.isNew
    val showRepeat = programme.isRepeat && !programme.isNew
    val hasBadges = genre != null ||
        highlightLabel != null ||
        showLive ||
        showPremiere ||
        showNew ||
        showRepeat ||
        extraCategories.isNotEmpty()

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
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
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (imageUrl != null && !imageFailed) {
                    val imageShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(imageShape)
                            .background(LiveTvPhoneColors.GroupedCell),
                    ) {
                        AsyncImage(
                            model = imageUrl,
                            contentDescription = programme.title,
                            contentScale = ContentScale.Crop,
                            onError = { imageFailed = true },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (channelLabel.isNotEmpty()) {
                        Text(
                            text = channelLabel,
                            style = LiveTvPhoneText.Caption.copy(
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                            color = LiveTvPhoneColors.SecondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (highlightColor != null) {
                            PhoneGuideHighlightStarMarker(
                                accentColor = highlightColor,
                                size = 18.dp,
                            )
                        }
                        Text(
                            text = programme.title,
                            color = LiveTvPhoneColors.OnSurface,
                            fontSize = 20.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (subTitle != null) {
                        Text(
                            text = subTitle,
                            style = LiveTvPhoneText.Headline.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = LiveTvPhoneColors.Foreground.copy(alpha = 0.80f),
                        )
                    }
                    if (timeLine != null) {
                        Text(
                            text = timeLine,
                            style = LiveTvPhoneText.RowDescription.copy(fontFeatureSettings = "tnum"),
                            color = LiveTvPhoneColors.SecondaryText,
                        )
                    }
                }

                if (hasBadges) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (highlightLabel != null && highlightColor != null) {
                            PhoneGuideHighlightBadgePill(
                                label = highlightLabel,
                                accentColor = highlightColor,
                            )
                        }
                        if (genre != null && genreLabel != null) {
                            val badgeBg = guideGenreFill(genre, palette = palette)
                                .compositeOver(LiveTvPhoneColors.DialogSurface)
                            val badgeBorder = palette.baseColor(genre).copy(alpha = 0.60f)
                            DetailsBadge(
                                label = genreLabel,
                                background = badgeBg,
                                border = badgeBorder,
                                textColor = LiveTvPhoneColors.OnSurface,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (showLive) {
                            PhoneGuideBadgePill(PhoneGuideBadgeKind.LIVE, compact = false)
                        }
                        if (showPremiere) {
                            PhoneGuideBadgePill(PhoneGuideBadgeKind.PREMIERE, compact = false)
                        }
                        if (showNew) {
                            PhoneGuideBadgePill(PhoneGuideBadgeKind.NEW, compact = false)
                        }
                        if (showRepeat) {
                            PhoneGuideBadgePill(PhoneGuideBadgeKind.REPEAT, compact = false)
                        }
                        extraCategories.forEach { category ->
                            DetailsBadge(
                                label = category,
                                background = LiveTvPhoneColors.ChipUnselectedBg,
                                border = LiveTvPhoneColors.Outline,
                                textColor = LiveTvPhoneColors.SecondaryText,
                            )
                        }
                    }
                }

                if (description != null) {
                    Text(
                        text = description,
                        style = LiveTvPhoneText.Body.copy(lineHeight = 21.sp),
                        color = LiveTvPhoneColors.Foreground.copy(alpha = 0.86f),
                    )
                }

                val shownPadding = padding
                if (canRecord && !isRecordingScheduled && shownPadding != null &&
                    paddingChoice != RecordingPaddingChoice.NONE
                ) {
                    Column {
                        LiveTvSectionHeader(stringResource(R.string.livetv_phone_recording_extra_time_title))
                        LiveTvSectionCard(containerColor = LiveTvPhoneColors.SurfaceContainerHighest) {
                            RecordingPaddingRows(
                                padding = shownPadding,
                                onChange = { padding = it },
                                showStartEarly = paddingChoice == RecordingPaddingChoice.START_AND_END,
                            )
                        }
                    }
                }
            }

            if (canWatch || canRemind || canRecord) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .liveTvRowDivider(show = true, startInset = 20.dp)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                ) {
                    if (canWatch) {
                        LiveTvActionButton(
                            text = stringResource(
                                if (airing) {
                                    R.string.livetv_phone_details_action_watch
                                } else {
                                    R.string.livetv_phone_details_action_watch_channel
                                },
                            ),
                            onClick = {
                                onDismiss()
                                onWatch(channel)
                            },
                            kind = if (airing) LiveTvButtonKind.Primary else LiveTvButtonKind.Glass,
                            fullWidth = false,
                            compact = true,
                            icon = Icons.Outlined.PlayArrow,
                        )
                    }
                    if (canRemind) {
                        LiveTvActionButton(
                            text = stringResource(
                                if (isReminded) {
                                    R.string.livetv_phone_reminder_saved
                                } else {
                                    R.string.livetv_phone_action_reminder
                                },
                            ),
                            onClick = {
                                if (isReminded) {
                                    onRemoveReminder?.invoke(programme)
                                } else {
                                    onSetReminder?.invoke(channel, programme)
                                }
                            },
                            kind = if (isReminded) LiveTvButtonKind.Primary else LiveTvButtonKind.Glass,
                            fullWidth = false,
                            compact = true,
                            enabled = !isReminded || onRemoveReminder != null,
                            icon = if (isReminded) Icons.Filled.Check else Icons.Outlined.Notifications,
                        )
                    }
                    if (canRecord) {
                        LiveTvActionButton(
                            text = stringResource(
                                if (isRecordingScheduled) {
                                    R.string.livetv_phone_recording_scheduled
                                } else {
                                    R.string.livetv_phone_action_record
                                },
                            ),
                            onClick = {
                                // The answer is a message on the guide, which this sheet would cover.
                                onDismiss()
                                onRecord?.invoke(channel, programme, padding)
                            },
                            kind = LiveTvButtonKind.Glass,
                            fullWidth = false,
                            compact = true,
                            enabled = !isRecordingScheduled,
                            icon = if (isRecordingScheduled) Icons.Filled.Check else Icons.Outlined.FiberManualRecord,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailsBadge(
    label: String,
    background: Color,
    border: Color,
    textColor: Color,
    fontWeight: FontWeight = FontWeight.Normal,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(background)
            .border(1.dp, border, shape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = LiveTvPhoneText.Small.copy(fontWeight = fontWeight),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private enum class RelativeDay {
    TODAY,
    TOMORROW,
    YESTERDAY,
    OTHER,
}

private fun relativeDayOf(targetMs: Long, nowMs: Long): RelativeDay {
    val target = Calendar.getInstance().apply { timeInMillis = targetMs }
    val cursor = Calendar.getInstance().apply { timeInMillis = nowMs }
    if (sameCalendarDay(target, cursor)) return RelativeDay.TODAY
    cursor.add(Calendar.DAY_OF_YEAR, 1)
    if (sameCalendarDay(target, cursor)) return RelativeDay.TOMORROW
    cursor.add(Calendar.DAY_OF_YEAR, -2)
    if (sameCalendarDay(target, cursor)) return RelativeDay.YESTERDAY
    return RelativeDay.OTHER
}

private fun sameCalendarDay(a: Calendar, b: Calendar): Boolean =
    a.get(Calendar.ERA) == b.get(Calendar.ERA) &&
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

@Composable
private fun formatProgrammeTimeLine(
    startMs: Long?,
    endMs: Long?,
    nowUtcMs: Long,
): String? {
    if (startMs == null || endMs == null) return null
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }
    val dayLabel = when (relativeDayOf(startMs, nowUtcMs)) {
        RelativeDay.TODAY -> stringResource(R.string.livetv_phone_details_today)
        RelativeDay.TOMORROW -> stringResource(R.string.livetv_phone_details_tomorrow)
        RelativeDay.YESTERDAY -> stringResource(R.string.livetv_phone_details_yesterday)
        RelativeDay.OTHER -> remember(startMs) {
            SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(startMs))
        }
    }
    val range = stringResource(
        R.string.livetv_phone_details_time_range,
        timeFormat.format(Date(startMs)),
        timeFormat.format(Date(endMs)),
    )
    val duration = formatProgrammeDuration(startMs, endMs)
    return listOfNotNull(dayLabel, range, duration).joinToString(" · ")
}

@Composable
private fun formatProgrammeDuration(startMs: Long, endMs: Long): String? {
    val totalMinutes = ((endMs - startMs) / MINUTE_MS).toInt()
    if (totalMinutes <= 0) return null
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours == 0 -> stringResource(R.string.livetv_phone_details_duration_minutes, minutes)
        minutes == 0 -> stringResource(R.string.livetv_phone_details_duration_hours, hours)
        else -> stringResource(R.string.livetv_phone_details_duration_hours_minutes, hours, minutes)
    }
}
