// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.grainwave.livetv.sleep.LiveSleepTimerChoice
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.sleep.WatchedProgramme
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDialogOption
import app.grainwave.livetv.tv.ui.LiveTvOptionDialog
import app.grainwave.livetv.tv.ui.LiveTvType
import kotlinx.coroutines.delay

private const val SLEEP_TIMER_TICK_MS: Long = 1_000L

/** Test tags for the TV Live TV sleep-timer overlays and option sheet. */
internal object LiveSleepTimerTags {
    const val PICKER_LIST: String = "live_sleep_timer_picker_list"
    const val OPTION_OFF: String = "live_sleep_timer_option_off"
    const val OPTION_END_OF_PROGRAMME: String = "live_sleep_timer_option_end_of_programme"
    const val WARNING_BANNER: String = "live_sleep_timer_warning_banner"
    const val STOPPED_NOTICE: String = "live_sleep_timer_stopped_notice"

    fun optionMinutes(minutes: Int): String = "live_sleep_timer_option_${minutes}m"
}

/**
 * Active readout for the mini-guide / tile-actions "Sleep timer" row, or null when off.
 *
 * Ticks [nowElapsedMs] only while [visible] is true and a fixed-minutes timer is counting down, so
 * the rest of the player never recomposes on a timer tick.
 */
@Composable
internal fun rememberSleepTimerReadout(
    state: LiveSleepTimerState,
    nowElapsedMs: () -> Long,
    visible: Boolean,
): String? {
    if (state !is LiveSleepTimerState.Running) return null
    if (state.choice == LiveSleepTimerChoice.EndOfProgramme) {
        return stringResource(R.string.livetv_sleep_timer_end_of_programme)
    }
    var nowMs by remember(state) { mutableLongStateOf(nowElapsedMs()) }
    LaunchedEffect(state, visible) {
        if (!visible) return@LaunchedEffect
        while (true) {
            nowMs = nowElapsedMs()
            delay(SLEEP_TIMER_TICK_MS)
        }
    }
    return when (val display = sleepTimerRemainingDisplay(state.remainingMsAt(nowMs))) {
        is SleepTimerRemainingDisplay.HoursMinutes ->
            stringResource(R.string.livetv_sleep_timer_remaining_hours_minutes, display.hours, display.minutes)
        is SleepTimerRemainingDisplay.Hours ->
            stringResource(R.string.livetv_sleep_timer_remaining_hours, display.hours)
        is SleepTimerRemainingDisplay.Minutes ->
            stringResource(R.string.livetv_sleep_timer_remaining_minutes, display.minutes)
        is SleepTimerRemainingDisplay.Seconds ->
            stringResource(R.string.livetv_sleep_timer_remaining_seconds, display.seconds)
    }
}

/** Option sheet for choosing a Live TV sleep timer, in the same style as Audio/Subtitles/Picture. */
@Composable
internal fun LiveSleepTimerPickerDialog(
    state: LiveSleepTimerState,
    watchedProgramme: WatchedProgramme?,
    onTurnOff: () -> Unit,
    onChooseMinutes: (Int) -> Unit,
    onChooseEndOfProgramme: (WatchedProgramme) -> Unit,
    onDismiss: () -> Unit,
) {
    val specs = remember(state, watchedProgramme) {
        buildSleepTimerOptionSpecs(state = state, watchedProgramme = watchedProgramme)
    }
    val offLabel = stringResource(R.string.livetv_sleep_timer_off)
    val endOfProgrammeLabel = stringResource(R.string.livetv_sleep_timer_end_of_programme)
    val options = specs.map { spec ->
        when (spec) {
            is SleepTimerOptionSpec.Off -> LiveTvDialogOption(
                key = spec.key,
                title = offLabel,
                selected = spec.selected,
                testTag = LiveSleepTimerTags.OPTION_OFF,
                onClick = {
                    onTurnOff()
                    onDismiss()
                },
            )
            is SleepTimerOptionSpec.Minutes -> LiveTvDialogOption(
                key = spec.key,
                title = pluralStringResource(R.plurals.livetv_sleep_timer_minutes, spec.minutes, spec.minutes),
                selected = spec.selected,
                testTag = LiveSleepTimerTags.optionMinutes(spec.minutes),
                onClick = {
                    onChooseMinutes(spec.minutes)
                    onDismiss()
                },
            )
            is SleepTimerOptionSpec.EndOfProgramme -> LiveTvDialogOption(
                key = spec.key,
                title = endOfProgrammeLabel,
                subtitle = spec.programme?.title?.takeIf { it.isNotBlank() },
                selected = spec.selected,
                testTag = LiveSleepTimerTags.OPTION_END_OF_PROGRAMME,
                onClick = {
                    spec.programme?.let(onChooseEndOfProgramme)
                    onDismiss()
                },
            )
        }
    }
    LiveTvOptionDialog(
        title = stringResource(R.string.livetv_sleep_timer),
        options = options,
        onDismiss = onDismiss,
        listTestTag = LiveSleepTimerTags.PICKER_LIST,
    )
}

/**
 * One-minute warning shown over the picture (fullscreen, multi-view, or guide preview).
 *
 * Takes no focus and handles no keys directly: fullscreen and multi-view intercept OK via
 * [SleepTimerWarningKeyGuard] when no other panel is open, and pass [showKeepWatchingHint] = true.
 * On the guide preview, [showKeepWatchingHint] is false so the guide keeps focus and OK semantics.
 */
@Composable
internal fun LiveSleepTimerWarningBanner(
    state: LiveSleepTimerState.Running,
    nowElapsedMs: () -> Long,
    showKeepWatchingHint: Boolean,
    modifier: Modifier = Modifier,
) {
    var nowMs by remember(state) { mutableLongStateOf(nowElapsedMs()) }
    LaunchedEffect(state) {
        while (true) {
            nowMs = nowElapsedMs()
            delay(SLEEP_TIMER_TICK_MS)
        }
    }
    val seconds = sleepTimerWarningSeconds(state.remainingMsAt(nowMs))
    val shape = RoundedCornerShape(14.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .widthIn(max = 460.dp)
            .clip(shape)
            .background(LiveTvColors.Smoke)
            .border(1.dp, LiveTvColors.PanelStroke, shape)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag(LiveSleepTimerTags.WARNING_BANNER),
    ) {
        Icon(
            imageVector = Icons.Rounded.Bedtime,
            contentDescription = null,
            tint = LiveTvColors.WarningAmber,
            modifier = Modifier.size(22.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.livetv_sleep_timer_warning_stopping_in, seconds),
                style = LiveTvType.optionRow().copy(fontFeatureSettings = "tnum"),
                color = LiveTvColors.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showKeepWatchingHint) {
                Text(
                    text = stringResource(R.string.livetv_sleep_timer_warning_keep_watching_hint),
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.SecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** Notice shown over the guide after the sleep timer stops playback. Takes no focus and no keys. */
@Composable
internal fun LiveSleepTimerStoppedNotice(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .widthIn(max = 440.dp)
            .clip(shape)
            .background(LiveTvColors.Smoke)
            .border(1.dp, LiveTvColors.PanelStroke, shape)
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(LiveSleepTimerTags.STOPPED_NOTICE),
    ) {
        Icon(
            imageVector = Icons.Rounded.Bedtime,
            contentDescription = null,
            tint = LiveTvColors.Paper,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(R.string.livetv_sleep_timer_stopped_notice),
            style = LiveTvType.optionRow(),
            color = LiveTvColors.Paper,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
