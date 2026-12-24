// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.reminders

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.allows
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.hidden.HiddenChannelGate

/** How late a notification may still be posted after the programme has started. */
const val REMINDER_NOTIFICATION_GRACE_MS: Long = 30L * 60L * 1000L

/**
 * Best-effort background worker that posts a system notification when a scheduled reminder reaches
 * `start - 2 min` while the app is not in the foreground.
 *
 * The worker re-checks the local mirror before posting: a reminder that was removed on another
 * device (or whose start moved) is dropped silently, and a reminder that fired while the app was
 * in the foreground was already cancelled by [ReminderService], so the in-app banner stays the only
 * surface in that case. Nothing is posted while the active profile may not use Live TV; the
 * reminder itself stays saved for the account's other profiles.
 */
class ReminderNotificationWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        val scheduled = inputReminder() ?: return Result.failure()
        ReminderWorkerDeps.snapshot()?.postIfStillDue(scheduled)
        return Result.success()
    }

    private fun inputReminder(): Reminder? {
        val kind = ReminderKind.fromWire(inputData.getString(PARAM_KIND)) ?: return null
        val refId = inputData.getString(PARAM_REF_ID)?.takeIf { it.isNotBlank() } ?: return null
        val channelId = inputData.getString(PARAM_CHANNEL_ID)?.takeIf { it.isNotBlank() } ?: return null
        val startUtc = inputData.getString(PARAM_START_UTC)?.takeIf { it.isNotBlank() } ?: return null
        val title = inputData.getString(PARAM_TITLE).orEmpty()
        return Reminder(
            kind = kind,
            refId = refId,
            channelId = channelId,
            startUtc = startUtc,
            title = title,
        )
    }

    companion object {
        const val PARAM_KIND: String = "kind"
        const val PARAM_REF_ID: String = "refId"
        const val PARAM_CHANNEL_ID: String = "channelId"
        const val PARAM_START_UTC: String = "startUtc"
        const val PARAM_TITLE: String = "title"

        /** The input data [WorkManagerReminderScheduler] enqueues for [reminder]. */
        fun inputData(reminder: Reminder) = workDataOf(
            PARAM_KIND to reminder.kind.wireValue,
            PARAM_REF_ID to reminder.refId,
            PARAM_CHANNEL_ID to reminder.channelId,
            PARAM_START_UTC to reminder.startUtc,
            PARAM_TITLE to reminder.title,
        )
    }
}

/** The collaborators a reminder worker run needs. */
data class ReminderWorkerDependencySet(
    val mirror: ReminderMirror,
    val notifications: ReminderNotifications,
    val profileGate: LiveTvProfileGate,
    val clockMs: () -> Long,
    val hiddenGate: HiddenChannelGate? = null,
)

/** Posts [scheduled] unless it was removed, moved, is too late, or may not be shown now. */
internal suspend fun ReminderWorkerDependencySet.postIfStillDue(scheduled: Reminder) {
    val current = mirror.load().firstOrNull { it.key == scheduled.key }
    if (current == null || current.startUtc != scheduled.startUtc) return

    val startMs = current.startMs() ?: return
    if (clockMs() > startMs + REMINDER_NOTIFICATION_GRACE_MS) return
    if (hiddenGate != null && !hiddenGate.allowsChannelId(current.channelId)) return
    if (!profileGate.allows()) return

    notifications.post(current)
    // The profile may have changed since the check above, and ReminderService may have cleared the
    // notifications before this one was up. A block that lands after this line clears it there.
    if (!profileGate.isAllowedNow()) notifications.cancel(current.key)
}

/**
 * Process-wide access point for the collaborators a WorkManager-instantiated
 * [ReminderNotificationWorker] cannot receive through its constructor.
 *
 * Runnable work is created from a class name by WorkManager's default factory, and
 * `io.insert-koin:koin-androidx-workmanager` is not a `:livetv-core` dependency, so the worker
 * looks its collaborators up here instead. `RemindersModule` installs them when it builds
 * [ReminderService]; until then — and in plain JVM tests — [snapshot] returns null and the worker
 * exits without posting.
 */
object ReminderWorkerDeps {
    @Volatile
    private var dependencies: ReminderWorkerDependencySet? = null

    /** Installs the collaborators the worker uses; called once from `RemindersModule`. */
    fun install(
        mirror: ReminderMirror,
        notifications: ReminderNotifications,
        profileGate: LiveTvProfileGate,
        clockMs: () -> Long = System::currentTimeMillis,
        hiddenGate: HiddenChannelGate? = null,
    ) {
        dependencies = ReminderWorkerDependencySet(
            mirror = mirror,
            notifications = notifications,
            profileGate = profileGate,
            clockMs = clockMs,
            hiddenGate = hiddenGate,
        )
    }

    /** The installed collaborators, or null when nothing installed them (unit tests, early runs). */
    fun snapshot(): ReminderWorkerDependencySet? = dependencies
}
