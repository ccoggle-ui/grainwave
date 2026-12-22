// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.FollowsResponse
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.GameEnrichmentResponse
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayProblemCodes
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.LiveGameStateDto
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsCalendarResponse
import app.grainwave.livetv.api.SportsLiveResponse
import app.grainwave.livetv.api.SportsScheduleResponse
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.filterSportsChannels
import app.grainwave.livetv.hidden.resolveGatewayGroupIds
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.SourceId
import java.util.TimeZone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The v2 sports calls and state the sports screens read.
 *
 * A one-purpose view of [SportsRepository] rather than the repository itself, so the hub and the
 * game detail ViewModels are constructible in a JVM test without Ktor, a Silo session or a gateway.
 */
interface SportsSource {
    /** The single schedule held in memory, with the live scores merged into it. */
    val scheduleState: StateFlow<SportsScheduleState>

    /** The caller's followed teams as `/me/follows` holds them. */
    val followedTeams: StateFlow<List<FollowedTeam>>

    /** False until `/me/follows` has answered; until then an empty [followedTeams] means "not known". */
    val followsLoaded: StateFlow<Boolean>

    /** True while the gateway advertises the team catalogue and the team pages. */
    val teamsSupported: Flow<Boolean>

    /** The single team catalogue held in memory; only meaningful while [teamsSupported] is true. */
    val teamsState: StateFlow<SportsTeamsState>

    /** The device's IANA time zone id, which the gateway needs to group games by local day. */
    fun deviceTimeZone(): String

    /** Reads `/me/follows` once when a sports screen opens. */
    suspend fun onScreenOpened()

    /** Reads `/me/follows` if the last read is older than the refresh interval. */
    suspend fun refreshFollowsIfDue()

    /** Revalidates `/sports/schedule`; [force] drops the cached validator first. */
    suspend fun refreshSchedule(force: Boolean = false): GatewayResult<SportsScheduleResponse>

    /** Revalidates `/sports/live` and merges the deltas into the cached schedule. */
    suspend fun refreshLive(force: Boolean = false): GatewayResult<SportsLiveResponse>

    /** Reads channel-first game detail from `/sports/games/{id}`. */
    suspend fun gameDetail(gameId: String): GatewayResult<GameDetailResponse>

    /** Reads the ESPN injuries and odds blocks from `/sports/games/{id}/enrichment`. */
    suspend fun gameEnrichment(gameId: String): GatewayResult<GameEnrichmentResponse>

    /** Reads the per-day game counts from `/sports/calendar` between [from] and [to]. */
    suspend fun refreshCalendar(
        from: String,
        to: String,
    ): GatewayResult<SportsCalendarResponse>

    /** Revalidates `/sports/teams`; does nothing on a gateway without the team catalogue. */
    suspend fun refreshTeams(force: Boolean = false)

    /** Reads one team's page from `/sports/teams/{league}/{teamId}`; never [TeamPageLoadState.Loading]. */
    suspend fun teamPage(
        league: String,
        teamId: String,
    ): TeamPageLoadState

    /** Follows or unfollows [teamKey] in [league] through `/me/follows`. */
    suspend fun toggleFollow(
        league: String,
        teamKey: String,
    ): FollowToggleOutcome
}

/**
 * Single-copy repository for the v2 sports endpoints: `/sports/schedule`, `/sports/live`,
 * `/sports/games/{id}`, `/sports/games/{id}/enrichment`, `/sports/calendar`, `/sports/teams`,
 * `/sports/teams/{league}/{teamId}` and `/me/follows`.
 *
 * One in-memory [SportsScheduleResponse] is held inside [scheduleState]; `/sports/live` deltas are
 * merged into it by game id, so only the games that changed are rebuilt and the hub never draws two
 * payloads that disagree. Nothing is cached to disk: the gateway already caches the schedule for
 * 30 s per backend and followed-team set, and the payload is one HTTP round trip.
 *
 * Follows are re-read only when a screen opens, after a follow write, and every
 * [USER_PREFS_REFRESH_INTERVAL_MS] — never after every schedule `200`.
 *
 * Every entry point serialises on one [Mutex] and resets the cached state when the Silo session
 * changes, so a second account never sees the first account's slate.
 */
