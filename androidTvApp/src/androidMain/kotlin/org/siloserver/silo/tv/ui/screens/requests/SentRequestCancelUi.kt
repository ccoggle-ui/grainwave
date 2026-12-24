// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.tv.ui.screens.requests

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.grainwave.livetv.R
import app.grainwave.requests.CancelNote
import app.grainwave.requests.SentCancelState
import app.grainwave.requests.SentRequestCancels
import app.grainwave.requests.text
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.i18n.UiText
import org.siloserver.silo.model.request.MediaRequest
import org.siloserver.silo.model.request.MyRequestsBucket
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.RequestsRepository
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle
import org.siloserver.silo.tv.ui.focus.TvContentInitialFocusMaxAttempts
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.viewmodel.RequestDetailUiState
import org.siloserver.silo.viewmodel.RequestDetailViewModel

// Cancelling requests that were already sent, on the TV request screens. Without the server's
// plugin every transform here returns what it was given.

/** How long an event's message stays in the title page's action row. */
private const val EventMessageMs = 4_000L

private const val REFRESH_TRIES = 3
private const val REFRESH_RETRY_MS = 2_000L

/** The Requests page's rows, as cancelling sees them. */
internal class SentCancelList(
    private val state: SentCancelState,
    /** The user's requests, one being cancelled kept among those on their way. */
    val records: List<MediaRequest>,
    private val confirm: (MediaRequest) -> Unit,
) {
    fun canCancel(record: MediaRequest, silo: (MediaRequest) -> Boolean): Boolean =
        !state.isCancelling(record) && (silo(record) || state.canStop(record))

    fun canRemove(record: MediaRequest, silo: (MediaRequest) -> Boolean): Boolean =
        !state.isCancelling(record) && silo(record)

    /** A sent request is confirmed first; a pending one goes to [silo] as before. */
    fun cancel(record: MediaRequest, silo: (MediaRequest) -> Unit) {
        if (state.canStop(record)) confirm(record) else silo(record)
    }

    /** Replaces the card's status while the request is being cancelled. */
    fun cardStatus(record: MediaRequest): UiText? =
        UiText.Res(R.string.grainwave_cancel_label).takeIf { state.isCancelling(record) }

    /** Replaces the preview panel's status: cancelling, or what the last cancel left behind. */
    fun previewStatus(item: TvRequestItem): UiText? {
        val record = (item as? TvRequestItem.Record)?.record ?: return null
        return cardStatus(record) ?: state.noteFor(record)?.uiText()
    }
}

@Composable
internal fun rememberSentCancelList(
    records: List<MediaRequest>,
    onMessage: suspend (UiText) -> Unit,
    onChanged: suspend () -> Unit,
): SentCancelList {
    val cancels: SentRequestCancels = koinInject()
    val state by cancels.state.collectAsState()
    val scope = rememberCoroutineScope()
    SentCancelEffects(
        cancels = cancels,
        onMessage = { scope.launch { onMessage(it) } },
        onChanged = { scope.launch { onChanged() } },
    )
    val confirm = rememberSentCancelConfirm(cancels, state, records)
    val masked = remember(state, records) {
        val masked = records.map(state::mask)
        if (masked.indices.all { masked[it] === records[it] }) {
            records
        } else {
            MyRequestsBucket.bucket(masked).flatMap { it.second }
        }
    }
    return remember(state, masked) { SentCancelList(state, masked, confirm) }
}

/** The title page, as cancelling sees it. */
internal class SentCancelDetail(
    val state: RequestDetailUiState,
    private val eventMessage: UiText?,
    private val note: UiText?,
    private val stop: (() -> Unit)?,
) {
    fun cancel(silo: () -> Unit) {
        stop?.invoke() ?: silo()
    }

    /** The action row's one line: an action's message first, then the news, then the quiet note. */
    fun line(): UiText? =
        state.actionErrorMessage?.text ?: eventMessage ?: state.shownFollowNotice?.text ?: note
}

