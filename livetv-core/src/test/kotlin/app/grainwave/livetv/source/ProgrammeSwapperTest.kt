// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import app.grainwave.livetv.data.LiveProgrammeEntity
import app.grainwave.livetv.data.LiveProgrammeStagingEntity
import app.grainwave.livetv.data.ProgrammeDao
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Programme store (todo 8): bounded staging batches, window/match filtering, failure
 * clearing staging only, and the transactional swap. The end-of-refresh prune (with no
 * VACUUM step) is covered by SourceRefreshSchedulerTest.
 *
 * The fake DAO deliberately does NOT override `swapStagingIntoProgrammes`, so `commit`
 * exercises the interface's default `@Transaction` body against the fake's primitives.
 */
class ProgrammeSwapperTest {

    @Test
    fun `a 50k generating flow is staged in batches of at most 1000`() = runTest {
        val dao = FakeProgrammeDao()
        val swapper = ProgrammeSwapper(dao)
        val nowMs = NOW_MS
        val programmes = flow {
            for (i in 0 until 50_000) {
                emit(
                    programme(
                        startUtcMs = nowMs + i.toLong(),
                        endUtcMs = nowMs + i.toLong() + HOUR_MS,
                        title = "Programme $i",
                    ),
                )
            }
        }

        swapper.stage(SourceId("src-a"), programmes, setOf("bbc1"), nowMs)

        assertEquals(50, dao.batchSizes.size)
        assertTrue(dao.batchSizes.all { it == 1000 })
        assertEquals(50_000, dao.batchSizes.sum())
        assertEquals(50_000, dao.staging.size)
    }

    @Test
    fun `unmatched and out-of-window programmes are never staged`() = runTest {
        val dao = FakeProgrammeDao()
        val swapper = ProgrammeSwapper(dao)
        val nowMs = NOW_MS
        val sixHoursMs = 6L * HOUR_MS
        val sevenDaysMs = 7L * 24L * HOUR_MS
        val programmes = flowOf(
            programme(title = "kept-low", startUtcMs = nowMs - 2L * HOUR_MS, endUtcMs = nowMs - sixHoursMs + 1L),
            programme(title = "dropped-end-boundary", startUtcMs = nowMs - 2L * HOUR_MS, endUtcMs = nowMs - sixHoursMs),
            programme(title = "dropped-old", startUtcMs = nowMs - 3L * HOUR_MS, endUtcMs = nowMs - sixHoursMs - 1L),
            programme(title = "kept-high", startUtcMs = nowMs + sevenDaysMs - 1L, endUtcMs = nowMs + sevenDaysMs - 1L + HOUR_MS),
            programme(title = "dropped-start-boundary", startUtcMs = nowMs + sevenDaysMs, endUtcMs = nowMs + sevenDaysMs + HOUR_MS),
            programme(channelExternalId = "itv1", title = "dropped-unmatched", startUtcMs = nowMs, endUtcMs = nowMs + HOUR_MS),
            programme(title = "kept-plain", startUtcMs = nowMs, endUtcMs = nowMs + HOUR_MS),
        )

        swapper.stage(SourceId("src-a"), programmes, setOf("bbc1"), nowMs)

        assertEquals(setOf("kept-low", "kept-high", "kept-plain"), dao.staging.map { it.title }.toSet())
        assertTrue(dao.staging.all { it.sourceId == "src-a" && it.channelExternalId == "bbc1" })
    }

    @Test
    fun `epgOffsetMinutes shifts staging window boundaries to match display time`() = runTest {
        val dao = FakeProgrammeDao()
        val swapper = ProgrammeSwapper(dao)
        val nowMs = NOW_MS
        val sixHoursMs = 6L * HOUR_MS
        val sevenDaysMs = 7L * 24L * HOUR_MS
        // +120 min offset means displayed time = raw + 2h.
        // A programme ending at raw (now - 7h) displays as (now - 5h) -> must be KEPT.
        // A programme starting at raw (now + 7d - 1h) displays as (now + 7d + 1h) -> must be DROPPED.
        val programmes = flowOf(
            programme(title = "kept-by-positive-offset", startUtcMs = nowMs - 8L * HOUR_MS, endUtcMs = nowMs - sixHoursMs - HOUR_MS),
            programme(title = "dropped-by-positive-offset-high", startUtcMs = nowMs + sevenDaysMs - HOUR_MS, endUtcMs = nowMs + sevenDaysMs),
            programme(title = "dropped-below-shifted-low", startUtcMs = nowMs - 9L * HOUR_MS, endUtcMs = nowMs - sixHoursMs - 2L * HOUR_MS),
        )

        swapper.stage(SourceId("src-a"), programmes, setOf("bbc1"), nowMs, epgOffsetMinutes = 120)

        assertEquals(setOf("kept-by-positive-offset"), dao.staging.map { it.title }.toSet())

        dao.staging.clear()
        // -120 min offset means displayed time = raw - 2h.
        // A programme starting at raw (now + 7d + 1h) displays as (now + 7d - 1h) -> must be KEPT.
        // A programme ending at raw (now - 5h) displays as (now - 7h) -> must be DROPPED.
        val negProgrammes = flowOf(
            programme(title = "kept-by-negative-offset", startUtcMs = nowMs + sevenDaysMs + HOUR_MS, endUtcMs = nowMs + sevenDaysMs + 2L * HOUR_MS),
            programme(title = "dropped-by-negative-offset-low", startUtcMs = nowMs - 7L * HOUR_MS, endUtcMs = nowMs - sixHoursMs + HOUR_MS),
        )

        swapper.stage(SourceId("src-a"), negProgrammes, setOf("bbc1"), nowMs, epgOffsetMinutes = -120)

        assertEquals(setOf("kept-by-negative-offset"), dao.staging.map { it.title }.toSet())
    }

