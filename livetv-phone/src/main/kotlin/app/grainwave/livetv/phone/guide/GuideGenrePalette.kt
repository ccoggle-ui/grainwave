// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.guide

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors

/**
 * Color palette mapping each canonical [GuideGenre] to its base hue on the phone guide.
 *
 * Kept in one place (with [LocalGuideGenrePalette]) so a future Pro customization setting can swap
 * the palette without modifying grid or detail composables.
 */
internal data class GuideGenrePalette(
    val movies: Color = Color(0xFF7C4DBE),
    val sports: Color = Color(0xFF2E9E5B),
    val news: Color = Color(0xFFC9A227),
    val kids: Color = Color(0xFF4FB3D9),
    val series: Color = Color(0xFF5B7FA6),
    val music: Color = Color(0xFFB03A3A),
    val documentary: Color = Color(0xFFB5892E),
) {
    /** Returns the un-attenuated accent color for [genre]. */
    fun baseColor(genre: GuideGenre): Color = when (genre) {
        GuideGenre.MOVIES -> movies
        GuideGenre.SPORTS -> sports
        GuideGenre.NEWS -> news
        GuideGenre.KIDS -> kids
        GuideGenre.SERIES -> series
        GuideGenre.MUSIC -> music
        GuideGenre.DOCUMENTARY -> documentary
    }
}

/** Default phone guide genre palette on the dark OLED guide canvas. */
internal val DefaultGuideGenrePalette: GuideGenrePalette = GuideGenrePalette()

/** Provides the active [GuideGenrePalette] to phone guide surfaces. */
internal val LocalGuideGenrePalette = staticCompositionLocalOf { DefaultGuideGenrePalette }

/** Default genre fill opacity on the dark phone guide (~35%). */
internal const val GUIDE_GENRE_FILL_ALPHA: Float = 0.35f

/** Dimmed genre fill opacity for programmes that have already ended. */
internal const val GUIDE_GENRE_PAST_FILL_ALPHA: Float = 0.14f

private const val PRESSED_SCRIM_ALPHA: Float = 0.10f
private const val PRESSED_BORDER_ALPHA: Float = 0.80f
private const val GENRE_AIRING_BORDER_ALPHA: Float = 0.78f
private const val GENRE_UPCOMING_BORDER_ALPHA: Float = 0.42f
private const val GENRE_PAST_BORDER_ALPHA: Float = 0.22f

private val DEFAULT_CELL_BORDER_WIDTH: Dp = 1.dp
private val PRESSED_CELL_BORDER_WIDTH: Dp = 1.5.dp

/**
 * Translucent fill color for [genre] at [alpha] (defaults to [GUIDE_GENRE_FILL_ALPHA] on the
 * dark phone guide).
 */
internal fun guideGenreFill(
    genre: GuideGenre,
    alpha: Float = GUIDE_GENRE_FILL_ALPHA,
    palette: GuideGenrePalette = DefaultGuideGenrePalette,
): Color = palette.baseColor(genre).copy(alpha = alpha)

/** Resolved surface, border, and text colors for one EPG programme cell. */
internal data class GuideCellStyle(
    val background: Color,
    val border: Color,
    val borderWidth: Dp,
    val titleColor: Color,
    val genreLabelColor: Color,
)

/**
 * Resolves background, border, and text colors for an EPG programme cell, combining [genre] with
 * [airing], [past], and [pressed] (touch-pressed or selected) states while keeping text contrast
 * readable across all genres on the dark phone guide.
 */
internal fun guideCellStyle(
    genre: GuideGenre?,
    airing: Boolean,
    past: Boolean,
    pressed: Boolean,
    palette: GuideGenrePalette = DefaultGuideGenrePalette,
): GuideCellStyle {
    if (genre == null) {
        val baseFill = when {
            airing -> LiveTvPhoneColors.EpgAiringCell
            past -> LiveTvPhoneColors.SurfaceContainerLow
            else -> LiveTvPhoneColors.GroupedCell
        }
        val background = if (pressed) {
            Color.White.copy(alpha = PRESSED_SCRIM_ALPHA).compositeOver(baseFill)
        } else {
            baseFill
        }
        val border = when {
            pressed -> LiveTvPhoneColors.Paper.copy(alpha = PRESSED_BORDER_ALPHA)
            airing -> LiveTvPhoneColors.EpgAiringBorder
            else -> LiveTvPhoneColors.EpgCellBorder
        }
        val titleColor = when {
            pressed || airing -> LiveTvPhoneColors.OnSurface
            past -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.50f)
            else -> LiveTvPhoneColors.SecondaryText
        }
        return GuideCellStyle(
            background = background,
            border = border,
            borderWidth = if (pressed) PRESSED_CELL_BORDER_WIDTH else DEFAULT_CELL_BORDER_WIDTH,
            titleColor = titleColor,
            genreLabelColor = LiveTvPhoneColors.SecondaryText,
        )
    }

    val accent = palette.baseColor(genre)
    val baseFill = when {
        airing -> guideGenreFill(genre, GUIDE_GENRE_FILL_ALPHA, palette)
            .compositeOver(LiveTvPhoneColors.GroupedCell)
        past -> guideGenreFill(genre, GUIDE_GENRE_PAST_FILL_ALPHA, palette)
            .compositeOver(LiveTvPhoneColors.PageBackground)
        else -> guideGenreFill(genre, GUIDE_GENRE_FILL_ALPHA, palette)
            .compositeOver(LiveTvPhoneColors.PageBackground)
    }
    val background = if (pressed) {
        Color.White.copy(alpha = PRESSED_SCRIM_ALPHA).compositeOver(baseFill)
    } else {
        baseFill
    }
    val border = when {
        pressed -> LiveTvPhoneColors.Paper.copy(alpha = PRESSED_BORDER_ALPHA)
        airing -> accent.copy(alpha = GENRE_AIRING_BORDER_ALPHA)
        past -> accent.copy(alpha = GENRE_PAST_BORDER_ALPHA)
        else -> accent.copy(alpha = GENRE_UPCOMING_BORDER_ALPHA)
    }
    val titleColor = when {
        pressed || airing -> LiveTvPhoneColors.OnSurface
        past -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.62f)
        else -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.88f)
    }
    val genreLabelColor = when {
        pressed -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.90f)
        airing -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.80f)
        past -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.55f)
        else -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.74f)
    }
    return GuideCellStyle(
        background = background,
        border = border,
        borderWidth = if (pressed) PRESSED_CELL_BORDER_WIDTH else DEFAULT_CELL_BORDER_WIDTH,
        titleColor = titleColor,
        genreLabelColor = genreLabelColor,
    )
}

/** String resource id for the human-readable English label of this [GuideGenre]. */
internal fun GuideGenre.labelRes(): Int = when (this) {
    GuideGenre.MOVIES -> R.string.livetv_phone_genre_movies
    GuideGenre.SPORTS -> R.string.livetv_phone_genre_sports
    GuideGenre.NEWS -> R.string.livetv_phone_genre_news
    GuideGenre.KIDS -> R.string.livetv_phone_genre_kids
    GuideGenre.SERIES -> R.string.livetv_phone_genre_series
    GuideGenre.MUSIC -> R.string.livetv_phone_genre_music
    GuideGenre.DOCUMENTARY -> R.string.livetv_phone_genre_documentary
}
