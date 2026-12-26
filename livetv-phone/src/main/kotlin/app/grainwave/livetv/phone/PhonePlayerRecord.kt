// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.CreateRecordingRequest
import app.grainwave.livetv.api.GuideProgrammeDto
import app.grainwave.livetv.discovery.LiveTvAvailability
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.guide.GuideChannelSource
import app.grainwave.livetv.guide.GuideWindowLoad
import app.grainwave.livetv.guide.GuideWindowLoader
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.liveTvRowDivider
import app.grainwave.livetv.recordings.MANUAL_RECORDING_DURATION_OPTIONS_MINUTES
import app.grainwave.livetv.recordings.RecordButtonState
import app.grainwave.livetv.recordings.RecordingPadding
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.recordings.manualRecordingRequest
import app.grainwave.livetv.recordings.recordButtonStateFor
import app.grainwave.livetv.recordings.recordingRequestFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow

/** A confirmation takes the place of the row just tapped, so a double tap must not confirm it too. */
private const val DOUBLE_TAP_GUARD_MS: Long = 400L

/**
 * Single process-wide bridge from [RecordingsViewModel.events] into [PhoneRecordingMessageRouter]
 * and the one-shot 5-second follow-up refresh. Collecting once avoids duplicate messages when both
 * the guide and the player activity are alive at the same time.
 */
internal object PhoneRecordingEventRelay {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var attachedTo: RecordingsViewModel? = null
    private var job: Job? = null
    val router = PhoneRecordingMessageRouter(
        currentIdentity = { attachedTo?.identityGeneration?.value ?: 0L },
    )

    fun ensureAttached(recordings: RecordingsViewModel, context: Context) {
        val clearQueued = synchronized(lock) {
            if (attachedTo === recordings && job?.isActive == true) return
            job?.cancel()
            val switchedVm = attachedTo != null && attachedTo !== recordings
            attachedTo = recordings
            val appContext = context.applicationContext
            job = scope.collectPhoneRecordingEvents(
                events = recordings.events,
                router = router,
                onRefresh = recordings::refresh,
                formatTime = { epochMs -> formatPhoneDeviceClock(appContext, epochMs) },
                identityGeneration = recordings.identityGeneration,
            )
            switchedVm
        }
        if (clearQueued) router.clearQueue()
    }
}

internal class PhoneRecordingMessageFeed(
    val messages: Flow<StampedPhoneRecordingMessage>,
    val requeueInPip: (StampedPhoneRecordingMessage) -> Unit,
)

/**
 * Registers this composable's host activity with [PhoneRecordingEventRelay] so it receives
 * recording messages only when it is RESUMED and not in Picture-in-Picture.
 */
@Composable
internal fun rememberPhoneRecordingMessages(
    recordings: RecordingsViewModel,
    inPipMode: Boolean = false,
): Flow<PhoneRecordingMessage> {
    val feed = rememberPhoneRecordingMessageFeed(
        recordings = recordings,
        inPipMode = inPipMode,
        isInPipMode = { inPipMode },
    )
    return remember(feed) { feed.messages.map { it.message } }
}

@Composable
internal fun rememberPhoneRecordingMessageFeed(
    recordings: RecordingsViewModel,
    inPipMode: Boolean = false,
    isInPipMode: () -> Boolean = { inPipMode },
): PhoneRecordingMessageFeed {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val token = remember(lifecycle) { Any() }
    val channel = remember(lifecycle) { Channel<StampedPhoneRecordingMessage>(Channel.BUFFERED) }
    var resumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val currentInPip by rememberUpdatedState(inPipMode)
    val currentIsInPip by rememberUpdatedState(isInPipMode)
    val currentFocused by rememberUpdatedState(windowFocused)

    DisposableEffect(recordings, context) {
        PhoneRecordingEventRelay.ensureAttached(recordings, context)
        onDispose {}
    }
    DisposableEffect(lifecycle, token, channel) {
        resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        PhoneRecordingEventRelay.router.registerStamped(
            token = token,
            eligible = resumed && !currentInPip && !currentIsInPip(),
            focused = currentFocused,
            deliver = { stamped ->
                if (currentInPip || currentIsInPip()) {
                    PhoneRecordingEventRelay.router.requeue(stamped, excludeToken = token)
                } else {
                    channel.trySend(stamped)
                }
            },
        )
        val observer = LifecycleEventObserver { source, _ ->
            val isResumed = source.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            resumed = isResumed
            PhoneRecordingEventRelay.router.update(
                token = token,
                eligible = isResumed && !currentInPip && !currentIsInPip(),
                focused = currentFocused,
            )
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            PhoneRecordingEventRelay.router.unregister(token)
            while (true) {
                val undelivered = channel.tryReceive().getOrNull() ?: break
                PhoneRecordingEventRelay.router.requeue(undelivered)
            }
            channel.close()
        }
    }
    SideEffect {
        PhoneRecordingEventRelay.router.update(
            token = token,
            eligible = resumed && !inPipMode && !isInPipMode(),
            focused = windowFocused,
        )
    }
    return remember(channel, token) {
        PhoneRecordingMessageFeed(
            messages = channel.receiveAsFlow(),
            requeueInPip = { stamped ->
                PhoneRecordingEventRelay.router.requeue(stamped, excludeToken = token)
            },
        )
    }
}

