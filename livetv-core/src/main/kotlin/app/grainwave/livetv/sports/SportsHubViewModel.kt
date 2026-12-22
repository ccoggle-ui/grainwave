// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsTeamDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.parseGuideInstantMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The sports hub's state: one row per league in priority order, plus the two cross-cutting rows.
 *
 * Everything here is a plain class rather than an `androidx.lifecycle.ViewModel`, because
 * `:livetv-core` is UI-free and does not depend on the lifecycle artifacts; the screen that hosts it
 * owns its lifetime and cancels the [CoroutineScope] this ViewModel was built with.
 *
 * While the screen is visible it re-reads `/sports/live` every [SPORTS_LIVE_POLL_INTERVAL_MS] (60 s)
 * and `/sports/schedule` every [SPORTS_SCHEDULE_POLL_INTERVAL_MS] (10 min), and reads
 * `/me/follows` once when the screen opens. [setScreenVisible] cancels all of that, so a hub the
 * viewer left is not still polling.
 */
class SportsHubViewModel(
    private val repository: SportsSource,
    private val preferences: LiveTvPreferences,
    private val playback: SportsPlaybackHelper,
    private val scope: CoroutineScope,
) {
    /** The parts of the UI state the viewer owns. */
    private data class Selection(
        val refreshing: Boolean = false,
        val selectedLeague: String? = null,
    )

    /** The channels of the game being tuned, in the order the fallback walks them. */
    private data class TunedGame(
        val gameId: String,
        val order: List<SportsTuneTarget>,
    )

    /** What the gateway's team catalogue adds to the hub. */
    private data class Teams(
        val supported: Boolean,
        val catalogue: List<SportsTeamDto>,
    )

    private val selection = MutableStateFlow(Selection())

    private val _state =
        MutableStateFlow(SportsHubUiState(hideScores = preferences.current.hideSportsScores))

    /** The hub's current UI state. */
    val state: StateFlow<SportsHubUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<SportsHubEvent>(extraBufferCapacity = 16)

    /** One-shot events: tunes, channel fallbacks, refresh and follow outcomes. */
    val events: SharedFlow<SportsHubEvent> = _events.asSharedFlow()

    @Volatile
    private var screenVisible: Boolean = false

    private var pollJob: Job? = null

    @Volatile
    private var tuned: TunedGame? = null

    init {
        val teams =
            combine(repository.teamsSupported, repository.teamsState) { supported, state ->
                Teams(
                    supported = supported,
                    catalogue = if (supported) state.leaguesOrEmpty.flatMap { it.teams } else emptyList(),
                )
            }
        scope.launch {
            combine(
                repository.scheduleState,
                repository.followedTeams,
                preferences.hideSportsScores,
                selection,
                teams,
            ) { scheduleState, followedTeams, hideScores, current, teamData ->
                buildUiState(
                    scheduleState = scheduleState,
                    followedTeams = followedTeams,
                    hideScores = hideScores,
                    current = current,
                    teams = teamData,
                )
            }.collect { uiState -> _state.value = uiState }
        }
    }

    /**
     * Tracks whether the hub is on screen.
     *
     * Visible starts the poll: follows and the schedule once, then the live scores every 60 s and the
     * schedule every 10 min. Hidden cancels it before returning, so nothing is still in flight when
     * the screen is gone.
     */
    fun setScreenVisible(visible: Boolean) {
        if (screenVisible == visible) return
        screenVisible = visible
        pollJob?.cancel()
        pollJob = if (visible) scope.launch { pollWhileVisible() } else null
    }

    /** Selects a league chip, or clears the filter with null. */
    fun selectLeague(leagueId: String?) {
        selection.update { current ->
            if (current.selectedLeague == leagueId) current else current.copy(selectedLeague = leagueId)
        }
    }

    /** Re-reads the schedule now, reporting the failure without dropping the rows already shown. */
    fun refreshNow() {
        scope.launch {
            selection.update { it.copy(refreshing = true) }
            try {
                val error = repository.refreshSchedule(force = true).toSportsErrorOrNull()
                if (error != null) {
                    _events.tryEmit(SportsHubEvent.RefreshFailed(error))
                }
            } finally {
                selection.update { it.copy(refreshing = false) }
            }
        }
    }

    /** Toggles the persisted "hide scores" spoiler preference. */
    fun toggleHideScores() {
        setHideScores(!_state.value.hideScores)
    }

    /** Persists the "hide scores" preference every sports screen reads. */
    fun setHideScores(hide: Boolean) {
        scope.launch { preferences.setHideSportsScores(hide) }
    }

    /** Follows or unfollows [teamKey] in [league], reporting the outcome as an event. */
    fun toggleFollow(
        league: String,
        teamKey: String,
    ) {
        scope.launch {
            when (val outcome = repository.toggleFollow(league = league, teamKey = teamKey)) {
                is FollowToggleOutcome.Updated ->
                    _events.tryEmit(
                        SportsHubEvent.FollowUpdated(teamKey = outcome.teamKey, following = outcome.following),
                    )

                FollowToggleOutcome.Failed -> _events.tryEmit(SportsHubEvent.FollowFailed)
            }
        }
    }

    /**
     * Reads the game's channels and starts the tune on the first one.
     *
     * The order is kept, so a retryable failure on that channel can offer the next; see
     * [onTuneFailed].
     */
    fun tuneGame(gameId: String) {
        scope.launch {
            val detail = repository.gameDetail(gameId)
            val channels = when (detail) {
                is GatewayResult.Success -> detail.data.channels
                else -> emptyList()
            }
            val order = playback.tuneOrder(channels)
            if (order.isEmpty()) {
                _events.tryEmit(SportsHubEvent.NoChannelsAvailable(gameId))
                return@launch
            }
            tuned = TunedGame(gameId = gameId, order = order)
            val first = order.first()
            _events.tryEmit(
                SportsHubEvent.Tune(
                    gameId = gameId,
                    channelId = first.channelId,
                    channelName = first.name,
                    streamId = first.streamId,
                ),
            )
        }
    }

    /**
     * Reports that the tune on [channelId] failed.
     *
     * A `503`, a `429` or a timeout offers the next channel carrying the game; once the order is
     * spent the hub says so. Any other failure offers nothing, because another channel would fail
     * the same way.
     */
    fun onTuneFailed(
        channelId: String,
        failure: SportsTuneFailure,
    ) {
        val current = tuned ?: return
        if (!playback.offersNextChannel(failure)) return
        val next = playback.nextChannel(order = current.order, currentChannelId = channelId)
        if (next == null) {
            _events.tryEmit(SportsHubEvent.ChannelsExhausted(current.gameId))
        } else {
            _events.tryEmit(
                SportsHubEvent.OfferNextChannel(
                    gameId = current.gameId,
                    channelId = next.channelId,
                    channelName = next.name,
                    streamId = next.streamId,
                ),
            )
        }
    }

    private suspend fun pollWhileVisible() = coroutineScope {
        // Only the tiles of followed teams need the catalogue: it names a team without a game.
        launch {
            combine(repository.teamsSupported, repository.followedTeams) { supported, followed ->
                supported && followed.isNotEmpty()
            }.distinctUntilChanged().collectLatest { needed ->
                if (needed) repository.refreshTeams()
            }
        }
        repository.onScreenOpened()
        repository.refreshSchedule()
        var sinceScheduleMs = 0L
        while (true) {
            delay(SPORTS_LIVE_POLL_INTERVAL_MS)
            repository.refreshLive()
            sinceScheduleMs += SPORTS_LIVE_POLL_INTERVAL_MS
            if (sinceScheduleMs >= SPORTS_SCHEDULE_POLL_INTERVAL_MS) {
                sinceScheduleMs = 0L
                repository.refreshSchedule()
                repository.refreshFollowsIfDue()
            }
        }
    }

    private fun buildUiState(
        scheduleState: SportsScheduleState,
        followedTeams: List<FollowedTeam>,
        hideScores: Boolean,
        current: Selection,
        teams: Teams,
    ): SportsHubUiState {
        val schedule = scheduleState.scheduleOrNull
        val games = schedule?.games.orEmpty()
        val leagues = leagueOptions(games)
        val selectedLeague = current.selectedLeague?.takeIf { id -> leagues.any { it.id == id } }
        return SportsHubUiState(
            loading = scheduleState == SportsScheduleState.Loading,
            refreshing = current.refreshing,
            hideScores = hideScores,
            rows =
                buildSportsRows(
                    games = games,
                    selectedLeague = selectedLeague,
                    leagueNames = leagues.associate { it.id to it.name },
                ),
            leagues = leagues,
            followedTeams = followedTeams,
            selectedLeague = selectedLeague,
            error = scheduleState.errorOrNull,
            staleSinceMs = scheduleState.staleSinceOrNull,
            enrichment = schedule?.enrichment ?: SportsContract.UNKNOWN,
            espnAsOfUtc = schedule?.espnAsOfUtc,
            sections =
                if (schedule == null) {
                    SportsHubSections()
                } else {
                    // The gateway's clock, so the sections only move when the payload does.
                    val nowMs = parseGuideInstantMs(schedule.now) ?: System.currentTimeMillis()
                    buildSportsHubSections(
                        games = games.filter { selectedLeague == null || it.league == selectedLeague },
                        followedTeams =
                            followedTeams.filter {
                                selectedLeague == null || it.league.equals(selectedLeague, ignoreCase = true)
                            },
                        nowMs = nowMs,
                        today = localDayOf(nowMs, schedule.tz.ifBlank { repository.deviceTimeZone() }),
                        teams = teams.catalogue,
                    )
                },
            teamsSupported = teams.supported,
        )
    }
}

