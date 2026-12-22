// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Why a game is the featured one, in falling priority. */
enum class FeaturedReason {
    /** A followed team is playing now. */
    LIVE_FOLLOWED,

    /** Another game is in progress. */
    LIVE,

    /** The next game of a followed team. */
    NEXT_FOLLOWED,

    /** The next game of any team. */
    NEXT,
}

/** The hub's featured game. */
data class FeaturedGame(
    val game: ScheduleGameDto,
    val reason: FeaturedReason,
)

/**
 * One tile of "Your teams".
 *
 * [team] is null when neither the catalogue nor a game names the followed team, and [game] is null
 * when it has no live or upcoming game.
 */
data class FollowedTeamTile(
    val follow: FollowedTeam,
    val team: SportsTeamDto?,
    val game: ScheduleGameDto?,
    /** True when [game] is in progress rather than upcoming. */
    val isLive: Boolean = game != null && SportsContract.normalizeGameState(game.state) == SportsContract.STATE_IN,
) {
    /** Stable Compose list key. */
    val key: String get() = "team:${follow.league}:${follow.teamKey}"
}

/**
 * The hub's sections.
 *
 * A game is in at most one of [featured], [upNext], [alsoLive] and [today]. [yourTeams] holds teams,
 * not games, so a tile may point at a game one of the others shows.
 */
data class SportsHubSections(
    val featured: FeaturedGame? = null,
    val yourTeams: List<FollowedTeamTile> = emptyList(),
    val upNext: List<ScheduleGameDto> = emptyList(),
    val alsoLive: List<ScheduleGameDto> = emptyList(),
    val today: List<ScheduleGameDto> = emptyList(),
)

/**
 * Picks the hub's featured game: a live game of a followed team, else any live game, else the next
 * game of a followed team, else the next game. Null when nothing is live or upcoming.
 *
 * Live games rank by league [priority] and upcoming ones by start time. Both orders end on the game
 * id and neither looks at a score, so the pick holds across refreshes and gives nothing away while
 * scores are hidden. Use [SportsSpoiler.isScoreHidden] to say that its score is hidden.
 */
fun selectFeaturedGame(
    games: List<ScheduleGameDto>,
    nowMs: Long,
    priority: List<String> = SportsLeagues.DEFAULT_PRIORITY,
): FeaturedGame? {
    val live = games.filter { isInProgress(it, nowMs) }.sortedWith(liveOrder(priority))
    val next = games.filter { isUpcoming(it, nowMs) }.sortedWith(startOrder(priority))
    live.firstOrNull { it.followed }?.let { return FeaturedGame(it, FeaturedReason.LIVE_FOLLOWED) }
    live.firstOrNull()?.let { return FeaturedGame(it, FeaturedReason.LIVE) }
    next.firstOrNull { it.followed }?.let { return FeaturedGame(it, FeaturedReason.NEXT_FOLLOWED) }
    return next.firstOrNull()?.let { FeaturedGame(it, FeaturedReason.NEXT) }
}

/**
 * Sorts [games] into the hub's sections.
 *
 * - "Your teams": one tile per entry of [followedTeams], live teams first, then by next game.
 * - "Up next": the upcoming games of followed teams, except the featured one.
 * - "Also live": every live game, except the featured one.
 * - "Today": the upcoming games and finals of the local day [today] (`yyyy-MM-dd`) that no section
 *   above shows, upcoming first, each by start time. Postponed and canceled games are left out.
 *
 * [teams] is the team catalogue; it names a followed team that has no game in [games].
 */
fun buildSportsHubSections(
    games: List<ScheduleGameDto>,
    followedTeams: List<FollowedTeam>,
    nowMs: Long,
    today: String,
    teams: List<SportsTeamDto> = emptyList(),
    priority: List<String> = SportsLeagues.DEFAULT_PRIORITY,
): SportsHubSections {
    val featured = selectFeaturedGame(games = games, nowMs = nowMs, priority = priority)
    val byStart = startOrder(priority)
    val shown = HashSet<String>()
    featured?.let { shown += it.game.id }

    val upNext =
        games
            .filter { it.followed && isUpcoming(it, nowMs) && it.id !in shown }
            .sortedWith(byStart)
    upNext.mapTo(shown) { it.id }

    val alsoLive = games.filter { isInProgress(it, nowMs) && it.id !in shown }.sortedWith(liveOrder(priority))
    alsoLive.mapTo(shown) { it.id }

    return SportsHubSections(
        featured = featured,
        yourTeams = followedTeamTiles(games, followedTeams, teams, nowMs, priority),
        upNext = upNext,
        alsoLive = alsoLive,
        today =
            games
                .filter { it.day == today && it.id !in shown && !isCalledOff(it) }
                .sortedWith(sportsDayOrder(nowMs).then(byStart)),
    )
}

