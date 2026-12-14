// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.reminders

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Lookup key for a programme reminder by its EPG [programmeId] (same format as [Reminder.key]). */
fun reminderProgrammeKey(programmeId: String): String =
    reminderKey(ReminderKind.PROGRAMME, programmeId)

/** Fallback lookup key matching a reminder by [channelId] and parsed UTC [startMs]. */
fun reminderChannelStartKey(channelId: String, startMs: Long): String =
    "slot/$channelId@$startMs"

/**
 * Builds the cheap lookup set of active reminder keys for [reminders]: each programme reminder's
 * [reminderProgrammeKey], plus [reminderChannelStartKey] for any reminder with a parseable start
 * so sports/game reminders and refreshed EPG ids still match the guide slot on that channel.
 */
fun reminderKeysOf(reminders: List<Reminder>): Set<String> {
    if (reminders.isEmpty()) return emptySet()
    val keys = HashSet<String>(reminders.size * 2)
    for (reminder in reminders) {
        if (reminder.kind == ReminderKind.PROGRAMME && reminder.refId.isNotBlank()) {
            keys += reminderProgrammeKey(reminder.refId)
        }
        val startMs = reminder.startMs()
        if (reminder.channelId.isNotBlank() && startMs != null) {
            keys += reminderChannelStartKey(reminder.channelId, startMs)
        }
    }
    return keys
}

/** True when this lookup set contains a reminder matching a guide programme on [channelId]. */
fun Set<String>.hasReminderFor(
    channelId: String,
    programmeId: String,
    startMs: Long,
): Boolean {
    if (isEmpty()) return false
    return (programmeId.isNotBlank() && reminderProgrammeKey(programmeId) in this) ||
        reminderChannelStartKey(channelId, startMs) in this
}

/** Read-only flow of active reminder lookup keys derived from [ReminderService.reminders]. */
val ReminderService.reminderKeys: Flow<Set<String>>
    get() = reminders.map(::reminderKeysOf).distinctUntilChanged()
