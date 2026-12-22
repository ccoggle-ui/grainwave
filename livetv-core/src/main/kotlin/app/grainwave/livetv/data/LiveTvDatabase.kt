// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room database for Live TV, kept separate from Silo's own `SiloDatabase` so a Live TV schema
 * change never forces a migration in the upstream database and the two can be wiped
 * independently.
 *
 * Version 1 is the first shipped schema; later versions need explicit migrations here (the
 * schema JSON is exported to `livetv-core/schemas`). Version 2 adds the direct-source tables
 * (`livetv_sources`, `livetv_programmes`, `livetv_programmes_staging`, `livetv_local_ids`) and
 * the `externalId`/`streamRef` columns on `livetv_channels`; existing tables and gateway rows
 * under their existing scopes are unchanged. Version 3 adds the two `livetv_channels` indices
 * for the guide first-page sort and the per-scope group reads, and deletes any rows left
 * behind by the removed Xtream source kind (its source row, scoped channel/group/favorite/
 * order rows, programmes, staging rows and local ids); M3U and gateway rows and the
 * `__counter` local-id sentinel are untouched. Version 4 drops the redundant
 * `(sourceId, channelExternalId, startUtcMs)` index from both programme tables: it is a prefix
 * of each table's primary key, so the PK autoindex (`sqlite_autoindex_*`) already serves the
 * `(sourceId, channelExternalId, startUtcMs range)` lookups (e.g. `ProgrammeDao.getProgrammesInWindow`)
 * and the index only added maintenance cost to every staging insert and programme swap. Version 5
 * drops the remaining `(sourceId, endUtcMs, startUtcMs)` secondary index from
 * `livetv_programmes_staging` only (keeping it on `livetv_programmes`): staging is only bulk-
 * inserted, scanned by its `sourceId` primary-key prefix during the swap, and cleared, so
 * maintaining a secondary B-tree index on staging wasted flash I/O on every refresh. Version 6
 * adds the per-source `epgOffsetMinutes` column to `livetv_sources` (default `0`) and the
 * `livetv_hidden` table for stable cross-device hidden channels and groups. Version 7 adds
 * `isLive`, `isNew`, `isPremiere`, and `isRepeat` (`INTEGER NOT NULL DEFAULT 0`) to both
 * `livetv_programmes` and `livetv_programmes_staging`. Version 8 adds `livetv_fav_lists` and
 * `livetv_fav_list_items` (with `ON DELETE CASCADE` on `listId`) for device-local extra favorites
 * lists and custom channel groups. Version 9 adds indices on `livetv_local_ids(localId)` and
 * `livetv_fav_list_items(listId)`. Version 10 adds `livetv_group_overrides` for per-device
 * channel group position and display name overrides, and the `sportsOnly` column on `livetv_groups`.
 */
@Database(
    entities = [
        LiveChannelEntity::class,
        LiveGroupEntity::class,
        LiveCacheMeta::class,
        LiveFavoriteEntity::class,
        LiveChannelOrderEntity::class,
        LiveSourceEntity::class,
        LiveProgrammeEntity::class,
        LiveProgrammeStagingEntity::class,
        LiveLocalIdEntity::class,
        LiveHiddenEntity::class,
        LiveFavListEntity::class,
        LiveFavListItemEntity::class,
        LiveGroupOverrideEntity::class,
    ],
    version = 10,
    exportSchema = true,
)
abstract class LiveTvDatabase : RoomDatabase() {
    abstract fun liveCacheDao(): LiveCacheDao

    abstract fun programmeDao(): ProgrammeDao

    abstract fun localChannelIdDao(): LocalChannelIdDao

    abstract fun hiddenDao(): HiddenDao

    abstract fun favoriteListsDao(): FavoriteListsDao

    abstract fun groupOverrideDao(): GroupOverrideDao

