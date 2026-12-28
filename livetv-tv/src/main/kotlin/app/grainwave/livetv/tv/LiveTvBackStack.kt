// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv

import app.grainwave.livetv.discovery.MultiViewFourTileLayout

/** Maximum number of entries retained by [LiveTvBackStack], including the bottom guide entry. */
internal const val LIVE_TV_BACK_STACK_LIMIT: Int = 6

/** One active multi-view tile captured so Back from fullscreen restores the same grid. */
internal data class MultiViewTileSnapshot(
    val slot: Int,
    val channelId: Int,
    val channelName: String,
)

/**
 * One screen remembered on the Live TV back stack, together with what is needed to show it again
 * and put the cursor back where the viewer left it.
 */
internal sealed interface LiveTvBackEntry {
    /** Always the bottom of the stack; never sits above another entry. */
    data class Guide(
        val returnTarget: GuideReturnTarget = GuideReturnTarget.Channel,
        val groupId: String? = null,
    ) : LiveTvBackEntry

    data class Player(
        val channelId: Int,
        val channelName: String,
    ) : LiveTvBackEntry

    data class MultiView(
        val tiles: List<MultiViewTileSnapshot>,
        val focusedSlot: Int,
        val fourTileLayout: MultiViewFourTileLayout,
    ) : LiveTvBackEntry

    data class Search(
        val focusedResultKey: String? = null,
    ) : LiveTvBackEntry

    data object Sports : LiveTvBackEntry

    data class SportsGame(
        val gameId: String,
    ) : LiveTvBackEntry

    data object SportsCalendar : LiveTvBackEntry

    data object TeamBrowser : LiveTvBackEntry

    data class TeamPage(
        val league: String,
        val teamId: String,
    ) : LiveTvBackEntry

    data class Recordings(
        val focusRecordingId: String? = null,
    ) : LiveTvBackEntry

    data object Reminders : LiveTvBackEntry
}

/**
 * Environment facts used to decide whether a remembered [LiveTvBackEntry] can still be shown.
 * Plain Kotlin so [LiveTvBackStack.pop] is unit-tested without Compose or Koin.
 */
internal data class LiveTvBackAvailability(
    val gatewayAvailable: Boolean = true,
    val multiViewAvailable: Boolean = true,
    val allowPlaybackSurfaces: Boolean = true,
    val isChannelAvailable: (channelId: Int) -> Boolean = { true },
) {
    fun canShow(entry: LiveTvBackEntry): Boolean = when (entry) {
        is LiveTvBackEntry.Guide -> true
        is LiveTvBackEntry.Player -> allowPlaybackSurfaces && isChannelAvailable(entry.channelId)
        is LiveTvBackEntry.MultiView ->
            allowPlaybackSurfaces &&
                multiViewAvailable &&
                entry.tiles.any { isChannelAvailable(it.channelId) }
        is LiveTvBackEntry.Search -> true
        LiveTvBackEntry.Sports,
        LiveTvBackEntry.SportsCalendar,
        LiveTvBackEntry.TeamBrowser,
        is LiveTvBackEntry.Recordings,
        LiveTvBackEntry.Reminders,
        -> gatewayAvailable
        is LiveTvBackEntry.SportsGame -> gatewayAvailable && entry.gameId.isNotBlank()
        is LiveTvBackEntry.TeamPage -> gatewayAvailable && entry.league.isNotBlank() && entry.teamId.isNotBlank()
    }
}

/** Outcome of popping [LiveTvBackStack]: the reachable [target] and the [stack] left beneath it. */
internal data class LiveTvBackPopResult(
    val target: LiveTvBackEntry,
    val stack: LiveTvBackStack,
)

/**
 * Plain-Kotlin back stack for the Live TV screens hosted by `LiveTvTvRoot`.
 *
 * Invariants:
 * - While on the guide, [entries] is empty. While on any other screen, `entries.first()` is a
 *   [LiveTvBackEntry.Guide] carrying the guide's return target and the group it showed when left.
 * - Adjacent duplicate entries are collapsed on [push].
 * - [entries] never exceeds [maxSize]; overflowing drops the oldest entry above the guide (index 1).
 * - [pop] skips entries that [LiveTvBackAvailability.canShow] rejects and falls back to the guide.
 */
