// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Shared pieces of the phone Live TV search, order, reminder and settings screens: the glyphs
 * (drawn, so no icon library is needed) and the time and number formatters.
 */

/** A left-pointing chevron for the top bar's back action. */
@Composable
internal fun BackGlyph(color: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.65f, h * 0.25f)
            lineTo(w * 0.35f, h * 0.5f)
            lineTo(w * 0.65f, h * 0.75f)
        }
        drawPath(path = path, color = color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** A magnifier for the guide's search action. */
@Composable
internal fun SearchGlyph(color: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        drawCircle(
            color = color,
            radius = w * 0.28f,
            center = Offset(w * 0.45f, h * 0.45f),
            style = Stroke(width = 2.dp.toPx()),
        )
        drawLine(
            color = color,
            start = Offset(w * 0.65f, h * 0.65f),
            end = Offset(w * 0.9f, h * 0.9f),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

/** Three stacked dots for the guide's overflow menu. */
@Composable
internal fun MoreGlyph(color: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        for (fraction in listOf(0.2f, 0.5f, 0.8f)) {
            drawCircle(color = color, radius = 2.dp.toPx(), center = Offset(w / 2f, h * fraction))
        }
    }
}

/** Three horizontal bars: the drag handle of a channel-order row. */
@Composable
internal fun DragHandleGlyph(color: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        for (fraction in listOf(0.35f, 0.5f, 0.65f)) {
            drawLine(
                color = color,
                start = Offset(w * 0.2f, h * fraction),
                end = Offset(w * 0.8f, h * fraction),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/** `HH:mm` in the device locale, for programme times. */
internal fun formatPhoneClock(epochMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

/** `EEE d MMM HH:mm` in the device locale, for reminder start times. */
internal fun formatPhoneDateTime(epochMs: Long): String =
    SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date(epochMs))

/** A whole channel number without a trailing `.0`; fractional numbers keep their decimals. */
internal fun formatPhoneChannelNumber(number: Double): String =
    if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()
