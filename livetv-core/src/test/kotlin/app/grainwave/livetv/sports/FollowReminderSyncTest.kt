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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which games of followed teams get a reminder, and which reminders move to a confirmed channel.
 *
 * Everything is plain state: the schedule, the follows and the reminders are [MutableStateFlow]s, the
 * clock is a variable, and the channel lookup and the writes are recording lambdas. [syncOnce] is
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
    private val moved = mutableListOf<Reminder>()
    private val channels = mutableMapOf<String, List<SportsTuneTarget>>()
    private val reads = mutableListOf<String>()
    private var onRead: () -> Unit = {}
    private var accept: Boolean = true

    @Test
    fun `a followed team's upcoming game gets a game reminder on its first channel`() = runTest {
        channels["g1"] = listOf(target(42))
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
        channels["g1"] = listOf(target(42))
        publish(game("g1", followed = true))

        assertEquals(listOf("g1"), sync(this).syncOnce().map { it.refId })
    }

    @Test
    fun `games of unfollowed teams create nothing`() = runTest {
        channels["g1"] = listOf(target(42))
        channels["g2"] = listOf(target(43))
        publish(game("g1", home = knicks), game("g2", home = celtics, followed = false))
        follows.value = listOf(FollowedTeam(league = "nba", teamKey = "99"))

        assertTrue(sync(this).syncOnce().isEmpty())
        assertTrue(written.isEmpty())
    }

    @Test
    fun `the same game is reminded once even when the reminder list lags behind`() = runTest {
        channels["g1"] = listOf(target(42))
        publish(game("g1", followed = true), game("g1", followed = true))
        val sync = sync(this)

        sync.syncOnce()
        sync.syncOnce()

        assertEquals(listOf("g1"), written.map { it.refId })
    }

    @Test
    fun `a game that already has a reminder is not reminded again`() = runTest {
        channels["g1"] = listOf(target(42))
        channels["g2"] = listOf(target(43))
        channels["g3"] = listOf(target(44))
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
        channels["g1"] = listOf(target(42))
        publish(game("g1", followed = true, startUtc = startIn(-5)))

        assertTrue(sync(this).syncOnce().isEmpty())
    }

    @Test
    fun `a game without a channel is retried after the retry delay`() = runTest {
        publish(game("g1", followed = true))
        val sync = sync(this)

        assertTrue(sync.syncOnce().isEmpty())

        channels["g1"] = listOf(target(42))
        nowMs += FOLLOW_REMINDER_RETRY_MS - 1
        assertTrue("still inside the retry delay", sync.syncOnce().isEmpty())

        nowMs += 1
        assertEquals(listOf("g1"), sync.syncOnce().map { it.refId })
    }

    @Test
    fun `a refused write is retried after the retry delay`() = runTest {
        channels["g1"] = listOf(target(42))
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
        channels["g1"] = listOf(target(42))
        follows.value = listOf(FollowedTeam(league = "nba", teamKey = "18"))
        val arrived = Channel<Reminder>(Channel.UNLIMITED)
        val sync = sync(this, onWritten = { arrived.trySend(it) })
        sync.start()

        publish(game("g1", home = knicks))

        assertEquals("g1", arrived.receive().refId)
    }

    @Test
    fun `a followed game's reminder moves to the first confirmed channel`() = runTest {
        channels["g1"] = listOf(target(42), target(50, confirmed = true), target(51, confirmed = true))
        publish(game("g1", confirmedChannelCount = 2))
        val reminder = reminder(ReminderKind.GAME, "g1", "42")
        reminders.value = listOf(reminder)

        sync(this).syncOnce()

        assertEquals(listOf(reminder.copy(channelId = "50")), moved)
    }

    @Test
    fun `a hand-set game reminder moves to the first confirmed channel`() = runTest {
        channels["g1"] = listOf(target(42), target(50, confirmed = true))
        publish(game("g1", confirmedChannelCount = 1))
        val reminder = reminder(ReminderKind.PROGRAMME, "g1", "42")
        reminders.value = listOf(reminder)

        sync(this).syncOnce()

        assertEquals(listOf(reminder.copy(channelId = "50")), moved)
    }

    @Test
    fun `both reminders of one game on the same channel move with one read`() = runTest {
        channels["g1"] = listOf(target(42), target(50, confirmed = true))
        publish(game("g1", confirmedChannelCount = 1))
        reminders.value = listOf(
            reminder(ReminderKind.GAME, "g1", "42"),
            reminder(ReminderKind.PROGRAMME, "g1", "42"),
        )
        val sync = sync(this)

        sync.syncOnce()
        sync.syncOnce()

        assertEquals(listOf(ReminderKind.GAME, ReminderKind.PROGRAMME), moved.map { it.kind })
        assertEquals(listOf("g1"), reads)
    }

    @Test
    fun `a reminder on a confirmed channel stays and is checked once`() = runTest {
        channels["g1"] = listOf(target(50, confirmed = true), target(51, confirmed = true))
        publish(game("g1", confirmedChannelCount = 2))
        reminders.value = listOf(reminder(ReminderKind.PROGRAMME, "g1", "51"))
        val sync = sync(this)

        sync.syncOnce()
        sync.syncOnce()

        assertTrue(moved.isEmpty())
        assertEquals(listOf("g1"), reads)
    }

    @Test
    fun `a reminder moves once a confirmed channel appears`() = runTest {
        channels["g1"] = listOf(target(42))
        publish(game("g1"))
        reminders.value = listOf(reminder(ReminderKind.GAME, "g1", "42"))
        val sync = sync(this)

        sync.syncOnce()
        assertTrue("no confirmed channel, nothing to read", reads.isEmpty())

        channels["g1"] = listOf(target(50, confirmed = true), target(42))
        publish(game("g1", confirmedChannelCount = 1))
        sync.syncOnce()

        assertEquals(listOf("50"), moved.map { it.channelId })
    }

    @Test
    fun `a reminder deleted while the channels are read is not written`() = runTest {
        channels["g1"] = listOf(target(42), target(50, confirmed = true))
        publish(game("g1", confirmedChannelCount = 1))
        reminders.value = listOf(reminder(ReminderKind.PROGRAMME, "g1", "42"))
        onRead = { reminders.value = emptyList() }

        sync(this).syncOnce()

        assertEquals(listOf("g1"), reads)
        assertTrue(moved.isEmpty())
    }

    @Test
    fun `a failed channel read is retried after the retry delay`() = runTest {
        publish(game("g1", confirmedChannelCount = 1))
        reminders.value = listOf(reminder(ReminderKind.GAME, "g1", "42"))
        val sync = sync(this)
        sync.syncOnce()

        channels["g1"] = listOf(target(42), target(50, confirmed = true))
        nowMs += FOLLOW_REMINDER_RETRY_MS - 1
        sync.syncOnce()
        assertTrue("still inside the retry delay", moved.isEmpty())

        nowMs += 1
        sync.syncOnce()
        assertEquals(listOf("50"), moved.map { it.channelId })
    }

    @Test
    fun `a refused move is retried after the retry delay`() = runTest {
        channels["g1"] = listOf(target(42), target(50, confirmed = true))
        publish(game("g1", confirmedChannelCount = 1))
        reminders.value = listOf(reminder(ReminderKind.GAME, "g1", "42"))
        val sync = sync(this)
        accept = false
        sync.syncOnce()
        assertTrue(moved.isEmpty())

        accept = true
        nowMs += FOLLOW_REMINDER_RETRY_MS
        sync.syncOnce()
        assertEquals(listOf("50"), moved.map { it.channelId })
    }

    @Test
    fun `a session switch clears tracking state and syncs again without wiping on first emission`() = runTest {
        val session = MutableStateFlow<String?>("session-1")
        channels["g1"] = listOf(target(42))
        channels["g3"] = listOf(target(42), target(50, confirmed = true))
        publish(
            game("g1", followed = true),
            game("g2", followed = true),
            game("g3", confirmedChannelCount = 1),
            game("g4", confirmedChannelCount = 1),
        )
        reminders.value = listOf(
            reminder(ReminderKind.GAME, "g3", "42"),
            reminder(ReminderKind.GAME, "g4", "42"),
        )
        val sync = sync(this, sessionSignals = session)

        sync.syncOnce()
        assertEquals(listOf("g1"), written.map { it.refId })
        assertEquals(listOf("g3" to "50"), moved.map { it.refId to it.channelId })

        // Make g2 and g4 ready and reset g3's reminder without advancing past the retry delay.
        channels["g2"] = listOf(target(43))
        channels["g4"] = listOf(target(42), target(50, confirmed = true))
        reminders.value = listOf(
            reminder(ReminderKind.GAME, "g3", "42"),
            reminder(ReminderKind.GAME, "g4", "42"),
        )

        sync.start()
        runCurrent()
        assertEquals("first emission must not clear created or retry state", listOf("g1"), written.map { it.refId })
        assertEquals(
            "first emission must not clear settled or move-retry state",
            listOf("g3" to "50"),
            moved.map { it.refId to it.channelId },
        )

        session.value = "session-2"
        runCurrent()
        assertEquals(listOf("g1", "g1", "g2"), written.map { it.refId })
        assertEquals(
            listOf("g3" to "50", "g3" to "50", "g4" to "50"),
            moved.map { it.refId to it.channelId },
        )
    }

    // --- helpers -----------------------------------------------------------------------------

    private fun sync(
        scope: TestScope,
        onWritten: (Reminder) -> Unit = {},
        sessionSignals: Flow<String?> = emptyFlow(),
    ): FollowReminderSync =
        FollowReminderSync(
            schedule = schedule,
            followedTeams = follows,
            reminders = reminders,
            channelsFor = { gameId ->
                reads += gameId
                onRead()
                channels[gameId]
            },
            addReminder = { reminder ->
                if (accept) {
                    written += reminder
                    onWritten(reminder)
                }
                accept
            },
            moveReminder = { reminder, channelId ->
                if (accept) {
                    val replacement = reminder.copy(channelId = channelId)
                    moved += replacement
                    reminders.value = reminders.value.map { if (it == reminder) replacement else it }
                }
                accept
            },
            scope = scope.backgroundScope,
            sessionSignals = sessionSignals,
            clockMs = { nowMs },
        )

    private fun publish(vararg games: ScheduleGameDto) {
        schedule.value = SportsScheduleState.Ready(
            schedule = SportsScheduleResponse(games = games.toList()),
            fetchedAtMs = nowMs,
        )
    }

    private fun target(
        streamId: Int,
        confirmed: Boolean = false,
    ): SportsTuneTarget =
        SportsTuneTarget(
            channelId = "boxd:$streamId",
            streamId = streamId,
            name = "Channel $streamId",
            teamarr = false,
            confirmed = confirmed,
        )

    private fun reminder(
        kind: ReminderKind,
        gameId: String,
        channelId: String,
    ): Reminder = Reminder(kind, gameId, channelId, startIn(60), "$gameId matchup")

    private fun startIn(minutes: Long): String =
        java.time.Instant.ofEpochMilli(nowMs + minutes * 60_000L).toString()

    private fun game(
        id: String,
        home: ScheduleTeamDto? = null,
        followed: Boolean = false,
        startUtc: String = startIn(60),
        confirmedChannelCount: Int = 0,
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
            confirmedChannelCount = confirmedChannelCount,
        )

    private val knicks = ScheduleTeamDto(espnId = "18", name = "New York Knicks", abbr = "NY")
    private val celtics = ScheduleTeamDto(espnId = "2", name = "Boston Celtics", abbr = "BOS")

    private companion object {
        /** 2026-01-01T00:00:00Z. */
        const val BASE_MS: Long = 1_767_225_600_000L
    }
}
