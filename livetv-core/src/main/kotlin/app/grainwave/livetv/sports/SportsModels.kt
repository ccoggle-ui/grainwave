// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsScheduleResponse
import app.grainwave.livetv.guide.parseGuideInstantMs

/**
 * How often the live scores are re-read while a sports screen is visible.
 *
 * The gateway serves `/sports/live` demand-driven from the ESPN cache it already refreshes, so a
 * one-minute cadence costs nothing when nothing is live and keeps a live game's clock and score
 * within a minute of the source.
 */
const val SPORTS_LIVE_POLL_INTERVAL_MS: Long = 60_000L

/**
 * How often the whole schedule is re-read while a sports screen is visible.
 *
 * The schedule only changes when ESPN publishes or reschedules a game, and the gateway caches the
 * payload per backend and followed-team set, so ten minutes of re-reads costs one dictionary hit
 * between changes.
 */
const val SPORTS_SCHEDULE_POLL_INTERVAL_MS: Long = 10L * 60_000L

/**
 * A team the caller follows, as `GET /me/follows` stores it.
 *
 * [teamKey] is the gateway's own key: the ESPN team id when it has one, otherwise the team name
 * with its separators folded to spaces (`"utah-jazz"` for the Utah Jazz).
 */
data class FollowedTeam(
    val league: String,
    val teamKey: String,
) {
    /** [teamKey] folded to the shape a team name or abbreviation takes, for matching. */
    val normalizedKey: String get() = normalizeFollowKey(teamKey)
}

/** Folds a follow key or a team name/abbreviation to a comparable form. */
internal fun normalizeFollowKey(raw: String): String =
    raw.trim().lowercase().replace('-', ' ').replace('_', ' ').replace('.', ' ').trim()

/**
 * The league priority the hub orders its rows by.
 *
 * The gateway applies the same list (`GRAINWAVE_SPORTS_PRIORITY_LEAGUES`, default `nfl,nba,
 * college-football,mens-college-basketball`) when it serializes `/sports/schedule`. The client
 * re-applies it because the hub builds one row per league out of the flat game list, and a row
 * order must not depend on the order the payload happened to arrive in.
 */
object SportsLeagues {
    /** The gateway's default priority leagues, most important first. */
    val DEFAULT_PRIORITY: List<String> =
        listOf("nfl", "nba", "college-football", "mens-college-basketball")

    /** Position of [league] in [priority]; every league outside the list ties after it. */
    fun rankOf(
        league: String,
        priority: List<String> = DEFAULT_PRIORITY,
    ): Int {
        val id = league.trim().lowercase()
        val index = priority.indexOfFirst { it.equals(id, ignoreCase = true) }
        return if (index >= 0) index else priority.size
    }
}

/** Stable row ids the hub's rows carry, so a screen can restore focus and scroll position. */
object SportsRowIds {
    /** Every game that is in progress right now, whatever its league. */
    const val LIVE: String = "live"

    /** Every game involving a followed team. */
    const val YOUR_TEAMS: String = "your-teams"

    /** The row of one league. */
    fun league(leagueId: String): String = "league:$leagueId"
}

/** Why the last sports call produced no usable data. */
sealed interface SportsError {
    /** The gateway or the network failed; whatever schedule was loaded is still served. */
    data class Unavailable(
        val status: Int? = null,
        val code: String? = null,
    ) : SportsError

    /** `403 livetv_not_enabled`: Live TV is switched off for this account. */
    data object NotEnabled : SportsError

    /** No Silo access token is available, so the gateway cannot be asked. */
    data object AuthenticationRequired : SportsError

    /** No gateway base URL is known yet. */
    data object NoGateway : SportsError

    /** `503 sports_not_ready`: the gateway has not built its game index yet. */
    data object NotReady : SportsError
}

/**
 * The single v2 schedule the repository holds in memory.
 *
 * [Stale] keeps the last good [schedule] and records when the failures started, so a hub can draw
 * the slate it already has and say how old it is instead of blanking the screen. [Error] is the
 * first load failing with nothing to fall back on.
 */
sealed interface SportsScheduleState {
    /** The first load has not completed yet. */
    data object Loading : SportsScheduleState

    /** The latest schedule (and live merge) is current. */
    data class Ready(
        val schedule: SportsScheduleResponse,
        val fetchedAtMs: Long,
    ) : SportsScheduleState

    /** A refresh failed (`503 sports_not_ready`, `5xx`, or a network error) while [schedule] is kept. */
    data class Stale(
        val schedule: SportsScheduleResponse,
        val staleSinceMs: Long,
        val lastSuccessMs: Long,
        val error: SportsError? = null,
    ) : SportsScheduleState

    /** The first load failed and there is no cached schedule to fall back on. */
    data class Error(
        val error: SportsError,
    ) : SportsScheduleState

    /** The schedule when [Ready] or [Stale], or null otherwise. */
    val scheduleOrNull: SportsScheduleResponse?
        get() =
            when (this) {
                is Ready -> schedule
                is Stale -> schedule
                else -> null
            }

    /** Epoch millis when the current stale window began, or null when not stale. */
    val staleSinceOrNull: Long?
        get() = (this as? Stale)?.staleSinceMs

    /** The error behind [Error] or [Stale], or null while the data is current. */
    val errorOrNull: SportsError?
        get() =
            when (this) {
                is Error -> error
                is Stale -> error
                else -> null
            }
}

/** Outcome of toggling a followed team through `/me/follows`. */
sealed interface FollowToggleOutcome {
    /** The gateway accepted the write; [teams] is the list it now holds. */
    data class Updated(
        val teamKey: String,
        val following: Boolean,
        val teams: List<FollowedTeam>,
    ) : FollowToggleOutcome

