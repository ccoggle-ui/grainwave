// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide.custom

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.GuideGenre
import app.grainwave.livetv.guide.guideGenreOf
import app.grainwave.livetv.guide.guideIsSports
import app.grainwave.livetv.sports.FollowedTeam
import java.util.Locale

/**
 * Precompiled filter and highlight evaluator for one [GuideCustomization] snapshot.
 *
 * Compiles keyword and team rules once (without regexes) so UI guide grids can evaluate hundreds of
 * visible programme cells per frame with minimal allocation.
 */
class CompiledGuideCustomization(
    val customization: GuideCustomization,
) {
    private val hiddenGenres: Set<GuideGenre> = customization.hiddenGenres
    private val sportsOnly: Boolean = customization.sportsOnly
    private val compiledRules: List<CompiledRule> =
        customization.highlightRules.mapNotNull(::compileRule)
    private val hasKeywordRules: Boolean = compiledRules.any { it is CompiledRule.Keyword }
    private val hasTeamRules: Boolean = compiledRules.any { it is CompiledRule.Team }

    /**
     * Returns `true` when [programme] passes the active genre chip filter ([GuideCustomization.hiddenGenres])
     * and [GuideCustomization.sportsOnly] filter.
     */
    fun matchesFilters(programme: GuideProgrammeDto): Boolean {
        val hasGenreFilter = hiddenGenres.isNotEmpty()
        if (!sportsOnly && !hasGenreFilter) return true

        val isSportsCategory = sportsOnly && guideIsSports(programme)
        val genre = if (hasGenreFilter || (sportsOnly && !isSportsCategory)) {
            guideGenreOf(programme)
        } else {
            null
        }
        if (sportsOnly && !isSportsCategory && genre != GuideGenre.SPORTS) {
            return false
        }
        if (hasGenreFilter && genre != null && genre in hiddenGenres) {
            return false
        }
        return true
    }

    /**
     * Returns the first [HighlightRule] matching [programme] (with optional [channelName] and
     * [followedTeams]), or `null` when no rule matches.
     *
     * - [HighlightRuleKind.KEYWORD] performs a case-insensitive substring match on
     *   [GuideProgrammeDto.title] and [GuideProgrammeDto.subTitle].
     * - [HighlightRuleKind.TEAM] performs a word-boundary match on normalized title/subtitle text
     *   against the rule's value, or against any team in [followedTeams] when the rule value is
     *   blank or [HighlightRule.ANY_FOLLOWED_TEAM].
     */
    fun highlightFor(
        programme: GuideProgrammeDto,
        channelName: String? = null,
        followedTeams: List<FollowedTeam> = emptyList(),
    ): HighlightRule? {
        if (compiledRules.isEmpty()) return null

        val titleLower = if (hasKeywordRules) programme.title.lowercase(Locale.ROOT) else ""
        val subTitleLower = if (hasKeywordRules) {
            programme.subTitle?.takeIf { it.isNotBlank() }?.lowercase(Locale.ROOT)
        } else {
            null
        }

        val titleTeam = if (hasTeamRules) normalizeForTeamMatch(programme.title) else ""
        val subTitleTeam = if (hasTeamRules) {
            programme.subTitle?.takeIf { it.isNotBlank() }?.let(::normalizeForTeamMatch)
        } else {
            null
        }
        var normalizedFollowedNames: List<String>? = null

        for (rule in compiledRules) {
            val matched = when (rule) {
                is CompiledRule.Keyword ->
                    titleLower.contains(rule.needleLower) ||
                        (subTitleLower != null && subTitleLower.contains(rule.needleLower))

                is CompiledRule.Team -> {
                    val needle = rule.needleNormalized
                    if (needle != null) {
                        matchesTeamText(titleTeam, subTitleTeam, needle)
                    } else {
                        val names = normalizedFollowedNames ?: extractFollowedTeamNames(followedTeams).also {
                            normalizedFollowedNames = it
                        }
                        names.any { teamName -> matchesTeamText(titleTeam, subTitleTeam, teamName) }
                    }
                }
            }
            if (matched) return rule.source
        }
        return null
    }

    private sealed interface CompiledRule {
        val source: HighlightRule

        data class Keyword(
            override val source: HighlightRule,
            val needleLower: String,
        ) : CompiledRule

        data class Team(
            override val source: HighlightRule,
            /** Normalized team name, or `null` when this rule matches any followed team. */
            val needleNormalized: String?,
        ) : CompiledRule
    }

    private companion object {
        fun compileRule(rule: HighlightRule): CompiledRule? =
            when (rule.kind) {
                HighlightRuleKind.KEYWORD -> {
                    val trimmed = rule.value.trim()
                    if (trimmed.isEmpty()) {
                        null
                    } else {
                        CompiledRule.Keyword(
                            source = rule,
                            needleLower = trimmed.lowercase(Locale.ROOT),
                        )
                    }
                }

                HighlightRuleKind.TEAM -> {
                    val trimmed = rule.value.trim()
                    if (trimmed.isEmpty() || trimmed == HighlightRule.ANY_FOLLOWED_TEAM) {
                        CompiledRule.Team(source = rule, needleNormalized = null)
                    } else {
                        val normalized = normalizeForTeamMatch(trimmed)
                        if (normalized.isEmpty()) {
                            null
                        } else {
                            CompiledRule.Team(source = rule, needleNormalized = normalized)
                        }
                    }
                }
            }

        fun extractFollowedTeamNames(followedTeams: List<FollowedTeam>): List<String> {
            if (followedTeams.isEmpty()) return emptyList()
            val result = ArrayList<String>(followedTeams.size)
            for (team in followedTeams) {
                val normalized = normalizeForTeamMatch(team.teamKey)
                // Skip purely numeric ESPN team ids (e.g. "26") so they never match episode numbers.
                if (normalized.isNotEmpty() && normalized.any { it.isLetter() }) {
                    result.add(normalized)
                }
            }
            return result
        }

        fun matchesTeamText(
            titleNormalized: String,
            subTitleNormalized: String?,
            needle: String,
        ): Boolean =
            containsWholePhrase(titleNormalized, needle) ||
                (subTitleNormalized != null && containsWholePhrase(subTitleNormalized, needle))
    }
}

