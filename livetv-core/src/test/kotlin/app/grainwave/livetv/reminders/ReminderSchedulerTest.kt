// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.reminders

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.testing.FakeLiveTvProfileGate
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scheduling behaviour of [ReminderService], driven through a fake [ReminderScheduler].
 *
 * `androidx.work:work-testing` is not in `gradle/libs.versions.toml` or
 * `gradle/verification-metadata.xml`, so this test never touches WorkManager: it asserts the work
 * the service *decides* to enqueue, which is the whole scheduling contract. Time is a mutable
 * `nowMs` and the coroutine clock is the test dispatcher's virtual clock, so nothing sleeps and no
 * assertion depends on the wall clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderSchedulerTest {

    /** 2026-01-01T00:00:00Z, the fixed origin every test schedules against. */
    private val baseMs: Long = 1_767_225_600_000L
    private var nowMs: Long = baseMs

    @Test
    fun `reads the start instants the gateway sends`() {
        assertEquals(baseMs, reminderAt("2026-01-01T00:00:00Z").startMs())
        assertEquals(baseMs, reminderAt("2026-01-01T00:00:00+00:00").startMs())
        assertEquals(baseMs, reminderAt("2025-12-31T19:00:00-05:00").startMs())
        assertEquals(baseMs + 500, reminderAt("2026-01-01T00:00:00.5000000Z").startMs())
        assertNull(reminderAt("not a date").startMs())
        assertNull(reminderAt("").startMs())
    }

    @Test
    fun `builds the tune deep link for the notification action`() {
        assertEquals("grainwave://livetv/tune/101", tuneDeepLink("101"))
        assertEquals("grainwave://livetv/tune/a%20b", tuneDeepLink("a b"))
    }

    @Test
    fun `schedules one-shot work two minutes before the start`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)

        assertTrue(service.sync())

        assertEquals(1, scheduler.scheduleCalls.size)
        assertEquals(8 * MINUTE, scheduler.scheduled.getValue("programme/p1"))
        assertEquals(listOf("programme/p1"), service.reminders.value.map { it.key })
    }

    @Test
    fun `scheduling is idempotent per kind and ref id`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)

        service.sync()
        service.sync()

        assertEquals(1, scheduler.scheduleCalls.size)
    }

    @Test
    fun `drops a reminder whose start already passed`() = runTest {
        nowMs = baseMs
        val past = programme(refId = "p-past", startInMs = 0)
        val future = programme(refId = "p-future", startInMs = 10 * MINUTE)
        val source = FakeSource(listOf(past, future))
        val mirror = FakeMirror()
        val scheduler = FakeScheduler()
        val service = reminderService(source, mirror = mirror, scheduler = scheduler)

        service.sync()

        assertFalse(scheduler.scheduled.containsKey("programme/p-past"))
        assertEquals(listOf("programme/p-future"), mirror.stored.map { it.key })
        assertEquals(listOf("programme/p-future"), service.reminders.value.map { it.key })
    }

    @Test
    fun `schedules immediately when the reminder is inside its lead window`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = MINUTE)))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)

        service.sync()

        assertEquals(0L, scheduler.scheduled.getValue("programme/p1"))
    }

    @Test
    fun `cancels work when a reminder leaves the gateway list`() = runTest {
        val kept = programme(refId = "p1", startInMs = 10 * MINUTE)
        val dropped = game(refId = "g1", startInMs = 20 * MINUTE)
        val source = FakeSource(listOf(kept, dropped))
        val scheduler = FakeScheduler()
        val notifications = FakeNotifications()
        val service = reminderService(source, scheduler = scheduler, notifications = notifications)

        service.sync()
        source.reminders = listOf(kept)
        service.sync()

        assertTrue(scheduler.cancelCalls.contains("game/g1"))
        assertTrue(notifications.cancelled.contains("game/g1"))
        assertFalse(scheduler.scheduled.containsKey("game/g1"))
        assertEquals(listOf("programme/p1"), service.reminders.value.map { it.key })
    }

    @Test
    fun `a moved start reschedules with the new delay`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)

        service.sync()
        source.reminders = listOf(programme(startInMs = 20 * MINUTE))
        service.sync()

        assertEquals(2, scheduler.scheduleCalls.size)
        assertEquals(18 * MINUTE, scheduler.scheduled.getValue("programme/p1"))
    }

    @Test
    fun `a changed channel reschedules with the same delay`() {
        val before = programme(startInMs = 10 * MINUTE, channelId = "101")
        val after = before.copy(channelId = "202")

        val plan = ReminderPlanner(clockMs = { nowMs }).plan(mapOf(before.key to before), listOf(after))

        assertEquals(listOf(ReminderScheduleAction.Schedule(after, 8 * MINUTE)), plan.actions)
        assertEquals(after, plan.active.getValue(before.key))
    }

    @Test
    fun `move rewrites only the channel`() = runTest {
        val reminder = game(startInMs = 10 * MINUTE, channelId = "101")
        val source = FakeSource(listOf(reminder))
        val service = reminderService(source)
        service.sync()

        assertTrue(service.moveReminder(reminder, "202"))

        assertEquals(listOf(reminder.copy(channelId = "202")), source.created)
        assertEquals(listOf(reminder.copy(channelId = "202")), service.reminders.value)
    }

    @Test
    fun `move does not bring back a reminder whose removal is in flight`() = runTest {
        val reminder = game(startInMs = 10 * MINUTE)
        val source = FakeSource(listOf(reminder))
        val service = reminderService(source)
        service.sync()
        val gate = CompletableDeferred<Unit>()
        source.beforeRemove = { gate.await() }

        val removal = async { service.removeReminder(ReminderKind.GAME, "g1") }
        runCurrent()
        val move = async { service.moveReminder(reminder, "202") }
        runCurrent()
        gate.complete(Unit)

        assertTrue(removal.await())
        assertFalse(move.await())
        assertTrue(source.created.isEmpty())
        assertTrue(service.reminders.value.isEmpty())
    }

    @Test
    fun `add posts to the gateway and schedules the answered reminder`() = runTest {
        val source = FakeSource()
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)
        val added = game(refId = "g2", startInMs = 30 * MINUTE)

        assertTrue(service.addReminder(added))

        assertEquals(listOf(added), source.created)
        assertEquals(28 * MINUTE, scheduler.scheduled.getValue("game/g2"))
        assertEquals(listOf("game/g2"), service.reminders.value.map { it.key })
    }

    @Test
    fun `add refuses a reminder that already started`() = runTest {
        val source = FakeSource()
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)

        assertFalse(service.addReminder(programme(startInMs = -MINUTE)))

        assertTrue(source.created.isEmpty())
        assertTrue(scheduler.scheduleCalls.isEmpty())
    }

    @Test
    fun `remove deletes on the gateway and cancels the work`() = runTest {
        val kept = programme(refId = "p1", startInMs = 10 * MINUTE)
        val removed = game(refId = "g1", startInMs = 20 * MINUTE)
        val source = FakeSource(listOf(kept, removed))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler)
        service.sync()

        assertTrue(service.removeReminder(ReminderKind.GAME, "g1"))

        assertEquals(listOf(ReminderKind.GAME to "g1"), source.removed)
        assertFalse(scheduler.scheduled.containsKey("game/g1"))
        assertEquals(listOf("programme/p1"), service.reminders.value.map { it.key })
    }

    @Test
    fun `a remove the gateway cannot confirm still takes effect locally`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val notifications = FakeNotifications()
        val service = reminderService(source, scheduler = scheduler, notifications = notifications)
        service.sync()
        source.fail = true

        assertFalse(service.removeReminder(ReminderKind.PROGRAMME, "p1"))

        assertFalse(scheduler.scheduled.containsKey("programme/p1"))
        assertTrue(notifications.cancelled.contains("programme/p1"))
        assertTrue(service.reminders.value.isEmpty())
    }

    @Test
    fun `start reconciles the mirrored reminders when the gateway is offline`() = runTest {
        val mirrored = programme(startInMs = 10 * MINUTE)
        val source = FakeSource().apply { fail = true }
        val mirror = FakeMirror(listOf(mirrored))
        val scheduler = FakeScheduler()
        val service = reminderService(source, mirror = mirror, scheduler = scheduler)

        service.start()
        runCurrent()

        assertEquals(8 * MINUTE, scheduler.scheduled.getValue("programme/p1"))
        assertEquals(listOf("programme/p1"), service.reminders.value.map { it.key })
    }

    @Test
    fun `start replaces the mirror with the gateway list`() = runTest {
        val stale = programme(refId = "p-old", startInMs = 10 * MINUTE)
        val fresh = programme(refId = "p-new", startInMs = 20 * MINUTE)
        val source = FakeSource(listOf(fresh))
        val mirror = FakeMirror(listOf(stale))
        val scheduler = FakeScheduler()
        val service = reminderService(source, mirror = mirror, scheduler = scheduler)

        service.start()
        runCurrent()

        assertEquals(listOf("programme/p-new"), service.reminders.value.map { it.key })
        assertFalse(scheduler.scheduled.containsKey("programme/p-old"))
        assertEquals(18 * MINUTE, scheduler.scheduled.getValue("programme/p-new"))
    }

    @Test
    fun `emits one in-app event per firing and cancels the notification copy`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val notifications = FakeNotifications()
        val service = reminderService(source, scheduler = scheduler, notifications = notifications)
        service.sync()

        val events = mutableListOf<ReminderEvent>()
        backgroundScope.launch { service.events.collect { events += it } }
        runCurrent()

        nowMs = baseMs + 8 * MINUTE
        assertEquals(1, service.dispatchDueEvents().size)
        runCurrent()

        assertEquals(1, events.size)
        assertEquals("101", events.single().channelId)
        assertEquals("grainwave://livetv/tune/101", events.single().deepLink)
        assertTrue(scheduler.cancelCalls.contains("programme/p1"))
        assertTrue(notifications.cancelled.contains("programme/p1"))

        // A second pass at the same instant must not fire it again.
        assertEquals(0, service.dispatchDueEvents().size)
        assertTrue(service.sync())
        assertEquals(1, scheduler.scheduleCalls.size)
    }

    @Test
    fun `asks for the notification permission once per session`() = runTest {
        val notifications = FakeNotifications().apply { permissionNeeded = true }
        val service = reminderService(FakeSource(), notifications = notifications)

        assertTrue(service.needsNotificationPermission())
        service.markPermissionRequested()
        assertFalse(service.needsNotificationPermission())

        notifications.permissionNeeded = false
        assertFalse(service.needsNotificationPermission())
    }

    @Test
    fun `drops and cancels a reminder that leaves while it is the only one`() = runTest {
        val source = FakeSource(listOf(game(refId = "g1", startInMs = 10 * MINUTE)))
        val scheduler = FakeScheduler()
        val service = reminderService(source, scheduler = scheduler)
        assertTrue(service.sync())

        source.fail = true
        assertFalse(service.sync())

        // A failed sync leaves the schedule alone.
        assertTrue(scheduler.scheduled.containsKey("game/g1"))
        assertFalse(service.reminders.value.isEmpty())

        source.fail = false
        source.reminders = emptyList()
        service.sync()

        assertFalse(scheduler.scheduled.containsKey("game/g1"))
        assertNull(service.reminders.value.firstOrNull())
    }

    @Test
    fun `a blocked profile sees no banner and the reminder waits for an allowed one`() = runTest {
        val scheduler = FakeScheduler()
        val mirror = FakeMirror()
        val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Blocked)
        val service = reminderService(
            FakeSource(listOf(programme(startInMs = 10 * MINUTE))),
            scheduler = scheduler,
            mirror = mirror,
            profileGate = gate,
        )
        service.sync()
        nowMs = baseMs + 8 * MINUTE

        assertTrue(service.dispatchDueEvents().isEmpty())
        gate.access.value = LiveTvProfileAccess.Unknown
        assertTrue(service.dispatchDueEvents().isEmpty())
        assertEquals("the reminder stays saved", 1, mirror.stored.size)
        assertTrue("and scheduled", scheduler.scheduled.containsKey("programme/p1"))

        gate.access.value = LiveTvProfileAccess.Allowed
        assertEquals(1, service.dispatchDueEvents().size)
    }

    @Test
    fun `the background worker posts only for an allowed profile`() = runTest {
        val reminder = programme()
        val notifications = FakeNotifications()
        val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Blocked)
        val mirror = FakeMirror(listOf(reminder))
        val deps = ReminderWorkerDependencySet(
            mirror = mirror,
            notifications = notifications,
            profileGate = gate,
            clockMs = { nowMs },
        )

        deps.postIfStillDue(reminder)
        gate.access.value = LiveTvProfileAccess.Unknown
        deps.postIfStillDue(reminder)
        assertTrue(notifications.posted.isEmpty())
        assertEquals(listOf(reminder), mirror.stored)

        gate.access.value = LiveTvProfileAccess.Allowed
        deps.postIfStillDue(reminder)
        assertEquals(listOf(reminder), notifications.posted)
    }

    @Test
    fun `blocking the profile clears a notification whose programme already started`() = runTest {
        val source = FakeSource(listOf(programme(startInMs = 10 * MINUTE)))
        val notifications = FakeNotifications()
        val gate = FakeLiveTvProfileGate()
        val service = reminderService(source, notifications = notifications, profileGate = gate)
        service.start()
        runCurrent()
        nowMs = baseMs + 11 * MINUTE
        service.sync()
        // Posted late by the worker, after the reminder left the list.
        notifications.shade += "programme/p1"
        assertTrue(service.reminders.value.isEmpty())

        gate.access.value = LiveTvProfileAccess.Unknown
        runCurrent()
        gate.access.value = LiveTvProfileAccess.Allowed
        runCurrent()
        assertEquals(setOf("programme/p1"), notifications.shade)

        gate.access.value = LiveTvProfileAccess.Blocked
        runCurrent()
        assertTrue(notifications.shade.isEmpty())
    }

    @Test
    fun `a notification from an earlier process is cleared only for a blocked profile`() = runTest {
        for (access in LiveTvProfileAccess.entries) {
            val notifications = FakeNotifications().apply { shade += "programme/p-old" }
            val gate = FakeLiveTvProfileGate(LiveTvProfileAccess.Unknown)
            reminderService(
                FakeSource(),
                mirror = FakeMirror(listOf(programme(refId = "p-old", startInMs = -MINUTE))),
                notifications = notifications,
                profileGate = gate,
            ).start()
            runCurrent()
            gate.access.value = access
            runCurrent()

            assertEquals("$access", access == LiveTvProfileAccess.Blocked, notifications.shade.isEmpty())
        }
    }

    @Test
    fun `a reminder that arrives while blocked is kept but leaves no notification`() = runTest {
        val source = FakeSource()
        val notifications = FakeNotifications()
        val scheduler = FakeScheduler()
        val service = reminderService(
            source,
            scheduler = scheduler,
            notifications = notifications,
            profileGate = FakeLiveTvProfileGate(LiveTvProfileAccess.Blocked),
        )
        service.start()
        runCurrent()

        notifications.shade += "programme/p1"
        source.reminders = listOf(programme())
        service.sync()
        runCurrent()

        assertTrue(notifications.shade.isEmpty())
        assertEquals(listOf("programme/p1"), service.reminders.value.map { it.key })
        assertTrue(scheduler.scheduled.containsKey("programme/p1"))
    }

    @Test
    fun `the background worker takes its notification back when the profile changes meanwhile`() = runTest {
        val reminder = programme()
        for (access in listOf(LiveTvProfileAccess.Blocked, LiveTvProfileAccess.Unknown)) {
            val notifications = FakeNotifications()
            val gate = FakeLiveTvProfileGate()
            // The service reacts to the change, and clears the shade, before the worker's post lands.
            notifications.beforePost = {
                gate.access.value = access
                notifications.cancelAll()
            }

            ReminderWorkerDependencySet(
                mirror = FakeMirror(listOf(reminder)),
                notifications = notifications,
                profileGate = gate,
                clockMs = { nowMs },
            ).postIfStillDue(reminder)

            assertEquals("$access", listOf(reminder), notifications.posted)
            assertTrue("$access", notifications.shade.isEmpty())
        }
    }

    @Test
    fun `reminder notifications are told apart from other ones in the app`() {
        val id = AndroidReminderNotifications.reminderNotificationId("programme/p1")

        assertTrue(AndroidReminderNotifications.isReminderNotification(id, AndroidReminderNotifications.CHANNEL_ID))
        assertFalse(AndroidReminderNotifications.isReminderNotification(id, "another_channel"))
        // Before Android O there is no channel to go by.
        assertTrue(AndroidReminderNotifications.isReminderNotification(id, null))
        assertFalse(AndroidReminderNotifications.isReminderNotification("delivery-1".hashCode(), null))
    }

    // --- helpers -----------------------------------------------------------------------------

    private fun TestScope.reminderService(
        source: ReminderSource,
        scheduler: ReminderScheduler = FakeScheduler(),
        mirror: ReminderMirror = FakeMirror(),
        notifications: ReminderNotifications = FakeNotifications(),
        sessionSignals: Flow<String?> = emptyFlow(),
        profileGate: LiveTvProfileGate = FakeLiveTvProfileGate(),
    ): ReminderService = ReminderService(
        source = source,
        mirror = mirror,
        scheduler = scheduler,
        notifications = notifications,
        scope = backgroundScope,
        profileGate = profileGate,
        sessionSignals = sessionSignals,
        clockMs = { nowMs },
    )

    private fun programme(
        refId: String = "p1",
        startInMs: Long = 10 * MINUTE,
        channelId: String = "101",
        title: String = "Some programme",
    ): Reminder = Reminder(
        kind = ReminderKind.PROGRAMME,
        refId = refId,
        channelId = channelId,
        startUtc = isoAt(nowMs + startInMs),
        title = title,
    )

    private fun game(
        refId: String = "g1",
        startInMs: Long = 10 * MINUTE,
        channelId: String = "101",
        title: String = "Team A vs. Team B",
    ): Reminder = Reminder(
        kind = ReminderKind.GAME,
        refId = refId,
        channelId = channelId,
        startUtc = isoAt(nowMs + startInMs),
        title = title,
    )

    private fun isoAt(epochMs: Long): String = Instant.ofEpochMilli(epochMs).toString()

    private fun reminderAt(startUtc: String): Reminder = Reminder(
        kind = ReminderKind.PROGRAMME,
        refId = "p1",
        channelId = "101",
        startUtc = startUtc,
        title = "Some programme",
    )

    private class FakeScheduler : ReminderScheduler {
        val scheduled = mutableMapOf<String, Long>()
        val scheduleCalls = mutableListOf<String>()
        val cancelCalls = mutableListOf<String>()

        override fun schedule(reminder: Reminder, delayMs: Long) {
            scheduled[reminder.key] = delayMs
            scheduleCalls += reminder.key
        }

        override fun cancel(key: String) {
            scheduled.remove(key)
            cancelCalls += key
        }
    }

    private class FakeMirror(
        initial: List<Reminder> = emptyList(),
    ) : ReminderMirror {
        var stored: List<Reminder> = initial
        var saveCount: Int = 0

        override suspend fun load(): List<Reminder> = stored

        override suspend fun save(reminders: List<Reminder>) {
            stored = reminders
            saveCount++
        }

        override suspend fun clear() {
            stored = emptyList()
            saveCount++
        }
    }

    private class FakeNotifications : ReminderNotifications {
        var permissionNeeded: Boolean = false
        val posted = mutableListOf<Reminder>()
        val cancelled = mutableListOf<String>()

        /** Keys of the notifications that are up now. */
        val shade = mutableSetOf<String>()
        var beforePost: () -> Unit = {}

        override fun needsPermission(): Boolean = permissionNeeded

        override fun ensureChannel() = Unit

        override fun post(reminder: Reminder) {
            beforePost()
            posted += reminder
            shade += reminder.key
        }

        override fun cancel(key: String) {
            cancelled += key
            shade -= key
        }

        override fun cancelAll() {
            shade.clear()
        }
    }

    private class FakeSource(
        var reminders: List<Reminder> = emptyList(),
    ) : ReminderSource {
        var fail: Boolean = false
        var beforeRemove: suspend () -> Unit = {}
        val created = mutableListOf<Reminder>()
        val removed = mutableListOf<Pair<ReminderKind, String>>()

        override suspend fun fetch(ifNoneMatch: String?): ReminderSourceResult =
            if (fail) {
                ReminderSourceResult.Failure(ReminderSourceResult.Failure.NETWORK_ERROR)
            } else {
                ReminderSourceResult.Success(reminders)
            }

        override suspend fun create(
            reminder: Reminder,
            ifMatch: String?,
        ): ReminderSourceResult {
            if (fail) return ReminderSourceResult.Failure(ReminderSourceResult.Failure.NETWORK_ERROR)
            created += reminder
            reminders = reminders.filterNot { it.key == reminder.key } + reminder
            return ReminderSourceResult.Success(reminders)
        }

        override suspend fun remove(
            kind: ReminderKind,
            refId: String,
            ifMatch: String?,
        ): ReminderSourceResult {
            beforeRemove()
            if (fail) return ReminderSourceResult.Failure(ReminderSourceResult.Failure.NETWORK_ERROR)
            removed += kind to refId
            reminders = reminders.filterNot { it.key == reminderKey(kind, refId) }
            return ReminderSourceResult.Success(reminders)
        }
    }

    private companion object {
        const val MINUTE: Long = 60L * 1000L
    }
}