    @Test
    fun `category entries are pipe-joined with pipes stripped from items`() = runTest {
        val dao = FakeProgrammeDao()
        val swapper = ProgrammeSwapper(dao)
        val programmes = flowOf(
            programme(
                title = "News at Ten",
                desc = "The headlines",
                category = listOf("News", "World|Sport", "UK"),
                iconUrl = "http://example.invalid/icon.png",
                startUtcMs = NOW_MS,
                endUtcMs = NOW_MS + HOUR_MS,
            ),
            programme(title = "Film", startUtcMs = NOW_MS + HOUR_MS, endUtcMs = NOW_MS + 2L * HOUR_MS),
        )

        swapper.stage(SourceId("src-a"), programmes, setOf("bbc1"), NOW_MS)

        assertEquals("News|WorldSport|UK", dao.staging.single { it.title == "News at Ten" }.categoryText)
        assertEquals("The headlines", dao.staging.single { it.title == "News at Ten" }.desc)
        assertEquals("", dao.staging.single { it.title == "Film" }.categoryText)
    }

    @Test
    fun `a mid-flow throw clears staging only and leaves prior programmes intact`() = runTest {
        val dao = FakeProgrammeDao()
        val priorProgrammes = listOf(
            programmeEntity(title = "old-a", startUtcMs = NOW_MS),
            programmeEntity(sourceId = "src-b", title = "other-b", startUtcMs = NOW_MS),
        )
        dao.programmes.addAll(priorProgrammes)
        val otherStaging = stagingEntity(sourceId = "src-b", title = "staged-b", startUtcMs = NOW_MS)
        dao.staging.add(stagingEntity(title = "stale-a", startUtcMs = NOW_MS))
        dao.staging.add(otherStaging)
        val swapper = ProgrammeSwapper(dao)
        val failing = flow {
            emit(programme(title = "new-1", startUtcMs = NOW_MS, endUtcMs = NOW_MS + HOUR_MS))
            emit(programme(title = "new-2", startUtcMs = NOW_MS + HOUR_MS, endUtcMs = NOW_MS + 2L * HOUR_MS))
            throw IOException("epg stream broke")
        }

        var thrown: IOException? = null
        try {
            swapper.stage(SourceId("src-a"), failing, setOf("bbc1"), NOW_MS)
        } catch (error: IOException) {
            thrown = error
        }

        assertEquals("epg stream broke", thrown?.message)
        assertEquals(priorProgrammes, dao.programmes)
        assertEquals(listOf(otherStaging), dao.staging)
    }

    @Test
    fun `a staging insert failure clears staging and leaves prior programmes intact`() = runTest {
        val dao = FakeProgrammeDao()
        dao.failOnInsertCall = 1
        val prior = programmeEntity(title = "old-a", startUtcMs = NOW_MS)
        dao.programmes.add(prior)
        val swapper = ProgrammeSwapper(dao)
        val programmes = flow {
            for (i in 0 until 1_500) {
                emit(programme(startUtcMs = NOW_MS + i.toLong(), endUtcMs = NOW_MS + i.toLong() + HOUR_MS, title = "P$i"))
            }
        }

        var thrown: IOException? = null
        try {
            swapper.stage(SourceId("src-a"), programmes, setOf("bbc1"), NOW_MS)
        } catch (error: IOException) {
            thrown = error
        }

        assertEquals("simulated staging insert failure", thrown?.message)
        assertEquals(listOf(prior), dao.programmes)
        assertTrue(dao.staging.isEmpty())
    }

    @Test
    fun `commit replaces only that source's programmes with its staged rows`() = runTest {
        val dao = FakeProgrammeDao()
        val other = programmeEntity(sourceId = "src-b", title = "other-b", startUtcMs = NOW_MS)
        dao.programmes.add(programmeEntity(title = "old-a", startUtcMs = NOW_MS))
        dao.programmes.add(other)
        val swapper = ProgrammeSwapper(dao)
        val programmes = flowOf(
            programme(title = "new-1", startUtcMs = NOW_MS, endUtcMs = NOW_MS + HOUR_MS),
            programme(title = "new-2", startUtcMs = NOW_MS + HOUR_MS, endUtcMs = NOW_MS + 2L * HOUR_MS),
        )

        swapper.stage(SourceId("src-a"), programmes, setOf("bbc1"), NOW_MS)
        swapper.commit(SourceId("src-a"))

        assertEquals(setOf("new-1", "new-2"), dao.programmes.filter { it.sourceId == "src-a" }.map { it.title }.toSet())
        assertEquals(listOf(other), dao.programmes.filter { it.sourceId == "src-b" })
        assertTrue(dao.staging.isEmpty())
    }

