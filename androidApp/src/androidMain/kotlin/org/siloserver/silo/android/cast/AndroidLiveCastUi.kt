// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.cast

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.isEnabled
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.phone.LiveCastHandoff
import app.grainwave.livetv.phone.LiveCastUi
import app.grainwave.livetv.phone.R as PhoneLiveTvR
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.repository.ChannelRepository
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.components.SiloConfirmDialog
import org.siloserver.silo.cast.SiloCastProtocol
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.cast.SiloCastTarget
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.ServerRegistry

private const val LIVE_CAST_SEARCH_TIMEOUT_MS: Long = 8_000L

/**
 * Phone host implementation of [LiveCastUi].
 *
 * Lists both same-server Silo LAN TVs (via [SiloCastController]) and Google Cast
 * routes (via [SiloCastSessionManager]). Neither casting session is owned by the
 * live player activity, so playback continues after leaving the player screen.
 *
 * [profileGate] refuses every live launch for a profile that may not use Live TV, and a live cast
 * this phone started ends when the profile in effect stops being allowed.
 */
class AndroidLiveCastUi(
    private val castSessionManager: SiloCastSessionManager,
    private val siloCastController: SiloCastController,
    private val serverRegistry: ServerRegistry,
    private val liveTvApi: LiveTvApi,
    private val channelRepository: ChannelRepository,
    private val hiddenGate: HiddenChannelGate? = null,
    private val availabilityHolder: LiveTvAvailabilityHolder? = null,
    // Resolved here so the upstream module that builds this class needs no extra line.
    private val profileGate: LiveTvProfileGate = GlobalContext.get().get(),
) : LiveCastUi {
    // Only offer Live TV casting when a gateway is enabled (negative local channel IDs cannot be cast).
    // Defaults to true only until AndroidModule injects availabilityHolder.
    private var gatewayEnabled by mutableStateOf(availabilityHolder?.availability?.value?.isEnabled ?: true)
    override val isAvailable: Boolean get() = gatewayEnabled

    private sealed interface ArmedTarget {
        val name: String

        data class SiloTv(val target: SiloCastTarget) : ArmedTarget {
            override val name: String get() = target.name
        }

        data class GoogleCast(val routeId: String, override val name: String) : ArmedTarget
    }

    private var armed by mutableStateOf<ArmedTarget?>(null)
    @Volatile
    private var armedSiloTvSawSession: Boolean = false
    private var guidePendingReplace by mutableStateOf<SiloCastPendingReplace?>(null)
    private var activePickerCount by mutableIntStateOf(0)
    private val castMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // The HLS session the Cast receiver is pulling. It is ended before the next one is issued and
    // when casting stops, so the gateway never holds a slot for a channel nobody is watching.
    @Volatile
    private var lastHlsUrl: String? = null

    // The live channel this phone put on a Silo TV, so nothing anyone else started is stopped.
    private val ownLive = MutableStateFlow(LiveCastOwnership())

    // One stop at a time: taking a launch back and the profile watcher can both ask for the same cast.
    private val stopMutex = Mutex()

    init {
        castSessionManager.setLiveSessionEndedListener(::handleLiveSessionEnded)
        scope.launch { cleanupOrphanedHlsOnStartup() }
        availabilityHolder?.let { holder ->
            mainScope.launch {
                holder.availability.collect { state ->
                    gatewayEnabled = state.isEnabled
                }
            }
        }
        // Unconfined runs this inside each state update, so a launch that is sent and dropped again at
        // once is still seen; a dispatched collector could skip it.
        scope.launch(Dispatchers.Unconfined) {
            siloCastController.state.collect { state -> ownLive.update { it.observe(state, nowMs()) } }
        }
        mainScope.launch {
            siloCastController.state.collect(::onSiloCastStateChanged)
        }
        mainScope.launch {
            siloCastController.endedByTv.collect { onSiloCastEndedByTv() }
        }
        mainScope.launch {
            stopLiveCastsWhenDenied(
                gate = profileGate,
                running = combine(castSessionManager.castState, ownLive) { castState, own ->
                    RunningLiveCasts(googleCast = castState.isLive, siloTv = own.isRunning)
                },
                stop = ::stopForRestrictedProfile,
            )
        }
    }

    override val activeTargetName: String? get() = armed?.name

    private fun updateArmed(next: ArmedTarget?) {
        armed = next
        armedSiloTvSawSession = if (next is ArmedTarget.SiloTv) {
            val state = siloCastController.state.value
            state.connectedTarget?.deviceId == next.target.deviceId ||
                state.connectingDeviceId == next.target.deviceId
        } else {
            false
        }
        if (next !is ArmedTarget.SiloTv) {
            guidePendingReplace = null
        }
    }

    private fun onSiloCastStateChanged(state: SiloCastControllerState) {
        val target = armed as? ArmedTarget.SiloTv ?: return
        val deviceId = target.target.deviceId
        val matchesTarget = state.connectedTarget?.deviceId == deviceId ||
            state.connectingDeviceId == deviceId
        when {
            matchesTarget -> armedSiloTvSawSession = true
            state.connectedTarget != null && state.connectedTarget.deviceId != deviceId -> updateArmed(null)
            armedSiloTvSawSession && !state.hasActiveSession && !state.isConnecting -> updateArmed(null)
        }
    }

    private fun onSiloCastEndedByTv() {
        if (armed is ArmedTarget.SiloTv) {
            updateArmed(null)
        }
    }

    /** Ends only the live casts in [casts]; a movie or episode on the other target keeps playing. */
    private fun stopForRestrictedProfile(casts: RunningLiveCasts) {
        updateArmed(null)
        if (casts.googleCast) {
            castSessionManager.disconnect()
            scope.launch { castMutex.withLock { endLastHls() } }
        }
        // A profile that is allowed again before the TV answered keeps its cast.
        if (casts.siloTv) stopOwnLiveOnSiloTv { it.deviceId != null && !profileGate.isAllowedNow() }
    }

    /**
     * Stops the live channel this phone started on a Silo TV while [holds] says it has to go, then
     * lets the TV go. The stop is confirmed first, because disconnecting drops a command that is
     * still queued.
     *
     * It runs in this class's own scope and never takes [castMutex], so a cancelled launch does not
     * end it and a launch does not wait for it.
     */
    private fun stopOwnLiveOnSiloTv(holds: (LiveCastOwnership) -> Boolean) {
        mainScope.launch {
            stopMutex.withLock {
                val deviceId = ownLive.value.takeIf(holds)?.deviceId ?: return@withLock
                stopOwnLiveCast(
                    state = siloCastController.state,
                    ownership = ownLive,
                    holds = holds,
                    sendStop = siloCastController::stopPlayback,
                )
                val left = ownLive.value
                val isKept = left.deviceId != null && !holds(left)
                // Disconnecting would cancel a launch the profile in effect is allowed to make.
                val hasNewLaunch = left.launchingOn != null && profileGate.isAllowedNow()
                if (!isKept && !hasNewLaunch && left.canLetGo(siloCastController.state.value, deviceId)) {
                    siloCastController.disconnect()
                }
            }
        }
    }

    private fun nowMs(): Long = SystemClock.elapsedRealtime()

    private fun handleLiveSessionEnded(url: String) {
        if (lastHlsUrl == url) {
            lastHlsUrl = null
            if (armed is ArmedTarget.GoogleCast) {
                updateArmed(null)
            }
        }
        scope.launch {
            castMutex.withLock {
                liveTvApi.endHlsSession(url)
                castSessionManager.markLiveHlsUrlEnded(url)
            }
        }
    }

    private suspend fun cleanupOrphanedHlsOnStartup() {
        val pendingUrls = castSessionManager.pendingCleanupLiveHlsUrls()
        for (url in pendingUrls) {
            castMutex.withLock {
                liveTvApi.endHlsSession(url)
                castSessionManager.markLiveHlsUrlEnded(url)
            }
        }
        val orphanedActive = withContext(Dispatchers.Main.immediate) {
            castSessionManager.takeOrphanedActiveHlsUrlIfInactive()
        }
        if (orphanedActive != null) {
            castMutex.withLock {
                liveTvApi.endHlsSession(orphanedActive)
                castSessionManager.markLiveHlsUrlEnded(orphanedActive)
            }
        }
    }

    private suspend fun endLastHls() {
        val url = lastHlsUrl ?: return
        lastHlsUrl = null
        liveTvApi.endHlsSession(url)
        castSessionManager.markLiveHlsUrlEnded(url)
    }

    private suspend fun endHlsUrlIfCurrent(url: String) {
        if (lastHlsUrl != url) return
        lastHlsUrl = null
        liveTvApi.endHlsSession(url)
        castSessionManager.markLiveHlsUrlEnded(url)
    }

    private suspend fun releasePreviousTargetForSwitch(
        newSiloDeviceId: String? = null,
        newGoogleRouteId: String? = null,
        releaseDifferentGoogleRoute: Boolean = false,
    ) {
        val currentArmed = armed
        if (newSiloDeviceId != null) {
            if (currentArmed is ArmedTarget.GoogleCast || castSessionManager.castState.value.isLive) {
                val oldHlsUrl = lastHlsUrl
                lastHlsUrl = null
                withContext(Dispatchers.Main.immediate) { castSessionManager.disconnect() }
                if (oldHlsUrl != null) {
                    // End synchronously while holding castMutex so the slot is freed before Silo TV streams.
                    liveTvApi.endHlsSession(oldHlsUrl)
                    castSessionManager.markLiveHlsUrlEnded(oldHlsUrl)
                }
                if (currentArmed is ArmedTarget.GoogleCast) updateArmed(null)
            }
            if (currentArmed is ArmedTarget.SiloTv && currentArmed.target.deviceId != newSiloDeviceId) {
                val siloState = siloCastController.state.value
                if (siloState.isConnected) {
                    siloCastController.stopPlayback()
                }
                if (siloState.hasActiveSession || siloState.isConnecting) {
                    siloCastController.disconnect()
                }
                updateArmed(null)
            }
        } else if (newGoogleRouteId != null) {
            val siloState = siloCastController.state.value
            val siloPlayingLive = (siloState.playbackState?.contentId ?: siloState.launch?.contentId)
                ?.startsWith(SiloCastLiveLaunchPolicy.LIVE_CONTENT_ID_PREFIX) == true
            if (currentArmed is ArmedTarget.SiloTv || siloPlayingLive) {
                if (siloState.isConnected) {
                    siloCastController.stopPlayback()
                }
                if (siloState.hasActiveSession || siloState.isConnecting) {
                    siloCastController.disconnect()
                }
                if (currentArmed is ArmedTarget.SiloTv) updateArmed(null)
            }
            if (
                releaseDifferentGoogleRoute &&
                currentArmed is ArmedTarget.GoogleCast &&
                currentArmed.routeId != newGoogleRouteId
            ) {
                val oldHlsUrl = lastHlsUrl
                lastHlsUrl = null
                withContext(Dispatchers.Main.immediate) { castSessionManager.disconnect() }
                if (oldHlsUrl != null) {
                    liveTvApi.endHlsSession(oldHlsUrl)
                    castSessionManager.markLiveHlsUrlEnded(oldHlsUrl)
                }
                updateArmed(null)
            }
        }
    }

    private fun streamLimitErrorText(outcome: LiveCastStreamOutcome.StreamLimit): SiloCastText =
        when (outcome.kind) {
            LiveCastStreamLimitKind.Group ->
                SiloCastText.Res(PhoneLiveTvR.string.livetv_phone_player_error_group_limit)
            LiveCastStreamLimitKind.User ->
                SiloCastText.Res(R.string.live_cast_error_user_limit)
            LiveCastStreamLimitKind.Global ->
                SiloCastText.Res(R.string.live_cast_error_global_limit)
            LiveCastStreamLimitKind.Other ->
                SiloCastText.Res(PhoneLiveTvR.string.livetv_phone_player_error_stream_limit)
        }

    private suspend fun launchOnSiloTv(
        target: SiloCastTarget,
        channelId: Int,
        channelName: String?,
        replaceConsent: SiloCastReplaceConsent? = null,
        expectedServerId: String? = null,
    ): Boolean =
        try {
            launchLiveCastIfAllowed(
                gate = profileGate,
                launch = {
                    ownLive.update { it.launchStarting(target.deviceId) }
                    try {
                        siloCastController.launchLiveChannel(
                            target = target,
                            channelId = channelId,
                            channelName = channelName,
                            replaceConsent = replaceConsent,
                            expectedServerId = expectedServerId,
                        )
                    } finally {
                        ownLive.update { it.launchEnded(siloCastController.state.value, nowMs()) }
                    }
                },
                undo = {
                    ownLive.value.latestLaunchId?.let { launchId ->
                        stopOwnLiveOnSiloTv { it.holds(launchId) }
                    }
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            false
        }

    /** Frees the previous HLS session, then issues and loads this channel on the Google Cast route. */
    private suspend fun launchOnGoogleCast(
        routeId: String,
        channel: LiveChannel,
        shouldContinue: () -> Boolean = { true },
        onHlsUrlIssued: (String) -> Unit = {},
        onRouteSelectStarted: () -> Unit = {},
    ): LiveCastStreamOutcome {
        if (channel.id < 0) return LiveCastStreamOutcome.Failed
        if (!profileGate.allows()) return LiveCastStreamOutcome.Cancelled
        val mayContinue = { shouldContinue() && profileGate.isAllowedNow() }
        endLastHls()
        val result = withContext(Dispatchers.IO) { liveTvApi.stream(channelId = channel.id, hls = true) }
        val outcome = classifyLiveStreamResult(result)
        if (outcome is LiveCastStreamOutcome.Ready) {
            var routeStarted = false
            lastHlsUrl = outcome.streamUrl
            castSessionManager.recordPendingLiveHlsUrl(outcome.streamUrl)
            onHlsUrlIssued(outcome.streamUrl)
            try {
                if (!mayContinue()) {
                    endHlsUrlIfCurrent(outcome.streamUrl)
                    return LiveCastStreamOutcome.Cancelled
                }
                val logoUrl = channelRepository.findChannel(channel.id.toString())?.logoUrl
                if (!mayContinue()) {
                    endHlsUrlIfCurrent(outcome.streamUrl)
                    return LiveCastStreamOutcome.Cancelled
                }
                routeStarted = true
                onRouteSelectStarted()
                val loaded = castSessionManager.selectRouteForLive(
                    routeId = routeId,
                    spec = CastLiveSpec(
                        channelId = channel.id,
                        title = channel.name.ifBlank { channel.id.toString() },
                        streamUrl = outcome.streamUrl,
                        logoUrl = logoUrl,
                    ),
                )
                if (!loaded) {
                    endHlsUrlIfCurrent(outcome.streamUrl)
                    return LiveCastStreamOutcome.Failed
                }
                if (!mayContinue()) {
                    if (lastHlsUrl == outcome.streamUrl) {
                        withContext(Dispatchers.Main.immediate) { castSessionManager.disconnect() }
                    }
                    endHlsUrlIfCurrent(outcome.streamUrl)
                    return LiveCastStreamOutcome.Cancelled
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    if (routeStarted && lastHlsUrl == outcome.streamUrl) {
                        withContext(Dispatchers.Main.immediate) { castSessionManager.disconnect() }
                    }
                    endHlsUrlIfCurrent(outcome.streamUrl)
                }
                throw cancelled
            }
        }
        return outcome
    }

    override suspend fun castChannel(channel: LiveChannel): Boolean = castMutex.withLock {
        if (channel.id < 0) return@withLock false
        if (!profileGate.allows()) return@withLock false
        if (hiddenGate != null && !hiddenGate.allows(channel)) return@withLock false
        when (val target = armed) {
            null -> false
            is ArmedTarget.SiloTv -> {
                val launched = launchOnSiloTv(target.target, channel.id, channel.name.ifBlank { null })
                if (launched) {
                    guidePendingReplace = null
                    true
                } else {
                    val pending = siloCastController.state.value.pendingReplace
                    if (pending != null && pending.liveRequest?.channelId == channel.id) {
                        // Keep pendingReplace alive so StatusBar can show the replace confirmation dialog.
                        guidePendingReplace = pending
                        true
                    } else {
                        guidePendingReplace = null
                        false
                    }
                }
            }
            is ArmedTarget.GoogleCast -> {
                guidePendingReplace = null
                launchOnGoogleCast(target.routeId, channel) is LiveCastStreamOutcome.Ready
            }
        }
    }

    override fun stopCasting() {
        val target = armed
        updateArmed(null)
        when (target) {
            is ArmedTarget.SiloTv -> {
                val siloState = siloCastController.state.value
                if (siloState.isConnected) {
                    siloCastController.stopPlayback()
                }
                if (siloState.hasActiveSession || siloState.isConnecting) {
                    siloCastController.disconnect()
                }
            }
            is ArmedTarget.GoogleCast -> castSessionManager.disconnect()
            null -> {
                val castState = castSessionManager.castState.value
                if (castState.isConnected || castState.isLive) {
                    castSessionManager.disconnect()
                }
            }
        }
        scope.launch { castMutex.withLock { endLastHls() } }
    }

    /** The guide's "replace what is playing" answer, sent like any other launch so it is checked again. */
    private fun confirmGuideReplace(pending: SiloCastPendingReplace) {
        val live = pending.liveRequest ?: return
        siloCastController.cancelReplace()
        scope.launch {
            castMutex.withLock {
                launchOnSiloTv(
                    target = pending.target,
                    channelId = live.channelId,
                    channelName = live.channelName,
                    replaceConsent = pending.consent,
                    expectedServerId = live.serverId,
                )
            }
        }
    }

    @Composable
    override fun StatusBar(modifier: Modifier) {
        val target = armed ?: return
        val siloCastState by siloCastController.state.collectAsState()
        LaunchedEffect(guidePendingReplace, siloCastState.pendingReplace) {
            val expected = guidePendingReplace ?: return@LaunchedEffect
            if (siloCastState.pendingReplace !== expected) {
                guidePendingReplace = null
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(start = 16.dp, end = 4.dp),
        ) {
            Icon(
                imageVector = if (target is ArmedTarget.SiloTv) Icons.Outlined.Tv else Icons.Rounded.Cast,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.live_cast_status_casting, target.name),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp),
            )
            TextButton(onClick = ::stopCasting) {
                Text(stringResource(CommonR.string.cast_stopCasting))
            }
        }

        val pendingGuideReplace = if (activePickerCount == 0) {
            guidePendingReplace?.takeIf { siloCastState.pendingReplace === it }
        } else {
            null
        }
        pendingGuideReplace?.let { pending ->
            val replaceText = SiloCastResourceReplaceText(LocalResources.current)
            SiloConfirmDialog(
                title = stringResource(CommonR.string.remote_replace_title),
                body = pending.message(replaceText),
                confirmLabel = pending.confirmLabel(replaceText),
                dismissLabel = stringResource(CommonR.string.common_cancel),
                destructive = false,
                onConfirm = {
                    guidePendingReplace = null
                    confirmGuideReplace(pending)
                },
                onDismiss = {
                    guidePendingReplace = null
                    siloCastController.cancelReplace()
                },
            )
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun TargetPicker(channel: LiveChannel?, handoff: LiveCastHandoff?, onDismiss: () -> Unit) {
        val castState by castSessionManager.castState.collectAsState()
        val googleCastRoutes by castSessionManager.availableRoutes.collectAsState()
        val siloCastState by siloCastController.state.collectAsState()
        val activeServer = serverRegistry.activeEntry.collectAsState().value
        val activeServerId = activeServer?.id
        val activeServerIdentity = activeServer?.verifiedServerId

        val siloTargets = remember(siloCastState.targets) {
            filterLiveCastTargets(siloCastState.targets)
        }
        val hasAnyTargets = siloTargets.isNotEmpty() || googleCastRoutes.isNotEmpty()

        var searchTimedOut by remember { mutableStateOf(false) }
        var busyRowKey by remember { mutableStateOf<String?>(null) }
        var errorText by remember { mutableStateOf<SiloCastText?>(null) }
        var dismissed by remember { mutableStateOf(false) }
        val dismissedRef = remember { AtomicBoolean(false) }
        var handoffPending by remember { mutableStateOf(false) }
        var launchedChannelId by remember { mutableStateOf<Int?>(null) }
        var expectedReplacePrompt by remember { mutableStateOf<SiloCastPendingReplace?>(null) }
        val currentHandoff by rememberUpdatedState(handoff)
        val coroutineScope = rememberCoroutineScope()

        fun succeedHandoff() {
            if (handoffPending) {
                handoffPending = false
                currentHandoff?.onStarted?.invoke()
            }
        }

        fun failHandoff() {
            if (handoffPending) {
                handoffPending = false
                currentHandoff?.onFailed?.invoke()
            }
        }

        fun clearMatchingReplace() {
            val expected = expectedReplacePrompt
            expectedReplacePrompt = null
            val active = siloCastController.state.value.pendingReplace ?: return
            val matchesExpected = expected != null && active === expected
            val matchesChannel = launchedChannelId != null && active.liveRequest?.channelId == launchedChannelId
            if (matchesExpected || matchesChannel) {
                siloCastController.cancelReplace()
            }
        }

        // Active-scan Google Cast discovery only while the picker is visible.
        // Never disconnect an active cast session on dispose.
        DisposableEffect(castSessionManager) {
            activePickerCount += 1
            castSessionManager.refreshRoutes()
            castSessionManager.startDiscovery()
            onDispose {
                activePickerCount = (activePickerCount - 1).coerceAtLeast(0)
                dismissed = true
                dismissedRef.set(true)
                clearMatchingReplace()
                failHandoff()
                castSessionManager.stopDiscovery()
            }
        }

        // Start NSD browsing for Silo LAN TVs; MainActivity/AppNavigation owns stopBrowsing().
        LaunchedEffect(siloCastController) {
            siloCastController.startBrowsing()
            delay(LIVE_CAST_SEARCH_TIMEOUT_MS)
            searchTimedOut = true
        }

        // Only show replace prompts produced by this picker session.
        val pendingLiveReplace = expectedReplacePrompt?.let { expected ->
            siloCastState.pendingReplace?.takeIf {
                it === expected && channel != null && it.liveRequest?.channelId == channel.id
            }
        }

        // If the TV disconnects or drops pendingReplace while the dialog is up, complete handoff failure.
        LaunchedEffect(expectedReplacePrompt, siloCastState.pendingReplace) {
            val expected = expectedReplacePrompt ?: return@LaunchedEffect
            if (siloCastState.pendingReplace !== expected) {
                expectedReplacePrompt = null
                errorText = siloCastState.error
                    ?: SiloCastText.Res(R.string.live_cast_error_tv_launch_failed)
                failHandoff()
            }
        }

        fun dismissPicker() {
            dismissed = true
            dismissedRef.set(true)
            clearMatchingReplace()
            failHandoff()
            onDismiss()
        }

        fun handleSiloLaunchResult(target: SiloCastTarget, targetChannel: LiveChannel, launched: Boolean) {
            if (dismissed || dismissedRef.get()) {
                clearMatchingReplace()
                failHandoff()
                return
            }
            if (launched) {
                updateArmed(ArmedTarget.SiloTv(target))
                expectedReplacePrompt = null
                succeedHandoff()
                dismissed = true
                dismissedRef.set(true)
                onDismiss()
            } else {
                val currentPending = siloCastController.state.value.pendingReplace
                if (currentPending != null && currentPending.liveRequest?.channelId == targetChannel.id) {
                    // TV requires replace confirmation; the dialog below handles retry or cancel.
                    expectedReplacePrompt = currentPending
                } else {
                    failHandoff()
                    errorText = siloCastController.state.value.error
                        ?: SiloCastText.Res(R.string.live_cast_error_tv_launch_failed)
                }
            }
        }

        fun onConfirmReplace(pending: SiloCastPendingReplace) {
            val targetChannel = channel ?: return
            val live = pending.liveRequest ?: return
            if (busyRowKey != null || dismissed || dismissedRef.get()) return
            errorText = null
            busyRowKey = "silo:${pending.target.deviceId}"
            expectedReplacePrompt = null
            guidePendingReplace = null
            siloCastController.cancelReplace()
            coroutineScope.launch {
                try {
                    if (!profileGate.allows()) {
                        failHandoff()
                        errorText = SiloCastText.Res(R.string.live_cast_error_profile_blocked)
                        return@launch
                    }
                    if (hiddenGate != null && !hiddenGate.allows(targetChannel)) {
                        failHandoff()
                        errorText = SiloCastText.Res(R.string.live_cast_error_channel_hidden)
                        return@launch
                    }
                    val launched = castMutex.withLock {
                        if (dismissedRef.get()) return@withLock false
                        launchedChannelId = live.channelId
                        launchOnSiloTv(
                            target = pending.target,
                            channelId = live.channelId,
                            channelName = live.channelName,
                            replaceConsent = pending.consent,
                            expectedServerId = live.serverId,
                        )
                    }
                    handleSiloLaunchResult(pending.target, targetChannel, launched)
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable) {
                        clearMatchingReplace()
                        failHandoff()
                    }
                    throw cancelled
                } finally {
                    busyRowKey = null
                    launchedChannelId = null
                }
            }
        }

        fun onCancelReplace() {
            clearMatchingReplace()
            errorText = null
            failHandoff()
        }

        fun onSelectSiloTarget(target: SiloCastTarget) {
            if (busyRowKey != null || dismissed || dismissedRef.get()) return
            errorText = null
            guidePendingReplace = null
            busyRowKey = "silo:${target.deviceId}"
            if (channel == null) {
                coroutineScope.launch {
                    try {
                        castMutex.withLock {
                            if (dismissedRef.get()) return@withLock
                            releasePreviousTargetForSwitch(newSiloDeviceId = target.deviceId)
                        }
                        if (!dismissedRef.get()) {
                            updateArmed(ArmedTarget.SiloTv(target))
                            dismissPicker()
                        }
                    } finally {
                        busyRowKey = null
                    }
                }
                return
            }
            if (channel.id < 0) {
                errorText = SiloCastText.Res(R.string.live_cast_error_stream_failed)
                busyRowKey = null
                return
            }
            coroutineScope.launch {
                try {
                    if (!profileGate.allows()) {
                        errorText = SiloCastText.Res(R.string.live_cast_error_profile_blocked)
                        return@launch
                    }
                    if (hiddenGate != null && !hiddenGate.allows(channel)) {
                        errorText = SiloCastText.Res(R.string.live_cast_error_channel_hidden)
                        return@launch
                    }
                    val launched = castMutex.withLock {
                        if (dismissedRef.get()) return@withLock false
                        releasePreviousTargetForSwitch(newSiloDeviceId = target.deviceId)
                        if (currentHandoff != null) {
                            handoffPending = true
                            currentHandoff?.beforeStream?.invoke()
                        }
                        if (dismissedRef.get()) return@withLock false
                        launchedChannelId = channel.id
                        launchOnSiloTv(target, channel.id, channel.name.ifBlank { null })
                    }
                    handleSiloLaunchResult(target, channel, launched)
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable) {
                        clearMatchingReplace()
                        failHandoff()
                    }
                    throw cancelled
                } finally {
                    busyRowKey = null
                    launchedChannelId = null
                }
            }
        }

        fun onSelectGoogleCastRoute(route: SiloCastRoute) {
            if (busyRowKey != null || dismissed || dismissedRef.get()) return
            errorText = null
            guidePendingReplace = null
            busyRowKey = "cast:${route.id}"
            if (channel == null) {
                coroutineScope.launch {
                    try {
                        castMutex.withLock {
                            if (dismissedRef.get()) return@withLock
                            releasePreviousTargetForSwitch(
                                newGoogleRouteId = route.id,
                                releaseDifferentGoogleRoute = true,
                            )
                        }
                        if (!dismissedRef.get()) {
                            updateArmed(ArmedTarget.GoogleCast(route.id, route.name))
                            dismissPicker()
                        }
                    } finally {
                        busyRowKey = null
                    }
                }
                return
            }
            if (channel.id < 0) {
                errorText = SiloCastText.Res(R.string.live_cast_error_stream_failed)
                busyRowKey = null
                return
            }
            var issuedHlsUrl: String? = null
            var didSelectRoute = false
            var handoffSucceeded = false
            coroutineScope.launch {
                try {
                    if (!profileGate.allows()) {
                        errorText = SiloCastText.Res(R.string.live_cast_error_profile_blocked)
                        return@launch
                    }
                    if (hiddenGate != null && !hiddenGate.allows(channel)) {
                        errorText = SiloCastText.Res(R.string.live_cast_error_channel_hidden)
                        return@launch
                    }
                    val outcome = castMutex.withLock {
                        if (dismissedRef.get()) return@withLock null
                        releasePreviousTargetForSwitch(newGoogleRouteId = route.id)
                        if (currentHandoff != null) {
                            handoffPending = true
                            currentHandoff?.beforeStream?.invoke()
                        }
                        if (dismissedRef.get()) return@withLock null
                        launchOnGoogleCast(
                            routeId = route.id,
                            channel = channel,
                            shouldContinue = { !dismissedRef.get() },
                            onHlsUrlIssued = { issuedHlsUrl = it },
                            onRouteSelectStarted = { didSelectRoute = true },
                        )
                    }
                    if (outcome == null || outcome is LiveCastStreamOutcome.Cancelled || dismissedRef.get()) {
                        val urlToClean = issuedHlsUrl
                        if (!handoffSucceeded && urlToClean != null) {
                            val disconnectRoute = didSelectRoute
                            scope.launch {
                                castMutex.withLock {
                                    if (lastHlsUrl == urlToClean) {
                                        if (disconnectRoute && castSessionManager.castState.value.isLive) {
                                            withContext(Dispatchers.Main.immediate) { castSessionManager.disconnect() }
                                        }
                                        endHlsUrlIfCurrent(urlToClean)
                                    }
                                }
                            }
                        }
                        failHandoff()
                        return@launch
                    }
                    when (outcome) {
                        is LiveCastStreamOutcome.Ready -> {
                            updateArmed(ArmedTarget.GoogleCast(route.id, route.name))
                            handoffSucceeded = true
                            succeedHandoff()
                            dismissed = true
                            dismissedRef.set(true)
                            onDismiss()
                        }
                        LiveCastStreamOutcome.GatewayUnsupported -> {
                            failHandoff()
                            errorText = SiloCastText.Res(R.string.live_cast_error_gateway_unsupported)
                        }
                        is LiveCastStreamOutcome.StreamLimit -> {
                            failHandoff()
                            errorText = streamLimitErrorText(outcome)
                        }
                        LiveCastStreamOutcome.Cancelled,
                        LiveCastStreamOutcome.Failed,
                        -> {
                            failHandoff()
                            errorText = SiloCastText.Res(R.string.live_cast_error_stream_failed)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    val urlToClean = issuedHlsUrl
                    if (!handoffSucceeded && urlToClean != null) {
                        val disconnectRoute = didSelectRoute
                        scope.launch {
                            castMutex.withLock {
                                if (lastHlsUrl == urlToClean) {
                                    if (disconnectRoute && castSessionManager.castState.value.isLive) {
                                        withContext(Dispatchers.Main.immediate) { castSessionManager.disconnect() }
                                    }
                                    endHlsUrlIfCurrent(urlToClean)
                                }
                            }
                        }
                    }
                    withContext(NonCancellable) {
                        failHandoff()
                    }
                    throw cancelled
                } finally {
                    busyRowKey = null
                }
            }
        }

        ModalBottomSheet(
            onDismissRequest = ::dismissPicker,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp),
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    TextButton(
                        onClick = ::dismissPicker,
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) {
                        Text(stringResource(CommonR.string.common_done))
                    }
                    Text(
                        text = stringResource(CommonR.string.cast_picker_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                when {
                    hasAnyTargets -> {
                        if (siloTargets.isNotEmpty()) {
                            LiveCastSectionLabel(stringResource(R.string.live_cast_picker_silo_tvs))
                            siloTargets.forEach { target ->
                                val needsUpdate = target.version < SiloCastProtocol.version
                                val targetsActiveServer = AndroidServerRegistry.serversMatch(
                                    target.serverId,
                                    target.serverIdentity,
                                    activeServerId,
                                    activeServerIdentity,
                                )
                                val rowKey = "silo:${target.deviceId}"
                                val isBusy = busyRowKey == rowKey ||
                                    siloCastState.connectingDeviceId == target.deviceId
                                val subtitle: Pair<String, Color>? = when {
                                    needsUpdate ->
                                        stringResource(CommonR.string.cast_picker_updateTv) to
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                    target.isPlaying ->
                                        stringResource(CommonR.string.cast_picker_playingNow) to
                                            MaterialTheme.colorScheme.primary
                                    targetsActiveServer && target.serverName != null ->
                                        target.serverName!! to MaterialTheme.colorScheme.onSurfaceVariant
                                    target.serverId != null && !targetsActiveServer ->
                                        stringResource(CommonR.string.cast_picker_temporaryServer) to
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                    else -> null
                                }
                                LiveCastPickerRow(
                                    icon = Icons.Outlined.Tv,
                                    title = target.name,
                                    subtitle = subtitle?.first,
                                    subtitleColor = subtitle?.second ?: MaterialTheme.colorScheme.onSurfaceVariant,
                                    enabled = !needsUpdate && busyRowKey == null,
                                    isBusy = isBusy,
                                    isSelected = false,
                                    onClick = { onSelectSiloTarget(target) },
                                )
                            }
                        }

                        if (googleCastRoutes.isNotEmpty()) {
                            if (siloTargets.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                            LiveCastSectionLabel(stringResource(R.string.live_cast_picker_chromecast))
                            googleCastRoutes.forEach { route ->
                                val rowKey = "cast:${route.id}"
                                val isBusy = busyRowKey == rowKey || route.isConnecting
                                LiveCastPickerRow(
                                    icon = Icons.Rounded.Cast,
                                    title = route.name,
                                    subtitle = if (route.isConnecting) {
                                        stringResource(CommonR.string.cast_picker_connecting)
                                    } else {
                                        null
                                    },
                                    subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    enabled = busyRowKey == null,
                                    isBusy = isBusy,
                                    isSelected = route.isSelected,
                                    onClick = { onSelectGoogleCastRoute(route) },
                                )
                            }
                        }
                    }

                    searchTimedOut -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Tv,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = stringResource(R.string.live_cast_picker_none_found),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(R.string.live_cast_picker_none_found_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    else -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = stringResource(R.string.live_cast_picker_searching),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (castState.isConnected || armed != null) {
                    TextButton(
                        onClick = {
                            stopCasting()
                            dismissPicker()
                        },
                        modifier = Modifier
                            .align(Alignment.End)
                            .padding(top = 4.dp),
                    ) {
                        Text(
                            text = stringResource(CommonR.string.cast_stopCasting),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                errorText?.let { error ->
                    Text(
                        text = error.resolve(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        }

        pendingLiveReplace?.let { pending ->
            val replaceText = SiloCastResourceReplaceText(LocalResources.current)
            SiloConfirmDialog(
                title = stringResource(CommonR.string.remote_replace_title),
                body = pending.message(replaceText),
                confirmLabel = pending.confirmLabel(replaceText),
                dismissLabel = stringResource(CommonR.string.common_cancel),
                destructive = false,
                onConfirm = { onConfirmReplace(pending) },
                onDismiss = ::onCancelReplace,
            )
        }
    }
}

@Composable
private fun LiveCastSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

@Composable
private fun LiveCastPickerRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    subtitleColor: Color,
    enabled: Boolean,
    isBusy: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(38.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                )
            }
        }

        if (isBusy) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        } else if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(CommonR.string.player_menu_selected),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
