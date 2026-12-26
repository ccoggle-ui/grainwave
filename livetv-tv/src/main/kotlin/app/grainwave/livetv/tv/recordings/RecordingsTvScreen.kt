// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.tv.recordings

import android.content.Context
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.api.RecordingDto
import app.grainwave.livetv.api.RecordingPlayResponse
import app.grainwave.livetv.discovery.LiveTvAvailabilityHolder
import app.grainwave.livetv.guide.parseGuideInstantMs
import app.grainwave.livetv.hidden.HiddenChannels
import app.grainwave.livetv.hidden.HiddenSet
import app.grainwave.livetv.hidden.filterRecordingsUiState
import app.grainwave.livetv.recordings.RecordingsEvent
import app.grainwave.livetv.recordings.RecordingsUiState
import app.grainwave.livetv.recordings.RecordingsViewModel
import app.grainwave.livetv.recordings.capturedWindowIfDifferent
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.tv.R
import app.grainwave.livetv.tv.guide.requestFocusWhenAttached
import app.grainwave.livetv.tv.ui.LiveTvColors
import app.grainwave.livetv.tv.ui.LiveTvDimens
import app.grainwave.livetv.tv.ui.LiveTvErrorView
import app.grainwave.livetv.tv.ui.LiveTvHeroActionPill
import app.grainwave.livetv.tv.ui.LiveTvLoadingView
import app.grainwave.livetv.tv.ui.LiveTvPaneHeader
import app.grainwave.livetv.tv.ui.LiveTvPillVariant
import app.grainwave.livetv.tv.ui.LiveTvShapes
import app.grainwave.livetv.tv.ui.LiveTvType
import app.grainwave.livetv.tv.ui.liveTvDisplayUppercase
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

/** One failed stop or delete on [recordingId]. Compared by identity so repeated failures re-trigger. */
internal class FailedRowAction(val recordingId: String)

/**
 * The Live TV Recordings screen: the caller's recordings in Scheduled, In progress and Completed
 * sections, with Play on the playable ones and Delete on each. A running recording has "Stop and keep"
 * (when the gateway can) and "Cancel and delete" instead of Delete, each behind a confirmation.
 */
@Composable
fun RecordingsTvScreen(
    viewModel: RecordingsViewModel,
    onPlay: (RecordingDto, RecordingPlayResponse) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hiddenChannels: HiddenChannels = koinInject()
    val availabilityHolder: LiveTvAvailabilityHolder = koinInject()
    val sessionProvider: SiloSessionProvider = koinInject()
    val profileGate: LiveTvProfileGate = koinInject()
    val hidden by hiddenChannels.snapshot.collectAsState()
    val state by viewModel.state.collectAsState()
    var message by remember { mutableStateOf<RecordingMessage?>(null) }
    var failedRowAction by remember { mutableStateOf<FailedRowAction?>(null) }
    val currentOnPlay by rememberUpdatedState(onPlay)
    val context = LocalContext.current

    LaunchedEffect(viewModel, availabilityHolder, sessionProvider, profileGate) {
        recordingsAvailabilitySignal(
            availability = availabilityHolder.availability,
            sessionSignals = sessionProvider.sessionSignals,
            profileAccess = profileGate.access,
        ).collect { key ->
            if (key != null) viewModel.refresh()
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is RecordingsEvent.Ready -> currentOnPlay(event.recording, event.playback)
                // The row leaving the list says it; an older failure no longer applies.
                is RecordingsEvent.Deleted -> message = null
                is RecordingsEvent.StopFailed -> {
                    failedRowAction = FailedRowAction(event.recordingId)
                    message = recordingMessageFor(event, System.currentTimeMillis()) { formatRecordingTime(it, context) }
                }
                is RecordingsEvent.DeleteFailed -> {
                    failedRowAction = FailedRowAction(event.recordingId)
                    message = recordingMessageFor(event, System.currentTimeMillis()) { formatRecordingTime(it, context) }
                }
                else -> message = recordingMessageFor(event, System.currentTimeMillis()) { formatRecordingTime(it, context) }
            }
        }
    }
    LaunchedEffect(message) {
        if (message?.kind?.isError == false) {
            delay(RECORDING_MESSAGE_TIMEOUT_MS)
            message = null
        }
    }

    RecordingsTvContent(
        state = state,
        notice = message?.let { recordingMessageText(it) },
        noticeIsError = message?.kind?.isError != false,
        onPlay = viewModel::play,
        onStop = viewModel::stop,
        onDelete = viewModel::delete,
        onRetry = viewModel::refresh,
        modifier = modifier,
        hidden = hidden,
        failedRowAction = failedRowAction,
    )
}

