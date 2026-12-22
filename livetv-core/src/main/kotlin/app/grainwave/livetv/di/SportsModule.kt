// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.di

import app.grainwave.livetv.api.GatewayResult
import app.grainwave.livetv.reminders.ReminderService
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.sports.FollowReminderSync
import app.grainwave.livetv.sports.SportsHubViewModel
import app.grainwave.livetv.sports.SportsPlaybackHelper
import app.grainwave.livetv.sports.SportsRepository
import app.grainwave.livetv.sports.SportsSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

private val LIVETV_SPORTS_SCOPE = named("livetv_sports_scope")

/**
 * Koin definitions for the sports layer: the v2 schedule repository, the tune/fallback helper, the
 * app-scoped [CoroutineScope] the hub polls on, and the hub ViewModel.
 *
 * Nothing here is `createdAtStart`: `LiveTvCoreModuleTest` starts the whole graph on the JVM with no
 * Android context, so `createEagerInstances()` has to instantiate nothing.
 *
 * The hub ViewModel is a `factory` with no runtime parameters. `GameDetailViewModel` is not
 * registered: it takes the game id the destination carries, so the screen builds it the way
 * `ChannelActionsViewModel` is built (`viewModel { ... }` with `koinInject` dependencies).
 */
val sportsModule: Module =
    module {
        // Hub polling failures end their job, not the host app.
        single(LIVETV_SPORTS_SCOPE) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default + liveTvScopeFailureHandler("sports"))
        }

        single<SportsSource> {
            val gatewayRepo: ChannelRepository = get()
            SportsRepository(
                api = get(),
                sessionProvider = get(),
                hiddenChannels = get(),
                dao = get(),
                gatewayScopeProvider = { gatewayRepo.currentScope() },
                availabilityHolder = get(),
            )
        }

        single { SportsPlaybackHelper(availabilityHolder = get()) }

        // Not started here: the Live TV host calls start() once Live TV is enabled for the account.
        single {
            val source: SportsSource = get()
            val playback: SportsPlaybackHelper = get()
            val reminders: ReminderService = get()
            FollowReminderSync(
                schedule = source.scheduleState,
                followedTeams = source.followedTeams,
                reminders = reminders.reminders,
                channelsFor = { gameId ->
                    when (val result = source.gameDetail(gameId)) {
                        is GatewayResult.Success -> playback.tuneOrder(result.data.channels)
                        else -> null
                    }
                },
                addReminder = { reminder -> reminders.addReminder(reminder) },
                moveReminder = { reminder, channelId -> reminders.moveReminder(reminder, channelId) },
                scope = get(LIVETV_SPORTS_SCOPE),
                sessionSignals = get<SiloSessionProvider>().sessionSignals,
                refresh = {
                    source.refreshFollowsIfDue()
                    source.refreshSchedule()
                },
            )
        }

        factory {
            SportsHubViewModel(
                repository = get(),
                preferences = get(),
                playback = get(),
                scope = get(LIVETV_SPORTS_SCOPE),
            )
        }
    }
