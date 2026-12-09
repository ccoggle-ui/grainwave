// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from JellyLive (owner-authored, relicensed by the author).
package app.grainwave.livetv.data

import androidx.room.Entity
import kotlin.math.floor

/**
 * Cached Live TV channel row for one cache [scope].
 *
 * The row is keyed by the gateway channel id rendered as a string, so a catalog refresh updates
 * the existing row in place instead of shifting every position. [scope] partitions the cache by
 * the Silo session that filled it, so switching server or account never mixes rows.
 */
@Entity(
    tableName = "livetv_channels",
    primaryKeys = ["scope", "channelId"],
)
data class LiveChannelEntity(
    val scope: String,
    val channelId: String,
    val sortIndex: Int,
    val number: Double?,
    val name: String,
    val tvgId: String? = null,
    val groupId: Int,
    val logoUrl: String? = null,
) {
    /** The channel number as a guide prints it (`7`, `7.5`), or an empty string when absent. */
    val displayNumber: String
        get() {
            val value = number ?: return ""
            return if (value == floor(value) && value < 1e15 && value > -1e15) {
                value.toLong().toString()
            } else {
                value.toString()
            }
        }
}

/** Cached channel group row for one cache [scope]; [sortIndex] is the gateway's `order`. */
@Entity(
    tableName = "livetv_groups",
    primaryKeys = ["scope", "groupId"],
)
data class LiveGroupEntity(
    val scope: String,
    val groupId: Int,
    val sortIndex: Int,
    val name: String,
)

/**
 * Revalidation state of the cached catalog for one [scope].
 *
 * [token] is the `/channels` ETag passed back as `If-None-Match`; [favoritesEtag] and
 * [channelOrderEtag] do the same for the per-user sync mirrors. [stale] is the gateway's own
 * `stale` flag, set when a backend refresh failed upstream.
 */
@Entity(
    tableName = "livetv_meta",
    primaryKeys = ["scope"],
)
data class LiveCacheMeta(
    val scope: String,
    val token: String,
    val fetchedAtMs: Long,
    val stale: Boolean = false,
    val favoritesEtag: String? = null,
    val channelOrderEtag: String? = null,
)

/** Mirror of the caller's `/me/favorites` list; [position] is the user's own ordering. */
@Entity(
    tableName = "livetv_favorites",
    primaryKeys = ["scope", "channelId"],
)
data class LiveFavoriteEntity(
    val scope: String,
    val channelId: String,
    val position: Int,
)

/** Mirror of the caller's `/me/channel-order` list; [position] is the user's own ordering. */
@Entity(
    tableName = "livetv_channel_order",
    primaryKeys = ["scope", "channelId"],
)
data class LiveChannelOrderEntity(
    val scope: String,
    val channelId: String,
    val position: Int,
)
