// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.grainwave.livetv.source.SourceCascadeDeleter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented [SourceCascadeDeleter] round-trip on a real in-memory Room database
 * (livetv-core JVM unit tests have no SQLite: no Robolectric, no sqlite-jdbc).
 *
 * A chunk size of 2 stands in for the production 5,000 so a handful of seeded rows span
 * several chunks. The seed holds one row-set per table for the gateway scope, the target
 * source and an untouched other source, plus the `__counter` local-id sentinel.
 */
@RunWith(AndroidJUnit4::class)
class SourceCascadeDeleterInstrumentedTest {
    private lateinit var database: LiveTvDatabase

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database =
            Room.inMemoryDatabaseBuilder(context, LiveTvDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        seed()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun deleteSourceRemovesOnlyTargetRowsAcrossAllTablesInChunks() =
        runBlocking {
            val progress = mutableListOf<Long>()
            val deleter = SourceCascadeDeleter(database, chunkSize = TEST_CHUNK_SIZE)

            deleter.deleteSource(TARGET_SOURCE_ID) { progress.add(it) }

            // Target rows: 5 programmes + 3 staging + 3 channels + 1 group + 1 favorite
            // + 1 channel-order + 2 local ids + 1 source row.
            assertTargetRowsGone()
            assertEquals(TARGET_TOTAL_ROWS.toLong(), progress.last())
            assertTrue("expected per-chunk progress, got $progress", progress.size > 1)
            assertTrue(
                "progress must increase monotonically, got $progress",
                progress.zipWithNext().all { (previous, next) -> next > previous },
            )

            // Gateway scope, other source and the counter sentinel are untouched.
            assertCounts(
                1,
                "SELECT COUNT(*) FROM livetv_sources WHERE sourceId = ?" to GATEWAY_SOURCE_ID,
                "SELECT COUNT(*) FROM livetv_sources WHERE sourceId = ?" to OTHER_SOURCE_ID,
                "SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = ?" to GATEWAY_SOURCE_ID,
                "SELECT COUNT(*) FROM livetv_channels WHERE scope = ?" to "gateway",
                "SELECT COUNT(*) FROM livetv_channels WHERE scope = ?" to "src:$OTHER_SOURCE_ID",
                "SELECT COUNT(*) FROM livetv_group_overrides WHERE scope = ?" to GATEWAY_SCOPE,
                "SELECT COUNT(*) FROM livetv_group_overrides WHERE scope = ?" to OTHER_SCOPE,
                "SELECT COUNT(*) FROM livetv_local_ids WHERE sourceId = ?" to OTHER_SOURCE_ID,
                "SELECT COUNT(*) FROM livetv_fav_list_items WHERE sourceId = ?" to OTHER_SOURCE_ID,
            )
            assertEquals(2, countRows("SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = ?", OTHER_SOURCE_ID))
            assertCounterRowIntact()
        }

    @Test
    fun interruptedDeleteLeavesSourceRowUntilRetryCompletes() =
        runBlocking {
            val deleter = SourceCascadeDeleter(database, chunkSize = TEST_CHUNK_SIZE)

            // Throwing from onProgress aborts the delete between chunks: the first
            // programme chunk (2 of 5 rows) has already committed, but the source row
            // still exists so the delete can simply be re-run.
            val failure =
                captureFailure {
                    deleter.deleteSource(TARGET_SOURCE_ID) {
                        throw IllegalStateException("simulated interruption")
                    }
                }

            assertTrue(failure is IllegalStateException)
            assertEquals(
                TARGET_PROGRAMME_COUNT - TEST_CHUNK_SIZE,
                countRows("SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = ?", TARGET_SOURCE_ID),
            )
            assertEquals(1, countRows("SELECT COUNT(*) FROM livetv_sources WHERE sourceId = ?", TARGET_SOURCE_ID))
            assertEquals(2, countRows("SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = ?", OTHER_SOURCE_ID))

            deleter.deleteSource(TARGET_SOURCE_ID)

            assertTargetRowsGone()
            assertEquals(2, countRows("SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = ?", OTHER_SOURCE_ID))
            assertEquals(1, countRows("SELECT COUNT(*) FROM livetv_sources WHERE sourceId = ?", OTHER_SOURCE_ID))
            assertCounterRowIntact()
        }

    @Test
    fun deleteSourceRefusesGatewayCounterAndBlankIds() =
        runBlocking {
            val deleter = SourceCascadeDeleter(database, chunkSize = TEST_CHUNK_SIZE)

            assertTrue(captureFailure { deleter.deleteSource(GATEWAY_SOURCE_ID) } is IllegalArgumentException)
            assertTrue(captureFailure { deleter.deleteSource(COUNTER_SOURCE_ID) } is IllegalArgumentException)
            assertTrue(captureFailure { deleter.deleteSource("") } is IllegalArgumentException)

            assertEquals(1, countRows("SELECT COUNT(*) FROM livetv_sources WHERE sourceId = ?", GATEWAY_SOURCE_ID))
            assertEquals(1, countRows("SELECT COUNT(*) FROM livetv_channels WHERE scope = ?", "gateway"))
            assertEquals(1, countRows("SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = ?", GATEWAY_SOURCE_ID))
            assertCounterRowIntact()
        }

    @Test
    fun deleteSourceRemovesGroupOverridesOfTargetScopeOnly() =
        runBlocking {
            exec(
                "INSERT INTO livetv_group_overrides (scope, groupId, position, displayName, missedRefreshes) " +
                    "VALUES (?, 2, 1, 'Sports', 0)",
                TARGET_SCOPE,
            )
            exec(
                "INSERT INTO livetv_group_overrides (scope, groupId, position, displayName, missedRefreshes) " +
                    "VALUES (?, -3, 2, 'Merged', 1)",
                TARGET_SCOPE,
            )
            val deleter = SourceCascadeDeleter(database, chunkSize = TEST_CHUNK_SIZE)

            deleter.deleteSource(TARGET_SOURCE_ID)

            assertEquals(0, countRows("SELECT COUNT(*) FROM livetv_group_overrides WHERE scope = ?", TARGET_SCOPE))
            assertEquals(1, countRows("SELECT COUNT(*) FROM livetv_group_overrides WHERE scope = ?", OTHER_SCOPE))
            assertEquals(1, countRows("SELECT COUNT(*) FROM livetv_group_overrides WHERE scope = ?", GATEWAY_SCOPE))
        }

    private fun assertTargetRowsGone() {
        assertCounts(
            0,
            "SELECT COUNT(*) FROM livetv_sources WHERE sourceId = ?" to TARGET_SOURCE_ID,
            "SELECT COUNT(*) FROM livetv_channels WHERE scope = ?" to "src:$TARGET_SOURCE_ID",
            "SELECT COUNT(*) FROM livetv_groups WHERE scope = ?" to "src:$TARGET_SOURCE_ID",
            "SELECT COUNT(*) FROM livetv_favorites WHERE scope = ?" to "src:$TARGET_SOURCE_ID",
            "SELECT COUNT(*) FROM livetv_group_overrides WHERE scope = ?" to "src:$TARGET_SOURCE_ID",
            "SELECT COUNT(*) FROM livetv_fav_list_items WHERE sourceId = ?" to TARGET_SOURCE_ID,
            "SELECT COUNT(*) FROM livetv_channel_order WHERE scope = ?" to "src:$TARGET_SOURCE_ID",
            "SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = ?" to TARGET_SOURCE_ID,
            "SELECT COUNT(*) FROM livetv_programmes_staging WHERE sourceId = ?" to TARGET_SOURCE_ID,
            "SELECT COUNT(*) FROM livetv_local_ids WHERE sourceId = ?" to TARGET_SOURCE_ID,
        )
    }

    /** Asserts every `(sql, arg)` count query returns [expected]; values are bound, never concatenated. */
    private fun assertCounts(
        expected: Int,
        vararg queries: Pair<String, String>,
    ) {
        queries.forEach { (sql, arg) -> assertEquals(expected, countRows(sql, arg)) }
    }

    private fun assertCounterRowIntact() {
        database.openHelper.readableDatabase
            .query(
                "SELECT localId FROM livetv_local_ids WHERE sourceId = ? AND externalId = ''",
                arrayOf(COUNTER_SOURCE_ID),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(COUNTER_LOCAL_ID, cursor.getInt(0))
            }
    }

    private fun countRows(
        sql: String,
        arg: String,
    ): Int =
        database.openHelper.readableDatabase
            .query(sql, arrayOf(arg))
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }

