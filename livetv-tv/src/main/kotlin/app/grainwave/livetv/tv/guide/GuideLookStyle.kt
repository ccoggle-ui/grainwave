// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.guide

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.guide.custom.CompiledGuideCustomization
import app.grainwave.livetv.guide.custom.GuideCustomization
import app.grainwave.livetv.guide.custom.GuideDensity
import app.grainwave.livetv.guide.custom.GuideGenreStyle
import app.grainwave.livetv.guide.custom.GuideTheme
import app.grainwave.livetv.guide.custom.HighlightRule
import app.grainwave.livetv.guide.custom.HighlightRuleKind
import app.grainwave.livetv.guide.custom.compile
import app.grainwave.livetv.sports.FollowedTeam
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import java.util.Locale

private const val GUIDE_GENRE_BADGE_FILL_ALPHA = 0.24f
private const val GUIDE_GENRE_BADGE_BORDER_ALPHA = 0.58f
private const val MIN_ACCENT_LUMINANCE = 0.18f

/** Fixed color swatch option shared by TV Accent, Genre color, and Highlight rule pickers. */
@Immutable
internal data class GuideLookSwatch(
    val argb: Long,
    @StringRes val labelRes: Int,
) {
    val color: Color get() = Color(argb)
}

/** Curated 8-swatch set chosen for readability and distinction on dark 10-foot TV surfaces. */
internal val GUIDE_LOOK_SWATCHES: List<GuideLookSwatch> = listOf(
    GuideLookSwatch(0xFF3B82F6L, R.string.livetv_guide_look_swatch_blue),
    GuideLookSwatch(0xFF06B6D4L, R.string.livetv_guide_look_swatch_cyan),
    GuideLookSwatch(0xFF22C55EL, R.string.livetv_guide_look_swatch_green),
    GuideLookSwatch(0xFFEAB308L, R.string.livetv_guide_look_swatch_gold),
    GuideLookSwatch(0xFFF97316L, R.string.livetv_guide_look_swatch_orange),
    GuideLookSwatch(0xFFEF4444L, R.string.livetv_guide_look_swatch_red),
    GuideLookSwatch(0xFFEC4899L, R.string.livetv_guide_look_swatch_pink),
    GuideLookSwatch(0xFFA855F7L, R.string.livetv_guide_look_swatch_purple),
)

/** Surface, border, and focus/accent colors resolved for a [GuideTheme] + optional `accentColor`. */
@Immutable
data class GuideThemeColors(
    val background: Color,
    val surface: Color,
    val headerBackground: Color,
    val previewBackground: Color,
    val cellDefaultFill: Color,
    val cellDefaultBorder: Color,
    val cellAiringFill: Color,
    val cellAiringBorder: Color,
    val cellFocusedFill: Color,
    val channelLogoFill: Color,
    val channelLogoBorder: Color,
    val hairline: Color,
    val focusBorderColor: Color,
    val nowLineColor: Color,
    val progressFillColor: Color,
    val defaultHighlightColor: Color,
)

/** Fixed layout and typography metrics for one [GuideDensity] preset. */
@Immutable
data class GuideDensitySpec(
    val minRowHeight: Dp,
    val cellVerticalGap: Dp,
    val textPaddingV: Dp,
    val titleFontSize: TextUnit,
    val titleLineHeight: TextUnit,
    val timeFontSize: TextUnit,
    val timeLineHeight: TextUnit,
    val logoSize: Dp,
)

/**
 * Ensures an accent or highlight color stays clearly visible against dark guide surfaces.
 *
 * Dark custom values (for example from a restored backup) are lifted toward white so focus borders,
 * the now-line, progress bars, and highlight outlines remain legible at 10 feet.
 */
internal fun ensureReadableAccent(color: Color): Color {
    val opaque = color.copy(alpha = 1f)
    return if (opaque.luminance() < MIN_ACCENT_LUMINANCE) {
        lerp(opaque, Color.White, 0.45f)
    } else {
        opaque
    }
}

internal fun ensureReadableAccent(argb: Long): Color = ensureReadableAccent(Color(argb))

/**
 * Precomputed, immutable rendering state for one [GuideCustomization] snapshot.
 *
 * Built once per customization change at `LiveTvGuideScreen` and passed down so [GuideGridCell]
 * performs direct array lookups with zero per-cell allocations during scroll or focus frames.
 */