private fun followedTeamTiles(
    games: List<ScheduleGameDto>,
    followedTeams: List<FollowedTeam>,
    teams: List<SportsTeamDto>,
    nowMs: Long,
    priority: List<String>,
): List<FollowedTeamTile> =
    followedTeams
        .map { follow ->
            val own = listOf(follow)
            val ownGames = games.filter { gameIsFollowed(it, own) }
            val nextGame = liveAndUpcomingGames(ownGames, nowMs, priority).firstOrNull()
            FollowedTeamTile(
                follow = follow,
                team =
                    teams.firstOrNull { it.followIn(own) != null }
                        ?: ownGames.firstNotNullOfOrNull { game ->
                            listOfNotNull(game.away, game.home)
                                .firstOrNull { teamMatchesFollow(it, game.league, own) }
                                ?.toSportsTeam(follow)
                        },
                game = nextGame,
                isLive = nextGame != null && isInProgress(nextGame, nowMs),
            )
        }
        // The same team can be followed twice, once by id and once by name.
        .distinctBy { tile -> tile.team?.let { "${tile.follow.league.lowercase()}:${it.id}" } ?: tile.key }
        .sortedWith(
            compareByDescending<FollowedTeamTile> { it.isLive }
                .thenBy { it.game == null }
                .thenBy { tile -> tile.game?.let(::scheduleStartMs) ?: Long.MAX_VALUE }
                .thenBy { SportsLeagues.rankOf(it.follow.league, priority) }
                .thenBy { it.team?.name.orEmpty() }
                .thenBy { it.key },
        )

/** The games of [games] that are live or still to come, live first and then by start time. */
internal fun liveAndUpcomingGames(
    games: List<ScheduleGameDto>,
    nowMs: Long,
    priority: List<String> = SportsLeagues.DEFAULT_PRIORITY,
): List<ScheduleGameDto> =
    games
        .filter { isInProgress(it, nowMs) || isUpcoming(it, nowMs) }
        .sortedWith(compareByDescending<ScheduleGameDto> { isInProgress(it, nowMs) }.then(startOrder(priority)))

/** The local day of [nowMs] in [timeZoneId], in the `yyyy-MM-dd` form of [ScheduleGameDto.day]. */
internal fun localDayOf(
    nowMs: Long,
    timeZoneId: String,
): String {
    val calendar = Calendar.getInstance(TimeZone.getTimeZone(timeZoneId), Locale.ROOT)
    calendar.timeInMillis = nowMs
    return String.format(
        Locale.ROOT,
        "%04d-%02d-%02d",
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH) + 1,
        calendar.get(Calendar.DAY_OF_MONTH),
    )
}

/**
 * True when [game] is being played at [nowMs]: ESPN reports it in progress, or an untracked game
 * (`STATE_UNKNOWN`) has reached its start and is on air. `pre` and `post` games stay excluded even
 * when `onNow` (pre-game shows and replays).
 */
internal fun isInProgress(
    game: ScheduleGameDto,
    nowMs: Long,
): Boolean =
    when (SportsContract.normalizeGameState(game.state)) {
        SportsContract.STATE_IN -> true
        SportsContract.STATE_UNKNOWN -> game.onNow && scheduleStartMs(game) <= nowMs
        else -> false
    }

/**
 * True when [game] has not been played yet. `pre` and `delayed` games stop counting once [game]'s
 * `endUtc` has passed; an untracked game (`STATE_UNKNOWN`) is upcoming until its start time.
 */
private fun isUpcoming(
    game: ScheduleGameDto,
    nowMs: Long,
): Boolean =
    when (SportsContract.normalizeGameState(game.state)) {
        SportsContract.STATE_PRE, SportsContract.STATE_DELAYED -> !hasEnded(game, nowMs)
        SportsContract.STATE_UNKNOWN -> scheduleStartMs(game) > nowMs
        else -> false
    }

/** True when [game] carries an `endUtc` at or before [nowMs]. */
internal fun hasEnded(
    game: ScheduleGameDto,
    nowMs: Long,
): Boolean = (game.endUtc?.let(::parseGuideInstantMs) ?: Long.MAX_VALUE) <= nowMs

private fun isCalledOff(game: ScheduleGameDto): Boolean =
    when (SportsContract.normalizeGameState(game.state)) {
        SportsContract.STATE_POSTPONED, SportsContract.STATE_CANCELED -> true
        else -> false
    }

private fun liveOrder(priority: List<String>): Comparator<ScheduleGameDto> =
    compareBy<ScheduleGameDto> { SportsLeagues.rankOf(it.league, priority) }
        .thenBy { scheduleStartMs(it) }
        .thenBy { it.id }

private fun startOrder(priority: List<String>): Comparator<ScheduleGameDto> =
    compareBy<ScheduleGameDto> { scheduleStartMs(it) }
        .thenBy { SportsLeagues.rankOf(it.league, priority) }
        .thenBy { it.id }

private fun ScheduleTeamDto.toSportsTeam(follow: FollowedTeam): SportsTeamDto =
    SportsTeamDto(
        id = espnId?.takeIf { it.isNotBlank() } ?: follow.teamKey,
        league = follow.league,
        name = name,
        shortName = shortName.orEmpty(),
        abbr = abbr,
        logo = logo,
        logoLarge = logoLarge,
        logoDark = logoDark,
        color = color,
        altColor = altColor,
        followed = true,
    )
