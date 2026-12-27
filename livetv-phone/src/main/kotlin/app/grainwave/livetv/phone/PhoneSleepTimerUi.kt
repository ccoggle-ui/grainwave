// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.player.LiveTimeshift
import app.grainwave.livetv.sleep.LiveSleepTimerChoice
import app.grainwave.livetv.sleep.LiveSleepTimerState
import app.grainwave.livetv.sleep.WatchedProgramme
import kotlinx.coroutines.delay

/** What the live player needs for its sleep timer option, sheet, and warning banner. */
internal class PlayerSleepTimerControls(
    val state: LiveSleepTimerState,
    val nowElapsedMs: () -> Long,
    val watchedProgrammeFor: (List<GuideProgrammeDto>, LiveTimeshift) -> WatchedProgramme?,
    val onSheetOpened: (channelId: Int) -> Unit,
    val onChooseMinutes: (Int) -> Unit,
    val onChooseEndOfProgramme: (channelId: Int, programme: WatchedProgramme) -> Unit,
    val onTurnOff: () -> Unit,
    val onKeepWatching: () -> Unit,
)

/**
 * Ticks the displayed remaining time only while the host activity is STARTED, [tickEnabled] is
 * true, and [state] is actively counting down.
 */
@Composable
internal fun rememberSleepTimerRemainingMs(
    state: LiveSleepTimerState,
    nowElapsedMs: () -> Long,
    tickEnabled: Boolean,
): Long {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val currentNow by rememberUpdatedState(nowElapsedMs)
    val running = state as? LiveSleepTimerState.Running
    val shouldTick = isStarted && tickEnabled && running != null && !running.paused
    var tick by remember(running) { mutableIntStateOf(0) }
    val remainingMs = remember(running, tick, shouldTick) {
        running?.remainingMsAt(currentNow()) ?: 0L
    }

    LaunchedEffect(running, shouldTick) {
        if (running == null || !shouldTick) return@LaunchedEffect
        while (true) {
            val currentRemaining = running.remainingMsAt(currentNow())
            if (currentRemaining <= 0L) break
            delay(nextSleepTimerTickDelayMs(currentRemaining))
            tick++
        }
    }
    return remainingMs
}

/**
 * Player option pill for the sleep timer. Shows "Sleep timer" when off, the remaining time when a
 * minute countdown is running, or "End of programme" when tracking the current programme.
 */
