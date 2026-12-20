// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.BroadcastDto
import app.grainwave.livetv.api.DetailChannelDto
import app.grainwave.livetv.api.GameDetailResponse
import app.grainwave.livetv.api.GameEnrichmentResponse
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.InjuryTeamDto
import app.grainwave.livetv.api.OddsLineDto
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsLiveResponse
import app.grainwave.livetv.api.VenueDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Load state of the channel-first `GET /sports/games/{id}` payload. */
sealed interface GameDetailLoadState {
    /** The detail has not answered yet. */
    data object Loading : GameDetailLoadState

    /** The game, its channels, its broadcasts and its venue. */
    data class Ready(
        val detail: GameDetailResponse,
    ) : GameDetailLoadState

    /** The detail could not be loaded; [error] says why. */
    data class Error(
        val error: SportsError,
    ) : GameDetailLoadState
}

/** State of the odds block of the enrichment payload. */
sealed interface OddsSectionState {
    /** Enrichment has not answered yet. */
    data object Loading : OddsSectionState

    /** ESPN published a line for this game. */
    data class Available(
        val line: OddsLineDto,
    ) : OddsSectionState

    /** Enrichment answered, but without a line for this game. */
    data object NotAvailable : OddsSectionState

    /** Odds enrichment is switched off on the gateway. */
    data object Disabled : OddsSectionState
}

/** State of the injuries block of the enrichment payload. */
sealed interface InjuriesSectionState {
    /** Enrichment has not answered yet. */
    data object Loading : InjuriesSectionState

    /** ESPN published injury lists for this game. */
    data class Available(
        val teams: List<InjuryTeamDto>,
        val asOfUtc: String?,
    ) : InjuriesSectionState

    /** Enrichment answered, but without injury lists. */
    data object NotAvailable : InjuriesSectionState

    /** Injuries enrichment is switched off on the gateway. */
    data object Disabled : InjuriesSectionState
}

/**
 * UI state of the game detail screen.
 *
 * [hideScores] is the persisted spoiler preference and [revealing] is this visit's per-game
 * override, so [showScores] is the one thing a card should read: a hidden score stays hidden
 * everywhere until the viewer reveals this game.
 */
data class GameDetailUiState(
    val detail: GameDetailLoadState = GameDetailLoadState.Loading,
    val odds: OddsSectionState = OddsSectionState.Loading,
    val injuries: InjuriesSectionState = InjuriesSectionState.Loading,
    val hideScores: Boolean = true,
    val revealing: Boolean = false,
    val followedTeams: List<FollowedTeam> = emptyList(),
) {
    /** The game once the detail has loaded. */
    val game: ScheduleGameDto? get() = (detail as? GameDetailLoadState.Ready)?.detail?.game

    /** Every channel carrying the game, in the gateway's own order. */
    val channels: List<DetailChannelDto>
        get() = (detail as? GameDetailLoadState.Ready)?.detail?.channels.orEmpty()

    /** The broadcast markets the game airs in. */
    val broadcasts: List<BroadcastDto>
        get() = (detail as? GameDetailLoadState.Ready)?.detail?.broadcasts.orEmpty()

    /** The venue, when ESPN names one. */
    val venue: VenueDto? get() = (detail as? GameDetailLoadState.Ready)?.detail?.venue

    /** True when scores may be drawn. */
    val showScores: Boolean get() = !hideScores || revealing

    /** True when [team] of the current game is followed. */
    fun isFollowed(team: ScheduleTeamDto?): Boolean {
        val league = game?.league ?: return false
        return teamMatchesFollow(team = team, league = league, followed = followedTeams)
    }
}

/** One-shot events the game detail screen acts on. */
sealed interface GameDetailEvent {
    /** Start [gameId] on [channelId] (a `backend:id` detail channel id). */
    data class Tune(
        val gameId: String,
        val channelId: String,
        val channelName: String,
        val streamId: Int,
    ) : GameDetailEvent

    /** The channel the tune started on failed retryably; offer the next one. */
    data class OfferNextChannel(
        val gameId: String,
        val channelId: String,
        val channelName: String,
        val streamId: Int,
    ) : GameDetailEvent

