// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.shouldRefreshOnForeground
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local channel ids (todo 2b): stable across re-imports, drawn from one global counter,
 * never reused after a source's rows are deleted, never `-1`/`0`/positive; plus the
 * 12-hour foreground-refresh boundary and the active-source preferences.
 *
 * The fake DAO is seeded exactly as the v2 migration seeds the real table, counter row
 * included, and [deleteForSource] only ever removes the named source's own rows.
 */
class LocalChannelIdTest {
    @Test
    fun `allocation is stable across a re-import of the same external ids`() = runTest {
        val dao = FakeLocalChannelIdDao()
        val allocator = LocalChannelIdAllocator(dao)
        val sourceId = SourceId("src-a")

        val first = allocator.allocate(sourceId, listOf("a1", "a2"))
        val second = allocator.allocate(sourceId, listOf("a1", "a2"))

        assertEquals(mapOf("a1" to -2, "a2" to -3), first)
        assertEquals(first, second)
        assertEquals(-3, dao.getCounterRow()?.localId)
    }

    @Test
    fun `ids come from one global counter shared across sources`() = runTest {
        val dao = FakeLocalChannelIdDao()
        var transactionRuns = 0
        val allocator = LocalChannelIdAllocator(
            dao,
            object : LocalIdTransactionRunner {
                override suspend fun <T> runInTransaction(block: suspend () -> T): T {
                    transactionRuns++
                    return block()
                }
            },
        )

        val fromA = allocator.allocate(SourceId("src-a"), listOf("a1"))
        val fromB = allocator.allocate(SourceId("src-b"), listOf("b1"))

        assertEquals(-2, fromA.getValue("a1"))
        assertEquals(-3, fromB.getValue("b1"))
        assertEquals(2, transactionRuns)
    }

    @Test
    fun `ids allocated for two sources are disjoint`() = runTest {
        val allocator = LocalChannelIdAllocator(FakeLocalChannelIdDao())

        val fromA = allocator.allocate(SourceId("src-a"), listOf("a1", "a2"))
        val fromB = allocator.allocate(SourceId("src-b"), listOf("b1", "b2"))

        assertTrue(fromA.values.intersect(fromB.values).isEmpty())
    }

    @Test
    fun `a deleted source's ids are never reused by a third source`() = runTest {
        val dao = FakeLocalChannelIdDao()
        val allocator = LocalChannelIdAllocator(dao)

        val fromA = allocator.allocate(SourceId("src-a"), listOf("a1", "a2"))
        val fromB = allocator.allocate(SourceId("src-b"), listOf("b1"))
        val retiredIds = fromA.values + fromB.values
        dao.deleteForSource("src-b")

        val fromC = allocator.allocate(SourceId("src-c"), listOf("c1"))

        assertEquals(-5, fromC.getValue("c1"))
        assertFalse(fromC.getValue("c1") in retiredIds)
        assertEquals(-5, dao.getCounterRow()?.localId)
    }

    @Test
    fun `ids start at -2 and never produce -1, 0 or a positive`() = runTest {
        val allocator = LocalChannelIdAllocator(FakeLocalChannelIdDao())

        val first = allocator.allocate(SourceId("src-a"), listOf("a1"))
        assertEquals(-2, first.getValue("a1"))

        val later = allocator.allocate(SourceId("src-a"), listOf("a2", "a3")) +
            allocator.allocate(SourceId("src-b"), listOf("b1", "b2", "b3"))
        val allIds = first.values + later.values
        assertTrue(allIds.all { it <= -2 })
        assertFalse(-1 in allIds)
        assertFalse(0 in allIds)
        assertTrue(allIds.none { it > 0 })
    }

    @Test
    fun `re-importing without a removed channel does not renumber the survivors`() = runTest {
        val allocator = LocalChannelIdAllocator(FakeLocalChannelIdDao())
        val sourceId = SourceId("src-a")

        val first = allocator.allocate(sourceId, listOf("a1", "a2", "a3"))
        val reimported = allocator.allocate(sourceId, listOf("a1", "a3"))

        assertEquals(first.getValue("a1"), reimported.getValue("a1"))
        assertEquals(first.getValue("a3"), reimported.getValue("a3"))
        assertEquals(setOf("a1", "a3"), reimported.keys)

        val withNewChannel = allocator.allocate(sourceId, listOf("a1", "a3", "a4"))
        assertEquals(first.getValue("a1"), withNewChannel.getValue("a1"))
        assertEquals(first.getValue("a3"), withNewChannel.getValue("a3"))
        assertFalse(withNewChannel.getValue("a4") == first.getValue("a2"))
        assertEquals(-5, withNewChannel.getValue("a4"))
    }

