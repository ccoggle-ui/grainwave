// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented proof for the v3 `livetv_channels` indices and the first-page query in
 * [LiveCacheDao.getFirstChannels], against a real in-memory Room database (v3 schema, so
 * the indices come from the entity declarations, beside
 * [ProgrammeDaoInstrumentedTest] / [LiveTvMigrationInstrumentedTest]).
 *
 * The first page is two indexed sub-queries (numbered rows first, unnumbered rows only to
 * fill a page the numbered rows underfill), because unnumbered-last cannot be spelled in
 * one ORDER BY that both old SQLite (pre-3.30, shipped on Android 7-10) can parse and the
 * plain index `(scope, number, sortIndex, name)` can serve. What the planner actually
 * reports is asserted honestly below for each sub-query: it searches with that index and
 * keeps only the last-term sorter for the `COLLATE NOCASE` name tiebreak (`USE TEMP B-TREE
 * FOR LAST TERM OF ORDER BY` may appear) — there is no full-scope `USE TEMP B-TREE FOR
 * ORDER BY` sort.
 */
@RunWith(AndroidJUnit4::class)
class LiveCacheDaoFirstPagePlanInstrumentedTest {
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
    fun firstPageQueryUsesScopeNumberSortIndexNameIndexWithoutFullOrderBySort() = runBlocking {
        val dao = database.liveCacheDao()
        // A catalog-sized scope (plus another scope's rows) so the planner faces the same
        // shape as the 20k-channel local source: mostly numbered, some unnumbered.
        val rows = mutableListOf<LiveChannelEntity>()
        for (index in 0 until CATALOG_ROWS) {
            rows +=
                channel(
                    scope = PLAN_SCOPE,
                    channelId = index.toString(),
                    sortIndex = index,
                    number = if (index % 10 == 0) null else (index % 500).toDouble(),
                    name = "Channel $index",
                )
        }
        for (index in 0 until 50) {
            rows +=
                channel(
                    scope = "src:other-plan-scope",
                    channelId = "other-$index",
                    sortIndex = index,
                    number = index.toDouble(),
                    name = "Other $index",
                )
        }
        dao.insertChannels(rows)
        database.openHelper.writableDatabase.execSQL("ANALYZE")

        // Each sub-query of `getFirstChannels` must be served by the composite index
        // without a full-sort temp B-tree (a last-term sorter for the NOCASE name
        // tiebreak may appear and is not the full `FOR ORDER BY` sort).
        val subQueries =
            listOf(
                "numbered" to
                    (
                        "SELECT * FROM livetv_channels WHERE scope = ? AND number IS NOT NULL " +
                            "ORDER BY number ASC, sortIndex ASC, name COLLATE NOCASE ASC LIMIT ?"
                    ),
                "unnumbered" to
                    (
                        "SELECT * FROM livetv_channels WHERE scope = ? AND number IS NULL " +
                            "ORDER BY sortIndex ASC, name COLLATE NOCASE ASC LIMIT ?"
                    ),
            )
        for ((label, sql) in subQueries) {
            val plan = explainQueryPlan(sql)
            assertTrue(
                "$label first-page plan does not use the scope/number index:\n$plan",
                plan.contains("USING INDEX $FIRST_PAGE_INDEX") ||
                    plan.contains("USING COVERING INDEX $FIRST_PAGE_INDEX"),
            )
            assertFalse(
                "$label first-page plan still sorts the whole scope:\n$plan",
                plan.contains("USE TEMP B-TREE FOR ORDER BY"),
            )
        }
    }

