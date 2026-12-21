// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.sports

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.reminders.ReminderKind
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.sports.GameDetailViewModel
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsSource
import org.koin.compose.koinInject

/** The screens the Sports tab moves between. */
internal enum class PhoneSportsScreen { HUB, GAME, CALENDAR, TEAM_BROWSER, TEAM_PAGE }

/**
 * The Sports tab body: the hub, one game's detail and the calendar, switched with local state that
 * survives a rotation. A tune goes to [onTune], which is the phone player path the Guide uses.
 * Reminders go to [onSetReminder] and [onRemoveReminder], which the Live TV root owns so their
 * outcome reaches its snackbar.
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
    var screen by rememberSaveable { mutableStateOf(PhoneSportsScreen.HUB) }
    var gameId by rememberSaveable { mutableStateOf<String?>(null) }
    var teamPageLeague by rememberSaveable { mutableStateOf<String?>(null) }
    var teamPageTeamId by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = screen != PhoneSportsScreen.HUB) {
        screen = if (screen == PhoneSportsScreen.TEAM_PAGE) PhoneSportsScreen.TEAM_BROWSER else PhoneSportsScreen.HUB
    }

    when (screen) {
        PhoneSportsScreen.HUB ->
            SportsHubPhoneScreen(
                viewModel = hub,
                onTune = onTune,
                onOpenGame = { id ->
                    gameId = id
                    screen = PhoneSportsScreen.GAME
                },
                onOpenCalendar = { screen = PhoneSportsScreen.CALENDAR },
            )

        PhoneSportsScreen.GAME ->
            gameId?.let { id ->
                SportsGameRoute(
                    gameId = id,
                    source = source,
                    preferences = preferences,
                    playback = playback,
                    reminded = scheduled.any { it.kind == ReminderKind.PROGRAMME && it.refId == id },
                    onTune = onTune,
                    onSetReminder = onSetReminder,
                    onRemoveReminder = onRemoveReminder,
                    onBack = { screen = PhoneSportsScreen.HUB },
                )
            }

        PhoneSportsScreen.CALENDAR ->
            SportsCalendarPhoneRoute(
                source = source,
                preferences = preferences,
                onOpenGame = { id ->
                    gameId = id
                    screen = PhoneSportsScreen.GAME
                },
                onBack = { screen = PhoneSportsScreen.HUB },
            )

        PhoneSportsScreen.TEAM_BROWSER ->
            TeamBrowserPhoneScreen(
                onOpenTeam = { league, teamId ->
                    teamPageLeague = league
                    teamPageTeamId = teamId
                    screen = PhoneSportsScreen.TEAM_PAGE
                },
                onBack = { screen = PhoneSportsScreen.HUB },
            )

        PhoneSportsScreen.TEAM_PAGE ->
            TeamPagePhoneScreen(
                league = teamPageLeague.orEmpty(),
                teamId = teamPageTeamId.orEmpty(),
                onBack = { screen = PhoneSportsScreen.TEAM_BROWSER },
            )
    }
}

/** A game's detail: builds the detail view model for [gameId] for as long as the detail is shown. */
@Composable
private fun SportsGameRoute(
    gameId: String,
    source: SportsSource,
    preferences: LiveTvPreferences,
    playback: SportsPlaybackHelper,
    reminded: Boolean,
    onTune: (streamId: Int, channelName: String) -> Unit,
    onSetReminder: (ScheduleGameDto, String) -> Unit,
    onRemoveReminder: (gameId: String) -> Unit,
    onBack: () -> Unit,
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
    GameDetailPhoneScreen(
        viewModel = viewModel,
        playback = playback,
        reminded = reminded,
        onTune = onTune,
        onSetReminder = onSetReminder,
        onRemoveReminder = { onRemoveReminder(gameId) },
        onBack = onBack,
    )
}
