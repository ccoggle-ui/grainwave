// SPDX-License-Identifier: AGPL-3.0-or-later
// Channel label and description fallback adapted from JellyLive (owner-authored, relicensed by the author). Reused lines are attributed in git history; see NOTICE.md.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.grainwave.livetv.tv.guide

import android.app.ActivityManager
import android.content.Context
import android.text.format.DateFormat
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.custom.HighlightRule
import app.grainwave.livetv.guide.guideGenreOf
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import coil3.compose.AsyncImage
import java.util.Date
import kotlinx.coroutines.delay

// Compact 16:9 video box at 76 dp height so the guide grid keeps more full rows on screen.
private val PREVIEW_WIDTH = 135.dp
private val PREVIEW_HEIGHT = 76.dp
private val FALLBACK_LOGO_SIZE = 44.dp
private val LOW_MEMORY_LOGO_SIZE = 28.dp
private val LINE_GAP = 1.dp
private val PREVIEW_PROGRESS_PADDING_V = 2.dp

/**
 * The focused programme's details beside a small live preview of its channel.
 *
 * The pane only renders and applies [GuidePreviewPolicy]. It never tunes: when the policy turns
 * on it calls [onPreviewRequested] and when it turns off, or leaves composition, it calls
 * [onPreviewReleased]. The integration step decides what those mean for the shared
 * `LivePlayerController`. A preview holds a gateway stream slot, so the integration must release
 * it on [onPreviewReleased] (unless fullscreen already tuned that channel).
 *
 * [player] is the Media3 player to show, supplied by the integration. It may be null while the
 * controller is not ready; the pane then shows the logo.
 */