    private fun programme(
        channelExternalId: String = "bbc1",
        startUtcMs: Long,
        endUtcMs: Long,
        title: String = "Programme",
        desc: String? = null,
        category: List<String> = emptyList(),
        iconUrl: String? = null,
    ): ParsedProgramme = ParsedProgramme(
        channelExternalId = channelExternalId,
        startUtcMs = startUtcMs,
        endUtcMs = endUtcMs,
        title = title,
        desc = desc,
        category = category,
        iconUrl = iconUrl,
    )

    private fun programmeEntity(
        sourceId: String = "src-a",
        title: String,
        startUtcMs: Long = NOW_MS,
        endUtcMs: Long = NOW_MS + HOUR_MS,
    ): LiveProgrammeEntity = LiveProgrammeEntity(
        sourceId = sourceId,
        channelExternalId = "bbc1",
        startUtcMs = startUtcMs,
        endUtcMs = endUtcMs,
        title = title,
        categoryText = "",
    )

    private fun stagingEntity(
        sourceId: String = "src-a",
        title: String,
        startUtcMs: Long = NOW_MS,
        endUtcMs: Long = NOW_MS + HOUR_MS,
    ): LiveProgrammeStagingEntity = LiveProgrammeStagingEntity(
        sourceId = sourceId,
        channelExternalId = "bbc1",
        startUtcMs = startUtcMs,
        endUtcMs = endUtcMs,
        title = title,
        categoryText = "",
    )

    /**
     * In-memory [ProgrammeDao] with Room `REPLACE`-on-primary-key insert semantics.
     * `swapStagingIntoProgrammes` is intentionally inherited from the interface default.
     */
    private class FakeProgrammeDao : ProgrammeDao {
        val programmes: MutableList<LiveProgrammeEntity> = mutableListOf()
        val staging: MutableList<LiveProgrammeStagingEntity> = mutableListOf()
        val batchSizes: MutableList<Int> = mutableListOf()
        var failOnInsertCall: Int? = null
        private var insertCalls: Int = 0

        override suspend fun getProgrammesInWindow(
            sourceId: String,
            ids: List<String>,
            windowStart: Long,
            windowEnd: Long,
        ): List<LiveProgrammeEntity> = programmes
            .filter {programme ->
                programme.sourceId == sourceId &&
                    programme.channelExternalId in ids &&
                    programme.endUtcMs > windowStart &&
                    programme.startUtcMs < windowEnd
            }
            .sortedWith(compareBy<LiveProgrammeEntity>({ it.channelExternalId }, { it.startUtcMs }))

        override suspend fun insertStaging(rows: List<LiveProgrammeStagingEntity>) {
            insertCalls++
            batchSizes.add(rows.size)
            if (failOnInsertCall == insertCalls) {
                throw IOException("simulated staging insert failure")
            }
            for (row in rows) {
                staging.removeAll { it.hasSameKeyAs(row) }
                staging.add(row)
            }
        }

        override suspend fun deleteEndedBefore(cutoffMs: Long) {
            programmes.removeAll { it.endUtcMs < cutoffMs }
        }

        override suspend fun distinctSourceIds(): List<String> = programmes.map { it.sourceId }.distinct()

        override suspend fun deleteEndedBeforeForSource(sourceId: String, cutoffMs: Long) {
            programmes.removeAll { it.sourceId == sourceId && it.endUtcMs < cutoffMs }
        }

        override suspend fun clearStaging(sourceId: String) {
            staging.removeAll { it.sourceId == sourceId }
        }

        override suspend fun deleteProgrammesForSource(sourceId: String) {
            programmes.removeAll { it.sourceId == sourceId }
        }

        override suspend fun insertStagedIntoProgrammes(sourceId: String) {
            programmes.addAll(
                staging.filter { it.sourceId == sourceId }.map { row ->
                    LiveProgrammeEntity(
                        sourceId = row.sourceId,
                        channelExternalId = row.channelExternalId,
                        startUtcMs = row.startUtcMs,
                        endUtcMs = row.endUtcMs,
                        title = row.title,
                        desc = row.desc,
                        categoryText = row.categoryText,
                        iconUrl = row.iconUrl,
                    )
                },
            )
        }

        private fun LiveProgrammeStagingEntity.hasSameKeyAs(other: LiveProgrammeStagingEntity): Boolean =
            sourceId == other.sourceId &&
                channelExternalId == other.channelExternalId &&
                startUtcMs == other.startUtcMs &&
                title == other.title
    }

    private companion object {
        const val NOW_MS: Long = 1_700_000_000_000L
        const val HOUR_MS: Long = 60L * 60L * 1000L
    }
}