    /** The write failed (offline, `403`, or a rejected team key); the previous follows stay. */
    data object Failed : FollowToggleOutcome
}

/** A league as the hub's filter chips show it. */
data class SportsLeagueOption(
    val id: String,
    val name: String,
)

/** What a hub row holds. */
enum class SportsHubRowKind {
    /** Games in progress right now, whatever the league. */
    LIVE,

    /** Games involving a followed team. */
    YOUR_TEAMS,

    /** One league's games. */
    LEAGUE,
}

/**
 * One row of the sports hub.
 *
 * [games] is already in display order (live first, then followed, then by start time), so a screen
 * only has to render it. [league] is the league id for [SportsHubRowKind.LEAGUE] rows and null for
 * the two cross-cutting rows.
 */
data class SportsHubRow(
    val id: String,
    val kind: SportsHubRowKind,
    val label: String,
    val league: String? = null,
    val games: List<ScheduleGameDto> = emptyList(),
) {
    /** Stable Compose list key. */
    val key: String get() = "row:$id"

    /** Number of games in the row. */
    val totalCount: Int get() = games.size
}

/** UI state of the sports hub. */
data class SportsHubUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val hideScores: Boolean = true,
    val rows: List<SportsHubRow> = emptyList(),
    val leagues: List<SportsLeagueOption> = emptyList(),
    val followedTeams: List<FollowedTeam> = emptyList(),
    val selectedLeague: String? = null,
    val error: SportsError? = null,
    val staleSinceMs: Long? = null,
    val enrichment: String = SportsContract.UNKNOWN,
    val espnAsOfUtc: String? = null,
    /** The featured game, team tiles and game sections; see [buildSportsHubSections]. */
    val sections: SportsHubSections = SportsHubSections(),
    /** True when the gateway serves the team browser and the team pages. */
    val teamsSupported: Boolean = false,
) {
    /** The row with [rowId], or null after a refresh dropped it. */
    fun row(rowId: String): SportsHubRow? = rows.firstOrNull { it.id == rowId }

    /** True when the schedule loaded but nothing matches the current filter. */
    val isEmptyAfterFilter: Boolean get() = rows.isEmpty()
}

/** One-shot events the hub emits for the screen to act on. */
sealed interface SportsHubEvent {
    /** Start [gameId] on [channelId] (a `backend:id` detail channel id). */
    data class Tune(
        val gameId: String,
        val channelId: String,
        val channelName: String,
        val streamId: Int,
    ) : SportsHubEvent

    /** The channel the tune started on failed retryably; offer the next one. */
    data class OfferNextChannel(
        val gameId: String,
        val channelId: String,
        val channelName: String,
        val streamId: Int,
    ) : SportsHubEvent

    /** Every channel carrying the game has now failed retryably. */
    data class ChannelsExhausted(
        val gameId: String,
    ) : SportsHubEvent

    /** The game detail carries no channel this app can play. */
    data class NoChannelsAvailable(
        val gameId: String,
    ) : SportsHubEvent

    /** A manual refresh failed; any already-loaded rows stay on screen. */
    data class RefreshFailed(
        val error: SportsError?,
    ) : SportsHubEvent

    /** A follow write landed. */
    data class FollowUpdated(
        val teamKey: String,
        val following: Boolean,
    ) : SportsHubEvent

    /** A follow write failed; the previous follows stay. */
    data object FollowFailed : SportsHubEvent
}

/**
 * Whether [team] is one of [followed] in [league].
 *
 * The match follows the gateway's own rule: the ESPN team id when both sides have one, otherwise
 * the team name or abbreviation folded to the same shape as the stored key.
 */
internal fun teamMatchesFollow(
    team: ScheduleTeamDto?,
    league: String,
    followed: List<FollowedTeam>,
): Boolean {
    if (team == null) return false
    val espnId = team.espnId?.trim()?.takeIf { it.isNotEmpty() }
    val name = normalizeFollowKey(team.name)
    val abbr = normalizeFollowKey(team.abbr)
    return followed.any { candidate ->
        candidate.league.equals(league, ignoreCase = true) &&
            (
                (espnId != null && espnId == candidate.teamKey.trim()) ||
                    (name.isNotEmpty() && name == candidate.normalizedKey) ||
                    (abbr.isNotEmpty() && abbr == candidate.normalizedKey)
            )
    }
}

/** True when either side of [game] is one of [followed]. */
internal fun gameIsFollowed(
    game: ScheduleGameDto,
    followed: List<FollowedTeam>,
): Boolean =
    followed.isNotEmpty() &&
        (teamMatchesFollow(game.away, game.league, followed) ||
            teamMatchesFollow(game.home, game.league, followed))

/**
 * The key `/me/follows` stores for [team]: the ESPN id when there is one, otherwise the team name
 * with its separators folded (`"New York Knicks"` becomes `"new-york-knicks"`, which the gateway
 * reads back as the same name).
 */
fun followKeyFor(team: ScheduleTeamDto?): String? {
    if (team == null) return null
    val espnId = team.espnId?.trim()?.takeIf { it.isNotEmpty() }
    if (espnId != null) return espnId
    val name = team.name.trim()
    if (name.isEmpty()) return null
    return name.lowercase().replace(' ', '-')
}

/** The epoch milliseconds of a schedule timestamp, or [Long.MAX_VALUE] when it cannot be read. */
internal fun scheduleStartMs(game: ScheduleGameDto): Long =
    parseGuideInstantMs(game.startUtc) ?: Long.MAX_VALUE

/** True when [game] is in progress right now. */
internal fun isLiveGame(game: ScheduleGameDto): Boolean =
    game.onNow || SportsContract.normalizeGameState(game.state) == SportsContract.STATE_IN