@Immutable
class ResolvedGuideLook(
    val customization: GuideCustomization,
    val compiled: CompiledGuideCustomization,
) {
    val style: GuideGenreStyle = customization.style
    val theme: GuideThemeColors = resolveGuideThemeColors(customization.theme, customization.accentColor)
    val density: GuideDensitySpec = resolveGuideDensitySpec(customization.density)
    val hasFilters: Boolean = customization.sportsOnly || customization.hiddenGenres.isNotEmpty()
    val hasHighlights: Boolean = customization.highlightRules.isNotEmpty()
    val hasActiveFiltersOrHighlights: Boolean = hasFilters || hasHighlights

    private val genreAccents: Array<Color>
    private val genreFills: Array<Color>
    private val genreRestBorders: Array<Color>
    private val genreAiringBorders: Array<Color>
    private val genreBadgeFills: Array<Color>
    private val genreBadgeBorders: Array<Color>

    init {
        val genres = GuideGenre.entries
        genreAccents = Array(genres.size) { index ->
            Color(customization.colorForGenre(genres[index])).copy(alpha = 1f)
        }
        genreFills = Array(genres.size) { index ->
            genreAccents[index].copy(alpha = GUIDE_GENRE_FILL_ALPHA)
        }
        genreRestBorders = Array(genres.size) { index ->
            genreAccents[index].copy(alpha = GUIDE_GENRE_BORDER_ALPHA)
        }
        genreAiringBorders = Array(genres.size) { index ->
            genreAccents[index].copy(alpha = GUIDE_GENRE_AIRING_BORDER_ALPHA)
        }
        genreBadgeFills = Array(genres.size) { index ->
            genreAccents[index].copy(alpha = GUIDE_GENRE_BADGE_FILL_ALPHA)
        }
        genreBadgeBorders = Array(genres.size) { index ->
            genreAccents[index].copy(alpha = GUIDE_GENRE_BADGE_BORDER_ALPHA)
        }
    }

    fun genreAccent(genre: GuideGenre): Color = genreAccents[genre.ordinal]

    fun genreFill(genre: GuideGenre): Color = genreFills[genre.ordinal]

    fun genreBorder(genre: GuideGenre, airing: Boolean): Color =
        if (airing) genreAiringBorders[genre.ordinal] else genreRestBorders[genre.ordinal]

    fun genreBadgeFill(genre: GuideGenre): Color = genreBadgeFills[genre.ordinal]

    fun genreBadgeBorder(genre: GuideGenre): Color = genreBadgeBorders[genre.ordinal]

    fun highlightColorFor(rule: HighlightRule): Color =
        rule.color?.let(::ensureReadableAccent) ?: theme.defaultHighlightColor

    override fun equals(other: Any?): Boolean =
        other is ResolvedGuideLook && other.customization == customization

    override fun hashCode(): Int = customization.hashCode()

    companion object {
        val Default: ResolvedGuideLook = ResolvedGuideLook(
            customization = GuideCustomization.DEFAULT,
            compiled = GuideCustomization.DEFAULT.compile(),
        )

        fun from(customization: GuideCustomization): ResolvedGuideLook =
            if (customization == GuideCustomization.DEFAULT) {
                Default
            } else {
                ResolvedGuideLook(
                    customization = customization,
                    compiled = customization.compile(),
                )
            }
    }
}

/**
 * Stamps [GuideCell.matchesFilters] and [GuideCell.highlightColor] onto a row's cells once when
 * row data, customization, or followed teams change. Returns [cells] unchanged with zero allocation
 * when neither filters nor highlight rules are active.
 */
internal fun applyGuideCustomization(
    cells: List<GuideCell>,
    channelName: String,
    look: ResolvedGuideLook,
    followedTeams: List<FollowedTeam>,
): List<GuideCell> {
    if (!look.hasActiveFiltersOrHighlights || cells.isEmpty()) return cells
    val compiled = look.compiled
    val sportsOnly = look.customization.sportsOnly
    val result = ArrayList<GuideCell>(cells.size)
    for (cell in cells) {
        val programme = cell.programme
        if (programme == null) {
            result.add(
                if (sportsOnly) cell.copy(matchesFilters = false) else cell,
            )
            continue
        }
        val matches = if (look.hasFilters) compiled.matchesFilters(programme) else true
        val rule = if (look.hasHighlights) {
            compiled.highlightFor(
                programme = programme,
                channelName = channelName,
                followedTeams = followedTeams,
            )
        } else {
            null
        }
        val highlightColor = if (rule != null) look.highlightColorFor(rule) else Color.Unspecified
        result.add(
            if (matches == cell.matchesFilters && highlightColor == cell.highlightColor) {
                cell
            } else {
                cell.copy(matchesFilters = matches, highlightColor = highlightColor)
            },
        )
    }
    return result
}

