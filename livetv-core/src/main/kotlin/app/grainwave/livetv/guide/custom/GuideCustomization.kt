// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide.custom

import app.grainwave.livetv.guide.GuideGenre
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Default step-7 genre accent ARGB colors shared by the phone and TV guides.
 *
 * These colors stay free and serve as the fallback whenever [GuideCustomization.genreColors] is
 * null, omits a genre, or [app.grainwave.livetv.pro.ProFeature.GUIDE_CUSTOMIZATION] is inactive.
 */
val DEFAULT_GUIDE_GENRE_COLORS: Map<GuideGenre, Long> = mapOf(
    GuideGenre.MOVIES to 0xFF7C4DBEL,
    GuideGenre.SPORTS to 0xFF2E9E5BL,
    GuideGenre.NEWS to 0xFFC9A227L,
    GuideGenre.KIDS to 0xFF4FB3D9L,
    GuideGenre.SERIES to 0xFF5B7FA6L,
    GuideGenre.MUSIC to 0xFFB03A3AL,
    GuideGenre.DOCUMENTARY to 0xFFB5892EL,
)

/** How a programme's [GuideGenre] color is rendered on EPG cells. */
@Serializable
enum class GuideGenreStyle {
    FILL,
    EDGE_STRIPE,
    BADGE,
}

/** Fixed EPG grid density presets (no free-form sliders). */
@Serializable
enum class GuideDensity {
    COMPACT,
    STANDARD,
    LARGE,
}

/** Surface theme presets for the EPG guide. */
@Serializable
enum class GuideTheme {
    DEFAULT,
    OLED_BLACK,
    SLATE,
    MIDNIGHT,
}

/** Match kind for a [HighlightRule]. */
@Serializable
enum class HighlightRuleKind {
    /** Case-insensitive substring match in a programme's title or subtitle. */
    KEYWORD,

    /** Matches a team name from the rule value or, when blank/`"*"`, any followed sports team. */
    TEAM,
}

/**
 * Rule that highlights matching programmes on the guide grid.
 *
 * [color] is an optional ARGB override (`0xAARRGGBB`); when null, the UI uses its default highlight
 * accent (or [GuideCustomization.accentColor]).
 */
@Serializable
data class HighlightRule(
    val kind: HighlightRuleKind,
    val value: String,
    val color: Long? = null,
) {
    companion object {
        /** Wildcard [value] for [HighlightRuleKind.TEAM] meaning "match any followed team". */
        const val ANY_FOLLOWED_TEAM: String = "*"

        /** Creates a [HighlightRuleKind.TEAM] rule that highlights any followed sports team. */
        fun followedTeams(color: Long? = null): HighlightRule =
            HighlightRule(kind = HighlightRuleKind.TEAM, value = ANY_FOLLOWED_TEAM, color = color)
    }
}

/**
 * Device-local EPG guide customization settings (Pro feature
 * [app.grainwave.livetv.pro.ProFeature.GUIDE_CUSTOMIZATION]).
 *
 * - [genreColors]: optional per-genre ARGB overrides (`null` uses [DEFAULT_GUIDE_GENRE_COLORS]).
 * - [style]: how genre color is applied to cells (default [GuideGenreStyle.FILL]).
 * - [density]: one of the three fixed grid density presets (default [GuideDensity.STANDARD]).
 * - [theme] and [accentColor]: guide surface theme and optional ARGB accent override.
 * - [hiddenGenres]: genres excluded by genre filter chips (`emptySet()` shows all genres).
 * - [sportsOnly]: when true, restricts the guide view to sports programmes.
 * - [highlightRules]: ordered keyword/team rules; the first matching rule wins.
 */
@Serializable
data class GuideCustomization(
    val genreColors: Map<GuideGenre, Long>? = null,
    val style: GuideGenreStyle = GuideGenreStyle.FILL,
    val density: GuideDensity = GuideDensity.STANDARD,
    val theme: GuideTheme = GuideTheme.DEFAULT,
    val accentColor: Long? = null,
    val hiddenGenres: Set<GuideGenre> = emptySet(),
    val sportsOnly: Boolean = false,
    val highlightRules: List<HighlightRule> = emptyList(),
) {
    /** Effective ARGB color for [genre], falling back to [DEFAULT_GUIDE_GENRE_COLORS]. */
    fun colorForGenre(genre: GuideGenre): Long =
        genreColors?.get(genre) ?: DEFAULT_GUIDE_GENRE_COLORS.getValue(genre)

    /** Effective complete genre color palette with custom overrides layered over free defaults. */
    fun resolvedGenreColors(): Map<GuideGenre, Long> =
        if (genreColors.isNullOrEmpty()) {
            DEFAULT_GUIDE_GENRE_COLORS
        } else {
            DEFAULT_GUIDE_GENRE_COLORS + genreColors
        }

    /** True when every setting matches the free default look. */
    val isDefault: Boolean
        get() = genreColors.isNullOrEmpty() &&
            style == GuideGenreStyle.FILL &&
            density == GuideDensity.STANDARD &&
            theme == GuideTheme.DEFAULT &&
            accentColor == null &&
            hiddenGenres.isEmpty() &&
            !sportsOnly &&
            highlightRules.isEmpty()

    companion object {
        /**
         * Free-tier guide look: step-7 default genre palette, [GuideGenreStyle.FILL],
         * [GuideDensity.STANDARD], [GuideTheme.DEFAULT], no accent override, no genre filters,
         * sports-only off, and no highlight rules.
         */
        val DEFAULT: GuideCustomization = GuideCustomization()
    }
}

/**
 * Forward-compatible JSON codec for [GuideCustomization]: unknown keys are ignored, unknown enum
 * values coerce to defaults, and null optional fields are omitted from the wire representation.
 */
@OptIn(ExperimentalSerializationApi::class)
val GuideCustomizationJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = true
}

/** Serializes [customization] into a single JSON string for DataStore persistence. */
fun encodeGuideCustomization(customization: GuideCustomization): String =
    GuideCustomizationJson.encodeToString(GuideCustomization.serializer(), customization)

/**
 * Deserializes a JSON string produced by [encodeGuideCustomization], returning
 * [GuideCustomization.DEFAULT] when absent, blank, or malformed.
 */
fun decodeGuideCustomization(raw: String?): GuideCustomization {
    if (raw.isNullOrBlank()) return GuideCustomization.DEFAULT
    return runCatching {
        GuideCustomizationJson.decodeFromString(GuideCustomization.serializer(), raw)
    }.getOrDefault(GuideCustomization.DEFAULT)
}

/** Encodes [customization] into a [JsonObject] for [app.grainwave.livetv.backup.BackupPayload.guide]. */
fun encodeGuideCustomizationToJsonObject(customization: GuideCustomization): JsonObject =
    GuideCustomizationJson.encodeToJsonElement(GuideCustomization.serializer(), customization).jsonObject

/**
 * Decodes [app.grainwave.livetv.backup.BackupPayload.guide] into a [GuideCustomization], or `null`
 * when [json] is null or cannot be parsed.
 */
fun decodeGuideCustomizationFromJsonObject(json: JsonObject?): GuideCustomization? {
    if (json == null) return null
    return runCatching {
        GuideCustomizationJson.decodeFromJsonElement(GuideCustomization.serializer(), json)
    }.getOrNull()
}
