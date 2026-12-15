// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.room.Entity

/** Discriminator stored as [HiddenKind.name] in [LiveHiddenEntity.kind]. */
enum class HiddenKind {
    CHANNEL,
    GROUP,
}

/**
 * Per-source hidden channel or channel-group entry.
 *
 * Keys are stable across devices so Device Setup Transfer and backups can carry them;
 * local channel ids (negative ints) are NOT used because they differ per device.
 *
 * - [sourceId]: the `SourceId` value (`SourceId.GATEWAY.value` for gateway channels/groups, else
 *   the local source id).
 * - [kind]: `"CHANNEL"` or `"GROUP"` ([HiddenKind.name]).
 * - [key]: for `CHANNEL`, the gateway channel id as a string or the local channel's `externalId`;
 *   for `GROUP`, the group id as a decimal string (local group ids come from `stableGroupId(title)`,
 *   which is deterministic across devices).
 * - [createdAtMs]: epoch timestamp in milliseconds when the entry was hidden.
 */
@Entity(
    tableName = "livetv_hidden",
    primaryKeys = ["sourceId", "kind", "key"],
)
data class LiveHiddenEntity(
    val sourceId: String,
    val kind: String,
    val key: String,
    val createdAtMs: Long,
)
