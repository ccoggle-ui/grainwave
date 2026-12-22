// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.ceil

/** The smallest a fitted text gets, as a share of its size at the normal font scale. */
private const val MIN_SCALE = 0.75f

/** Glyph widths do not scale exactly with the font size. */
private const val SCALE_MARGIN = 0.98f

/** How a text gets into its width: drawn at [scale], and over several lines only when it [wraps]. */
internal data class SportsTextFit(
    val scale: Float,
    val wraps: Boolean,
)

/**
 * Fits a text whose longest line is [lineWidth] and longest word [wordWidth] into [maxWidth].
 *
 * It keeps its lines when that takes no smaller scale than [lineScaleMin]. Otherwise it wraps between
 * words, at the scale that gets the longest word in. A word too long at [scaleMin] leaves one line to cut.
 */
internal fun sportsTextFit(
    lineWidth: Float,
    wordWidth: Float,
    maxWidth: Float,
    lineScaleMin: Float,
    scaleMin: Float,
): SportsTextFit {
    val lineScale = if (lineWidth <= maxWidth) 1f else maxWidth / lineWidth
    val wordScale = if (wordWidth <= maxWidth) 1f else maxWidth / wordWidth
    return when {
        lineScale >= maxOf(lineScaleMin, scaleMin) -> SportsTextFit(lineScale, wraps = true)
        wordScale >= scaleMin -> SportsTextFit(wordScale, wraps = true)
        else -> SportsTextFit(scaleMin, wraps = false)
    }
}

/**
 * Text that never breaks inside a word: it shrinks first, see [sportsTextFit]. With the default
 * [lineScaleMin] it wraps like any text; a lower one shrinks it that far to save a line, and 0 as far
 * as it may shrink at all.
 */
@Composable
internal fun SportsFitText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    lineScaleMin: Float = 1f,
) {
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val policy =
        remember(measurer, text, style, maxLines, lineScaleMin) {
            FitTextPolicy(measurer, text, style, maxLines, lineScaleMin)
        }
    Layout(
        modifier = modifier
            .semantics { this.text = AnnotatedString(text.replace('\n', ' ')) }
            .drawBehind { policy.drawn?.let { drawText(it, color = color) } },
        measurePolicy = policy,
    )
}

private class FitTextPolicy(
    private val measurer: TextMeasurer,
    private val text: String,
    private val style: TextStyle,
    private val maxLines: Int,
    private val lineScaleMin: Float,
) : MeasurePolicy {
    var drawn: TextLayoutResult? by mutableStateOf(null, referentialEqualityPolicy())
        private set

    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val result = fit(this, layoutDirection, constraints.minWidth, constraints.maxWidth)
        drawn = result
        return layout(constraints.constrainWidth(result.size.width), constraints.constrainHeight(result.size.height)) {}
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int = ceil(fullSize(this, layoutDirection).multiParagraph.minIntrinsicWidth).toInt()

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int = ceil(fullSize(this, layoutDirection).multiParagraph.maxIntrinsicWidth).toInt()

    override fun IntrinsicMeasureScope.minIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = fit(this, layoutDirection, minWidth = 0, maxWidth = width).size.height

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = fit(this, layoutDirection, minWidth = 0, maxWidth = width).size.height

    private fun fullSize(
        density: Density,
        direction: LayoutDirection,
    ): TextLayoutResult = layOut(density, direction, scale = 1f, lines = maxLines, Constraints())

    private fun fit(
        density: Density,
        direction: LayoutDirection,
        minWidth: Int,
        maxWidth: Int,
    ): TextLayoutResult {
        val constraints = Constraints(minWidth = minWidth, maxWidth = maxWidth)
        val full = layOut(density, direction, scale = 1f, lines = maxLines, constraints)
        if (maxWidth == Constraints.Infinity) return full
        val fit =
            sportsTextFit(
                lineWidth = full.multiParagraph.maxIntrinsicWidth,
                wordWidth = full.multiParagraph.minIntrinsicWidth,
                maxWidth = maxWidth.toFloat(),
                lineScaleMin = lineScaleMin,
                scaleMin = MIN_SCALE / density.fontScale.coerceAtLeast(1f),
            )
        if (fit.scale == 1f && fit.wraps) return full
        val scale = if (fit.scale == 1f) 1f else fit.scale * SCALE_MARGIN
        return layOut(density, direction, scale, lines = if (fit.wraps) maxLines else 1, constraints)
    }

    private fun layOut(
        density: Density,
        direction: LayoutDirection,
        scale: Float,
        lines: Int,
        constraints: Constraints,
    ): TextLayoutResult =
        measurer.measure(
            text = text,
            // Scaled in pixels: Android scales large sp values less than small ones.
            style =
                if (scale == 1f) {
                    style
                } else {
                    with(density) {
                        style.copy(
                            fontSize = (style.fontSize.toPx() * scale).toSp(),
                            lineHeight = (style.lineHeight.toPx() * scale).toSp(),
                        )
                    }
                },
            overflow = TextOverflow.Ellipsis,
            maxLines = lines,
            constraints = constraints,
            layoutDirection = direction,
            density = density,
        )
}
