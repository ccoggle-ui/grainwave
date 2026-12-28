// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.guide.custom.GuideGenreStyle
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Direction of one D-pad step inside the guide. */
internal enum class GuideStep { Left, Right, Up, Down }

/** Test tag of the cell at [row] and [column]; used by the grid test to find cells by position. */
internal fun guideCellTestTag(row: Int, column: Int): String = "guide-cell-$row-$column"

internal val GUIDE_CELL_VERTICAL_GAP = 4.dp
private val GUIDE_CELL_TEXT_PADDING_H = 10.dp
private val GUIDE_CELL_STRIPE_TEXT_PADDING_START = 12.dp
internal val GUIDE_CELL_TEXT_PADDING_V = 6.dp
private val GUIDE_CELL_HEADER_GAP = 4.dp
private val GUIDE_CELL_FOCUS_BORDER = 2.dp
private val GUIDE_CELL_HIGHLIGHT_BORDER = 1.5.dp
private val GUIDE_CELL_FOCUS_GENRE_STRIPE = 4.dp
private val GUIDE_CELL_MIN_TITLE_WIDTH = 44.dp
private val GUIDE_CELL_MIN_MARKER_WIDTH = 56.dp
private val GUIDE_CELL_MARKER_SLOT_WIDTH = 16.dp
private val GUIDE_BADGE_WIDTH_LIVE = 32.dp
private val GUIDE_BADGE_WIDTH_NEW = 34.dp
private val GUIDE_BADGE_WIDTH_REPEAT = 48.dp
private val GUIDE_BADGE_WIDTH_PREMIERE = 56.dp
private const val GUIDE_PAST_ALPHA = 0.5f
private const val GUIDE_FILTERED_OUT_ALPHA = 0.25f

/** The OK press in progress on one cell: its long-press timer, press state, and whether hold fired. */
private class CenterKeyPress {
    var job: Job? = null
    var pressed: Boolean = false
    var longPressed: Boolean = false
}

/**
 * One programme cell. The cell owns its focus requester: it registers itself in [requesters]
 * under its stable key, so the grid can request focus by key once the cell is composed. When
 * [entryFocusRequester] is given, the cell uses that requester instead, so the guide's focus-entry
 * hook can request this cell by a stable object.
 *
 * OK on a future programme calls [onRequestReminder]; OK on anything airing now, past, or a
 * "No data" placeholder calls [onTune]. Long-press calls [onLongPress] with the cell's programme.
 */
