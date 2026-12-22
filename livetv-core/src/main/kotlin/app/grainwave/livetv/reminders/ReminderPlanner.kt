// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.reminders

/** What the service must do with one reminder during a reconcile pass. */
sealed interface ReminderScheduleAction {
    /** Enqueue (or replace) the one-shot work for [reminder] so it fires after [delayMs]. */
    data class Schedule(
        val reminder: Reminder,
        val delayMs: Long,
    ) : ReminderScheduleAction

    /** Cancel the one-shot work for the reminder identified by [key]. */
    data class Cancel(val key: String) : ReminderScheduleAction
}

/** The outcome of one reconcile pass over the gateway list. */
data class ReminderPlan(
    /** Work to apply, cancels before schedules. */
    val actions: List<ReminderScheduleAction>,
    /** Reminders that now have live work, keyed by [Reminder.key]. */
    val active: Map<String, Reminder>,
    /** Reminders to keep in the local mirror: future, de-duplicated, gateway order. */
    val mirror: List<Reminder>,
    /** Reminders that were never scheduled because their start already passed or is unparseable. */
    val dropped: List<Reminder>,
)

/**
 * Pure scheduling core: turns the gateway's reminder list into work decisions.
 *
 * Rules, all of them testable without Android or a wall clock:
 * - the stable identity is ([ReminderKind], `refId`), so scheduling is idempotent per identity —
 *   a second pass over an unchanged list produces no [ReminderScheduleAction.Schedule];
 * - a moved start or a changed channel schedules again, because the queued work carries both;
 * - the delay is `start - 2 min - now`, floored at 0, so a reminder already inside its lead window
 *   fires immediately;
 * - a reminder whose start is at or before now is dropped: it is neither mirrored nor scheduled;
 * - a reminder already fired during this process (`firedKeys`, keyed by [Reminder.fireKey]) is not
 *   scheduled again, and its stale work is cancelled;
 * - a reminder that is no longer in the gateway list has its work cancelled.
 */
class ReminderPlanner(
    private val clockMs: () -> Long,
    private val leadTimeMs: Long = REMINDER_LEAD_TIME_MS,
) {
    /** Computes the reconcile pass for [remote] given the work [previouslyActive] and [firedKeys]. */
    fun plan(
        previouslyActive: Map<String, Reminder>,
        remote: List<Reminder>,
        firedKeys: Set<String> = emptySet(),
    ): ReminderPlan {
        val nowMs = clockMs()
        val unique = LinkedHashMap<String, Reminder>(remote.size)
        val dropped = mutableListOf<Reminder>()
        for (reminder in remote) {
            if (reminder.refId.isBlank() || reminder.channelId.isBlank()) continue
            val startMs = reminder.startMs()
            if (startMs == null || startMs <= nowMs) {
                dropped += reminder
                continue
            }
            unique[reminder.key] = reminder
        }

        val mirror = unique.values.toList()
        val active = LinkedHashMap<String, Reminder>(mirror.size)
        val scheduled = mutableListOf<ReminderScheduleAction>()
        for (reminder in mirror) {
            if (reminder.fireKey in firedKeys) continue
            active[reminder.key] = reminder
            val previous = previouslyActive[reminder.key]
            if (
                previous == null ||
                previous.startUtc != reminder.startUtc ||
                previous.channelId != reminder.channelId
            ) {
                val delayMs = ((reminder.startMs() ?: nowMs) - leadTimeMs - nowMs).coerceAtLeast(0L)
                scheduled += ReminderScheduleAction.Schedule(reminder = reminder, delayMs = delayMs)
            }
        }

        val cancelled = previouslyActive.keys
            .filter { it !in active }
            .map { ReminderScheduleAction.Cancel(it) }

        return ReminderPlan(
            actions = cancelled + scheduled,
            active = active,
            mirror = mirror,
            dropped = dropped,
        )
    }
}