    /** Every channel carrying the game has now failed retryably. */
    data class ChannelsExhausted(
        val gameId: String,
    ) : GameDetailEvent

    /** The game detail carries no channel this app can play. */
    data class NoChannelsAvailable(
        val gameId: String,
    ) : GameDetailEvent

    /** A follow write landed. */
    data class FollowUpdated(
        val teamKey: String,
        val following: Boolean,
    ) : GameDetailEvent

    /** A follow write failed; the previous follows stay. */
    data object FollowFailed : GameDetailEvent
}

/**
 * The game detail screen's state.
 *
 * The detail and the enrichment are requested in parallel so the channels and the tune buttons draw
 * before injuries and odds arrive. While the screen is visible the live scores are re-read every
 * [SPORTS_LIVE_POLL_INTERVAL_MS] (60 s) and merged into the loaded game, so a game that goes final
 * while the viewer is reading it stops looking live.
 *
 * A plain class, like [SportsHubViewModel]: `:livetv-core` does not depend on the lifecycle
 * artifacts, so the screen owns this instance and the [CoroutineScope] it was built with.
 */
class GameDetailViewModel(
    val gameId: String,
    private val repository: SportsSource,
    private val preferences: LiveTvPreferences,
    private val playback: SportsPlaybackHelper,
    private val scope: CoroutineScope,
) {
    private val _state =
        MutableStateFlow(
            GameDetailUiState(
                hideScores = preferences.current.hideSportsScores,
                followedTeams = repository.followedTeams.value,
            ),
        )

    /** The screen's current UI state. */
    val state: StateFlow<GameDetailUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<GameDetailEvent>(extraBufferCapacity = 16)

    /** One-shot events: tunes, channel fallbacks and follow outcomes. */
    val events: SharedFlow<GameDetailEvent> = _events.asSharedFlow()

    private val vmJob = SupervisorJob(scope.coroutineContext[Job])
    private val vmScope = CoroutineScope(scope.coroutineContext + vmJob)

    @Volatile
    private var screenVisible: Boolean = false

    private var pollJob: Job? = null

    @Volatile
    private var tuned: List<SportsTuneTarget> = emptyList()

    init {
        vmScope.launch {
            preferences.hideSportsScores.collect { hide ->
                _state.update { it.copy(hideScores = hide) }
            }
        }
        vmScope.launch {
            repository.followedTeams.collect { teams ->
                _state.update { it.copy(followedTeams = teams) }
            }
        }
        load()
    }

    /** Loads the detail and the enrichment, each reporting into [state] as it answers. */
    fun load() {
        _state.update {
            it.copy(
                detail = GameDetailLoadState.Loading,
                odds = OddsSectionState.Loading,
                injuries = InjuriesSectionState.Loading,
            )
        }
        vmScope.launch {
            val (odds, injuries) = mapEnrichmentResult(repository.gameEnrichment(gameId))
            _state.update { it.copy(odds = odds, injuries = injuries) }
        }
        vmScope.launch {
            when (val result = repository.gameDetail(gameId)) {
                is GatewayResult.Success -> {
                    tuned = playback.tuneOrder(result.data.channels)
                    _state.update { it.copy(detail = GameDetailLoadState.Ready(result.data)) }
                }

                else ->
                    _state.update {
                        it.copy(
                            detail = GameDetailLoadState.Error(result.toSportsErrorOrNull() ?: SportsError.Unavailable()),
                        )
                    }
            }
        }
    }

    /** Retries both requests after an error. */
    fun retry() {
        load()
    }

    /**
     * Tracks whether the screen is started.
     *
     * Visible starts the live-score poll; hidden cancels it before returning.
     */
    fun setScreenVisible(visible: Boolean) {
        if (screenVisible == visible) return
        screenVisible = visible
        pollJob?.cancel()
        pollJob = if (visible) vmScope.launch { pollLive() } else null
    }

    /** Cancels this screen's collectors, in-flight loads, and live-score poll. Safe to call twice. */
    fun close() {
        screenVisible = false
        pollJob?.cancel()
        pollJob = null
        vmJob.cancel()
    }

    /** Unmasks this game's scores for the rest of the visit, without changing the preference. */
    fun revealScores() {
        _state.update { it.copy(revealing = true) }
    }

    /** Starts [channel] through the shared tune path. */
    fun playChannel(channel: DetailChannelDto) {
        val target = playback.target(channel)
        if (target == null) {
            _events.tryEmit(GameDetailEvent.NoChannelsAvailable(gameId))
            return
        }
        _events.tryEmit(
            GameDetailEvent.Tune(
                gameId = gameId,
                channelId = target.channelId,
                channelName = target.name,
                streamId = target.streamId,
            ),
        )
    }

    /** Reports that the tune on [channelId] failed; a retryable failure offers the next channel. */
    fun onTuneFailed(
        channelId: String,
        failure: SportsTuneFailure,
    ) {
        if (!playback.offersNextChannel(failure)) return
        val next = playback.nextChannel(order = tuned, currentChannelId = channelId)
        if (next == null) {
            _events.tryEmit(GameDetailEvent.ChannelsExhausted(gameId))
        } else {
            _events.tryEmit(
                GameDetailEvent.OfferNextChannel(
                    gameId = gameId,
                    channelId = next.channelId,
                    channelName = next.name,
                    streamId = next.streamId,
                ),
            )
        }
    }

    /** Follows or unfollows [team] for the current game's league. */
    fun toggleFollow(team: ScheduleTeamDto?) {
        val game = _state.value.game ?: return
        val teamKey = followKeyFor(team) ?: return
        vmScope.launch {
            when (val outcome = repository.toggleFollow(league = game.league, teamKey = teamKey)) {
                is FollowToggleOutcome.Updated ->
                    _events.tryEmit(
                        GameDetailEvent.FollowUpdated(teamKey = outcome.teamKey, following = outcome.following),
                    )

                FollowToggleOutcome.Failed -> _events.tryEmit(GameDetailEvent.FollowFailed)
            }
        }
    }

    private suspend fun pollLive() {
        while (true) {
            delay(SPORTS_LIVE_POLL_INTERVAL_MS)
            val result = repository.refreshLive()
            if (result is GatewayResult.Success) {
                applyLiveResponse(result.data)
            }
        }
    }

    /** Merges the live delta for this game into the loaded detail; other games are ignored. */
    private fun applyLiveResponse(live: SportsLiveResponse) {
        if (live.games.isEmpty()) return
        _state.update { current ->
            val ready = current.detail as? GameDetailLoadState.Ready ?: return@update current
            val game = ready.detail.game
            val update =
                live.games.firstOrNull { candidate ->
                    candidate.id == game.id || candidate.id in game.aliases
                } ?: return@update current
            val updatedGame =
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
            current.copy(detail = GameDetailLoadState.Ready(ready.detail.copy(game = updatedGame)))
        }
    }
}

