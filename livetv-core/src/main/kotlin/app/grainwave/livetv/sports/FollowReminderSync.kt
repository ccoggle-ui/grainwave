// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.reminders.Reminder
import app.grainwave.livetv.reminders.ReminderKind
import app.grainwave.livetv.reminders.reminderKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * How long a game that could not get a reminder (no channel yet, gateway refused), or a reminder that
 * could not be moved, waits before the next try.
 */
const val FOLLOW_REMINDER_RETRY_MS: Long = 10L * 60L * 1000L

/**
 * Turns the games of followed teams into game reminders.
 *
 * Every upcoming game in the schedule whose team the caller follows gets one reminder through
 * `/me/reminders`, on the game's first playable channel, so the in-app banner (or the system
 * notification) fires without the viewer opening the game. A game is handled once: a reminder that
 * already exists for it (a game reminder, or the programme-kind reminder the sports screens save by
 * hand) or that this session already created is never added again, and a game of an unfollowed team
 * is ignored.
 *
 * That first channel may only be a guess, so once a game reports a confirmed channel every upcoming
 * reminder for it - followed or set by hand - that sits on an unconfirmed one is moved to the
 * first-ranked confirmed channel. Each game and channel pair is settled once per session, so a viewer
 * who picks the old channel again keeps it.
 *
 * A removed auto-created reminder is not recreated while this session lives; the created set is not
 * persisted, so it can return after a restart or a profile/server switch if the team is still
 * followed.
 *
 * Plain on purpose: the schedule, follows, reminders, channel lookup and write are passed in, so
 * the class runs on the JVM with no Ktor, Room or WorkManager; the Koin `sportsModule` wires it to the
 * real ones.
 *
 * @param channelsFor the game's playable channels in tune order, or null when they could not be read.
 * @param addReminder creates the reminder; true when the gateway accepted it.
 * @param moveReminder rewrites an existing reminder onto another stream id (as a string); true when
 * the gateway accepted it.
 * @param scope runs the collector and the refresh loop once [start] is called.
 * @param sessionSignals emits the active Silo session key; a change clears per-session state and
 * re-runs the sync for the new session.
 * @param refresh optional pull that keeps the schedule current while the app runs (see [start]).
 */
class FollowReminderSync(
    private val schedule: StateFlow<SportsScheduleState>,
    private val followedTeams: StateFlow<List<FollowedTeam>>,
    private val reminders: StateFlow<List<Reminder>>,
    private val channelsFor: suspend (gameId: String) -> List<SportsTuneTarget>?,
    private val addReminder: suspend (Reminder) -> Boolean,
    private val moveReminder: suspend (reminder: Reminder, channelId: String) -> Boolean,
    private val scope: CoroutineScope,
    private val sessionSignals: Flow<String?> = emptyFlow(),
    private val refresh: (suspend () -> Unit)? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val refreshIntervalMs: Long = SPORTS_SCHEDULE_POLL_INTERVAL_MS,
) {
    private val lock = Mutex()
    private val created = mutableSetOf<String>()
    private val retryAtMs = mutableMapOf<String, Long>()
    private val settledChannels = mutableSetOf<GameChannel>()
    private val moveRetryAtMs = mutableMapOf<GameChannel, Long>()
    private var hasSessionKey: Boolean = false
    private var lastSessionKey: String? = null

    @Volatile
    private var started: Boolean = false

    /**
     * Starts following the schedule on the constructor's scope; idempotent. Each change of the
     * schedule, the follows or the reminders runs [syncOnce], [sessionSignals] clears per-session
     * state on a profile or server switch, and [refresh] (when given) re-reads the schedule every
     * [refreshIntervalMs].
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            combine(schedule, followedTeams, reminders) { _, _, _ -> }.collect { syncOnce() }
        }
        scope.launch {
            sessionSignals.collect { sessionKey -> onSessionChanged(sessionKey) }
        }
        val pull = refresh ?: return
        scope.launch {
            while (isActive) {
                runCatching { pull() }
                delay(refreshIntervalMs.coerceAtLeast(MIN_REFRESH_INTERVAL_MS))
            }
        }
    }

    /** One game on one stream id, the unit a reminder's channel is checked in. */
    private data class GameChannel(
        val gameId: String,
        val streamId: Int?,
    )

    /**
     * Reminds every upcoming game of a followed team that has no reminder yet, then moves reminders
     * onto confirmed channels; returns the ones added.
     */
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
        moveToConfirmedChannels(games.filter { it.confirmedChannelCount > 0 }, now)
        added
    }

    private suspend fun moveToConfirmedChannels(
        games: List<ScheduleGameDto>,
        now: Long,
    ) {
        if (games.isEmpty()) return
        // Grouped, because a game can hold a followed and a hand-set reminder on the same channel.
        val pending = LinkedHashMap<GameChannel, MutableList<Reminder>>()
        for (reminder in reminders.value) {
            val startMs = reminder.startMs() ?: continue
            if (startMs <= now) continue
            val game = games.firstOrNull { it.id == reminder.refId || reminder.refId in it.aliases } ?: continue
            val current = GameChannel(game.id, SportsPlaybackHelper.streamChannelId(reminder.channelId))
            if (current in settledChannels) continue
            if ((moveRetryAtMs[current] ?: Long.MIN_VALUE) > now) continue
            pending.getOrPut(current) { mutableListOf() } += reminder
        }
        for ((current, onChannel) in pending) {
            val confirmed = channelsFor(current.gameId).orEmpty().filter { it.confirmed }
            when {
                confirmed.isEmpty() -> moveRetryAtMs[current] = now + FOLLOW_REMINDER_RETRY_MS
                confirmed.any { it.streamId == current.streamId } -> settledChannels += current
                else -> moveAll(onChannel, from = current, toStreamId = confirmed.first().streamId, now = now)
            }
        }
    }

    private suspend fun moveAll(
        onChannel: List<Reminder>,
        from: GameChannel,
        toStreamId: Int,
        now: Long,
    ) {
        var moved = false
        var refused = false
        for (reminder in onChannel) {
            // Removed or changed while the channels were read: writing it now would bring it back.
            if (reminder !in reminders.value) continue
            if (moveReminder(reminder, toStreamId.toString())) moved = true else refused = true
        }
        if (refused) {
            moveRetryAtMs[from] = now + FOLLOW_REMINDER_RETRY_MS
        } else if (moved) {
            settledChannels += from
            settledChannels += from.copy(streamId = toStreamId)
        }
    }

    private suspend fun onSessionChanged(sessionKey: String?) {
        val changed = lock.withLock {
            if (!hasSessionKey) {
                hasSessionKey = true
                lastSessionKey = sessionKey
                return@withLock false
            }
            if (sessionKey == lastSessionKey) return@withLock false
            lastSessionKey = sessionKey
            created.clear()
            retryAtMs.clear()
            settledChannels.clear()
            moveRetryAtMs.clear()
            true
        }
        if (changed && sessionKey != null) {
            refresh?.let { pull ->
                try {
                    pull()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // The periodic refresh loop will retry.
                }
            }
            syncOnce()
        }
    }

    private suspend fun remindOn(game: ScheduleGameDto): Reminder? {
        val channelId = channelsFor(game.id)?.firstOrNull()?.streamId?.toString() ?: return null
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