@Volatile
private var cachedCompiledGuideCustomization: CompiledGuideCustomization? = null

/**
 * Returns a precompiled [CompiledGuideCustomization] for this customization, reusing the last
 * compiled instance when called repeatedly with an equal customization.
 */
fun GuideCustomization.compile(): CompiledGuideCustomization {
    val cached = cachedCompiledGuideCustomization
    if (cached != null && cached.customization == this) return cached
    return CompiledGuideCustomization(this).also { cachedCompiledGuideCustomization = it }
}

/**
 * Pure filter helper for UIs: returns `true` when [programme] passes [customization]'s genre chip
 * filters ([GuideCustomization.hiddenGenres]) and [GuideCustomization.sportsOnly] toggle.
 */
fun programmeMatchesFilters(
    programme: GuideProgrammeDto,
    customization: GuideCustomization,
): Boolean = customization.compile().matchesFilters(programme)

/**
 * Pure highlight helper for UIs: returns the first [HighlightRule] in [customization] that matches
 * [programme] (with optional [channelName] and [followedTeams]), or `null` when none match.
 *
 * Rules are precompiled per [GuideCustomization] without regexes.
 */
fun highlightFor(
    programme: GuideProgrammeDto,
    channelName: String? = null,
    customization: GuideCustomization,
    followedTeams: List<FollowedTeam> = emptyList(),
): HighlightRule? =
    customization.compile().highlightFor(
        programme = programme,
        channelName = channelName,
        followedTeams = followedTeams,
    )

/**
 * Folds team names and follow keys (`"utah-jazz"`, `"L.A. Lakers"`, `"New_York_Knicks"`) to a
 * lowercase, separator-normalized, single-spaced phrase without allocating regexes.
 */
internal fun normalizeForTeamMatch(raw: String): String {
    val lower = raw.lowercase(Locale.ROOT)
    val sb = StringBuilder(lower.length)
    var prevWasSpace = true
    for (ch in lower) {
        val mapped = when (ch) {
            '-', '_', '.' -> ' '
            else -> ch
        }
        if (mapped.isWhitespace()) {
            if (!prevWasSpace) {
                sb.append(' ')
                prevWasSpace = true
            }
        } else {
            sb.append(mapped)
            prevWasSpace = false
        }
    }
    if (sb.isNotEmpty() && sb[sb.lastIndex] == ' ') {
        sb.setLength(sb.length - 1)
    }
    return sb.toString()
}

/** Returns `true` when [needle] occurs in [haystack] bounded by non-alphanumeric characters or ends. */
internal fun containsWholePhrase(
    haystack: String,
    needle: String,
): Boolean {
    if (needle.isEmpty() || haystack.length < needle.length) return false
    var index = haystack.indexOf(needle)
    while (index >= 0) {
        val beforeOk = index == 0 || !haystack[index - 1].isLetterOrDigit()
        val afterIndex = index + needle.length
        val afterOk = afterIndex == haystack.length || !haystack[afterIndex].isLetterOrDigit()
        if (beforeOk && afterOk) return true
        index = haystack.indexOf(needle, index + 1)
    }
    return false
}
