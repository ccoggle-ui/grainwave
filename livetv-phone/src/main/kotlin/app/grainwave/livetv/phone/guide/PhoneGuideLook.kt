// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.guide

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.guide.custom.CompiledGuideCustomization
import app.grainwave.livetv.guide.custom.GuideCustomization
import app.grainwave.livetv.guide.custom.GuideDensity
import app.grainwave.livetv.guide.custom.GuideGenreStyle
import app.grainwave.livetv.guide.custom.GuideTheme
import app.grainwave.livetv.guide.custom.HighlightRule
import app.grainwave.livetv.guide.custom.HighlightRuleKind
import app.grainwave.livetv.guide.custom.compile
import app.grainwave.livetv.guide.guideGenreOf
import app.grainwave.livetv.guide.guideIsSports
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import java.util.Locale

private const val PRESSED_SCRIM_ALPHA: Float = 0.10f
private const val PRESSED_BORDER_ALPHA: Float = 0.80f
private const val GENRE_AIRING_BORDER_ALPHA: Float = 0.78f
private const val GENRE_UPCOMING_BORDER_ALPHA: Float = 0.42f
private const val GENRE_PAST_BORDER_ALPHA: Float = 0.22f
private const val GENRE_BADGE_FILL_ALPHA: Float = 0.24f
private const val GENRE_BADGE_BORDER_ALPHA: Float = 0.58f
private const val MIN_ACCENT_LUMINANCE: Float = 0.18f

internal const val PHONE_GUIDE_FILTERED_OUT_ALPHA: Float = 0.28f
internal val PHONE_GUIDE_EDGE_STRIPE_WIDTH: Dp = 3.dp
internal val PHONE_GUIDE_HIGHLIGHT_BORDER_WIDTH: Dp = 1.5.dp
private val DEFAULT_CELL_BORDER_WIDTH: Dp = 1.dp
private val PRESSED_CELL_BORDER_WIDTH: Dp = 1.5.dp

/** Fixed color swatch option shared by phone Accent, Genre color, and Highlight rule pickers. */
@Immutable
internal data class PhoneGuideLookSwatch(
    val argb: Long,
    @StringRes val labelRes: Int,
) {
    val color: Color get() = Color(argb)
}

/** Curated 8-swatch set matching the TV guide look palette for dark OLED surfaces. */
internal val PHONE_GUIDE_LOOK_SWATCHES: List<PhoneGuideLookSwatch> = listOf(
    PhoneGuideLookSwatch(0xFF3B82F6L, R.string.livetv_phone_guide_look_swatch_blue),
    PhoneGuideLookSwatch(0xFF06B6D4L, R.string.livetv_phone_guide_look_swatch_cyan),
    PhoneGuideLookSwatch(0xFF22C55EL, R.string.livetv_phone_guide_look_swatch_green),
    PhoneGuideLookSwatch(0xFFEAB308L, R.string.livetv_phone_guide_look_swatch_gold),
    PhoneGuideLookSwatch(0xFFF97316L, R.string.livetv_phone_guide_look_swatch_orange),
    PhoneGuideLookSwatch(0xFFEF4444L, R.string.livetv_phone_guide_look_swatch_red),
    PhoneGuideLookSwatch(0xFFEC4899L, R.string.livetv_phone_guide_look_swatch_pink),
    PhoneGuideLookSwatch(0xFFA855F7L, R.string.livetv_phone_guide_look_swatch_purple),
)

/** Surface, divider, and accent colors resolved for one [GuideTheme] + optional `accentColor`. */
@Immutable
internal data class PhoneGuideThemeColors(
    val useDefaultBackdrop: Boolean,
    val pageBackground: Color,
    val headerBackground: Color,
    val channelLabelBackground: Color,
    val cellDefault: Color,
    val cellAiring: Color,
    val cellPast: Color,
    val cellBorder: Color,
    val cellAiringBorder: Color,
    val rowDivider: Color,
    val logoTileBackground: Color,
    val selectionBorder: Color,
    val nowLineColor: Color,
    val progressFillColor: Color,
    val defaultHighlightColor: Color,
    val chipSelectedBg: Color,
    val chipSelectedFg: Color,
)

