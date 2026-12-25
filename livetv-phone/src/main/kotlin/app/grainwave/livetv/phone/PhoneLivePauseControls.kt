// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.grainwave.livetv.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvPlayerDisc
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftLostReason
import app.grainwave.livetv.player.formatPlaybackTime
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** Seek step of the back and forward buttons, in milliseconds. */
private const val LIVE_SEEK_STEP_MS: Long = 10_000L

private const val MINUTE_MS: Long = 60_000L

/** Two clock readings this close are the same moment, whatever minute each falls in. */
private const val SAME_MOMENT_MS: Long = 2_000L

private val TRANSPORT_STATUS_GAP = 4.dp

/** How far behind live the viewer is, or null when there is no paused stream to seek in. */
internal fun LiveTimeshift.behindMsOrNull(): Long? = when (this) {
    is LiveTimeshift.Paused -> behindMs
    is LiveTimeshift.BehindLive -> behindMs
    LiveTimeshift.Unavailable,
    LiveTimeshift.Live,
    is LiveTimeshift.Switching,
    is LiveTimeshift.Lost,
    -> null
}

/**
 * What the pause controls look like: [LiveTimeshift] without the time behind live, which changes every
 * second and would recompose everything that reads it.
 */
internal enum class LivePauseMode {
    UNAVAILABLE,
    LIVE,
    SWITCHING_PAUSED,
    SWITCHING_RESUMING,
    PAUSED,
    BEHIND_LIVE,
    LOST_EXPIRED,
    LOST_FAILED,
    ;

    /** The pause has ended by itself and the viewer has to go back to live. */
    val isLost: Boolean
        get() = this == LOST_EXPIRED || this == LOST_FAILED

    /** There is a paused stream to seek in. */
    val isSeekable: Boolean
        get() = this == PAUSED || this == BEHIND_LIVE

    /** The picture is frozen or gone, so the controls must stay up until the viewer acts. */
    val holdsControls: Boolean
        get() = this == SWITCHING_PAUSED || this == SWITCHING_RESUMING || this == PAUSED || isLost
}

internal fun LiveTimeshift.toPauseMode(): LivePauseMode = when (this) {
    LiveTimeshift.Unavailable -> LivePauseMode.UNAVAILABLE
    LiveTimeshift.Live -> LivePauseMode.LIVE
    is LiveTimeshift.Switching ->
        if (resumeRequested) LivePauseMode.SWITCHING_RESUMING else LivePauseMode.SWITCHING_PAUSED
    is LiveTimeshift.Paused -> LivePauseMode.PAUSED
    is LiveTimeshift.BehindLive -> LivePauseMode.BEHIND_LIVE
    is LiveTimeshift.Lost -> when (reason) {
        LiveTimeshiftLostReason.EXPIRED -> LivePauseMode.LOST_EXPIRED
        LiveTimeshiftLostReason.FAILED -> LivePauseMode.LOST_FAILED
    }
}

/**
 * The broadcast time of the picture on screen, or null while it is the live one.
 *
 * It only changes when the picture moves into another minute, which is when its programme can change.
 * The wall clock is read with each `behindMs`, because both advance together while paused.
 */
internal fun Flow<LiveTimeshift>.watchedUtcMs(): Flow<Long?> = flow<Long?> {
    var frozenAtMs: Long? = null
    collect { timeshift ->
        val nowMs = System.currentTimeMillis()
        frozenAtMs = if (timeshift is LiveTimeshift.Switching) frozenAtMs ?: nowMs else null
        emit(timeshift.behindMsOrNull()?.let { nowMs - it } ?: frozenAtMs)
    }
}.distinctUntilChanged { old, new ->
    if (old == null || new == null) {
        old == new
    } else {
        old / MINUTE_MS == new / MINUTE_MS || abs(new - old) < SAME_MOMENT_MS
    }
}

/** [watchedUtcMs] of [timeshift], or [nowUtcMs] while the picture is live. */
@Composable
internal fun rememberWatchedUtcMs(timeshift: Flow<LiveTimeshift>, nowUtcMs: Long): Long {
    val watchedUtcMs by remember(timeshift) { timeshift.watchedUtcMs() }.collectAsState(initial = null)
    return watchedUtcMs ?: nowUtcMs
}

/**
 * The programmes seen so far for one channel.
 *
 * The guide only holds the current window, so a pause that crosses into the next window would
 * otherwise lose the programme being watched.
 */
