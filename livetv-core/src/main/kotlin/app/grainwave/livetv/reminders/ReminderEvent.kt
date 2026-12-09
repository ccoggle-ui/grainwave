// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.reminders

/**
 * In-app reminder event for the Android TV banner (todo 52).
 *
 * Emitted by [ReminderService.events] when a reminder reaches its lead time while the app is in
 * the foreground, i.e. when a system notification would be the wrong surface. The banner only has
 * to show [title] and offer [deepLink]; [reminder] carries the ids when it needs to look the game
 * or programme up.
 */
data class ReminderEvent(
    val reminder: Reminder,
    /** Epoch millis at which the event was produced. */
    val emittedAtMs: Long,
) {
    val kind: ReminderKind get() = reminder.kind
    val refId: String get() = reminder.refId
    val channelId: String get() = reminder.channelId
    val title: String get() = reminder.title
    val startUtc: String get() = reminder.startUtc

    /** `grainwave://livetv/tune/{channelId}` — the same target as the notification's action. */
    val deepLink: String get() = tuneDeepLink(reminder.channelId)
}