    private suspend fun captureFailure(block: suspend () -> Unit): Throwable? =
        try {
            block()
            null
        } catch (failure: Throwable) {
            failure
        }

    private fun seed() {
        listOf(GATEWAY_SOURCE_ID, TARGET_SOURCE_ID, OTHER_SOURCE_ID).forEach { sourceId ->
            exec(
                "INSERT INTO livetv_sources " +
                    "(sourceId, kind, label, enabled, headersJson, hideAdultGroups, adultKeywordsJson, " +
                    "epgMatchedCount, channelCount, createdAtMs) VALUES (?, ?, ?, 1, '{}', 0, '[]', 0, 0, 0)",
                sourceId,
                "M3U",
                "Source $sourceId",
            )
        }

        seedScope(GATEWAY_SCOPE, channelCount = 1, channelPrefix = "gw")
        seedScope(TARGET_SCOPE, channelCount = TARGET_CHANNEL_COUNT, channelPrefix = "a")
        seedScope(OTHER_SCOPE, channelCount = 1, channelPrefix = "b")

        repeat(TARGET_PROGRAMME_COUNT) { index ->
            seedProgramme("livetv_programmes", TARGET_SOURCE_ID, "chan-a$index", index)
        }
        repeat(2) { index ->
            seedProgramme("livetv_programmes", OTHER_SOURCE_ID, "chan-b$index", index)
        }
        seedProgramme("livetv_programmes", GATEWAY_SOURCE_ID, "chan-gw0", 0)

        repeat(TARGET_STAGING_COUNT) { index ->
            seedProgramme("livetv_programmes_staging", TARGET_SOURCE_ID, "chan-a$index", index)
        }
        seedProgramme("livetv_programmes_staging", OTHER_SOURCE_ID, "chan-b0", 0)

        exec(
            "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES (?, ?, ?)",
            TARGET_SOURCE_ID,
            "ext-a1",
            -101,
        )
        exec(
            "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES (?, ?, ?)",
            TARGET_SOURCE_ID,
            "ext-a2",
            -102,
        )
        exec(
            "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES (?, ?, ?)",
            OTHER_SOURCE_ID,
            "ext-b1",
            -201,
        )
        exec(
            "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES (?, ?, ?)",
            COUNTER_SOURCE_ID,
            "",
            COUNTER_LOCAL_ID,
        )
        exec(
            "INSERT INTO livetv_fav_lists (id, name, kind, position, createdAtMs) VALUES (?, ?, ?, 0, 0)",
            1L,
            "Extra Favorites",
            "FAVORITES",
        )
        exec(
            "INSERT INTO livetv_fav_list_items (listId, sourceId, channelKey, position) VALUES (?, ?, ?, 0)",
            1L,
            TARGET_SOURCE_ID,
            "ext-a1",
        )
        exec(
            "INSERT INTO livetv_fav_list_items (listId, sourceId, channelKey, position) VALUES (?, ?, ?, 0)",
            1L,
            OTHER_SOURCE_ID,
            "ext-b1",
        )
    }