/** What the live player needs for its record button, resolved by the activity. */
internal class PlayerRecordControls(
    val uiState: RecordingsUiState,
    val padding: RecordingPadding,
    val profileAllowed: Boolean,
    val sourceCanRecord: Boolean,
    val liveTvAvailable: Boolean,
    val messages: Flow<StampedPhoneRecordingMessage>,
    val requeueInPip: (StampedPhoneRecordingMessage) -> Unit,
    val isInPipMode: () -> Boolean,
    val findProgrammes: suspend (channelId: Int, nowMs: Long) -> List<GuideProgrammeDto>,
    val onSchedule: (CreateRecordingRequest) -> Unit,
    val onStop: (String) -> Unit,
    val onDelete: (String) -> Unit,
)

@Composable
internal fun rememberPlayerRecordControls(
    recordings: RecordingsViewModel,
    preferences: LiveTvPreferences,
    profileGate: LiveTvProfileGate,
    guideWindowLoader: GuideWindowLoader,
    channelSource: GuideChannelSource,
    availabilityHolder: LiveTvAvailabilityHolder,
    inPipMode: Boolean,
    isInPipMode: () -> Boolean = { inPipMode },
): PlayerRecordControls {
    val uiState by recordings.state.collectAsState()
    val access by profileGate.access.collectAsState()
    val padding by preferences.recordingPadding.collectAsState(initial = preferences.current.recordingPadding)
    val sourceCanRecord by remember(channelSource) {
        channelSource.state.map { it.capabilities.canRecord }.distinctUntilChanged()
    }.collectAsState(initial = false)
    val availability by availabilityHolder.availability.collectAsState()
    val feed = rememberPhoneRecordingMessageFeed(
        recordings = recordings,
        inPipMode = inPipMode,
        isInPipMode = isInPipMode,
    )
    return PlayerRecordControls(
        uiState = uiState,
        padding = padding,
        profileAllowed = access == LiveTvProfileAccess.Allowed,
        sourceCanRecord = sourceCanRecord,
        liveTvAvailable = availability is LiveTvAvailability.Enabled,
        messages = feed.messages,
        requeueInPip = feed.requeueInPip,
        isInPipMode = isInPipMode,
        findProgrammes = { channelId, nowMs ->
            (guideWindowLoader.window(nowMs, listOf(channelId)) as? GuideWindowLoad.Loaded)
                ?.programmesByChannelId
                ?.get(channelId)
                .orEmpty()
        },
        onSchedule = recordings::schedule,
        onStop = recordings::stop,
        onDelete = recordings::delete,
    )
}

/** The record button and its side sheet as the player shows them now. */
internal class PlayerRecordUi(
    /** Null while the player offers no recording. */
    val button: RecordButtonState?,
    val sheet: RecordSheet?,
    /** The sheet opened last, still drawn while it fades out. */
    val drawnSheet: RecordSheet?,
    val onPress: () -> Unit,
    val onOption: (RecordOption) -> Unit,
    val onPickLength: (minutes: Int) -> Unit,
    val onCloseSheet: () -> Unit,
)

/**
 * The record button for the channel on screen. It always works with what is on air now, also while the
 * viewer watches from behind live, so it takes the wall clock and never the watched time.
 */