internal class ProgrammeHistory {
    private var seen: List<GuideProgrammeDto> = emptyList()

    /** Returns [programmes] preceded by the earlier ones already seen, and remembers them all. */
    fun including(programmes: List<GuideProgrammeDto>): List<GuideProgrammeDto> {
        val firstStartMs = programmes.firstNotNullOfOrNull { parseGuideInstantMs(it.start) }
        val earlier = if (firstStartMs == null) {
            seen
        } else {
            seen.filter { programme ->
                parseGuideInstantMs(programme.end)?.let { it <= firstStartMs } == true
            }
        }
        return (earlier + programmes).also { seen = it }
    }
}

/** [programmes] preceded by the earlier ones already seen for [channelId]; see [ProgrammeHistory]. */
@Composable
internal fun rememberProgrammesWithHistory(
    channelId: Int?,
    programmes: List<GuideProgrammeDto>,
): List<GuideProgrammeDto> {
    val history = remember(channelId) { ProgrammeHistory() }
    return remember(history, programmes) { history.including(programmes) }
}

/**
 * Lays out the live controls so no part can cover another.
 *
 * [transport] sits at the middle of the screen with [status] below it, and moves up only as far as
 * [bottomBar] needs. [status] always takes its space but shows only when [statusVisible], so the
 * transport does not move when a pause starts. When the window is too short for everything,
 * [bottomBar] gets the height that is left and must scroll.
 */
@Composable
internal fun LiveControlsLayout(
    topBar: @Composable () -> Unit,
    transport: @Composable () -> Unit,
    status: @Composable () -> Unit,
    statusVisible: Boolean,
    bottomBar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(topBar, transport, status, bottomBar),
        modifier = modifier,
    ) { (topSlot, transportSlot, statusSlot, bottomSlot), constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = constraints.copy(minWidth = 0, minHeight = 0)

        val top = topSlot.firstOrNull()?.measure(loose)
        val topHeight = top?.height ?: 0
        val centre = transportSlot.firstOrNull()?.measure(loose)
        val centreHeight = centre?.height ?: 0
        val below = statusSlot.firstOrNull()?.measure(loose)
        val belowHeight = below?.let { it.height + TRANSPORT_STATUS_GAP.roundToPx() } ?: 0

        val middleHeight = centreHeight + belowHeight
        val bottom = bottomSlot.firstOrNull()?.measure(
            loose.copy(maxHeight = (height - topHeight - middleHeight).coerceAtLeast(0)),
        )
        val lowestCentreY = (height - (bottom?.height ?: 0) - middleHeight).coerceAtLeast(topHeight)
        val centreY = ((height - centreHeight) / 2).coerceIn(topHeight, lowestCentreY)

        layout(width, height) {
            top?.place(0, 0)
            bottom?.place(0, height - bottom.height)
            centre?.place((width - centre.width) / 2, centreY)
            if (statusVisible) {
                below?.place((width - below.width) / 2, centreY + middleHeight - below.height)
            }
        }
    }
}