/** Fixed row height, spacing, and prebuilt text styles for one [GuideDensity] preset. */
@Immutable
internal data class PhoneGuideDensitySpec(
    val gridRowHeight: Dp,
    val gridCellOuterPaddingV: Dp,
    val gridCellInnerPaddingV: Dp,
    val gridTitleStyle: TextStyle,
    val gridTitleAiringStyle: TextStyle,
    val gridGenreStyle: TextStyle,
    val gridChannelLabelStyle: TextStyle,
    val listRowMinHeight: Dp,
    val listRowPaddingV: Dp,
    val listLogoSize: Dp,
    val listChannelStyle: TextStyle,
    val listNowStyle: TextStyle,
    val listNextStyle: TextStyle,
)

/**
 * Ensures an accent or highlight color remains legible on dark guide surfaces by lifting overly
 * dark values toward white.
 */
internal fun ensureReadablePhoneAccent(color: Color): Color {
    val opaque = color.copy(alpha = 1f)
    return if (opaque.luminance() < MIN_ACCENT_LUMINANCE) {
        lerp(opaque, Color.White, 0.45f)
    } else {
        opaque
    }
}

internal fun ensureReadablePhoneAccent(argb: Long): Color = ensureReadablePhoneAccent(Color(argb))

/**
 * Precomputed, immutable rendering state for one [GuideCustomization] snapshot on phone.
 *
 * Built once per customization change at the guide host and provided via [LocalPhoneGuideLook] so
 * every EPG cell and list row resolves colors, typography, and compiled rules with zero per-cell
 * allocations during scrolling.
 */
