// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.cast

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.grainwave.livetv.api.LiveTvApi
import app.grainwave.livetv.hidden.HiddenChannelGate
import app.grainwave.livetv.phone.LiveCastHandoff
import app.grainwave.livetv.phone.LiveCastUi
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.repository.ChannelGroupIds
import app.grainwave.livetv.repository.ChannelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.android.R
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
 */
class AndroidLiveCastUi(
    private val castSessionManager: SiloCastSessionManager,
    private val siloCastController: SiloCastController,
    private val serverRegistry: ServerRegistry,
    private val liveTvApi: LiveTvApi,
    private val channelRepository: ChannelRepository,
    private val hiddenGate: HiddenChannelGate? = null,
) : LiveCastUi {
    // Silo LAN TV casting runs on NSD/TLS-PSK even on devices without Play Services;
    // Google Cast discovery is a safe no-op when Play Services is absent.
    override val isAvailable: Boolean = true

    private sealed interface ArmedTarget {
        val name: String

        data class SiloTv(val target: SiloCastTarget) : ArmedTarget {
            override val name: String get() = target.name
        }

        data class GoogleCast(val routeId: String, override val name: String) : ArmedTarget
    }

    private var armed by mutableStateOf<ArmedTarget?>(null)
    private val castMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // The HLS session the Cast receiver is pulling. It is ended before the next one is issued and
    // when casting stops, so the gateway never holds a slot for a channel nobody is watching.
    @Volatile
    private var lastHlsUrl: String? = null

    override val activeTargetName: String? get() = armed?.name

    private suspend fun endLastHls() {
        val url = lastHlsUrl ?: return
        lastHlsUrl = null
        liveTvApi.endHlsSession(url)
    }

    private suspend fun launchOnSiloTv(target: SiloCastTarget, channel: LiveChannel): Boolean =
        try {
            siloCastController.launchLiveChannel(target, channel.id, channel.name.ifBlank { null })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            false
        }

    /** Frees the previous HLS session, then issues and loads this channel on the Google Cast route. */
    private suspend fun launchOnGoogleCast(routeId: String, channel: LiveChannel): LiveCastStreamOutcome {
        endLastHls()
        val result = withContext(Dispatchers.IO) { liveTvApi.stream(channelId = channel.id, hls = true) }
        val outcome = classifyLiveStreamResult(result)
        if (outcome is LiveCastStreamOutcome.Ready) {
            lastHlsUrl = outcome.streamUrl
            val logoUrl = channelRepository
                .channelsForGroup(ChannelGroupIds.ALL)
                .firstOrNull { it.channelId == channel.id.toString() }
                ?.logoUrl
            castSessionManager.selectRouteForLive(
                routeId = routeId,
                spec = CastLiveSpec(
                    channelId = channel.id,
                    title = channel.name.ifBlank { channel.id.toString() },
                    streamUrl = outcome.streamUrl,
                    logoUrl = logoUrl,
                ),
            )
        }
        return outcome
    }

    override suspend fun castChannel(channel: LiveChannel): Boolean = castMutex.withLock {
        if (hiddenGate != null && !hiddenGate.allows(channel)) return@withLock false
        when (val target = armed) {
            null -> false
            is ArmedTarget.SiloTv -> launchOnSiloTv(target.target, channel)
            is ArmedTarget.GoogleCast ->
                launchOnGoogleCast(target.routeId, channel) is LiveCastStreamOutcome.Ready
        }
    }

    override fun stopCasting() {
        val target = armed
        armed = null
        when (target) {
            is ArmedTarget.SiloTv -> {
                siloCastController.stopPlayback()
                siloCastController.disconnect()
            }
            is ArmedTarget.GoogleCast -> castSessionManager.disconnect()
            null -> if (castSessionManager.castState.value.isConnected) castSessionManager.disconnect()
        }
        scope.launch { castMutex.withLock { endLastHls() } }
    }

    @Composable
    override fun StatusBar(modifier: Modifier) {
        val target = armed ?: return
        val castState by castSessionManager.castState.collectAsState()
        var wasConnected by remember(target) { mutableStateOf(false) }
        // A Google Cast session ended from the device, the notification or the mini bar leaves nothing to cast to.
        LaunchedEffect(castState.isConnected, target) {
            if (target !is ArmedTarget.GoogleCast) return@LaunchedEffect
            if (castState.isConnected) {
                wasConnected = true
            } else if (wasConnected) {
                armed = null
                castMutex.withLock { endLastHls() }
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
        val coroutineScope = rememberCoroutineScope()

        // Active-scan Google Cast discovery only while the picker is visible.
        // Never disconnect an active cast session on dispose.
        DisposableEffect(castSessionManager) {
            castSessionManager.refreshRoutes()
            castSessionManager.startDiscovery()
            onDispose { castSessionManager.stopDiscovery() }
        }

        // Start NSD browsing for Silo LAN TVs; MainActivity/AppNavigation owns stopBrowsing().
        LaunchedEffect(siloCastController) {
            siloCastController.startBrowsing()
            delay(LIVE_CAST_SEARCH_TIMEOUT_MS)
            searchTimedOut = true
        }

        fun onSelectSiloTarget(target: SiloCastTarget) {
            if (busyRowKey != null) return
            errorText = null
            busyRowKey = "silo:${target.deviceId}"
            if (channel == null) {
                armed = ArmedTarget.SiloTv(target)
                busyRowKey = null
                onDismiss()
                return
            }
            coroutineScope.launch {
                if (hiddenGate != null && !hiddenGate.allows(channel)) {
                    busyRowKey = null
                    errorText = SiloCastText.Res(R.string.live_cast_error_channel_hidden)
                    return@launch
                }
                val launched = castMutex.withLock {
                    handoff?.beforeStream?.invoke()
                    launchOnSiloTv(target, channel)
                }
                busyRowKey = null
                if (launched) {
                    armed = ArmedTarget.SiloTv(target)
                    handoff?.onStarted?.invoke()
                    onDismiss()
                } else {
                    handoff?.onFailed?.invoke()
                    errorText = siloCastController.state.value.error
                        ?: SiloCastText.Res(R.string.live_cast_error_tv_launch_failed)
                }
            }
        }

        fun onSelectGoogleCastRoute(route: SiloCastRoute) {
            if (busyRowKey != null) return
            errorText = null
            busyRowKey = "cast:${route.id}"
            if (channel == null) {
                armed = ArmedTarget.GoogleCast(route.id, route.name)
                busyRowKey = null
                onDismiss()
                return
            }
            coroutineScope.launch {
                if (hiddenGate != null && !hiddenGate.allows(channel)) {
                    busyRowKey = null
                    errorText = SiloCastText.Res(R.string.live_cast_error_channel_hidden)
                    return@launch
                }
                val outcome = castMutex.withLock {
                    handoff?.beforeStream?.invoke()
                    launchOnGoogleCast(route.id, channel)
                }
                busyRowKey = null
                when (outcome) {
                    is LiveCastStreamOutcome.Ready -> {
                        armed = ArmedTarget.GoogleCast(route.id, route.name)
                        handoff?.onStarted?.invoke()
                        onDismiss()
                    }
                    LiveCastStreamOutcome.GatewayUnsupported -> {
                        handoff?.onFailed?.invoke()
                        errorText = SiloCastText.Res(R.string.live_cast_error_gateway_unsupported)
                    }
                    LiveCastStreamOutcome.Failed -> {
                        handoff?.onFailed?.invoke()
                        errorText = SiloCastText.Res(R.string.live_cast_error_stream_failed)
                    }
                }
            }
        }

        ModalBottomSheet(
            onDismissRequest = onDismiss,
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
                        onClick = onDismiss,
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
                            onDismiss()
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
