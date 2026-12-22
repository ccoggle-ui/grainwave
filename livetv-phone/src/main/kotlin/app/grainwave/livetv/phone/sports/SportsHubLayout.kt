// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.annotation.StringRes
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.sports.FeaturedGame
import app.grainwave.livetv.sports.FollowedTeamTile
import app.grainwave.livetv.sports.SportsHubUiState

/** From this width, in dp at the normal font size, "Your teams" and "Up next" move into a rail. */
internal const val SPORTS_HUB_WIDE_MIN_DP: Float = 840f

/** Width of that rail. */
internal const val SPORTS_HUB_RAIL_DP: Float = 288f

/** From this content width channel buttons share one row, and so do a live game's short team names. */
private const val BROAD_MIN_DP = 600f

/** From this content width two full team names, their scores and the clock fit on one line. */
private const val ROOMY_MIN_DP = 900f

private const val GUTTER_DP = 16f
private const val TILE_GAP_DP = 8f
private const val TILE_MIN_DP = 160f

/** Below this content width a live game's channel count leaves the end of the row to the names. */
private const val CHANNELS_COLUMN_MIN_DP = 320f
private const val TILE_COLUMNS_MAX = 5

/** How many "Up next" games the single column lists before the rest are folded away. */
internal const val SPORTS_HUB_UP_NEXT_FOLDED: Int = 3

/** The titled sections of the hub. */
internal enum class SportsHubSection(
    @param:StringRes val titleRes: Int,
) {
    YOUR_TEAMS(R.string.livetv_phone_sports_your_teams),
    UP_NEXT(R.string.livetv_phone_sports_up_next),
    ALSO_LIVE(R.string.livetv_phone_sports_also_live),
    TODAY(R.string.livetv_phone_sports_today),
}

/** One entry of a hub list; [key] is its stable Compose key. */
internal sealed interface SportsHubItem {
    val key: String

    /** The league filter with the Teams and Calendar entries. */
    data object Header : SportsHubItem {
        override val key: String = "header"
    }

    data object Loading : SportsHubItem {
        override val key: String = "loading"
    }

    data object LoadError : SportsHubItem {
        override val key: String = "error"
    }

    data object Empty : SportsHubItem {
        override val key: String = "empty"
    }

    data class Featured(
        val featured: FeaturedGame,
    ) : SportsHubItem {
        // Not the game id: the list has to stay at the top when another game takes the slot.
        override val key: String get() = "featured"
    }

    data class Title(
        val section: SportsHubSection,
    ) : SportsHubItem {
        override val key: String get() = "title:${section.name}"
    }

    /** Every followed team in one horizontal row. */
    data class TeamRow(
        val tiles: List<FollowedTeamTile>,
    ) : SportsHubItem {
        override val key: String get() = "teams"
    }

    /** One followed team, as the rail lists them. */
    data class Team(
        val tile: FollowedTeamTile,
    ) : SportsHubItem {
        override val key: String get() = tile.key
    }

    /** The way into the team browser for a viewer who follows nobody. */
    data object FollowTeams : SportsHubItem {
        override val key: String = "follow-teams"
    }

    data class UpNext(
        val game: ScheduleGameDto,
    ) : SportsHubItem {
        override val key: String get() = "next:${game.id}"
    }

    /** Unfolds the [count] "Up next" games that are not listed. */
    data class MoreUpNext(
        val count: Int,
    ) : SportsHubItem {
        override val key: String get() = "next-more"
    }

    data class AlsoLive(
        val game: ScheduleGameDto,
    ) : SportsHubItem {
        override val key: String get() = "live:${game.id}"
    }

    /** One line of "Today" tiles. */
    data class TodayRow(
        val games: List<ScheduleGameDto>,
    ) : SportsHubItem {
        override val key: String get() = "today:${games.first().id}"
    }
}

/** The hub's lists for one window size; [rail] is empty when there is only the main column. */
internal data class SportsHubLayout(
    val rail: List<SportsHubItem>,
    val main: List<SportsHubItem>,
    val todayColumns: Int,
    /** True when the main column has room for blocks side by side. */
    val broad: Boolean,
    /** True when it also has room for both sides of a scoreboard on one line. */
    val roomy: Boolean,
    /** True when an "Also live" row needs its whole width for the names. */
    val tight: Boolean,
)

