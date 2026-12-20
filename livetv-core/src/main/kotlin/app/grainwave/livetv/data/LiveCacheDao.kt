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

/** Per-group channel totals for one scope, from a `GROUP BY groupId` count. */
data class LiveGroupChannelCount(
    val groupId: Int,
    val channelCount: Int,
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

    /** Clears every cached row and resets stored ETags for [scope], for example after a sign-out. */
    @Transaction
    suspend fun clearScope(scope: String) {
        deleteChannels(scope)
        deleteGroups(scope)
        deleteFavorites(scope)
        deleteChannelOrder(scope)
        upsertMeta(
            LiveCacheMeta(
                scope = scope,
                token = "",
                fetchedAtMs = 0L,
                stale = false,
                favoritesEtag = null,
                channelOrderEtag = null,
            ),
        )
    }

    /** True while at least one enabled non-gateway source row exists in `livetv_sources`. */
    @Query("SELECT COUNT(*) > 0 FROM livetv_sources WHERE enabled = 1 AND kind != 'GATEWAY'")
    fun observeHasEnabledLocalSource(): Flow<Boolean>

    /** Ids of all non-gateway source rows in `livetv_sources` (enabled and disabled). */
    @Query("SELECT sourceId FROM livetv_sources WHERE kind != 'GATEWAY'")
    fun observeLocalSourceIds(): Flow<List<String>>

    /** The `livetv_sources` row for [sourceId], or null when no such source exists. */
    @Query("SELECT * FROM livetv_sources WHERE sourceId = :sourceId")
    suspend fun getSource(sourceId: String): LiveSourceEntity?

    /**
     * The cached channel row for ([scope], [channelId]), or null when no such row exists.
     * `(scope, channelId)` is the primary key, so this is a point lookup — callers on the
     * playback/tune path must use it instead of loading the whole catalog via [getChannels].
     */
    @Query("SELECT * FROM livetv_channels WHERE scope = :scope AND channelId = :channelId")
    suspend fun getChannel(
        scope: String,
        channelId: String,
    ): LiveChannelEntity?

    /**
     * Numbered rows of [scope] in display order (`number`, then file order `sortIndex`, then
     * name case-insensitively), bounded by [limit]. See [getFirstChannels] for why the
     * first page is split into numbered and unnumbered reads.
     */
    @Query(
        "SELECT * FROM livetv_channels WHERE scope = :scope AND number IS NOT NULL " +
            "ORDER BY number ASC, sortIndex ASC, name COLLATE NOCASE ASC LIMIT :limit",
    )
    suspend fun getNumberedFirstChannels(
        scope: String,
        limit: Int,
    ): List<LiveChannelEntity>

    /**
     * Unnumbered rows of [scope] in display order (`sortIndex`, then name case-insensitively),
     * bounded by [limit]. See [getFirstChannels] for why the first page is split into numbered
     * and unnumbered reads.
     */
    @Query(
        "SELECT * FROM livetv_channels WHERE scope = :scope AND number IS NULL " +
            "ORDER BY sortIndex ASC, name COLLATE NOCASE ASC LIMIT :limit",
    )
    suspend fun getUnnumberedFirstChannels(
        scope: String,
        limit: Int,
    ): List<LiveChannelEntity>

    /**
     * The first [limit] channels of [scope] in display order (numbered channels first by number,
     * duplicate numbers by file order, then name case-insensitively, unnumbered last), for a
     * bounded first paint over a large catalog. This mirrors the local catalog ordering
     * (`LocalChannelRepository.LOCAL_ORDER`); the name tiebreak only matters when number and
     * file order both tie, and SQLite folds case for ASCII only.
     *
     * One ordered query cannot express unnumbered-last on every supported device: the
     * nulls-last spelling needs SQLite 3.30+ (Android 7-10 with `minSdk` 24 ship older
     * SQLite and throw a syntax error), and the older `(number IS NULL) ASC, number ASC`
     * expression form cannot be served by the plain Room index
     * `(scope, number, sortIndex, name)` on `LiveChannelEntity` — the planner could only use
     * it for the `scope` filter and still sorted the whole scope. So the read is two indexed
     * queries combined here: [getNumberedFirstChannels], then [getUnnumberedFirstChannels]
     * for the remainder only when the numbered rows underfill [limit]. Room index columns
     * cannot carry a per-column `COLLATE NOCASE`, so each sub-query's plan is
     * `SEARCH ... USING INDEX index_livetv_channels_scope_number_sortIndex_name` plus a
     * temp B-tree for the last ORDER BY term only (the NOCASE name tiebreak within equal
     * `(number, sortIndex)` groups, or equal `sortIndex` unnumbered rows) instead of a
     * full-scope sort. A negative [limit] keeps the old SQLite meaning (no limit).
     */
    @Transaction
    suspend fun getFirstChannels(
        scope: String,
        limit: Int,
    ): List<LiveChannelEntity> {
        val numbered = getNumberedFirstChannels(scope, limit)
        if (limit >= 0 && numbered.size >= limit) {
            return numbered
        }
        val remaining = if (limit < 0) limit else limit - numbered.size
        return numbered + getUnnumberedFirstChannels(scope, remaining)
    }

    /** The cached channel rows of [scope] with one of [channelIds], in no particular order. */
    @Query("SELECT * FROM livetv_channels WHERE scope = :scope AND channelId IN (:channelIds)")
    suspend fun getChannelsByIds(
        scope: String,
        channelIds: List<String>,
    ): List<LiveChannelEntity>

    /** Per-group channel totals of [scope]; groups without channels are absent. */
    @Query("SELECT groupId AS groupId, COUNT(*) AS channelCount FROM livetv_channels WHERE scope = :scope GROUP BY groupId")
    suspend fun getGroupChannelCounts(scope: String): List<LiveGroupChannelCount>

    /** The number of cached channel rows of [scope]. */
    @Query("SELECT COUNT(*) FROM livetv_channels WHERE scope = :scope")
    suspend fun getChannelCount(scope: String): Int
}
