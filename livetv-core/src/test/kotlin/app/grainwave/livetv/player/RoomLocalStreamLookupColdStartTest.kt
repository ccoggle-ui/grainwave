// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.player

import androidx.room.InvalidationTracker
import app.grainwave.livetv.data.HiddenDao
import app.grainwave.livetv.data.LiveCacheDao
import app.grainwave.livetv.data.LiveChannelEntity
import app.grainwave.livetv.data.LiveLocalIdEntity
import app.grainwave.livetv.data.LiveTvDatabase
import app.grainwave.livetv.data.LocalChannelIdDao
import app.grainwave.livetv.data.ProgrammeDao
import app.grainwave.livetv.discovery.LiveTvPreferences
import app.grainwave.livetv.source.SourceConfig
import app.grainwave.livetv.source.SourceId
import app.grainwave.livetv.source.SourceKind
import app.grainwave.livetv.testing.InMemoryPreferencesDataStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val COLD_SOURCE_ID: String = "src-cold"
private const val COLD_STREAM_REF: String = "https://stream.example/cold.m3u8"

/**
 * Row 48 regression: on a cold-started TV nobody has collected
 * [LiveTvPreferences.state] yet, so the [LiveTvPreferences.current] snapshot
 * still holds the default `"gateway"`. The playback path is suspending, so
 * [RoomLocalStreamLookup.activeSourceId] must read the persisted value from
 * the flow; reading the snapshot made every negative local id reject with
 * `local_channel_not_found` (`NOT_FOUND` on device) no matter what the DB held.
 *
 * [ColdLookup] delegates `activeSourceId()` to a real [RoomLocalStreamLookup]
 * (the production code under test) and replaces only its Room-bound methods
 * in memory: those need Android SQLite (`openHelper` raw SQL), which a JVM
 * unit test does not have. [UnusedLiveTvDatabase] exists only so the real
 * lookup can be constructed; its DAOs are never touched.
 */
class RoomLocalStreamLookupColdStartTest {

    @Test
    fun `negative local id issues a stream when preferences are cold with a persisted local active source`() =
        runTest {
            val store = InMemoryPreferencesDataStore()
            // Persist a local active source, then throw the instance away: the
            // next instance is the cold start, and nothing collects its state.
            LiveTvPreferences(store).setActiveSourceId(COLD_SOURCE_ID)
            val coldPreferences = LiveTvPreferences(store)

            // Precondition: the snapshot really is still the untouched default.
            assertEquals("gateway", coldPreferences.current.activeSourceId)
            assertNull(coldPreferences.currentActiveSourceIdIfLoaded)

            val gateway = FakeGateway()
            val delay = RecordingDelay()
            val composite =
                CompositeLiveStreamSource(
                    gateway = gateway,
                    lookup = ColdLookup(coldPreferences),
                    credentialVault = null,
                    delay = delay,
                    logger = { _ -> },
                )

            val issue = composite.issue(-4)

            val issued = issue as LiveStreamIssue.Issued
            assertEquals(COLD_STREAM_REF, issued.url)
            assertTrue(gateway.requested.isEmpty())
            assertTrue(delay.recorded.isEmpty())
        }

    private class FakeGateway : LiveStreamSource {
        val requested = mutableListOf<Int>()

        override suspend fun issue(channelId: Int): LiveStreamIssue {
            requested += channelId
            return LiveStreamIssue.TransportFailed
        }
    }

    private class RecordingDelay : LiveDelay {
        val recorded = mutableListOf<Long>()

        override suspend fun await(ms: Long) {
            recorded += ms
        }
    }

    /** Delegates the active source to production [RoomLocalStreamLookup]; DB reads stay in memory. */
    private class ColdLookup(
        preferences: LiveTvPreferences,
    ) : LocalStreamLookup {
        private val room = RoomLocalStreamLookup(UnusedLiveTvDatabase(), preferences)

        private val mapping =
            LiveLocalIdEntity(sourceId = COLD_SOURCE_ID, externalId = "ext-cold", localId = -4)

        private val channel =
            LiveChannelEntity(
                scope = "src:$COLD_SOURCE_ID",
                channelId = "-4",
                sortIndex = 0,
                number = null,
                name = "Cold One",
                tvgId = null,
                groupId = 1,
                logoUrl = null,
                externalId = "ext-cold",
                streamRef = COLD_STREAM_REF,
            )

        private val config =
            SourceConfig(
                id = SourceId(COLD_SOURCE_ID),
                kind = SourceKind.M3U,
                label = "Cold source",
                playlistUrl = "https://example.com/list.m3u",
                epgUrl = null,
                credentialRef = null,
                enabled = true,
                headers = emptyMap(),
                hideAdultGroups = false,
                lastRefreshMs = null,
                channelCount = 1,
                createdAtMs = 0L,
            )

        override suspend fun activeSourceId(): String = room.activeSourceId()

        override suspend fun findByLocalId(localId: Int): LiveLocalIdEntity? =
            mapping.takeIf { it.localId == localId }

        override suspend fun findChannel(
            scope: String,
            channelId: String,
        ): LiveChannelEntity? =
            channel.takeIf { it.scope == scope && it.channelId == channelId }

        override suspend fun findSourceConfig(sourceId: String): SourceConfig? =
            config.takeIf { it.id.value == sourceId }
    }

    /** Never touched: [ColdLookup] replaces every Room-bound lookup method in memory. */
    private class UnusedLiveTvDatabase : LiveTvDatabase() {
        override fun liveCacheDao(): LiveCacheDao = error("unused in this test")

        override fun programmeDao(): ProgrammeDao = error("unused in this test")

        override fun localChannelIdDao(): LocalChannelIdDao = error("unused in this test")

        override fun hiddenDao(): HiddenDao = error("unused in this test")
        override fun favoriteListsDao(): app.grainwave.livetv.data.FavoriteListsDao = error("unused in this test")
        override fun groupOverrideDao(): app.grainwave.livetv.data.GroupOverrideDao = error("unused in this test")

        override fun createInvalidationTracker(): InvalidationTracker = error("unused in this test")

        override fun clearAllTables() = Unit
    }
}
