// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.grainwave.livetv.source.ParsedProgramme
import app.grainwave.livetv.source.ProgrammeSwapper
import app.grainwave.livetv.source.RoomSourceCatalogStore
import app.grainwave.livetv.source.RoomSourceWriter
import app.grainwave.livetv.source.SourceId
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented programme-store round-trip (todo 8b, write-only here; owner hardware
 * run in todo 31): stage + commit for source A, then for source B, through todo 8's
 * [ProgrammeSwapper] on a real in-memory Room database. Source A's committed
 * programmes must be intact after B's swap, and staging must be empty after each commit.
 */
@RunWith(AndroidJUnit4::class)
class ProgrammeDaoInstrumentedTest {
    private lateinit var database: LiveTvDatabase

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database =
            Room.inMemoryDatabaseBuilder(context, LiveTvDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun swapperCommitForOneSourceLeavesAnotherSourcesProgrammesIntact() =
        runBlocking {
            val dao = database.programmeDao()
            val swapper = ProgrammeSwapper(dao)
            val sourceA = SourceId("src-a")
            val sourceB = SourceId("src-b")

            swapper.stage(
                sourceA,
                flowOf(
                    programme("chan-a", NOW_MS, NOW_MS + HOUR_MS, "A One"),
                    programme("chan-a", NOW_MS + HOUR_MS, NOW_MS + 2L * HOUR_MS, "A Two"),
                ),
                matchedExternalIds = setOf("chan-a"),
                nowMs = NOW_MS,
            )
            swapper.commit(sourceA)

            val programmesA = programmesFor(dao, "src-a", "chan-a")
            assertEquals(listOf("A One", "A Two"), programmesA.map { it.title })
            assertStagingEmpty("src-a")

            swapper.stage(
                sourceB,
                flowOf(programme("chan-b", NOW_MS, NOW_MS + HOUR_MS, "B One")),
                matchedExternalIds = setOf("chan-b"),
                nowMs = NOW_MS,
            )
            swapper.commit(sourceB)

            assertEquals(programmesA, programmesFor(dao, "src-a", "chan-a"))
            assertEquals(
                listOf("B One"),
                programmesFor(dao, "src-b", "chan-b").map { it.title },
            )
            assertStagingEmpty("src-a")
            assertStagingEmpty("src-b")
        }

    @Test
    fun swapThroughWriterRecreatesLiveProgrammeIndex() =
        runBlocking {
            val dao = database.programmeDao()
            val writer =
                RoomSourceWriter(
                    store = RoomSourceCatalogStore(database),
                    programmeDao = dao,
                    allocator = LocalChannelIdAllocator(database.localChannelIdDao()),
                    nowMsProvider = { NOW_MS },
                )
            val sourceA = SourceId("src-a")

            writer.stageProgrammes(
                sourceA,
                listOf(programme("chan-a", NOW_MS, NOW_MS + HOUR_MS, "A One")),
            )
            writer.commitProgrammeSwap(sourceA, setOf("chan-a"), NOW_MS)

            assertEquals(listOf("A One"), programmesFor(dao, "src-a", "chan-a").map { it.title })
            assertProgrammeIndex()

            // Prove the swap recreates a missing index (not just that it never dropped one):
            // drop it by hand, swap again through the writer, and it must be present again.
            database.openHelper.writableDatabase.execSQL(
                "DROP INDEX `index_livetv_programmes_sourceId_endUtcMs_startUtcMs`",
            )
            writer.stageProgrammes(
                sourceA,
                listOf(programme("chan-a", NOW_MS + HOUR_MS, NOW_MS + 2L * HOUR_MS, "A Two")),
            )
            writer.commitProgrammeSwap(sourceA, setOf("chan-a"), NOW_MS)

            assertEquals(listOf("A Two"), programmesFor(dao, "src-a", "chan-a").map { it.title })
            assertProgrammeIndex()
        }

    @Test
    fun deleteEndedBeforeForSourceDeletesOnlyTargetSourceRowsBeforeCutoff() =
        runBlocking {
            val dao = database.programmeDao()
            val swapper = ProgrammeSwapper(dao)
            val sourceA = SourceId("src-a")
            val sourceB = SourceId("src-b")
            val cutoffMs = NOW_MS - 3L * HOUR_MS

            swapper.stage(
                sourceA,
                flowOf(
                    programme("chan-a", NOW_MS - 5L * HOUR_MS, cutoffMs - 1L, "A Ended"),
                    programme("chan-a", NOW_MS - 4L * HOUR_MS, cutoffMs, "A Boundary"),
                    programme("chan-a", NOW_MS, NOW_MS + HOUR_MS, "A Current"),
                ),
                matchedExternalIds = setOf("chan-a"),
                nowMs = NOW_MS,
            )
            swapper.commit(sourceA)

            swapper.stage(
                sourceB,
                flowOf(programme("chan-b", NOW_MS - 5L * HOUR_MS, cutoffMs - 1L, "B Ended")),
                matchedExternalIds = setOf("chan-b"),
                nowMs = NOW_MS,
            )
            swapper.commit(sourceB)

            dao.deleteEndedBeforeForSource(sourceA.value, cutoffMs)

            assertEquals(
                listOf("A Boundary", "A Current"),
                programmesFor(dao, "src-a", "chan-a").map { it.title },
            )
            assertEquals(
                listOf("B Ended"),
                programmesFor(dao, "src-b", "chan-b").map { it.title },
            )
        }

    private fun assertProgrammeIndex() {
        // Schema v4: the (sourceId, channelExternalId, startUtcMs) index — a primary-key
        // prefix — is gone for good, and the swap must not recreate it.
        val expected =
            mapOf(
                "index_livetv_programmes_sourceId_endUtcMs_startUtcMs" to
                    listOf("sourceId", "endUtcMs", "startUtcMs"),
            )
        val db = database.openHelper.readableDatabase
        val present = mutableSetOf<String>()
        db.query("PRAGMA index_list('livetv_programmes')", arrayOf<Any?>()).use { cursor ->
            val nameColumn = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                present.add(cursor.getString(nameColumn))
            }
        }
        assertFalse(
            "redundant PK-prefix index must not exist in $present",
            "index_livetv_programmes_sourceId_channelExternalId_startUtcMs" in present,
        )
        for ((indexName, columns) in expected) {
            assertTrue("index $indexName missing from $present", indexName in present)
            val actual = mutableListOf<String>()
            db.query("PRAGMA index_info('$indexName')", arrayOf<Any?>()).use { cursor ->
                val nameColumn = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    actual.add(cursor.getString(nameColumn))
                }
            }
            assertEquals("columns of $indexName", columns, actual)
        }
    }

    private suspend fun programmesFor(
        dao: ProgrammeDao,
        sourceId: String,
        channelExternalId: String,
    ): List<LiveProgrammeEntity> =
        dao.getProgrammesInWindow(
            sourceId = sourceId,
            ids = listOf(channelExternalId),
            windowStart = NOW_MS - DAY_MS,
            windowEnd = NOW_MS + 7L * DAY_MS,
        )

    private fun assertStagingEmpty(sourceId: String) {
        database.openHelper.readableDatabase
            .query(
                "SELECT COUNT(*) FROM livetv_programmes_staging WHERE sourceId = ?",
                arrayOf(sourceId),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
    }

    private fun programme(
        channelExternalId: String,
        startUtcMs: Long,
        endUtcMs: Long,
        title: String,
    ): ParsedProgramme =
        ParsedProgramme(
            channelExternalId = channelExternalId,
            startUtcMs = startUtcMs,
            endUtcMs = endUtcMs,
            title = title,
        )

    private companion object {
        const val NOW_MS: Long = 1_700_000_000_000L
        const val HOUR_MS: Long = 60L * 60L * 1000L
        const val DAY_MS: Long = 24L * HOUR_MS
    }
}