@Composable
internal fun rememberPlayerRecordUi(
    controls: PlayerRecordControls?,
    channelId: Int?,
    channelName: String,
    channelHidden: Boolean,
    programmes: List<GuideProgrammeDto>,
    nowUtcMs: Long,
    inPipMode: Boolean,
): PlayerRecordUi {
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<RecordSheet?>(null) }
    var drawnSheet by remember { mutableStateOf<RecordSheet?>(null) }

    val shownChannelId = channelId?.takeIf {
        controls != null && showsRecordButton(
            channelId = it,
            sourceCanRecord = controls.sourceCanRecord,
            liveTvAvailable = controls.liveTvAvailable,
            channelHidden = channelHidden,
            profileAllowed = controls.profileAllowed,
            inPipMode = inPipMode,
        )
    }
    val currentChannelId by rememberUpdatedState(shownChannelId)
    val currentChannelName by rememberUpdatedState(channelName)
    val currentControls by rememberUpdatedState(controls)

    fun open(next: RecordSheet) {
        sheet = next
        drawnSheet = next
    }

    val lookup = remember(scope) {
        PhoneProgrammeRecordLookup(
            scope = scope,
            findProgrammes = { id, nowMs ->
                currentControls?.findProgrammes?.invoke(id, nowMs).orEmpty()
            },
            currentChannelId = { currentChannelId },
            onSchedule = { request -> currentControls?.onSchedule?.invoke(request) },
            onNoProgramme = { id, name -> open(RecordSheet.PickLength(channelId = id, channelName = name)) },
        )
    }
    val searchingChannelId by lookup.searchingChannelId.collectAsState()
    val findingProgramme = searchingChannelId != null && searchingChannelId == shownChannelId

    LaunchedEffect(shownChannelId) {
        sheet = null
        lookup.cancel()
    }
    DisposableEffect(lookup) {
        onDispose { lookup.cancel() }
    }

    // [nowUtcMs] is up to half a minute old, which would hide a recording that just started.
    val button = remember(controls?.uiState, shownChannelId, programmes, nowUtcMs, findingProgramme) {
        if (controls == null || shownChannelId == null) {
            null
        } else if (findingProgramme) {
            RecordButtonState.Busy
        } else {
            val nowMs = System.currentTimeMillis()
            recordButtonStateFor(controls.uiState, shownChannelId, nowNextFor(programmes, nowMs).now, nowMs)
        }
    }

    fun requestFor(id: Int, known: List<GuideProgrammeDto>, from: PlayerRecordControls) = recordingRequestFor(
        channelId = id,
        programme = null,
        programmesOnChannel = known,
        nowMs = System.currentTimeMillis(),
        padding = from.padding,
        paddingSupported = from.uiState.canPadRecordings,
    )

    fun perform(step: RecordStep) {
        val from = controls ?: return
        when (step) {
            RecordStep.None -> Unit
            RecordStep.CloseSheet -> sheet = null
            is RecordStep.OpenSheet -> open(step.sheet)
            is RecordStep.Schedule -> from.onSchedule(step.request)
            RecordStep.FindProgramme -> shownChannelId?.let { id ->
                lookup.start(
                    channelId = id,
                    channelName = currentChannelName,
                    padding = from.padding,
                    paddingSupported = from.uiState.canPadRecordings,
                )
            }
            is RecordStep.Stop -> {
                sheet = null
                from.onStop(step.recordingId)
            }
            is RecordStep.Delete -> {
                sheet = null
                from.onDelete(step.recordingId)
            }
        }
    }

    return PlayerRecordUi(
        button = button,
        sheet = sheet,
        drawnSheet = drawnSheet,
        onPress = {
            if (controls != null && shownChannelId != null && button != null && !lookup.isRunning) {
                val request = requestFor(shownChannelId, programmes, controls)
                perform(recordPressStep(button, request, controls.uiState.canStopRecordings))
            }
        },
        onOption = { option -> sheet?.let { perform(recordOptionStep(it, option)) } },
        onPickLength = { minutes ->
            (sheet as? RecordSheet.PickLength)?.let { picked ->
                sheet = null
                manualRecordingRequest(
                    channelId = picked.channelId,
                    channelName = picked.channelName,
                    durationMinutes = minutes,
                    nowMs = System.currentTimeMillis(),
                )?.let { controls?.onSchedule?.invoke(it) }
            }
        },
        onCloseSheet = { sheet = null },
    )
}

/**
 * The record button in the player's top bar, styled like the discs beside it. On a narrow window, or with
 * large text, it drops its label so the channel name and the other buttons keep their place.
 */
