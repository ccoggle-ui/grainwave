// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes

/**
 * Programme status badges ordered by display priority when horizontal space is tight:
 * `LIVE > PREMIERE > NEW > REPEAT`.
 */
internal enum class GuideBadgeKind {
    LIVE,
    PREMIERE,
    NEW,
    REPEAT,
}

private val GUIDE_PROGRESS_BAR_SHAPE = RoundedCornerShape(2.dp)
internal val GUIDE_PROGRESS_BAR_HEIGHT = 3.dp

/** Elapsed fraction in `0f..1f` while `[startMs, endMs)` is airing at [nowUtcMs], or null otherwise. */
internal fun guideElapsedFraction(startMs: Long, endMs: Long, nowUtcMs: Long): Float? {
    val durationMs = endMs - startMs
    if (durationMs <= 0L || nowUtcMs !in startMs until endMs) return null
    return ((nowUtcMs - startMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}

/** Small text badge for a guide cell ([compact] = true) or the preview pane ([compact] = false). */
@Composable
internal fun GuideBadgePill(
    kind: GuideBadgeKind,
    compact: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val labelRes = when (kind) {
        GuideBadgeKind.LIVE -> R.string.livetv_guide_grid_live
        GuideBadgeKind.PREMIERE -> R.string.livetv_guide_grid_premiere
        GuideBadgeKind.NEW -> R.string.livetv_guide_grid_new
        GuideBadgeKind.REPEAT -> R.string.livetv_guide_grid_repeat
    }
    val containerColor = when (kind) {
        GuideBadgeKind.LIVE -> LiveTvColors.Stop.copy(alpha = 0.22f)
        GuideBadgeKind.PREMIERE -> LiveTvColors.WarningAmber.copy(alpha = 0.20f)
        GuideBadgeKind.NEW -> LiveTvColors.Paper.copy(alpha = 0.16f)
        GuideBadgeKind.REPEAT -> Color.White.copy(alpha = 0.09f)
    }
    val textColor = when (kind) {
        GuideBadgeKind.LIVE -> LiveTvColors.StopText
        GuideBadgeKind.PREMIERE -> LiveTvColors.WarningAmber
        GuideBadgeKind.NEW -> LiveTvColors.Paper
        GuideBadgeKind.REPEAT -> LiveTvColors.SecondaryText
    }
    Box(
        modifier = modifier
            .clip(LiveTvShapes.RowShape)
            .background(containerColor)
            .padding(horizontal = if (compact) 5.dp else 6.dp, vertical = 1.dp),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = if (compact) 10.sp else 11.sp,
                lineHeight = if (compact) 13.sp else 14.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = textColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/** Compact genre text badge rendered inside a guide cell when style is `GuideGenreStyle.BADGE`. */
@Composable
internal fun GuideGenreBadgePill(
    genre: GuideGenre,
    fillColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
) {
    val baseStyle = MaterialTheme.typography.labelSmall
    val textStyle = remember(baseStyle) {
        baseStyle.copy(
            fontSize = 10.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    Box(
        modifier = modifier
            .clip(LiveTvShapes.RowShape)
            .background(fillColor)
            .border(1.dp, borderColor, LiveTvShapes.RowShape)
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = stringResource(guideGenreLabelRes(genre)),
            style = textStyle,
            color = LiveTvColors.Paper,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

/** Small star + label pill shown in [GuidePreviewPane] when a programme matches a highlight rule. */
@Composable
internal fun GuideHighlightBadgePill(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .widthIn(max = 160.dp)
            .clip(LiveTvShapes.RowShape)
            .background(accentColor.copy(alpha = 0.20f))
            .border(1.dp, accentColor.copy(alpha = 0.65f), LiveTvShapes.RowShape)
            .padding(horizontal = 6.dp, vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = stringResource(R.string.livetv_guide_look_highlight_marker_cd),
            tint = accentColor,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = LiveTvColors.Paper,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Small bell marker indicating a programme has a reminder set. */
@Composable
internal fun GuideReminderMarker(modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Rounded.Notifications,
        contentDescription = stringResource(R.string.livetv_guide_grid_reminder_marker),
        tint = LiveTvColors.WarningAmber,
        modifier = modifier.size(13.dp),
    )
}

/** Small record dot indicating a programme has a scheduled or in-progress recording. */
@Composable
internal fun GuideRecordingMarker(modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Rounded.FiberManualRecord,
        contentDescription = stringResource(R.string.livetv_guide_grid_recording_marker),
        tint = LiveTvColors.Stop,
        modifier = modifier.size(11.dp),
    )
}

/** Thin elapsed progress bar for an airing programme. */
@Composable
internal fun GuideProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    trackColor: Color = Color.White.copy(alpha = 0.20f),
    fillColor: Color = LiveTvColors.Paper,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(GUIDE_PROGRESS_BAR_HEIGHT)
            .clip(GUIDE_PROGRESS_BAR_SHAPE)
            .background(trackColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(GUIDE_PROGRESS_BAR_HEIGHT)
                .clip(GUIDE_PROGRESS_BAR_SHAPE)
                .background(fillColor),
        )
    }
}