/**
 * Lays the hub out for [widthDp] of available width.
 *
 * A window counts as narrower the larger its font is, so a big font gets the single column instead
 * of a rail and a main column that both have no room. A rail with nothing to list is left out.
 *
 * @param followsKnown false until the follow list has loaded; an empty one says nothing before that.
 */
internal fun sportsHubLayout(
    state: SportsHubUiState,
    widthDp: Float,
    fontScale: Float,
    followsKnown: Boolean,
    upNextUnfolded: Boolean,
): SportsHubLayout {
    val scale = fontScale.coerceAtLeast(1f)
    val sections = state.sections
    val hasGames =
        sections.featured != null ||
            sections.upNext.isNotEmpty() ||
            sections.alsoLive.isNotEmpty() ||
            sections.today.isNotEmpty()
    val status =
        when {
            state.loading -> SportsHubItem.Loading
            hasGames -> null
            state.error != null -> SportsHubItem.LoadError
            else -> SportsHubItem.Empty
        }

    val hasTeams = sections.yourTeams.isNotEmpty()
    val offerTeams = state.teamsSupported && followsKnown && state.followedTeams.isEmpty()
    val showTeams = (hasTeams || offerTeams) && (status == null || status == SportsHubItem.Empty)
    val wide = widthDp >= SPORTS_HUB_WIDE_MIN_DP * scale && (showTeams || sections.upNext.isNotEmpty())

    val teams =
        buildList<SportsHubItem> {
            if (!showTeams) return@buildList
            add(SportsHubItem.Title(SportsHubSection.YOUR_TEAMS))
            when {
                !hasTeams -> add(SportsHubItem.FollowTeams)
                wide -> sections.yourTeams.mapTo(this) { SportsHubItem.Team(it) }
                else -> add(SportsHubItem.TeamRow(sections.yourTeams))
            }
        }
    val upNext =
        buildList<SportsHubItem> {
            if (sections.upNext.isEmpty()) return@buildList
            add(SportsHubItem.Title(SportsHubSection.UP_NEXT))
            val shown = if (wide || upNextUnfolded) sections.upNext else sections.upNext.take(SPORTS_HUB_UP_NEXT_FOLDED)
            shown.mapTo(this) { SportsHubItem.UpNext(it) }
            if (shown.size < sections.upNext.size) add(SportsHubItem.MoreUpNext(sections.upNext.size - shown.size))
        }

    val mainWidth = widthDp - 2 * GUTTER_DP - if (wide) SPORTS_HUB_RAIL_DP + GUTTER_DP else 0f
    val columns = ((mainWidth + TILE_GAP_DP) / (TILE_MIN_DP * scale + TILE_GAP_DP)).toInt().coerceIn(1, TILE_COLUMNS_MAX)
    val main =
        buildList<SportsHubItem> {
            add(SportsHubItem.Header)
            status?.let(::add)
            sections.featured?.let { add(SportsHubItem.Featured(it)) }
            if (!wide) {
                addAll(teams)
                addAll(upNext)
            }
            if (sections.alsoLive.isNotEmpty()) {
                add(SportsHubItem.Title(SportsHubSection.ALSO_LIVE))
                sections.alsoLive.mapTo(this) { SportsHubItem.AlsoLive(it) }
            }
            if (sections.today.isNotEmpty()) {
                add(SportsHubItem.Title(SportsHubSection.TODAY))
                sections.today.chunked(columns).mapTo(this) { SportsHubItem.TodayRow(it) }
            }
        }
    return SportsHubLayout(
        rail = if (wide) teams + upNext else emptyList(),
        main = main,
        todayColumns = columns,
        broad = mainWidth >= BROAD_MIN_DP * scale,
        roomy = mainWidth >= ROOMY_MIN_DP * scale,
        tight = mainWidth < CHANNELS_COLUMN_MIN_DP * scale,
    )
}

/** How reading a game's channels went. */
internal sealed interface SportsChannelLoad {
    data object Loading : SportsChannelLoad

