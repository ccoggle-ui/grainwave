// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.reminders

import app.grainwave.livetv.api.ReminderRequest
import app.grainwave.livetv.api.UserReminderDto
import app.grainwave.livetv.guide.parseGuideInstantMs
import kotlin.math.abs

/** How far before a programme starts a reminder fires when the viewer has not chosen a lead time. */
const val REMINDER_LEAD_TIME_MS: Long = 2L * 60L * 1000L

/** The lead times the settings screen offers, in minutes: 1, 2 or 5. */
val REMINDER_LEAD_MINUTE_OPTIONS: List<Int> = listOf(1, 2, 5)

/** The lead time in force until the viewer picks another; equals [REMINDER_LEAD_TIME_MS] in minutes. */
const val REMINDER_LEAD_MINUTES_DEFAULT: Int = 2

/** Milliseconds in one minute, for turning a lead-time preference into a scheduling figure. */
private const val MINUTE_MS: Long = 60L * 1000L

/** Maps a lead time in minutes onto the milliseconds the planner schedules with. */
fun reminderLeadMs(minutes: Int): Long = minutes.coerceAtLeast(0) * MINUTE_MS

/**
 * The offered lead time nearest to [minutes].
 *
 * `reminder_lead_minutes` is read back through this, so a stored value that is not offered (an
 * older build, a hand-edited store) still schedules something sensible instead of failing a sync.
 */
fun normalizeReminderLeadMinutes(minutes: Int): Int = REMINDER_LEAD_MINUTE_OPTIONS
    .minByOrNull { option -> abs(option - minutes) }
    ?: REMINDER_LEAD_MINUTES_DEFAULT

/** The offered lead time after [minutes] in menu order, wrapping from the last back to the first. */
fun nextReminderLeadMinutes(minutes: Int): Int {
    val options = REMINDER_LEAD_MINUTE_OPTIONS
    val index = options.indexOf(normalizeReminderLeadMinutes(minutes))
    return options[(index + 1) % options.size]
}

/** How often a running app re-reads `/me/reminders` to pick up another device's changes. */
const val REMINDER_SYNC_INTERVAL_MS: Long = 15L * 60L * 1000L

/** Deep-link prefix the reminder notification's "Watch" action opens (intent filter in todo 37). */
const val TUNE_DEEP_LINK_PREFIX: String = "grainwave://livetv/tune/"

/**
 * The two reminder kinds the gateway accepts on `/api/v1/me/reminders`, with the exact `kind`
 * values `UserSyncEndpoints.TryNormalizeReminderKind` normalizes to.
 */
enum class ReminderKind(val wireValue: String) {
    /** A guide programme; [Reminder.refId] is the EPG programme id. */
    PROGRAMME("programme"),

    /** A sports game; [Reminder.refId] is the gateway game id. */
    GAME("game"),
    ;

    companion object {
        /** Maps a gateway `kind` value (case-insensitively) to a kind, or null when unknown. */
        fun fromWire(raw: String?): ReminderKind? {
            val value = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireValue == value }
        }
    }
}

/**
 * One reminder synced from `GET /api/v1/me/reminders`.
 *
 * The gateway is the source of truth; this is both the local mirror entry and the payload for
 * creating a reminder. A reminder's stable identity is ([kind], [refId]) — see [key] — so a
 * programme and a game with the same id never collide.
 *
 * [startUtc] is the gateway's ISO-8601 UTC start instant, kept verbatim so it round-trips back
 * into [ReminderRequest] and into the local mirror without a time-zone dependency.
 */
data class Reminder(
    val kind: ReminderKind,
    val refId: String,
    val channelId: String,
    val startUtc: String,
    val title: String,
) {
    /** Stable scheduling identity: `game/401234`, `programme/epg-1234`. */
    val key: String get() = reminderKey(kind, refId)

    /** Identity of one *firing* of this reminder; a moved start is a different firing. */
    val fireKey: String get() = "$key@$startUtc"

    /** Start instant in epoch millis, or null when [startUtc] is not a parseable ISO instant. */
    fun startMs(): Long? = parseReminderInstantMs(startUtc)

    /**
     * Epoch millis at which the reminder should fire (`start - [leadTimeMs]`), if parseable.
     *
     * The default keeps the constant that was always subtracted; [ReminderService] passes the lead
     * time from `reminder_lead_minutes` instead, so planning and firing agree.
     */
    fun fireAtMs(leadTimeMs: Long = REMINDER_LEAD_TIME_MS): Long? = startMs()?.let { it - leadTimeMs }

    /** Gateway request body for creating this reminder. */
    fun toRequest(): ReminderRequest = ReminderRequest(
        kind = kind.wireValue,
        refId = refId,
        channelId = channelId,
        startUtc = startUtc,
        title = title,
    )
}

/** Stable scheduling identity for a ([kind], [refId]) pair. */
fun reminderKey(kind: ReminderKind, refId: String): String = "${kind.wireValue}/$refId"

/** Maps the domain model back onto the gateway's reminder shape (used by the local mirror). */
fun Reminder.toUserReminderDto(): UserReminderDto = UserReminderDto(
    kind = kind.wireValue,
    refId = refId,
    channelId = channelId,
    startUtc = startUtc,
    title = title,
)

/** Maps a gateway reminder onto the domain model, or null when its kind is unknown. */
fun UserReminderDto.toReminder(): Reminder? {
    val parsedKind = ReminderKind.fromWire(kind) ?: return null
    if (refId.isBlank() || channelId.isBlank()) return null
    return Reminder(
        kind = parsedKind,
        refId = refId,
        channelId = channelId,
        startUtc = startUtc,
        title = title,
    )
}

/**
 * Builds the `grainwave://livetv/tune/{channelId}` deep link the notification's "Watch" action
 * opens. The path segment is percent-encoded, so a channel id with a reserved character still
 * produces a single-segment URI.
 */
fun tuneDeepLink(channelId: String): String = TUNE_DEEP_LINK_PREFIX + encodeDeepLinkSegment(channelId)

private const val HEX_DIGITS = "0123456789ABCDEF"

/**
 * Percent-encodes every byte outside the RFC 3986 unreserved set. Hand-rolled rather than
 * `android.net.Uri.encode`, both because `:livetv-core` aims to stay testable on the JVM and
 * because `java.time`/`android.net` parsing would need API-level guards the module does not carry.
 */
fun encodeDeepLinkSegment(raw: String): String {
    val bytes = raw.toByteArray(Charsets.UTF_8)
    val out = StringBuilder(bytes.size)
    for (byte in bytes) {
        val value = byte.toInt() and 0xFF
        val char = value.toChar()
        val unreserved = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
            char == '-' || char == '.' || char == '_' || char == '~'
        if (unreserved) {
            out.append(char)
        } else {
            out.append('%').append(HEX_DIGITS[value shr 4]).append(HEX_DIGITS[value and 0x0F])
        }
    }
    return out.toString()
}

/**
 * The epoch milliseconds of a gateway `startUtc`, or null when it cannot be read.
 *
 * Delegates to the guide package's hand-written ISO-8601 reader (`parseGuideInstantMs`) so the
 * module keeps exactly one timestamp parser: `:livetv-core` targets `minSdk 24` without
 * core-library desugaring, where `java.time` classes are missing on API 24-25.
 */
fun parseReminderInstantMs(raw: String?): Long? = raw?.let { parseGuideInstantMs(it) }
