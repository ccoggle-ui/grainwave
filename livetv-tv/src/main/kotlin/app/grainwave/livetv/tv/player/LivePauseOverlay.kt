// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.player.LiveStreamInfo
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.player.LiveTimeshiftEvent
import app.grainwave.livetv.player.LiveTimeshiftLostReason
import app.grainwave.livetv.player.formatPlaybackTime
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogActionStyle
import app.grainwave.livetv.tv.ui.LiveTvDialogButton
import app.grainwave.livetv.tv.ui.LiveTvDialogIconButton
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvSpinner
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDialogSurface
import java.text.NumberFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** How long the pause bar stays over playing video after a key. */
internal const val LIVE_PAUSE_BAR_TIMEOUT_MS: Long = 5_000L

/** How long "Couldn't pause" and "Skipped ahead" stay up. */
internal const val LIVE_PAUSE_MESSAGE_TIMEOUT_MS: Long = 5_000L

private const val WATCHED_MINUTE_MS: Long = 60_000L

private val TOP_ROW_SPACING = 16.dp
private val ACTION_ROW_SPACING = 10.dp
private val ACTION_BUTTON_HORIZONTAL_PADDING = 18.dp

/** Test tags for the live-pause overlays. */
object LivePauseOverlayTags {
    const val BAR: String = "live_pause_bar"
    const val SEEK_BACK: String = "live_pause_seek_back"
    const val PLAY_PAUSE: String = "live_pause_play_pause"
    const val SEEK_FORWARD: String = "live_pause_seek_forward"
    const val GO_LIVE: String = "live_pause_go_live"
    const val AUDIO: String = "live_pause_audio"
    const val SUBTITLES: String = "live_pause_subtitles"
    const val FULL_QUALITY: String = "live_pause_full_quality"
    const val STREAM_INFO: String = "live_pause_stream_info"
    const val BADGE: String = "live_pause_badge"
    const val LOST: String = "live_pause_lost"
    const val MESSAGE: String = "live_pause_message"
}

/**
 * Coarse view of [LiveTimeshift] without the 1 Hz `behindMs`/`limitMs` fields, so host and screen
 * composables recompose only on mode changes while leaf overlays collect the running time directly.
 */
internal sealed interface LiveTimeshiftMode {
    data object Unavailable : LiveTimeshiftMode

    data object Live : LiveTimeshiftMode

    data class Switching(
        val resumeRequested: Boolean,
    ) : LiveTimeshiftMode

    data object Paused : LiveTimeshiftMode

    data object BehindLive : LiveTimeshiftMode

    data class Lost(
        val reason: LiveTimeshiftLostReason,
    ) : LiveTimeshiftMode
}

internal fun LiveTimeshift.toMode(): LiveTimeshiftMode =
    when (this) {
        LiveTimeshift.Unavailable -> LiveTimeshiftMode.Unavailable
        LiveTimeshift.Live -> LiveTimeshiftMode.Live
        is LiveTimeshift.Switching -> LiveTimeshiftMode.Switching(resumeRequested)
        is LiveTimeshift.Paused -> LiveTimeshiftMode.Paused
        is LiveTimeshift.BehindLive -> LiveTimeshiftMode.BehindLive
        is LiveTimeshift.Lost -> LiveTimeshiftMode.Lost(reason)
    }

internal fun LiveTimeshiftMode.isAwayFromLive(): Boolean =
    when (this) {
        LiveTimeshiftMode.Unavailable, LiveTimeshiftMode.Live -> false
        is LiveTimeshiftMode.Switching,
        LiveTimeshiftMode.Paused,
        LiveTimeshiftMode.BehindLive,
        is LiveTimeshiftMode.Lost,
        -> true
    }

internal fun LiveTimeshiftMode.hasRunningBehindTime(): Boolean =
    when (this) {
        is LiveTimeshiftMode.Switching,
        LiveTimeshiftMode.Paused,
        LiveTimeshiftMode.BehindLive,
        -> true
        LiveTimeshiftMode.Unavailable,
        LiveTimeshiftMode.Live,
        is LiveTimeshiftMode.Lost,
        -> false
    }

