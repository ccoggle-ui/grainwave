// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.zap

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Digits typed on the remote control, held until the number is finished.
 *
 * A digit is appended to [digits] and restarts the commit timer; the number is committed
 * [commitDelayMs] after the last digit, or immediately when the viewer presses OK and the screen
 * calls [commit]. Non-digit input is ignored. The number is capped at [MAX_DIGITS] digits so a
 * stuck key cannot grow the buffer without bound.
 *
 * [onCommit] receives the typed number; resolving it against the group is [ChannelNavigator.jumpTo],
 * which is a separate step because the buffer knows nothing about the channel list.
 */
class NumberEntryBuffer(
    private val scope: CoroutineScope,
    private val scheduler: ZapScheduler = SystemZapScheduler,
    private val commitDelayMs: Long = DEFAULT_COMMIT_MS,
    private val onCommit: suspend (Int) -> Unit,
) {
    private val _digits = MutableStateFlow("")

    /** The digits typed so far, for the OSD overlay; empty when nothing is buffered. */
    val digits: StateFlow<String> = _digits.asStateFlow()

    private var job: Job? = null

    /** Appends [digit] (`0`..`9`) and restarts the commit timer; anything else is ignored. */
    fun onDigit(digit: Int) {
        if (digit !in 0..9) return
        val current = _digits.value
        if (current.length >= MAX_DIGITS) return
        _digits.value = current + digit
        restartTimer()
    }

    /**
     * Commits the buffered number now, as OK does, and cancels the timer.
     *
     * Returns the number that was committed, or `null` when nothing was buffered (or the buffer
     * somehow holds no number) so the caller can tell "OK with no digits" from a real tune.
     */
    suspend fun commit(): Int? {
        job?.cancel()
        job = null
        return commitPending()
    }

    /** Drops the buffered digits without committing, e.g. on back. */
    fun clear() {
        job?.cancel()
        job = null
        _digits.value = ""
    }

    private fun restartTimer() {
        job?.cancel()
        job =
            scope.launch {
                scheduler.await(commitDelayMs)
                // Drop the reference before committing, so a digit typed while onCommit is still
                // running starts a new timer instead of cancelling the commit that is in flight.
                job = null
                commitPending()
            }
    }

    private suspend fun commitPending(): Int? {
        val pending = _digits.value
        if (pending.isEmpty()) return null
        _digits.value = ""
        val number = pending.toIntOrNull() ?: return null
        onCommit(number)
        return number
    }

    companion object {
        /** How long the entry waits after the last digit before committing. */
        const val DEFAULT_COMMIT_MS: Long = 1_500L

        /** How many digits a channel number may have. */
        const val MAX_DIGITS: Int = 5
    }
}
