// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.sports.GameDetailLoadState
import app.grainwave.livetv.sports.GameDetailUiState
import app.grainwave.livetv.sports.InjuriesSectionState
import app.grainwave.livetv.sports.OddsSectionState
import app.grainwave.livetv.sports.SportsSpoiler
import app.grainwave.livetv.sports.followKeyFor

/** Focus keys of the game detail screen, next to [TeamBoardKeys.channel] and [TeamBoardKeys.REVEAL]. */
internal object GameDetailKeys {
    const val BACK: String = "header:back"
    const val FOLLOW_AWAY: String = "header:follow-away"
    const val FOLLOW_HOME: String = "header:follow-home"
    const val REMIND: String = "header:remind"
    const val ODDS: String = "info:odds"
    const val INJURY_PREFIX: String = "info:injury-"

    fun section(section: SportsChannelSection): String = "section:${section.name}"

    fun injury(
        team: Int,
        entry: Int,
    ): String = "$INJURY_PREFIX$team-$entry"
}

/** What a game's detail keeps while the player covers it, so Back returns to the same channel or info tile. */
internal class GameDetailMemory {
    var place: TeamBoardPlace? = null
    var infoIndex: Int = 0
    var infoOffset: Int = 0
}

/** Item keys of the game detail info rail's list, in order. */
internal fun gameDetailInfoItemKeys(
    odds: OddsSectionState,
    injuries: InjuriesSectionState,
): List<String> =
    buildList {
        if (odds != OddsSectionState.Disabled) {
            add("item:label-odds")
            add(if (odds is OddsSectionState.Available) GameDetailKeys.ODDS else "item:odds-status")
        }
        if (injuries != InjuriesSectionState.Disabled) {
            add("item:label-injuries")
            val teams = (injuries as? InjuriesSectionState.Available)?.teams.orEmpty()
            if (teams.all { it.entries.isEmpty() }) {
                add("item:injuries-status")
            } else {
                teams.forEachIndexed { team, list ->
                    if (list.entries.isEmpty()) return@forEachIndexed
                    add("item:injuries-$team")
                    list.entries.indices.mapTo(this) { GameDetailKeys.injury(team, it) }
                }
            }
        }
    }

/** True while a press of Reveal would show something. */
internal fun canRevealScores(state: GameDetailUiState): Boolean =
    state.game?.let { SportsSpoiler.isScoreHidden(it.state, hideScores = !state.showScores) } == true

/** True while a reminder for [game] makes sense. */
internal fun canRemind(game: ScheduleGameDto): Boolean =
    SportsContract.normalizeGameState(game.state) == SportsContract.STATE_PRE

/** True when the channels are listed in named sections, each of which gets a tab. */
internal fun hasSectionTabs(sections: List<SportsChannelRows>): Boolean = sections.any { it.header != null }

/**
 * Lays out the detail of a game whose channels are listed in [sections]. Focus starts on the channel
 * with [firstChannelId], wherever its section puts it.
 */
internal fun gameDetailLayout(
    state: GameDetailUiState,
    sections: List<SportsChannelRows>,
    firstChannelId: String?,
): TeamBoardLayout {
    val game = state.game
    if (game == null) {
        return TeamBoardLayout(
            focusable = listOf(GameDetailKeys.BACK, TeamBoardKeys.STATUS),
            items = emptyList(),
            initial = TeamBoardKeys.STATUS,
            status = if (state.detail is GameDetailLoadState.Error) TeamBoardStatus.ERROR else TeamBoardStatus.LOADING,
        )
    }
    val tabs = hasSectionTabs(sections)
    val canReveal = canRevealScores(state)
    val focusable =
        buildList {
            add(GameDetailKeys.BACK)
            if (followKeyFor(game.away) != null) add(GameDetailKeys.FOLLOW_AWAY)
            if (followKeyFor(game.home) != null) add(GameDetailKeys.FOLLOW_HOME)
            if (canRemind(game)) add(GameDetailKeys.REMIND)
            if (tabs) sections.mapNotNullTo(this) { section -> section.header?.let(GameDetailKeys::section) }
            // Right before the channels, because pressing Reveal removes it and the next element takes its focus.
            if (canReveal) add(TeamBoardKeys.REVEAL)
            sections.forEach { section -> section.rows.mapTo(this) { it.key } }
            if (state.odds is OddsSectionState.Available) add(GameDetailKeys.ODDS)
            (state.injuries as? InjuriesSectionState.Available)?.teams?.forEachIndexed { team, list ->
                list.entries.indices.mapTo(this) { GameDetailKeys.injury(team, it) }
            }
        }
    return TeamBoardLayout(
        focusable = focusable,
        items = sportsChannelItemKeys(sections, labelFirst = !tabs),
        initial =
            firstSportsChannelKey(sections, firstChannelId)
                ?: TeamBoardKeys.REVEAL.takeIf { canReveal }
                ?: focusable.firstOrNull { it != GameDetailKeys.BACK }
                ?: GameDetailKeys.BACK,
        sideItems = gameDetailInfoItemKeys(state.odds, state.injuries),
        loadingKeyPrefixes =
            buildSet {
                if (state.odds == OddsSectionState.Loading) add(GameDetailKeys.ODDS)
                if (state.injuries == InjuriesSectionState.Loading) add(GameDetailKeys.INJURY_PREFIX)
            },
    )
}

/** The position in [sections] of the section that grid item [index] belongs to, when the first one has no label. */
internal fun sportsChannelSectionAt(
    sections: List<SportsChannelRows>,
    index: Int,
): Int {
    var end = 0
    sections.forEachIndexed { position, section ->
        end += section.rows.size + if (position > 0) 1 else 0
        if (index < end) return position
    }
    return sections.lastIndex.coerceAtLeast(0)
}
