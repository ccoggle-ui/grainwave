// SPDX-License-Identifier: AGPL-3.0-or-later
package org.siloserver.silo.android.ui.screens.requests

import android.content.res.Resources
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.grainwave.livetv.R
import app.grainwave.requests.SentCancelState
import app.grainwave.requests.SentRequestCancels
import app.grainwave.requests.text
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.components.SiloConfirmDialog
import org.siloserver.silo.android.ui.theme.SiloSecondaryText
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.i18n.UiText
import org.siloserver.silo.model.request.MediaRequest
import org.siloserver.silo.model.request.MyRequestsBucket
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.RequestsRepository
import org.siloserver.silo.viewmodel.MyRequestsUiState
import org.siloserver.silo.viewmodel.RequestDetailUiState

// Cancelling a request that was already sent, for the phone's request screens.
// Without the server's plugin the state is empty and every transform here returns
// what it was given.

private const val REFRESH_TRIES = 3
private const val REFRESH_RETRY_MS = 2_000L

/** What one request screen needs; see [rememberSentRequestCancelUi]. */
internal class SentRequestCancelUi(
    private val cancels: SentRequestCancels,
    private val state: SentCancelState,
    private val resources: Resources,
    private val target: MutableState<MediaRequest?>,
) {
    /** My Requests with anything being cancelled kept among those on their way. */
    fun list(loaded: MyRequestsUiState): MyRequestsUiState {
        val records = loaded.requests
        val masked = records.map(state::mask)
        if (records.indices.all { records[it] === masked[it] }) return loaded
        return loaded.copy(buckets = MyRequestsBucket.bucket(masked))
    }

    /** The title page, saying "Cancelling..." while its request is being cancelled. */
    fun page(loaded: RequestDetailUiState, mediaType: String, tmdbId: Int): RequestDetailUiState {
        val record = loaded.record
        val stopping = (record != null && state.isCancelling(record)) || state.isCancellingTitle(mediaType, tmdbId)
        val canStop = record != null && state.canStop(record)
        if (!stopping && !canStop) return loaded
        return loaded.copy(
            record = record?.let(state::mask),
            canStopSent = canStop,
            stoppingLabel = if (stopping) UiText.Raw(resources.getString(R.string.grainwave_cancel_label)) else null,
        )
    }

    /** Opens the confirmation, when [record] is one that can still be stopped. */
    fun cancelAction(record: MediaRequest): (() -> Unit)? =
        if (state.canStop(record)) ({ confirm(record) }) else null

    fun confirm(record: MediaRequest) {
        target.value = record
    }

    /** Replaces a row's status while it is being cancelled, or after a cancel that did not work out. */
    fun statusLine(record: MediaRequest): String? =
        if (state.isCancelling(record)) {
            resources.getString(R.string.grainwave_cancel_label)
        } else {
            state.noteFor(record)?.text(resources)
        }

    /** The confirmation. It closes by itself once [records] no longer allow the cancel. */
    @Composable
    fun Confirmation(records: List<MediaRequest>) {
        val asked = target.value ?: return
        val record = records.firstOrNull { it.id == asked.id }
        if (record == null || !state.canStop(record)) {
            LaunchedEffect(asked) { target.value = null }
            return
        }
        SiloConfirmDialog(
            title = stringResource(R.string.grainwave_cancel_title),
            body = stringResource(R.string.grainwave_cancel_message),
            confirmLabel = stringResource(R.string.grainwave_cancel_confirm),
            dismissLabel = stringResource(R.string.grainwave_cancel_keep),
            onConfirm = {
                target.value = null
                cancels.start(record)
            },
            onDismiss = { target.value = null },
        )
    }
}

/**
 * Watches cancels while the screen is visible: toasts what happens and calls
 * [onChanged] when the request lists are out of date.
 */
@Composable
internal fun rememberSentRequestCancelUi(onChanged: () -> Unit): SentRequestCancelUi {
    val cancels = koinInject<SentRequestCancels>()
    val state by cancels.state.collectAsState()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestOnChanged by rememberUpdatedState(onChanged)
    // Saved, so a cancel that ended while another screen was on top still causes a re-read.
    var seenChanges by rememberSaveable { mutableIntStateOf(cancels.state.value.changes) }
    LaunchedEffect(cancels, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Listening before observe() reads, so its first news is not missed.
            launch(start = CoroutineStart.UNDISPATCHED) {
                cancels.events.collect { event ->
                    Toast.makeText(context, event.text(context.resources), Toast.LENGTH_SHORT).show()
                }
            }
            launch {
                cancels.state.map { it.changes }.distinctUntilChanged().collect { changes ->
                    if (changes != seenChanges) {
                        seenChanges = changes
                        latestOnChanged()
                    }
                }
            }
            cancels.observe()
        }
    }
    val target = remember { mutableStateOf<MediaRequest?>(null) }
    return SentRequestCancelUi(cancels, state, context.resources, target)
}

/** The title page's version: its re-read reuses a recent list, so the list is read afresh first. */
@Composable
internal fun rememberSentRequestCancelPageUi(reload: () -> Unit): SentRequestCancelUi {
    val repository = koinInject<RequestsRepository>()
    val scope = rememberCoroutineScope()
    return rememberSentRequestCancelUi {
        scope.launch {
            repeat(REFRESH_TRIES) { attempt ->
                if (attempt > 0) delay(REFRESH_RETRY_MS)
                if (repository.refreshMine() is ApiResult.Success) {
                    reload()
                    return@launch
                }
            }
        }
    }
}

/** The title page's line after a cancel that did not work out. */
@Composable
internal fun SentCancelNoteLine(record: MediaRequest?) {
    val state by koinInject<SentRequestCancels>().state.collectAsState()
    val note = record?.let(state::noteFor) ?: return
    Text(
        text = note.text(LocalContext.current.resources),
        fontSize = 12.sp,
        color = SiloSecondaryText,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** A row's visible Cancel, in one word and capped, so it leaves the title room on a small phone. */
@Composable
internal fun RequestRowCancelButton(onClick: () -> Unit) {
    Box(modifier = Modifier.widthIn(max = 144.dp)) {
        RequestCapsuleButton(title = stringResource(CommonR.string.requests_row_swipeCancel), icon = Icons.Filled.Close, onClick = onClick)
    }
}
