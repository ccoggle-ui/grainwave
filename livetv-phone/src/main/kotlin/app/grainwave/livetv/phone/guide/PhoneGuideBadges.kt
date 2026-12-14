// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText

/**
 * Programme status badges ordered by display priority when horizontal space is tight:
 * `LIVE > PREMIERE > NEW > REPEAT`.
 */
internal enum class PhoneGuideBadgeKind {
    LIVE,
    PREMIERE,
    NEW,
    REPEAT,
}

private val COMPACT_BADGE_SHAPE = RoundedCornerShape(4.dp)
private val DETAILS_BADGE_SHAPE = RoundedCornerShape(6.dp)
private val LIVE_BADGE_TEXT_COLOR = Color(0xFFFF6961)

internal val PHONE_GUIDE_PROGRESS_BAR_HEIGHT: Dp = 2.5.dp
internal val PHONE_GUIDE_PROGRESS_TRACK_COLOR: Color = Color.White.copy(alpha = 0.20f)

/** Elapsed fraction in `0f..1f` while `[startMs, endMs)` is airing at [nowUtcMs], or null otherwise. */
internal fun phoneGuideElapsedFraction(startMs: Long, endMs: Long, nowUtcMs: Long): Float? {
    val durationMs = endMs - startMs
    if (durationMs <= 0L || nowUtcMs !in startMs until endMs) return null
    return ((nowUtcMs - startMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}

/** Small text badge for guide cells and list rows ([compact] = true) or the details sheet ([compact] = false). */
@Composable
internal fun PhoneGuideBadgePill(
    kind: PhoneGuideBadgeKind,
    compact: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val labelRes = when (kind) {
        PhoneGuideBadgeKind.LIVE -> R.string.livetv_phone_guide_badge_live
        PhoneGuideBadgeKind.PREMIERE -> R.string.livetv_phone_guide_badge_premiere
        PhoneGuideBadgeKind.NEW -> R.string.livetv_phone_guide_badge_new
        PhoneGuideBadgeKind.REPEAT -> R.string.livetv_phone_guide_badge_repeat
    }
    val containerColor = when (kind) {
        PhoneGuideBadgeKind.LIVE -> LiveTvPhoneColors.Destructive.copy(alpha = 0.24f)
        PhoneGuideBadgeKind.PREMIERE -> LiveTvPhoneColors.Warning.copy(alpha = 0.20f)
        PhoneGuideBadgeKind.NEW -> LiveTvPhoneColors.Paper.copy(alpha = 0.16f)
        PhoneGuideBadgeKind.REPEAT -> Color.White.copy(alpha = 0.09f)
    }
    val textColor = when (kind) {
        PhoneGuideBadgeKind.LIVE -> LIVE_BADGE_TEXT_COLOR
        PhoneGuideBadgeKind.PREMIERE -> LiveTvPhoneColors.Warning
        PhoneGuideBadgeKind.NEW -> LiveTvPhoneColors.Paper
        PhoneGuideBadgeKind.REPEAT -> LiveTvPhoneColors.SecondaryText
    }
    val borderColor = when (kind) {
        PhoneGuideBadgeKind.LIVE -> LiveTvPhoneColors.Destructive.copy(alpha = 0.55f)
        PhoneGuideBadgeKind.PREMIERE -> LiveTvPhoneColors.Warning.copy(alpha = 0.50f)
        PhoneGuideBadgeKind.NEW -> LiveTvPhoneColors.Outline
        PhoneGuideBadgeKind.REPEAT -> LiveTvPhoneColors.Outline
    }
    val shape = if (compact) COMPACT_BADGE_SHAPE else DETAILS_BADGE_SHAPE
    Box(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .then(if (compact) Modifier else Modifier.border(1.dp, borderColor, shape))
            .padding(
                horizontal = if (compact) 4.dp else 8.dp,
                vertical = if (compact) 1.dp else 2.dp,
            ),
    ) {
        Text(
            text = stringResource(labelRes),
            style = if (compact) {
                LiveTvPhoneText.Small.copy(
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            } else {
                LiveTvPhoneText.Small.copy(fontWeight = FontWeight.Bold)
            },
            color = textColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/** Small bell marker indicating a programme has a reminder set. */
@Composable
internal fun PhoneGuideReminderMarker(
    modifier: Modifier = Modifier,
    size: Dp = 12.dp,
) {
    Icon(
        imageVector = Icons.Rounded.Notifications,
        contentDescription = stringResource(R.string.livetv_phone_guide_marker_reminder),
        tint = LiveTvPhoneColors.Warning,
        modifier = modifier.size(size),
    )
}

/** Small record dot indicating a programme has a scheduled or in-progress recording. */
@Composable
internal fun PhoneGuideRecordingMarker(
    modifier: Modifier = Modifier,
    size: Dp = 10.dp,
) {
    Icon(
        imageVector = Icons.Rounded.FiberManualRecord,
        contentDescription = stringResource(R.string.livetv_phone_guide_marker_recording),
        tint = LiveTvPhoneColors.Destructive,
        modifier = modifier.size(size),
    )
}

/** Compact genre text badge rendered inside a phone EPG cell when style is `GuideGenreStyle.BADGE`. */
@Composable
internal fun PhoneGuideGenreBadgePill(
    label: String,
    fillColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(COMPACT_BADGE_SHAPE)
            .background(fillColor)
            .border(1.dp, borderColor, COMPACT_BADGE_SHAPE)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    ) {
        Text(
            text = label,
            style = LiveTvPhoneText.Small.copy(
                fontSize = 9.5.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = LiveTvPhoneColors.OnSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Small star marker indicating a programme matches a highlight rule. */
@Composable
internal fun PhoneGuideHighlightStarMarker(
    accentColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 12.dp,
) {
    Icon(
        imageVector = Icons.Rounded.Star,
        contentDescription = stringResource(R.string.livetv_phone_guide_look_highlight_marker_cd),
        tint = accentColor,
        modifier = modifier.size(size),
    )
}

/** Small star + rule label pill shown in [app.grainwave.livetv.phone.ProgrammeDetailsSheet] for highlighted programmes. */
@Composable
internal fun PhoneGuideHighlightBadgePill(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .widthIn(max = 200.dp)
            .clip(DETAILS_BADGE_SHAPE)
            .background(accentColor.copy(alpha = 0.20f))
            .border(1.dp, accentColor.copy(alpha = 0.65f), DETAILS_BADGE_SHAPE)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = stringResource(R.string.livetv_phone_guide_look_highlight_marker_cd),
            tint = accentColor,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            style = LiveTvPhoneText.Small.copy(fontWeight = FontWeight.SemiBold),
            color = LiveTvPhoneColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