@Immutable
internal class ResolvedPhoneGuideLook(
    val customization: GuideCustomization,
    val compiled: CompiledGuideCustomization,
) {
    val style: GuideGenreStyle = customization.style
    val palette: GuideGenrePalette = buildGuideGenrePalette(customization)
    val theme: PhoneGuideThemeColors = resolvePhoneGuideThemeColors(customization.theme, customization.accentColor)
    val density: PhoneGuideDensitySpec = resolvePhoneGuideDensitySpec(customization.density)
    val hasFilters: Boolean = customization.sportsOnly || customization.hiddenGenres.isNotEmpty()
    val hasHighlights: Boolean = customization.highlightRules.isNotEmpty()

    private val genreAccents: Array<Color>
    private val genrePastAccents: Array<Color>
    private val genreBadgeFills: Array<Color>
    private val genreBadgeBorders: Array<Color>
    private val cellStyles: Array<GuideCellStyle>

    init {
        val genres = GuideGenre.entries
        genreAccents = Array(genres.size) { idx ->
            palette.baseColor(genres[idx]).copy(alpha = 1f)
        }
        genrePastAccents = Array(genres.size) { idx ->
            genreAccents[idx].copy(alpha = 0.45f)
        }
        genreBadgeFills = Array(genres.size) { idx ->
            genreAccents[idx].copy(alpha = GENRE_BADGE_FILL_ALPHA)
        }
        genreBadgeBorders = Array(genres.size) { idx ->
            genreAccents[idx].copy(alpha = GENRE_BADGE_BORDER_ALPHA)
        }
        // Precompute all (genre: 0..6 plus null=7) x (airing: 0..1) x (past: 0..1) x (pressed: 0..1) = 64 styles.
        val genreSlotCount = genres.size + 1
        cellStyles = Array(genreSlotCount * 8) { slot ->
            val genreIdx = slot shr 3
            val genre = if (genreIdx < genres.size) genres[genreIdx] else null
            val airing = ((slot shr 2) and 1) != 0
            val past = ((slot shr 1) and 1) != 0
            val pressed = (slot and 1) != 0
            computeCellStyle(
                genre = genre,
                airing = airing,
                past = past,
                pressed = pressed,
            )
        }
    }

    fun genreAccent(genre: GuideGenre): Color = genreAccents[genre.ordinal]

    fun genreStripeColor(genre: GuideGenre, past: Boolean): Color =
        if (past) genrePastAccents[genre.ordinal] else genreAccents[genre.ordinal]

    fun genreBadgeFill(genre: GuideGenre): Color = genreBadgeFills[genre.ordinal]

    fun genreBadgeBorder(genre: GuideGenre): Color = genreBadgeBorders[genre.ordinal]

    fun highlightColorFor(rule: HighlightRule): Color =
        rule.color?.let(::ensureReadablePhoneAccent) ?: theme.defaultHighlightColor

    /** O(1), allocation-free lookup of the precomputed [GuideCellStyle] for one EPG cell state. */
    fun cellStyle(
        genre: GuideGenre?,
        airing: Boolean,
        past: Boolean,
        pressed: Boolean,
    ): GuideCellStyle {
        val genreIdx = genre?.ordinal ?: GuideGenre.entries.size
        val index = (genreIdx shl 3) or
            ((if (airing) 1 else 0) shl 2) or
            ((if (past) 1 else 0) shl 1) or
            (if (pressed) 1 else 0)
        return cellStyles[index]
    }

    private fun computeCellStyle(
        genre: GuideGenre?,
        airing: Boolean,
        past: Boolean,
        pressed: Boolean,
    ): GuideCellStyle {
        if (genre == null || style != GuideGenreStyle.FILL) {
            val baseFill = when {
                airing -> theme.cellAiring
                past -> theme.cellPast
                else -> theme.cellDefault
            }
            val background = if (pressed) {
                Color.White.copy(alpha = PRESSED_SCRIM_ALPHA).compositeOver(baseFill)
            } else {
                baseFill
            }
            val border = when {
                pressed -> theme.selectionBorder
                airing -> theme.cellAiringBorder
                else -> theme.cellBorder
            }
            val titleColor = when {
                pressed || airing -> LiveTvPhoneColors.OnSurface
                past -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.50f)
                genre != null -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.86f)
                else -> LiveTvPhoneColors.SecondaryText
            }
            val genreLabelColor = when {
                pressed -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.90f)
                airing -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.78f)
                past -> LiveTvPhoneColors.OnSurface.copy(alpha = 0.50f)
                else -> LiveTvPhoneColors.SecondaryText
            }
            return GuideCellStyle(
                background = background,
                border = border,
                borderWidth = if (pressed) PRESSED_CELL_BORDER_WIDTH else DEFAULT_CELL_BORDER_WIDTH,
                titleColor = titleColor,
                genreLabelColor = genreLabelColor,
            )
        }

        val accent = genreAccents[genre.ordinal]
        val baseFill = when {
            airing -> guideGenreFill(genre, GUIDE_GENRE_FILL_ALPHA, palette)
                .compositeOver(theme.cellDefault)
            past -> guideGenreFill(genre, GUIDE_GENRE_PAST_FILL_ALPHA, palette)
                .compositeOver(theme.pageBackground)
            else -> guideGenreFill(genre, GUIDE_GENRE_FILL_ALPHA, palette)
                .compositeOver(theme.pageBackground)
        }
        val background = if (pressed) {
            Color.White.copy(alpha = PRESSED_SCRIM_ALPHA).compositeOver(baseFill)
        } else {
            baseFill
        }
        val border = when {
            pressed -> theme.selectionBorder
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

    override fun equals(other: Any?): Boolean =
        other is ResolvedPhoneGuideLook && other.customization == customization

    override fun hashCode(): Int = customization.hashCode()

    companion object {
        val Default: ResolvedPhoneGuideLook = ResolvedPhoneGuideLook(
            customization = GuideCustomization.DEFAULT,
            compiled = GuideCustomization.DEFAULT.compile(),
        )

        fun from(customization: GuideCustomization): ResolvedPhoneGuideLook =
            if (customization == GuideCustomization.DEFAULT) {
                Default
            } else {
                ResolvedPhoneGuideLook(
                    customization = customization,
                    compiled = customization.compile(),
                )
            }
    }
}

/** Provides the active [ResolvedPhoneGuideLook] to phone guide surfaces. */
internal val LocalPhoneGuideLook = staticCompositionLocalOf { ResolvedPhoneGuideLook.Default }

/** True when [programme] is a sports programme (matching core's sports-only predicate). */
internal fun isSportsGuideProgramme(programme: GuideProgrammeDto): Boolean =
    guideIsSports(programme) || guideGenreOf(programme) == GuideGenre.SPORTS

