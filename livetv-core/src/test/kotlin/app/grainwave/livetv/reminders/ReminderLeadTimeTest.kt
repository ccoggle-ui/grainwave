// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.reminders

import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `reminder_lead_minutes`: what the preference is allowed to hold, and that the figure the planner
 * enqueues work with is also the one the in-app firing path uses.
 *
 * The service runs against a fake scheduler, mirror, notification surface and a mutable `nowMs`, so
 * no assertion touches the wall clock and nothing sleeps. `leadMs` stands in for the preference the
 * Koin provider reads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderLeadTimeTest {

    /** 2026-01-01T00:00:00Z, the fixed origin every test schedules against. */
    private val baseMs: Long = 1_767_225_600_000L
    private var nowMs: Long = baseMs

    /** The lead time the service resolves, as if it had read `reminder_lead_minutes`. */
    private var leadMs: Long = REMINDER_LEAD_TIME_MS

    @Test
    fun `the default lead time is still the two minutes the constant carried`() {
        assertEquals(REMINDER_LEAD_TIME_MS, reminderLeadMs(REMINDER_LEAD_MINUTES_DEFAULT))
        assertEquals(60_000L, reminderLeadMs(1))
        assertEquals(120_000L, reminderLeadMs(2))
        assertEquals(300_000L, reminderLeadMs(5))

        val startsNow = Reminder(
            kind = ReminderKind.PROGRAMME,
            refId = "p1",
            channelId = "101",
            startUtc = Instant.ofEpochMilli(baseMs).toString(),
            title = "Some programme",
        )
        assertEquals(baseMs - REMINDER_LEAD_TIME_MS, startsNow.fireAtMs())
        assertEquals(baseMs - reminderLeadMs(5), startsNow.fireAtMs(reminderLeadMs(5)))
    }

    @Test
    fun `only one two and five minutes are offered and anything else snaps to the nearest`() {
        assertEquals(listOf(1, 2, 5), REMINDER_LEAD_MINUTE_OPTIONS)
        assertEquals(1, normalizeReminderLeadMinutes(1))
        assertEquals(2, normalizeReminderLeadMinutes(2))
        assertEquals(2, normalizeReminderLeadMinutes(3))
        assertEquals(5, normalizeReminderLeadMinutes(4))
        assertEquals(5, normalizeReminderLeadMinutes(60))
        assertEquals(1, normalizeReminderLeadMinutes(-3))
    }

    @Test
    fun `cycling the lead time walks one two five and wraps`() {
        assertEquals(2, nextReminderLeadMinutes(1))
        assertEquals(5, nextReminderLeadMinutes(2))
        assertEquals(1, nextReminderLeadMinutes(5))
        assertEquals(1, nextReminderLeadMinutes(60))
    }

    @Test
    fun `scheduling uses the configured lead time`() = runTest {
        leadMs = reminderLeadMs(5)
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)

        assertTrue(service.sync())

        assertEquals(listOf("programme/p1"), scheduler.scheduleCalls)
        assertEquals(5 * MINUTE, scheduler.scheduled.getValue("programme/p1"))
    }

    @Test
    fun `the default lead time still schedules two minutes before the start`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()

        reminderService(source, scheduler).sync()

        assertEquals(8 * MINUTE, scheduler.scheduled.getValue("programme/p1"))
    }

    @Test
    fun `firing follows the lead time the work was scheduled with`() = runTest {
        leadMs = reminderLeadMs(5)
        val service = reminderService(FakeSource(listOf(programme(startInMs = 10 * MINUTE))))

        service.sync()

        // Five minutes before the start: the configured lead has passed, the 2-minute one has not.
        nowMs = baseMs + 5 * MINUTE

        assertEquals(1, service.dispatchDueEvents().size)
    }

    @Test
    fun `the default lead time does not fire five minutes early`() = runTest {
        val service = reminderService(FakeSource(listOf(programme(startInMs = 10 * MINUTE))))

        service.sync()

        nowMs = baseMs + 5 * MINUTE
        assertEquals(0, service.dispatchDueEvents().size)

        nowMs = baseMs + 8 * MINUTE
        assertEquals(1, service.dispatchDueEvents().size)
    }

    @Test
    fun `a reminder already scheduled keeps its fire time when the lead time changes`() = runTest {
        val source = FakeSource(listOf(programme(refId = "p1", startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)
        service.sync()

        // The viewer moves the setting in Settings: the reconcile pass does not re-time work it
        // already enqueued, and the reminder scheduled after the change gets the new lead.
        leadMs = reminderLeadMs(5)
        source.reminders = listOf(
            programme(refId = "p1", startInMs = 10 * MINUTE),
            programme(refId = "p2", startInMs = 20 * MINUTE),
        )
        service.sync()

        assertEquals(listOf("programme/p1", "programme/p2"), scheduler.scheduleCalls)
        assertEquals(8 * MINUTE, scheduler.scheduled.getValue("programme/p1"))
        assertEquals(15 * MINUTE, scheduler.scheduled.getValue("programme/p2"))
    }

    // --- helpers -----------------------------------------------------------------------------

    private fun TestScope.reminderService(
        source: ReminderSource,
        scheduler: ReminderScheduler = FakeScheduler(),
    ): ReminderService = ReminderService(
        source = source,
        mirror = FakeMirror(),
        scheduler = scheduler,
        notifications = FakeNotifications(),
        scope = backgroundScope,
        profileGate = FakeLiveTvProfileGate(),
        clockMs = { nowMs },
        leadTimeMsProvider = { leadMs },
    )

    private fun programme(
        refId: String = "p1",
        startInMs: Long = 10 * MINUTE,
    ): Reminder = Reminder(
        kind = ReminderKind.PROGRAMME,
        refId = refId,
        channelId = "101",
        startUtc = Instant.ofEpochMilli(nowMs + startInMs).toString(),
        title = "Some programme",
    )

    private class FakeScheduler : ReminderScheduler {
        val scheduled = mutableMapOf<String, Long>()
        val scheduleCalls = mutableListOf<String>()

        override fun schedule(reminder: Reminder, delayMs: Long) {
            scheduled[reminder.key] = delayMs
            scheduleCalls += reminder.key
        }

        override fun cancel(key: String) {
            scheduled.remove(key)
        }
    }

    private class FakeMirror : ReminderMirror {
        var stored: List<Reminder> = emptyList()

        override suspend fun load(): List<Reminder> = stored

        override suspend fun save(reminders: List<Reminder>) {
            stored = reminders
        }
    }

    private class FakeNotifications : ReminderNotifications {
        override fun needsPermission(): Boolean = false

        override fun ensureChannel() = Unit

        override fun post(reminder: Reminder) = Unit

        override fun cancel(key: String) = Unit

        override fun cancelAll() = Unit
    }

    private class FakeSource(
        var reminders: List<Reminder> = emptyList(),
    ) : ReminderSource {
        override suspend fun fetch(ifNoneMatch: String?): ReminderSourceResult =
            ReminderSourceResult.Success(reminders)

        override suspend fun create(
            reminder: Reminder,
            ifMatch: String?,
        ): ReminderSourceResult = ReminderSourceResult.Success(reminders + reminder)

        override suspend fun remove(
            kind: ReminderKind,
            refId: String,
            ifMatch: String?,
        ): ReminderSourceResult =
            ReminderSourceResult.Success(reminders.filterNot { it.key == reminderKey(kind, refId) })
    }

    private companion object {
        const val MINUTE: Long = 60L * 1000L
    }
}