@Composable
internal fun rememberSentCancelDetail(
    mediaType: String,
    tmdbId: Int,
    loaded: RequestDetailUiState,
    viewModel: RequestDetailViewModel,
    repository: RequestsRepository,
    primaryActionFocusRequester: FocusRequester,
    primaryHasFocus: () -> Boolean,
): SentCancelDetail {
    val cancels: SentRequestCancels = koinInject()
    val state by cancels.state.collectAsState()
    val scope = rememberCoroutineScope()
    var eventMessage by remember { mutableStateOf<UiText?>(null) }
    LaunchedEffect(eventMessage) {
        if (eventMessage == null) return@LaunchedEffect
        delay(EventMessageMs)
        eventMessage = null
    }
    SentCancelEffects(
        cancels = cancels,
        onMessage = { eventMessage = it },
        onChanged = {
            scope.launch {
                repeat(REFRESH_TRIES) { attempt ->
                    if (attempt > 0) delay(REFRESH_RETRY_MS)
                    if (repository.refreshMine() is ApiResult.Success) {
                        viewModel.load()
                        return@launch
                    }
                }
            }
        },
    )
    val record = loaded.record
    val confirm = rememberSentCancelConfirm(cancels, state, listOfNotNull(record)) {
        // The Cancel pill may be gone, so focus returns to the pill that never leaves.
        scope.launch {
            withFrameNanos { }
            requestFocusUntilObserved(
                maxAttempts = TvContentInitialFocusMaxAttempts,
                awaitAttempt = { withFrameNanos { } },
                requestFocus = primaryActionFocusRequester::requestFocus,
                isFocused = primaryHasFocus,
            )
        }
    }
    val masked = record?.let(state::mask)
    val canStop = record != null && state.canStop(record)
    val cancelling = (record != null && state.isCancelling(record)) || state.isCancellingTitle(mediaType, tmdbId)
    val stoppingLabel = UiText.Res(R.string.grainwave_cancel_label).takeIf { cancelling }
    val shown = if (masked === record && !canStop && !cancelling) {
        loaded
    } else {
        loaded.copy(record = masked, canStopSent = canStop, stoppingLabel = stoppingLabel)
    }
    return SentCancelDetail(
        state = shown,
        eventMessage = eventMessage,
        note = record?.let(state::noteFor)?.uiText(),
        stop = record?.takeIf { canStop }?.let { { confirm(it) } },
    )
}

private fun CancelNote.uiText(): UiText =
    UiText.Res(
        when (this) {
            CancelNote.Arrived -> R.string.grainwave_cancel_arrived
            CancelNote.GaveUp -> R.string.grainwave_cancel_gaveUp
        },
    )

/** Watches while the screen is visible, and calls [onChanged] when the request lists are out of date. */
@Composable
private fun SentCancelEffects(
    cancels: SentRequestCancels,
    onMessage: (UiText) -> Unit,
    onChanged: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val resources by rememberUpdatedState(LocalContext.current.resources)
    val latestMessage by rememberUpdatedState(onMessage)
    val latestChanged by rememberUpdatedState(onChanged)
    // Saved, so a cancel that ended while another screen was on top still causes a re-read.
    var seenChanges by rememberSaveable { mutableIntStateOf(cancels.state.value.changes) }
    LaunchedEffect(cancels, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Listening before the first read, so nothing it finds is missed.
            launch(start = CoroutineStart.UNDISPATCHED) {
                cancels.events.collect { latestMessage(UiText.Raw(it.text(resources))) }
            }
            launch {
                cancels.state.map { it.changes }.distinctUntilChanged().collect { changes ->
                    if (changes != seenChanges) {
                        seenChanges = changes
                        latestChanged()
                    }
                }
            }
            cancels.observe()
        }
    }
}

/**
 * The confirmation before a sent request is cancelled. Returns what opens it. It closes by itself
 * once the request is being cancelled or can no longer be stopped.
 */
@Composable
private fun rememberSentCancelConfirm(
    cancels: SentRequestCancels,
    state: SentCancelState,
    records: List<MediaRequest>,
    onClosed: () -> Unit = {},
): (MediaRequest) -> Unit {
    var targetId by remember { mutableStateOf<String?>(null) }
    val target = records.firstOrNull { it.id == targetId }?.takeIf(state::canStop)
    val latestClosed by rememberUpdatedState(onClosed)
    fun close() {
        targetId = null
        latestClosed()
    }
    LaunchedEffect(targetId, target == null) {
        if (targetId != null && target == null) close()
    }
    if (target != null) {
        // Keep request comes first and takes focus, so a stray Select stops nothing.
        TvDialog(
            title = stringResource(R.string.grainwave_cancel_title),
            message = stringResource(R.string.grainwave_cancel_message),
            onDismissRequest = ::close,
            actions = listOf(
                TvDialogAction(label = stringResource(R.string.grainwave_cancel_keep), onClick = ::close),
                TvDialogAction(
                    label = stringResource(R.string.grainwave_cancel_confirm),
                    onClick = {
                        cancels.start(target)
                        close()
                    },
                    style = TvDialogActionStyle.Destructive,
                ),
            ),
        )
    }
    return remember { { record: MediaRequest -> targetId = record.id } }
}
