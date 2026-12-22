// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.zap

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Cyclic navigator over the ordering of the group being watched.
 *
 * Stepping past either end wraps around within the same list, so D-pad Up/Down never leaves the
 * active group. A single-channel group returns `null` when already on that channel, so pressing
 * Up/Down does not re-open the active stream. An unknown current id — nothing playing yet, or the
 * channel was just removed from the group by a catalog refresh — enters at the start when stepping
 * forward and at the end when stepping backward. A sports-only channel steps within its own group,
 * see [ZapChannelSource.channelsAround].
 *
 * Time lives only in [ChannelZapDebouncer]: [next], [previous], [step] and [jumpTo] only read the
 * ordering. Wire a debouncer into the constructor and [zap] also waits it out before tuning, so a
 * burst of presses collapses into one stream open.
 */
class ChannelNavigator(
    private val source: ZapChannelSource,
    private val debouncer: ChannelZapDebouncer? = null,
) {
    /** The group's channel ids in zap order, for the mini-guide and for logging. */
    fun channelIds(): List<String> = source.channels().map { it.channelId }

    /** How many channels the group currently holds. */
    val size: Int get() = source.channels().size

    /** The channel after [currentId], wrapping at the end of the group. */
    fun next(currentId: String?): ZapTarget? = step(currentId, 1)

    /** The channel before [currentId], wrapping at the start of the group. */
    fun previous(currentId: String?): ZapTarget? = step(currentId, -1)

    /** The channel [delta] places away from [currentId], cyclically; `null` when it cannot move. */
    fun step(currentId: String?, delta: Int): ZapTarget? {
        val channels = source.channelsAround(currentId)
        if (channels.isEmpty() || delta == 0) return null
        val index = channels.indexOfFirst { it.channelId == currentId }
        if (index < 0) {
            return ZapTarget.from(if (delta > 0) channels.first() else channels.last())
        }
        if (channels.size == 1) return null
        val targetIndex = (index + delta).mod(channels.size)
        return ZapTarget.from(channels[targetIndex])
    }

    /**
     * The target for a number typed on the remote: the first channel numbered at or above
     * [number].
     *
     * Typing `12` where the group holds `10` and `20` tunes `20`, never `10`; an exact match wins.
     * `null` means no channel in the group is numbered at or above [number] (or the group has no
     * numbered channels): the caller stays on the current stream and shows its not-found state
     * rather than wrapping to the lowest channel, which would look like a random tune.
     *
     * A sports-only channel answers to its exact number only, and after an exact match in the group,
     * so a number is never rounded to a channel the guide does not show.
     */
    fun jumpTo(number: Double): ZapTarget? {
        val inGroup =
            source
                .channels()
                .mapNotNull { channel -> channel.number?.let { value -> value to channel } }
                .filter { (value, _) -> value >= number }
                .minByOrNull { (value, _) -> value }
                ?.second
        val target =
            inGroup?.takeIf { it.number == number }
                ?: source.sportsOnlyChannels().firstOrNull { it.number == number }
                ?: inGroup
        return target?.let(ZapTarget::from)
    }

    /**
     * Steps one channel [direction] and schedules its tune when a [ChannelZapDebouncer] is wired in.
     *
     * Returns the target that was scheduled, or `null` when the press changes nothing (empty or
     * single-channel group). The target is returned immediately, before the debounce elapses, so a
     * banner can show it while the stream open waits.
     */
    fun zap(
        direction: ZapDirection,
        currentId: String?,
    ): ZapTarget? {
        val target =
            when (direction) {
                ZapDirection.UP -> previous(currentId)
                ZapDirection.DOWN -> next(currentId)
            }
        if (target != null) debouncer?.schedule(target)
        return target
    }

    /** Drops a pending debounced tune, e.g. when the viewer opens the guide instead. */
    fun cancel() {
        debouncer?.cancel()
    }
}

/**
 * Debounces channel-change targets so rapid D-pad presses wait [debounceMs] after the last press
 * before invoking [onTune].
 *
 * Every wait goes through [ZapScheduler], so a test drives the debounce with virtual time.
 */
class ChannelZapDebouncer(
    private val scope: CoroutineScope,
    private val scheduler: ZapScheduler = SystemZapScheduler,
    val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onTune: suspend (ZapTarget) -> Unit,
) {
    private var job: Job? = null

    /** Arms the debounce for [target], replacing any target still waiting. */
    fun schedule(target: ZapTarget) {
        job?.cancel()
        job =
            scope.launch {
                scheduler.await(debounceMs)
                onTune(target)
            }
    }

    /** Drops a waiting target; the stream keeps playing what it already plays. */
    fun cancel() {
        job?.cancel()
        job = null
    }

    companion object {
        /** How long the last press must stand before its stream open starts. */
        const val DEFAULT_DEBOUNCE_MS: Long = 600L
    }
}