/**
 * The stateless recordings list. Everything it shows comes from [state] and [notice]; a UI test drives
 * it with a fixed state and the callbacks it passes in.
 */
@Composable
internal fun RecordingsTvContent(
    state: RecordingsUiState,
    notice: String?,
    onPlay: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    hidden: HiddenSet = HiddenSet.EMPTY,
    onStop: (String) -> Unit = {},
    noticeIsError: Boolean = true,
    failedRowAction: FailedRowAction? = null,
) {
    val visibleState = remember(state, hidden) { filterRecordingsUiState(state, hidden) }
    val listState = rememberLazyListState()
    var confirming by remember { mutableStateOf<PendingConfirm?>(null) }
    // A stopped row moves to Completed and a deleted one leaves, both taking focus with them.
    var rowAction by remember { mutableStateOf<RecordingRowAction?>(null) }
    var focusRowId by remember { mutableStateOf<String?>(null) }
    var focusAfterDelete by remember { mutableStateOf(false) }
    val rowFocus = remember { FocusRequester() }
    val deleteGuard = remember { DeleteDoublePressGuard() }
    LaunchedEffect(failedRowAction) {
        val failed = failedRowAction ?: return@LaunchedEffect
        rowAction = clearRowActionOnFailure(rowAction, failed.recordingId)
    }
    LaunchedEffect(visibleState, rowAction) {
        val action = rowAction ?: return@LaunchedEffect
        if (visibleState.isEmpty) {
            rowAction = null
            return@LaunchedEffect
        }
        val target = rowToFocusAfter(action, visibleState) ?: return@LaunchedEffect
        rowAction = null
        focusAfterDelete = !action.keeps
        if (!action.keeps) deleteGuard.blockFrom(SystemClock.uptimeMillis())
        focusRowId = target
    }
    LaunchedEffect(focusRowId) {
        val target = focusRowId ?: return@LaunchedEffect
        val index = listIndexOf(target, visibleState)
        if (index >= 0) {
            listState.scrollToItem(index)
            requestFocusWhenAttached { rowFocus }
            if (focusAfterDelete) deleteGuard.blockFrom(SystemClock.uptimeMillis())
        }
        focusAfterDelete = false
        focusRowId = null
    }
    fun act(recordingId: String, keeps: Boolean) {
        rowAction = RecordingRowAction(recordingId, visibleState.rowIds(), keeps)
        if (keeps) onStop(recordingId) else onDelete(recordingId)
    }
    val rowActions = RecordingRowActions(
        canStop = visibleState.canStopRecordings,
        focusRowId = focusRowId,
        rowFocus = rowFocus,
        onPlay = onPlay,
        onStop = { recording -> confirming = PendingConfirm(RecordingConfirmKind.StopAndKeep, recording) },
        onCancel = { recording -> confirming = PendingConfirm(RecordingConfirmKind.CancelAndDelete, recording) },
        onDelete = { recording ->
            if (deleteGuard.tryDelete(SystemClock.uptimeMillis())) {
                act(recording.id, keeps = false)
            }
        },
    )
    val statusFocus = remember { FocusRequester() }
    val statusMode = when {
        visibleState.listFailed -> "error"
        visibleState.loading && visibleState.isEmpty -> "loading"
        visibleState.isEmpty -> "empty"
        else -> null
    }
    val loadingHasFocus = remember { BooleanArray(1) }
    val previousStatusMode = remember { arrayOf<String?>(null) }
    val handOffFromLoading = remember(statusMode) {
        val previous = previousStatusMode[0]
        previousStatusMode[0] = statusMode
        previous == "loading" && statusMode == null && loadingHasFocus[0]
    }
    LaunchedEffect(statusMode) {
        if (statusMode != null) {
            requestFocusWhenAttached { statusFocus }
        } else if (handOffFromLoading && focusRowId == null) {
            focusRowId = visibleState.rowIds().firstOrNull()
        }
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(LiveTvColors.Background)
            .padding(horizontal = LiveTvDimens.SafeArea, vertical = LiveTvDimens.SafeAreaVertical),
    ) {
        LiveTvPaneHeader(
            icon = Icons.Outlined.FiberManualRecord,
            title = stringResource(R.string.livetv_recordings_title),
        )
        if (notice != null) {
            Text(
                text = notice,
                style = LiveTvType.rowDetail(),
                color = if (noticeIsError) LiveTvColors.StopText else LiveTvColors.Paper,
                modifier = Modifier
                    .padding(bottom = 12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        when {
            visibleState.listFailed -> {
                LiveTvErrorView(
                    message = stringResource(R.string.livetv_recordings_load_failed),
                    retryLabel = stringResource(R.string.livetv_recordings_retry),
                    onRetry = onRetry,
                    retryFocusRequester = statusFocus,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }

            visibleState.loading && visibleState.isEmpty -> {
                LiveTvLoadingView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onFocusChanged { loadingHasFocus[0] = it.hasFocus }
                        .focusRequester(statusFocus)
                        .focusable(),
                )
            }

            visibleState.isEmpty -> {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.livetv_recordings_empty),
                            style = LiveTvType.dialogBody(),
                            color = LiveTvColors.SecondaryText,
                        )
                        LiveTvHeroActionPill(
                            label = stringResource(R.string.livetv_recordings_retry),
                            onClick = onRetry,
                            variant = LiveTvPillVariant.Hollow,
                            focusRequester = statusFocus,
                        )
                    }
                }
            }

            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = LiveTvDimens.SafeAreaVertical),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recordingSection(
                        titleRes = R.string.livetv_recordings_section_scheduled,
                        recordings = visibleState.scheduled,
                        pendingIds = visibleState.pendingIds,
                        section = RecordingSection.Scheduled,
                        actions = rowActions,
                    )
                    recordingSection(
                        titleRes = R.string.livetv_recordings_section_in_progress,
                        recordings = visibleState.inProgress,
                        pendingIds = visibleState.pendingIds,
                        section = RecordingSection.InProgress,
                        actions = rowActions,
                    )
                    recordingSection(
                        titleRes = R.string.livetv_recordings_section_completed,
                        recordings = visibleState.completed,
                        pendingIds = visibleState.pendingIds,
                        section = RecordingSection.Completed,
                        actions = rowActions,
                    )
                }
            }
        }
    }
    confirming?.let { pending ->
        RecordingConfirmDialog(
            kind = pending.kind,
            recordingTitle = pending.recording.displayTitle(),
            onConfirm = {
                confirming = null
                act(pending.recording.id, keeps = pending.kind == RecordingConfirmKind.StopAndKeep)
            },
            onDismiss = { confirming = null },
        )
    }
}

