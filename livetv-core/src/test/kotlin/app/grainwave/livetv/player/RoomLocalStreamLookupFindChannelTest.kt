// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import androidx.room.InvalidationTracker
import app.grainwave.livetv.data.HiddenDao
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveCacheMeta
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveChannelOrderEntity
import app.grainwave.livetv.data.LiveFavoriteEntity
import app.grainwave.livetv.data.LiveGroupChannelCount
import app.grainwave.livetv.data.LiveGroupEntity
import app.grainwave.livetv.data.LiveSourceEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.data.ProgrammeDao
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tune path must not load the whole catalog to find one channel:
 * [RoomLocalStreamLookup.findChannel] delegates to the point query
 * [LiveCacheDao.getChannel] (the `(scope, channelId)` primary key), never to
 * [LiveCacheDao.getChannels]. The recording fake DAO proves the delegation:
 * `getChannels` fails the test if it is ever called.
 */
class RoomLocalStreamLookupFindChannelTest {

    @Test
    fun findChannelUsesPointQueryAndNeverLoadsWholeCatalog() =
        runTest {
            val entity =
                LiveChannelEntity(
                    scope = SCOPE,
                    channelId = "-42",
                    sortIndex = 7,
                    number = 12.0,
                    name = "Point Channel",
                    tvgId = null,
                    groupId = 3,
                    logoUrl = null,
                    externalId = "ext-42",
                    streamRef = "https://stream.example.invalid/42.m3u8",
                )
            val dao = RecordingLiveCacheDao(entity)
            val lookup =
                RoomLocalStreamLookup(
                    database = FakeLiveTvDatabase(dao),
                    preferences = LiveTvPreferences(InMemoryPreferencesDataStore()),
                )

            assertEquals(entity, lookup.findChannel(SCOPE, "-42"))
            assertNull(lookup.findChannel(SCOPE, "-99"))
            assertNull(lookup.findChannel("src:other-scope", "-42"))

            assertEquals(3, dao.getChannelCalls)
            assertEquals(0, dao.getChannelsCalls)
        }

    private companion object {
        const val SCOPE: String = "src:point-test"
    }

    /** Only [LiveCacheDao.getChannel] is real here; every other read fails if reached. */
    private class RecordingLiveCacheDao(
        private val entity: LiveChannelEntity,
    ) : LiveCacheDao {
        var getChannelCalls: Int = 0
            private set

        var getChannelsCalls: Int = 0
            private set

        override suspend fun getChannel(
            scope: String,
            channelId: String,
        ): LiveChannelEntity? {
            getChannelCalls++
            return entity.takeIf { it.scope == scope && it.channelId == channelId }
        }

        override suspend fun getChannels(scope: String): List<LiveChannelEntity> {
            getChannelsCalls++
            throw AssertionError("findChannel must not load the whole catalog via getChannels")
        }

        override fun observeMeta(scope: String): Flow<LiveCacheMeta?> = error("unused")
        override fun observeGroups(scope: String): Flow<List<LiveGroupEntity>> = error("unused")
        override fun observeChannels(scope: String): Flow<List<LiveChannelEntity>> = error("unused")
        override fun observeFavorites(scope: String): Flow<List<LiveFavoriteEntity>> = error("unused")
        override fun observeChannelOrder(scope: String): Flow<List<LiveChannelOrderEntity>> = error("unused")
        override suspend fun getMeta(scope: String): LiveCacheMeta? = error("unused")
        override suspend fun getGroups(scope: String): List<LiveGroupEntity> = error("unused")
        override suspend fun getFavorites(scope: String): List<LiveFavoriteEntity> = error("unused")
        override suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity> = error("unused")
        override suspend fun upsertMeta(meta: LiveCacheMeta): Unit = error("unused")
        override suspend fun insertGroups(groups: List<LiveGroupEntity>): Unit = error("unused")
        override suspend fun insertChannels(channels: List<LiveChannelEntity>): Unit = error("unused")
        override suspend fun insertFavorites(favorites: List<LiveFavoriteEntity>): Unit = error("unused")
        override suspend fun insertChannelOrder(order: List<LiveChannelOrderEntity>): Unit = error("unused")
        override suspend fun deleteGroups(scope: String): Unit = error("unused")
        override suspend fun deleteChannels(scope: String): Unit = error("unused")
        override suspend fun deleteFavorites(scope: String): Unit = error("unused")
        override suspend fun deleteChannelOrder(scope: String): Unit = error("unused")
        override suspend fun updateFavoritesEtag(
            scope: String,
            etag: String?,
        ): Unit = error("unused")

        override suspend fun updateChannelOrderEtag(
            scope: String,
            etag: String?,
        ): Unit = error("unused")

        override fun observeHasEnabledLocalSource(): Flow<Boolean> = error("unused")
        override fun observeLocalSourceIds(): Flow<List<String>> = error("unused")
        override suspend fun getSource(sourceId: String): LiveSourceEntity? = error("unused")
        override suspend fun getNumberedFirstChannels(
            scope: String,
            limit: Int,
        ): List<LiveChannelEntity> = error("unused")

        override suspend fun getUnnumberedFirstChannels(
            scope: String,
            limit: Int,
        ): List<LiveChannelEntity> = error("unused")

        override suspend fun getChannelsByIds(
            scope: String,
            channelIds: List<String>,
        ): List<LiveChannelEntity> = error("unused")

        override suspend fun getGroupChannelCounts(scope: String): List<LiveGroupChannelCount> = error("unused")
        override suspend fun getChannelCount(scope: String): Int = error("unused")
    }

    /** Never touched beyond [liveCacheDao]; mirrors `RoomLocalStreamLookupColdStartTest`. */
    private class FakeLiveTvDatabase(
        private val dao: LiveCacheDao,
    ) : LiveTvDatabase() {
        override fun liveCacheDao(): LiveCacheDao = dao

        override fun programmeDao(): ProgrammeDao = error("unused in this test")

        override fun localChannelIdDao(): LocalChannelIdDao = error("unused in this test")

        override fun hiddenDao(): HiddenDao = error("unused in this test")
        override fun favoriteListsDao(): app.grainwave.livetv.data.FavoriteListsDao = error("unused in this test")
        override fun groupOverrideDao(): app.grainwave.livetv.data.GroupOverrideDao = error("unused in this test")

        override fun createInvalidationTracker(): InvalidationTracker = error("unused in this test")

        override fun clearAllTables() = Unit
    }
}