@Composable
fun GuidePreviewPane(
    channel: LiveChannelEntity?,
    programme: GuideProgrammeDto?,
    player: Player?,
    nowUtcMs: Long,
    onPreviewRequested: (LiveChannelEntity, GuideProgrammeDto?) -> Unit,
    onPreviewReleased: () -> Unit,
    modifier: Modifier = Modifier,
    hasReminder: Boolean = false,
    hasRecording: Boolean = false,
    deviceMemory: DeviceMemory = rememberDeviceMemory(),
    guideLook: ResolvedGuideLook = ResolvedGuideLook.Default,
    highlightRule: HighlightRule? = null,
    suppressed: Boolean = false,
) {
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }
    val noDescription = stringResource(R.string.livetv_guide_no_description)

    val channelKey = channel?.channelId
    val programmeKey = programme?.id
    val totalMem = remember(deviceMemory) { deviceMemory.totalMemBytes() }
    val lowMemory = totalMem < GuidePreviewPolicy.MIN_TOTAL_MEM_BYTES

    // The dwell timer restarts with every new channel: moving focus resets it to zero.
    var dwellMs by remember(channelKey) { mutableLongStateOf(0L) }
    LaunchedEffect(channelKey, suppressed) {
        if (suppressed) {
            dwellMs = 0L
            return@LaunchedEffect
        }
        delay(GuidePreviewPolicy.DWELL_MS)
        dwellMs = GuidePreviewPolicy.DWELL_MS
    }

    // The logo waits one frame past the channel arriving: the first AsyncImage in the process
    // initialises the image loader on the main thread, and on a cold guide open that cost must
    // land after the grid's first rows have placed, not inside the same frame.
    var logoReady by remember(channelKey) { mutableStateOf(false) }
    LaunchedEffect(channelKey) {
        if (channelKey == null) return@LaunchedEffect
        withFrameNanos { }
        logoReady = true
    }

    val airing = programme?.let { GuidePreviewPolicy.isAiring(it, nowUtcMs) } ?: false
    val previewEnabled = !suppressed &&
        channel != null &&
        GuidePreviewPolicy.isEnabled(totalMem, dwellMs, airing)

    DisposableEffect(previewEnabled, channelKey, programmeKey) {
        if (previewEnabled && channel != null) onPreviewRequested(channel, programme)
        onDispose { if (previewEnabled) onPreviewReleased() }
    }

    val logoUrl = channel?.logoUrl?.takeIf { it.isNotBlank() }
    val channelLabel = channel?.let { c ->
        listOfNotNull(
            c.displayNumber.takeIf { it.isNotBlank() },
            c.name.takeIf { it.isNotBlank() },
        ).joinToString(" ")
    }.orEmpty()
    val title = if (channel == null) {
        ""
    } else {
        programme?.title?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.livetv_guide_no_programme)
    }
    val description = programme?.let { p ->
        p.desc?.takeIf { it.isNotBlank() }
            ?: p.subTitle?.takeIf { it.isNotBlank() }
            ?: noDescription
    }.orEmpty()
    val startMs = programme?.let { parseGuideInstantMs(it.start) }
    val endMs = programme?.let { parseGuideInstantMs(it.end) }
    val airingProgress = if (startMs != null && endMs != null) {
        guideElapsedFraction(startMs, endMs, nowUtcMs)
    } else {
        null
    }
    val showLive = airing && (programme?.isLive == true)
    val showPremiere = programme?.isPremiere == true
    val showNew = programme?.isNew == true
    val showRepeat = programme?.isRepeat == true && !showNew
    val timeText = if (startMs != null && endMs != null) {
        stringResource(
            R.string.livetv_guide_time_range,
            timeFormat.format(Date(startMs)),
            timeFormat.format(Date(endMs)),
        )
    } else {
        ""
    }
    val genre = remember(programme) { programme?.let(::guideGenreOf) }
    val genreLabel = genre?.let { stringResource(guideGenreLabelRes(it)) }

    val titleStyle = MaterialTheme.typography.headlineSmall.copy(
        fontSize = 20.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val channelStyle = LiveTvType.rowDetail()
    val timeStyle = LiveTvType.time()
    val synopsisStyle = LiveTvType.rowDetail().copy(lineHeight = 20.sp)

    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val titleLineDp = remember(textMeasurer, titleStyle, density) {
        with(density) {
            val result = textMeasurer.measure("Ag", style = titleStyle, maxLines = 1)
            (result.getLineBottom(0) - result.getLineTop(0)).toDp()
        }
    }
    val supportingLineDp = remember(textMeasurer, channelStyle, timeStyle, density) {
        with(density) {
            val channelResult = textMeasurer.measure("Ag", style = channelStyle, maxLines = 1)
            val timeResult = textMeasurer.measure("Ag", style = timeStyle, maxLines = 1)
            maxOf(
                channelResult.getLineBottom(0) - channelResult.getLineTop(0),
                timeResult.getLineBottom(0) - timeResult.getLineTop(0),
            ).toDp()
        }
    }
    val synopsisLineDp = remember(textMeasurer, synopsisStyle, density) {
        with(density) {
            val result = textMeasurer.measure("Ag", style = synopsisStyle, maxLines = 1)
            (result.getLineBottom(0) - result.getLineTop(0)).toDp()
        }
    }

    val progressReserve = if (airingProgress != null) {
        GUIDE_PROGRESS_BAR_HEIGHT + PREVIEW_PROGRESS_PADDING_V * 2 + LINE_GAP
    } else {
        0.dp
    }
    val remainingForSynopsis = PREVIEW_HEIGHT - titleLineDp - supportingLineDp - (LINE_GAP * 2) - progressReserve
    val synopsisMaxLines = if (density.fontScale > 1.05f) {
        // At larger font scales, let the strip grow to fit text before dropping context.
        1
    } else if (remainingForSynopsis >= synopsisLineDp * 2) {
        2
    } else {
        1
    }

    val isVideoActive = previewEnabled && player != null
    val theme = guideLook.theme
    val slotBackground = when {
        isVideoActive -> Color.Black
        channel == null -> Color.Transparent
        else -> theme.channelLogoFill
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = PREVIEW_HEIGHT)
            .background(theme.previewBackground),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(PREVIEW_WIDTH)
                .height(PREVIEW_HEIGHT)
                .clip(LiveTvShapes.CellShape)
                .background(slotBackground)
                .then(
                    if (!isVideoActive && channel != null) {
                        Modifier.border(1.dp, theme.channelLogoBorder, LiveTvShapes.CellShape)
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (!lowMemory) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            visibility = View.GONE
                        }
                    },
                    update = { view ->
                        view.player = if (isVideoActive) player else null
                        view.visibility = if (isVideoActive) View.VISIBLE else View.GONE
                    },
                    onRelease = { view -> view.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (!isVideoActive && channel != null) {
                if (lowMemory) {
                    Column(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (logoUrl != null && logoReady) {
                            AsyncImage(
                                model = logoUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(LOW_MEMORY_LOGO_SIZE),
                            )
                        }
                        Text(
                            text = stringResource(R.string.livetv_guide_preview_low_memory),
                            style = MaterialTheme.typography.labelMedium.copy(lineHeight = 18.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (logoUrl != null && logoReady) {
                    AsyncImage(
                        model = logoUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .size(FALLBACK_LOGO_SIZE),
                    )
                } else {
                    val fallbackBadge = channel.displayNumber.ifBlank { channel.name }
                    if (fallbackBadge.isNotBlank()) {
                        Text(
                            text = fallbackBadge,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(LINE_GAP),
        ) {
            Text(
                text = title,
                style = titleStyle,
                color = LiveTvColors.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (channelLabel.isNotEmpty()) {
                    Text(
                        text = channelLabel,
                        style = channelStyle,
                        color = LiveTvColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (timeText.isNotEmpty()) {
                    Text(
                        text = timeText,
                        style = timeStyle,
                        color = LiveTvColors.SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (showLive) GuideBadgePill(GuideBadgeKind.LIVE, compact = false)
                if (showPremiere) GuideBadgePill(GuideBadgeKind.PREMIERE, compact = false)
                if (showNew) GuideBadgePill(GuideBadgeKind.NEW, compact = false)
                if (showRepeat) GuideBadgePill(GuideBadgeKind.REPEAT, compact = false)
                if (hasReminder) GuideReminderMarker()
                if (hasRecording) GuideRecordingMarker()
                if (highlightRule != null) {
                    val anyTeamLabel = stringResource(R.string.livetv_guide_look_highlights_followed_team_badge)
                    val highlightLabel = highlightRuleDisplayLabel(highlightRule, anyTeamLabel)
                    if (highlightLabel.isNotBlank()) {
                        GuideHighlightBadgePill(
                            label = highlightLabel,
                            accentColor = guideLook.highlightColorFor(highlightRule),
                        )
                    }
                }
                if (genre != null && genreLabel != null) {
                    Box(
                        modifier = Modifier
                            .clip(LiveTvShapes.RowShape)
                            .background(guideLook.genreFill(genre))
                            .border(1.dp, guideLook.genreBorder(genre, airing = false), LiveTvShapes.RowShape)
                            .padding(horizontal = 7.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = genreLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = LiveTvColors.Paper,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (airingProgress != null) {
                GuideProgressBar(
                    progress = airingProgress,
                    fillColor = theme.progressFillColor,
                    modifier = Modifier.padding(vertical = PREVIEW_PROGRESS_PADDING_V),
                )
            }
            Text(
                text = description,
                style = synopsisStyle,
                color = LiveTvColors.Graphite,
                maxLines = synopsisMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The device's total RAM from [ActivityManager], read once per composition root. */
@Composable
fun rememberDeviceMemory(): DeviceMemory {
    val context = LocalContext.current
    return remember(context) { ActivityDeviceMemory(context.applicationContext) }
}

private class ActivityDeviceMemory(
    context: Context,
) : DeviceMemory {
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    override fun totalMemBytes(): Long =
        ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }.totalMem
}