/** Maps the enrichment payload onto the odds and injuries blocks the screen draws. */
internal fun mapEnrichmentResult(
    result: GatewayResult<GameEnrichmentResponse>,
): Pair<OddsSectionState, InjuriesSectionState> =
    when (result) {
        is GatewayResult.Success -> {
            val payload = result.data
            val odds =
                when (SportsContract.normalizeEnrichmentBlockState(payload.odds.state)) {
                    SportsContract.ENRICHMENT_STATE_DISABLED -> OddsSectionState.Disabled
                    SportsContract.ENRICHMENT_STATE_OK ->
                        payload.odds.line?.let { OddsSectionState.Available(it) }
                            ?: OddsSectionState.NotAvailable

                    else -> OddsSectionState.NotAvailable
                }
            val injuries =
                when (SportsContract.normalizeEnrichmentBlockState(payload.injuries.state)) {
                    SportsContract.ENRICHMENT_STATE_DISABLED -> InjuriesSectionState.Disabled
                    SportsContract.ENRICHMENT_STATE_OK ->
                        InjuriesSectionState.Available(
                            teams = payload.injuries.teams,
                            asOfUtc = payload.injuries.asOfUtc,
                        )

                    else -> InjuriesSectionState.NotAvailable
                }
            odds to injuries
        }

        else -> OddsSectionState.NotAvailable to InjuriesSectionState.NotAvailable
    }
