// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import app.grainwave.livetv.api.GatewayFeatureNames
import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.phone.rememberLiveTvGatewayFeatures
import app.grainwave.livetv.reminders.ReminderKind
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.sports.FollowToggleOutcome
import app.grainwave.livetv.sports.GameDetailViewModel
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSource
import app.grainwave.livetv.sports.TeamBrowserViewModel
import app.grainwave.livetv.sports.TeamPageViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import org.koin.compose.koinInject
import java.util.Locale

/** The screens the Sports tab moves between. */
internal enum class PhoneSportsScreen { HUB, GAME, CALENDAR, TEAM_BROWSER, TEAM_PAGE }

/** One step into the Sports tab: a screen with the game, or the [league]'s team, it shows. */
internal data class PhoneSportsRoute(
    val screen: PhoneSportsScreen,
    val id: String = "",
    val league: String = "",
) {
    /** Names the screen's saved state. */
    val key: String get() = "${screen.name}:$league:$id"
}

private val PhoneSportsStackSaver =
    listSaver<List<PhoneSportsRoute>, String>(
        save = { stack -> stack.flatMap { listOf(it.screen.name, it.id, it.league) } },
        restore = { saved ->
            saved.chunked(3) { (screen, id, league) ->
                PhoneSportsRoute(screen = PhoneSportsScreen.valueOf(screen), id = id, league = league)
            }
        },
    )

/**
 * The channels of the games the hub features, in the order they are tried. The host holds it, so the
 * hub still has its channel buttons when the viewer comes back from another screen.
 */
@Stable
internal class SportsGameChannels(
    private val source: SportsSource,
    private val playback: SportsPlaybackHelper,
) {
    private val loads = mutableStateMapOf<String, SportsChannelLoad>()

    fun of(gameId: String?): SportsChannelLoad = gameId?.let { loads[it] } ?: SportsChannelLoad.Loading

    /** Reads the channels of [gameId]; a failed refresh keeps the ones already read. */
    suspend fun load(gameId: String): SportsChannelLoad {
        val result = source.gameDetail(gameId)
        if (result is GatewayResult.Success) {
            val channels = result.data.channels
            loads[gameId] = SportsChannelLoad.Ready(rankSportsChannels(channels, playback.tuneOrder(channels)))
        } else if (loads[gameId] !is SportsChannelLoad.Ready) {
            loads[gameId] = SportsChannelLoad.Failed
        }
        return of(gameId)
    }
}

/** [source] with follow writes that [scope] finishes when the viewer leaves the screen that sent them. */
private class LastingFollows(
    private val source: SportsSource,
    private val scope: CoroutineScope,
) : SportsSource by source {
    override suspend fun toggleFollow(
        league: String,
        teamKey: String,
    ): FollowToggleOutcome = scope.async { source.toggleFollow(league = league, teamKey = teamKey) }.await()
}

/**
 * The Sports tab body: the hub and the screens it leads to, as a back stack that survives a rotation.
 * Back returns to the screen the viewer came from, and each screen below keeps its scroll position.
 * A tune goes to [onTune], which is the phone player path the Guide uses. Reminders go to
 * [onSetReminder] and [onRemoveReminder], which the Live TV root owns so their outcome reaches its
 * snackbar.
 */
