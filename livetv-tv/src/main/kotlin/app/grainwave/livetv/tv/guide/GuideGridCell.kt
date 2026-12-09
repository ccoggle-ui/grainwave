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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Direction of one D-pad step inside the guide. */
internal enum class GuideStep { Left, Right, Up, Down }

/** Test tag of the cell at [row] and [column]; used by the grid test to find cells by position. */
internal fun guideCellTestTag(row: Int, column: Int): String = "guide-cell-$row-$column"

internal val GUIDE_CELL_VERTICAL_GAP = 4.dp
private val GUIDE_CELL_TEXT_PADDING_H = 10.dp
internal val GUIDE_CELL_TEXT_PADDING_V = 6.dp
private val GUIDE_CELL_SECONDARY_GAP = 6.dp
private val GUIDE_CELL_FOCUS_BORDER = 2.dp
private const val GUIDE_PAST_ALPHA = 0.5f

/** The OK press in progress on one cell: its long-press timer, and whether that timer already fired. */
private class CenterKeyPress {
    var job: Job? = null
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
    nowUtcMs: Long,
    requesters: MutableMap<String, FocusRequester>,
    modifier: Modifier,
    onKey: (GuideStep) -> Boolean,
    onFocused: () -> Unit,
    onTune: () -> Unit,
    onRequestReminder: (GuideProgrammeDto) -> Unit,
    onLongPress: () -> Unit,
    entryFocusRequester: FocusRequester? = null,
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
    val colors = MaterialTheme.colorScheme
    val airing = programme != null && nowUtcMs in cell.startMs until cell.endMs
    val past = programme != null && cell.endMs <= nowUtcMs
    val sports = programme != null && guideIsSports(programme)

    val containerColor = when {
        airing && sports -> colors.tertiaryContainer
        airing -> colors.primaryContainer
        else -> colors.surfaceVariant
    }
    val contentColor = when {
        airing && sports -> colors.onTertiaryContainer
        airing -> colors.onPrimaryContainer
        else -> colors.onSurfaceVariant
    }
    val shape = MaterialTheme.shapes.small
    val context = LocalContext.current
    val timeLabel = remember(cell.startMs, cell.endMs) {
        DateUtils.formatDateRange(context, cell.startMs, cell.endMs, DateUtils.FORMAT_SHOW_TIME)
    }

    fun activate() {
        if (programme != null && cell.startMs > nowUtcMs) onRequestReminder(programme) else onTune()
    }

    val scope = rememberCoroutineScope()
    val centerPress = remember { CenterKeyPress() }
    val currentLongPress by rememberUpdatedState(onLongPress)
    val longPressTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis

    Box(
        modifier = modifier
            .padding(vertical = GUIDE_CELL_VERTICAL_GAP)
            .testTag(guideCellTestTag(rowIndex, cell.column))
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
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
                            centerPress.longPressed = false
                            centerPress.job = scope.launch {
                                delay(longPressTimeoutMs)
                                centerPress.longPressed = true
                                currentLongPress()
                            }
                        } else if (!centerPress.longPressed) {
                            // A repeat or a FLAG_LONG_PRESS down is the hold itself: `input keyevent --longpress`
                            // sends it straight after the first down, before any timer could fire, and a held
                            // remote key repeats after the same timeout. Either way the hold is a long press now.
                            centerPress.job?.cancel()
                            centerPress.job = null
                            centerPress.longPressed = true
                            currentLongPress()
                        }
                    }
                    KeyEventType.KeyUp -> {
                        centerPress.job?.cancel()
                        centerPress.job = null
                        if (!centerPress.longPressed) activate()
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
            .semantics { selected = focused }
            .clip(shape)
            .background(containerColor, shape)
            .border(
                width = GUIDE_CELL_FOCUS_BORDER,
                color = if (focused) colors.primary else Color.Transparent,
                shape = shape,
            )
            .alpha(if (past) GUIDE_PAST_ALPHA else 1f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = GUIDE_CELL_TEXT_PADDING_H, vertical = GUIDE_CELL_TEXT_PADDING_V),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = programme?.title ?: stringResource(R.string.livetv_guide_grid_no_data),
                style = MaterialTheme.typography.titleSmall,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(GUIDE_CELL_SECONDARY_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (airing) {
                    Text(
                        text = stringResource(R.string.livetv_guide_grid_live),
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
}
