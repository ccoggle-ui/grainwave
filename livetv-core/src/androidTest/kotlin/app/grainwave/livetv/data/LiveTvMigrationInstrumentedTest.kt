// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.grainwave.livetv.source.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented v1 -> v2 migration (todo 8b, write-only here; owner hardware run in todo 31).
 *
 * Creates the v1 database from the exported `schemas/.../1.json`, inserts a gateway
 * channel and favorite by raw SQL under the gateway scope (the opaque session scope
 * [LiveCacheDao] filters on; [SourceId.GATEWAY] is the gateway source id), migrates to
 * v2 with [LiveTvDatabase.MIGRATION_1_2], and asserts the pre-existing rows survive
 * byte-identical with the new columns defaulted and the `__counter` row seeded.
 *
 * The v2 -> v3 step creates the v2 database from `schemas/.../2.json`, seeds a removed
 * Xtream source (kind `XTREAM`) with rows in every scoped/sourceId-keyed table plus M3U
 * and gateway survivors and the `__counter` sentinel, migrates with
 * [LiveTvDatabase.MIGRATION_2_3], and asserts both `livetv_channels` indices exist, every
 * Xtream row is gone, and the M3U rows, the gateway channel and `__counter` survive. That
 * test still migrates only to v3 (its schema is `3.json`, untouched by v4).
 *
 * The v3 -> v4 step creates the v3 database from `schemas/.../3.json`, seeds a programme
 * and a staging row plus the `__counter` sentinel, migrates with
 * [LiveTvDatabase.MIGRATION_3_4], and asserts the rows survive, the redundant
 * `(sourceId, channelExternalId, startUtcMs)` indices are gone from both programme tables,
 * and the `(sourceId, endUtcMs, startUtcMs)` indices remain.
 *
 * The v4 -> v5 step creates the v4 database from `schemas/.../4.json`, seeds a programme
 * and a staging row plus the `__counter` sentinel (`('__counter', '', -3)`), migrates with
 * [LiveTvDatabase.MIGRATION_4_5], and asserts the rows survive (including the seeded
 * `('__counter', '', -3)` row in `livetv_local_ids`), the `(sourceId, endUtcMs, startUtcMs)`
 * index is gone from `livetv_programmes_staging` only, and it remains on `livetv_programmes`.
 *
 * The v5 -> v6 step creates the v5 database from `schemas/.../5.json`, seeds a `livetv_sources`
 * row, migrates with [LiveTvDatabase.MIGRATION_5_6], and asserts `epgOffsetMinutes` defaults to `0`
 * and `livetv_hidden` accepts an insert.
 *
 * The v6 -> v7 step creates the v6 database from `schemas/.../6.json`, seeds a `livetv_programmes`
 * row, migrates with [LiveTvDatabase.MIGRATION_6_7], and asserts the row survives with the four
 * new flag columns (`isLive`, `isNew`, `isPremiere`, `isRepeat`) defaulted to `0` and
 * `livetv_programmes_staging` has those columns too.
 *
 * The v7 -> v8 step creates the v7 database from `schemas/.../7.json`, seeds a built-in
 * `livetv_favorites` row, migrates with [LiveTvDatabase.MIGRATION_7_8], and asserts the built-in
 * favorite survives, both new tables (`livetv_fav_lists`, `livetv_fav_list_items`) accept inserts,
 * and deleting a parent list cascades to its child item rows.
 */