class SportsRepository(
    private val api: LiveTvApi,
    private val sessionProvider: SiloSessionProvider,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val tzProvider: () -> String = { TimeZone.getDefault().id },
    private val hiddenChannels: HiddenChannels? = null,
    private val dao: LiveCacheDao? = null,
    private val gatewayScopeProvider: (suspend () -> String)? = null,
    private val availabilityHolder: LiveTvAvailabilityHolder? = null,
) : SportsSource {
    /** Feature names advertised by the active Live TV gateway, or empty when unavailable. */
    val gatewayFeatures: StateFlow<Set<String>> =
        availabilityHolder?.features ?: EMPTY_FEATURES
    private val mutex = Mutex()

    private var sessionKey: String? = null
    private var scheduleEtag: String? = null
    private var liveEtag: String? = null
    private var followsEtag: String? = null
    private var teamsEtag: String? = null
    private var lastTeamPage: CachedTeamPage? = null
    private var lastFollowsFetchMs: Long? = null
    private var lastSuccessMs: Long? = null
    private var scheduleFailure: SportsError? = null
    private var liveFailure: SportsError? = null

    private val _scheduleState = MutableStateFlow<SportsScheduleState>(SportsScheduleState.Loading)
    override val scheduleState: StateFlow<SportsScheduleState> = _scheduleState.asStateFlow()

    private val _followedTeams = MutableStateFlow<List<FollowedTeam>>(emptyList())
    override val followedTeams: StateFlow<List<FollowedTeam>> = _followedTeams.asStateFlow()

    private val _followsLoaded = MutableStateFlow(false)
    override val followsLoaded: StateFlow<Boolean> = _followsLoaded.asStateFlow()

    override val teamsSupported: Flow<Boolean> =
        gatewayFeatures.map { GatewayFeatureNames.SPORTS_TEAMS in it }.distinctUntilChanged()

    private val _teamsState = MutableStateFlow<SportsTeamsState>(SportsTeamsState.Loading)
    override val teamsState: StateFlow<SportsTeamsState> = _teamsState.asStateFlow()

    override fun deviceTimeZone(): String = tzProvider()

    override suspend fun onScreenOpened() {
        mutex.withLock {
            resetIfSessionChangedLocked()
            refreshFollowsLocked(force = true)
        }
    }

    override suspend fun refreshFollowsIfDue() {
        mutex.withLock {
            resetIfSessionChangedLocked()
            refreshFollowsLocked(force = false)
        }
    }

    override suspend fun refreshSchedule(force: Boolean): GatewayResult<SportsScheduleResponse> =
        mutex.withLock {
            resetIfSessionChangedLocked()
            val previous = _scheduleState.value.scheduleOrNull
            val etag = if (force || previous == null) null else scheduleEtag
            val result = api.sportsSchedule(days = DEFAULT_SCHEDULE_DAYS, tz = deviceTimeZone(), ifNoneMatch = etag)
            when (result) {
                is GatewayResult.Success -> {
                    scheduleEtag = result.etagOrToken()
                    scheduleFailure = null
                    // The gateway marks followed games itself; once this client has the caller's
                    // follow list, that list is the newer truth (a follow write updates it here
                    // first) so the payload is re-stamped before it is published.
                    val schedule =
                        if (_followsLoaded.value) result.data.withAppliedFollows(_followedTeams.value) else result.data
                    emitReadyLocked(schedule)
                }

                GatewayResult.NotModified -> previous?.let { emitReadyLocked(it) }

                else -> recordScheduleFailureLocked(result.toSportsErrorOrNull())
            }
            result
        }

    override suspend fun refreshLive(force: Boolean): GatewayResult<SportsLiveResponse> =
        mutex.withLock {
            resetIfSessionChangedLocked()
            val previous = _scheduleState.value.scheduleOrNull
            val etag = if (force || previous == null) null else liveEtag
            val result = api.sportsLive(tz = deviceTimeZone(), ifNoneMatch = etag)
            when (result) {
                is GatewayResult.Success -> {
                    liveEtag = result.etagOrToken()
                    liveFailure = null
                    // Without a loaded schedule there is nothing to merge into; the next schedule
                    // refresh carries the scores anyway.
                    if (previous != null) {
                        emitReadyLocked(mergeLiveIntoSchedule(previous, result.data))
                    }
                }

                GatewayResult.NotModified -> previous?.let { emitReadyLocked(it) }

                else ->
                    if (previous != null) {
                        recordLiveFailureLocked(result.toSportsErrorOrNull())
                    }
            }
            result
        }

    override suspend fun gameDetail(gameId: String): GatewayResult<GameDetailResponse> {
        val result = api.sportsGame(gameId = gameId, tz = deviceTimeZone())
        val success = result as? GatewayResult.Success ?: return result
        val visibleChannels = withoutHidden(success.data.channels) { it.id }
        if (visibleChannels.size == success.data.channels.size) return result
        return success.copy(data = success.data.copy(channels = visibleChannels))
    }

    /** Drops the channels the viewer has hidden, directly or through their group. */
    private suspend fun <T> withoutHidden(
        channels: List<T>,
        channelId: (T) -> String,
    ): List<T> {
        val hiddenSource = hiddenChannels ?: return channels
        val hidden = hiddenSource.currentSnapshot()
        if (hidden.isEmptyForSource(SourceId.GATEWAY.value) || channels.isEmpty()) return channels
        val groupIds = resolveGatewayGroupIds(
            channelIds = channels.mapNotNull { SportsPlaybackHelper.streamChannelId(channelId(it)) },
            hidden = hidden,
            dao = dao,
            gatewayScopeProvider = gatewayScopeProvider,
        )
        return filterSportsChannels(channels, hidden, groupIds, channelId)
    }

    override suspend fun gameEnrichment(gameId: String): GatewayResult<GameEnrichmentResponse> =
        api.sportsGameEnrichment(gameId = gameId)

    override suspend fun refreshCalendar(
        from: String,
        to: String,
    ): GatewayResult<SportsCalendarResponse> = api.sportsCalendar(from = from, to = to, tz = deviceTimeZone())

    override suspend fun refreshTeams(force: Boolean) {
        if (!hasTeamsFeature()) return
        mutex.withLock {
            resetIfSessionChangedLocked()
            val previous = _teamsState.value as? SportsTeamsState.Ready
            if (previous == null) _teamsState.value = SportsTeamsState.Loading
            val etag = if (force || previous == null) null else teamsEtag
            when (val result = api.sportsTeams(ifNoneMatch = etag)) {
                is GatewayResult.Success -> {
                    teamsEtag = result.etag
                    _teamsState.value = SportsTeamsState.Ready(result.data.toTeamLeagues())
                }

                GatewayResult.NotModified -> previous?.let { _teamsState.value = it.copy(error = null) }

                else -> {
                    val error = result.toSportsErrorOrNull() ?: SportsError.Unavailable()
                    _teamsState.value = previous?.copy(error = error) ?: SportsTeamsState.Error(error)
                }
            }
        }
    }

    override suspend fun teamPage(
        league: String,
        teamId: String,
    ): TeamPageLoadState {
        if (!hasTeamsFeature()) return TeamPageLoadState.Unsupported
        val key = TeamPageKey(league = league, teamId = teamId, tz = deviceTimeZone())
        // The request itself runs outside the lock, so a slow page never holds up a follow write.
        val (session, cached) =
            mutex.withLock {
                resetIfSessionChangedLocked()
                sessionKey to lastTeamPage?.takeIf { it.key == key }
            }
        val result =
            api.sportsTeam(league = league, teamId = teamId, tz = key.tz, ifNoneMatch = cached?.etag)
        val page =
            when (result) {
                is GatewayResult.Success ->
                    result.data.toTeamPage(league = league, teamId = teamId).also { loaded ->
                        mutex.withLock {
                            if (sessionKey == session) {
                                lastTeamPage = result.etag?.let { CachedTeamPage(key = key, etag = it, page = loaded) }
                            }
                        }
                    }

                GatewayResult.NotModified -> cached?.page
                else -> null
            } ?: return TeamPageLoadState.Error(result.toSportsErrorOrNull() ?: SportsError.Unavailable())
        return TeamPageLoadState.Ready(page.copy(channels = withoutHidden(page.channels) { it.id }))
    }

    private fun hasTeamsFeature(): Boolean = GatewayFeatureNames.SPORTS_TEAMS in gatewayFeatures.value

    override suspend fun toggleFollow(
        league: String,
        teamKey: String,
    ): FollowToggleOutcome = mutex.withLock {
        resetIfSessionChangedLocked()
        val key = teamKey.trim()
        val leagueId = league.trim()
        if (key.isEmpty() || leagueId.isEmpty()) return@withLock FollowToggleOutcome.Failed
        // The direction of a toggle comes from the current list, so an unread list is read first:
        // guessing "not followed" would follow a team the viewer meant to drop.
        if (!_followsLoaded.value) refreshFollowsLocked(force = true)
        if (!_followsLoaded.value) return@withLock FollowToggleOutcome.Failed

        val following =
            _followedTeams.value.any { it.league.equals(leagueId, ignoreCase = true) && it.teamKey == key }
        val result =
            if (following) {
                api.deleteFollow(teamKey = key, league = leagueId, ifMatch = followsEtag)
            } else {
                api.addFollow(teamKey = key, league = leagueId, ifMatch = followsEtag)
            }
        // `/me/follows` is optimistically concurrent: a stale If-Match is one unconditional retry,
        // the same rule ChannelRepository applies to the favorites mirror.
        val accepted =
            when (result) {
                is GatewayResult.Success -> result.data
                is GatewayResult.Problem ->
                    if (result.code == GatewayProblemCodes.PRECONDITION_FAILED) {
                        val retry =
                            if (following) {
                                api.deleteFollow(teamKey = key, league = leagueId)
                            } else {
                                api.addFollow(teamKey = key, league = leagueId)
                            }
                        (retry as? GatewayResult.Success<FollowsResponse>)?.data
                    } else {
                        null
                    }

                else -> null
            } ?: return@withLock FollowToggleOutcome.Failed

        followsEtag = accepted.etag.takeIf { it.isNotBlank() }
        lastFollowsFetchMs = clockMs()
        val teams = accepted.follows.map { FollowedTeam(league = it.league, teamKey = it.teamKey) }
        publishFollowsLocked(teams)
        FollowToggleOutcome.Updated(teamKey = key, following = !following, teams = teams)
    }

    /** The cached game for [gameId] (canonical id or alias), or null before the schedule loads. */
    fun findGame(gameId: String): ScheduleGameDto? =
        _scheduleState.value.scheduleOrNull?.games?.firstOrNull { it.id == gameId || gameId in it.aliases }

    private suspend fun refreshFollowsLocked(force: Boolean) {
        val last = lastFollowsFetchMs
        if (!force && last != null && clockMs() - last < USER_PREFS_REFRESH_INTERVAL_MS) return

        val etag = if (force) null else followsEtag
        when (val result = api.getFollows(ifNoneMatch = etag)) {
            is GatewayResult.Success -> {
                followsEtag =
                    result.data.etag.takeIf { it.isNotBlank() } ?: result.etag?.takeIf { it.isNotBlank() }
                lastFollowsFetchMs = clockMs()
                publishFollowsLocked(
                    result.data.follows.map { FollowedTeam(league = it.league, teamKey = it.teamKey) },
                )
                _followsLoaded.value = true
            }

            GatewayResult.NotModified -> {
                _followsLoaded.value = true
                lastFollowsFetchMs = clockMs()
            }

            else -> Unit
        }
    }

    /** Publishes [teams] and re-stamps the loaded schedule with them. */
    private fun publishFollowsLocked(teams: List<FollowedTeam>) {
        _followedTeams.value = teams
        val current = _scheduleState.value
        val schedule = current.scheduleOrNull ?: return
        val updated = schedule.withAppliedFollows(teams)
        if (updated === schedule) return
        _scheduleState.value =
            when (current) {
                is SportsScheduleState.Ready -> current.copy(schedule = updated)
                is SportsScheduleState.Stale -> current.copy(schedule = updated)
                else -> current
            }
    }

    private fun emitReadyLocked(schedule: SportsScheduleResponse) {
        val remaining = scheduleFailure ?: liveFailure
        if (remaining != null) {
            emitStaleLocked(schedule = schedule, error = remaining)
        } else {
            val now = clockMs()
            lastSuccessMs = now
            _scheduleState.value = SportsScheduleState.Ready(schedule = schedule, fetchedAtMs = now)
        }
    }

    private fun recordScheduleFailureLocked(error: SportsError?) {
        scheduleFailure = error
        val previous = _scheduleState.value.scheduleOrNull
        if (previous != null) {
            emitStaleLocked(schedule = previous, error = error)
        } else {
            _scheduleState.value = SportsScheduleState.Error(error ?: SportsError.Unavailable())
        }
    }

    private fun recordLiveFailureLocked(error: SportsError?) {
        liveFailure = error
        val previous = _scheduleState.value.scheduleOrNull ?: return
        emitStaleLocked(schedule = previous, error = error)
    }

    /**
     * Publishes [schedule] as stale, keeping the stale window and last good time of whatever the
     * current state already recorded so repeated failures do not keep resetting the age.
     */
    private fun emitStaleLocked(
        schedule: SportsScheduleResponse,
        error: SportsError?,
    ) {
        val current = _scheduleState.value
        val staleSince = current.staleSinceOrNull ?: clockMs()
        val lastGood =
            when (current) {
                is SportsScheduleState.Stale -> current.lastSuccessMs
                is SportsScheduleState.Ready -> current.fetchedAtMs
                else -> lastSuccessMs ?: staleSince
            }
        _scheduleState.value =
            SportsScheduleState.Stale(
                schedule = schedule,
                staleSinceMs = staleSince,
                lastSuccessMs = lastGood,
                error = error,
            )
    }

    /**
     * Drops every cached value when the active Silo session changes.
     *
     * The ETags are per caller, so reusing one across accounts would revalidate the previous
     * account's slate.
     */
    private suspend fun resetIfSessionChangedLocked() {
        val scope = currentScopeKey()
        if (scope == sessionKey) return
        sessionKey = scope
        scheduleEtag = null
        liveEtag = null
        followsEtag = null
        teamsEtag = null
        lastTeamPage = null
        _followsLoaded.value = false
        lastFollowsFetchMs = null
        lastSuccessMs = null
        scheduleFailure = null
        liveFailure = null
        _followedTeams.value = emptyList()
        _scheduleState.value = SportsScheduleState.Loading
        _teamsState.value = SportsTeamsState.Loading
    }

    private suspend fun currentScopeKey(): String =
        sessionProvider.sessionSignals.first()?.takeIf { it.isNotBlank() }
            ?: sessionProvider.currentServerUrl()?.let { "$SERVER_PREFIX$it" }
            ?: NO_SESSION_SCOPE

    private data class TeamPageKey(
        val league: String,
        val teamId: String,
        val tz: String,
    )

    /** The last team page as the gateway sent it, kept only to answer a `304`. */
    private data class CachedTeamPage(
        val key: TeamPageKey,
        val etag: String,
        val page: SportsTeamPage,
    )

    companion object {
        /** Days the hub asks the gateway for: today plus the coming week. */
        const val DEFAULT_SCHEDULE_DAYS: Int = 8

        /** How long a follows read is trusted before the next screen open re-reads it. */
        const val USER_PREFS_REFRESH_INTERVAL_MS: Long = 15L * 60L * 1000L

        private const val SERVER_PREFIX: String = "server:"
        private const val NO_SESSION_SCOPE: String = "no-session"

        private val EMPTY_FEATURES: StateFlow<Set<String>> = MutableStateFlow<Set<String>>(emptySet()).asStateFlow()
    }
}