/** Horizontal genre filter chip row shown below group chips when Pro guide customization is active. */
@Composable
internal fun PhoneGuideGenreChips(
    look: ResolvedPhoneGuideLook,
    onToggleGenre: (GuideGenre) -> Unit,
    onClearHidden: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hiddenGenres = look.customization.hiddenGenres
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hiddenGenres.isNotEmpty()) {
            item(key = "all_genres") {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 30.dp)
                        .clip(CircleShape)
                        .background(look.theme.chipSelectedBg)
                        .toggleable(
                            value = false,
                            role = Role.Button,
                            onValueChange = { onClearHidden() },
                        )
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.livetv_phone_guide_look_genre_chips_all),
                        color = look.theme.chipSelectedFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
        items(GuideGenre.entries, key = { it.name }) { genre ->
            val active = genre !in hiddenGenres
            val accent = look.genreAccent(genre)
            val bg = if (active) accent.copy(alpha = 0.22f) else LiveTvPhoneColors.ChipUnselectedBg
            val border = if (active) accent.copy(alpha = 0.65f) else LiveTvPhoneColors.Outline
            val textColor = if (active) LiveTvPhoneColors.OnSurface else LiveTvPhoneColors.TertiaryText
            val dotColor = if (active) accent else accent.copy(alpha = 0.35f)
            Row(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 30.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .border(1.dp, border, CircleShape)
                    .toggleable(
                        value = active,
                        role = Role.Checkbox,
                        onValueChange = { onToggleGenre(genre) },
                    )
                    .padding(horizontal = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = stringResource(genre.labelRes()),
                    color = textColor,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Estimated compact width (dp) for a [GuideGenre] pill badge in `GuideGenreStyle.BADGE`. */
internal fun phoneGuideGenreBadgeWidthDp(genre: GuideGenre): Float = when (genre) {
    GuideGenre.KIDS -> 34f
    GuideGenre.NEWS -> 38f
    GuideGenre.MUSIC -> 42f
    GuideGenre.MOVIES -> 46f
    GuideGenre.SPORTS -> 46f
    GuideGenre.SERIES -> 44f
    GuideGenre.DOCUMENTARY -> 76f
}

private fun buildGuideGenrePalette(customization: GuideCustomization): GuideGenrePalette {
    if (customization.genreColors.isNullOrEmpty()) return DefaultGuideGenrePalette
    return GuideGenrePalette(
        movies = Color(customization.colorForGenre(GuideGenre.MOVIES)),
        sports = Color(customization.colorForGenre(GuideGenre.SPORTS)),
        news = Color(customization.colorForGenre(GuideGenre.NEWS)),
        kids = Color(customization.colorForGenre(GuideGenre.KIDS)),
        series = Color(customization.colorForGenre(GuideGenre.SERIES)),
        music = Color(customization.colorForGenre(GuideGenre.MUSIC)),
        documentary = Color(customization.colorForGenre(GuideGenre.DOCUMENTARY)),
    )
}

private fun resolvePhoneGuideThemeColors(
    theme: GuideTheme,
    accentColorArgb: Long?,
): PhoneGuideThemeColors {
    val accent = accentColorArgb?.let(::ensureReadablePhoneAccent)
    val selectionBorder = accent ?: LiveTvPhoneColors.Paper.copy(alpha = PRESSED_BORDER_ALPHA)
    val nowLine = accent ?: LiveTvPhoneColors.Paper
    val progressFill = accent ?: LiveTvPhoneColors.Paper
    val defaultHighlight = accent ?: LiveTvPhoneColors.Warning
    val chipSelectedBg = accent ?: LiveTvPhoneColors.Paper
    val chipSelectedFg = if (accent != null && accent.luminance() < 0.42f) {
        Color.White
    } else {
        LiveTvPhoneColors.Ink
    }

    return when (theme) {
        GuideTheme.DEFAULT -> PhoneGuideThemeColors(
            useDefaultBackdrop = true,
            pageBackground = LiveTvPhoneColors.PageBackground,
            headerBackground = Color.Transparent,
            channelLabelBackground = Color.Transparent,
            cellDefault = LiveTvPhoneColors.GroupedCell,
            cellAiring = LiveTvPhoneColors.EpgAiringCell,
            cellPast = LiveTvPhoneColors.SurfaceContainerLow,
            cellBorder = LiveTvPhoneColors.EpgCellBorder,
            cellAiringBorder = LiveTvPhoneColors.EpgAiringBorder,
            rowDivider = LiveTvPhoneColors.GroupedSeparator,
            logoTileBackground = LiveTvPhoneColors.GroupedCell,
            selectionBorder = selectionBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
            chipSelectedBg = chipSelectedBg,
            chipSelectedFg = chipSelectedFg,
        )

        GuideTheme.OLED_BLACK -> PhoneGuideThemeColors(
            useDefaultBackdrop = false,
            pageBackground = Color(0xFF000000),
            headerBackground = Color(0xFF000000),
            channelLabelBackground = Color(0xFF000000),
            cellDefault = Color(0xFF0A0A0C),
            cellAiring = Color(0xFF16161A),
            cellPast = Color(0xFF060608),
            cellBorder = Color.White.copy(alpha = 0.11f),
            cellAiringBorder = Color.White.copy(alpha = 0.22f),
            rowDivider = Color.White.copy(alpha = 0.10f),
            logoTileBackground = Color(0xFF0D0D10),
            selectionBorder = selectionBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
            chipSelectedBg = chipSelectedBg,
            chipSelectedFg = chipSelectedFg,
        )

        GuideTheme.SLATE -> PhoneGuideThemeColors(
            useDefaultBackdrop = false,
            pageBackground = Color(0xFF12151B),
            headerBackground = Color(0xFF171B23),
            channelLabelBackground = Color(0xFF151920),
            cellDefault = Color(0xFF202632),
            cellAiring = Color(0xFF2B3445),
            cellPast = Color(0xFF181D26),
            cellBorder = Color(0xFF343D4F),
            cellAiringBorder = Color(0xFF4C5A73),
            rowDivider = Color.White.copy(alpha = 0.12f),
            logoTileBackground = Color(0xFF202632),
            selectionBorder = selectionBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
            chipSelectedBg = chipSelectedBg,
            chipSelectedFg = chipSelectedFg,
        )

        GuideTheme.MIDNIGHT -> PhoneGuideThemeColors(
            useDefaultBackdrop = false,
            pageBackground = Color(0xFF070D1A),
            headerBackground = Color(0xFF0B1426),
            channelLabelBackground = Color(0xFF091122),
            cellDefault = Color(0xFF111E38),
            cellAiring = Color(0xFF1A2E54),
            cellPast = Color(0xFF0C162B),
            cellBorder = Color(0xFF22365E),
            cellAiringBorder = Color(0xFF385896),
            rowDivider = Color(0xFF2C4575).copy(alpha = 0.70f),
            logoTileBackground = Color(0xFF111E38),
            selectionBorder = selectionBorder,
            nowLineColor = nowLine,
            progressFillColor = progressFill,
            defaultHighlightColor = defaultHighlight,
            chipSelectedBg = chipSelectedBg,
            chipSelectedFg = chipSelectedFg,
        )
    }
}

private fun resolvePhoneGuideDensitySpec(density: GuideDensity): PhoneGuideDensitySpec = when (density) {
    GuideDensity.COMPACT -> PhoneGuideDensitySpec(
        gridRowHeight = 50.dp,
        gridCellOuterPaddingV = 2.dp,
        gridCellInnerPaddingV = 2.dp,
        gridTitleStyle = LiveTvPhoneText.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
        gridTitleAiringStyle = LiveTvPhoneText.Caption.copy(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        gridGenreStyle = LiveTvPhoneText.Small.copy(fontSize = 10.sp, lineHeight = 12.sp),
        gridChannelLabelStyle = LiveTvPhoneText.Subheadline.copy(
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
        listRowMinHeight = 60.dp,
        listRowPaddingV = 6.dp,
        listLogoSize = 40.dp,
        listChannelStyle = LiveTvPhoneText.Headline.copy(
            fontSize = 14.5.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
        listNowStyle = LiveTvPhoneText.Body.copy(fontSize = 13.sp, lineHeight = 17.sp),
        listNextStyle = LiveTvPhoneText.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
    )

    GuideDensity.STANDARD -> PhoneGuideDensitySpec(
        gridRowHeight = 64.dp,
        gridCellOuterPaddingV = 3.dp,
        gridCellInnerPaddingV = 4.dp,
        gridTitleStyle = LiveTvPhoneText.Caption,
        gridTitleAiringStyle = LiveTvPhoneText.Caption.copy(fontWeight = FontWeight.SemiBold),
        gridGenreStyle = LiveTvPhoneText.Small,
        gridChannelLabelStyle = LiveTvPhoneText.Subheadline.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
        listRowMinHeight = 72.dp,
        listRowPaddingV = 10.dp,
        listLogoSize = 48.dp,
        listChannelStyle = LiveTvPhoneText.Headline.copy(
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
        listNowStyle = LiveTvPhoneText.Body,
        listNextStyle = LiveTvPhoneText.Caption,
    )

    GuideDensity.LARGE -> PhoneGuideDensitySpec(
        gridRowHeight = 78.dp,
        gridCellOuterPaddingV = 4.dp,
        gridCellInnerPaddingV = 6.dp,
        gridTitleStyle = LiveTvPhoneText.Body.copy(fontSize = 14.sp, lineHeight = 18.sp),
        gridTitleAiringStyle = LiveTvPhoneText.Body.copy(
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        gridGenreStyle = LiveTvPhoneText.Caption.copy(fontSize = 12.sp, lineHeight = 15.sp),
        gridChannelLabelStyle = LiveTvPhoneText.Subheadline.copy(
            fontSize = 14.5.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
        listRowMinHeight = 84.dp,
        listRowPaddingV = 12.dp,
        listLogoSize = 54.dp,
        listChannelStyle = LiveTvPhoneText.Headline.copy(
            fontSize = 17.5.sp,
            lineHeight = 23.sp,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
        ),
        listNowStyle = LiveTvPhoneText.Body.copy(fontSize = 15.5.sp, lineHeight = 21.sp),
        listNextStyle = LiveTvPhoneText.Caption.copy(fontSize = 13.5.sp, lineHeight = 18.sp),
    )
}

@StringRes
internal fun phoneGuideGenreStyleLabelRes(style: GuideGenreStyle): Int = when (style) {
    GuideGenreStyle.FILL -> R.string.livetv_phone_guide_look_style_fill
    GuideGenreStyle.EDGE_STRIPE -> R.string.livetv_phone_guide_look_style_edge_stripe
    GuideGenreStyle.BADGE -> R.string.livetv_phone_guide_look_style_badge
}

@StringRes
internal fun phoneGuideGenreStyleDetailRes(style: GuideGenreStyle): Int = when (style) {
    GuideGenreStyle.FILL -> R.string.livetv_phone_guide_look_style_fill_detail
    GuideGenreStyle.EDGE_STRIPE -> R.string.livetv_phone_guide_look_style_edge_stripe_detail
    GuideGenreStyle.BADGE -> R.string.livetv_phone_guide_look_style_badge_detail
}

@StringRes
internal fun phoneGuideDensityLabelRes(density: GuideDensity): Int = when (density) {
    GuideDensity.COMPACT -> R.string.livetv_phone_guide_look_density_compact
    GuideDensity.STANDARD -> R.string.livetv_phone_guide_look_density_standard
    GuideDensity.LARGE -> R.string.livetv_phone_guide_look_density_large
}

@StringRes
internal fun phoneGuideDensityDetailRes(density: GuideDensity): Int = when (density) {
    GuideDensity.COMPACT -> R.string.livetv_phone_guide_look_density_compact_detail
    GuideDensity.STANDARD -> R.string.livetv_phone_guide_look_density_standard_detail
    GuideDensity.LARGE -> R.string.livetv_phone_guide_look_density_large_detail
}

@StringRes
internal fun phoneGuideThemeLabelRes(theme: GuideTheme): Int = when (theme) {
    GuideTheme.DEFAULT -> R.string.livetv_phone_guide_look_theme_default
    GuideTheme.OLED_BLACK -> R.string.livetv_phone_guide_look_theme_oled_black
    GuideTheme.SLATE -> R.string.livetv_phone_guide_look_theme_slate
    GuideTheme.MIDNIGHT -> R.string.livetv_phone_guide_look_theme_midnight
}

@StringRes
internal fun phoneGuideSwatchLabelRes(argb: Long?): Int {
    if (argb == null) return R.string.livetv_phone_guide_look_swatch_default
    return PHONE_GUIDE_LOOK_SWATCHES.firstOrNull { it.argb == argb }?.labelRes
        ?: R.string.livetv_phone_guide_look_swatch_custom
}

/** Converts a slugged follow key such as `"utah-jazz"` into `"Utah Jazz"`. */
internal fun formatPhoneFollowedTeamName(rawKey: String): String {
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

/** Display label for a [HighlightRule] in the details sheet or settings list. */
internal fun phoneHighlightRuleDisplayLabel(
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
                formatPhoneFollowedTeamName(trimmed)
            }
    }
}