@RunWith(AndroidJUnit4::class)
class LiveTvMigrationInstrumentedTest {
    @get:Rule
    val migrationHelper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            LiveTvDatabase::class.java,
        )

    @Test
    fun migration1To2PreservesGatewayChannelAndFavorite() {
        val gatewayScope = SourceId.GATEWAY.value
        migrationHelper.createDatabase(DATABASE_NAME, 1).use { database ->
            database.execSQL(
                "INSERT INTO livetv_channels " +
                    "(scope, channelId, sortIndex, number, name, tvgId, groupId, logoUrl) VALUES " +
                    "('$gatewayScope', '42', 0, 7.0, 'Gateway Channel', 'gw42', 3, " +
                    "'http://example.invalid/logo.png')",
            )
            database.execSQL(
                "INSERT INTO livetv_favorites (scope, channelId, position) VALUES " +
                    "('$gatewayScope', '42', 0)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            DATABASE_NAME,
            2,
            true,
            LiveTvDatabase.MIGRATION_1_2,
        ).use { database ->
            database.query(
                "SELECT scope, channelId, sortIndex, number, name, tvgId, groupId, logoUrl, " +
                    "externalId, streamRef FROM livetv_channels",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(gatewayScope, cursor.getString(0))
                assertEquals("42", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
                assertEquals(7.0, cursor.getDouble(3), 0.0)
                assertEquals("Gateway Channel", cursor.getString(4))
                assertEquals("gw42", cursor.getString(5))
                assertEquals(3, cursor.getInt(6))
                assertEquals("http://example.invalid/logo.png", cursor.getString(7))
                assertEquals("", cursor.getString(8))
                assertTrue(cursor.isNull(9))
                assertFalse(cursor.moveToNext())
            }
            database.query(
                "SELECT scope, channelId, position FROM livetv_favorites",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(gatewayScope, cursor.getString(0))
                assertEquals("42", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
                assertFalse(cursor.moveToNext())
            }
            database.query(
                "SELECT sourceId, externalId, localId FROM livetv_local_ids " +
                    "WHERE sourceId = '__counter'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("__counter", cursor.getString(0))
                assertEquals("", cursor.getString(1))
                assertEquals(-1, cursor.getInt(2))
                assertFalse(cursor.moveToNext())
            }
        }
    }

    @Test
    fun migration2To3CreatesIndicesAndDeletesOnlyXtreamLeftovers() {
        val xtreamScope = "src:$XTREAM_SOURCE_ID"
        val m3uScope = "src:$M3U_SOURCE_ID"
        val gatewayScope = SourceId.GATEWAY.value
        migrationHelper.createDatabase(MIGRATION_2_TO_3_DATABASE_NAME, 2).use { database ->
            // One source row per kind named column-explicitly (v2 `livetv_sources` NOT NULLs).
            database.execSQL(
                "INSERT INTO livetv_sources (sourceId, kind, label, enabled, headersJson, " +
                    "hideAdultGroups, adultKeywordsJson, epgMatchedCount, channelCount, createdAtMs) VALUES " +
                    "('$XTREAM_SOURCE_ID', 'XTREAM', 'Legacy Xtream', 1, '{}', 0, '[]', 1, 1, 1000)",
            )
            database.execSQL(
                "INSERT INTO livetv_sources (sourceId, kind, label, playlistUrl, enabled, headersJson, " +
                    "hideAdultGroups, adultKeywordsJson, epgMatchedCount, channelCount, createdAtMs) VALUES " +
                    "('$M3U_SOURCE_ID', 'M3U', 'Keep Me', 'https://example.invalid/list.m3u8', 1, '{}', 0, '[]', 1, 1, 2000)",
            )
            // Scoped tables: Xtream rows must vanish, M3U and gateway rows must stay.
            database.execSQL(
                "INSERT INTO livetv_channels (scope, channelId, sortIndex, number, name, groupId, " +
                    "externalId, streamRef) VALUES " +
                    "('$xtreamScope', '-2', 0, 1.0, 'Xtream Channel', 11, 'ext-x', " +
                    "'http://stream.example.invalid/x'), " +
                    "('$m3uScope', '-3', 0, 2.0, 'M3U Channel', 12, 'ext-m', " +
                    "'https://stream.example.invalid/m'), " +
                    "('$gatewayScope', '42', 0, 7.0, 'Gateway Channel', 3, '', NULL)",
            )
            database.execSQL(
                "INSERT INTO livetv_groups (scope, groupId, sortIndex, name) VALUES " +
                    "('$xtreamScope', 11, 0, 'Xtream Group'), ('$m3uScope', 12, 0, 'M3U Group')",
            )
            database.execSQL(
                "INSERT INTO livetv_favorites (scope, channelId, position) VALUES " +
                    "('$xtreamScope', '-2', 0), ('$m3uScope', '-3', 0)",
            )
            database.execSQL(
                "INSERT INTO livetv_channel_order (scope, channelId, position) VALUES " +
                    "('$xtreamScope', '-2', 0), ('$m3uScope', '-3', 0)",
            )
            // sourceId-keyed tables.
            database.execSQL(
                "INSERT INTO livetv_programmes (sourceId, channelExternalId, startUtcMs, endUtcMs, " +
                    "title, categoryText) VALUES " +
                    "('$XTREAM_SOURCE_ID', 'ext-x', 1000, 2000, 'Xtream Programme', ''), " +
                    "('$M3U_SOURCE_ID', 'ext-m', 1000, 2000, 'M3U Programme', '')",
            )
            database.execSQL(
                "INSERT INTO livetv_programmes_staging (sourceId, channelExternalId, startUtcMs, " +
                    "endUtcMs, title, categoryText) VALUES " +
                    "('$XTREAM_SOURCE_ID', 'ext-x', 1000, 2000, 'Staged Xtream', ''), " +
                    "('$M3U_SOURCE_ID', 'ext-m', 1000, 2000, 'Staged M3U', '')",
            )
            // The __counter sentinel shares localId -3 with the newest (M3U) channel, exactly
            // as the allocator leaves it; it must survive even though its localId ties a row.
            database.execSQL(
                "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES " +
                    "('$XTREAM_SOURCE_ID', 'ext-x', -2), ('$M3U_SOURCE_ID', 'ext-m', -3), " +
                    "('__counter', '', -3)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_2_TO_3_DATABASE_NAME,
            3,
            true,
            LiveTvDatabase.MIGRATION_2_3,
        ).use { database ->
            // Both new indices exist under their exact Room-generated names.
            val indexNames = mutableSetOf<String>()
            database.query(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'livetv_channels'",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    indexNames += cursor.getString(0)
                }
            }
            assertTrue(
                "missing first-page index in $indexNames",
                "index_livetv_channels_scope_number_sortIndex_name" in indexNames,
            )
            assertTrue(
                "missing group index in $indexNames",
                "index_livetv_channels_scope_groupId" in indexNames,
            )

            // Every Xtream leftover is gone.
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_sources WHERE kind = 'XTREAM'"))
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_channels WHERE scope = '$xtreamScope'"))
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_groups WHERE scope = '$xtreamScope'"))
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_favorites WHERE scope = '$xtreamScope'"))
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_channel_order WHERE scope = '$xtreamScope'"))
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = '$XTREAM_SOURCE_ID'"))
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_programmes_staging WHERE sourceId = '$XTREAM_SOURCE_ID'"))
            assertEquals(0, countRows(database, "SELECT COUNT(*) FROM livetv_local_ids WHERE sourceId = '$XTREAM_SOURCE_ID'"))

            // M3U rows, the gateway channel and the __counter sentinel survive untouched.
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_sources WHERE sourceId = '$M3U_SOURCE_ID' AND kind = 'M3U'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_channels WHERE scope = '$m3uScope' AND channelId = '-3'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_channels WHERE scope = '$gatewayScope' AND channelId = '42'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_groups WHERE scope = '$m3uScope'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_favorites WHERE scope = '$m3uScope'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_channel_order WHERE scope = '$m3uScope'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = '$M3U_SOURCE_ID'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_programmes_staging WHERE sourceId = '$M3U_SOURCE_ID'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_local_ids WHERE sourceId = '$M3U_SOURCE_ID'"))
            database.query(
                "SELECT localId FROM livetv_local_ids WHERE sourceId = '__counter' AND externalId = ''",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(-3, cursor.getInt(0))
                assertFalse(cursor.moveToNext())
            }
        }
    }

    @Test
    fun migration3To4DropsRedundantProgrammeIndicesAndKeepsProgrammes() {
        migrationHelper.createDatabase(MIGRATION_3_TO_4_DATABASE_NAME, 3).use { database ->
            database.execSQL(
                "INSERT INTO livetv_programmes (sourceId, channelExternalId, startUtcMs, endUtcMs, " +
                    "title, categoryText) VALUES " +
                    "('$M3U_SOURCE_ID', 'ext-m', 1000, 2000, 'M3U Programme', '')",
            )
            database.execSQL(
                "INSERT INTO livetv_programmes_staging (sourceId, channelExternalId, startUtcMs, " +
                    "endUtcMs, title, categoryText) VALUES " +
                    "('$M3U_SOURCE_ID', 'ext-m', 3000, 4000, 'Staged M3U', '')",
            )
            database.execSQL(
                "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES " +
                    "('__counter', '', -3)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_3_TO_4_DATABASE_NAME,
            4,
            true,
            LiveTvDatabase.MIGRATION_3_4,
        ).use { database ->
            // The programme, staging row and __counter sentinel survive untouched.
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = '$M3U_SOURCE_ID'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_programmes_staging WHERE sourceId = '$M3U_SOURCE_ID'"))
            database.query(
                "SELECT title FROM livetv_programmes WHERE sourceId = '$M3U_SOURCE_ID'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("M3U Programme", cursor.getString(0))
                assertFalse(cursor.moveToNext())
            }
            database.query(
                "SELECT localId FROM livetv_local_ids WHERE sourceId = '__counter' AND externalId = ''",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(-3, cursor.getInt(0))
                assertFalse(cursor.moveToNext())
            }

            // The redundant PK-prefix indices are gone from both programme tables...
            val indexNamesByTable = mutableMapOf<String, MutableSet<String>>()
            database.query(
                "SELECT tbl_name, name FROM sqlite_master WHERE type = 'index'",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    indexNamesByTable.getOrPut(cursor.getString(0)) { mutableSetOf() } += cursor.getString(1)
                }
            }
            val programmeIndices = indexNamesByTable["livetv_programmes"].orEmpty()
            val stagingIndices = indexNamesByTable["livetv_programmes_staging"].orEmpty()
            assertFalse(
                "redundant programme index still in $programmeIndices",
                "index_livetv_programmes_sourceId_channelExternalId_startUtcMs" in programmeIndices,
            )
            assertFalse(
                "redundant staging index still in $stagingIndices",
                "index_livetv_programmes_staging_sourceId_channelExternalId_startUtcMs" in stagingIndices,
            )
            // ...while the (sourceId, endUtcMs, startUtcMs) indices remain on both tables.
            assertTrue(
                "missing programme end index in $programmeIndices",
                "index_livetv_programmes_sourceId_endUtcMs_startUtcMs" in programmeIndices,
            )
            assertTrue(
                "missing staging end index in $stagingIndices",
                "index_livetv_programmes_staging_sourceId_endUtcMs_startUtcMs" in stagingIndices,
            )
        }
    }

    @Test
    fun migration4To5DropsStagingSecondaryIndexAndKeepsLiveProgrammeIndex() {
        migrationHelper.createDatabase(MIGRATION_4_TO_5_DATABASE_NAME, 4).use { database ->
            database.execSQL(
                "INSERT INTO livetv_programmes (sourceId, channelExternalId, startUtcMs, endUtcMs, " +
                    "title, categoryText) VALUES " +
                    "('$M3U_SOURCE_ID', 'ext-m', 1000, 2000, 'M3U Programme', '')",
            )
            database.execSQL(
                "INSERT INTO livetv_programmes_staging (sourceId, channelExternalId, startUtcMs, " +
                    "endUtcMs, title, categoryText) VALUES " +
                    "('$M3U_SOURCE_ID', 'ext-m', 3000, 4000, 'Staged M3U', '')",
            )
            database.execSQL(
                "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES " +
                    "('__counter', '', -3)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_4_TO_5_DATABASE_NAME,
            5,
            true,
            LiveTvDatabase.MIGRATION_4_5,
        ).use { database ->
            // The programme, staging row and __counter sentinel survive untouched.
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_programmes WHERE sourceId = '$M3U_SOURCE_ID'"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_programmes_staging WHERE sourceId = '$M3U_SOURCE_ID'"))
            database.query(
                "SELECT localId FROM livetv_local_ids WHERE sourceId = '__counter' AND externalId = ''",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(-3, cursor.getInt(0))
                assertFalse(cursor.moveToNext())
            }

            val indexNamesByTable = mutableMapOf<String, MutableSet<String>>()
            database.query(
                "SELECT tbl_name, name FROM sqlite_master WHERE type = 'index'",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    indexNamesByTable.getOrPut(cursor.getString(0)) { mutableSetOf() } += cursor.getString(1)
                }
            }
            val programmeIndices = indexNamesByTable["livetv_programmes"].orEmpty()
            val stagingIndices = indexNamesByTable["livetv_programmes_staging"].orEmpty()
            assertTrue(
                "missing live programme end index in $programmeIndices",
                "index_livetv_programmes_sourceId_endUtcMs_startUtcMs" in programmeIndices,
            )
            assertFalse(
                "staging secondary index still in $stagingIndices",
                "index_livetv_programmes_staging_sourceId_endUtcMs_startUtcMs" in stagingIndices,
            )
        }
    }

    @Test
    fun migration5To6AddsEpgOffsetAndHiddenTable() {
        migrationHelper.createDatabase(MIGRATION_5_TO_6_DATABASE_NAME, 5).use { database ->
            database.execSQL(
                "INSERT INTO livetv_sources (sourceId, kind, label, enabled, headersJson, " +
                    "hideAdultGroups, adultKeywordsJson, epgMatchedCount, channelCount, createdAtMs) VALUES " +
                    "('$M3U_SOURCE_ID', 'M3U', 'Keep Me', 1, '{}', 0, '[]', 1, 2, 2000)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_5_TO_6_DATABASE_NAME,
            6,
            true,
            LiveTvDatabase.MIGRATION_5_6,
        ).use { database ->
            database.query(
                "SELECT epgOffsetMinutes FROM livetv_sources WHERE sourceId = '$M3U_SOURCE_ID'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertFalse(cursor.moveToNext())
            }
            database.execSQL(
                "INSERT INTO livetv_hidden (sourceId, kind, `key`, createdAtMs) VALUES " +
                    "('$M3U_SOURCE_ID', 'CHANNEL', 'ext-1', 3000)",
            )
            assertEquals(
                1,
                countRows(database, "SELECT COUNT(*) FROM livetv_hidden WHERE sourceId = '$M3U_SOURCE_ID'"),
            )
        }
    }

    @Test
    fun migration6To7AddsProgrammeFlagsAndStagingColumns() {
        migrationHelper.createDatabase(MIGRATION_6_TO_7_DATABASE_NAME, 6).use { database ->
            database.execSQL(
                "INSERT INTO livetv_programmes (sourceId, channelExternalId, startUtcMs, endUtcMs, " +
                    "title, desc, categoryText, iconUrl) VALUES " +
                    "('$M3U_SOURCE_ID', 'ext-m', 1000, 2000, 'M3U Programme', 'Details', 'News', 'https://example.invalid/p.png')",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_6_TO_7_DATABASE_NAME,
            7,
            true,
            LiveTvDatabase.MIGRATION_6_7,
        ).use { database ->
            database.query(
                "SELECT title, desc, categoryText, iconUrl, isLive, isNew, isPremiere, isRepeat " +
                    "FROM livetv_programmes WHERE sourceId = '$M3U_SOURCE_ID'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("M3U Programme", cursor.getString(0))
                assertEquals("Details", cursor.getString(1))
                assertEquals("News", cursor.getString(2))
                assertEquals("https://example.invalid/p.png", cursor.getString(3))
                assertEquals(0, cursor.getInt(4))
                assertEquals(0, cursor.getInt(5))
                assertEquals(0, cursor.getInt(6))
                assertEquals(0, cursor.getInt(7))
                assertFalse(cursor.moveToNext())
            }
            val stagingColumns = mutableListOf<String>()
            database.query("PRAGMA table_info(`livetv_programmes_staging`)").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    stagingColumns += cursor.getString(nameIndex)
                }
            }
            assertEquals(
                listOf(
                    "sourceId",
                    "channelExternalId",
                    "startUtcMs",
                    "endUtcMs",
                    "title",
                    "desc",
                    "categoryText",
                    "iconUrl",
                    "isLive",
                    "isNew",
                    "isPremiere",
                    "isRepeat",
                ),
                stagingColumns,
            )
        }
    }

    @Test
    fun migration7To8CreatesFavoriteListTablesAndCascadesDeletes() {
        val gatewayScope = SourceId.GATEWAY.value
        migrationHelper.createDatabase(MIGRATION_7_TO_8_DATABASE_NAME, 7).use { database ->
            database.execSQL(
                "INSERT INTO livetv_favorites (scope, channelId, position) VALUES " +
                    "('$gatewayScope', '42', 0)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_7_TO_8_DATABASE_NAME,
            8,
            true,
            LiveTvDatabase.MIGRATION_7_8,
        ).use { database ->
            assertEquals(
                1,
                countRows(database, "SELECT COUNT(*) FROM livetv_favorites WHERE scope = '$gatewayScope' AND channelId = '42'"),
            )
            database.execSQL("PRAGMA foreign_keys = ON")
            database.execSQL(
                "INSERT INTO livetv_fav_lists (name, kind, position, createdAtMs) VALUES " +
                    "('Sports', 'GROUP', 0, 1000)",
            )
            val listId =
                database.query("SELECT id FROM livetv_fav_lists WHERE name = 'Sports'").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    cursor.getLong(0)
                }
            database.execSQL(
                "INSERT INTO livetv_fav_list_items (listId, sourceId, channelKey, position) VALUES " +
                    "($listId, '$gatewayScope', '42', 0)",
            )
            assertEquals(
                1,
                countRows(database, "SELECT COUNT(*) FROM livetv_fav_list_items WHERE listId = $listId"),
            )
            database.execSQL("DELETE FROM livetv_fav_lists WHERE id = $listId")
            assertEquals(
                0,
                countRows(database, "SELECT COUNT(*) FROM livetv_fav_list_items WHERE listId = $listId"),
            )
        }
    }

    @Test
    fun migration8To9AddsLocalIdAndFavListItemIndexes() {
        migrationHelper.createDatabase(MIGRATION_8_TO_9_DATABASE_NAME, 8).use { database ->
            database.execSQL(
                "INSERT INTO livetv_local_ids (sourceId, externalId, localId) VALUES " +
                    "('$M3U_SOURCE_ID', 'ext-m', -2), ('__counter', '', -2)",
            )
            database.execSQL(
                "INSERT INTO livetv_fav_lists (name, kind, position, createdAtMs) VALUES " +
                    "('Favorites 2', 'FAVORITES', 0, 1000)",
            )
            val listId =
                database.query("SELECT id FROM livetv_fav_lists WHERE name = 'Favorites 2'").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    cursor.getLong(0)
                }
            database.execSQL(
                "INSERT INTO livetv_fav_list_items (listId, sourceId, channelKey, position) VALUES " +
                    "($listId, '$M3U_SOURCE_ID', 'ext-m', 0)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_8_TO_9_DATABASE_NAME,
            9,
            true,
            LiveTvDatabase.MIGRATION_8_9,
        ).use { database ->
            val indexNamesByTable = mutableMapOf<String, MutableSet<String>>()
            database.query(
                "SELECT tbl_name, name FROM sqlite_master WHERE type = 'index'",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    indexNamesByTable.getOrPut(cursor.getString(0)) { mutableSetOf() } += cursor.getString(1)
                }
            }
            assertTrue(
                "missing livetv_local_ids(localId) index",
                "index_livetv_local_ids_localId" in indexNamesByTable["livetv_local_ids"].orEmpty(),
            )
            assertTrue(
                "missing livetv_fav_list_items(listId) index",
                "index_livetv_fav_list_items_listId" in indexNamesByTable["livetv_fav_list_items"].orEmpty(),
            )
            assertEquals(2, countRows(database, "SELECT COUNT(*) FROM livetv_local_ids"))
            assertEquals(1, countRows(database, "SELECT COUNT(*) FROM livetv_fav_list_items"))
        }
    }

    @Test
    fun migration9To10CreatesGroupOverridesTableAndSportsOnlyColumn() {
        val gatewayScope = SourceId.GATEWAY.value
        val m3uScope = "src:$M3U_SOURCE_ID"
        migrationHelper.createDatabase(MIGRATION_9_TO_10_DATABASE_NAME, 9).use { database ->
            database.execSQL(
                "INSERT INTO livetv_groups (scope, groupId, sortIndex, name) VALUES " +
                    "('$gatewayScope', -7, 0, 'Merged Sports')",
            )
            database.execSQL(
                "INSERT INTO livetv_meta (scope, token, fetchedAtMs, stale, favoritesEtag) VALUES " +
                    "('$gatewayScope', 'catalog-v1', 1000, 0, 'favorites-v1'), ('$m3uScope', '3:1000', 1000, 0, NULL)",
            )
        }

        migrationHelper.runMigrationsAndValidate(
            MIGRATION_9_TO_10_DATABASE_NAME,
            10,
            true,
            LiveTvDatabase.MIGRATION_9_10,
        ).use { database ->
            assertEquals(
                1,
                countRows(
                    database,
                    "SELECT COUNT(*) FROM livetv_groups WHERE scope = '$gatewayScope' AND groupId = -7 AND sportsOnly = 0",
                ),
            )
            assertEquals(
                "the gateway catalog is fetched again for the flag; its favorites etag stays",
                1,
                countRows(
                    database,
                    "SELECT COUNT(*) FROM livetv_meta " +
                        "WHERE scope = '$gatewayScope' AND token = '' AND favoritesEtag = 'favorites-v1'",
                ),
            )
            assertEquals(
                "a local source keeps its refresh token",
                1,
                countRows(database, "SELECT COUNT(*) FROM livetv_meta WHERE scope = '$m3uScope' AND token = '3:1000'"),
            )
            database.execSQL(
                "INSERT INTO livetv_group_overrides (scope, groupId, position, displayName) VALUES " +
                    "('$gatewayScope', -7, 0, 'Top Sports')",
            )
            database.query(
                "SELECT scope, groupId, position, displayName, missedRefreshes " +
                    "FROM livetv_group_overrides WHERE scope = '$gatewayScope' AND groupId = -7",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(gatewayScope, cursor.getString(0))
                assertEquals(-7, cursor.getInt(1))
                assertEquals(0, cursor.getInt(2))
                assertEquals("Top Sports", cursor.getString(3))
                assertEquals(0, cursor.getInt(4))
                assertFalse(cursor.moveToNext())
            }
        }
    }

    private fun countRows(
        database: androidx.sqlite.db.SupportSQLiteDatabase,
        sql: String,
    ): Int =
        database.query(sql).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private companion object {
        const val DATABASE_NAME = "migration-1-to-2"
        const val MIGRATION_2_TO_3_DATABASE_NAME = "migration-2-to-3"
        const val MIGRATION_3_TO_4_DATABASE_NAME = "migration-3-to-4"
        const val MIGRATION_4_TO_5_DATABASE_NAME = "migration-4-to-5"
        const val MIGRATION_5_TO_6_DATABASE_NAME = "migration-5-to-6"
        const val MIGRATION_6_TO_7_DATABASE_NAME = "migration-6-to-7"
        const val MIGRATION_7_TO_8_DATABASE_NAME = "migration-7-to-8"
        const val MIGRATION_8_TO_9_DATABASE_NAME = "migration-8-to-9"
        const val MIGRATION_9_TO_10_DATABASE_NAME = "migration-9-to-10"
        const val XTREAM_SOURCE_ID = "xtream-legacy"
        const val M3U_SOURCE_ID = "m3u-keep"
    }
}
