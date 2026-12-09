// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Consistent point-in-time snapshot of the cached channels, groups, mirrors and metadata for one
 * cache [LiveCacheMeta.scope].
 */
data class LiveCacheSnapshot(
    val meta: LiveCacheMeta,
    val groups: List<LiveGroupEntity>,
    val channels: List<LiveChannelEntity>,
    val favorites: List<LiveFavoriteEntity> = emptyList(),
    val channelOrder: List<LiveChannelOrderEntity> = emptyList(),
)

/**
 * Room access for the Live TV channel cache.
 *
 * Every row carries a `scope` so several Silo sessions can share `livetv.db` without mixing
 * channels, and every read filters on it.
 */
@Dao
interface LiveCacheDao {
    @Query("SELECT * FROM livetv_meta WHERE scope = :scope")
    fun observeMeta(scope: String): Flow<LiveCacheMeta?>

    @Query("SELECT * FROM livetv_groups WHERE scope = :scope ORDER BY sortIndex ASC")
    fun observeGroups(scope: String): Flow<List<LiveGroupEntity>>

    @Query("SELECT * FROM livetv_channels WHERE scope = :scope ORDER BY sortIndex ASC")
    fun observeChannels(scope: String): Flow<List<LiveChannelEntity>>

    @Query("SELECT * FROM livetv_favorites WHERE scope = :scope ORDER BY position ASC")
    fun observeFavorites(scope: String): Flow<List<LiveFavoriteEntity>>

    @Query("SELECT * FROM livetv_channel_order WHERE scope = :scope ORDER BY position ASC")
    fun observeChannelOrder(scope: String): Flow<List<LiveChannelOrderEntity>>

    @Query("SELECT * FROM livetv_meta WHERE scope = :scope")
    suspend fun getMeta(scope: String): LiveCacheMeta?

    @Query("SELECT * FROM livetv_groups WHERE scope = :scope ORDER BY sortIndex ASC")
    suspend fun getGroups(scope: String): List<LiveGroupEntity>

    @Query("SELECT * FROM livetv_channels WHERE scope = :scope ORDER BY sortIndex ASC")
    suspend fun getChannels(scope: String): List<LiveChannelEntity>

    @Query("SELECT * FROM livetv_favorites WHERE scope = :scope ORDER BY position ASC")
    suspend fun getFavorites(scope: String): List<LiveFavoriteEntity>

    @Query("SELECT * FROM livetv_channel_order WHERE scope = :scope ORDER BY position ASC")
    suspend fun getChannelOrder(scope: String): List<LiveChannelOrderEntity>

    /** Reads the whole cached catalog for [scope], or `null` when nothing is cached yet. */
    @Transaction
    suspend fun getSnapshot(scope: String): LiveCacheSnapshot? {
        val meta = getMeta(scope) ?: return null
        return LiveCacheSnapshot(
            meta = meta,
            groups = getGroups(scope),
            channels = getChannels(scope),
            favorites = getFavorites(scope),
            channelOrder = getChannelOrder(scope),
        )
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeta(meta: LiveCacheMeta)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGroups(groups: List<LiveGroupEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannels(channels: List<LiveChannelEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFavorites(favorites: List<LiveFavoriteEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannelOrder(order: List<LiveChannelOrderEntity>)

    @Query("DELETE FROM livetv_groups WHERE scope = :scope")
    suspend fun deleteGroups(scope: String)

    @Query("DELETE FROM livetv_channels WHERE scope = :scope")
    suspend fun deleteChannels(scope: String)

    @Query("DELETE FROM livetv_favorites WHERE scope = :scope")
    suspend fun deleteFavorites(scope: String)

    @Query("DELETE FROM livetv_channel_order WHERE scope = :scope")
    suspend fun deleteChannelOrder(scope: String)

    @Query("UPDATE livetv_meta SET favoritesEtag = :etag WHERE scope = :scope")
    suspend fun updateFavoritesEtag(
        scope: String,
        etag: String?,
    )

    @Query("UPDATE livetv_meta SET channelOrderEtag = :etag WHERE scope = :scope")
    suspend fun updateChannelOrderEtag(
        scope: String,
        etag: String?,
    )

    /**
     * Replaces the cached catalog (meta, groups, channels) for [scope] in one Room transaction.
     * The per-user mirrors are kept: they are refreshed separately and survive a catalog change.
     */
    @Transaction
    suspend fun replaceCatalog(
        scope: String,
        meta: LiveCacheMeta,
        groups: List<LiveGroupEntity>,
        channels: List<LiveChannelEntity>,
    ) {
        deleteChannels(scope)
        deleteGroups(scope)
        if (groups.isNotEmpty()) {
            insertGroups(groups)
        }
        if (channels.isNotEmpty()) {
            insertChannels(channels)
        }
        upsertMeta(meta)
    }

    /** Replaces the whole favorites mirror for [scope] in one Room transaction. */
    @Transaction
    suspend fun replaceFavorites(
        scope: String,
        favorites: List<LiveFavoriteEntity>,
    ) {
        deleteFavorites(scope)
        if (favorites.isNotEmpty()) {
            insertFavorites(favorites)
        }
    }

    /** Replaces the whole channel-order mirror for [scope] in one Room transaction. */
    @Transaction
    suspend fun replaceChannelOrder(
        scope: String,
        order: List<LiveChannelOrderEntity>,
    ) {
        deleteChannelOrder(scope)
        if (order.isNotEmpty()) {
            insertChannelOrder(order)
        }
    }

    /** Clears every cached row for [scope], for example after a sign-out. */
    @Transaction
    suspend fun clearScope(scope: String) {
        deleteChannels(scope)
        deleteGroups(scope)
        deleteFavorites(scope)
        deleteChannelOrder(scope)
    }
}