@Composable
internal fun PlayerRecordButton(
    state: RecordButtonState,
    onClick: () -> Unit,
) {
    val density = LocalDensity.current
    val windowWidthDp = with(density) { LocalWindowInfo.current.containerSize.width.toDp().value }
    val showLabel = recordButtonShowsLabel(windowWidthDp, density.fontScale)
    val enabled = state != RecordButtonState.Busy
    val label = stringResource(
        when (state) {
            RecordButtonState.Idle, RecordButtonState.Busy -> R.string.livetv_phone_action_record
            is RecordButtonState.Scheduled -> R.string.livetv_phone_recording_state_scheduled
            is RecordButtonState.Recording -> R.string.livetv_phone_recording_state_recording
        },
    )
    val description = stringResource(R.string.livetv_phone_recording_button)
    val spokenState = stringResource(
        when (state) {
            RecordButtonState.Idle -> R.string.livetv_phone_recording_state_idle
            RecordButtonState.Busy -> R.string.livetv_phone_recording_state_busy
            is RecordButtonState.Scheduled -> R.string.livetv_phone_recording_state_scheduled
            is RecordButtonState.Recording -> R.string.livetv_phone_recording_state_recording
        },
    )
    val pressLabel = stringResource(
        when (state) {
            RecordButtonState.Idle, RecordButtonState.Busy -> R.string.livetv_phone_recording_press_record
            is RecordButtonState.Scheduled -> R.string.livetv_phone_recording_cancel_scheduled
            is RecordButtonState.Recording -> R.string.livetv_phone_recording_press_options
        },
    )
    Row(
        modifier = Modifier
            // A disabled button lets taps through, and a tap on the picture hides the controls.
            .then(if (enabled) Modifier else Modifier.pointerInput(Unit) { detectTapGestures() })
            .minimumInteractiveComponentSize()
            .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
            .clip(CircleShape)
            .background(LiveTvPhoneColors.PlayerDisc)
            .border(1.dp, LiveTvPhoneColors.PlayerDiscStroke, CircleShape)
            .semantics {
                contentDescription = description
                stateDescription = spokenState
            }
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = pressLabel, onClick = onClick)
            .padding(horizontal = if (showLabel) 14.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RecordStateIcon(state = state, large = !showLabel)
        if (showLabel) {
            Text(
                text = label,
                color = LiveTvPhoneColors.Paper,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

@Composable
private fun RecordStateIcon(state: RecordButtonState, large: Boolean) {
    val size = if (large) 20.dp else 16.dp
    if (state == RecordButtonState.Busy) {
        CircularProgressIndicator(
            color = LiveTvPhoneColors.Paper,
            strokeWidth = 2.dp,
            modifier = Modifier.size(size).clearAndSetSemantics {},
        )
        return
    }
    val recording = state is RecordButtonState.Recording
    Icon(
        imageVector = when (state) {
            is RecordButtonState.Recording -> Icons.Filled.FiberManualRecord
            is RecordButtonState.Scheduled -> Icons.Outlined.Schedule
            else -> Icons.Outlined.FiberManualRecord
        },
        contentDescription = null,
        tint = if (recording) LiveTvPhoneColors.Destructive else LiveTvPhoneColors.Paper,
        modifier = Modifier.size(size),
    )
}

/** The player's side sheet for [sheet]: how long to record, or how a recording ends. */
@Composable
internal fun PlayerRecordSheetOverlay(
    sheet: RecordSheet,
    onOption: (RecordOption) -> Unit,
    onPickLength: (minutes: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val body = recordSheetBody(sheet)
    val openedAtMs = remember(sheet) { SystemClock.uptimeMillis() }
    PlayerOptionSideSheet(title = recordSheetTitle(sheet), onDismiss = onDismiss) {
        if (body != null) {
            item(key = "body") {
                Text(
                    text = body,
                    color = LiveTvPhoneColors.PlayerGraphite,
                    style = LiveTvPhoneText.Body,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
        }
        if (sheet is RecordSheet.PickLength) {
            MANUAL_RECORDING_DURATION_OPTIONS_MINUTES.forEach { minutes ->
                item(key = minutes) {
                    RecordSheetRow(label = recordingMinutesLabel(minutes), onClick = { onPickLength(minutes) })
                }
            }
        }
        recordOptions(sheet).forEach { option ->
            item(key = option) {
                RecordSheetRow(
                    label = stringResource(option.labelRes),
                    onClick = {
                        if (SystemClock.uptimeMillis() - openedAtMs >= DOUBLE_TAP_GUARD_MS) onOption(option)
                    },
                    color = if (option.destructive) LiveTvPhoneColors.Destructive else LiveTvPhoneColors.Paper,
                )
            }
        }
    }
}

@Composable
private fun RecordSheetRow(
    label: String,
    onClick: () -> Unit,
    color: Color = LiveTvPhoneColors.Paper,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .liveTvRowDivider(show = true, startInset = 18.dp, color = LiveTvPhoneColors.PlayerGroupSeparator)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            color = color,
            style = LiveTvPhoneText.Body.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
        )
    }
}
