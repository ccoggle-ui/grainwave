// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.reminders.Reminder
import app.grainwave.livetv.reminders.ReminderKind
import app.grainwave.livetv.reminders.reminderKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How long a game that could not get a reminder (no channel yet, gateway refused) waits before the next try. */
const val FOLLOW_REMINDER_RETRY_MS: Long = 10L * 60L * 1000L

/**
 * Turns the games of followed teams into game reminders.
 *
 * Every upcoming game in the schedule whose team the caller follows gets one reminder through
 * `/me/reminders`, on the game's first playable channel, so the in-app banner (or the system
 * notification) fires without the viewer opening the game. A game is handled once: a reminder that
 * already exists for it (a game reminder, or the programme-kind reminder the sports screens save by
 * hand) or that this process already created is never added again, and a game of an unfollowed team
 * is ignored.
 *
 * A removed auto-created reminder is not recreated while this process lives; the created set is not
 * persisted, so it can return after a restart if the team is still followed.
 *
 * Plain on purpose: the schedule, follows, reminders, channel lookup and write are passed in, so
 * the class runs on the JVM with no Ktor, Room or WorkManager; the Koin `sportsModule` wires it to the
 * real ones.
 *
 * @param channelFor the stream id (as a string) of the channel to remind on, or null when the game
 * has no playable channel yet.
 * @param addReminder creates the reminder; true when the gateway accepted it.
 * @param scope runs the collector and the refresh loop once [start] is called.
 * @param refresh optional pull that keeps the schedule current while the app runs (see [start]).
 */
class FollowReminderSync(
    private val schedule: StateFlow<SportsScheduleState>,
    private val followedTeams: StateFlow<List<FollowedTeam>>,
    private val reminders: StateFlow<List<Reminder>>,
    private val channelFor: suspend (gameId: String) -> String?,
    private val addReminder: suspend (Reminder) -> Boolean,
    private val scope: CoroutineScope,
    private val refresh: (suspend () -> Unit)? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val refreshIntervalMs: Long = SPORTS_SCHEDULE_POLL_INTERVAL_MS,
) {
    private val lock = Mutex()
    private val created = mutableSetOf<String>()
    private val retryAtMs = mutableMapOf<String, Long>()

    @Volatile
    private var started: Boolean = false

    /**
     * Starts following the schedule on the constructor's scope; idempotent. Each change of the
     * schedule, the follows or the reminders runs [syncOnce], and [refresh] (when given) re-reads the
     * schedule every [refreshIntervalMs].
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            combine(schedule, followedTeams, reminders) { _, _, _ -> }.collect { syncOnce() }
        }
        val pull = refresh ?: return
        scope.launch {
            while (isActive) {
                runCatching { pull() }
                delay(refreshIntervalMs.coerceAtLeast(MIN_REFRESH_INTERVAL_MS))
            }
        }
    }

    /** Reminds every upcoming game of a followed team that has no reminder yet; returns the ones added. */
    suspend fun syncOnce(): List<Reminder> = lock.withLock {
        val games = schedule.value.scheduleOrNull?.games ?: return@withLock emptyList()
        val followed = followedTeams.value
        val now = clockMs()
        val existing = reminders.value.mapTo(HashSet()) { it.key }
        val added = mutableListOf<Reminder>()
        for (game in games) {
            if (!(game.followed || gameIsFollowed(game, followed))) continue
            if (game.id in created) continue
            if (reminderKey(ReminderKind.GAME, game.id) in existing) continue
            if (reminderKey(ReminderKind.PROGRAMME, game.id) in existing) continue
            val startMs = scheduleStartMs(game)
            if (startMs <= now) continue
            if ((retryAtMs[game.id] ?: Long.MIN_VALUE) > now) continue
            val reminder = remindOn(game)
            if (reminder != null && addReminder(reminder)) {
                created += game.id
                retryAtMs.remove(game.id)
                added += reminder
            } else {
                retryAtMs[game.id] = now + FOLLOW_REMINDER_RETRY_MS
            }
        }
        added
    }

    private suspend fun remindOn(game: ScheduleGameDto): Reminder? {
        val channelId = channelFor(game.id) ?: return null
        return Reminder(
            kind = ReminderKind.GAME,
            refId = game.id,
            channelId = channelId,
            startUtc = game.startUtc,
            title = game.title,
        )
    }

    companion object {
        private const val MIN_REFRESH_INTERVAL_MS: Long = 60_000L
    }
}