/**
 * The league filter options of [games], priority leagues first.
 *
 * A league's name comes from the schedule itself (`leagueName` on each game), so the chips read
 * "College Football" instead of `college-football`. Leagues the priority list does not know fall
 * after it, ordered by their display name.
 */
fun leagueOptions(
    games: List<ScheduleGameDto>,
    priority: List<String> = SportsLeagues.DEFAULT_PRIORITY,
): List<SportsLeagueOption> {
    val names = LinkedHashMap<String, String>()
    for (game in games) {
        if (game.league.isBlank()) continue
        names.putIfAbsent(game.league, game.leagueName.ifBlank { game.league.uppercase() })
    }
    return names
        .map { (id, name) -> SportsLeagueOption(id = id, name = name) }
        .sortedWith(
            compareBy<SportsLeagueOption> { SportsLeagues.rankOf(it.id, priority) }
                .thenBy { it.name },
        )
}

/**
 * Groups [games] into the hub's rows.
 *
 * 1. `"Live now"` — every game in progress, whatever its league, so an overnight game stays live
 *    after its local day has ended.
 * 2. `"Your teams"` — every game involving a followed team, live or not.
 * 3. One row per league present in the payload, in the priority order ([SportsLeagues]) and then by
 *    league id.
 *
 * The league rows keep every game of the league, including the ones in the two rows above: the
 * cross-cutting rows answer "what is on" and "what is mine", and a league row has to answer "what is
 * the whole slate". Inside every row the games are ordered by [SPORTS_GAME_ORDER]. Empty rows are
 * omitted, and no row is emitted at all when [selectedLeague] matches nothing.
 */
