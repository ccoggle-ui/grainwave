// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.reminders

import app.grainwave.livetv.access.LiveTvProfileAccess
import app.grainwave.livetv.access.LiveTvProfileGate
import app.grainwave.livetv.access.isAllowedNow
import app.grainwave.livetv.hidden.HiddenChannelGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Reminder events buffered for a screen that is mid-recomposition. */
const val REMINDER_EVENT_BUFFER_SIZE: Int = 8

/** How long the foreground loop sleeps when no reminder is pending. */
const val REMINDER_FOREGROUND_IDLE_MS: Long = 60L * 1000L

/** Shortest foreground sleep, so a clock jump still re-evaluates soon. */
const val REMINDER_MIN_FOREGROUND_WAIT_MS: Long = 1_000L

/** Shortest re-sync interval accepted, so a bad constant cannot spin. */
const val REMINDER_MIN_SYNC_INTERVAL_MS: Long = 60L * 1000L

/**
 * App-scoped reminder coordinator.
 *
 * The gateway's `/api/v1/me/reminders` is the source of truth; this service mirrors it locally,
 * turns it into one-shot WorkManager work that fires one lead time before the start (2 minutes
 * unless `reminder_lead_minutes` says otherwise), drops reminders whose
 * start already passed, and reconciles everything again on every app start and resume.
 *
 * Two surfaces fire a reminder:
 * - the system notification posted by [ReminderNotificationWorker] while the app is away, and
 * - the in-app [ReminderEvent] flow while a Live TV screen is in front (`setForeground(true)`),
 *   which cancels the background copy so the user is never notified twice.
 *
 * Neither surface fires while [profileGate] does not allow the active profile. Reminders belong to
 * the account, so they stay mirrored and scheduled for its other profiles.
 *
 * Time is injected ([clockMs]) so scheduling, dropping and firing are unit-testable without
 * sleeping or touching the wall clock.
 */