@Composable
internal fun rememberTimeshiftMode(timeshift: StateFlow<LiveTimeshift>): LiveTimeshiftMode {
    val modeFlow = remember(timeshift) {
        timeshift.map { it.toMode() }.distinctUntilChanged()
    }
    val initialMode = remember(timeshift) { timeshift.value.toMode() }
    return modeFlow.collectAsState(initial = initialMode).value
}

/**
 * UTC epoch time of the picture on screen: [liveNowUtcMs] at live, [switchingFrozenAtMs] while
 * freezing for the HLS handover, and `wallNowMs - behindMs` while paused or behind live.
 */
internal fun watchedUtcMsAt(
    timeshift: LiveTimeshift,
    wallNowMs: Long,
    switchingFrozenAtMs: Long,
    liveNowUtcMs: Long = wallNowMs,
): Long =
    when (timeshift) {
        LiveTimeshift.Unavailable,
        LiveTimeshift.Live,
        is LiveTimeshift.Lost,
        -> liveNowUtcMs
        is LiveTimeshift.Switching -> switchingFrozenAtMs
        is LiveTimeshift.Paused -> wallNowMs - timeshift.behindMs
        is LiveTimeshift.BehindLive -> wallNowMs - timeshift.behindMs
    }

private class ChannelProgrammeHistory {
    var spans: List<LiveProgrammeSpan> = emptyList()
}

/**
 * Parsed programmes for [channelId] preceded by ended programmes seen on the same channel in the
 * last two hours, dropped when [channelId] changes.
 */
@Composable
internal fun rememberWatchedProgrammeSpans(
    channelId: Int?,
    programmes: List<GuideProgrammeDto>,
    nowUtcMs: Long,
): List<LiveProgrammeSpan> {
    val history = remember(channelId) { ChannelProgrammeHistory() }
    return remember(history, programmes) {
        if (channelId == null) {
            emptyList()
        } else {
            mergeProgrammeHistory(
                previous = history.spans,
                incoming = programmes,
                nowMs = nowUtcMs,
            ).also { history.spans = it }
        }
    }
}

/**
 * How far behind live the picture is. The player has no figure until the switch to the paused
 * stream is done, so the seconds since the pause are counted here in the meantime.
 */
@Composable
private fun rememberBehindLiveMs(timeshiftFlow: StateFlow<LiveTimeshift>): Long {
    val timeshift by timeshiftFlow.collectAsState()
    val switching = timeshift is LiveTimeshift.Switching
    var switchingForMs by remember(switching) { mutableLongStateOf(0L) }
    LaunchedEffect(switching) {
        if (!switching) return@LaunchedEffect
        val startedAtMs = SystemClock.elapsedRealtime()
        while (true) {
            switchingForMs = SystemClock.elapsedRealtime() - startedAtMs
            delay(1_000L)
        }
    }
    return when (val current = timeshift) {
        LiveTimeshift.Unavailable, LiveTimeshift.Live, is LiveTimeshift.Lost -> 0L
        is LiveTimeshift.Switching -> switchingForMs
        is LiveTimeshift.Paused -> current.behindMs
        is LiveTimeshift.BehindLive -> current.behindMs
    }
}

/**
 * The bar along the bottom while a channel is paused or behind live: what is on, its resolution,
 * bitrate and formats, how far behind live it is, and the action row (Back 10 s, Play/Pause,
 * Forward 10 s, "Go to live", "Record" when available, "Audio", "Subtitles" when the channel has
 * text tracks, and "Full quality" while a lighter version plays). The host owns the keys and moves
 * focus between the buttons through [seekBackFocus], [playPauseFocus], [seekForwardFocus],
 * [goLiveFocus], [recordButton], [audioFocus], [subtitlesFocus] and [fullQualityFocus].
 */