internal data class LiveTvBackStack(
    val entries: List<LiveTvBackEntry> = emptyList(),
    val maxSize: Int = LIVE_TV_BACK_STACK_LIMIT,
) {
    init {
        require(maxSize >= 1) { "maxSize must be at least 1, got $maxSize" }
    }

    val size: Int
        get() = entries.size

    val isEmpty: Boolean
        get() = entries.isEmpty()

    /** The group the guide was showing when it was last left, or null if not recorded. */
    val guideGroupId: String?
        get() = (entries.firstOrNull() as? LiveTvBackEntry.Guide)?.groupId

    fun top(): LiveTvBackEntry? = entries.lastOrNull()

    /** The most recent game id still reachable on the stack, so its ViewModel and memory stay alive. */
    fun latestSportsGameId(): String? =
        (entries.lastOrNull { it is LiveTvBackEntry.SportsGame } as? LiveTvBackEntry.SportsGame)?.gameId

    /** The most recent team page still reachable on the stack, so its memory stays alive. */
    fun latestTeamPage(): LiveTvBackEntry.TeamPage? =
        entries.lastOrNull { it is LiveTvBackEntry.TeamPage } as? LiveTvBackEntry.TeamPage

    /** Clears the stack when returning to the guide. */
    fun clear(): LiveTvBackStack = if (entries.isEmpty()) this else copy(entries = emptyList())

    /**
     * Resets the stack to a single bottom [LiveTvBackEntry.Guide] entry. Used for tune links, cast
     * launches, and sibling section tab switches.
     */
    fun resetToGuide(
        returnTarget: GuideReturnTarget = GuideReturnTarget.Channel,
        groupId: String? = guideGroupId,
    ): LiveTvBackStack = copy(
        entries = listOf(LiveTvBackEntry.Guide(returnTarget = returnTarget, groupId = groupId)),
    )

    /**
     * Updates the stack for selecting a sibling section [section] from the guide or another tab.
     * Choosing [LiveTvSection.Guide] clears the stack; any other section resets to the guide with
     * its tab as the return target, preserving the guide group recorded when the guide was left.
     */
    fun selectTab(
        section: LiveTvSection,
        currentGuideGroupId: String?,
    ): LiveTvBackStack = when (section) {
        LiveTvSection.Guide -> clear()
        LiveTvSection.Sports,
        LiveTvSection.Recordings,
        LiveTvSection.Reminders,
        -> resetToGuide(
            returnTarget = GuideReturnTarget.Tab(section),
            groupId = guideGroupId ?: currentGuideGroupId,
        )
    }

    /**
     * Pushes [entry] onto the stack, keeping the guide at the bottom, collapsing equal neighbours,
     * and dropping the oldest entry above the guide if the stack exceeds [maxSize].
     */
    fun push(entry: LiveTvBackEntry): LiveTvBackStack {
        if (entry is LiveTvBackEntry.Guide) {
            return copy(entries = listOf(entry))
        }
        val next = if (entries.isEmpty()) {
            mutableListOf<LiveTvBackEntry>(LiveTvBackEntry.Guide())
        } else {
            entries.toMutableList()
        }
        if (next.firstOrNull() !is LiveTvBackEntry.Guide) {
            next.add(0, LiveTvBackEntry.Guide())
        }
        if (next.lastOrNull() == entry) {
            return this
        }
        next.add(entry)
        while (next.size > maxSize && next.size > 1) {
            next.removeAt(1)
        }
        return copy(entries = next)
    }

    /**
     * Pops to the nearest entry accepted by [availability]. Entries that can no longer be shown
     * are skipped; the bottom guide entry is always accepted, and an empty stack returns a default
     * guide entry.
     */
    fun pop(availability: LiveTvBackAvailability = LiveTvBackAvailability()): LiveTvBackPopResult {
        for (index in entries.lastIndex downTo 0) {
            val candidate = entries[index]
            if (candidate is LiveTvBackEntry.Guide) {
                return LiveTvBackPopResult(target = candidate, stack = clear())
            }
            if (availability.canShow(candidate)) {
                return LiveTvBackPopResult(
                    target = candidate,
                    stack = copy(entries = entries.subList(0, index)),
                )
            }
        }
        return LiveTvBackPopResult(target = LiveTvBackEntry.Guide(), stack = clear())
    }
}

/** Resolved tile placement and focus slot for restoring a [LiveTvBackEntry.MultiView] snapshot. */
internal data class RestoredMultiView(
    val tiles: List<MultiViewTileSnapshot>,
    val focusedSlot: Int,
    val fourTileLayout: MultiViewFourTileLayout,
)

/**
 * Resolves [entry] against the current tile budget [maxTiles] and [isChannelAvailable], keeping
 * original slot positions when they fit and falling back to compacted slots or the first surviving
 * tile when a channel disappeared or the tile limit shrank.
 */
internal fun resolveRestoredMultiView(
    entry: LiveTvBackEntry.MultiView,
    maxTiles: Int,
    isChannelAvailable: (channelId: Int) -> Boolean,
): RestoredMultiView? {
    if (maxTiles <= 0) return null
    val available = entry.tiles.filter { isChannelAvailable(it.channelId) }
    if (available.isEmpty()) return null
    val fitsInOriginalSlots = available.all { it.slot in 0 until maxTiles } &&
        available.map { it.slot }.distinct().size == available.size
    val placed = if (fitsInOriginalSlots) {
        available
    } else {
        available.take(maxTiles).mapIndexed { index, tile -> tile.copy(slot = index) }
    }
    val focusedSlot = if (fitsInOriginalSlots) {
        placed.firstOrNull { it.slot == entry.focusedSlot }?.slot ?: placed.first().slot
    } else {
        val originalFocusedIdx = available.indexOfFirst { it.slot == entry.focusedSlot }
        placed.getOrNull(originalFocusedIdx)?.slot ?: placed.first().slot
    }
    return RestoredMultiView(
        tiles = placed,
        focusedSlot = focusedSlot,
        fourTileLayout = entry.fourTileLayout,
    )
}