/**
 * Merges [live] into [schedule] by matching game `id`, leaving every non-matching game untouched.
 *
 * The gateway sends only the games whose state or score changed, so this is the whole client-side
 * merge: no game is rebuilt from `LiveGameStateDto`, and a game the delta omits keeps the payload's
 * value.
 */
internal fun mergeLiveIntoSchedule(
    schedule: SportsScheduleResponse,
    live: SportsLiveResponse,
): SportsScheduleResponse {
    if (live.games.isEmpty()) {
        return if (live.now.isNotBlank() && live.now != schedule.now) {
            schedule.copy(now = live.now)
        } else {
            schedule
        }
    }
    val updatedGames = schedule.games.withLiveStates(live.games)
    val anyChanged = updatedGames !== schedule.games
    return if (!anyChanged && (live.now.isBlank() || live.now == schedule.now)) {
        schedule
    } else {
        schedule.copy(
            now = live.now.ifBlank { schedule.now },
            games = updatedGames,
        )
    }
}

/** Applies the live [updates] by game id, returning the same list when none of them matches. */
internal fun List<ScheduleGameDto>.withLiveStates(updates: List<LiveGameStateDto>): List<ScheduleGameDto> {
    val updatesById = updates.associateBy { it.id }
    var anyChanged = false
    val updatedGames =
        map { game ->
            val update = updatesById[game.id] ?: return@map game
            anyChanged = true
            game.copy(
                state = update.state,
                detail = update.detail,
                away =
                    game.away?.copy(
                        score = update.awayScore,
                        winner = update.awayWinner,
                    ),
                home =
                    game.home?.copy(
                        score = update.homeScore,
                        winner = update.homeWinner,
                    ),
            )
        }
    return if (anyChanged) updatedGames else this
}