fun buildSportsRows(
    games: List<ScheduleGameDto>,
    selectedLeague: String? = null,
    priority: List<String> = SportsLeagues.DEFAULT_PRIORITY,
    leagueNames: Map<String, String> = emptyMap(),
): List<SportsHubRow> {
    val visible =
        if (selectedLeague == null) {
            games
        } else {
            games.filter { it.league.equals(selectedLeague, ignoreCase = true) }
        }
    if (visible.isEmpty()) return emptyList()

    val rows = ArrayList<SportsHubRow>()

    val liveGames = visible.filter(::isLiveGame).sortedWith(SPORTS_GAME_ORDER)
    if (liveGames.isNotEmpty()) {
        rows.add(
            SportsHubRow(
                id = SportsRowIds.LIVE,
                kind = SportsHubRowKind.LIVE,
                label = "Live now",
                games = liveGames,
            ),
        )
    }

    val followedGames = visible.filter { it.followed }.sortedWith(SPORTS_GAME_ORDER)
    if (followedGames.isNotEmpty()) {
        rows.add(
            SportsHubRow(
                id = SportsRowIds.YOUR_TEAMS,
                kind = SportsHubRowKind.YOUR_TEAMS,
                label = "Your teams",
                games = followedGames,
            ),
        )
    }

    val byLeague = visible.groupBy { it.league }
    val orderedLeagues =
        byLeague.keys.sortedWith(
            compareBy<String> { SportsLeagues.rankOf(it, priority) }.thenBy { it },
        )
    for (league in orderedLeagues) {
        val leagueGames = byLeague.getValue(league)
        rows.add(
            SportsHubRow(
                id = SportsRowIds.league(league),
                kind = SportsHubRowKind.LEAGUE,
                label = leagueNames[league] ?: leagueLabel(leagueGames, league),
                league = league,
                games = leagueGames.sortedWith(SPORTS_GAME_ORDER),
            ),
        )
    }

    return rows
}

private fun leagueLabel(
    games: List<ScheduleGameDto>,
    league: String,
): String =
    games.firstNotNullOfOrNull { game -> game.leagueName.takeIf { it.isNotBlank() } }
        ?: league.uppercase()

/**
 * Display order inside a hub row: live games first, then followed games, then the earliest start,
 * then league, title and id so the order is total and stable across refreshes.
 */
internal val SPORTS_GAME_ORDER: Comparator<ScheduleGameDto> =
    compareByDescending<ScheduleGameDto> { isLiveGame(it) }
        .thenByDescending { it.followed }
        .thenBy { scheduleStartMs(it) }
        .thenBy { it.league }
        .thenBy { it.title }
        .thenBy { it.id }

private val FINISHED_OR_CALLED_OFF: Set<String> =
    setOf(SportsContract.STATE_POST, SportsContract.STATE_POSTPONED, SportsContract.STATE_CANCELED)

/**
 * Display order of one calendar day at [nowMs]: live games (including untracked games that have
 * started and are on air), then those still to come, then finished or called-off ones, each by
 * start. A `pre`, `delayed` or untracked game whose programme has ended sorts with finished games.
 */
fun sportsDayOrder(nowMs: Long): Comparator<ScheduleGameDto> =
    compareBy<ScheduleGameDto> { game ->
        when {
            isInProgress(game, nowMs) -> 0
            SportsContract.normalizeGameState(game.state) in FINISHED_OR_CALLED_OFF -> 2
            hasEnded(game, nowMs) -> 2
            else -> 1
        }
    }.thenBy { scheduleStartMs(it) }