private data class PendingConfirm(val kind: RecordingConfirmKind, val recording: RecordingDto)

private enum class RecordingSection { Scheduled, InProgress, Completed }

/** What the rows can do, and which of them is to take focus. */
private class RecordingRowActions(
    val canStop: Boolean,
    val focusRowId: String?,
    val rowFocus: FocusRequester,
    val onPlay: (String) -> Unit,
    val onStop: (RecordingDto) -> Unit,
    val onCancel: (RecordingDto) -> Unit,
    val onDelete: (RecordingDto) -> Unit,
)

/** One section: a header and a row per recording. An empty section draws nothing, not even its header. */
private fun LazyListScope.recordingSection(
    titleRes: Int,
    recordings: List<RecordingDto>,
    pendingIds: Set<String>,
    section: RecordingSection,
    actions: RecordingRowActions,
) {
    if (recordings.isEmpty()) return
    item(key = "section-$titleRes") {
        Text(
            text = stringResource(titleRes).liveTvDisplayUppercase(),
            style = LiveTvType.groupHeader(),
            color = LiveTvColors.SecondaryText,
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp),
        )
    }
    items(recordings, key = { recording -> recording.id }) { recording ->
        RecordingRow(
            recording = recording,
            busy = recording.id in pendingIds,
            section = section,
            actions = actions,
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RecordingRow(
    recording: RecordingDto,
    busy: Boolean,
    section: RecordingSection,
    actions: RecordingRowActions,
) {
    val shape = LiveTvShapes.NestedGroupShape
    val context = LocalContext.current
    val running = section == RecordingSection.InProgress
    val rowFocus = actions.rowFocus.takeIf { actions.focusRowId == recording.id }
    val captured = remember(recording, context) {
        capturedWindowIfDifferent(recording)?.let { window ->
            formatRecordingTime(window.startMs, context) to formatRecordingTime(window.endMs, context)
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(LiveTvColors.CardRest)
            .border(1.dp, LiveTvColors.CardBorder, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = recording.title.orEmpty().ifBlank { recording.channelName.orEmpty() },
                style = LiveTvType.optionRow(),
                fontWeight = FontWeight.SemiBold,
                color = LiveTvColors.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(recording.channelName.orEmpty(), formatRecordingWindow(recording.start, recording.end, context))
                    .filter { it.isNotBlank() }
                    .joinToString(separator = " - "),
                style = LiveTvType.time(),
                color = LiveTvColors.SecondaryText,
                // The running row's buttons leave less room.
                maxLines = if (running) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (captured != null) {
                Text(
                    text = stringResource(
                        if (section == RecordingSection.Completed) {
                            R.string.livetv_recording_captured
                        } else {
                            R.string.livetv_recording_captures
                        },
                        captured.first,
                        captured.second,
                    ),
                    style = LiveTvType.rowDetail(),
                    color = LiveTvColors.Graphite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recording.playable) {
                LiveTvHeroActionPill(
                    label = stringResource(R.string.livetv_recordings_play),
                    icon = Icons.Filled.PlayArrow,
                    onClick = { actions.onPlay(recording.id) },
                    variant = LiveTvPillVariant.Hollow,
                    focusRequester = rowFocus,
                    heightOverride = 36.dp,
                    horizontalPaddingOverride = 16.dp,
                    iconSizeOverride = 16.dp,
                    iconLabelSpacingOverride = 6.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    enabled = !busy,
                )
            }
            val stopVisible = running && actions.canStop
            if (stopVisible) {
                LiveTvHeroActionPill(
                    label = stringResource(R.string.livetv_recording_stop_and_keep),
                    onClick = { actions.onStop(recording) },
                    variant = LiveTvPillVariant.Hollow,
                    focusRequester = rowFocus.takeIf { !recording.playable },
                    heightOverride = 36.dp,
                    horizontalPaddingOverride = 16.dp,
                    labelStyle = LiveTvType.tabLabel(),
                    enabled = !busy,
                )
            }
            RecordingDeleteButton(
                label = stringResource(
                    if (running) R.string.livetv_recording_cancel_and_delete else R.string.livetv_recordings_delete,
                ),
                onClick = { if (running) actions.onCancel(recording) else actions.onDelete(recording) },
                enabled = !busy,
                focusRequester = rowFocus.takeIf { !recording.playable && !stopVisible },
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RecordingDeleteButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    focusRequester: FocusRequester? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val foreground = if (isFocused) Color.White else LiveTvColors.StopText

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(LiveTvShapes.PillShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = LiveTvColors.StopRest,
            contentColor = LiveTvColors.StopText,
            focusedContainerColor = LiveTvColors.Stop,
            focusedContentColor = Color.White,
            pressedContainerColor = LiveTvColors.Stop,
            pressedContentColor = Color.White,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        modifier = Modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .alpha(if (enabled) 1f else 0.45f),
    ) {
        Row(
            modifier = Modifier
                .height(36.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier.padding(end = 2.dp),
            )
            Text(
                text = label,
                style = LiveTvType.tabLabel(),
                color = foreground,
                maxLines = 1,
            )
        }
    }
}

/** The local day and time window of a recording, respecting 12/24-hour clock when [context] is supplied. */
internal fun formatRecordingWindow(startUtc: String, endUtc: String, context: Context? = null): String {
    val start = parseGuideInstantMs(startUtc) ?: return ""
    val end = parseGuideInstantMs(endUtc) ?: return ""
    val locale = Locale.getDefault()
    return if (context != null) {
        val dayFormat = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEE"), locale)
        val timeFormat = DateFormat.getTimeFormat(context)
        val startDate = Date(start)
        val endDate = Date(end)
        "${dayFormat.format(startDate)} ${timeFormat.format(startDate)} - ${dayFormat.format(endDate)} ${timeFormat.format(endDate)}"
    } else {
        val format = SimpleDateFormat("EEE HH:mm", locale)
        "${format.format(Date(start))} - ${format.format(Date(end))}"
    }
}
