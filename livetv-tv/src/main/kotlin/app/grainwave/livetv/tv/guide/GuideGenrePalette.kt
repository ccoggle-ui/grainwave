// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.tv.R

/** Default opacity applied to genre colors for unfocused guide cell fills on the dark OLED surface. */
internal const val GUIDE_GENRE_FILL_ALPHA = 0.35f

/** Border opacity for a genre-colored cell at rest (not airing). */
internal const val GUIDE_GENRE_BORDER_ALPHA = 0.42f

/** Border opacity for a genre-colored cell that is airing now. */
internal const val GUIDE_GENRE_AIRING_BORDER_ALPHA = 0.68f

/**
 * Default genre accent colors for the TV guide.
 *
 * Kept in one file so a future Pro palette setting can swap or override these colors in one place
 * without touching [GuideGridCell] or [GuidePreviewPane].
 */
internal fun guideGenreAccent(genre: GuideGenre): Color = when (genre) {
    GuideGenre.MOVIES -> Color(0xFF7C4DBE)
    GuideGenre.SPORTS -> Color(0xFF2E9E5B)
    GuideGenre.NEWS -> Color(0xFFC9A227)
    GuideGenre.KIDS -> Color(0xFF4FB3D9)
    GuideGenre.SERIES -> Color(0xFF5B7FA6)
    GuideGenre.MUSIC -> Color(0xFFB03A3A)
    GuideGenre.DOCUMENTARY -> Color(0xFFB5892E)
}

/** Cell fill color for [genre] on the dark guide grid (35% opacity). */
internal fun guideGenreFill(genre: GuideGenre): Color =
    guideGenreAccent(genre).copy(alpha = GUIDE_GENRE_FILL_ALPHA)

/** Unfocused cell border color for [genre], brighter while [airing]. */
internal fun guideGenreBorder(genre: GuideGenre, airing: Boolean): Color =
    guideGenreAccent(genre).copy(
        alpha = if (airing) GUIDE_GENRE_AIRING_BORDER_ALPHA else GUIDE_GENRE_BORDER_ALPHA,
    )

/** English display label string resource for [genre], used as the non-color cue in [GuidePreviewPane]. */
internal fun guideGenreLabelRes(genre: GuideGenre): Int = when (genre) {
    GuideGenre.MOVIES -> R.string.livetv_guide_genre_movies
    GuideGenre.SPORTS -> R.string.livetv_guide_genre_sports
    GuideGenre.NEWS -> R.string.livetv_guide_genre_news
    GuideGenre.KIDS -> R.string.livetv_guide_genre_kids
    GuideGenre.SERIES -> R.string.livetv_guide_genre_series
    GuideGenre.MUSIC -> R.string.livetv_guide_genre_music
    GuideGenre.DOCUMENTARY -> R.string.livetv_guide_genre_documentary
}

/** Estimated compact badge width for [genre] used by [GuideGridCell] in `BADGE` style. */
internal fun guideGenreBadgeWidth(genre: GuideGenre): Dp = when (genre) {
    GuideGenre.KIDS -> 34.dp
    GuideGenre.NEWS -> 40.dp
    GuideGenre.MUSIC -> 42.dp
    GuideGenre.SERIES -> 44.dp
    GuideGenre.MOVIES -> 48.dp
    GuideGenre.SPORTS -> 48.dp
    GuideGenre.DOCUMENTARY -> 76.dp
}