private fun resolveGuideThemeColors(
    theme: GuideTheme,
    accentColorArgb: Long?,
): GuideThemeColors {
    val accent = accentColorArgb?.let(::ensureReadableAccent)
    val focusBorder = accent ?: LiveTvColors.Paper
    val nowLine = accent ?: LiveTvColors.Paper
    val progressFill = accent ?: LiveTvColors.Paper
    val defaultHighlight = accent ?: LiveTvColors.WarningAmber

    return when (theme) {
        GuideTheme.DEFAULT -> GuideThemeColors(
            background = LiveTvColors.Background,
            surface = Color.Transparent,
            headerBackground = Color.Transparent,
            previewBackground = Color.Transparent,
            cellDefaultFill = LiveTvColors.CellDefaultFill,
            cellDefaultBorder = LiveTvColors.CellDefaultBorder,
            cellAiringFill = LiveTvColors.CellAiringFill,
            cellAiringBorder = LiveTvColors.CellAiringBorder,
            cellFocusedFill = LiveTvColors.CardFocusedFill,
            channelLogoFill = LiveTvColors.RowRest,
            channelLogoBorder = LiveTvColors.RowBorder,
            hairline = LiveTvColors.Hairline,
            focusBorderColor = focusBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
        )

        GuideTheme.OLED_BLACK -> GuideThemeColors(
            background = Color(0xFF000000),
            surface = Color(0xFF000000),
            headerBackground = Color(0xFF000000),
            previewBackground = Color(0xFF050505),
            cellDefaultFill = Color(0xFF070708),
            cellDefaultBorder = Color.White.copy(alpha = 0.11f),
            cellAiringFill = Color(0xFF121316),
            cellAiringBorder = Color.White.copy(alpha = 0.20f),
            cellFocusedFill = Color(0xFF16181C),
            channelLogoFill = Color(0xFF09090B),
            channelLogoBorder = Color.White.copy(alpha = 0.10f),
            hairline = Color.White.copy(alpha = 0.10f),
            focusBorderColor = focusBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
        )

        GuideTheme.SLATE -> GuideThemeColors(
            background = Color(0xFF12151B),
            surface = Color(0xFF171B23),
            headerBackground = Color(0xFF1A1F28),
            previewBackground = Color(0xFF161A22),
            cellDefaultFill = Color(0xFF202632),
            cellDefaultBorder = Color(0xFF343D4F),
            cellAiringFill = Color(0xFF2A3242),
            cellAiringBorder = Color(0xFF49566E),
            cellFocusedFill = Color(0xFF323C4E),
            channelLogoFill = Color(0xFF202632),
            channelLogoBorder = Color(0xFF343D4F),
            hairline = Color.White.copy(alpha = 0.12f),
            focusBorderColor = focusBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
        )

        GuideTheme.MIDNIGHT -> GuideThemeColors(
            background = Color(0xFF070D1A),
            surface = Color(0xFF0B1426),
            headerBackground = Color(0xFF0E1A30),
            previewBackground = Color(0xFF0A1324),
            cellDefaultFill = Color(0xFF111E38),
            cellDefaultBorder = Color(0xFF22365E),
            cellAiringFill = Color(0xFF192B4F),
            cellAiringBorder = Color(0xFF365590),
            cellFocusedFill = Color(0xFF1F3561),
            channelLogoFill = Color(0xFF111E38),
            channelLogoBorder = Color(0xFF22365E),
            hairline = Color(0xFF2C4575).copy(alpha = 0.70f),
            focusBorderColor = focusBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
        )
    }
}