@Composable
internal fun LivePauseBar(
    channelNumber: String,
    channelName: String,
    programmes: List<LiveProgrammeSpan>,
    timeshiftMode: LiveTimeshiftMode,
    timeshift: StateFlow<LiveTimeshift>,
    streamInfo: StateFlow<LiveStreamInfo?>,
    switchingFrozenAtMs: Long,
    nowUtcMs: Long,
    seekBackFocus: FocusRequester,
    onSeekBack: () -> Unit,
    playPauseFocus: FocusRequester,
    onPlayPause: () -> Unit,
    seekForwardFocus: FocusRequester,
    onSeekForward: () -> Unit,
    goLiveFocus: FocusRequester,
    onGoLive: () -> Unit,
    audioFocus: FocusRequester,
    onAudio: () -> Unit,
    clockMs: () -> Long,
    modifier: Modifier = Modifier,
    /** The record button, drawn between "Go to live" and "Audio"; null when the channel can't be recorded. */
    recordButton: (@Composable (Modifier) -> Unit)? = null,
    subtitlesFocus: FocusRequester? = null,
    /** Opens the subtitle picker; null hides the button when the channel has no text tracks. */
    onSubtitles: (() -> Unit)? = null,
    fullQualityFocus: FocusRequester? = null,
    /** Re-opens the channel live at full quality; null hides the button unless a lighter version plays. */
    onFullQuality: (() -> Unit)? = null,
) {
    val starting = timeshiftMode is LiveTimeshiftMode.Switching && timeshiftMode.resumeRequested
    val playing = timeshiftMode is LiveTimeshiftMode.BehindLive
    val pauseStateLabel = stringResource(
        when {
            starting -> R.string.livetv_player_pause_state_starting
            playing -> R.string.livetv_player_pause_state_playing
            else -> R.string.livetv_player_pause_state_paused
        },
    )
    val playPauseDescription = stringResource(
        when {
            starting -> R.string.livetv_player_pause_state_starting
            playing -> R.string.livetv_player_pause
            else -> R.string.livetv_player_play
        },
    )
    val shape = RoundedCornerShape(16.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvColors.Smoke)
            .border(1.dp, LiveTvColors.PanelStroke, shape)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .testTag(LivePauseOverlayTags.BAR),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TOP_ROW_SPACING),
            modifier = Modifier.fillMaxWidth(),
        ) {
            // The bar's live region sits on this column rather than on the row with the ticking
            // behind-live time, so TalkBack announces each state change once and never every second.
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = pauseStateLabel
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                Text(
                    text = if (channelNumber.isEmpty()) channelName else "$channelNumber  $channelName",
                    style = LiveTvType.sectionHeader().copy(fontFeatureSettings = "tnum"),
                    color = LiveTvColors.Paper,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                WatchedProgrammeTitle(
                    programmes = programmes,
                    timeshift = timeshift,
                    switchingFrozenAtMs = switchingFrozenAtMs,
                    nowUtcMs = nowUtcMs,
                    clockMs = clockMs,
                )
                StreamInfoLine(streamInfo)
            }
            // End-aligned in a slot wide enough for h:mm:ss, so a ticking time moves nothing around it.
            BehindLiveTimeText(
                timeshift = timeshift,
                modifier = Modifier.widthIn(min = 160.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ACTION_ROW_SPACING),
        ) {
            LiveTvDialogIconButton(
                contentDescription = stringResource(R.string.livetv_player_seek_back_10),
                onClick = onSeekBack,
                modifier = Modifier
                    .focusRequester(seekBackFocus)
                    .testTag(LivePauseOverlayTags.SEEK_BACK),
            ) { contentColor ->
                Icon(
                    imageVector = Icons.Rounded.Replay10,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(24.dp),
                )
            }
            LiveTvDialogIconButton(
                contentDescription = playPauseDescription,
                onClick = onPlayPause,
                modifier = Modifier
                    .focusRequester(playPauseFocus)
                    .testTag(LivePauseOverlayTags.PLAY_PAUSE),
            ) { contentColor ->
                if (starting) {
                    LiveTvSpinner(size = 22.dp, color = contentColor)
                } else {
                    Icon(
                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            LiveTvDialogIconButton(
                contentDescription = stringResource(R.string.livetv_player_seek_forward_10),
                onClick = onSeekForward,
                modifier = Modifier
                    .focusRequester(seekForwardFocus)
                    .testTag(LivePauseOverlayTags.SEEK_FORWARD),
            ) { contentColor ->
                Icon(
                    imageVector = Icons.Rounded.Forward10,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(24.dp),
                )
            }
            LiveTvDialogButton(
                label = stringResource(R.string.livetv_player_go_live),
                onClick = onGoLive,
                style = LiveTvDialogActionStyle.Primary,
                horizontalPadding = ACTION_BUTTON_HORIZONTAL_PADDING,
                modifier = Modifier
                    .focusRequester(goLiveFocus)
                    .testTag(LivePauseOverlayTags.GO_LIVE),
            )
            recordButton?.invoke(Modifier)
            LiveTvDialogButton(
                label = stringResource(R.string.livetv_player_audio),
                onClick = onAudio,
                style = LiveTvDialogActionStyle.Default,
                horizontalPadding = ACTION_BUTTON_HORIZONTAL_PADDING,
                modifier = Modifier
                    .focusRequester(audioFocus)
                    .testTag(LivePauseOverlayTags.AUDIO),
            )
            if (onSubtitles != null) {
                LiveTvDialogButton(
                    label = stringResource(R.string.livetv_player_subtitles),
                    onClick = onSubtitles,
                    style = LiveTvDialogActionStyle.Default,
                    horizontalPadding = ACTION_BUTTON_HORIZONTAL_PADDING,
                    modifier = Modifier
                        .then(if (subtitlesFocus != null) Modifier.focusRequester(subtitlesFocus) else Modifier)
                        .testTag(LivePauseOverlayTags.SUBTITLES),
                )
            }
            if (onFullQuality != null) {
                LiveTvDialogButton(
                    label = stringResource(R.string.livetv_player_full_quality),
                    onClick = onFullQuality,
                    style = LiveTvDialogActionStyle.Default,
                    horizontalPadding = ACTION_BUTTON_HORIZONTAL_PADDING,
                    modifier = Modifier
                        .then(if (fullQualityFocus != null) Modifier.focusRequester(fullQualityFocus) else Modifier)
                        .testTag(LivePauseOverlayTags.FULL_QUALITY),
                )
            }
        }
    }
}

@Composable
private fun WatchedProgrammeTitle(
    programmes: List<LiveProgrammeSpan>,
    timeshift: StateFlow<LiveTimeshift>,
    switchingFrozenAtMs: Long,
    nowUtcMs: Long,
    clockMs: () -> Long,
) {
    val titleFlow = remember(timeshift, programmes, switchingFrozenAtMs, nowUtcMs, clockMs) {
        timeshift
            .map { state ->
                watchedUtcMsAt(state, clockMs(), switchingFrozenAtMs, nowUtcMs)
                    .coerceAtLeast(0L) / WATCHED_MINUTE_MS
            }
            .distinctUntilChanged()
            .map { watchedMinute ->
                liveProgrammeTitleAt(spans = programmes, nowMs = watchedMinute * WATCHED_MINUTE_MS)
            }
            .distinctUntilChanged()
    }
    val initialTitle = remember(timeshift, programmes, switchingFrozenAtMs, nowUtcMs, clockMs) {
        val watchedMinute =
            watchedUtcMsAt(timeshift.value, clockMs(), switchingFrozenAtMs, nowUtcMs)
                .coerceAtLeast(0L) / WATCHED_MINUTE_MS
        liveProgrammeTitleAt(spans = programmes, nowMs = watchedMinute * WATCHED_MINUTE_MS)
    }
    val title by titleFlow.collectAsState(initial = initialTitle)
    title?.let { text ->
        Text(
            text = text,
            style = LiveTvType.optionRow(),
            color = LiveTvColors.SecondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StreamInfoLine(streamInfo: StateFlow<LiveStreamInfo?>) {
    val info by streamInfo.collectAsState()
    val number = remember { NumberFormat.getInstance().apply { maximumFractionDigits = 2 } }
    val frameRate = info?.frameRate?.let { stringResource(R.string.livetv_player_stream_fps, number.format(it)) }
    val bitrate = info?.bitrateBps?.let {
        stringResource(R.string.livetv_player_stream_mbps, number.format(it / 1_000_000.0))
    }
    val line = info?.let { liveStreamInfoLine(it, frameRate, bitrate) }.orEmpty()
    if (line.isEmpty()) return
    Text(
        text = line,
        style = LiveTvType.time(),
        color = LiveTvColors.SecondaryText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag(LivePauseOverlayTags.STREAM_INFO),
    )
}

/** What is known of [info] in one line, picture first; unknown parts are left out. */
internal fun liveStreamInfoLine(
    info: LiveStreamInfo,
    frameRate: String?,
    bitrate: String?,
): String {
    val width = info.width
    val height = info.height
    return listOfNotNull(
        if (width != null && height != null) "$width\u00D7$height" else null,
        frameRate,
        info.videoCodec,
        info.dynamicRange?.takeIf { it != info.videoCodec },
        bitrate,
        listOfNotNull(info.audioCodec, info.audioChannels).joinToString(" ").ifEmpty { null },
    ).joinToString(" \u00B7 ")
}

@Composable
private fun BehindLiveTimeText(
    timeshift: StateFlow<LiveTimeshift>,
    modifier: Modifier = Modifier,
) {
    val behindMs = rememberBehindLiveMs(timeshift)
    Text(
        text = stringResource(R.string.livetv_player_behind_live, formatPlaybackTime(behindMs)),
        style = LiveTvType.time(),
        color = LiveTvColors.SecondaryText,
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = modifier,
    )
}

/** What stays on screen once the pause bar has hidden over playing video. Takes no focus. */
@Composable
internal fun LiveBehindBadge(
    timeshift: StateFlow<LiveTimeshift>,
    modifier: Modifier = Modifier,
) {
    val behindMs = rememberBehindLiveMs(timeshift)
    Text(
        text = stringResource(R.string.livetv_player_behind_live, formatPlaybackTime(behindMs)),
        style = LiveTvType.time(),
        color = LiveTvColors.Paper,
        maxLines = 1,
        modifier = modifier
            .clip(LiveTvShapes.PillShape)
            .background(LiveTvColors.SmokeChip)
            .border(1.dp, LiveTvColors.PanelStroke, LiveTvShapes.PillShape)
            .padding(horizontal = 14.dp, vertical = 7.dp)
            .testTag(LivePauseOverlayTags.BADGE),
    )
}

/** The pause is gone: why, and "Go to live", which the host focuses through [goLiveFocus]. */
@Composable
internal fun LivePauseLostCard(
    reason: LiveTimeshiftLostReason,
    goLiveFocus: FocusRequester,
    onGoLive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .widthIn(min = 340.dp, max = 470.dp)
            .liveTvDialogSurface()
            .padding(horizontal = 32.dp, vertical = 26.dp)
            .testTag(LivePauseOverlayTags.LOST),
    ) {
        Text(
            text = stringResource(
                when (reason) {
                    LiveTimeshiftLostReason.EXPIRED -> R.string.livetv_player_pause_expired
                    LiveTimeshiftLostReason.FAILED -> R.string.livetv_player_pause_stopped
                },
            ),
            style = LiveTvType.confirmTitle(),
            color = LiveTvColors.Paper,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        LiveTvDialogButton(
            label = stringResource(R.string.livetv_player_go_live),
            onClick = onGoLive,
            style = LiveTvDialogActionStyle.Primary,
            modifier = Modifier
                .focusRequester(goLiveFocus)
                .testTag(LivePauseOverlayTags.GO_LIVE),
        )
    }
}

/** A brief note at the top of the picture. Takes no focus and no keys. */
@Composable
internal fun LivePauseMessage(
    event: LiveTimeshiftEvent,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Text(
        text = when (event) {
            LiveTimeshiftEvent.PauseFailed -> stringResource(R.string.livetv_player_pause_failed)
            is LiveTimeshiftEvent.SkippedForward ->
                stringResource(R.string.livetv_player_skipped_ahead, formatPlaybackTime(event.skippedMs))
        },
        style = LiveTvType.optionRow(),
        color = LiveTvColors.Paper,
        textAlign = TextAlign.Center,
        modifier = modifier
            .widthIn(max = 440.dp)
            .clip(shape)
            .background(LiveTvColors.Smoke)
            .border(1.dp, LiveTvColors.PanelStroke, shape)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(LivePauseOverlayTags.MESSAGE),
    )
}