/** Back 10 s, play/pause and forward 10 s, or the end-of-pause card. Nothing when pausing is unavailable. */
@Composable
internal fun LivePauseTransport(
    mode: LivePauseMode,
    timeshift: StateFlow<LiveTimeshift>,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onGoLive: () -> Unit,
) {
    when (mode) {
        LivePauseMode.UNAVAILABLE -> Unit
        LivePauseMode.LOST_EXPIRED ->
            LivePauseLostCard(message = stringResource(R.string.livetv_phone_player_pause_ended), onGoLive = onGoLive)
        LivePauseMode.LOST_FAILED ->
            LivePauseLostCard(message = stringResource(R.string.livetv_phone_player_playback_stopped), onGoLive = onGoLive)
        LivePauseMode.LIVE,
        LivePauseMode.SWITCHING_PAUSED,
        LivePauseMode.SWITCHING_RESUMING,
        LivePauseMode.PAUSED,
        LivePauseMode.BEHIND_LIVE,
        -> {
            val atLiveEdge by remember(timeshift) {
                timeshift.map { it.behindMsOrNull() == 0L }.distinctUntilChanged()
            }.collectAsState(initial = false)
            Row(
                modifier = Modifier.livePauseInsets(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiveSeekSlot(
                    visible = mode.isSeekable,
                    icon = Icons.Filled.Replay10,
                    label = stringResource(R.string.livetv_phone_player_back_10),
                    onClick = { onSeek(-LIVE_SEEK_STEP_MS) },
                )
                LivePlayPauseDisc(mode = mode, onToggle = onToggle)
                LiveSeekSlot(
                    visible = mode.isSeekable,
                    enabled = !atLiveEdge,
                    icon = Icons.Filled.Forward10,
                    label = stringResource(R.string.livetv_phone_player_forward_10),
                    onClick = { onSeek(LIVE_SEEK_STEP_MS) },
                )
            }
        }
    }
}

@Composable
private fun LivePlayPauseDisc(
    mode: LivePauseMode,
    onToggle: () -> Unit,
) {
    val starting = mode == LivePauseMode.SWITCHING_RESUMING
    val paused = mode.holdsControls
    val showsPlay = paused && !starting
    val playbackState = stringResource(
        when {
            starting -> R.string.livetv_phone_player_state_starting
            paused -> R.string.livetv_phone_player_state_paused
            else -> R.string.livetv_phone_player_state_playing
        },
    )
    LiveTvPlayerDisc(
        contentDescription = stringResource(
            if (showsPlay) R.string.livetv_phone_player_play else R.string.livetv_phone_player_pause,
        ),
        onClick = onToggle,
        modifier = Modifier.semantics {
            stateDescription = playbackState
            liveRegion = LiveRegionMode.Polite
        },
        size = 48.dp,
        fill = LiveTvPhoneColors.Paper,
        stroke = Color.Transparent,
    ) {
        if (starting) {
            CircularProgressIndicator(
                color = LiveTvPhoneColors.Ink,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(24.dp),
            )
        } else {
            Icon(
                imageVector = if (showsPlay) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                contentDescription = null,
                tint = LiveTvPhoneColors.Ink,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

/** A seek button that keeps its space while hidden, so the play button beside it never moves. */
@Composable
private fun LiveSeekSlot(
    visible: Boolean,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    if (!visible) {
        Spacer(modifier = Modifier.size(LiveTvPhoneDimens.TouchTargetMin))
        return
    }
    LiveTvPlayerDisc(
        contentDescription = label,
        onClick = onClick,
        // A disabled button lets taps through, and a tap on the picture hides the controls.
        modifier = if (enabled) Modifier else Modifier.pointerInput(Unit) { detectTapGestures() },
        enabled = enabled,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LiveTvPhoneColors.Paper,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** How far behind live the viewer is, and the way back. Wraps to two lines when the text is large. */
@Composable
internal fun LivePauseStatus(
    timeshift: StateFlow<LiveTimeshift>,
    onGoLive: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.livePauseInsets(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .heightIn(min = 38.dp)
                .clip(CircleShape)
                .background(LiveTvPhoneColors.PlayerSmoke)
                .padding(horizontal = 14.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            BehindLiveTime(timeshift = timeshift)
        }
        PlayerDiscPill(
            label = stringResource(R.string.livetv_phone_player_go_live),
            onClick = onGoLive,
            fill = LiveTvPhoneColors.PlayerSmoke,
        )
    }
}

/** The only part of the controls that follows the time behind live, so only this text changes every second. */
@Composable
private fun BehindLiveTime(timeshift: StateFlow<LiveTimeshift>) {
    val current by timeshift.collectAsState()
    Text(
        text = stringResource(
            R.string.livetv_phone_player_behind_live,
            formatPlaybackTime(current.behindMsOrNull() ?: 0L),
        ),
        color = LiveTvPhoneColors.Paper,
        style = LiveTvPhoneText.TimeTabular,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun LivePauseLostCard(
    message: String,
    onGoLive: () -> Unit,
) {
    val cardShape = RoundedCornerShape(LiveTvPhoneDimens.CardRadius)
    Column(
        modifier = Modifier
            .livePauseInsets()
            .clip(cardShape)
            .background(LiveTvPhoneColors.PlayerSmoke)
            .border(1.dp, LiveTvPhoneColors.PlayerPanelStroke, cardShape)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = message,
            color = LiveTvPhoneColors.Paper,
            style = LiveTvPhoneText.Body.copy(fontSize = 15.sp),
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        LiveTvActionButton(
            text = stringResource(R.string.livetv_phone_player_go_live),
            onClick = onGoLive,
            kind = LiveTvButtonKind.Primary,
            fullWidth = false,
            compact = true,
        )
    }
}

/** Shared by every part of the transport, so they stay centred on each other beside a display cutout. */
@Composable
private fun Modifier.livePauseInsets(): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(horizontal = 20.dp)