    companion object {
        const val DATABASE_NAME: String = "livetv.db"

        /** v1→v2: adds the direct-source tables and channel identity columns; gateway rows survive. */
        val MIGRATION_1_2 =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_sources` (`sourceId` TEXT NOT NULL, " +
                            "`kind` TEXT NOT NULL, `label` TEXT NOT NULL, `playlistUrl` TEXT, `epgUrl` TEXT, " +
                            "`credentialRef` TEXT, `enabled` INTEGER NOT NULL, `headersJson` TEXT NOT NULL, " +
                            "`hideAdultGroups` INTEGER NOT NULL, `adultKeywordsJson` TEXT NOT NULL, " +
                            "`tlsPinSha256` TEXT, `selectedGroupsJson` TEXT, `lastRefreshMs` INTEGER, " +
                            "`lastRefreshError` TEXT, `epgMatchedCount` INTEGER NOT NULL, " +
                            "`channelCount` INTEGER NOT NULL, `createdAtMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`sourceId`))",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_programmes` (`sourceId` TEXT NOT NULL, " +
                            "`channelExternalId` TEXT NOT NULL, `startUtcMs` INTEGER NOT NULL, " +
                            "`endUtcMs` INTEGER NOT NULL, `title` TEXT NOT NULL, `desc` TEXT, " +
                            "`categoryText` TEXT NOT NULL, `iconUrl` TEXT, " +
                            "PRIMARY KEY(`sourceId`, `channelExternalId`, `startUtcMs`, `title`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_livetv_programmes_sourceId_channelExternalId_startUtcMs` " +
                            "ON `livetv_programmes` (`sourceId`, `channelExternalId`, `startUtcMs`)",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_livetv_programmes_sourceId_endUtcMs_startUtcMs` " +
                            "ON `livetv_programmes` (`sourceId`, `endUtcMs`, `startUtcMs`)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_programmes_staging` (`sourceId` TEXT NOT NULL, " +
                            "`channelExternalId` TEXT NOT NULL, `startUtcMs` INTEGER NOT NULL, " +
                            "`endUtcMs` INTEGER NOT NULL, `title` TEXT NOT NULL, `desc` TEXT, " +
                            "`categoryText` TEXT NOT NULL, `iconUrl` TEXT, " +
                            "PRIMARY KEY(`sourceId`, `channelExternalId`, `startUtcMs`, `title`))",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS " +
                            "`index_livetv_programmes_staging_sourceId_channelExternalId_startUtcMs` " +
                            "ON `livetv_programmes_staging` (`sourceId`, `channelExternalId`, `startUtcMs`)",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_livetv_programmes_staging_sourceId_endUtcMs_startUtcMs` " +
                            "ON `livetv_programmes_staging` (`sourceId`, `endUtcMs`, `startUtcMs`)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_local_ids` (`sourceId` TEXT NOT NULL, " +
                            "`externalId` TEXT NOT NULL, `localId` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`sourceId`, `externalId`))",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_channels` ADD COLUMN `externalId` TEXT NOT NULL DEFAULT ''",
                    )
                    db.execSQL("ALTER TABLE `livetv_channels` ADD COLUMN `streamRef` TEXT")
                    // Global local-id counter seed: next allocation is counter - 1 (first id -2).
                    db.execSQL(
                        "INSERT INTO `livetv_local_ids` (`sourceId`, `externalId`, `localId`) " +
                            "VALUES ('__counter', '', -1)",
                    )
                }
            }

        /**
         * v2→v3: adds the `livetv_channels` indices backing the guide first-page sort
         * (`scope, number, sortIndex, name`; see `LiveCacheDao.getFirstChannels` for why the
         * first page is two indexed sub-queries — numbered rows, then unnumbered rows to
         * fill the page — instead of one null-last ordering a plain index cannot carry)
         * and the per-scope group reads (`scope, groupId`), using
         * the exact index names Room generates, then removes every row of the deleted Xtream
         * source kind. Child rows are deleted through the `livetv_sources` subquery BEFORE
         * the source rows themselves, inside the migration transaction. Scoped tables are
         * keyed by `scope = 'src:<sourceId>'`; the `__counter` local-id sentinel is never
         * matched (its `sourceId` is not an Xtream source, and the delete says so explicitly).
         */
        val MIGRATION_2_3 =
            object : Migration(2, 3) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_livetv_channels_scope_number_sortIndex_name` " +
                            "ON `livetv_channels` (`scope`, `number`, `sortIndex`, `name`)",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_livetv_channels_scope_groupId` " +
                            "ON `livetv_channels` (`scope`, `groupId`)",
                    )
                    // Xtream leftovers: literal kind string from before `SourceKind.XTREAM`
                    // was removed. Scoped rows first (via 'src:' || sourceId), then the
                    // sourceId-keyed tables, then the source rows themselves.
                    db.execSQL(
                        "DELETE FROM `livetv_channels` WHERE `scope` IN " +
                            "(SELECT 'src:' || `sourceId` FROM `livetv_sources` WHERE `kind` = 'XTREAM')",
                    )
                    db.execSQL(
                        "DELETE FROM `livetv_groups` WHERE `scope` IN " +
                            "(SELECT 'src:' || `sourceId` FROM `livetv_sources` WHERE `kind` = 'XTREAM')",
                    )
                    db.execSQL(
                        "DELETE FROM `livetv_favorites` WHERE `scope` IN " +
                            "(SELECT 'src:' || `sourceId` FROM `livetv_sources` WHERE `kind` = 'XTREAM')",
                    )
                    db.execSQL(
                        "DELETE FROM `livetv_channel_order` WHERE `scope` IN " +
                            "(SELECT 'src:' || `sourceId` FROM `livetv_sources` WHERE `kind` = 'XTREAM')",
                    )
                    db.execSQL(
                        "DELETE FROM `livetv_programmes` WHERE `sourceId` IN " +
                            "(SELECT `sourceId` FROM `livetv_sources` WHERE `kind` = 'XTREAM')",
                    )
                    db.execSQL(
                        "DELETE FROM `livetv_programmes_staging` WHERE `sourceId` IN " +
                            "(SELECT `sourceId` FROM `livetv_sources` WHERE `kind` = 'XTREAM')",
                    )
                    db.execSQL(
                        "DELETE FROM `livetv_local_ids` WHERE `sourceId` IN " +
                            "(SELECT `sourceId` FROM `livetv_sources` WHERE `kind` = 'XTREAM') " +
                            "AND `sourceId` != '__counter'",
                    )
                    db.execSQL(
                        "DELETE FROM `livetv_sources` WHERE `kind` = 'XTREAM'",
                    )
                }
            }

        /**
         * v3→v4: drops the `(sourceId, channelExternalId, startUtcMs)` index from both programme
         * tables (exact Room-generated names from schema v3). That index is a prefix of each
         * table's primary key `(sourceId, channelExternalId, startUtcMs, title)`, so SQLite
         * serves `(sourceId, channelExternalId, startUtcMs range)` lookups from the PK autoindex
         * and the secondary index only taxed staging inserts and the programme swap. Data rows,
         * the `(sourceId, endUtcMs, startUtcMs)` indices and the `__counter` sentinel (no row is
         * touched at all) are unchanged.
         */
        val MIGRATION_3_4 =
            object : Migration(3, 4) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "DROP INDEX IF EXISTS `index_livetv_programmes_sourceId_channelExternalId_startUtcMs`",
                    )
                    db.execSQL(
                        "DROP INDEX IF EXISTS " +
                            "`index_livetv_programmes_staging_sourceId_channelExternalId_startUtcMs`",
                    )
                }
            }

        /**
         * v4→v5: drops the `(sourceId, endUtcMs, startUtcMs)` secondary index from
         * `livetv_programmes_staging` (exact Room-generated name from schema v4). Staging is only
         * written in bulk during import, scanned by primary-key prefix (`WHERE sourceId = ?`) during
         * swap, and immediately cleared, so the secondary index added ~600k wasted B-tree writes per
         * 300k-programme refresh. The live `livetv_programmes` table keeps its
         * `(sourceId, endUtcMs, startUtcMs)` index.
         */
        val MIGRATION_4_5 =
            object : Migration(4, 5) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "DROP INDEX IF EXISTS `index_livetv_programmes_staging_sourceId_endUtcMs_startUtcMs`",
                    )
                }
            }

        /**
         * v5→v6: adds `epgOffsetMinutes` (default `0`) to `livetv_sources` and creates the
         * `livetv_hidden` table for per-source hidden channels and groups.
         */
        val MIGRATION_5_6 =
            object : Migration(5, 6) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "ALTER TABLE `livetv_sources` ADD COLUMN `epgOffsetMinutes` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_hidden` (`sourceId` TEXT NOT NULL, " +
                            "`kind` TEXT NOT NULL, `key` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`sourceId`, `kind`, `key`))",
                    )
                }
            }

        /**
         * v6→v7: adds `isLive`, `isNew`, `isPremiere`, and `isRepeat` (`INTEGER NOT NULL DEFAULT 0`)
         * to both `livetv_programmes` and `livetv_programmes_staging` in identical column order.
         */
        val MIGRATION_6_7 =
            object : Migration(6, 7) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes` ADD COLUMN `isLive` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes` ADD COLUMN `isNew` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes` ADD COLUMN `isPremiere` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes` ADD COLUMN `isRepeat` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes_staging` ADD COLUMN `isLive` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes_staging` ADD COLUMN `isNew` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes_staging` ADD COLUMN `isPremiere` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_programmes_staging` ADD COLUMN `isRepeat` INTEGER NOT NULL DEFAULT 0",
                    )
                }
            }

        /**
         * v7→v8: adds `livetv_fav_lists` and `livetv_fav_list_items` (with `ON DELETE CASCADE`
         * from items to their parent list) for device-local extra favorites lists and custom
         * channel groups.
         */
        val MIGRATION_7_8 =
            object : Migration(7, 8) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_fav_lists` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`name` TEXT NOT NULL, `kind` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                            "`createdAtMs` INTEGER NOT NULL)",
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_fav_list_items` (`listId` INTEGER NOT NULL, " +
                            "`sourceId` TEXT NOT NULL, `channelKey` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`listId`, `sourceId`, `channelKey`), " +
                            "FOREIGN KEY(`listId`) REFERENCES `livetv_fav_lists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                    )
                }
            }

        /**
         * v8→v9: adds indices on `livetv_local_ids(localId)` (for batched reverse lookups) and
         * `livetv_fav_list_items(listId)` (foreign-key index matching `ON DELETE CASCADE`).
         */
        val MIGRATION_8_9 =
            object : Migration(8, 9) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_livetv_local_ids_localId` " +
                            "ON `livetv_local_ids` (`localId`)",
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_livetv_fav_list_items_listId` " +
                            "ON `livetv_fav_list_items` (`listId`)",
                    )
                }
            }

        /**
         * v9→v10: adds `livetv_group_overrides` for per-device channel group position and display
         * name overrides, keyed by `(scope, groupId)` matching `livetv_groups`, with
         * `missedRefreshes` defaulting to `0`, and the `sportsOnly` column (default `0`) on
         * `livetv_groups`. The gateway scopes' catalog ETag is cleared too: a catalog stored by v9
         * dropped the flag, and a `304` for that ETag would keep it dropped. Local sources
         * (`src:` scopes) have no flag and keep their token.
         */
        val MIGRATION_9_10 =
            object : Migration(9, 10) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `livetv_group_overrides` (`scope` TEXT NOT NULL, " +
                            "`groupId` INTEGER NOT NULL, `position` INTEGER, `displayName` TEXT, " +
                            "`missedRefreshes` INTEGER NOT NULL DEFAULT 0, " +
                            "PRIMARY KEY(`scope`, `groupId`))",
                    )
                    db.execSQL(
                        "ALTER TABLE `livetv_groups` ADD COLUMN `sportsOnly` INTEGER NOT NULL DEFAULT 0",
                    )
                    db.execSQL("UPDATE `livetv_meta` SET `token` = '' WHERE `scope` NOT LIKE 'src:%'")
                }
            }

        /** Builds the on-device database; the caller owns the instance and closes it. */
        fun build(context: Context): LiveTvDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                LiveTvDatabase::class.java,
                DATABASE_NAME,
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10).build()
    }
}