private fun resolveGuideDensitySpec(density: GuideDensity): GuideDensitySpec = when (density) {
    GuideDensity.COMPACT -> GuideDensitySpec(
        minRowHeight = 48.dp,
        cellVerticalGap = 2.dp,
        textPaddingV = 3.dp,
        titleFontSize = 13.sp,
        titleLineHeight = 16.sp,
        timeFontSize = 12.sp,
        timeLineHeight = 15.sp,
        logoSize = 34.dp,
    )

    GuideDensity.STANDARD -> GuideDensitySpec(
        minRowHeight = 60.dp,
        cellVerticalGap = 4.dp,
        textPaddingV = 6.dp,
        titleFontSize = 15.sp,
        titleLineHeight = 20.sp,
        timeFontSize = 14.sp,
        timeLineHeight = 18.sp,
        logoSize = 44.dp,
    )

    GuideDensity.LARGE -> GuideDensitySpec(
        minRowHeight = 76.dp,
        cellVerticalGap = 5.dp,
        textPaddingV = 8.dp,
        titleFontSize = 18.sp,
        titleLineHeight = 23.sp,
        timeFontSize = 15.sp,
        timeLineHeight = 19.sp,
        logoSize = 52.dp,
    )
}

@StringRes
internal fun guideGenreStyleLabelRes(style: GuideGenreStyle): Int = when (style) {
    GuideGenreStyle.FILL -> R.string.livetv_guide_look_style_fill
    GuideGenreStyle.EDGE_STRIPE -> R.string.livetv_guide_look_style_edge_stripe
    GuideGenreStyle.BADGE -> R.string.livetv_guide_look_style_badge
}

@StringRes
internal fun guideGenreStyleDetailRes(style: GuideGenreStyle): Int = when (style) {
    GuideGenreStyle.FILL -> R.string.livetv_guide_look_style_fill_detail
    GuideGenreStyle.EDGE_STRIPE -> R.string.livetv_guide_look_style_edge_stripe_detail
    GuideGenreStyle.BADGE -> R.string.livetv_guide_look_style_badge_detail
}

@StringRes
internal fun guideDensityLabelRes(density: GuideDensity): Int = when (density) {
    GuideDensity.COMPACT -> R.string.livetv_guide_look_density_compact
    GuideDensity.STANDARD -> R.string.livetv_guide_look_density_standard
    GuideDensity.LARGE -> R.string.livetv_guide_look_density_large
}

@StringRes
internal fun guideDensityDetailRes(density: GuideDensity): Int = when (density) {
    GuideDensity.COMPACT -> R.string.livetv_guide_look_density_compact_detail
    GuideDensity.STANDARD -> R.string.livetv_guide_look_density_standard_detail
    GuideDensity.LARGE -> R.string.livetv_guide_look_density_large_detail
}

@StringRes
internal fun guideThemeLabelRes(theme: GuideTheme): Int = when (theme) {
    GuideTheme.DEFAULT -> R.string.livetv_guide_look_theme_default
    GuideTheme.OLED_BLACK -> R.string.livetv_guide_look_theme_oled_black
    GuideTheme.SLATE -> R.string.livetv_guide_look_theme_slate
    GuideTheme.MIDNIGHT -> R.string.livetv_guide_look_theme_midnight
}

@StringRes
internal fun guideSwatchLabelRes(argb: Long?): Int {
    if (argb == null) return R.string.livetv_guide_look_swatch_default
    return GUIDE_LOOK_SWATCHES.firstOrNull { it.argb == argb }?.labelRes
        ?: R.string.livetv_guide_look_swatch_custom
}

/** Converts a slugged follow key such as `"utah-jazz"` into `"Utah Jazz"`. */
internal fun formatFollowedTeamDisplayName(rawKey: String): String {
    val trimmed = rawKey.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed
        .replace('-', ' ')
        .replace('_', ' ')
        .split(' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ") { word ->
            word.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
            }
        }
}

/** Display label for a matched [HighlightRule] in the preview pane or settings list. */
internal fun highlightRuleDisplayLabel(
    rule: HighlightRule,
    anyFollowedTeamLabel: String,
): String {
    val trimmed = rule.value.trim()
    return when (rule.kind) {
        HighlightRuleKind.KEYWORD -> trimmed
        HighlightRuleKind.TEAM ->
            if (trimmed.isEmpty() || trimmed == HighlightRule.ANY_FOLLOWED_TEAM) {
                anyFollowedTeamLabel
            } else {
                formatFollowedTeamDisplayName(trimmed)
            }
    }
}
