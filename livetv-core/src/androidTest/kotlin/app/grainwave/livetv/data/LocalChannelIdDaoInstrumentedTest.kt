// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Row 51: the `__counter` sentinel row shares the newest channel's `localId`, so
 * [LocalChannelIdDao.findByLocalId] / [LocalChannelIdDao.findByLocalIds] must exclude it;
 * otherwise the newest channel of every import can resolve to the sentinel and be rejected
 * as not found. Proven against a real in-memory Room database (the SQL is the proof, so
 * this lives beside [ProgrammeDaoInstrumentedTest] / [LiveTvMigrationInstrumentedTest]).
 */
@RunWith(AndroidJUnit4::class)
class LocalChannelIdDaoInstrumentedTest {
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
    fun findByLocalIdAndFindByLocalIdsNeverReturnCounterSentinel() = runBlocking {
        val dao = database.localChannelIdDao()
        dao.insertAll(
            listOf(
                LiveLocalIdEntity(sourceId = "__counter", externalId = "", localId = -3),
                LiveLocalIdEntity(sourceId = SOURCE_ID, externalId = "ext-1", localId = -1),
                LiveLocalIdEntity(sourceId = SOURCE_ID, externalId = "ext-2", localId = -2),
                LiveLocalIdEntity(sourceId = SOURCE_ID, externalId = "ext-3", localId = -3),
            ),
        )

        // The sentinel is still present and unchanged; lookups just never return it.
        assertEquals(-3, dao.getCounterRow()?.localId)

        val bySingleId = dao.findByLocalId(-3)
        assertNotNull(bySingleId)
        assertEquals(SOURCE_ID, bySingleId?.sourceId)
        assertEquals("ext-3", bySingleId?.externalId)
        assertEquals(-3, bySingleId?.localId)

        val byIds = dao.findByLocalIds(listOf(-3, -2))
        assertEquals(2, byIds.size)
        assertTrue(byIds.all { it.sourceId == SOURCE_ID })
        assertEquals(setOf(-3, -2), byIds.map { it.localId }.toSet())
        assertEquals(setOf("ext-3", "ext-2"), byIds.map { it.externalId }.toSet())
    }

    private companion object {
        const val SOURCE_ID: String = "m3u-0123456789ab"
    }
}