    @Test
    fun `foreground refresh is due only strictly after twelve hours`() {
        val twelveHoursMs = 12L * 60L * 60L * 1000L
        val lastRefreshMs = 1_700_000_000_000L

        assertTrue(shouldRefreshOnForeground(null, lastRefreshMs))
        assertFalse(shouldRefreshOnForeground(lastRefreshMs, lastRefreshMs + twelveHoursMs - 1L))
        assertFalse(shouldRefreshOnForeground(lastRefreshMs, lastRefreshMs + twelveHoursMs))
        assertTrue(shouldRefreshOnForeground(lastRefreshMs, lastRefreshMs + twelveHoursMs + 1L))
    }

    @Test
    fun `source preferences default to gateway and unseen, and round trip through the store`() =
        runTest {
            val store = InMemoryPreferencesDataStore()
            val preferences = LiveTvPreferences(store)

            val defaults = preferences.state.first()
            assertEquals("gateway", defaults.activeSourceId)
            assertFalse(defaults.hasSeenSourceNotice)
            assertEquals("gateway", preferences.activeSourceId.first())
            assertFalse(preferences.hasSeenSourceNotice.first())

            preferences.setActiveSourceId("src-a")
            preferences.setHasSeenSourceNotice(true)

            val written = preferences.state.first { state ->
                state.activeSourceId == "src-a" && state.hasSeenSourceNotice
            }
            assertEquals("src-a", written.activeSourceId)
            assertTrue(written.hasSeenSourceNotice)
            assertEquals("src-a", preferences.activeSourceId.first { it == "src-a" })
            assertTrue(preferences.hasSeenSourceNotice.first { it })

            // A second wrapper over the same store reads the same values: nothing is kept in memory.
            val reopened = LiveTvPreferences(store).state.first()
            assertEquals("src-a", reopened.activeSourceId)
            assertTrue(reopened.hasSeenSourceNotice)
        }

    /**
     * In-memory [LocalChannelIdDao] seeded exactly as the v2 migration seeds the real table:
     * the `("__counter", "")` row at `-1` is present from the start.
     */
    private class FakeLocalChannelIdDao : LocalChannelIdDao {
        private val rows: MutableMap<Pair<String, String>, LiveLocalIdEntity> = mutableMapOf()

        init {
            rows[COUNTER_SOURCE_ID to COUNTER_EXTERNAL_ID] = LiveLocalIdEntity(
                sourceId = COUNTER_SOURCE_ID,
                externalId = COUNTER_EXTERNAL_ID,
                localId = COUNTER_SEED,
            )
        }

        override suspend fun minLocalIdAcrossAllSources(): Int? =
            rows.values.minOfOrNull { it.localId }

        override suspend fun getCounterRow(): LiveLocalIdEntity? =
            rows[COUNTER_SOURCE_ID to COUNTER_EXTERNAL_ID]

        override suspend fun updateCounter(localId: Int) {
            val key: Pair<String, String> = COUNTER_SOURCE_ID to COUNTER_EXTERNAL_ID
            rows[key]?.let { rows[key] = it.copy(localId = localId) }
        }

        override suspend fun find(sourceId: String, externalId: String): LiveLocalIdEntity? =
            rows[sourceId to externalId]

        override suspend fun findByExternalIds(
            sourceId: String,
            externalIds: List<String>,
        ): List<LiveLocalIdEntity> =
            externalIds.mapNotNull { externalId -> rows[sourceId to externalId] }

        override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? =
            rows.values.firstOrNull { it.localId == localId && it.sourceId != COUNTER_SOURCE_ID }

        override suspend fun findByLocalIds(localIds: List<Int>): List<LiveLocalIdEntity> {
            val wanted = localIds.toSet()
            return rows.values.filter { it.localId in wanted && it.sourceId != COUNTER_SOURCE_ID }
        }

        override suspend fun insert(row: LiveLocalIdEntity) {
            rows[row.sourceId to row.externalId] = row
        }

        override suspend fun insertAll(newRows: List<LiveLocalIdEntity>) {
            newRows.forEach { row -> rows[row.sourceId to row.externalId] = row }
        }

        override suspend fun deleteForSource(sourceId: String) {
            val removedKeys = rows.keys.filter { it.first == sourceId }
            removedKeys.forEach { key -> rows.remove(key) }
        }

        private companion object {
            const val COUNTER_SOURCE_ID: String = "__counter"
            const val COUNTER_EXTERNAL_ID: String = ""
            const val COUNTER_SEED: Int = -1
        }
    }
}
