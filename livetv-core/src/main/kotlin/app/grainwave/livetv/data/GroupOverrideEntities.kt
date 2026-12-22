// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Per-device channel group display override (position and display name) for one source [scope]
 * and server/source [groupId].
 *
 * Scoped identically to `livetv_groups`: [scope] is the opaque gateway session scope or
 * `"src:<sourceId>"` for a local source. Negative [groupId] values (merged gateway groups) are
 * supported. Virtual groups (Favorites, All, and custom lists) are never matched here.
 *
 * [missedRefreshes] counts consecutive successful, non-stale catalog refreshes where [groupId]
 * was absent; the counter resets to `0` when the group reappears and the row is deleted once it
 * reaches 3. Excluded from Device Setup Transfer and export because imported sources receive new
 * ids.
 */
@Entity(
    tableName = "livetv_group_overrides",
    primaryKeys = ["scope", "groupId"],
)
data class LiveGroupOverrideEntity(
    val scope: String,
    val groupId: Int,
    val position: Int? = null,
    val displayName: String? = null,
    @ColumnInfo(defaultValue = "0")
    val missedRefreshes: Int = 0,
)
