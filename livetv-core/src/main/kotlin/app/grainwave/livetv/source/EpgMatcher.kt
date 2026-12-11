// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.util.Locale

/** externalId -> xmltvChannelId mapping plus the [stats] that produced it. */
data class MatchResult(
    val mapping: Map<String, String>,
    val stats: MatchStats,
)

/**
 * Counts for one [EpgMatcher.match] run.
 *
 * [matchedExact], [matchedCaseFolded], [matchedByName] and [unmatchedChannels] partition the
 * input channels: their sum is `channels.size`, and (externalIds being unique, as
 * [ParsedChannel] identity guarantees) the three matched counts sum to `mapping.size`.
 *
 * [unmatchedEpg] is `epgChannels.size` minus the number of *distinct* XMLTV ids appearing in
 * the mapping values. Two channels matched to the same XMLTV id (possible only via the exact
 * phase) therefore consume one EPG channel, and every EPG id never referenced by the mapping
 * counts here — including ids that collided ambiguously.
 *
 * [ambiguous] counts channels, once each, that were left unmatched because a candidate key was
 * shared by more than one remainder channel or more than one remainder EPG channel at the
 * case-folded-id phase or the normalized-name phase. It is a subset of [unmatchedChannels]:
 * a channel that collided on its folded tvgId but was then matched by name is not counted,
 * and a channel colliding in both phases is still counted only once.
 */
data class MatchStats(
    val matchedExact: Int,
    val matchedCaseFolded: Int,
    val matchedByName: Int,
    val unmatchedChannels: Int,
    val unmatchedEpg: Int,
    val ambiguous: Int,
)

/**
 * Deterministic EPG channel matching — never fuzzy. Pure function, no I/O.
 *
 * [epgChannels] is XMLTV id -> display name, i.e. `XmltvParseResult.channels`. Channels are
 * resolved against the still-unmatched EPG ids in three phases, in order:
 *
 * 1. Exact: a non-null, non-blank `tvgId` equal (byte-for-byte, no trimming) to an XMLTV id.
 *    No uniqueness requirement: two channels with the same exact `tvgId` both map to that id.
 * 2. Case-folded: `tvgId` trimmed and lowercased with [Locale.ROOT] against the XMLTV id
 *    likewise folded — only when exactly one remaining channel and one remaining EPG id
 *    share the folded key. A collision on either side yields no match at this phase and
 *    marks the channel(s) as ambiguity candidates; the channel may still match by name.
 * 3. Normalized name: the channel name against the EPG display name, both normalized by
 *    trimming, lowercasing with [Locale.ROOT], collapsing whitespace runs to one space, and
 *    stripping ONE trailing `" hd"`/`" sd"` suffix — only when exactly one remaining channel
 *    and one remaining EPG channel share the normalized name. A collision yields no match
 *    and marks the channel(s) as ambiguity candidates.
 *
 * Blank `tvgId`s are skipped in phases 1-2 and names normalizing to blank are skipped in
 * phase 3. No edit-distance or similarity matching is performed anywhere.
 */
object EpgMatcher {

    fun match(
        channels: List<ParsedChannel>,
        epgChannels: Map<String, String>,
    ): MatchResult {
        val mapping = LinkedHashMap<String, String>()
        val matchedChannelIndexes = mutableSetOf<Int>()
        val matchedEpgIds = mutableSetOf<String>()
        val ambiguousCandidates = mutableSetOf<Int>()
        var matchedExact = 0
        var matchedCaseFolded = 0
        var matchedByName = 0

        // Phase 1: exact tvgId == xmltv id (no trimming, no uniqueness requirement).
        channels.forEachIndexed { index, channel ->
            val tvgId = channel.tvgId
            if (!tvgId.isNullOrBlank() && tvgId in epgChannels) {
                mapping[channel.externalId] = tvgId
                matchedChannelIndexes += index
                matchedEpgIds += tvgId
                matchedExact++
            }
        }

        // Phase 2: trim + lowercase(Locale.ROOT) tvgId vs id, unique on both sides.
        val foldedChannels: Map<String, List<Int>> =
            channels.indices
                .filter { it !in matchedChannelIndexes }
                .mapNotNull { index ->
                    val tvgId = channels[index].tvgId
                    if (tvgId.isNullOrBlank()) {
                        null
                    } else {
                        foldId(tvgId) to index
                    }
                }
                .groupBy({ it.first }, { it.second })
        val foldedEpg: Map<String, List<String>> =
            epgChannels.keys
                .filter { it !in matchedEpgIds }
                .groupBy(::foldId)
        for ((folded, indexes) in foldedChannels) {
            val epgIds = foldedEpg[folded] ?: continue
            if (indexes.size == 1 && epgIds.size == 1) {
                val index = indexes.single()
                val epgId = epgIds.single()
                mapping[channels[index].externalId] = epgId
                matchedChannelIndexes += index
                matchedEpgIds += epgId
                matchedCaseFolded++
            } else {
                ambiguousCandidates += indexes
            }
        }

        // Phase 3: normalized name, exactly one channel and one epg channel sharing it.
        val namedChannels: Map<String, List<Int>> =
            channels.indices
                .filter { it !in matchedChannelIndexes }
                .mapNotNull { index ->
                    normalizeName(channels[index].name).takeIf { it.isNotEmpty() }?.let { it to index }
                }
                .groupBy({ it.first }, { it.second })
        val namedEpg: Map<String, List<String>> =
            epgChannels.entries
                .filter { it.key !in matchedEpgIds }
                .mapNotNull { (epgId, displayName) ->
                    normalizeName(displayName).takeIf { it.isNotEmpty() }?.let { it to epgId }
                }
                .groupBy({ it.first }, { it.second })
        for ((normalized, indexes) in namedChannels) {
            val epgIds = namedEpg[normalized] ?: continue
            if (indexes.size == 1 && epgIds.size == 1) {
                val index = indexes.single()
                val epgId = epgIds.single()
                mapping[channels[index].externalId] = epgId
                matchedChannelIndexes += index
                matchedEpgIds += epgId
                matchedByName++
            } else {
                ambiguousCandidates += indexes
            }
        }

        val stats = MatchStats(
            matchedExact = matchedExact,
            matchedCaseFolded = matchedCaseFolded,
            matchedByName = matchedByName,
            unmatchedChannels = channels.size - matchedChannelIndexes.size,
            unmatchedEpg = epgChannels.size - matchedEpgIds.size,
            ambiguous = ambiguousCandidates.count { it !in matchedChannelIndexes },
        )
        return MatchResult(mapping = mapping.toMap(), stats = stats)
    }

    private fun foldId(value: String): String = value.trim().lowercase(Locale.ROOT)

    private fun normalizeName(value: String): String {
        val collapsed = value.trim().lowercase(Locale.ROOT).replace(WHITESPACE_RUN, " ")
        return when {
            collapsed.endsWith(" hd") -> collapsed.dropLast(3)
            collapsed.endsWith(" sd") -> collapsed.dropLast(3)
            else -> collapsed
        }
    }

    private val WHITESPACE_RUN = Regex("\\s+")
}
