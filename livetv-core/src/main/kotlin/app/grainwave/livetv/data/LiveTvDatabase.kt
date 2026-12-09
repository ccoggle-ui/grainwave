// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Room database for Live TV, kept separate from Silo's own `SiloDatabase` so a Live TV schema
 * change never forces a migration in the upstream database and the two can be wiped
 * independently.
 *
 * Version 1 is the first shipped schema; later versions need explicit migrations here (the
 * schema JSON is exported to `livetv-core/schemas`).
 */
@Database(
    entities = [
        LiveChannelEntity::class,
        LiveGroupEntity::class,
        LiveCacheMeta::class,
        LiveFavoriteEntity::class,
        LiveChannelOrderEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class LiveTvDatabase : RoomDatabase() {
    abstract fun liveCacheDao(): LiveCacheDao

    companion object {
        const val DATABASE_NAME: String = "livetv.db"

        /** Builds the on-device database; the caller owns the instance and closes it. */
        fun build(context: Context): LiveTvDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                LiveTvDatabase::class.java,
                DATABASE_NAME,
            ).build()
    }
}
