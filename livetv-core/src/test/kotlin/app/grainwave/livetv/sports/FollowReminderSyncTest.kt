// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.sports

import app.grainwave.livetv.api.ScheduleGameDto
import app.grainwave.livetv.api.ScheduleTeamDto
import app.grainwave.livetv.api.SportsContract
import app.grainwave.livetv.api.SportsScheduleResponse
import app.grainwave.livetv.reminders.Reminder
import app.grainwave.livetv.reminders.ReminderKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which games of followed teams get a reminder.
 *
 * Everything is plain state: the schedule, the follows and the reminders are [MutableStateFlow]s, the
 * clock is a variable, and the channel lookup and the write are recording lambdas. [syncOnce] is
 * called directly, so nothing waits for a dispatcher; the one test that goes through [start] suspends
 * on a [Channel] the fake write sends to, so it resumes exactly when the reminder exists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowReminderSyncTest {
    private var nowMs: Long = BASE_MS
    private val schedule = MutableStateFlow<SportsScheduleState>(SportsScheduleState.Loading)
    private val follows = MutableStateFlow<List<FollowedTeam>>(emptyList())
    private val reminders = MutableStateFlow<List<Reminder>>(emptyList())
    private val written = mutableListOf<Reminder>()
    private val channels = mutableMapOf<String, String?>()
    private var accept: Boolean = true

    @Test
    fun `a followed team's upcoming game gets a game reminder on its first channel`() = runTest {
        channels["g1"] = "42"
        publish(game("g1", home = knicks))
        follows.value = listOf(FollowedTeam(league = "nba", teamKey = "18"))

        val added = sync(this).syncOnce()

        assertEquals(
            listOf(
                Reminder(
                    kind = ReminderKind.GAME,
                    refId = "g1",
                    channelId = "42",
                    startUtc = startIn(60),
                    title = "g1 matchup",
                ),
            ),
            added,
        )
        assertEquals(added, written)
    }

    @Test
    fun `the gateway's followed flag is enough when the follow list is empty`() = runTest {
        channels["g1"] = "42"
        publish(game("g1", followed = true))

        assertEquals(listOf("g1"), sync(this).syncOnce().map { it.refId })
    }

    @Test
    fun `games of unfollowed teams create nothing`() = runTest {
        channels["g1"] = "42"
        channels["g2"] = "43"
        publish(game("g1", home = knicks), game("g2", home = celtics, followed = false))
        follows.value = listOf(FollowedTeam(league = "nba", teamKey = "99"))

        assertTrue(sync(this).syncOnce().isEmpty())
        assertTrue(written.isEmpty())
    }

    @Test
    fun `the same game is reminded once even when the reminder list lags behind`() = runTest {
        channels["g1"] = "42"
        publish(game("g1", followed = true), game("g1", followed = true))
        val sync = sync(this)

        sync.syncOnce()
        sync.syncOnce()

        assertEquals(listOf("g1"), written.map { it.refId })
    }

    @Test
    fun `a game that already has a reminder is not reminded again`() = runTest {
        channels["g1"] = "42"
        channels["g2"] = "43"
        channels["g3"] = "44"
        publish(game("g1", followed = true), game("g2", followed = true), game("g3", followed = true))
        reminders.value = listOf(
            Reminder(ReminderKind.GAME, "g1", "42", startIn(60), "g1 matchup"),
            // The sports screens save by hand under the programme kind, with the game id as refId.
            Reminder(ReminderKind.PROGRAMME, "g2", "43", startIn(60), "g2 matchup"),
        )

        assertEquals(listOf("g3"), sync(this).syncOnce().map { it.refId })
    }

    @Test
    fun `a game that has started is not reminded`() = runTest {
        channels["g1"] = "42"
        publish(game("g1", followed = true, startUtc = startIn(-5)))

        assertTrue(sync(this).syncOnce().isEmpty())
    }

    @Test
    fun `a game without a channel is retried after the retry delay`() = runTest {
        publish(game("g1", followed = true))
        val sync = sync(this)

        assertTrue(sync.syncOnce().isEmpty())

        channels["g1"] = "42"
        nowMs += FOLLOW_REMINDER_RETRY_MS - 1
        assertTrue("still inside the retry delay", sync.syncOnce().isEmpty())

        nowMs += 1
        assertEquals(listOf("g1"), sync.syncOnce().map { it.refId })
    }

    @Test
    fun `a refused write is retried after the retry delay`() = runTest {
        channels["g1"] = "42"
        publish(game("g1", followed = true))
        val sync = sync(this)
        accept = false

        assertTrue(sync.syncOnce().isEmpty())

        accept = true
        nowMs += FOLLOW_REMINDER_RETRY_MS
        assertEquals(listOf("g1"), sync.syncOnce().map { it.refId })
    }

    @Test
    fun `a game that appears in the schedule after start is reminded`() = runTest {
        channels["g1"] = "42"
        follows.value = listOf(FollowedTeam(league = "nba", teamKey = "18"))
        val arrived = Channel<Reminder>(Channel.UNLIMITED)
        val sync = sync(this, onWritten = { arrived.trySend(it) })
        sync.start()

        publish(game("g1", home = knicks))

        assertEquals("g1", arrived.receive().refId)
    }

    // --- helpers -----------------------------------------------------------------------------

    private fun sync(
        scope: TestScope,
        onWritten: (Reminder) -> Unit = {},
    ): FollowReminderSync =
        FollowReminderSync(
            schedule = schedule,
            followedTeams = follows,
            reminders = reminders,
            channelFor = { gameId -> channels[gameId] },
            addReminder = { reminder ->
                if (accept) {
                    written += reminder
                    onWritten(reminder)
                }
                accept
            },
            scope = scope.backgroundScope,
            clockMs = { nowMs },
        )

    private fun publish(vararg games: ScheduleGameDto) {
        schedule.value = SportsScheduleState.Ready(
            schedule = SportsScheduleResponse(games = games.toList()),
            fetchedAtMs = nowMs,
        )
    }

    private fun startIn(minutes: Long): String =
        java.time.Instant.ofEpochMilli(nowMs + minutes * 60_000L).toString()

    private fun game(
        id: String,
        home: ScheduleTeamDto? = null,
        followed: Boolean = false,
        startUtc: String = startIn(60),
    ): ScheduleGameDto =
        ScheduleGameDto(
            id = id,
            sport = SportsContract.SPORT_OTHER,
            league = "nba",
            title = "$id matchup",
            home = home,
            startUtc = startUtc,
            state = SportsContract.STATE_PRE,
            followed = followed,
        )

    private val knicks = ScheduleTeamDto(espnId = "18", name = "New York Knicks", abbr = "NY")
    private val celtics = ScheduleTeamDto(espnId = "2", name = "Boston Celtics", abbr = "BOS")

    private companion object {
        /** 2026-01-01T00:00:00Z. */
        const val BASE_MS: Long = 1_767_225_600_000L
    }
}