@Composable
internal fun GuideGridCell(
    rowIndex: Int,
    channel: LiveChannelEntity,
    cell: GuideCell,
    cellKey: String,
    airing: Boolean,
    past: Boolean,
    progress: Float?,
    requesters: MutableMap<String, FocusRequester>,
    modifier: Modifier,
    onKey: (GuideStep) -> Boolean,
    onFocused: () -> Unit,
    onTune: () -> Unit,
    onRequestReminder: (GuideProgrammeDto) -> Unit,
    onLongPress: () -> Unit,
    hasReminder: Boolean = false,
    hasRecording: Boolean = false,
    entryFocusRequester: FocusRequester? = null,
    guideLook: ResolvedGuideLook = ResolvedGuideLook.Default,
    titleTextStyle: TextStyle = LiveTvType.optionRow(),
    timeTextStyle: TextStyle = LiveTvType.time(),
) {
    val programme = cell.programme
    val ownFocusRequester = remember(cellKey) { FocusRequester() }
    val focusRequester = entryFocusRequester ?: ownFocusRequester
    DisposableEffect(cellKey, focusRequester) {
        requesters[cellKey] = focusRequester
        onDispose {
            if (requesters[cellKey] === focusRequester) requesters.remove(cellKey)
        }
    }

    var focused by remember { mutableStateOf(false) }
    val airingNowLabel = stringResource(R.string.livetv_guide_grid_airing_now)
    val noDataLabel = stringResource(R.string.livetv_guide_grid_no_data)
    val titleText = programme?.title ?: noDataLabel
    val genre = cell.genre
    val theme = guideLook.theme
    val densitySpec = guideLook.density
    val style = guideLook.style
    val highlightColor = cell.highlightColor
    val isHighlighted = highlightColor != Color.Unspecified

    val containerColor = when {
        focused -> theme.cellFocusedFill
        genre != null && style == GuideGenreStyle.FILL -> guideLook.genreFill(genre)
        airing -> theme.cellAiringFill
        else -> theme.cellDefaultFill
    }
    val restBorderColor = when {
        genre != null && style == GuideGenreStyle.FILL -> guideLook.genreBorder(genre, airing)
        airing -> theme.cellAiringBorder
        else -> theme.cellDefaultBorder
    }
    val borderWidth = when {
        focused -> GUIDE_CELL_FOCUS_BORDER
        isHighlighted -> GUIDE_CELL_HIGHLIGHT_BORDER
        else -> 1.dp
    }
    val borderColor = when {
        focused -> theme.focusBorderColor
        isHighlighted -> highlightColor
        else -> restBorderColor
    }
    val cellAlpha = when {
        focused -> 1f
        !cell.matchesFilters -> GUIDE_FILTERED_OUT_ALPHA
        past -> GUIDE_PAST_ALPHA
        else -> 1f
    }
    val contentColor = when {
        focused || airing -> LiveTvColors.Paper
        else -> LiveTvColors.SecondaryText
    }
    val secondaryColor = when {
        focused -> LiveTvColors.SecondaryText
        airing -> LiveTvColors.SecondaryText
        else -> LiveTvColors.Graphite
    }
    val shape = LiveTvShapes.CellShape
    val context = LocalContext.current
    val timeLabel = remember(cell.startMs, cell.endMs) {
        DateUtils.formatDateRange(context, cell.startMs, cell.endMs, DateUtils.FORMAT_SHOW_TIME)
    }

    val cellContentDescription = remember(channel.name, titleText, timeLabel) {
        listOf(channel.name, titleText, timeLabel)
            .filter { it.isNotBlank() }
            .joinToString(", ")
    }

    fun activate() {
        if (programme != null && !airing && !past) onRequestReminder(programme) else onTune()
    }

    val scope = rememberCoroutineScope()
    val centerPress = remember { CenterKeyPress() }
    val currentLongPress by rememberUpdatedState(onLongPress)
    val longPressTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    DisposableEffect(centerPress) {
        onDispose {
            centerPress.job?.cancel()
            centerPress.job = null
            centerPress.pressed = false
            centerPress.longPressed = false
        }
    }

    Box(
        modifier = modifier
            .padding(vertical = densitySpec.cellVerticalGap)
            .testTag(guideCellTestTag(rowIndex, cell.column))
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    onFocused()
                } else {
                    // Blur cancels any pending short press, but keeps longPressed intact so a late
                    // KeyUp or repeat arriving while a dialog window takes focus cannot activate this cell.
                    centerPress.job?.cancel()
                    centerPress.job = null
                    centerPress.pressed = false
                }
            }
            // A held D-pad OK is a long press. combinedClickable's long click only fires from a pointer
            // hold, so the OK press is timed here and consumed: a short press clicks, a held one opens the menu.
            .onPreviewKeyEvent { event ->
                if (event.key != Key.DirectionCenter && event.key != Key.Enter) return@onPreviewKeyEvent false
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        val native = event.nativeKeyEvent
                        if (native.repeatCount == 0 && !native.isLongPress) {
                            centerPress.job?.cancel()
                            centerPress.pressed = true
                            centerPress.longPressed = false
                            centerPress.job = scope.launch {
                                delay(longPressTimeoutMs)
                                centerPress.longPressed = true
                                centerPress.pressed = false
                                currentLongPress()
                            }
                        } else if (centerPress.pressed && !centerPress.longPressed) {
                            // A repeat or a FLAG_LONG_PRESS down is the hold itself: `input keyevent --longpress`
                            // sends it straight after the first down, before any timer could fire, and a held
                            // remote key repeats after the same timeout. Either way the hold is a long press now.
                            centerPress.job?.cancel()
                            centerPress.job = null
                            centerPress.longPressed = true
                            centerPress.pressed = false
                            currentLongPress()
                        }
                    }
                    KeyEventType.KeyUp -> {
                        centerPress.job?.cancel()
                        centerPress.job = null
                        val shouldActivate = centerPress.pressed && !centerPress.longPressed
                        centerPress.pressed = false
                        centerPress.longPressed = false
                        if (shouldActivate) activate()
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val step = when (event.key) {
                    Key.DirectionLeft -> GuideStep.Left
                    Key.DirectionRight -> GuideStep.Right
                    Key.DirectionUp -> GuideStep.Up
                    Key.DirectionDown -> GuideStep.Down
                    else -> return@onKeyEvent false
                }
                onKey(step)
            }
            .combinedClickable(
                onClick = { activate() },
                onLongClick = onLongPress,
            )
            .semantics {
                contentDescription = cellContentDescription
                if (airing) stateDescription = airingNowLabel
            }
            .then(
                when {
                    focused && isHighlighted -> Modifier.shadow(
                        elevation = 14.dp,
                        shape = shape,
                        ambientColor = highlightColor,
                        spotColor = highlightColor,
                    )
                    focused -> Modifier.shadow(
                        elevation = 12.dp,
                        shape = shape,
                        ambientColor = LiveTvColors.CardShadow,
                        spotColor = LiveTvColors.CardShadow,
                    )
                    isHighlighted -> Modifier.shadow(
                        elevation = 8.dp,
                        shape = shape,
                        ambientColor = highlightColor,
                        spotColor = highlightColor,
                    )
                    else -> Modifier
                },
            )
            .alpha(cellAlpha)
            .clip(shape)
            .background(containerColor, shape)
            .drawBehind {
                val borderPx = borderWidth.toPx()
                if (isHighlighted) {
                    drawRect(
                        color = highlightColor.copy(alpha = if (focused) 0.16f else 0.12f),
                    )
                }
                val hasStripe = genre != null &&
                    (style == GuideGenreStyle.EDGE_STRIPE || (style == GuideGenreStyle.FILL && focused))
                val stripePx = if (hasStripe) GUIDE_CELL_FOCUS_GENRE_STRIPE.toPx() else 0f
                if (hasStripe && genre != null) {
                    val availableWidth = (size.width - borderPx).coerceAtLeast(0f)
                    drawRect(
                        color = guideLook.genreAccent(genre),
                        topLeft = Offset(borderPx, 0f),
                        size = Size(minOf(stripePx, availableWidth), size.height),
                    )
                }
                if (progress != null) {
                    val barHeight = GUIDE_PROGRESS_BAR_HEIGHT.toPx()
                    val left = borderPx + stripePx
                    val barWidth = (size.width - left - borderPx).coerceAtLeast(0f)
                    val top = (size.height - borderPx - barHeight).coerceAtLeast(0f)
                    if (barWidth > 0f && barHeight > 0f) {
                        drawRect(
                            color = Color.White.copy(alpha = 0.20f),
                            topLeft = Offset(left, top),
                            size = Size(barWidth, barHeight),
                        )
                        val fillWidth = (barWidth * progress).coerceIn(0f, barWidth)
                        if (fillWidth > 0f) {
                            drawRect(
                                color = theme.progressFillColor,
                                topLeft = Offset(left, top),
                                size = Size(fillWidth, barHeight),
                            )
                        }
                    }
                }
            }
            .border(
                width = borderWidth,
                color = borderColor,
                shape = shape,
            ),
    ) {
        val showMarkers = programme != null && cell.width >= GUIDE_CELL_MIN_MARKER_WIDTH
        val showReminderMarker = showMarkers && hasReminder
        val showRecordingMarker = showMarkers && hasRecording
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val textStartPadding = if (style == GuideGenreStyle.EDGE_STRIPE && genre != null) {
            GUIDE_CELL_STRIPE_TEXT_PADDING_START
        } else {
            GUIDE_CELL_TEXT_PADDING_H
        }
        val markersWidth =
            (if (showReminderMarker) GUIDE_CELL_MARKER_SLOT_WIDTH else 0.dp) +
                (if (showRecordingMarker) GUIDE_CELL_MARKER_SLOT_WIDTH else 0.dp)
        var badgeBudget = cell.width - textStartPadding - GUIDE_CELL_TEXT_PADDING_H - GUIDE_CELL_MIN_TITLE_WIDTH - markersWidth

        fun claimBadge(estimatedWidth: Dp): Boolean {
            val needed = estimatedWidth * fontScale
            if (badgeBudget < needed) return false
            badgeBudget -= needed + GUIDE_CELL_HEADER_GAP
            return true
        }

        // Priority when space is tight: LIVE > PREMIERE > NEW > REPEAT (> GENRE in BADGE style). Never both NEW and REPEAT.
        val badgeLive = airing && programme != null && programme.isLive && claimBadge(GUIDE_BADGE_WIDTH_LIVE)
        val badgePremiere = programme != null && programme.isPremiere && claimBadge(GUIDE_BADGE_WIDTH_PREMIERE)
        val badgeNew = programme != null && programme.isNew && claimBadge(GUIDE_BADGE_WIDTH_NEW)
        val badgeRepeat = programme != null && programme.isRepeat && !programme.isNew &&
            claimBadge(GUIDE_BADGE_WIDTH_REPEAT)
        val badgeGenre = style == GuideGenreStyle.BADGE && genre != null && claimBadge(guideGenreBadgeWidth(genre))

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = textStartPadding,
                    end = GUIDE_CELL_TEXT_PADDING_H,
                    top = densitySpec.textPaddingV,
                    bottom = densitySpec.textPaddingV,
                ),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(GUIDE_CELL_HEADER_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = titleText,
                    style = titleTextStyle,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (badgeLive) GuideBadgePill(GuideBadgeKind.LIVE, compact = true)
                if (badgePremiere) GuideBadgePill(GuideBadgeKind.PREMIERE, compact = true)
                if (badgeNew) GuideBadgePill(GuideBadgeKind.NEW, compact = true)
                if (badgeRepeat) GuideBadgePill(GuideBadgeKind.REPEAT, compact = true)
                if (badgeGenre && genre != null) {
                    GuideGenreBadgePill(
                        genre = genre,
                        fillColor = guideLook.genreBadgeFill(genre),
                        borderColor = guideLook.genreBadgeBorder(genre),
                    )
                }
                if (showReminderMarker) GuideReminderMarker()
                if (showRecordingMarker) GuideRecordingMarker()
            }
            Text(
                text = timeLabel,
                style = timeTextStyle,
                color = secondaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