class ReminderService(
    private val source: ReminderSource,
    private val mirror: ReminderMirror,
    private val scheduler: ReminderScheduler,
    private val notifications: ReminderNotifications,
    private val scope: CoroutineScope,
    private val profileGate: LiveTvProfileGate,
    private val sessionSignals: Flow<String?> = emptyFlow(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    leadTimeMs: Long = REMINDER_LEAD_TIME_MS,
    private val syncIntervalMs: Long = REMINDER_SYNC_INTERVAL_MS,
    private val foregroundIdleMs: Long = REMINDER_FOREGROUND_IDLE_MS,
    private val leadTimeMsProvider: suspend () -> Long = { leadTimeMs },
    private val hiddenGate: HiddenChannelGate? = null,
) {
    /**
     * The lead time the last reconcile pass planned with.
     *
     * The foreground firing path reads this instead of the provider: it ticks up to once a second,
     * and asking the provider there would be one DataStore read per second.
     */
    @Volatile
    private var schedulingLeadTimeMs: Long = leadTimeMs

    private val stateLock = Mutex()

    private val _reminders = MutableStateFlow<List<Reminder>>(emptyList())

    /** The mirrored reminders: future ones only, in gateway order. */
    val reminders: StateFlow<List<Reminder>> = _reminders.asStateFlow()

    private val _events = MutableSharedFlow<ReminderEvent>(
        extraBufferCapacity = REMINDER_EVENT_BUFFER_SIZE,
    )

    /**
     * In-app reminder events for the Android TV banner (todo 52). Collected by a Live TV screen
     * while it is visible; a screen that is not collecting simply misses the event, which is why
     * [setForeground] is what makes the in-app surface authoritative.
     */
    val events: SharedFlow<ReminderEvent> = _events.asSharedFlow()

    /** Reminders that currently have live work, keyed by [Reminder.key]. */
    @Volatile
    private var active: Map<String, Reminder> = emptyMap()

    /** `key@startUtc` of the reminders that already fired during this process. */
    private val firedKeys = mutableSetOf<String>()

    /** ETag from the last successful gateway response, guarded by [stateLock]. */
    private var lastEtag: String? = null

    @Volatile
    private var started: Boolean = false

    @Volatile
    private var foreground: Boolean = false

    @Volatile
    private var notificationPermissionRequested: Boolean = false

    private var foregroundJob: Job? = null
    private var lastSessionKey: String? = null

    /**
     * Starts the service once: restores the mirror, reconciles with the gateway, follows Silo
     * session changes, and re-syncs every [syncIntervalMs] so a reminder added on another device
     * still fires here.
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            restoreMirror()
            sync()
        }
        scope.launch { sessionSignals.collect { sessionKey -> onSessionChanged(sessionKey) } }
        // Take down notifications already posted for a profile that was allowed. All of them, because
        // a reminder leaves the mirror when its programme starts and its notification may outlive that.
        // Repeated when the mirror changes, so one that arrives while blocked leaves nothing behind either.
        scope.launch {
            combine(profileGate.access, _reminders, ::Pair).collect { (access, reminders) ->
                if (access != LiveTvProfileAccess.Blocked) return@collect
                // By key as well: one Android is still putting up is not among the active ones yet.
                reminders.forEach { notifications.cancel(it.key) }
                notifications.cancelAll()
            }
        }
        scope.launch {
            while (isActive) {
                delay(syncIntervalMs.coerceAtLeast(REMINDER_MIN_SYNC_INTERVAL_MS))
                sync()
            }
        }
    }

    /** Reconciles the mirror and the scheduled work with the gateway; true when it answered. */
    suspend fun sync(): Boolean = stateLock.withLock {
        when (val result = source.fetch(ifNoneMatch = lastEtag)) {
            is ReminderSourceResult.Success -> {
                lastEtag = result.etag
                applyPlan(planReminders(active, result.reminders))
                true
            }

            ReminderSourceResult.NotModified -> true
            is ReminderSourceResult.Failure -> false
        }
    }

    /** Triggers a sync without waiting for it. */
    fun requestSync() {
        scope.launch { sync() }
    }

    /** Re-syncs on activity resume: another device may have added or removed a reminder. */
    fun onAppResume() {
        requestSync()
    }

    /**
     * Creates or updates [reminder] on the gateway and applies the reminder list it answers with.
     *
     * Returns false when the reminder is already in the past, or when the gateway rejected the
     * call; nothing is written to the mirror in that case, because the gateway is the source of
     * truth.
     */
    suspend fun addReminder(reminder: Reminder): Boolean = stateLock.withLock { createLocked(reminder) }

    /**
     * Moves [reminder] to [channelId], keeping its kind, start and title.
     *
     * The gateway write is an upsert, so [reminder] is looked up again under the lock a removal holds:
     * one that was removed or changed in the meantime is left alone. Returns false then, and when the
     * reminder already started or the gateway rejected the call.
     */
    suspend fun moveReminder(reminder: Reminder, channelId: String): Boolean = stateLock.withLock {
        if (reminder !in _reminders.value) return@withLock false
        createLocked(reminder.copy(channelId = channelId))
    }

    /**
     * Removes the reminder identified by [kind] and [refId].
     *
     * The local mirror, the work and any posted notification are dropped even when the gateway
     * cannot be reached, so the user's tap always takes effect; the next successful sync restores
     * the reminder if the gateway still has it. Returns true when the gateway confirmed.
     */
    suspend fun removeReminder(kind: ReminderKind, refId: String): Boolean = stateLock.withLock {
        val key = reminderKey(kind, refId)
        val result = source.remove(kind, refId)
        if (result is ReminderSourceResult.Success) {
            lastEtag = result.etag
            applyPlan(planReminders(active, result.reminders))
            return@withLock true
        }

        lastEtag = null
        scheduler.cancel(key)
        notifications.cancel(key)
        active = active - key
        val remaining = _reminders.value.filterNot { it.key == key }
        _reminders.value = remaining
        runCatching { mirror.save(remaining) }
        false
    }

    /**
     * Marks whether a Live TV screen is in front.
     *
     * While it is, reminders fire as [events] instead of system notifications, and the background
     * work for each of them is cancelled so the user is notified once.
     */
    fun setForeground(isForeground: Boolean) {
        if (foreground == isForeground) return
        foreground = isForeground
        foregroundJob?.cancel()
        foregroundJob = null
        if (!isForeground) return
        foregroundJob = scope.launch {
            // Restarted on every answer, so a reminder held back while it was unknown fires at once.
            profileGate.access.collectLatest {
                while (isActive) {
                    dispatchDueEvents()
                    delay(nextForegroundWaitMs())
                }
            }
        }
    }

    /**
     * Emits an [ReminderEvent] for every active reminder whose lead time has passed, at most once
     * per firing, and hands those reminders over to the in-app surface by cancelling their
     * background work. While the profile may not use Live TV nothing fires, and nothing is marked as
     * fired either.
     *
     * Returns the reminders that fired. The foreground loop calls this on its own; it is public so
     * a host that manages its own tick (and the tests) can drive it directly.
     */
    suspend fun dispatchDueEvents(): List<Reminder> {
        if (!profileGate.isAllowedNow()) return emptyList()
        val due = stateLock.withLock {
            val nowMs = clockMs()
            val lead = schedulingLeadTimeMs
            val ready = active.values.filter { reminder ->
                val fireAtMs = reminder.fireAtMs(lead)
                fireAtMs != null && nowMs >= fireAtMs && firedKeys.add(reminder.fireKey)
            }
            for (reminder in ready) {
                scheduler.cancel(reminder.key)
                notifications.cancel(reminder.key)
            }
            ready
        }
        if (due.isEmpty()) return due
        val emittedAtMs = clockMs()
        for (reminder in due) {
            if ((hiddenGate == null || hiddenGate.allowsChannelId(reminder.channelId)) && profileGate.isAllowedNow()) {
                _events.emit(ReminderEvent(reminder = reminder, emittedAtMs = emittedAtMs))
            }
        }
        return due
    }

    /**
     * True when the UI should ask for `POST_NOTIFICATIONS`: Android 13+, permission not granted,
     * and this session has not asked yet. The UI asks on the first reminder only.
     */
    fun needsNotificationPermission(): Boolean =
        !notificationPermissionRequested && notifications.needsPermission()

    /** Records that the UI asked for `POST_NOTIFICATIONS`, so later reminders do not ask again. */
    fun markPermissionRequested() {
        notificationPermissionRequested = true
    }

    private suspend fun createLocked(reminder: Reminder): Boolean {
        val startMs = reminder.startMs()
        if (startMs == null || startMs <= clockMs()) return false
        return when (val result = source.create(reminder)) {
            is ReminderSourceResult.Success -> {
                lastEtag = result.etag
                applyPlan(planReminders(active, result.reminders))
                true
            }

            else -> false
        }
    }

    private suspend fun restoreMirror() {
        val restored = runCatching { mirror.load() }.getOrDefault(emptyList())
        if (restored.isEmpty()) return
        stateLock.withLock { applyPlan(planReminders(active, restored)) }
    }

    /**
     * Plans [remote] for the lead time in force and remembers it for the firing path, so the work
     * enqueued here and the in-app event raised by [dispatchDueEvents] use the same figure.
     */
    private suspend fun planReminders(
        previouslyActive: Map<String, Reminder>,
        remote: List<Reminder>,
    ): ReminderPlan {
        val lead = leadTimeMsProvider().coerceAtLeast(0L)
        schedulingLeadTimeMs = lead
        return ReminderPlanner(clockMs = clockMs, leadTimeMs = lead)
            .plan(previouslyActive, remote, firedKeys)
    }

    private suspend fun applyPlan(plan: ReminderPlan) {
        val previouslyMirrored = _reminders.value.mapTo(LinkedHashSet()) { it.key }

        for (action in plan.actions) {
            when (action) {
                is ReminderScheduleAction.Cancel -> {
                    scheduler.cancel(action.key)
                    notifications.cancel(action.key)
                }

                is ReminderScheduleAction.Schedule ->
                    scheduler.schedule(action.reminder, action.delayMs)
            }
        }

        // A reminder that left the mirror (removed, or its start passed) must not leave a
        // notification behind.
        val mirrored = plan.mirror.mapTo(LinkedHashSet()) { it.key }
        for (key in previouslyMirrored) {
            if (key !in mirrored) notifications.cancel(key)
        }

        active = plan.active
        _reminders.value = plan.mirror
        runCatching { mirror.save(plan.mirror) }
    }

    private suspend fun onSessionChanged(sessionKey: String?) {
        val changed = stateLock.withLock {
            if (sessionKey == lastSessionKey) return@withLock false
            lastSessionKey = sessionKey
            for (reminder in active.values) {
                scheduler.cancel(reminder.key)
                notifications.cancel(reminder.key)
            }
            active = emptyMap()
            firedKeys.clear()
            lastEtag = null
            _reminders.value = emptyList()
            runCatching { mirror.clear() }
            true
        }
        if (changed) sync()
    }

    private fun nextForegroundWaitMs(): Long {
        val idleMs = foregroundIdleMs.coerceAtLeast(REMINDER_MIN_FOREGROUND_WAIT_MS)
        val nowMs = clockMs()
        val lead = schedulingLeadTimeMs
        val nextFireMs = active.values
            .mapNotNull { it.fireAtMs(lead) }
            .filter { it > nowMs }
            .minOrNull()
        if (nextFireMs == null) return idleMs
        return (nextFireMs - nowMs).coerceIn(REMINDER_MIN_FOREGROUND_WAIT_MS, idleMs)
    }
}
