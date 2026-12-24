// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.reminders

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import app.grainwave.livetv.R

/** The system notification surface a reminder uses. */
interface ReminderNotifications {
    /** True while the app still has to ask for `POST_NOTIFICATIONS` (Android 13+ only). */
    fun needsPermission(): Boolean

    /** Creates the reminder notification channel; a no-op below Android O. */
    fun ensureChannel()

    /** Posts the notification for [reminder], replacing any previous one for the same identity. */
    fun post(reminder: Reminder)

    /** Removes the notification for the reminder identified by [key], if one is up. */
    fun cancel(key: String)

    /** Removes every posted reminder notification, including ones from an earlier process. */
    fun cancelAll()
}

/**
 * [ReminderNotifications] over the framework notification APIs.
 *
 * Framework builders rather than `NotificationCompat`: `:livetv-core` does not declare
 * `androidx.core` itself, and a library that only reaches it transitively cannot rely on those
 * symbols when the dependency graph changes. Every API-26 call is guarded, so `minSdk 24` stays
 * valid.
 *
 * The notification carries one action, "Watch", which opens
 * `grainwave://livetv/tune/{channelId}` (the intent filter lands in todo 37); tapping the body
 * opens the same deep link.
 */
class AndroidReminderNotifications(
    private val context: Context,
) : ReminderNotifications {
    override fun needsPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
    }

    override fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.livetv_reminder_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.livetv_reminder_channel_description)
        }
        manager.createNotificationChannel(channel)
    }

    override fun post(reminder: Reminder) {
        if (needsPermission()) return
        ensureChannel()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val watchIntent = Intent(Intent.ACTION_VIEW, Uri.parse(tuneDeepLink(reminder.channelId))).apply {
            setPackage(context.packageName)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
        }
        val notificationId = reminderNotificationId(reminder.key)
        val watchPendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            watchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH)
        }
        builder
            .setSmallIcon(R.drawable.livetv_ic_reminder)
            .setContentTitle(reminder.title)
            .setContentText(context.getString(R.string.livetv_reminder_notification_text))
            .setCategory(Notification.CATEGORY_EVENT)
            .setAutoCancel(true)
            .setContentIntent(watchPendingIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    context.getString(R.string.livetv_reminder_watch_action),
                    watchPendingIntent,
                ).build(),
            )

        manager.notify(notificationId, builder.build())
    }

    override fun cancel(key: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(reminderNotificationId(key))
    }

    override fun cancelAll() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (posted in manager.activeNotifications) {
            val channelId =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) posted.notification.channelId else null
            if (isReminderNotification(posted.id, channelId)) manager.cancel(posted.tag, posted.id)
        }
    }

    companion object {
        /** Notification channel id for reminders; created on first notification. */
        const val CHANNEL_ID: String = "livetv_reminders"

        /** The upper 16 bits every reminder notification id shares. */
        private const val NOTIFICATION_ID_BASE: Int = 0x4C560000

        /** Stable per-reminder notification id, so a reschedule replaces its notification. */
        fun reminderNotificationId(key: String): Int = NOTIFICATION_ID_BASE xor (key.hashCode() and 0xFFFF)

        /** Tells reminders from the app's other notifications, by id where there are no channels. */
        internal fun isReminderNotification(
            id: Int,
            channelId: String?,
        ): Boolean =
            if (channelId != null) {
                channelId == CHANNEL_ID
            } else {
                (id and 0xFFFF.inv()) == NOTIFICATION_ID_BASE
            }
    }
}