/** Re-stamps every game's `followed` flag from [followed], returning the same payload when nothing changed. */
internal fun SportsScheduleResponse.withAppliedFollows(followed: List<FollowedTeam>): SportsScheduleResponse {
    if (games.isEmpty()) return this
    var anyChanged = false
    val updatedGames =
        games.map { game ->
            val isFollowed = gameIsFollowed(game, followed)
            if (isFollowed == game.followed) {
                game
            } else {
                anyChanged = true
                game.copy(followed = isFollowed)
            }
        }
    return if (anyChanged) copy(games = updatedGames) else this
}

/** Maps a gateway result onto the user-facing [SportsError], or null when the call succeeded. */
internal fun GatewayResult<*>.toSportsErrorOrNull(): SportsError? =
    when (this) {
        is GatewayResult.Success<*>, GatewayResult.NotModified -> null
        is GatewayResult.NetworkError -> SportsError.Unavailable()
        is GatewayResult.Problem ->
            when (code) {
                GatewayProblemCodes.LIVETV_NOT_ENABLED -> SportsError.NotEnabled
                GatewayProblemCodes.AUTHENTICATION_REQUIRED,
                GatewayProblemCodes.INVALID_CREDENTIAL,
                -> SportsError.AuthenticationRequired

                LiveTvApi.PROBLEM_NO_GATEWAY -> SportsError.NoGateway
                GatewayProblemCodes.SPORTS_NOT_READY -> SportsError.NotReady
                else -> SportsError.Unavailable(status = status, code = code)
            }
    }

/** The validator to send back on the next conditional call: the header, else the body token. */
private fun GatewayResult.Success<*>.etagOrToken(): String? {
    val header = etag?.takeIf { it.isNotBlank() }
    if (header != null) return header
    val bodyToken =
        when (val payload = data) {
            is SportsScheduleResponse -> payload.token
            is SportsLiveResponse -> payload.token
            else -> ""
        }
    return bodyToken.takeIf { it.isNotBlank() }
}
