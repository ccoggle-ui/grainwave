// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.reminders

import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Enqueues the one-shot background work that posts a reminder notification.
 *
 * Narrow on purpose: [ReminderPlanner] owns *what* to schedule and the unit tests drive that
 * decision through a fake of this interface, so the WorkManager implementation can stay a
 * straight translation of a ([Reminder], delay) pair.
 */
interface ReminderScheduler {
    /**
     * Schedules [reminder] to be handled [delayMs] from now.
     *
     * Replaces any work already queued for the same [Reminder.key], which is what makes scheduling
     * idempotent per ([ReminderKind], `refId`): a repeated sync never leaves two pending copies.
     */
    fun schedule(reminder: Reminder, delayMs: Long)

    /** Cancels the work queued for the reminder identified by [key]. */
    fun cancel(key: String)
}

/**
 * [ReminderScheduler] over WorkManager: one unique one-shot work per reminder identity, named
 * `livetv_reminder:<kind>/<refId>`.
 *
 * The work is deliberately not expedited and carries no network constraint, so a device that is
 * asleep at `start - 2 min` still gets the notification as soon as it wakes, inside
 * [REMINDER_NOTIFICATION_GRACE_MS]; after that the worker drops it as stale.
 */
class WorkManagerReminderScheduler(
    private val workManager: WorkManager,
) : ReminderScheduler {
    override fun schedule(reminder: Reminder, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<ReminderNotificationWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .addTag(WORK_TAG)
            .setInputData(ReminderNotificationWorker.inputData(reminder))
            .build()
        workManager.enqueueUniqueWork(
            uniqueWorkName(reminder.key),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    override fun cancel(key: String) {
        workManager.cancelUniqueWork(uniqueWorkName(key))
    }

    companion object {
        /** Tag carried by every reminder work request, for `cancelAllWorkByTag`. */
        const val WORK_TAG: String = "livetv_reminder"

        /** Unique work name for one reminder identity. */
        fun uniqueWorkName(key: String): String = "$WORK_TAG:$key"
    }
}