@Composable
internal fun SleepTimerPill(
    state: LiveSleepTimerState,
    remainingMs: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val display = sleepTimerEntryDisplay(state = state, remainingMs = remainingMs)
    val isActive = display !is SleepTimerEntryDisplay.Off
    val visibleLabel = when (display) {
        SleepTimerEntryDisplay.Off -> stringResource(R.string.livetv_phone_sleep_timer)
        is SleepTimerEntryDisplay.Countdown -> compactRemainingLabel(display.remaining)
        is SleepTimerEntryDisplay.EndOfProgramme -> stringResource(R.string.livetv_phone_sleep_timer_end_of_programme)
    }
    val spokenState = when (display) {
        SleepTimerEntryDisplay.Off -> stringResource(R.string.livetv_phone_sleep_timer_state_off)
        is SleepTimerEntryDisplay.Countdown -> stringResource(
            R.string.livetv_phone_sleep_timer_state_in,
            detailedRemainingLabel(display.remaining),
        )
        is SleepTimerEntryDisplay.EndOfProgramme -> stringResource(
            if (display.paused) {
                R.string.livetv_phone_sleep_timer_state_end_of_programme_paused
            } else {
                R.string.livetv_phone_sleep_timer_state_end_of_programme
            },
        )
    }
    val description = stringResource(R.string.livetv_phone_sleep_timer)
    val fill = if (isActive) LiveTvPhoneColors.PlayerSmoke else LiveTvPhoneColors.PlayerDisc
    val stroke = if (isActive) LiveTvPhoneColors.Paper.copy(alpha = 0.45f) else LiveTvPhoneColors.PlayerDiscStroke

    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 38.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, stroke, CircleShape)
            .semantics {
                contentDescription = description
                stateDescription = spokenState
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Bedtime,
            contentDescription = null,
            tint = LiveTvPhoneColors.Paper,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = visibleLabel,
            color = LiveTvPhoneColors.Paper,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/** Side sheet styled like the audio, subtitle, and picture sheets for choosing a sleep timer. */
@Composable
internal fun SleepTimerSheetOverlay(
    state: LiveSleepTimerState,
    remainingMs: Long,
    offerEndOfProgramme: Boolean,
    watchedProgrammeTitle: String?,
    onSelectOff: () -> Unit,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfProgramme: () -> Unit,
    onDismiss: () -> Unit,
) {
    val running = state as? LiveSleepTimerState.Running
    val statusText = running?.let { active ->
        val detailed = detailedRemainingLabel(sleepTimerRemainingFromMs(remainingMs))
        when {
            active.choice is LiveSleepTimerChoice.Minutes ->
                stringResource(R.string.livetv_phone_sleep_timer_status_in, detailed)
            active.paused ->
                stringResource(R.string.livetv_phone_sleep_timer_status_paused, detailed)
            else ->
                stringResource(R.string.livetv_phone_sleep_timer_status_end_of_programme, detailed)
        }
    }

    PlayerOptionSideSheet(
        title = stringResource(R.string.livetv_phone_sleep_timer_title),
        onDismiss = onDismiss,
    ) {
        if (statusText != null) {
            item(key = "sleep_status") {
                Text(
                    text = statusText,
                    color = LiveTvPhoneColors.PlayerGraphite,
                    style = LiveTvPhoneText.Body,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
        }
        item(key = "sleep_off") {
            SleepTimerSheetRow(
                label = stringResource(R.string.livetv_phone_sleep_timer_off),
                subtitle = null,
                isSelected = isSleepTimerChoiceSelected(state, choice = null),
                showDivider = statusText != null,
                onClick = onSelectOff,
            )
        }
        items(LiveSleepTimerChoice.PRESET_MINUTES, key = { minutes -> "sleep_min_$minutes" }) { minutes ->
            SleepTimerSheetRow(
                label = presetMinutesLabel(minutes),
                subtitle = null,
                isSelected = isSleepTimerChoiceSelected(state, LiveSleepTimerChoice.Minutes(minutes)),
                showDivider = true,
                onClick = { onSelectMinutes(minutes) },
            )
        }
        if (offerEndOfProgramme) {
            item(key = "sleep_end_of_programme") {
                SleepTimerSheetRow(
                    label = stringResource(R.string.livetv_phone_sleep_timer_end_of_programme),
                    subtitle = watchedProgrammeTitle?.takeIf { it.isNotBlank() },
                    isSelected = isSleepTimerChoiceSelected(state, LiveSleepTimerChoice.EndOfProgramme),
                    showDivider = true,
                    onClick = onSelectEndOfProgramme,
                )
            }
        }
    }
}

@Composable
private fun SleepTimerSheetRow(
    label: String,
    subtitle: String?,
    isSelected: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(if (isSelected) LiveTvPhoneColors.PlayerRaised else Color.Transparent)
            .drawBehind {
                if (showDivider) {
                    drawLine(
                        color = LiveTvPhoneColors.PlayerGroupSeparator,
                        start = Offset(0f, 0f),
                        end = Offset(size.width, 0f),
                        strokeWidth = 0.5.dp.toPx(),
                    )
                }
            }
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(1.5.dp))
                .background(if (isSelected) LiveTvPhoneColors.Paper else Color.Transparent),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = LiveTvPhoneColors.Paper,
                style = LiveTvPhoneText.Body.copy(
                    fontSize = 14.5.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = LiveTvPhoneColors.PlayerGraphite,
                    style = LiveTvPhoneText.Caption,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = LiveTvPhoneColors.Paper,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * One-minute warning shown over the fullscreen player with a "Keep watching" button.
 *
 * Announces once via a stable polite live region when it appears (so per-second countdown updates
 * never interrupt TalkBack navigation), and stacks vertically at large font scales (including 200%)
 * so neither the countdown nor the button is ever clipped or truncated.
 */
@Composable
internal fun SleepTimerWarningBanner(
    remainingMs: Long,
    onKeepWatching: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val windowWidthDp = with(density) { LocalWindowInfo.current.containerSize.width.toDp().value }
    val stacked = shouldStackSleepWarningLayout(windowWidthDp = windowWidthDp, fontScale = density.fontScale)
    val initialRemaining = remember { sleepTimerRemainingFromMs(remainingMs) }
    val announcement = stringResource(
        R.string.livetv_phone_sleep_timer_warning_announcement,
        detailedRemainingLabel(initialRemaining),
    )
    val countdownText = stringResource(
        R.string.livetv_phone_sleep_timer_warning_body,
        detailedRemainingLabel(sleepTimerRemainingFromMs(remainingMs)),
    )
    val cardShape = RoundedCornerShape(LiveTvPhoneDimens.CardRadius)

    Box(
        modifier = modifier
            .widthIn(max = 520.dp)
            .clip(cardShape)
            .background(LiveTvPhoneColors.PlayerSmoke)
            .border(1.dp, LiveTvPhoneColors.PlayerPanelStroke, cardShape)
            // Consume taps on the card so they do not toggle player controls underneath.
            .pointerInput(Unit) { detectTapGestures() }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        if (stacked) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SleepTimerWarningMessage(
                    announcement = announcement,
                    countdownText = countdownText,
                )
                SleepTimerKeepWatchingButton(
                    onClick = onKeepWatching,
                    fullWidth = true,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SleepTimerWarningMessage(
                    announcement = announcement,
                    countdownText = countdownText,
                    modifier = Modifier.weight(1f),
                )
                SleepTimerKeepWatchingButton(
                    onClick = onKeepWatching,
                    fullWidth = false,
                )
            }
        }
    }
}

@Composable
private fun SleepTimerWarningMessage(
    announcement: String,
    countdownText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Bedtime,
            contentDescription = null,
            tint = LiveTvPhoneColors.Paper,
            modifier = Modifier.size(22.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.livetv_phone_sleep_timer_warning_title),
                color = LiveTvPhoneColors.Paper,
                style = LiveTvPhoneText.Subheadline,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcement
                },
            )
            Text(
                text = countdownText,
                color = LiveTvPhoneColors.PlayerGraphite,
                style = LiveTvPhoneText.Body.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

@Composable
private fun SleepTimerKeepWatchingButton(
    onClick: () -> Unit,
    fullWidth: Boolean,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier)
            .heightIn(min = 44.dp)
            .alpha(if (pressed) 0.7f else 1f)
            .clip(CircleShape)
            .background(LiveTvPhoneColors.Paper)
            .clickable(
                role = Role.Button,
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.livetv_phone_sleep_timer_keep_watching),
            color = LiveTvPhoneColors.Ink,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun compactRemainingLabel(remaining: SleepTimerRemaining): String = when (remaining) {
    is SleepTimerRemaining.Seconds ->
        stringResource(R.string.livetv_phone_sleep_timer_compact_seconds, remaining.seconds)
    is SleepTimerRemaining.Minutes -> when {
        remaining.hours == 0 ->
            stringResource(R.string.livetv_phone_sleep_timer_compact_minutes, remaining.minutes)
        remaining.minutes == 0 ->
            stringResource(R.string.livetv_phone_sleep_timer_compact_hours, remaining.hours)
        else ->
            stringResource(
                R.string.livetv_phone_sleep_timer_compact_hours_minutes,
                remaining.hours,
                remaining.minutes,
            )
    }
}

@Composable
private fun detailedRemainingLabel(remaining: SleepTimerRemaining): String = when (remaining) {
    is SleepTimerRemaining.Seconds ->
        pluralStringResource(R.plurals.livetv_phone_sleep_timer_seconds, remaining.seconds, remaining.seconds)
    is SleepTimerRemaining.Minutes -> when {
        remaining.hours == 0 ->
            pluralStringResource(R.plurals.livetv_phone_sleep_timer_minutes, remaining.minutes, remaining.minutes)
        remaining.minutes == 0 ->
            pluralStringResource(R.plurals.livetv_phone_sleep_timer_hours, remaining.hours, remaining.hours)
        else ->
            stringResource(
                R.string.livetv_phone_sleep_timer_hours_minutes,
                pluralStringResource(R.plurals.livetv_phone_sleep_timer_hours, remaining.hours, remaining.hours),
                pluralStringResource(R.plurals.livetv_phone_sleep_timer_minutes, remaining.minutes, remaining.minutes),
            )
    }
}

@Composable
private fun presetMinutesLabel(minutes: Int): String =
    detailedRemainingLabel(
        SleepTimerRemaining.Minutes(
            hours = minutes / 60,
            minutes = minutes % 60,
        ),
    )
