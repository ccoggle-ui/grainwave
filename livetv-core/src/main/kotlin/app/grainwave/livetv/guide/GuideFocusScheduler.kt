// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.guide

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** One cell of the guide grid: the channel row and the time column the remote control is on. */
data class GuideFocus(
    val row: Int,
    val column: Int,
)

/**
 * Runs [onSettled] for a guide focus that has been still for [debounceMs] and cancels the
 * previous run when the focus moves.
 *
 * The guide ViewModel feeds this from its D-pad focus callback, which is the same place a
 * `snapshotFlow` over the focused cell would emit: fast D-pad scrolling only re-arms the
 * debounce, so nothing is fetched for cells passed over, and a new focus cancels an in-flight
 * prefetch through [collectLatest].
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class GuideFocusScheduler(
    scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onSettled: suspend (GuideFocus) -> Unit,
) {
    private val focus = MutableStateFlow<GuideFocus?>(null)

    private val job =
        scope.launch {
            focus
                .filterNotNull()
                .distinctUntilChanged()
                .debounce(debounceMs)
                .collectLatest { onSettled(it) }
        }

    /** Records a new focused cell; only a focus that remains for [debounceMs] is acted on. */
    fun onFocus(position: GuideFocus) {
        focus.value = position
    }

    /** Stops the scheduler and its in-flight [onSettled] run. */
    fun cancel() {
        job.cancel()
    }

    companion object {
        /** How long the focus must be still before its windows are fetched. */
        const val DEFAULT_DEBOUNCE_MS: Long = 150L
    }
}
