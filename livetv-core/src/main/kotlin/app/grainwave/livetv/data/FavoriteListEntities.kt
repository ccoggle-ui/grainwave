// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Discriminator stored as [FavoriteListKind.name] in [LiveFavListEntity.kind]. */
enum class FavoriteListKind {
    /** Extra device-local favorites list shown after the built-in Favorites group. */
    FAVORITES,

    /** Custom device-local channel group shown in the guide group rail. */
    GROUP,
}

/**
 * One device-local extra favorites list or custom channel group.
 *
 * The built-in first favorites list stays in `livetv_favorites` (gateway-synced when on the
 * gateway source); extra lists and custom groups live here and never sync to the gateway.
 */
@Entity(tableName = "livetv_fav_lists")
data class LiveFavListEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val kind: String,
    val position: Int,
    val createdAtMs: Long,
)

/**
 * One channel membership row inside a [LiveFavListEntity].
 *
 * Keyed by stable `(sourceId, channelKey)` rather than per-device negative local channel ids:
 * - [sourceId]: `SourceId.GATEWAY.value` for gateway channels, or the local source id.
 * - [channelKey]: normalized decimal gateway channel id, or the local channel's `externalId`
 *   (matching [LiveHiddenEntity]).
 * - [position]: display and zap order within `(listId, sourceId)`.
 *
 * Deleting the parent [LiveFavListEntity] cascades to every child row here.
 */
@Entity(
    tableName = "livetv_fav_list_items",
    primaryKeys = ["listId", "sourceId", "channelKey"],
    indices = [
        Index(value = ["listId"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = LiveFavListEntity::class,
            parentColumns = ["id"],
            childColumns = ["listId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LiveFavListItemEntity(
    val listId: Long,
    val sourceId: String,
    val channelKey: String,
    val position: Int,
)