    private fun seedScope(
        scope: String,
        channelCount: Int,
        channelPrefix: String,
    ) {
        repeat(channelCount) { index ->
            exec(
                "INSERT INTO livetv_channels (scope, channelId, sortIndex, name, groupId) " +
                    "VALUES (?, ?, ?, ?, 1)",
                scope,
                "chan-$channelPrefix$index",
                index,
                "Channel $channelPrefix$index",
            )
        }
        exec(
            "INSERT INTO livetv_groups (scope, groupId, sortIndex, name) VALUES (?, 1, 0, 'News')",
            scope,
        )
        exec(
            "INSERT INTO livetv_favorites (scope, channelId, position) VALUES (?, ?, 0)",
            scope,
            "chan-${channelPrefix}0",
        )
        exec(
            "INSERT INTO livetv_channel_order (scope, channelId, position) VALUES (?, ?, 0)",
            scope,
            "chan-${channelPrefix}0",
        )
        exec(
            "INSERT INTO livetv_group_overrides (scope, groupId, position, displayName, missedRefreshes) " +
                "VALUES (?, 1, 0, 'Custom News', 0)",
            scope,
        )
    }

    /** [tableName] is a literal table name from the call sites above (`livetv_programmes[_staging]`). */
    private fun seedProgramme(
        tableName: String,
        sourceId: String,
        channelExternalId: String,
        index: Int,
    ) {
        exec(
            "INSERT INTO $tableName " +
                "(sourceId, channelExternalId, startUtcMs, endUtcMs, title, categoryText) " +
                "VALUES (?, ?, ?, ?, ?, '')",
            sourceId,
            channelExternalId,
            BASE_START_MS + index * HOUR_MS,
            BASE_START_MS + (index + 1) * HOUR_MS,
            "Programme $index",
        )
    }

    private fun exec(
        sql: String,
        vararg args: Any?,
    ) {
        database.openHelper.writableDatabase.compileStatement(sql).use { statement ->
            args.forEachIndexed { index, arg ->
                when (arg) {
                    null -> statement.bindNull(index + 1)
                    is Long -> statement.bindLong(index + 1, arg)
                    is Int -> statement.bindLong(index + 1, arg.toLong())
                    is String -> statement.bindString(index + 1, arg)
                    else -> statement.bindString(index + 1, arg.toString())
                }
            }
            statement.executeInsert()
        }
    }

    private companion object {
        const val GATEWAY_SOURCE_ID: String = "gateway"
        const val TARGET_SOURCE_ID: String = "src-a"
        const val OTHER_SOURCE_ID: String = "src-b"
        const val COUNTER_SOURCE_ID: String = "__counter"
        const val COUNTER_LOCAL_ID: Int = -7

        const val GATEWAY_SCOPE: String = "gateway"
        const val TARGET_SCOPE: String = "src:src-a"
        const val OTHER_SCOPE: String = "src:src-b"

        const val TEST_CHUNK_SIZE: Int = 2
        const val TARGET_PROGRAMME_COUNT: Int = 5
        const val TARGET_STAGING_COUNT: Int = 3
        const val TARGET_CHANNEL_COUNT: Int = 3

        /** 5 programmes + 3 staging + 3 channels + 1 group + 1 favorite + 1 group override + 1 fav list item + 1 order + 2 local ids + 1 source. */
        const val TARGET_TOTAL_ROWS: Int = 19

        const val BASE_START_MS: Long = 1_700_000_000_000L
        const val HOUR_MS: Long = 60L * 60L * 1000L
    }
}