    data object Failed : SportsChannelLoad

    /** The game's [channels] in the order they are tried. */
    data class Ready(
        val channels: List<DetailChannelDto>,
    ) : SportsChannelLoad
}

/** One channel button of the featured game. */
internal sealed interface SportsWatchSlot {
    data class Channel(
        val channel: DetailChannelDto,
    ) : SportsWatchSlot

    /** Leads to the full list of [count] channels. */
    data class All(
        val count: Int,
    ) : SportsWatchSlot

    /** Holds the place of a button while the channels load, so that nothing moves under a finger. */
    data object Pending : SportsWatchSlot
}

private const val WATCH_SLOTS = 3

/**
 * The featured game's channel buttons: up to three channels, or the first two and "all" when there
 * are more. [channelCount] is the schedule's own count, which stands in until the channels are read
 * and leads to the game's detail when they cannot be.
 */
internal fun sportsWatchSlots(
    load: SportsChannelLoad,
    channelCount: Int,
): List<SportsWatchSlot> =
    when (load) {
        SportsChannelLoad.Loading -> List(channelCount.coerceIn(0, WATCH_SLOTS)) { SportsWatchSlot.Pending }
        SportsChannelLoad.Failed -> if (channelCount > 0) listOf(SportsWatchSlot.All(channelCount)) else emptyList()
        is SportsChannelLoad.Ready ->
            if (load.channels.size <= WATCH_SLOTS) {
                load.channels.map { SportsWatchSlot.Channel(it) }
            } else {
                load.channels.take(WATCH_SLOTS - 1).map { SportsWatchSlot.Channel(it) } +
                    SportsWatchSlot.All(load.channels.size)
            }
    }

/** A followed team's own side of its game, and the other one. */
internal data class SportsFollowedSide(
    val own: ScheduleTeamDto,
    val opponent: ScheduleTeamDto,
    val isHome: Boolean,
)

/** Finds [tile]'s team in its game by id, else by name; null for a game without two teams. */
internal fun sportsFollowedSide(tile: FollowedTeamTile): SportsFollowedSide? {
    val home = tile.game?.home ?: return null
    val away = tile.game?.away ?: return null
    val ids = setOfNotNull(tile.team?.id, tile.follow.teamKey).map { it.trim() }.filter { it.isNotEmpty() }
    val names =
        listOfNotNull(tile.team?.name, tile.team?.abbr, tile.follow.normalizedKey)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    fun byId(team: ScheduleTeamDto) = team.espnId?.trim() in ids

    fun byName(team: ScheduleTeamDto) = team.name.trim().lowercase() in names || team.abbr.trim().lowercase() in names
    val homeIsOwn =
        when {
            byId(home) -> true
            byId(away) -> false
            byName(home) -> true
            byName(away) -> false
            else -> return null
        }
    return if (homeIsOwn) {
        SportsFollowedSide(own = home, opponent = away, isHome = true)
    } else {
        SportsFollowedSide(own = away, opponent = home, isHome = false)
    }
}

/** What a tap on a followed team opens. */
internal sealed interface SportsTeamTarget {
    data class Page(
        val league: String,
        val teamId: String,
    ) : SportsTeamTarget

    data class Game(
        val gameId: String,
    ) : SportsTeamTarget
}

/** Identifies a team of the catalogue across leagues. */
internal fun sportsCatalogueKey(
    league: String,
    teamId: String,
): String = "${league.trim().lowercase()}:${teamId.trim()}"

/**
 * Where [tile] leads: the team's page when [catalogue] (keys from [sportsCatalogueKey]) has the team,
 * otherwise its live or next game. Null when it has neither.
 */
internal fun sportsTeamTarget(
    tile: FollowedTeamTile,
    teamsSupported: Boolean,
    catalogue: Set<String>,
): SportsTeamTarget? {
    val team = tile.team
    if (teamsSupported && team != null) {
        val league = team.league.ifBlank { tile.follow.league }
        if (sportsCatalogueKey(league, team.id) in catalogue) return SportsTeamTarget.Page(league, team.id)
    }
    return tile.game?.let { SportsTeamTarget.Game(it.id) }
}