@Composable
internal fun PhoneSportsHost(
    onTune: (streamId: Int, channelName: String) -> Unit,
    onSetReminder: (ScheduleGameDto, String) -> Unit,
    onRemoveReminder: (gameId: String) -> Unit,
) {
    val hub: SportsHubViewModel = koinInject()
    val source: SportsSource = koinInject()
    val preferences: LiveTvPreferences = koinInject()
    val playback: SportsPlaybackHelper = koinInject()
    val reminders: ReminderService = koinInject()
    val scheduled by reminders.reminders.collectAsState()
    val remindedGameIds =
        remember(scheduled) { scheduled.filter { it.kind == ReminderKind.PROGRAMME }.mapTo(HashSet()) { it.refId } }
    val channels = remember(source, playback) { SportsGameChannels(source, playback) }
    val calendar = remember(source) { PhoneCalendarMemory() }
    val hostScope = rememberCoroutineScope()
    // The host holds it, so the teams are there at once when the viewer comes back from a team's page.
    val teamBrowser = remember(source) { lazy { TeamBrowserViewModel(repository = source, scope = hostScope) } }
    val teamSource = remember(source) { LastingFollows(source, hostScope) }
    val screenStates = rememberSaveableStateHolder()
    var stack by rememberSaveable(stateSaver = PhoneSportsStackSaver) {
        mutableStateOf(listOf(PhoneSportsRoute(PhoneSportsScreen.HUB)))
    }
    val current = stack.last()

    fun open(route: PhoneSportsRoute) {
        if (route != stack.last()) stack = stack + route
    }

    fun back() {
        if (stack.size < 2) return
        val leaving = stack.last()
        // Opened again, a screen starts at the top.
        screenStates.removeState(leaving.key)
        if (leaving.screen == PhoneSportsScreen.CALENDAR) calendar.forget()
        stack = stack.dropLast(1)
    }
    val openGame: (String) -> Unit = { id -> open(PhoneSportsRoute(PhoneSportsScreen.GAME, id = id)) }
    val openTeam: (String, String) -> Unit = { league, teamId ->
        open(PhoneSportsRoute(PhoneSportsScreen.TEAM_PAGE, id = teamId, league = league))
    }

    BackHandler(enabled = stack.size > 1) { back() }

    screenStates.SaveableStateProvider(current.key) {
        when (current.screen) {
            PhoneSportsScreen.HUB ->
                SportsHubPhoneScreen(
                    viewModel = hub,
                    source = source,
                    playback = playback,
                    channels = channels,
                    remindedGameIds = remindedGameIds,
                    onTune = onTune,
                    onOpenGame = openGame,
                    onOpenTeam = openTeam,
                    onOpenTeams = { open(PhoneSportsRoute(PhoneSportsScreen.TEAM_BROWSER)) },
                    onOpenCalendar = {
                        calendar.forget()
                        open(PhoneSportsRoute(PhoneSportsScreen.CALENDAR))
                    },
                    onSetReminder = onSetReminder,
                    onRemoveReminder = onRemoveReminder,
                )

            PhoneSportsScreen.GAME ->
                SportsGameRoute(
                    gameId = current.id,
                    source = source,
                    preferences = preferences,
                    playback = playback,
                    reminded = current.id in remindedGameIds,
                    onTune = onTune,
                    onSetReminder = onSetReminder,
                    onRemoveReminder = onRemoveReminder,
                    onBack = ::back,
                )

            PhoneSportsScreen.CALENDAR ->
                SportsCalendarPhoneRoute(
                    source = source,
                    preferences = preferences,
                    memory = calendar,
                    onOpenGame = openGame,
                    onBack = ::back,
                )

            PhoneSportsScreen.TEAM_BROWSER ->
                TeamBrowserPhoneScreen(viewModel = teamBrowser.value, onOpenTeam = openTeam, onBack = ::back)

            PhoneSportsScreen.TEAM_PAGE ->
                SportsTeamRoute(
                    league = current.league,
                    teamId = current.id,
                    source = teamSource,
                    preferences = preferences,
                    playback = playback,
                    onTune = onTune,
                    onOpenGame = openGame,
                    onBack = ::back,
                )
        }
    }
}
/** A game's detail: builds the detail view model for [gameId] for as long as the detail is shown. */
@Composable
internal fun SportsGameRoute(
    gameId: String,
    source: SportsSource,
    preferences: LiveTvPreferences,
    playback: SportsPlaybackHelper,
    reminded: Boolean,
    onTune: (streamId: Int, channelName: String) -> Unit,
    onSetReminder: (ScheduleGameDto, String) -> Unit,
    onRemoveReminder: (gameId: String) -> Unit,
    onBack: () -> Unit,
    teamChannels: Boolean = GatewayFeatureNames.SPORTS_TEAM_CHANNELS in rememberLiveTvGatewayFeatures(),
) {
    val scope = rememberCoroutineScope()
    val viewModel =
        remember(gameId) {
            GameDetailViewModel(
                gameId = gameId,
                repository = source,
                preferences = preferences,
                playback = playback,
                scope = scope,
            )
        }
    DisposableEffect(viewModel) {
        onDispose { viewModel.close() }
    }
    GameDetailPhoneScreen(
        viewModel = viewModel,
        playback = playback,
        reminded = reminded,
        onTune = onTune,
        onSetReminder = onSetReminder,
        onRemoveReminder = { onRemoveReminder(gameId) },
        onBack = onBack,
        teamChannels = teamChannels,
    )
}

/** A team's page: builds the page view model for [teamId] for as long as the page is shown. */
@Composable
private fun SportsTeamRoute(
    league: String,
    teamId: String,
    source: SportsSource,
    preferences: LiveTvPreferences,
    playback: SportsPlaybackHelper,
    onTune: (streamId: Int, channelName: String) -> Unit,
    onOpenGame: (gameId: String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val viewModel =
        remember(league, teamId) {
            TeamPageViewModel(
                league = league,
                teamId = teamId,
                repository = source,
                preferences = preferences,
                scope = scope,
            )
        }
    val teams by source.teamsState.collectAsState()
    TeamPagePhoneScreen(
        viewModel = viewModel,
        leagueName = teams.leaguesOrEmpty.firstOrNull { it.id == league }?.name ?: league.uppercase(Locale.ROOT),
        playback = playback,
        onTune = onTune,
        onOpenGame = onOpenGame,
        onBack = onBack,
    )
}
