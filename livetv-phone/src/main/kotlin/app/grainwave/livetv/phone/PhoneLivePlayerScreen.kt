// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(UnstableApi::class)

package app.grainwave.livetv.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.player.LiveChannel
import app.grainwave.livetv.player.LiveErrorKind
import app.grainwave.livetv.player.LiveState
import app.grainwave.livetv.zap.ZapDirection
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

private const val CONTROLS_AUTO_HIDE_MS: Long = 4_000L
private val SWIPE_ZAP_THRESHOLD_DP = 48.dp

/**
 * Fullscreen landscape phone live player UI.
 *
 * - Tap toggles the overlay controls (channel name, now/next, Ch +/-, mini channel sheet, PiP).
 * - Vertical swipe up/down zaps channels.
 * - When [inPipMode] is true, all controls and sheets are hidden so only the video renders.
 */
@Composable
internal fun PhoneLivePlayerScreen(
    player: Player?,
    state: LiveState,
    previewChannel: LiveChannel?,
    channels: List<LiveChannelEntity>,
    programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
    nowUtcMs: Long,
    inPipMode: Boolean,
    pipSupported: Boolean,
    onZap: (ZapDirection) -> Unit,
    onSelectChannel: (LiveChannelEntity) -> Unit,
    onRetry: () -> Unit,
    onEnterPip: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var miniSheetVisible by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    val activeChannel = previewChannel ?: state.activeChannel()
    val channelEntity = activeChannel?.let { ch ->
        channels.firstOrNull { it.channelId == ch.id.toString() }
    }
    val programmes = activeChannel?.let { programmesByChannel[it.id].orEmpty() }.orEmpty()
    val nowNext = remember(programmes, nowUtcMs) { nowNextFor(programmes, nowUtcMs) }

    LaunchedEffect(inPipMode) {
        if (inPipMode) {
            controlsVisible = false
            miniSheetVisible = false
        }
    }

    LaunchedEffect(controlsVisible, interactionTick, miniSheetVisible, inPipMode) {
        if (controlsVisible && !miniSheetVisible && !inPipMode) {
            delay(CONTROLS_AUTO_HIDE_MS)
            controlsVisible = false
        }
    }

    val currentInPip by rememberUpdatedState(inPipMode)
    val currentOnZap by rememberUpdatedState(onZap)
    val swipeThresholdPx = with(LocalDensity.current) { SWIPE_ZAP_THRESHOLD_DP.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        if (!currentInPip) {
                            controlsVisible = !controlsVisible
                            interactionTick++
                        }
                    },
                )
            }
            .pointerInput(swipeThresholdPx) {
                var totalDrag = 0f
                var zapped = false
                detectVerticalDragGestures(
                    onDragStart = {
                        totalDrag = 0f
                        zapped = false
                    },
                    onVerticalDrag = { _, dragAmount ->
                        if (currentInPip || zapped) return@detectVerticalDragGestures
                        totalDrag += dragAmount
                        if (totalDrag <= -swipeThresholdPx) {
                            zapped = true
                            currentOnZap(ZapDirection.DOWN)
                            interactionTick++
                        } else if (totalDrag >= swipeThresholdPx) {
                            zapped = true
                            currentOnZap(ZapDirection.UP)
                            interactionTick++
                        }
                    },
                )
            },
    ) {
        AndroidView(
            factory = { context ->
                PlayerView(context).apply { useController = false }
            },
            update = { playerView ->
                playerView.player = player
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!inPipMode) {
            PlayerStatusOverlay(
                state = state,
                onRetry = onRetry,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && controlsVisible && !miniSheetVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            PlayerControlsOverlay(
                channel = activeChannel,
                channelEntity = channelEntity,
                nowNext = nowNext,
                nowUtcMs = nowUtcMs,
                pipSupported = pipSupported,
                onZapUp = {
                    onZap(ZapDirection.UP)
                    interactionTick++
                },
                onZapDown = {
                    onZap(ZapDirection.DOWN)
                    interactionTick++
                },
                onOpenChannels = {
                    miniSheetVisible = true
                    interactionTick++
                },
                onEnterPip = onEnterPip,
                onClose = onClose,
            )
        }

        AnimatedVisibility(
            visible = !inPipMode && miniSheetVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            MiniChannelSheetOverlay(
                channels = channels,
                currentChannelId = activeChannel?.id?.toString(),
                programmesByChannel = programmesByChannel,
                nowUtcMs = nowUtcMs,
                onSelectChannel = { selected ->
                    miniSheetVisible = false
                    controlsVisible = true
                    interactionTick++
                    onSelectChannel(selected)
                },
                onDismiss = {
                    miniSheetVisible = false
                    interactionTick++
                },
            )
        }
    }
}

@Composable
private fun PlayerControlsOverlay(
    channel: LiveChannel?,
    channelEntity: LiveChannelEntity?,
    nowNext: NowNext,
    nowUtcMs: Long,
    pipSupported: Boolean,
    onZapUp: () -> Unit,
    onZapDown: () -> Unit,
    onOpenChannels: () -> Unit,
    onEnterPip: () -> Unit,
    onClose: () -> Unit,
) {
    val displayNumber = channelEntity?.displayNumber?.takeIf { it.isNotBlank() }
    val channelTitle = buildString {
        if (displayNumber != null) {
            append(displayNumber)
            append(" · ")
        }
        append(channelEntity?.name ?: channel?.name?.ifBlank { channel.id.toString() }.orEmpty())
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                    ),
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) {
                Text(
                    text = stringResource(R.string.livetv_phone_player_back),
                    color = Color.White,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            channelEntity?.logoUrl?.let { logo ->
                AsyncImage(
                    model = logo,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            Text(
                text = channelTitle,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (pipSupported) {
                TextButton(onClick = onEnterPip) {
                    Text(
                        text = stringResource(R.string.livetv_phone_player_pip),
                        color = Color.White,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)),
                    ),
                )
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val nowProgramme = nowNext.now
            if (nowProgramme != null) {
                Text(
                    text = stringResource(R.string.livetv_phone_now, nowProgramme.title),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LinearProgressIndicator(
                    progress = { progressOf(nowProgramme, nowUtcMs) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val nextProgramme = nowNext.next
            if (nextProgramme != null) {
                Text(
                    text = stringResource(R.string.livetv_phone_next, nextProgramme.title),
                    color = Color.White.copy(alpha = 0.78f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onZapUp) {
                    Text(
                        text = stringResource(R.string.livetv_phone_player_ch_up),
                        color = Color.White,
                    )
                }
                OutlinedButton(onClick = onZapDown) {
                    Text(
                        text = stringResource(R.string.livetv_phone_player_ch_down),
                        color = Color.White,
                    )
                }
                Button(onClick = onOpenChannels) {
                    Text(text = stringResource(R.string.livetv_phone_player_channels))
                }
            }
        }
    }
}

@Composable
private fun PlayerStatusOverlay(
    state: LiveState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state) {
        is LiveState.Tuning -> {
            Column(
                modifier = modifier
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(color = Color.White)
                Text(
                    text = state.channel.name.ifBlank { stringResource(R.string.livetv_phone_player_tuning) },
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        is LiveState.Retrying -> {
            Column(
                modifier = modifier
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(color = Color.White)
                Text(
                    text = stringResource(R.string.livetv_phone_player_retrying, state.attempt, state.maxAttempts),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        is LiveState.Error -> {
            Column(
                modifier = modifier
                    .background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = errorMessage(state.kind),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Button(onClick = onRetry) {
                    Text(text = stringResource(R.string.livetv_phone_player_retry))
                }
            }
        }
        LiveState.Idle, is LiveState.Playing -> Unit
    }
}

@Composable
private fun MiniChannelSheetOverlay(
    channels: List<LiveChannelEntity>,
    currentChannelId: String?,
    programmesByChannel: Map<Int, List<GuideProgrammeDto>>,
    nowUtcMs: Long,
    onSelectChannel: (LiveChannelEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .clickable(onClick = onDismiss),
        )
        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(320.dp)
                .fillMaxHeight(),
            tonalElevation = 6.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.livetv_phone_player_channels),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    TextButton(onClick = onDismiss) {
                        Text(text = stringResource(R.string.livetv_phone_action_close))
                    }
                }
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(channels, key = { it.channelId }) { channel ->
                        val isSelected = channel.channelId == currentChannelId
                        val channelIdInt = channel.channelId.toIntOrNull()
                        val nowTitle = channelIdInt?.let { id ->
                            nowNextFor(programmesByChannel[id].orEmpty(), nowUtcMs).now?.title
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable { onSelectChannel(channel) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = buildString {
                                    if (channel.displayNumber.isNotBlank()) {
                                        append(channel.displayNumber)
                                        append("  ")
                                    }
                                    append(channel.name)
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!nowTitle.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = nowTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun errorMessage(kind: LiveErrorKind): String = when (kind) {
    is LiveErrorKind.StreamLimit -> stringResource(R.string.livetv_phone_player_error_stream_limit)
    LiveErrorKind.StreamUnauthorized -> stringResource(R.string.livetv_phone_player_error_unauthorized)
    LiveErrorKind.NotEnabled -> stringResource(R.string.livetv_phone_player_error_not_enabled)
    LiveErrorKind.UpstreamUnavailable -> stringResource(R.string.livetv_phone_player_error_unavailable)
    is LiveErrorKind.Unexpected -> stringResource(R.string.livetv_phone_player_error_unexpected, kind.code)
}

private fun LiveState.activeChannel(): LiveChannel? = when (this) {
    LiveState.Idle -> null
    is LiveState.Tuning -> channel
    is LiveState.Playing -> channel
    is LiveState.Retrying -> channel
    is LiveState.Error -> channel
}