    private fun explainQueryPlan(sql: String): String {
        val planDetails = mutableListOf<String>()
        database.openHelper.readableDatabase.query(
            "EXPLAIN QUERY PLAN $sql",
            arrayOf<Any?>(PLAN_SCOPE, FIRST_PAGE_LIMIT),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                // EXPLAIN QUERY PLAN columns: id, parent, notused, detail.
                planDetails += cursor.getString(3)
            }
        }
        return planDetails.joinToString("\n")
    }

    @Test
    fun firstPageOrderingKeepsNumberedFirstNumberSortIndexAndNocaseName() = runBlocking {
        val dao = database.liveCacheDao()
        dao.insertChannels(
            listOf(
                channel(ORDER_SCOPE, "a", sortIndex = 5, number = 7.0, name = "banana"),
                channel(ORDER_SCOPE, "b", sortIndex = 5, number = 7.0, name = "Apple"),
                channel(ORDER_SCOPE, "c", sortIndex = 9, number = 2.0, name = "zebra"),
                channel(ORDER_SCOPE, "d", sortIndex = 0, number = null, name = "aaa"),
                channel(ORDER_SCOPE, "e", sortIndex = 1, number = null, name = "zzz"),
                channel(ORDER_SCOPE, "f", sortIndex = 3, number = 7.0, name = "middle"),
                channel("src:other-order-scope", "g", sortIndex = 0, number = 1.0, name = "other"),
            ),
        )

        // Numbered first (2 before 7), duplicate numbers by sortIndex, the (7.0, 5) tie by
        // name case-insensitively (Apple before banana), unnumbered last by sortIndex.
        assertEquals(
            listOf("c", "f", "b", "a", "d", "e"),
            dao.getFirstChannels(ORDER_SCOPE, 10).map { it.channelId },
        )
        // Limit smaller than the numbered count (4): no unnumbered row appears.
        assertEquals(
            listOf("c", "f"),
            dao.getFirstChannels(ORDER_SCOPE, 2).map { it.channelId },
        )
        // Limit exactly the numbered count: still no unnumbered row.
        assertEquals(
            listOf("c", "f", "b", "a"),
            dao.getFirstChannels(ORDER_SCOPE, 4).map { it.channelId },
        )
        // Limit larger than the numbered count: unnumbered rows fill the rest, in order.
        assertEquals(
            listOf("c", "f", "b", "a", "d"),
            dao.getFirstChannels(ORDER_SCOPE, 5).map { it.channelId },
        )
    }

    @Test
    fun firstPageUnnumberedFillKeepsSortIndexThenNocaseNameOrder() = runBlocking {
        val dao = database.liveCacheDao()
        dao.insertChannels(
            listOf(
                channel(ORDER_SCOPE, "x", sortIndex = 9, number = 1.0, name = "only numbered"),
                channel(ORDER_SCOPE, "n1", sortIndex = 5, number = null, name = "banana"),
                channel(ORDER_SCOPE, "n2", sortIndex = 5, number = null, name = "Apple"),
                channel(ORDER_SCOPE, "n3", sortIndex = 2, number = null, name = "zebra"),
                channel("src:other-order-scope", "y", sortIndex = 0, number = null, name = "other"),
            ),
        )

        // One numbered row, then unnumbered by sortIndex; the (sortIndex 5) tie falls to
        // name case-insensitively (Apple before banana).
        assertEquals(
            listOf("x", "n3", "n2", "n1"),
            dao.getFirstChannels(ORDER_SCOPE, 10).map { it.channelId },
        )
        // The numbered row plus the first unnumbered fill a smaller page.
        assertEquals(
            listOf("x", "n3"),
            dao.getFirstChannels(ORDER_SCOPE, 2).map { it.channelId },
        )
    }

    @Test
    fun getChannelReturnsOnlyTheMatchingScopeRow() = runBlocking {
        val dao = database.liveCacheDao()
        dao.insertChannels(
            listOf(
                channel("src:point-a", "-2", sortIndex = 0, number = 1.0, name = "A Two"),
                channel("src:point-b", "-2", sortIndex = 0, number = 1.0, name = "B Two"),
            ),
        )

        assertEquals("A Two", dao.getChannel("src:point-a", "-2")?.name)
        assertEquals("B Two", dao.getChannel("src:point-b", "-2")?.name)
        assertNull(dao.getChannel("src:point-a", "-99"))
        assertNull(dao.getChannel("src:missing-scope", "-2"))
    }

    private fun channel(
        scope: String,
        channelId: String,
        sortIndex: Int,
        number: Double?,
        name: String,
    ): LiveChannelEntity =
        LiveChannelEntity(
            scope = scope,
            channelId = channelId,
            sortIndex = sortIndex,
            number = number,
            name = name,
            tvgId = null,
            groupId = 1,
            logoUrl = null,
            externalId = "ext-$channelId",
            streamRef = "https://stream.example.invalid/$channelId",
        )

    private companion object {
        const val PLAN_SCOPE: String = "src:plan-test"
        const val ORDER_SCOPE: String = "src:order-test"
        const val FIRST_PAGE_INDEX: String = "index_livetv_channels_scope_number_sortIndex_name"
        const val CATALOG_ROWS: Int = 2_000
        const val FIRST_PAGE_LIMIT: Int = 120
    }
}
