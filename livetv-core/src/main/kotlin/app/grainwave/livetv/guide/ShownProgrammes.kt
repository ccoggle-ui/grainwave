// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.guide

import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity

/**
 * The cached windows merged for the visible channel rows, and what they were merged from.
 *
 * Immutable, so [merge] can run off the main thread while the rows keep showing this one. A channel
 * whose programmes did not change keeps its List instance, and [byChannel] keeps its instance when no
 * channel changed, so Compose can skip the rows without comparing programmes.
 */
internal class ShownProgrammes private constructor(
    private val windows: List<GuideWindowEntry>,
    private val channels: List<LiveChannelEntity>,
    private val channelIds: Set<Int>,
    private val sources: Map<Int, List<List<TimedProgramme>>>,
    /** Chronological programmes per visible channel id. */
    val byChannel: Map<Int, List<GuideProgrammeDto>>,
) {
    /** True when this was merged from exactly [latest], in any order. */
    fun isMergeOf(latest: List<GuideWindowEntry>): Boolean =
        latest.size == windows.size && latest.all { entry -> windows.any { it === entry } }

    /**
     * The merge of [latest] for [rows]. The most recently fetched window wins for a programme that two
     * windows disagree on; for equal fetch times it is the one that comes first in [latest].
     */
    fun merge(
        latest: List<GuideWindowEntry>,
        rows: List<LiveChannelEntity> = channels,
    ): ShownProgrammes {
        if (rows === channels && isMergeOf(latest)) return this

        val ids = if (rows === channels) channelIds else rows.mapNotNullTo(HashSet()) { it.channelId.toIntOrNull() }
        val freshestFirst = latest.sortedByDescending { it.fetchedAtMs }
        val nextSources = timedListsByChannel(freshestFirst.map { it.timedProgrammes }) { it in ids }
        val merged = nextSources.mapValues { (channelId, lists) -> mergeChannel(channelId, lists) }
        val unchanged = merged.size == byChannel.size && merged.all { (channelId, list) -> byChannel[channelId] === list }
        return ShownProgrammes(
            windows = latest,
            channels = rows,
            channelIds = ids,
            sources = nextSources,
            byChannel = if (unchanged) byChannel else merged,
        )
    }

    private fun mergeChannel(
        channelId: Int,
        lists: List<List<TimedProgramme>>,
    ): List<GuideProgrammeDto> {
        val shown = byChannel[channelId] ?: return mergeTimedLists(lists)
        val shownLists = sources[channelId].orEmpty()
        if (shownLists.size == lists.size && lists.indices.all { lists[it] === shownLists[it] }) return shown
        val merged = mergeTimedLists(lists)
        return if (merged == shown) shown else merged
    }

    companion object {
        /** No windows and no rows. */
        val EMPTY = ShownProgrammes(emptyList(), emptyList(), emptySet(), emptyMap(), emptyMap())
    }
}
