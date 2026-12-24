// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.tv.cast

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.discovery.GatewayLocator
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.repository.ChannelRepository
import app.grainwave.livetv.tv.LiveTvLaunch
import app.grainwave.livetv.tv.LiveTvRefusedLaunchEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.koinInject
import org.siloserver.silo.tv.ui.navigation.TvRoute

/** Upper bound for Live TV availability and channel-catalog validation on a cast `live_launch`. */
private const val LIVE_CAST_VALIDATE_TIMEOUT_MS = 5_000L

/**
 * Validates the active profile, Live TV availability and the requested channel against that
 * profile's gateway catalog, then routes to the fullscreen Live TV player (or replies with a wire
 * Error and shows nothing).
 *
 * It is composed at the app's root, above every screen, so it also hosts [LiveTvRefusedLaunchEffect].
 */
@Composable
internal fun TvLiveCastLaunchEffect(
    siloCastReceiver: TvSiloCastReceiver,
    navController: NavHostController,
) {
    val liveTvAvailabilityHolder: LiveTvAvailabilityHolder = koinInject()
    val liveTvGatewayLocator: GatewayLocator = koinInject()
    val liveTvChannelRepository: ChannelRepository = koinInject()
    val liveTvHiddenGate: HiddenChannelGate = koinInject()
    val liveTvProfileGate: LiveTvProfileGate = koinInject()

    LiveTvRefusedLaunchEffect { castLaunchId ->
        // A launch whose identity changed gives up its place here; only a current one is answered.
        if (siloCastReceiver.confirmLaunch(castLaunchId)) {
            val error = TvLiveCastPolicy.profileNotAllowedError()
            siloCastReceiver.rejectLaunch(castLaunchId, error.code, error.message)
        }
    }

    LaunchedEffect(siloCastReceiver) {
        siloCastReceiver.liveLaunchRequests.collect { launch ->
            handleLiveCastLaunch(
                launch = launch,
                siloCastReceiver = siloCastReceiver,
                liveTvAvailabilityHolder = liveTvAvailabilityHolder,
                liveTvGatewayLocator = liveTvGatewayLocator,
                liveTvChannelRepository = liveTvChannelRepository,
                liveTvHiddenGate = liveTvHiddenGate,
                liveTvProfileGate = liveTvProfileGate,
                navController = navController,
            )
        }
    }
}

private suspend fun handleLiveCastLaunch(
    launch: TvSiloCastReceiver.LiveLaunch,
    siloCastReceiver: TvSiloCastReceiver,
    liveTvAvailabilityHolder: LiveTvAvailabilityHolder,
    liveTvGatewayLocator: GatewayLocator,
    liveTvChannelRepository: ChannelRepository,
    liveTvHiddenGate: HiddenChannelGate,
    liveTvProfileGate: LiveTvProfileGate,
    navController: NavHostController,
) {
    if (!siloCastReceiver.confirmLaunch(launch.id)) return
    if (launch.request.channelId <= 0) {
        val error = TvLiveCastPolicy.channelNotFoundError()
        siloCastReceiver.rejectLaunch(launch.id, error.code, error.message)
        return
    }
    // A phone's lent profile is already in effect here, so this judges that one, not the TV's own.
    TvLiveCastPolicy.profileError(liveTvProfileGate)?.let { error ->
        siloCastReceiver.rejectLaunch(launch.id, error.code, error.message)
        return
    }
    val currentAvailability = liveTvAvailabilityHolder.availability.value
    val availability = if (
        TvLiveCastPolicy.shouldRefreshAvailability(
            availability = currentAvailability,
            usedBorrowedIdentity = launch.usedBorrowedIdentity,
        )
    ) {
        withTimeoutOrNull(LIVE_CAST_VALIDATE_TIMEOUT_MS) {
            runCatching { liveTvGatewayLocator.refresh() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        } ?: liveTvAvailabilityHolder.availability.value
    } else {
        currentAvailability
    }
    if (!siloCastReceiver.confirmLaunch(launch.id)) return
    TvLiveCastPolicy.availabilityError(availability)?.let { error ->
        siloCastReceiver.rejectLaunch(launch.id, error.code, error.message)
        return
    }
    val cached = withTimeoutOrNull(LIVE_CAST_VALIDATE_TIMEOUT_MS) {
        runCatching { liveTvChannelRepository.state.first() }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()
    }
    var resolved = cached?.let { snapshot ->
        TvLiveCastPolicy.resolveChannel(
            channelId = launch.request.channelId,
            requestedName = launch.request.channelName,
            knownChannels = snapshot.channels,
        )
    }
    if (resolved == null) {
        val refreshResult = withTimeoutOrNull(LIVE_CAST_VALIDATE_TIMEOUT_MS) {
            runCatching { liveTvChannelRepository.refresh() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }
        val refreshed = withTimeoutOrNull(LIVE_CAST_VALIDATE_TIMEOUT_MS) {
            runCatching { liveTvChannelRepository.state.first() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }
        resolved = refreshed?.let { snapshot ->
            TvLiveCastPolicy.resolveChannel(
                channelId = launch.request.channelId,
                requestedName = launch.request.channelName,
                knownChannels = snapshot.channels,
            )
        }
        if (resolved == null) {
            val error = TvLiveCastPolicy.channelRefreshError(refreshResult)
            siloCastReceiver.rejectLaunch(launch.id, error.code, error.message)
            return
        }
    }
    TvLiveCastPolicy.hiddenChannelError(liveTvHiddenGate, resolved)?.let {
        siloCastReceiver.rejectLaunch(launch.id, it.code, it.message)
        return
    }
    // Again, last of the suspending checks: the profile may have been restricted while they ran.
    TvLiveCastPolicy.profileError(liveTvProfileGate)?.let { error ->
        siloCastReceiver.rejectLaunch(launch.id, error.code, error.message)
        return
    }
    if (!siloCastReceiver.confirmLaunch(launch.id)) return
    LiveTvLaunch.offerChannel(
        channelId = resolved.channelId,
        channelName = resolved.name,
        castLaunchId = launch.id,
    )
    if (navController.currentDestination?.route != TvRoute.Main.route) {
        if (!navController.popBackStack(TvRoute.Main.route, inclusive = false)) {
            navController.navigate(TvRoute.Main.route) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }
}
